//! The first start: a short guided setup in the apps, then a few suggestions on Home.
//!
//! Only a new install sees it: the first iris.toml says `[setup] done = false`, and one without
//! `[setup]` (anything older) counts as done. The key is tried before it is saved, so a typo
//! is said right there and not in the first chat.

use std::time::Duration;

use iris_core::AgentPatch;
use iris_providers::{OpenAiCompatible, ProviderError};
use serde::{Deserialize, Serialize};

use crate::{api::AppState, config, events::Event, memory};

/// `[setup]` in iris.toml, and what the apps are told.
#[derive(Debug, Clone, PartialEq, Deserialize, Serialize)]
#[serde(default)]
pub struct SetupConfig {
    pub done: bool,
    /// Home shows what else can be set up, until the user closes it.
    pub tips: bool,
    /// What the user wants to be called ("" = not said).
    pub name: String,
}

impl Default for SetupConfig {
    fn default() -> Self {
        Self { done: true, tips: false, name: String::new() }
    }
}

#[derive(Debug, Default, Deserialize)]
#[serde(default)]
pub struct Update {
    pub done: Option<bool>,
    pub tips: Option<bool>,
    pub name: Option<String>,
    /// "off", "careful" or "full": for new agents and for those there are.
    pub auto: Option<String>,
    /// How long backups are kept.
    pub keep: Option<String>,
}

const NAME_LIMIT: usize = 40;

fn name_entry(name: &str) -> String {
    format!("The user's name is {name}.")
}

/// Saves what the setup asked. Everything is checked before anything changes.
pub fn set(st: &AppState, u: Update) -> Result<SetupConfig, String> {
    let mut now = st.setup.read().unwrap().clone();
    if let Some(name) = &u.name {
        let name = name.split_whitespace().collect::<Vec<_>>().join(" ");
        if name.chars().count() > NAME_LIMIT || name.chars().any(char::is_control) {
            return Err(format!("a name can have up to {NAME_LIMIT} characters"));
        }
        now.name = name;
    }
    let auto = match u.auto.as_deref() {
        None => None,
        Some("off") => Some((false, false)),
        Some("careful") => Some((true, false)),
        Some("full") => Some((true, true)),
        Some(other) => return Err(format!("unknown auto mode {other:?}; use off, careful or full")),
    };
    if let Some(keep) = u.keep {
        crate::backup::set_config(st, Some(keep), None)?;
    }
    if let (Some(mode), Some((approve, full))) = (&u.auto, auto) {
        st.set_default_auto_mode(mode)?;
        for agent in st.store.list_agents().map_err(|e| e.to_string())? {
            let patch = AgentPatch { auto_approve: Some(approve), auto_full: Some(full), ..Default::default() };
            if let Some(agent) = st.store.update_agent(&agent.id, patch).map_err(|e| e.to_string())? {
                st.emit(Event::AgentUpdated { agent });
            }
        }
    }
    let was = st.setup.read().unwrap().name.clone();
    if now.name != was {
        remember_name(st, &was, &now.name);
    }
    if let Some(done) = u.done {
        // The first time it is finished, Home shows what else there is.
        now.tips = done && (now.tips || !now.done);
        now.done = done;
    }
    if let Some(tips) = u.tips {
        now.tips = tips;
    }
    config::set_setup(&st.data_dir, &now).map_err(|e| format!("{e:#}"))?;
    *st.setup.write().unwrap() = now.clone();
    st.emit(Event::SetupChanged { setup: now.clone() });
    Ok(now)
}

/// The name goes into what every agent knows about the user. Not worth failing the setup for:
/// a full memory, or an entry the user has reworded meanwhile, stays as it is.
fn remember_name(st: &AppState, was: &str, now: &str) {
    let new = if now.is_empty() { String::new() } else { name_entry(now) };
    let old = if was.is_empty() { String::new() } else { name_entry(was) };
    if !old.is_empty() && memory::edit(st, "user", &old, &new).is_ok() {
        return;
    }
    if !new.is_empty() {
        let _ = memory::edit(st, "user", "", &new);
    }
}

fn is_local(base_url: &str) -> bool {
    ["http://localhost", "http://127.0.0.1"].iter().any(|l| base_url.starts_with(l))
}

/// The AI all agents use has a key, or runs on this computer.
pub fn ai_ready(st: &AppState) -> bool {
    let Some((provider, _)) = st.default_model() else { return false };
    st.providers.read().unwrap().infos().iter().any(|p| p.id == provider && (p.has_key || is_local(&p.base_url)))
}

#[derive(Debug, Deserialize)]
pub struct Connect {
    pub id: String,
    pub name: String,
    pub base_url: String,
    /// To start with, best first: the first one the account offers is used.
    pub models: Vec<String>,
    #[serde(default)]
    pub api_key: String,
}

#[derive(Debug, Serialize)]
pub struct Connected {
    /// The model the agents use now.
    pub model: String,
}

/// A key as people paste it: with spaces, quotes, "Bearer " or `NAME=` in front.
fn clean_key(raw: &str) -> String {
    let key = raw.trim().trim_matches(['"', '\'', '`']).trim();
    let key = key.strip_prefix("Bearer ").unwrap_or(key);
    let key = match key.split_once('=') {
        Some((name, value)) if name.ends_with("_KEY") => value,
        _ => key,
    };
    key.trim().trim_matches(['"', '\'']).to_owned()
}

/// What went wrong, for someone who has never seen an HTTP status.
fn explain(name: &str, local: bool, e: &ProviderError) -> String {
    match e {
        // (Google answers 400 to a wrong key.)
        ProviderError::Api { status: 400 | 401 | 403, .. } => {
            format!("{name} didn't accept this key. Copy the whole key and paste it again.")
        }
        ProviderError::Api { status: 402, .. } => format!("The key works, but this {name} account has no credit yet."),
        ProviderError::Api { status: 429, .. } => format!("{name} is limiting requests right now. Try again in a minute."),
        ProviderError::Http(_) if local => format!("{name} isn't answering. Is it running on the I.R.I.S. computer?"),
        ProviderError::Http(_) => format!("Couldn't reach {name}. Check the internet connection and try again."),
        _ => format!("{name} has a problem right now. Try again in a minute."),
    }
}

/// The model to start with: the first of the usual ones that is offered, or for a local program
/// any that is installed.
fn pick_model(usual: &[String], offered: &[String], local: bool) -> Option<String> {
    // (Google lists "models/gemini-…", Ollama "llama3.2:latest".)
    let bare = |m: &str| m.trim_start_matches("models/").trim_end_matches(":latest").to_owned();
    for u in usual {
        if let Some(found) = offered.iter().find(|m| bare(m) == bare(u)) {
            return Some(found.trim_start_matches("models/").to_owned());
        }
    }
    if local { offered.iter().find(|m| !m.contains("embed")).cloned() } else { usual.first().cloned() }
}

/// Tries the provider and, only if it answers, saves it and makes it the one all agents use.
pub async fn connect(st: &AppState, c: Connect) -> Result<Connected, String> {
    let (name, base_url) = (c.name.trim().to_owned(), c.base_url.trim().to_owned());
    if !config::valid_provider_id(&c.id) || name.is_empty() || c.models.iter().all(|m| m.trim().is_empty()) || !base_url.starts_with("http") {
        return Err("that isn't a complete provider".into());
    }
    let key = clean_key(&c.api_key);
    let local = is_local(&base_url);
    if key.is_empty() && !local {
        return Err(format!("Paste your {name} key first."));
    }
    if key.chars().any(|ch| ch.is_whitespace() || !ch.is_ascii_graphic()) {
        return Err("That doesn't look like a key: it has spaces or unusual characters in it.".into());
    }
    let client = OpenAiCompatible::new(base_url.clone(), (!key.is_empty()).then(|| key.clone()));
    let models = match tokio::time::timeout(Duration::from_secs(20), client.list_models()).await {
        Ok(found) => found.map_err(|e| explain(&name, local, &e))?,
        Err(_) => return Err(format!("{name} didn't answer in time. Try again.")),
    };
    let model = pick_model(&c.models, &models, local)
        .ok_or_else(|| format!("{name} is running but has no model yet. Install one first, for example: ollama pull llama3.2"))?;
    let update = config::ProviderUpdate { name, base_url, default_model: model.clone(), api_key: Some(key) };
    config::upsert_provider(&st.data_dir, &c.id, &update).map_err(|e| format!("{e:#}"))?;
    st.reload_providers().map_err(|e| format!("{e:#}"))?;
    st.set_default_model(&c.id, &model)?;
    Ok(Connected { model })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn only_a_new_install_is_asked() {
        let st = crate::compact::tests::state();
        let first = config::load(&st.data_dir).unwrap(); // writes the first iris.toml
        assert!(!first.setup.done);
        // One from before there was a setup.
        let old: config::Config = toml::from_str("[server]\naddr = \"0.0.0.0:7700\"\n").unwrap();
        assert!(old.setup.done && !old.setup.tips);

        *st.setup.write().unwrap() = first.setup;
        let mut events = st.events.subscribe();
        assert!(set(&st, Update { auto: Some("wild".into()), done: Some(true), ..Default::default() }).is_err());
        assert!(set(&st, Update { keep: Some("ever".into()), done: Some(true), ..Default::default() }).is_err());
        assert!(!st.setup.read().unwrap().done);
        let now = set(
            &st,
            Update { name: Some("  Ada   L. ".into()), auto: Some("careful".into()), keep: Some("month".into()), done: Some(true), ..Default::default() },
        )
        .unwrap();
        assert_eq!(now, SetupConfig { done: true, tips: true, name: "Ada L.".into() });
        let told = std::iter::from_fn(|| events.try_recv().ok()).any(|e| matches!(e, Event::SetupChanged { .. }));
        assert!(told);
        let saved = config::load(&st.data_dir).unwrap();
        assert_eq!(saved.setup, now);
        assert_eq!(saved.backup.keep, "month");
        assert_eq!(st.default_auto_mode(), "careful");
        assert!(st.store.list_agents().unwrap().iter().all(|a| a.auto_approve && !a.auto_full));

        // Another name takes the place of the first; closing the suggestions changes nothing else.
        set(&st, Update { name: Some("Grace".into()), ..Default::default() }).unwrap();
        let user = memory::read(&memory::user_path(&st.data_dir));
        assert!(user.contains("The user's name is Grace.") && !user.contains("Ada"), "{user}");
        let now = set(&st, Update { tips: Some(false), ..Default::default() }).unwrap();
        assert_eq!(now, SetupConfig { done: true, tips: false, name: "Grace".into() });
        let _ = std::fs::remove_dir_all(&*st.data_dir);
    }

    #[test]
    fn keys_as_people_paste_them() {
        for raw in ["sk-abc", "  sk-abc\n", "\"sk-abc\"", "Bearer sk-abc", "DEEPSEEK_API_KEY=sk-abc", "DEEPSEEK_API_KEY=\"sk-abc\""] {
            assert_eq!(clean_key(raw), "sk-abc", "{raw}");
        }
        assert_eq!(clean_key("abc="), "abc=");
    }

    #[test]
    fn a_local_program_starts_with_a_model_it_has() {
        let has = |m: &[&str]| m.iter().map(|m| m.to_string()).collect::<Vec<_>>();
        let llama = has(&["llama3.2"]);
        assert_eq!(pick_model(&llama, &has(&["llama3.2:latest", "qwen3"]), true).as_deref(), Some("llama3.2:latest"));
        assert_eq!(pick_model(&llama, &has(&["nomic-embed-text", "qwen3"]), true).as_deref(), Some("qwen3"));
        assert_eq!(pick_model(&llama, &[], true), None);
    }

    #[test]
    fn an_account_starts_with_the_best_model_it_offers() {
        let has = |m: &[&str]| m.iter().map(|m| m.to_string()).collect::<Vec<_>>();
        let usual = has(&["g-4-flash", "g-3-flash"]);
        assert_eq!(pick_model(&usual, &has(&["models/g-3-flash", "models/g-4-flash"]), false).as_deref(), Some("g-4-flash"));
        assert_eq!(pick_model(&usual, &has(&["g-2", "g-3-flash"]), false).as_deref(), Some("g-3-flash"));
        assert_eq!(pick_model(&usual, &has(&["g-2"]), false).as_deref(), Some("g-4-flash"));
    }

    /// A stand-in provider: 200 for the right key, 401 for any other.
    async fn provider() -> String {
        use axum::{http::{HeaderMap, StatusCode}, routing::get, Json, Router};
        let app = Router::new().route(
            "/models",
            get(|h: HeaderMap| async move {
                if h.get("authorization").is_some_and(|v| v == "Bearer good") {
                    Ok(Json(serde_json::json!({ "data": [{ "id": "m-1" }] })))
                } else {
                    Err((StatusCode::UNAUTHORIZED, "no"))
                }
            }),
        );
        let l = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", l.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(l, app).await });
        url
    }

    #[tokio::test]
    async fn a_key_is_saved_only_when_it_works() {
        let st = crate::compact::tests::state();
        config::load(&st.data_dir).unwrap();
        let url = provider().await;
        let with = |key: &str| Connect { id: "test".into(), name: "Test".into(), base_url: url.clone(), models: vec!["m-0".into(), "m-1".into()], api_key: key.into() };
        let e = connect(&st, with("bad")).await.unwrap_err();
        assert!(e.contains("didn't accept"), "{e}");
        assert!(connect(&st, with("two words")).await.unwrap_err().contains("spaces"));
        assert!(!std::fs::read_to_string(st.data_dir.join("iris.toml")).unwrap().contains("id = \"test\""));
        assert_eq!(connect(&st, with(" good ")).await.unwrap().model, "m-1");
        assert_eq!(st.default_model(), Some(("test".into(), "m-1".into())));
        assert!(ai_ready(&st));
        // Nobody there.
        let gone = Connect { base_url: "http://127.0.0.1:9".into(), ..with("") };
        assert!(connect(&st, gone).await.unwrap_err().contains("isn't answering"));
        let _ = std::fs::remove_dir_all(&*st.data_dir);
    }
}
