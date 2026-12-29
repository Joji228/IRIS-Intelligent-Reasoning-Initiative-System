//! Undo: puts back what an agent changed with its own tools: files in its folder, memory,
//! skills, settings and routines.
//!
//! Right before such a call runs, [`before`] notes how things are; if it worked, [`after`]
//! compares and saves the difference as a [`Change`]. Old file contents go to `undo/` under
//! the data dir, compressed and named by their hash, for [`KEEP_DAYS`].
//!
//! What a command, a website or a connected service did can't be undone from here, and the
//! apps say so. Undoing is the user's button only: agents have no tool for it.

use std::{
    collections::HashSet,
    fs,
    io::{Read, Write},
    path::{Path, PathBuf},
};

use iris_core::{Agent, Change, Message, Routine};
use iris_providers::ToolCall;
use serde::Serialize;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tracing::warn;

use crate::{api::AppState, events::Event, memory, skills, tools::files};

/// Changes can be undone this long.
pub const KEEP_DAYS: i64 = 30;
/// All old file contents together; the oldest go first.
const MAX_TOTAL: u64 = 300 * 1024 * 1024;
/// Bigger files aren't kept (the file tools don't edit them either).
const MAX_FILE: u64 = 20 * 1024 * 1024;
/// How many the apps list.
const LISTED: u32 = 100;

/// How things were before a call.
pub enum Before {
    File { kind: &'static str, path: String, content: Option<Vec<u8>> },
    Memory { target: String, entries: Vec<String> },
    Settings(Vec<(String, Value)>),
    Routines(Vec<Routine>),
}

fn blobs(data_dir: &Path) -> PathBuf {
    data_dir.join("undo")
}

fn hash(bytes: &[u8]) -> String {
    hex::encode(Sha256::digest(bytes))
}

/// Keeps a file's content; the same content is kept once.
fn keep(data_dir: &Path, bytes: &[u8]) -> std::io::Result<String> {
    let id = hash(bytes);
    let path = blobs(data_dir).join(format!("{id}.gz"));
    if !path.exists() {
        fs::create_dir_all(blobs(data_dir))?;
        let tmp = path.with_extension("tmp");
        let mut gz = flate2::write::GzEncoder::new(fs::File::create(&tmp)?, flate2::Compression::fast());
        gz.write_all(bytes)?;
        gz.finish()?;
        fs::rename(&tmp, &path)?;
    }
    Ok(id)
}

fn kept(data_dir: &Path, id: &str) -> Option<Vec<u8>> {
    let mut bytes = Vec::new();
    let file = fs::File::open(blobs(data_dir).join(format!("{id}.gz"))).ok()?;
    flate2::read::GzDecoder::new(file).take(MAX_FILE + 1).read_to_end(&mut bytes).ok()?;
    (hash(&bytes) == id).then_some(bytes)
}

/// Where a changed file is: in its agent's folder, or a skill. Never anywhere else.
fn file_path(st: &AppState, kind: &str, agent_id: &str, path: &str) -> Result<PathBuf, String> {
    if kind == "skill" {
        return Ok(skills::dir(&st.data_dir).join(skills::slug(path)).join("SKILL.md"));
    }
    files::resolve(&st.data_dir.join("workspaces").join(agent_id), path)
}

/// The content of a file, `Ok(None)` if there is none, `Err` if it can't be kept.
fn content_of(path: &Path) -> Result<Option<Vec<u8>>, String> {
    match fs::metadata(path) {
        Err(_) => Ok(None),
        Ok(m) if !m.is_file() || m.len() > MAX_FILE => Err("too big".into()),
        Ok(_) => fs::read(path).map(Some).map_err(|e| e.to_string()),
    }
}

/// The settings agents can change, each as the request that would set it.
fn settings_now(st: &AppState) -> Vec<(String, Value)> {
    let mut out = Vec::new();
    let mut add = |path: &str, body: Value| out.push((path.to_owned(), body));
    {
        let style = st.style.read().unwrap();
        add("/settings/style", json!({ "preset": if style.preset.is_empty() { "balanced" } else { &style.preset }, "custom": style.custom }));
        let limits = st.limits.read().unwrap();
        add("/settings/limits", json!({ "daily_tokens": limits.daily_tokens, "weekly_tokens": limits.weekly_tokens }));
        let d = st.defaults.read().unwrap();
        add(
            "/settings/fallback",
            json!({ "enabled": d.fallback_enabled, "provider": d.fallback_provider.clone().unwrap_or_default(), "model": d.fallback_model.clone().unwrap_or_default() }),
        );
    }
    add("/settings/reasoning", json!({ "effort": st.default_reasoning() }));
    add("/settings/auto", json!({ "mode": st.default_auto_mode() }));
    if let Some((provider, model)) = st.default_model() {
        add("/settings/model", json!({ "provider": provider, "model": model }));
    }
    if let Ok(cfg) = crate::config::load(&st.data_dir) {
        add("/settings/search", json!({ "provider": cfg.search.provider.unwrap_or_else(|| "auto".into()) }));
    }
    add("/quiet", json!(*st.quiet.read().unwrap()));
    add("/brief", json!(crate::brief::state(st).setting));
    add("/link", json!(*st.link.config.lock().unwrap()));
    for a in st.store.list_agents().unwrap_or_default() {
        add(
            &format!("/agents/{}", a.id),
            json!({
                "name": a.name, "description": a.description, "system_prompt": a.system_prompt, "provider": a.provider, "model": a.model,
                "reasoning_effort": a.reasoning_effort, "tools": a.tools, "auto_approve": a.auto_approve, "auto_full": a.auto_full,
            }),
        );
    }
    out
}

/// Notes how things are, if this call can be undone.
pub fn before(st: &AppState, agent: &Agent, call: &ToolCall) -> Option<Before> {
    let args: Value = serde_json::from_str(&call.arguments).unwrap_or(Value::Null);
    let s = |k: &str| args[k].as_str().unwrap_or_default().trim().to_owned();
    match call.name.as_str() {
        "write_file" | "edit_file" | "save_skill" => {
            let (kind, path) = if call.name == "save_skill" { ("skill", s("name")) } else { ("file", s("path")) };
            let content = content_of(&file_path(st, kind, &agent.id, &path).ok()?).ok()?;
            Some(Before::File { kind, path, content })
        }
        "memory" => {
            let target = if s("target") == "user" { "user".to_owned() } else { agent.id.clone() };
            let entries = memory::entries(&memory::path_of(&st.data_dir, &target));
            Some(Before::Memory { target, entries })
        }
        "change_setting" | "switch_model" => Some(Before::Settings(settings_now(st))),
        "create_routine" | "delete_routine" => Some(Before::Routines(st.store.list_routines().ok()?)),
        _ => None,
    }
}

/// What is in `a` and not in `b`.
fn missing<T: PartialEq + Clone>(a: &[T], b: &[T]) -> Vec<T> {
    a.iter().filter(|x| !b.contains(x)).cloned().collect()
}

/// Saves what the call changed. Returns the change's id, if there is something to undo.
pub fn after(st: &AppState, agent: &Agent, thread_id: &str, message_id: &str, call: &ToolCall, title: &str, was: Before) -> Option<String> {
    let (kind, before, after) = match was {
        Before::File { kind, path, content } => {
            let now = content_of(&file_path(st, kind, &agent.id, &path).ok()?).ok()??;
            if content.as_ref() == Some(&now) {
                return None;
            }
            let old = match &content {
                Some(bytes) => Some(keep(&st.data_dir, bytes).map_err(|e| warn!("can't keep the old {path}: {e}")).ok()?),
                None => None,
            };
            (kind, json!({ "path": path, "hash": old }), json!({ "path": path, "hash": hash(&now) }))
        }
        Before::Memory { target, entries } => {
            let now = memory::entries(&memory::path_of(&st.data_dir, &target));
            let (gone, new) = (missing(&entries, &now), missing(&now, &entries));
            if gone.is_empty() && new.is_empty() {
                return None;
            }
            ("memory", json!({ "target": target, "entries": gone }), json!({ "target": target, "entries": new }))
        }
        Before::Settings(old) => {
            let now = settings_now(st);
            // Only the fields that changed, so undoing doesn't touch the rest.
            let (mut from, mut to) = (serde_json::Map::new(), serde_json::Map::new());
            for (path, was) in old {
                let Some((_, is)) = now.iter().find(|(p, _)| *p == path) else { continue };
                if *is == was {
                    continue;
                }
                let agent_patch = path.starts_with("/agents/");
                let part = |v: &Value| -> Value {
                    let fields = v.as_object().into_iter().flatten();
                    fields.filter(|(k, _)| !agent_patch || was[k.as_str()] != is[k.as_str()]).map(|(k, v)| (k.clone(), v.clone())).collect::<serde_json::Map<_, _>>().into()
                };
                from.insert(path.clone(), part(&was));
                to.insert(path, part(is));
            }
            if from.is_empty() {
                return None;
            }
            ("setting", Value::Object(from), Value::Object(to))
        }
        Before::Routines(old) => {
            let now = st.store.list_routines().ok()?;
            // Which exist, not their last run: another one may have run meanwhile.
            let ids = |list: &[Routine]| list.iter().map(|r| r.id.clone()).collect::<Vec<_>>();
            let (had, have) = (ids(&old), ids(&now));
            let gone: Vec<_> = old.into_iter().filter(|r| !have.contains(&r.id)).collect();
            let new: Vec<_> = now.into_iter().filter(|r| !had.contains(&r.id)).collect();
            if gone.is_empty() && new.is_empty() {
                return None;
            }
            ("routine", json!(gone), json!(new))
        }
    };
    save(st, kind, title, before, after, [&agent.id, thread_id, message_id, &call.id])
}

/// Saves what the user changed themself, so they can undo that too.
pub fn by_user(st: &AppState, kind: &str, title: &str, before: Value, after: Value) -> Option<String> {
    save(st, kind, title, before, after, [""; 4])
}

fn save(st: &AppState, kind: &str, title: &str, before: Value, after: Value, [agent, thread, message, call]: [&str; 4]) -> Option<String> {
    let change = Change {
        id: iris_core::new_id(),
        kind: kind.into(),
        agent_id: agent.into(),
        thread_id: thread.into(),
        message_id: message.into(),
        call_id: call.into(),
        title: title.into(),
        before: before.to_string(),
        after: after.to_string(),
        created_at: iris_core::now_ms(),
        undone_at: None,
    };
    match st.store.add_change(&change) {
        Ok(()) => {
            st.emit(Event::ChangesChanged);
            Some(change.id)
        }
        Err(e) => {
            warn!("can't save what was changed: {e}");
            None
        }
    }
}

/// Why something can't be undone.
#[derive(Debug, PartialEq)]
pub enum Fail {
    /// It was changed again since; the user may still want it.
    Changed(String),
    No(String),
}

impl From<String> for Fail {
    fn from(e: String) -> Self {
        Fail::No(e)
    }
}

/// Undoes a change, or makes it again (`redo`). `force`: also if things changed since.
pub async fn run(st: &AppState, id: &str, redo: bool, force: bool) -> Result<Change, Fail> {
    static ONE: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());
    let _one = ONE.lock().await;
    let internal = |e: iris_core::store::Error| Fail::No(e.to_string());
    let change = st.store.get_change(id).map_err(internal)?.ok_or_else(|| Fail::No("this can no longer be undone".into()))?;
    if change.undone_at.is_some() != redo {
        return Ok(change); // pressed twice, or on two devices
    }
    if !change.message_id.is_empty() && st.is_reply_running(&change.thread_id, &change.message_id) {
        return Err(Fail::No("the agent is still working on this; wait until it is done, or stop it".into()));
    }
    let parse = |s: &str| serde_json::from_str::<Value>(s).unwrap_or(Value::Null);
    let (before, after) = (parse(&change.before), parse(&change.after));
    let (from, to) = if redo { (&before, &after) } else { (&after, &before) };
    let there = apply(st, &change, from, to, force).await?;
    // Undoing something that was changed since: putting it back brings that newest state.
    let after = if redo { after } else { there };
    let undone_at = (!redo).then(iris_core::now_ms);
    st.store.set_change_undone(id, undone_at, &after.to_string()).map_err(internal)?;
    mark(st, &change, !redo);
    st.emit(Event::ChangesChanged);
    Ok(Change { undone_at, after: after.to_string(), ..change })
}

/// Shows it in the chat, on the step that made the change (the model sees it there too).
fn mark(st: &AppState, change: &Change, undone: bool) {
    let Ok(Some(Message { mut rounds, .. })) = st.store.get_message(&change.message_id) else { return };
    let mut found = false;
    for step in rounds.iter_mut().flat_map(|r| r.tools.iter_mut()).filter(|s| s.change_id.as_deref() == Some(&change.id)) {
        step.undone = undone;
        found = true;
    }
    if !found || st.store.save_rounds(&change.message_id, &rounds).is_err() {
        return;
    }
    crate::chat::lighten(&mut rounds);
    st.emit(Event::MessageProgress { thread_id: change.thread_id.clone(), message_id: change.message_id.clone(), rounds });
}

const CHANGED: &str = "it was changed again since then";

/// Takes things from one state to the other. Returns what was there.
async fn apply(st: &AppState, change: &Change, from: &Value, to: &Value, force: bool) -> Result<Value, Fail> {
    let gone = |list: &Value| list.as_array().cloned().unwrap_or_default();
    match change.kind.as_str() {
        "file" | "skill" => {
            let rel = from["path"].as_str().unwrap_or_default();
            let path = file_path(st, &change.kind, &change.agent_id, rel)?;
            let now = content_of(&path)?;
            let now_hash = now.as_deref().map(hash);
            if now_hash.as_deref() != from["hash"].as_str() && !force {
                return Err(Fail::Changed(if now.is_none() { "the file is no longer there".into() } else { CHANGED.into() }));
            }
            let wanted = match to["hash"].as_str() {
                Some(id) => Some(kept(&st.data_dir, id).ok_or_else(|| Fail::No("the old file is no longer kept".into()))?),
                None => None,
            };
            // What is there now can be brought back too.
            if let Some(bytes) = &now {
                keep(&st.data_dir, bytes).map_err(|e| e.to_string())?;
            }
            match wanted {
                Some(bytes) => {
                    if let Some(folder) = path.parent() {
                        fs::create_dir_all(folder).map_err(|e| e.to_string())?;
                    }
                    fs::write(&path, bytes).map_err(|e| format!("can't write the file: {e}"))?;
                }
                None if now.is_some() => {
                    fs::remove_file(&path).map_err(|e| format!("can't remove the file: {e}"))?;
                    if change.kind == "skill" {
                        let _ = path.parent().map(fs::remove_dir);
                    }
                }
                None => {}
            }
            Ok(json!({ "path": rel, "hash": now_hash }))
        }
        "memory" => {
            let target = from["target"].as_str().unwrap_or_default();
            let texts = |v: &Value| gone(&v["entries"]).iter().filter_map(|e| e.as_str().map(str::to_owned)).collect::<Vec<_>>();
            memory::swap(&st.data_dir, target, &texts(from), &texts(to), force).map_err(|e| match e {
                None => Fail::Changed(CHANGED.into()),
                Some(e) => Fail::No(e),
            })?;
            Ok(from.clone())
        }
        "setting" => {
            let now = settings_now(st);
            let (from, to) = (from.as_object().cloned().unwrap_or_default(), to.as_object().cloned().unwrap_or_default());
            let is = |path: &str, key: &str| now.iter().find(|(p, _)| p == path).map(|(_, v)| v[key].clone());
            if !force && from.iter().any(|(p, body)| body.as_object().into_iter().flatten().any(|(k, v)| is(p, k).as_ref() != Some(v))) {
                return Err(Fail::Changed(CHANGED.into()));
            }
            for (path, body) in to {
                let method = if path.starts_with("/agents/") { "PATCH" } else { "PUT" };
                crate::settings::api(st, method, &path, Some(body)).await?;
            }
            Ok(Value::Object(from))
        }
        "routine" => {
            for r in gone(from) {
                st.store.delete_routine(r["id"].as_str().unwrap_or_default()).map_err(|e| e.to_string())?;
            }
            for r in gone(to) {
                let mut r: Routine = serde_json::from_value(r).map_err(|e| e.to_string())?;
                if st.store.get_agent(&r.agent_id).ok().flatten().is_none() {
                    return Err(Fail::No("its agent no longer exists".into()));
                }
                r.next_run = crate::routines::next_run(&r.schedule, chrono::Local::now())?;
                r.enabled &= r.next_run.is_some();
                st.store.save_routine(&r).map_err(|e| e.to_string())?;
            }
            st.emit(Event::RoutinesChanged);
            Ok(from.clone())
        }
        _ => Err(Fail::No("this can't be undone".into())),
    }
}

/// A change, as the apps list it.
#[derive(Serialize)]
pub struct Listed {
    id: String,
    kind: String,
    agent_id: String,
    thread_id: String,
    message_id: String,
    title: String,
    created_at: i64,
    undone: bool,
}

impl From<Change> for Listed {
    fn from(c: Change) -> Self {
        Self {
            id: c.id,
            kind: c.kind,
            agent_id: c.agent_id,
            thread_id: c.thread_id,
            message_id: c.message_id,
            title: c.title,
            created_at: c.created_at,
            undone: c.undone_at.is_some(),
        }
    }
}

pub fn list(st: &AppState) -> Vec<Listed> {
    let since = iris_core::now_ms() - KEEP_DAYS * 86_400_000;
    let all = st.store.list_changes(None, LISTED).unwrap_or_default();
    all.into_iter().filter(|c| c.created_at >= since).map(Listed::from).collect()
}

/// Drops what is too old, or too much, and the file contents nothing needs any more.
pub fn prune(st: &AppState) {
    let mut cutoff = iris_core::now_ms() - KEEP_DAYS * 86_400_000;
    let folder = blobs(&st.data_dir);
    let size = |id: &str| fs::metadata(folder.join(format!("{id}.gz"))).map(|m| m.len()).unwrap_or(0);
    let (mut needed, mut total) = (HashSet::new(), 0);
    for c in st.store.list_changes(None, u32::MAX).unwrap_or_default().into_iter().filter(|c| c.created_at >= cutoff) {
        for side in [&c.before, &c.after] {
            let id = serde_json::from_str::<Value>(side).ok().and_then(|v| v["hash"].as_str().map(str::to_owned));
            if let Some(id) = id.filter(|id| !needed.contains(id)) {
                total += size(&id);
                needed.insert(id);
            }
        }
        if total > MAX_TOTAL {
            cutoff = c.created_at + 1;
            break;
        }
    }
    let _ = st.store.prune_changes(cutoff);
    prune_memory(st, iris_core::now_ms() - KEEP_DAYS * 86_400_000);
    for entry in fs::read_dir(&folder).into_iter().flatten().flatten() {
        let name = entry.file_name().to_string_lossy().into_owned();
        // (Younger than an hour: its change may be being saved right now.)
        let young = entry.metadata().and_then(|m| m.modified()).is_ok_and(|t| t.elapsed().is_ok_and(|a| a.as_secs() < 3600));
        if !young && !needed.contains(name.trim_end_matches(".gz")) {
            let _ = fs::remove_file(entry.path());
        }
    }
}

/// Old changes to memory stay only while they say where something still remembered is from:
/// what was forgotten must not live on here.
pub(crate) fn prune_memory(st: &AppState, cutoff: i64) {
    let mut there: std::collections::HashMap<String, Vec<String>> = Default::default();
    for c in st.store.list_changes(Some("memory"), u32::MAX).unwrap_or_default() {
        let after: Value = serde_json::from_str(&c.after).unwrap_or(Value::Null);
        let target = after["target"].as_str().unwrap_or_default().to_owned();
        let known = there.entry(target.clone()).or_insert_with(|| memory::entries(&memory::path_of(&st.data_dir, &target)));
        let texts: Vec<&str> = after["entries"].as_array().into_iter().flatten().filter_map(Value::as_str).collect();
        let still = c.undone_at.is_none() && texts.iter().any(|t| known.iter().any(|k| k == t));
        if still && c.agent_id.is_empty() {
            // The user reworded it: where the first wording came from stays known too.
            let before: Value = serde_json::from_str(&c.before).unwrap_or(Value::Null);
            known.extend(before["entries"].as_array().into_iter().flatten().filter_map(|e| e.as_str().map(str::to_owned)));
        }
        if c.created_at < cutoff && !still {
            let _ = st.store.delete_change(&c.id);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(name: &str, args: Value) -> ToolCall {
        ToolCall { id: "c1".into(), name: name.into(), arguments: args.to_string() }
    }

    fn setup() -> (AppState, Agent, crate::tools::ToolContext) {
        let st = crate::compact::tests::state();
        crate::config::load(&st.data_dir).unwrap();
        crate::auth::ensure_local_token(&st.store, &st.data_dir).unwrap();
        let agent = st.store.create_agent(serde_json::from_value(json!({ "name": "Bee" })).unwrap()).unwrap();
        let workspace = st.data_dir.join("workspaces").join(&agent.id);
        fs::create_dir_all(&workspace).unwrap();
        let ctx = crate::tools::ToolContext { http: st.http.clone(), workspace, search: Default::default() };
        (st, agent, ctx)
    }

    /// Runs a call the way a reply does, and returns its change.
    async fn act(st: &AppState, me: &Agent, ctx: &crate::tools::ToolContext, name: &str, args: Value) -> Option<String> {
        let c = call(name, args);
        let was = before(st, me, &c);
        let out = match name {
            "memory" => memory::run(st, me, "t", &c, false),
            "save_skill" => skills::run(&st.data_dir, &me.name, &c),
            "change_setting" => crate::settings::run(st, me, &c).await,
            "create_routine" | "delete_routine" => crate::routines::tool(st, me, &c).await,
            _ => crate::tools::run(ctx, &c).await,
        };
        assert!(out.ok, "{}", out.output);
        after(st, me, "t", "", &c, &out.summary, was?)
    }

    #[tokio::test]
    async fn files_come_back() {
        let (st, me, ctx) = setup();
        let file = ctx.workspace.join("notes").join("a.txt");
        let read = || fs::read_to_string(&file).ok();
        let made = act(&st, &me, &ctx, "write_file", json!({ "path": "notes/a.txt", "content": "one" })).await.unwrap();
        let edited = act(&st, &me, &ctx, "edit_file", json!({ "path": "notes/a.txt", "old": "one", "new": "two" })).await.unwrap();
        assert!(act(&st, &me, &ctx, "write_file", json!({ "path": "notes/a.txt", "content": "two" })).await.is_none(), "nothing changed");

        // The first one can't go back quietly: there is a newer change on top.
        assert_eq!(run(&st, &made, false, false).await.unwrap_err(), Fail::Changed(CHANGED.into()));
        run(&st, &edited, false, false).await.unwrap();
        assert_eq!(read().as_deref(), Some("one"));
        run(&st, &edited, false, false).await.unwrap(); // twice is once
        run(&st, &made, false, false).await.unwrap();
        assert_eq!(read(), None, "a new file goes away");
        run(&st, &made, true, false).await.unwrap();
        run(&st, &edited, true, false).await.unwrap();
        assert_eq!(read().as_deref(), Some("two"), "and all the way forward again");

        // Forced over the user's own later edit, which isn't lost either.
        fs::write(&file, "mine").unwrap();
        assert!(matches!(run(&st, &edited, false, false).await, Err(Fail::Changed(_))));
        run(&st, &edited, false, true).await.unwrap();
        assert_eq!(read().as_deref(), Some("one"));
        run(&st, &edited, true, false).await.unwrap();
        assert_eq!(read().as_deref(), Some("mine"));
        assert_eq!(list(&st).len(), 2);

        // Too old: gone, with what was kept for it.
        st.store.prune_changes(iris_core::now_ms() + 1).unwrap();
        assert!(matches!(run(&st, &edited, false, true).await, Err(Fail::No(_))));
        let _ = fs::remove_dir_all(&*st.data_dir);
    }

    #[tokio::test]
    async fn memory_skills_settings_and_routines_come_back() {
        let (st, me, ctx) = setup();
        let mem = || memory::entries(&memory::path_of(&st.data_dir, &me.id));
        let a = act(&st, &me, &ctx, "memory", json!({ "action": "add", "content": "likes tea" })).await.unwrap();
        let b = act(&st, &me, &ctx, "memory", json!({ "action": "add", "content": "lives in Athens" })).await.unwrap();
        run(&st, &a, false, false).await.unwrap();
        assert_eq!(mem(), ["lives in Athens"], "only that one goes, what came later stays");
        let c = act(&st, &me, &ctx, "memory", json!({ "action": "replace", "old": "Athens", "content": "lives in Patras" })).await.unwrap();
        assert!(matches!(run(&st, &b, false, false).await, Err(Fail::Changed(_))));
        run(&st, &c, false, false).await.unwrap();
        assert_eq!(mem(), ["lives in Athens"]);

        let s1 = act(&st, &me, &ctx, "save_skill", json!({ "name": "Tea", "description": "Make tea", "instructions": "Boil." })).await.unwrap();
        let s2 = act(&st, &me, &ctx, "save_skill", json!({ "name": "Tea", "description": "Make tea", "instructions": "Boil twice." })).await.unwrap();
        run(&st, &s2, false, false).await.unwrap();
        assert_eq!(skills::get(&st.data_dir, "tea").unwrap().body, "Boil.");
        run(&st, &s1, false, false).await.unwrap();
        assert!(skills::list(&st.data_dir).is_empty() && !skills::dir(&st.data_dir).join("tea").exists());

        let set = act(&st, &me, &ctx, "change_setting", json!({ "setting": "style", "value": "witty" })).await.unwrap();
        assert_eq!(st.style.read().unwrap().preset, "witty");
        run(&st, &set, false, false).await.unwrap();
        assert_eq!(st.style.read().unwrap().preset, "balanced");
        let night = act(&st, &me, &ctx, "change_setting", json!({ "setting": "quiet_hours", "value": "23:00-07:30" })).await.unwrap();
        assert_eq!(st.quiet.read().unwrap().to, "07:30");
        run(&st, &night, false, false).await.unwrap();
        assert!(!st.quiet.read().unwrap().on);
        let name = act(&st, &me, &ctx, "change_setting", json!({ "setting": "agent_name", "value": "Wasp" })).await.unwrap();
        // Something else about the agent, changed later by the user, stays.
        st.store.update_agent(&me.id, iris_core::AgentPatch { description: Some("buzzes".into()), ..Default::default() }).unwrap();
        run(&st, &name, false, false).await.unwrap();
        let bee = st.store.get_agent(&me.id).unwrap().unwrap();
        assert_eq!((bee.name.as_str(), bee.description.as_str()), ("Bee", "buzzes"));

        let made = act(&st, &me, &ctx, "create_routine", json!({ "name": "News", "schedule": "daily 08:00", "kind": "prompt", "task": "Read the news" })).await.unwrap();
        let gone = act(&st, &me, &ctx, "delete_routine", json!({ "name": "News" })).await.unwrap();
        run(&st, &gone, false, false).await.unwrap();
        assert_eq!(st.store.list_routines().unwrap()[0].body, "Read the news");
        run(&st, &made, false, false).await.unwrap();
        assert!(st.store.list_routines().unwrap().is_empty());
        let _ = fs::remove_dir_all(&*st.data_dir);
    }

    #[tokio::test]
    async fn only_what_is_needed_is_kept() {
        let (st, me, ctx) = setup();
        act(&st, &me, &ctx, "write_file", json!({ "path": "a.txt", "content": "one" })).await.unwrap();
        let id = act(&st, &me, &ctx, "write_file", json!({ "path": "a.txt", "content": "two" })).await.unwrap();
        fs::write(blobs(&st.data_dir).join("stray.gz"), "x").unwrap();
        let hour_ago = std::time::SystemTime::now() - std::time::Duration::from_secs(7200);
        for e in fs::read_dir(blobs(&st.data_dir)).unwrap().flatten() {
            fs::File::options().write(true).open(e.path()).unwrap().set_modified(hour_ago).unwrap();
        }
        prune(&st);
        assert!(!blobs(&st.data_dir).join("stray.gz").exists());
        run(&st, &id, false, false).await.unwrap();
        assert_eq!(fs::read_to_string(ctx.workspace.join("a.txt")).unwrap(), "one");
        // Nothing outside the agent's folder, whatever a record says.
        let odd = Change {
            id: "odd".into(), kind: "file".into(), agent_id: me.id.clone(), thread_id: String::new(), message_id: String::new(), call_id: String::new(),
            title: String::new(), before: json!({ "path": "../../iris.toml", "hash": null }).to_string(), after: json!({ "path": "../../iris.toml", "hash": null }).to_string(),
            created_at: iris_core::now_ms(), undone_at: None,
        };
        st.store.add_change(&odd).unwrap();
        assert!(run(&st, "odd", false, true).await.is_err());
        assert!(crate::config::config_path(&st.data_dir).exists());
        let _ = fs::remove_dir_all(&*st.data_dir);
    }
}
