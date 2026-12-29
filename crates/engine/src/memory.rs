//! An agent's markdown files, in `agents/<id>/` under the data dir:
//!
//! - `SOUL.md`: who the agent is and how it behaves (its instructions). Kept
//!   in step with the agent's `system_prompt`; edits to the file win.
//! - `MEMORY.md`: the agent's own long-term notes (facts, decisions, how the
//!   user likes things done), one `- entry` per line.
//!
//! Plus `memory/USER.md`, shared by every agent: what they know about the
//! user. Agents change their notes with the `memory` tool; both files go into
//! every system prompt, so they are kept small.
//!
//! What the user has them forget must not come back by itself: `memory/forgotten.json` keeps
//! a mark of each such fact (hashes of its words, never the words), and the `memory` tool
//! refuses to save it again, also in slightly other words, unless the user asked for it.

use std::{fs, path::PathBuf};

use iris_core::{Agent, AgentPatch, Change, MessageRole, Store};
use iris_providers::ToolCall;
use serde::Serialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tracing::warn;

use crate::{api::AppState, tools::ToolOutcome};

/// Size caps (characters), so memory never crowds out the conversation.
pub const MEMORY_LIMIT: usize = 3000;
pub const USER_LIMIT: usize = 2000;

pub fn agent_dir(data_dir: &std::path::Path, agent_id: &str) -> PathBuf {
    data_dir.join("agents").join(agent_id)
}

fn soul_path(data_dir: &std::path::Path, agent_id: &str) -> PathBuf {
    agent_dir(data_dir, agent_id).join("SOUL.md")
}

pub fn memory_path(data_dir: &std::path::Path, agent_id: &str) -> PathBuf {
    agent_dir(data_dir, agent_id).join("MEMORY.md")
}

pub fn user_path(data_dir: &std::path::Path) -> PathBuf {
    data_dir.join("memory").join("USER.md")
}

pub fn read(path: &std::path::Path) -> String {
    fs::read_to_string(path).unwrap_or_default().trim().to_owned()
}

pub fn write(path: &std::path::Path, text: &str) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?;
    }
    // Whole or not at all: this is what an agent knows.
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, format!("{}\n", text.trim()))?;
    fs::rename(&tmp, path)
}

/// Changes to memory go one at a time (USER.md is shared by all agents).
static ONE: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// The file behind a target: "user", or an agent's id.
pub fn path_of(data_dir: &std::path::Path, target: &str) -> PathBuf {
    if target == "user" { user_path(data_dir) } else { memory_path(data_dir, target) }
}

/// What is remembered in a file, one entry per line.
pub fn entries(path: &std::path::Path) -> Vec<String> {
    read(path).lines().map(|l| l.trim().trim_start_matches("- ").trim().to_owned()).filter(|l| !l.is_empty()).collect()
}

fn as_text(entries: &[String]) -> String {
    entries.iter().map(|e| format!("- {e}")).collect::<Vec<_>>().join("\n")
}

/// Takes `out` out of a memory and puts `in_` in its place (undo). `Err(None)`: `out` is no
/// longer there as it was, and `force` is off.
pub fn swap(data_dir: &std::path::Path, target: &str, out: &[String], in_: &[String], force: bool) -> Result<(), Option<String>> {
    let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
    let path = path_of(data_dir, target);
    let mut now = entries(&path);
    if !force && out.iter().any(|e| !now.contains(e)) {
        return Err(None);
    }
    let at = out.iter().filter_map(|e| now.iter().position(|x| x == e)).min();
    now.retain(|e| !out.contains(e));
    let at = at.unwrap_or(now.len()).min(now.len());
    for e in in_.iter().rev().filter(|e| !now.contains(e)).cloned().collect::<Vec<_>>() {
        now.insert(at, e);
    }
    let text = as_text(&now);
    let limit = if target == "user" { USER_LIMIT } else { MEMORY_LIMIT };
    if !in_.is_empty() && text.chars().count() > limit {
        return Err(Some("the memory is full; remove something first".into()));
    }
    write(&path, &text).map_err(|e| Some(e.to_string()))?;
    // It is the user who undoes: what they take out must not come back by itself.
    forget(data_dir, &out.iter().filter(|e| !now.contains(e)).cloned().collect::<Vec<_>>(), &now);
    Ok(())
}

// ---- forgotten facts ----------------------------------------------------

/// How many forgotten facts are marked; the oldest go first.
const MARKS: usize = 400;

/// Words that say nothing about what a fact is about.
const FILLER: &[&str] = &[
    "user", "users", "the", "and", "that", "their", "they", "them", "with", "has", "have", "was", "are", "for", "his", "her", "she",
    "χρήστης", "χρήστη", "και", "του", "της", "τον", "την", "στη", "στο", "στην", "στον", "που", "για", "είναι", "έχει",
];

/// A fact's words as short hashes: enough to know it again, not to read it.
fn mark(text: &str) -> Vec<String> {
    let words = text.to_lowercase();
    let words = words.split(|c: char| !c.is_alphanumeric()).filter(|w| w.chars().count() > 2 || w.chars().any(|c| c.is_ascii_digit()));
    let mut out: Vec<String> =
        words.filter(|w| !FILLER.contains(w)).map(|w| hex::encode(&Sha256::digest(w.as_bytes())[..6])).collect();
    out.sort();
    out.dedup();
    out
}

/// Whether `new` says what `old` said: mostly the same words, or all of them and little more.
fn same_fact(old: &[String], new: &[String]) -> bool {
    let common = new.iter().filter(|w| old.contains(w)).count();
    let (all, less) = (old.len() + new.len(), old.len().min(new.len()));
    common > 0 && (common * 20 >= all * 7 || (less >= 2 && common == less))
}

fn marks_path(data_dir: &std::path::Path) -> PathBuf {
    data_dir.join("memory").join("forgotten.json")
}

fn marks(data_dir: &std::path::Path) -> Vec<Vec<String>> {
    fs::read(marks_path(data_dir)).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

fn save_marks(data_dir: &std::path::Path, mut list: Vec<Vec<String>>) {
    list.drain(..list.len().saturating_sub(MARKS));
    let text = serde_json::to_string(&list).unwrap_or_default();
    if let Err(e) = write(&marks_path(data_dir), &text) {
        warn!("can't save what to keep forgotten: {e}");
    }
}

/// The user had `gone` taken out of a memory, and has `there` in it: the first stay
/// forgotten (whichever agent hears them again), the second may be known.
fn forget(data_dir: &std::path::Path, gone: &[String], there: &[String]) {
    let known: Vec<_> = there.iter().map(|t| mark(t)).collect();
    let mut list = marks(data_dir);
    let before = list.clone();
    list.retain(|m| !known.iter().any(|k| same_fact(m, k)));
    for m in gone.iter().map(|t| mark(t)).filter(|m| !m.is_empty()) {
        if !list.contains(&m) && !known.iter().any(|k| same_fact(&m, k)) {
            list.push(m);
        }
    }
    if list != before {
        save_marks(data_dir, list);
    }
}

fn is_forgotten(data_dir: &std::path::Path, text: &str) -> bool {
    let new = mark(text);
    marks(data_dir).iter().any(|m| same_fact(m, &new))
}

pub fn forgotten(data_dir: &std::path::Path) -> usize {
    marks(data_dir).len()
}

/// Agents may learn again what was forgotten.
pub fn clear_forgotten(data_dir: &std::path::Path) {
    let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
    let _ = fs::remove_file(marks_path(data_dir));
}

// ---- what the user sees and changes --------------------------------------

/// Something remembered, and where it came from.
#[derive(Serialize)]
pub struct Entry {
    pub text: String,
    /// When it was saved or last changed; `None` if that was before I.R.I.S. kept track.
    at: Option<i64>,
    /// The agent that saved it ("" if the user wrote it) and the chat it did so in.
    agent_id: String,
    thread_id: String,
    message_id: String,
    /// The user wrote or changed it.
    edited: bool,
}

fn side(json: &str) -> (String, Vec<String>) {
    let v: Value = serde_json::from_str(json).unwrap_or(Value::Null);
    let texts = v["entries"].as_array().into_iter().flatten().filter_map(|e| e.as_str().map(str::to_owned)).collect();
    (v["target"].as_str().unwrap_or_default().to_owned(), texts)
}

/// Everything in a memory with its source, in the order agents read it.
pub fn list(store: &Store, data_dir: &std::path::Path, target: &str) -> Vec<Entry> {
    // Newest first. An undone change took its entries away again; if one is there, it is
    // from an older change.
    let changes: Vec<_> = store.list_changes(Some("memory"), u32::MAX).unwrap_or_default();
    let changes: Vec<(&Change, Vec<String>, Vec<String>)> = changes
        .iter()
        .filter(|c| c.undone_at.is_none())
        .filter_map(|c| {
            let (of, new) = side(&c.after);
            (of == target).then(|| (c, side(&c.before).1, new))
        })
        .collect();
    let source = |text: String| {
        let mut e = Entry { text, at: None, agent_id: String::new(), thread_id: String::new(), message_id: String::new(), edited: false };
        let mut looking = e.text.clone();
        for (c, old, new) in &changes {
            if !new.contains(&looking) {
                continue;
            }
            e.at = e.at.or(Some(c.created_at));
            if !c.agent_id.is_empty() {
                (e.agent_id, e.thread_id, e.message_id) = (c.agent_id.clone(), c.thread_id.clone(), c.message_id.clone());
                break;
            }
            // The user reworded it: the chat it came from is further back.
            e.edited = true;
            match (old.as_slice(), new.len()) {
                ([was], 1) => looking = was.clone(),
                _ => break,
            }
        }
        e
    };
    entries(&path_of(data_dir, target)).into_iter().map(source).collect()
}

/// The user's own change to a memory: `now` in place of what is there. It can be undone like
/// an agent's. What is taken out stays forgotten.
fn user_change(st: &AppState, target: &str, now: Vec<String>, title: &str) -> Result<Option<String>, String> {
    let path = path_of(&st.data_dir, target);
    let was = entries(&path);
    let limit = if target == "user" { USER_LIMIT } else { MEMORY_LIMIT };
    let text = as_text(&now);
    if text.chars().count() > limit && text.chars().count() > as_text(&was).chars().count() {
        return Err(format!("this memory holds {limit} characters; forget something first"));
    }
    let gone: Vec<_> = was.iter().filter(|e| !now.contains(e)).cloned().collect();
    let new: Vec<_> = now.iter().filter(|e| !was.contains(e)).cloned().collect();
    if was != now {
        write(&path, &text).map_err(|e| e.to_string())?;
    }
    if gone.is_empty() && new.is_empty() {
        return Ok(None);
    }
    forget(&st.data_dir, &gone, &now);
    let of = |entries: &[String]| json!({ "target": target, "entries": entries });
    Ok(crate::undo::by_user(st, "memory", title, of(&gone), of(&new)))
}

/// The page's buttons: `old` and `new` rewords an entry, only `old` forgets it, only `new`
/// adds one. Returns the change, for Undo.
pub fn edit(st: &AppState, target: &str, old: &str, new: &str) -> Result<Option<String>, String> {
    let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
    let (old, new) = (old.trim(), new.split_whitespace().collect::<Vec<_>>().join(" "));
    let new = new.trim_start_matches("- ").to_owned();
    let mut now = entries(&path_of(&st.data_dir, target));
    let at = now.iter().position(|e| e == old);
    if !old.is_empty() && at.is_none() {
        return Err("this was changed meanwhile; look again".into());
    }
    let short = |t: &str| crate::tools::truncate(t, 60);
    let title = match (at, new.is_empty()) {
        (Some(i), true) => {
            now.remove(i);
            format!("Forgot “{}”", short(old))
        }
        (Some(i), false) => {
            now[i] = new.clone();
            format!("Reworded “{}”", short(&new))
        }
        (None, false) => {
            now.push(new.clone());
            format!("Added “{}”", short(&new))
        }
        (None, true) => return Err("there is nothing to save".into()),
    };
    let mut seen = Vec::new();
    now.retain(|e| !seen.contains(e) && { seen.push(e.clone()); true });
    user_change(st, target, now, &title)
}

/// The whole text, edited at once (older apps).
pub fn put_text(st: &AppState, target: &str, text: &str) -> Result<(), String> {
    let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
    let now = text.lines().map(|l| l.trim().trim_start_matches("- ").trim().to_owned()).filter(|l| !l.is_empty()).collect();
    user_change(st, target, now, "Edited what is remembered").map(|_| ())
}

/// Writes an agent's SOUL.md from its instructions.
pub fn save_soul(data_dir: &std::path::Path, agent: &Agent) {
    if let Err(e) = write(&soul_path(data_dir, &agent.id), &agent.system_prompt) {
        warn!("writing SOUL.md for {}: {e}", agent.name);
    }
}

/// On start: a SOUL.md edited by hand updates the agent; otherwise the file
/// is (re)written from the agent's instructions.
pub fn sync_souls(store: &Store, data_dir: &std::path::Path) -> anyhow::Result<()> {
    for agent in store.list_agents()? {
        let path = soul_path(data_dir, &agent.id);
        let file = read(&path);
        if path.exists() && file != agent.system_prompt.trim() {
            store.update_agent(&agent.id, AgentPatch { system_prompt: Some(file), ..Default::default() })?;
        } else if !path.exists() {
            save_soul(data_dir, &agent);
        }
    }
    Ok(())
}

/// Removes an agent's files along with the agent.
pub fn remove_agent_files(data_dir: &std::path::Path, agent_id: &str) {
    let _ = fs::remove_dir_all(agent_dir(data_dir, agent_id));
}

/// The memory part of an agent's system prompt.
pub fn prompt_section(data_dir: &std::path::Path, agent: &Agent) -> String {
    let memory = read(&memory_path(data_dir, &agent.id));
    let user = read(&user_path(data_dir));
    let mut out = String::from(
        "\n\nLong-term memory (persists across chats). Save what will matter later with the memory tool: \
         target \"user\" for facts about the user, \"memory\" for your own notes. Short entries; nothing temporary.",
    );
    out.push_str(&format!(
        "\n\nUSER.md (shared by all agents):\n{}",
        if user.is_empty() { "(empty)".into() } else { user }
    ));
    out.push_str(&format!(
        "\n\nMEMORY.md (yours):\n{}",
        if memory.is_empty() { "(empty)".into() } else { memory }
    ));
    out
}

/// Whether this reply answers something the user wrote themself (not a routine or a teammate).
fn user_wrote(st: &AppState, thread_id: &str) -> bool {
    let last = st.store.latest_messages(thread_id, 12, None).unwrap_or_default().0.into_iter().rev().find(|m| m.role == MessageRole::User);
    last.is_some_and(|m| !crate::api::from_engine(&m.content))
}

/// The `memory` tool: add, replace or remove an entry in MEMORY.md or USER.md. `tainted`: the
/// reply has read web pages or mail, so what it says the user asked for doesn't count.
pub fn run(st: &AppState, agent: &Agent, thread_id: &str, call: &ToolCall, tainted: bool) -> ToolOutcome {
    let args: Value = serde_json::from_str(if call.arguments.trim().is_empty() { "{}" } else { &call.arguments })
        .unwrap_or(Value::Null);
    let s = |k: &str| args[k].as_str().map(str::trim).filter(|v| !v.is_empty()).map(str::to_owned);
    let target = s("target").unwrap_or_else(|| "memory".into());
    let (path, limit, label) = if target == "user" {
        (user_path(&st.data_dir), USER_LIMIT, "USER.md")
    } else {
        (memory_path(&st.data_dir, &agent.id), MEMORY_LIMIT, "MEMORY.md")
    };
    let _one = ONE.lock().unwrap_or_else(|p| p.into_inner());
    let mut entries = entries(&path);
    let err = |summary: &str, e: String| ToolOutcome { ok: false, output: format!("Error: {e}"), summary: summary.to_owned() };
    let find = |entries: &[String], needle: &str| {
        let n = needle.to_lowercase();
        entries.iter().position(|e| e.to_lowercase().contains(&n))
    };
    let asked = args["user_asked"].as_bool() == Some(true) && !tainted && user_wrote(st, thread_id);
    let known_before = entries.clone();
    if let Some(text) = s("content").filter(|t| s("action").as_deref() != Some("remove") && !asked && is_forgotten(&st.data_dir, t)) {
        return err(
            &format!("Not saved: you had this forgotten (“{}”)", crate::tools::truncate(&text, 60)),
            "the user had I.R.I.S. forget this, so it stays out of memory. Don't rephrase it to save it anyway and don't bring it up. \
             Only if the user, in their latest message, asks you to remember it: repeat the call with user_asked true."
                .into(),
        );
    }
    let (summary, done) = match s("action").as_deref().unwrap_or("add") {
        "add" => {
            let Some(text) = s("content") else { return err("Saving to memory failed", "`content` is required".into()) };
            let text = text.replace('\n', " ");
            if entries.iter().any(|e| e.eq_ignore_ascii_case(&text)) {
                return ToolOutcome { ok: true, output: "Already saved.".into(), summary: format!("Already in {label}") };
            }
            entries.push(text.clone());
            (format!("Saved to {label}: “{}”", crate::tools::truncate(&text, 60)), true)
        }
        "replace" => {
            let (Some(old), Some(text)) = (s("old"), s("content")) else {
                return err("Updating memory failed", "`old` (part of the entry) and `content` are required".into());
            };
            let Some(i) = find(&entries, &old) else { return err("Updating memory failed", format!("no entry contains “{old}”")) };
            let text = text.replace('\n', " ");
            entries[i] = text.clone();
            (format!("Updated {label}: “{}”", crate::tools::truncate(&text, 60)), true)
        }
        "remove" => {
            let Some(old) = s("old") else { return err("Removing from memory failed", "`old` (part of the entry) is required".into()) };
            let Some(i) = find(&entries, &old) else { return err("Removing from memory failed", format!("no entry contains “{old}”")) };
            let gone = entries.remove(i);
            (format!("Removed from {label}: “{}”", crate::tools::truncate(&gone, 60)), true)
        }
        other => return err("Memory failed", format!("unknown action {other:?}; use add, replace or remove")),
    };
    let text = as_text(&entries);
    if done && text.chars().count() > limit {
        return err(
            &format!("{label} is full"),
            format!(
                "{label} would be {} characters (limit {limit}). Remove or shorten entries that matter less first, \
                 then try again.",
                text.chars().count()
            ),
        );
    }
    if let Err(e) = write(&path, &text) {
        return err("Saving memory failed", e.to_string());
    }
    if asked {
        let gone: Vec<_> = known_before.into_iter().filter(|e| !entries.contains(e)).collect();
        forget(&st.data_dir, &gone, &entries);
    }
    ToolOutcome {
        ok: true,
        output: format!("{label} now holds {} of {limit} characters.", text.chars().count()),
        summary,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use iris_core::MessageStatus;

    fn call(args: Value) -> ToolCall {
        ToolCall { id: iris_core::new_id(), name: "memory".into(), arguments: args.to_string() }
    }

    fn setup() -> (AppState, Agent, String) {
        let st = crate::compact::tests::state();
        let me = st.store.create_agent(serde_json::from_value(json!({ "name": "Bee" })).unwrap()).unwrap();
        let thread = st.store.create_thread(&me.id, "").unwrap();
        (st, me, thread.id)
    }

    /// As in a reply: the tool, then what it changed.
    fn act(st: &AppState, me: &Agent, thread: &str, args: Value) -> (ToolOutcome, Option<String>) {
        let c = call(args);
        let was = crate::undo::before(st, me, &c).unwrap();
        let out = run(st, me, thread, &c, false);
        let id = out.ok.then(|| crate::undo::after(st, me, thread, "m", &c, &out.summary, was)).flatten();
        (out, id)
    }

    fn says(st: &AppState, thread: &str, text: &str) {
        st.store.insert_message(thread, MessageRole::User, text, MessageStatus::Complete, None).unwrap();
    }

    #[test]
    fn the_same_fact_is_known_again() {
        let same = |a: &str, b: &str| same_fact(&mark(a), &mark(b));
        assert!(same("User lives in Athens", "The user lives in Athens."));
        assert!(same("Lives in Athens, prefers metric units", "lives in athens"));
        assert!(same("Ο χρήστης μένει στην Αθήνα", "Μένει στην Αθήνα"));
        assert!(!same("Likes tea", "Runs a tea shop in Kyoto"));
        assert!(!same("Lives in Athens", "Lives in Patras"));
        assert!(!same("", "anything"));
        assert!(!mark("Lives in Athens").concat().contains("athens"));
    }

    #[tokio::test]
    async fn forgotten_facts_stay_forgotten() {
        let (st, me, t) = setup();
        let add = |text: &str| json!({ "action": "add", "target": "user", "content": text });
        says(&st, &t, "I live in Athens");
        assert!(act(&st, &me, &t, add("Lives in Athens")).0.ok);
        assert!(act(&st, &me, &t, add("Likes green tea")).0.ok);

        let id = edit(&st, "user", "Lives in Athens", "").unwrap().unwrap();
        assert_eq!(forgotten(&st.data_dir), 1);
        let (no, _) = act(&st, &me, &t, add("The user lives in Athens"));
        assert!(!no.ok && no.output.contains("forget"), "{}", no.output);
        // Nor among an agent's own notes.
        assert!(!act(&st, &me, &t, json!({ "action": "add", "target": "memory", "content": "lives in Athens" })).0.ok);

        // Saying the user asked counts only when the user wrote, and nothing from outside was read.
        let mut asked = add("Lives in Athens");
        asked["user_asked"] = json!(true);
        says(&st, &t, "[Routine: News] read the news");
        assert!(!act(&st, &me, &t, asked.clone()).0.ok);
        says(&st, &t, "remember that I live in Athens after all");
        assert!(!run(&st, &me, &t, &call(asked.clone()), true).ok);
        assert!(act(&st, &me, &t, asked).0.ok);
        assert_eq!(forgotten(&st.data_dir), 0);

        // Undoing "forget" lets it be known again; undoing a save keeps it out.
        assert!(edit(&st, "user", "gone meanwhile", "").is_err());
        let gone = edit(&st, "user", "Likes green tea", "").unwrap().unwrap();
        crate::undo::run(&st, &gone, false, false).await.unwrap();
        assert_eq!(forgotten(&st.data_dir), 0);
        let (_, saved) = act(&st, &me, &t, add("Has a dog called Rex"));
        crate::undo::run(&st, &saved.unwrap(), false, false).await.unwrap();
        assert!(!act(&st, &me, &t, add("Has a dog, Rex")).0.ok);
        clear_forgotten(&st.data_dir);
        assert!(act(&st, &me, &t, add("Has a dog, Rex")).0.ok);

        // An agent tidying up forgets nothing; asked by the user, it does.
        assert!(act(&st, &me, &t, json!({ "action": "remove", "target": "user", "old": "Rex" })).0.ok);
        assert_eq!(forgotten(&st.data_dir), 0);
        assert!(act(&st, &me, &t, json!({ "action": "remove", "target": "user", "old": "green", "user_asked": true })).0.ok);
        assert_eq!(forgotten(&st.data_dir), 1);
        let _ = id;
        let _ = fs::remove_dir_all(&*st.data_dir);
    }

    #[tokio::test]
    async fn each_fact_knows_where_it_is_from() {
        let (st, me, t) = setup();
        write(&memory_path(&st.data_dir, &me.id), "- from before").unwrap();
        act(&st, &me, &t, json!({ "action": "add", "target": "memory", "content": "Backups go to disk E" }));
        edit(&st, &me.id, "Backups go to disk E", "Backups go to disk F").unwrap();
        edit(&st, &me.id, "", "- Never  on Sundays").unwrap();
        let seen = || list(&st.store, &st.data_dir, &me.id).into_iter().map(|e| (e.text, e.at.is_some(), e.agent_id, e.thread_id, e.edited)).collect::<Vec<_>>();
        let was = seen();
        assert_eq!(was[0], ("from before".into(), false, "".into(), "".into(), false));
        assert_eq!(was[1], ("Backups go to disk F".into(), true, me.id.clone(), t.clone(), true));
        assert_eq!(was[2], ("Never on Sundays".into(), true, "".into(), "".into(), true));

        // Cleaning up keeps what says where a fact is from, and nothing about forgotten ones.
        act(&st, &me, &t, json!({ "action": "add", "target": "memory", "content": "The code is 1234" }));
        edit(&st, &me.id, "The code is 1234", "").unwrap();
        crate::undo::prune_memory(&st, iris_core::now_ms() + 1);
        assert_eq!(seen(), was);
        let left = st.store.list_changes(None, 100).unwrap();
        assert!(left.iter().all(|c| !format!("{}{}{}", c.title, c.before, c.after).contains("1234")), "{left:?}");

        // Older apps send the whole text.
        put_text(&st, &me.id, "- Backups go to disk F\n- new one").unwrap();
        assert_eq!(entries(&memory_path(&st.data_dir, &me.id)), ["Backups go to disk F", "new one"]);
        assert!(put_text(&st, &me.id, &"long line\n".repeat(400).replace("line", &"x".repeat(50))).is_err());
        let _ = fs::remove_dir_all(&*st.data_dir);
    }
}
