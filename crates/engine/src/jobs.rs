//! Background commands (`run_command` with `background`: true): installs, builds and servers
//! that take longer than a reply should wait. The agent looks at one, or stops it, with
//! `check_command`; when it ends and the agent hasn't seen that yet, it is brought back to
//! report. They end with the engine.

use std::{
    collections::HashMap,
    path::Path,
    sync::{Arc, LazyLock, Mutex},
    time::{Duration, Instant},
};

use iris_core::{Agent, MessageRole, MessageStatus};
use iris_providers::ToolCall;
use serde_json::Value;
use tokio::sync::{Notify, watch};

use crate::{
    api::{self, AppState},
    events::Event,
    team::UPDATE_PREFIX,
    tools::{ToolOutcome, shell},
};

/// Running at once, per agent.
const MAX_PER_AGENT: usize = 4;
/// A forgotten one is stopped after this long.
const MAX_AGE: Duration = Duration::from_secs(12 * 3600);
/// A finished one can still be read for this long.
const KEEP_FINISHED: Duration = Duration::from_secs(6 * 3600);

#[derive(Clone, Copy, PartialEq, Debug)]
enum State {
    Running,
    Exited(i32),
    Stopped,
    TooOld,
}

struct Job {
    agent_id: String,
    command: String,
    started: Instant,
    output: shell::Output,
    stop: Notify,
    state: watch::Sender<State>,
    /// When it ended, and whether the agent has seen the end.
    ended: Mutex<(Option<Instant>, bool)>,
}

static JOBS: LazyLock<Mutex<HashMap<String, Arc<Job>>>> = LazyLock::new(Mutex::default);

/// Whether a call asks for a background command.
pub fn wants_background(call: &ToolCall) -> bool {
    call.name == "run_command"
        && serde_json::from_str::<Value>(&call.arguments).is_ok_and(|v| v["background"].as_bool() == Some(true))
}

/// Whether the agent has a background command it will be told about.
pub fn running_for(agent_id: &str) -> bool {
    JOBS.lock().unwrap().values().any(|j| j.agent_id == agent_id && *j.state.borrow() == State::Running)
}

/// Starts the command and returns at once with its id.
pub fn start(st: &AppState, me: &Agent, thread_id: &str, workspace: &Path, call: &ToolCall) -> ToolOutcome {
    let args: Value = serde_json::from_str(&call.arguments).unwrap_or(Value::Null);
    let Some(command) = args["command"].as_str().filter(|c| !c.trim().is_empty()) else {
        return ToolOutcome::err("Command failed", "missing `command`");
    };
    let running = {
        let mut jobs = JOBS.lock().unwrap();
        jobs.retain(|_, j| j.ended.lock().unwrap().0.is_none_or(|t| t.elapsed() < KEEP_FINISHED));
        jobs.values().filter(|j| j.agent_id == me.id && *j.state.borrow() == State::Running).count()
    };
    if running >= MAX_PER_AGENT {
        return ToolOutcome::err(
            "Too many background commands",
            format!("{running} are already running (the most at once is {MAX_PER_AGENT}); stop one with check_command first"),
        );
    }
    let mut process = match shell::Process::start(workspace, command, true) {
        Ok(p) => p,
        Err(e) => return ToolOutcome::err("Command failed", e),
    };
    let id = format!("job-{}", &uuid::Uuid::new_v4().simple().to_string()[..8]);
    let job = Arc::new(Job {
        agent_id: me.id.clone(),
        command: command.to_owned(),
        started: Instant::now(),
        output: process.output.clone(),
        stop: Notify::new(),
        state: watch::Sender::new(State::Running),
        ended: Mutex::default(),
    });
    JOBS.lock().unwrap().insert(id.clone(), job.clone());

    let (st, thread_id, job_id) = (st.clone(), thread_id.to_owned(), id.clone());
    tokio::spawn(async move {
        let state = tokio::select! {
            status = process.child.wait() => State::Exited(status.map_or(-1, shell::code)),
            _ = job.stop.notified() => State::Stopped,
            _ = tokio::time::sleep(MAX_AGE) => State::TooOld,
        };
        process.kill();
        process.last_output().await;
        job.ended.lock().unwrap().0 = Some(Instant::now());
        job.state.send_replace(state);
        announce(&st, &thread_id, &job_id, &job).await;
    });

    ToolOutcome::ok(
        format!("Started `{}` in the background", crate::tools::truncate(command, 60).replace('\n', " ")),
        format!(
            "Started in the background. job_id: {id}\nLook at its output or stop it with check_command. You get an automatic \
             update when it ends, so don't keep checking: go on with other work, or tell the user in one line and end your reply."
        ),
    )
}

/// `check_command`: how a background command is doing, everything it printed, and stopping it.
pub async fn check(me: &Agent, call: &ToolCall) -> ToolOutcome {
    let args: Value = serde_json::from_str(&call.arguments).unwrap_or(Value::Null);
    let id = args["job_id"].as_str().unwrap_or_default().trim();
    let Some(job) = JOBS.lock().unwrap().get(id).filter(|j| j.agent_id == me.id).cloned() else {
        return ToolOutcome::err(
            "Unknown background command",
            format!("no background command `{id}`: they end when I.R.I.S. restarts, and finished ones are forgotten after a while"),
        );
    };
    let mut state = job.state.subscribe();
    let wait = if args["stop"].as_bool() == Some(true) {
        job.stop.notify_one();
        10
    } else {
        args["wait_seconds"].as_u64().unwrap_or(0).min(60)
    };
    let _ = tokio::time::timeout(Duration::from_secs(wait), state.wait_for(|s| *s != State::Running)).await;

    let now = *job.state.borrow();
    if now != State::Running {
        job.ended.lock().unwrap().1 = true;
    }
    let short = crate::tools::truncate(&job.command, 60).replace('\n', " ");
    let (what, ok) = describe(now, job.started.elapsed());
    ToolOutcome { ok, output: format!("{what}\n\n{}", job.output.text()), summary: format!("`{short}` · {}", what.to_lowercase()) }
}

fn describe(state: State, age: Duration) -> (String, bool) {
    match state {
        State::Running => (format!("Still running ({} s)", age.as_secs()), true),
        State::Exited(0) => ("Finished (exit code 0)".into(), true),
        State::Exited(code) => (format!("Failed (exit code {code})"), false),
        State::Stopped => ("Stopped".into(), true),
        State::TooOld => (format!("Stopped after {} hours", MAX_AGE.as_secs() / 3600), false),
    }
}

/// Brings the agent back once its command has ended, when the chat is free, unless it has
/// seen the result by then.
async fn announce(st: &AppState, thread_id: &str, id: &str, job: &Job) {
    let since = Instant::now();
    while since.elapsed() < KEEP_FINISHED {
        // A moment for a waiting check_command to pick it up.
        tokio::time::sleep(Duration::from_secs(1)).await;
        if job.ended.lock().unwrap().1 {
            return;
        }
        let (Ok(Some(_)), Ok(Some(agent))) = (st.store.get_thread(thread_id), st.store.get_agent(&job.agent_id)) else { return };
        let Ok(cancel) = api::claim_thread(st, thread_id, &agent.id) else { continue };
        job.ended.lock().unwrap().1 = true;
        let (what, _) = describe(*job.state.borrow(), job.started.elapsed());
        let content = format!(
            "{UPDATE_PREFIX} A background command has finished. It was `{}` and it ended like this: {} (job_id: {id}). Read its \
             output with check_command, go on with what it was for, and tell the user briefly.",
            crate::tools::truncate(&job.command, 120).replace('\n', " "),
            what.to_lowercase()
        );
        match st.store.insert_message(thread_id, MessageRole::User, &content, MessageStatus::Complete, None) {
            Ok(m) => st.emit(Event::MessageCreated { message: m }),
            Err(_) => return api::release_thread(st, thread_id),
        }
        let _ = api::start_reply(st, agent, thread_id, cancel);
        return;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn call(name: &str, args: Value) -> ToolCall {
        ToolCall { id: "1".into(), name: name.into(), arguments: args.to_string() }
    }

    #[tokio::test]
    async fn runs_in_the_background_is_read_stopped_and_reported() {
        let st = crate::compact::tests::state();
        let agent = st.store.create_agent(serde_json::from_value(json!({ "name": "Bee" })).unwrap()).unwrap();
        let other = st.store.create_agent(serde_json::from_value(json!({ "name": "Cee" })).unwrap()).unwrap();
        let chat = st.store.chat_thread(&agent.id, "Bee").unwrap().id;
        let ws = st.data_dir.join("ws");
        let id_of = |o: &ToolOutcome| o.output.split("job_id: ").nth(1).unwrap().split_whitespace().next().unwrap().to_owned();
        let sleep = |s: u32| if cfg!(windows) { format!("'hello'; Start-Sleep {s}") } else { format!("echo hello; sleep {s}") };

        let long = call("run_command", json!({ "command": sleep(300), "background": true }));
        assert!(wants_background(&long) && !wants_background(&call("run_command", json!({ "command": "dir" }))));
        let started = start(&st, &agent, &chat, &ws, &long);
        assert!(started.ok, "{}", started.output);
        let id = id_of(&started);
        let mut seen = String::new();
        for _ in 0..40 {
            seen = check(&agent, &call("check_command", json!({ "job_id": id }))).await.output;
            if seen.contains("hello") {
                break;
            }
            tokio::time::sleep(Duration::from_millis(500)).await;
        }
        assert!(seen.starts_with("Still running") && seen.contains("hello"), "{seen}");
        // Another agent can't see or stop it.
        assert!(!check(&other, &call("check_command", json!({ "job_id": id, "stop": true }))).await.ok);
        let stopped = check(&agent, &call("check_command", json!({ "job_id": id, "stop": true }))).await;
        assert!(stopped.output.starts_with("Stopped"), "{}", stopped.output);

        // One that ends unseen brings the agent back; the one it stopped itself didn't.
        let quick = start(&st, &agent, &chat, &ws, &call("run_command", json!({ "command": "exit 4", "background": true })));
        let id = id_of(&quick);
        let mut told = Vec::new();
        for _ in 0..60 {
            tokio::time::sleep(Duration::from_millis(500)).await;
            told = st.store.list_messages(&chat).unwrap().into_iter().filter(|m| m.role == MessageRole::User).collect();
            if !told.is_empty() {
                break;
            }
        }
        assert_eq!(told.len(), 1);
        assert!(told[0].content.starts_with(UPDATE_PREFIX) && told[0].content.contains(&id) && told[0].content.contains("exit code 4"));
        let _ = std::fs::remove_dir_all(&*st.data_dir);
    }
}
