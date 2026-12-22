//! `list_files`, `search_files`, `read_file`, `write_file`, `edit_file`: confined to the agent's workspace.

use std::{
    fs,
    path::{Component, Path, PathBuf},
};

use super::{ToolOutcome, truncate};

/// The most one `read_file` returns; a longer file is read in parts.
const MAX_READ_CHARS: usize = 15_000;
/// Files bigger than this aren't opened as text.
const MAX_READ_BYTES: u64 = 20 * 1024 * 1024;
/// I.R.I.S.'s own folder in a workspace (long results are kept there).
pub const OWN_FOLDER: &str = ".iris";
/// Folders nobody means when searching their files.
const SKIP_FOLDERS: &[&str] = &[OWN_FOLDER, ".git", "node_modules", "target", ".venv", "__pycache__"];
const MAX_SEARCH_FILES: usize = 5_000;
const MAX_SEARCH_HITS: usize = 80;
const MAX_WRITE_BYTES: usize = 2 * 1024 * 1024;
const MAX_LIST_ENTRIES: usize = 300;

/// Resolves a workspace-relative path, refusing anything that could step
/// outside the workspace (absolute paths, drive letters, `..`).
pub fn resolve(workspace: &Path, rel: &str) -> Result<PathBuf, String> {
    let rel = rel.trim().trim_start_matches("./");
    let path = Path::new(rel);
    let escapes = path.components().any(|c| matches!(c, Component::ParentDir | Component::RootDir | Component::Prefix(_)));
    if path.is_absolute() || escapes {
        return Err(format!(
            "`{rel}` is outside your workspace; use a path relative to it. (For files elsewhere on this computer use \
             run_command, for example Get-Content.)"
        ));
    }
    let full = workspace.join(path);
    // A link or junction inside the workspace (made with a command) could
    // still point outside it: check where the path really goes.
    if !really_inside(workspace, &full) {
        return Err(format!("`{rel}` leads outside your workspace (through a link)"));
    }
    Ok(full)
}

/// Whether `path` (which may not exist yet) resolves to somewhere inside
/// `workspace`, following links on the part that exists.
fn really_inside(workspace: &Path, path: &Path) -> bool {
    let Ok(root) = fs::canonicalize(workspace) else { return true }; // no workspace yet: nothing to follow
    let mut existing = path;
    while fs::symlink_metadata(existing).is_err() {
        let Some(parent) = existing.parent() else { return false };
        existing = parent;
    }
    // A dangling link doesn't canonicalize: refuse it.
    fs::canonicalize(existing).is_ok_and(|real| real.starts_with(&root))
}

pub fn list(workspace: &Path, rel: &str) -> ToolOutcome {
    let label = if rel.trim().is_empty() || rel.trim() == "." { "the workspace".to_owned() } else { rel.to_owned() };
    let summary = format!("Listed {label}");
    let dir = match resolve(workspace, rel) {
        Ok(d) => d,
        Err(e) => return ToolOutcome::err(summary, e),
    };
    let _ = fs::create_dir_all(workspace);
    let entries = match fs::read_dir(&dir) {
        Ok(e) => e,
        Err(e) => return ToolOutcome::err(summary, format!("cannot list `{rel}`: {e}")),
    };
    let mut lines: Vec<String> = entries
        .filter_map(Result::ok)
        .filter(|e| e.file_name() != OWN_FOLDER)
        .map(|e| {
            let name = e.file_name().to_string_lossy().into_owned();
            match e.metadata() {
                Ok(m) if m.is_dir() => format!("{name}/"),
                Ok(m) => format!("{name}  ({} bytes)", m.len()),
                Err(_) => name,
            }
        })
        .collect();
    lines.sort();
    let total = lines.len();
    lines.truncate(MAX_LIST_ENTRIES);
    let mut output = if total == 0 { "(empty)".to_owned() } else { lines.join("\n") };
    if total > MAX_LIST_ENTRIES {
        output.push_str(&format!("\n… and {} more", total - MAX_LIST_ENTRIES));
    }
    ToolOutcome::ok(format!("{summary} · {total} items"), output)
}

/// The text of a workspace file, or why it can't be read.
fn text_of(path: &Path, rel: &str) -> Result<String, String> {
    let meta = fs::metadata(path).map_err(|e| format!("cannot read `{rel}`: {e}. Use list_files to see what is there"))?;
    if meta.is_dir() {
        return Err(format!("`{rel}` is a folder; use list_files"));
    }
    if meta.len() > MAX_READ_BYTES {
        return Err(format!("`{rel}` is too big to read as text ({} MB); use search_files or run_command", meta.len() / 1024 / 1024));
    }
    let bytes = fs::read(path).map_err(|e| format!("cannot read `{rel}`: {e}"))?;
    String::from_utf8(bytes).map_err(|_| format!("`{rel}` is not a text file"))
}

/// Lines `start`.. of a file, as many as asked for and as fit.
pub fn read(workspace: &Path, rel: &str, start: usize, lines: Option<usize>) -> ToolOutcome {
    let summary = format!("Read {rel}");
    let text = match resolve(workspace, rel).and_then(|p| text_of(&p, rel)) {
        Ok(t) => t,
        Err(e) => return ToolOutcome::err(summary, e),
    };
    let start = start.max(1);
    let total = text.lines().count();
    if start == 1 && lines.is_none() && text.chars().count() <= MAX_READ_CHARS {
        return ToolOutcome::ok(format!("{summary} · {total} lines"), text);
    }
    if start > total {
        return ToolOutcome::err(summary, format!("`{rel}` has only {total} lines"));
    }
    let (mut part, mut used, mut last) = (String::new(), 0, start - 1);
    for line in text.lines().skip(start - 1).take(lines.unwrap_or(usize::MAX).max(1)) {
        let size = line.chars().count() + 1;
        if used + size > MAX_READ_CHARS && last >= start {
            break;
        }
        // One endless line (a minified file) is cut instead of refused.
        part.push_str(&truncate(line, MAX_READ_CHARS));
        part.push('\n');
        used += size;
        last += 1;
    }
    if last < total {
        part.push_str(&format!("\n[lines {start}–{last} of {total}; continue with start_line: {}]", last + 1));
    } else if start > 1 {
        part.push_str(&format!("\n[lines {start}–{last}, the end of the file]"));
    }
    ToolOutcome::ok(format!("{summary} · lines {start}–{last} of {total}"), part)
}

/// Replaces an exact piece of a file.
pub fn edit(workspace: &Path, rel: &str, old: &str, new: &str, all: bool) -> ToolOutcome {
    let summary = format!("Edited {rel}");
    let read = resolve(workspace, rel).and_then(|p| text_of(&p, rel).map(|t| (p, t)));
    let (path, text) = match read {
        Ok(v) => v,
        Err(e) => return ToolOutcome::err(summary, e),
    };
    if old.is_empty() || old == new {
        return ToolOutcome::err(summary, "`old` must be text from the file, and different from `new`");
    }
    // Windows files end lines with \r\n, which the model neither sees nor writes.
    let windows = text.contains("\r\n") && !text.contains(old);
    let fit = |s: &str| if windows { s.replace("\r\n", "\n").replace('\n', "\r\n") } else { s.to_owned() };
    let (old, new) = (fit(old), fit(new));
    let found = text.matches(&old).count();
    if found == 0 {
        let squeeze = |s: &str| s.split_whitespace().collect::<Vec<_>>().join(" ");
        let hint = if squeeze(&text).contains(&squeeze(&old)) {
            "it is there with different spaces or line breaks: copy it exactly"
        } else {
            "read the file again, it may have changed"
        };
        return ToolOutcome::err(summary, format!("`old` was not found in `{rel}`; {hint}"));
    }
    if found > 1 && !all {
        return ToolOutcome::err(summary, format!("`old` appears {found} times in `{rel}`; add the lines around it to make it unique, or set all=true"));
    }
    match fs::write(&path, text.replace(&old, &new)) {
        Ok(()) => ToolOutcome::ok(
            if found > 1 { format!("{summary} · {found} places") } else { summary },
            format!("Changed {found} place{} in `{rel}`.", if found == 1 { "" } else { "s" }),
        ),
        Err(e) => ToolOutcome::err(summary, format!("cannot write `{rel}`: {e}")),
    }
}

/// Finds text in the workspace's files.
pub fn search(workspace: &Path, rel: &str, text: &str, regex: bool) -> ToolOutcome {
    let summary = format!("Searched the files for “{}”", truncate(text, 40));
    let root = match resolve(workspace, rel) {
        Ok(p) => p,
        Err(e) => return ToolOutcome::err(summary, e),
    };
    let pattern = if regex { text.to_owned() } else { regex::escape(text) };
    let pattern = match regex::RegexBuilder::new(&pattern).case_insensitive(true).size_limit(1 << 20).build() {
        Ok(p) => p,
        Err(e) => return ToolOutcome::err(summary, format!("not a valid regular expression: {e}")),
    };
    let (mut hits, mut total, mut files, mut seen) = (Vec::new(), 0, 0, 0);
    // Files named like it: often the file itself is what's looked for.
    let mut named = Vec::new();
    let mut todo = vec![root];
    while let Some(path) = todo.pop() {
        // Links are not followed: they may lead out of the workspace.
        let Ok(meta) = fs::symlink_metadata(&path) else { continue };
        if meta.is_dir() {
            let mut inside: Vec<PathBuf> = fs::read_dir(&path).into_iter().flatten().filter_map(Result::ok).map(|e| e.path()).collect();
            inside.retain(|p| p.file_name().is_none_or(|n| !SKIP_FOLDERS.iter().any(|s| n == *s)));
            inside.sort_by(|a, b| b.cmp(a));
            todo.extend(inside);
            continue;
        }
        seen += 1;
        if seen > MAX_SEARCH_FILES {
            break;
        }
        let name = path.strip_prefix(workspace).unwrap_or(&path).to_string_lossy().replace('\\', "/");
        if named.len() < 20 && pattern.is_match(&name) {
            named.push(format!("{name} (the file's name)"));
        }
        if !meta.is_file() || meta.len() > MAX_READ_BYTES {
            continue;
        }
        let Some(content) = fs::read(&path).ok().and_then(|b| String::from_utf8(b).ok()) else { continue };
        let before = total;
        for (i, line) in content.lines().enumerate().filter(|(_, l)| pattern.is_match(l)) {
            total += 1;
            if hits.len() < MAX_SEARCH_HITS {
                let line: String = line.trim().chars().take(200).collect();
                hits.push(format!("{name}:{}: {line}", i + 1));
            }
        }
        files += usize::from(total > before);
    }
    if total == 0 && named.is_empty() {
        return ToolOutcome::ok(format!("{summary} · nothing"), "Nothing found.");
    }
    if total > hits.len() {
        hits.push(format!("… and {} more; search a smaller folder or something more specific", total - hits.len()));
    }
    let found = match (total, named.len()) {
        (0, 1) => "1 file by name".to_owned(),
        (0, n) => format!("{n} files by name"),
        _ => format!("{total} in {files} file{}", if files == 1 { "" } else { "s" }),
    };
    named.extend(hits);
    ToolOutcome::ok(format!("{summary} · {found}"), named.join("\n"))
}

pub fn write(workspace: &Path, rel: &str, content: &str) -> ToolOutcome {
    let summary = format!("Wrote {rel}");
    if content.len() > MAX_WRITE_BYTES {
        return ToolOutcome::err(summary, format!("content is too large (max {MAX_WRITE_BYTES} bytes)"));
    }
    let path = match resolve(workspace, rel) {
        Ok(p) if p != workspace => p,
        Ok(_) => return ToolOutcome::err(summary, "a file name is required"),
        Err(e) => return ToolOutcome::err(summary, e),
    };
    if let Some(parent) = path.parent() {
        if let Err(e) = fs::create_dir_all(parent) {
            return ToolOutcome::err(summary, format!("cannot create folder: {e}"));
        }
    }
    match fs::write(&path, content) {
        Ok(()) => ToolOutcome::ok(format!("{summary} · {} bytes", content.len()), format!("Saved `{rel}` ({} bytes).", content.len())),
        Err(e) => ToolOutcome::err(summary, format!("cannot write `{rel}`: {e}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_ws() -> PathBuf {
        let dir = std::env::temp_dir().join(format!("iris-ws-{}", uuid::Uuid::new_v4().simple()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn paths_stay_inside() {
        let ws = Path::new("C:/ws");
        assert!(resolve(ws, "notes/a.txt").is_ok());
        assert!(resolve(ws, "./a.txt").is_ok());
        assert!(resolve(ws, "../secret.txt").is_err());
        assert!(resolve(ws, "notes/../../x").is_err());
        assert!(resolve(ws, "/etc/passwd").is_err());
        assert!(resolve(ws, "C:\\Windows\\win.ini").is_err());
    }

    #[test]
    fn write_read_list() {
        let ws = temp_ws();
        assert!(write(&ws, "notes/todo.md", "# Todo\n- one").ok);
        let r = read(&ws, "notes/todo.md", 1, None);
        assert!(r.ok);
        assert!(r.output.contains("- one"));
        let l = list(&ws, "");
        assert!(l.output.contains("notes/"), "{}", l.output);
        assert!(!read(&ws, "missing.txt", 1, None).ok);
        assert!(!write(&ws, "../evil.txt", "x").ok);
        let _ = fs::remove_dir_all(&ws);
    }

    #[test]
    fn long_files_are_read_in_parts() {
        let ws = temp_ws();
        let text: String = (1..=4000).map(|n| format!("this is line {n}\n")).collect();
        assert!(write(&ws, "log.txt", &text).ok);
        let (mut start, mut all) = (1, String::new());
        for _ in 0..20 {
            let r = read(&ws, "log.txt", start, None);
            assert!(r.ok && r.output.chars().count() < 16_000);
            let (part, note) = r.output.rsplit_once("\n[").unwrap();
            all.push_str(part);
            match note.split("start_line: ").nth(1) {
                Some(next) => start = next.trim_end_matches(']').parse().unwrap(),
                None => break,
            }
        }
        assert_eq!(all, text, "the parts add up to the whole file");
        assert!(read(&ws, "log.txt", 3999, Some(1)).output.starts_with("this is line 3999\n"));
        assert!(!read(&ws, "log.txt", 5000, None).ok);
        let _ = fs::remove_dir_all(&ws);
    }

    #[test]
    fn edits_only_what_is_meant() {
        let ws = temp_ws();
        fs::write(ws.join("a.html"), "<h1>Hi</h1>\r\n<p>one</p>\r\n<p>one</p>\r\n").unwrap();
        // Written with \n by the model, found in a file with \r\n, and the file keeps its line ends.
        assert!(edit(&ws, "a.html", "<h1>Hi</h1>\n<p>one</p>", "<h1>Hello</h1>\n<p>1</p>", false).ok);
        assert_eq!(fs::read_to_string(ws.join("a.html")).unwrap(), "<h1>Hello</h1>\r\n<p>1</p>\r\n<p>one</p>\r\n");
        assert!(edit(&ws, "a.html", "<p>", "<li>", false).output.contains("2 times"));
        assert!(edit(&ws, "a.html", "<p>", "<li>", true).ok);
        assert!(edit(&ws, "a.html", "<h1>  Hello</h1>", "x", false).output.contains("read the file again"));
        assert!(edit(&ws, "a.html", "<h1>Hello</h1> <li>1</p>", "x", false).output.contains("different spaces"));
        assert!(!edit(&ws, "missing.html", "a", "b", false).ok);
        let _ = fs::remove_dir_all(&ws);
    }

    #[test]
    fn finds_text_in_files() {
        let ws = temp_ws();
        write(&ws, "src/app.js", "const Port = 80;\nstart(port)");
        write(&ws, "readme.md", "nothing here");
        write(&ws, "node_modules/x/i.js", "port");
        write(&ws, ".iris/output/old.txt", "port");
        let r = search(&ws, "", "PORT", false);
        assert_eq!(r.output, "src/app.js:1: const Port = 80;\nsrc/app.js:2: start(port)");
        assert_eq!(search(&ws, "readme.md", "port", false).output, "Nothing found.");
        // By name too.
        let r = search(&ws, "", "APP.js", false);
        assert_eq!((r.output.as_str(), r.summary.ends_with("1 file by name")), ("src/app.js (the file's name)", true));
        assert_eq!(search(&ws, "", r"port\)$", true).output, "src/app.js:2: start(port)");
        assert!(!search(&ws, "", "(", true).ok && !search(&ws, "../", "x", false).ok);
        assert!(!list(&ws, "").output.contains(".iris"));
        let _ = fs::remove_dir_all(&ws);
    }

    #[test]
    fn links_out_of_the_workspace_are_refused() {
        let ws = temp_ws();
        let outside = temp_ws();
        fs::write(outside.join("secret.txt"), "s3cret").unwrap();
        // A directory junction needs no admin rights on Windows (unlike symlinks).
        #[cfg(windows)]
        let made = std::process::Command::new("cmd")
            .args(["/C", "mklink", "/J"])
            .arg(ws.join("door"))
            .arg(&outside)
            .output()
            .is_ok_and(|o| o.status.success());
        #[cfg(unix)]
        let made = std::os::unix::fs::symlink(&outside, ws.join("door")).is_ok();
        if made {
            assert!(!read(&ws, "door/secret.txt", 1, None).ok);
            assert!(!edit(&ws, "door/secret.txt", "s3cret", "x", false).ok);
            assert!(!search(&ws, "", "s3cret", false).output.contains("secret.txt"));
            assert!(!write(&ws, "door/new.txt", "x").ok);
            assert!(!list(&ws, "door").ok);
            assert!(!outside.join("new.txt").exists());
        }
        assert!(write(&ws, "fresh/dir/ok.txt", "x").ok, "new folders inside still work");
        let _ = fs::remove_dir(ws.join("door")); // removes the link, not its target
        let _ = fs::remove_dir_all(&ws);
        let _ = fs::remove_dir_all(&outside);
    }
}
