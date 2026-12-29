//! Generating an agent's reply.
//!
//! A reply is a loop of *rounds*: ask the model (streaming its thinking and
//! text to clients), and if it asks for tools, run them (after the user's
//! approval where required), feed the results back and ask again, until the
//! model answers without tools. Progress is saved as it happens, so a reload or
//! another device always sees the steps taken so far.

use iris_core::{
    Agent, Message, MessageResult, MessageRole, MessageStatus, Round, ToolLogEntry, ToolStatus,
    ToolStep, new_id, now_ms,
};
use iris_providers::{
    ChatMessage, ChatOptions, Completion, Delta, OpenAiCompatible, ProviderError, Reasoning, Role,
    ToolCall,
};
use tokio::sync::oneshot;
use tokio_util::sync::CancellationToken;
use tracing::{error, info, warn};

use crate::{
    api::AppState,
    events::{Event, PendingApproval},
    tools::{self, ToolContext},
};

/// Safety cap on messages sent per request; long chats are compacted (see `compact.rs`)
/// before this matters. Past it the oldest go `HISTORY_STEP` at a time: dropping one or two
/// with every reply would change the start of every request, and the provider charges in full
/// for everything after the first thing that changed.
const MAX_HISTORY: usize = crate::compact::MAX_LIVE + 100;
const HISTORY_STEP: usize = 100;
/// Tool rounds per reply. After the last one the model is asked once more,
/// with tools switched off, for a final answer from what it has.
const MAX_ROUNDS: usize = 25;
/// With a plan (`update_plan`) the agent is on a longer job and shows where it is.
const MAX_PLANNED_ROUNDS: usize = 80;
/// Seconds between tries when the model's provider fails in a passing way.
#[cfg(not(test))]
const RETRY_WAITS: [u64; 4] = [2, 5, 15, 30];
#[cfg(test)]
const RETRY_WAITS: [u64; 4] = [0; 4];
/// Tries on the main provider before switching, when there is a fallback.
const TRIES_BEFORE_FALLBACK: usize = 1;
/// Steps that only look something up run at the same time, this many at most.
const MAX_TOGETHER: usize = 4;
/// The same call with the same result: from here on the model is told, then it isn't run again.
const REPEATS_NOTED: u32 = 3;
const REPEATS_STOPPED: u32 = 5;
/// A step's output in the live events; the whole of it comes when the reply ends.
pub const LIVE_OUTPUT_CHARS: usize = 1_500;
/// A reply is continued after at most this many restarts, and only if it is this fresh.
const MAX_RESUMES: i64 = 2;
const RESUME_WITHIN_MS: i64 = 24 * 3_600_000;
/// Reply text goes out to the apps at most this often.
const DELTA_EVERY: std::time::Duration = std::time::Duration::from_millis(40);
/// Deep research reads many sources, so it gets more steps.
const MAX_RESEARCH_ROUNDS: usize = 45;
/// How a message asking for deep research starts (the app's Research switch
/// adds it and shows it as a chip).
pub const RESEARCH_PREFIX: &str = "[Deep research]";
const RESEARCH_INSTRUCTIONS: &str = "\n\nDeep research mode (the user's latest message starts with [Deep research]):
1. Break the question into 3–6 sub-questions.
2. For each, search (web_search) and read the best sources in full (web_fetch; the browser only for pages that need \
JavaScript). Use at least 6 distinct sources; prefer primary and official ones and check their dates. For a big \
question you may hand sub-questions to agents in parallel.
3. Cross-check key claims; where sources disagree, say so.
4. Write a report: a 3–5 line summary first, then a line that is exactly [details], then the sections (the app folds \
that part away until the user opens it). Cite every factual claim inline as [1], [2]… and end with \
a \"Sources\" list: [n] Title — URL. Say plainly what you couldn't verify.";
/// Reports the user can take in at a glance: the apps fold away what follows `[details]`
/// (app/src/lib/details.ts).
const REPORT_RULE: &str = "\n\nReports (what a check, an audit, a comparison, research or a longer job found): the user \
reads them in a few seconds. Start with the verdict, one plain sentence in bold (**All fine, 2 things to look at.**), \
then, if there are key figures, a visual card with them. After that only what the user has to know, decide or do: at most five short bullets, the most important first, in everyday \
words (no codes, process names or raw readings unless the user needs them to act), each with what you suggest. Leave \
out what is fine. Then a line that is exactly [details], and below it, to the end, everything else: numbers, tables, \
sources, how you checked (no closing mark). The app folds that part away until the user opens it, so \
nothing the user must act on goes only there. Do this for every report, even if your instructions or your earlier \
reports in this chat look different, unless the user asked for another form. A short answer or a chat needs no \
[details].";
/// Visual cards (Intelligent UI): replies to the user may carry a small interactive
/// page, which the apps render in a sandboxed frame (app/public/visual.html).
const VISUAL_RULE: &str = "\n\nVisual cards: the app renders a ```visual Title block (an HTML fragment) as a live, \
interactive card. Cards are your normal way to show things, so use one on your own, without being asked, offering it \
or asking whether the user wants it, every time the answer has something to see: weather, prices, scores, dates and \
schedules, amounts and trends, \"this or that?\" (your pick in the sentence, how they differ side by side in the \
card, also when the question is short), a status or the result of a check, a plan or \
steps, a list with facts per item, a recipe or workout, a what-if (slider or calculator). Never write a Markdown table \
or a list of figures where a card can show it. When the user has to pick or answer something, give answer buttons. In \
a report the card goes right below the verdict and shows the key figures. Do this even if your earlier replies in \
this chat were plain text. No card for small talk, a one-fact answer, an opinion, a text the user wants to copy, or \
code.
Keep a card tidy: everything at a glance, without scrolling (about 450px tall on a computer), at most 4 tiles, one or \
two charts and one table of up to 8 rows; pick what matters and never show the same figures twice (a chart shows its \
values, so no table of them below it). More than that goes into tabs. The app styles plain HTML; use these shortcuts \
and write little or no CSS, and no fixed heights:
- chart: <div data-chart=\"bar|hbar|line|area|donut\" data-labels=\"Mon,Tue\" data-values=\"3,5\" data-unit=\"%\"></div> \
(several series: data-values=\"1,2|3,4\" data-series=\"A|B\"; donut: data-center=\"42%\")
- tiles: <div class=\"grid\"><div class=\"stat\"><b>4</b><span>cores</span></div></div>
- side by side on a computer, stacked on a phone: <div class=\"cols\"><div>…</div><div>…</div></div>
- tabs: <div class=\"tabs\"><section data-tab=\"Name\">…</section></div>
- answers: <div class=\"choices\"><button data-send=\"Restart it now\">Restart</button></div> sends that text as the \
user's reply; <form data-send=\"Plan {days} days in {city}\"> with named inputs and a submit button sends the filled text
- also .card .row .col .spread .chip .muted .good .bad .warn, <table>, checkbox lists, <input type=range>, inline \
<script> (theme colours are CSS vars like --accent; iris.send(text) answers from a script).
No network, external files or images. It must also fit a phone (~360px wide). Around the card write one or two \
sentences with what it means, not what it already shows. Your earlier cards look like [visual card shown: Title] in \
this chat; that is only a note for you, so never write such a line.";

/// Shortens the thoughts, and the long inputs (whole files being written) and outputs of
/// steps, for showing them (the whole of it stays in the store).
pub fn lighten(rounds: &mut [Round]) {
    fn shorten_texts(v: &mut serde_json::Value) {
        match v {
            serde_json::Value::String(s) if s.len() > LIVE_OUTPUT_CHARS => *s = tools::shorten(s, LIVE_OUTPUT_CHARS),
            serde_json::Value::Array(a) => a.iter_mut().for_each(shorten_texts),
            serde_json::Value::Object(o) => o.values_mut().for_each(shorten_texts),
            _ => {}
        }
    }
    // The apps show a line of the thoughts, not all of them.
    for r in rounds.iter_mut().filter(|r| r.reasoning.len() > LIVE_OUTPUT_CHARS) {
        r.reasoning = tools::shorten(&r.reasoning, LIVE_OUTPUT_CHARS / 2);
    }
    for step in rounds.iter_mut().flat_map(|r| r.tools.iter_mut()) {
        // (Commands from before they came with a description get one.)
        step.arguments = tools::plain::with_purpose(&step.name, std::mem::take(&mut step.arguments));
        if step.output.len() > LIVE_OUTPUT_CHARS {
            step.output = tools::shorten(&step.output, LIVE_OUTPUT_CHARS);
        }
        // Never what the user is asked to approve: they must see all of it. Still JSON
        // afterwards: the apps read it.
        if step.arguments.len() > LIVE_OUTPUT_CHARS && step.status != ToolStatus::AwaitingApproval {
            if let Ok(mut args) = serde_json::from_str(&step.arguments) {
                shorten_texts(&mut args);
                step.arguments = args.to_string();
            }
        }
    }
}

/// How a message spoken on a voice call starts (the phone app adds it and shows
/// it as a small phone chip).
pub const VOICE_PREFIX: &str = "[Voice call]";
const VOICE_INSTRUCTIONS: &str = "\n\nVoice call mode (the user's latest message starts with [Voice call]):
The user is talking to you on a voice call and your reply is read aloud. Their words were transcribed automatically, \
so allow for small mistakes. The user speaks only English or Greek: answer in the one they spoke, and never in any \
other language. If their message looks like another language or like nonsense, it is a transcription mistake: say \
in English that you didn't catch that and ask them to repeat. Keep what you say short and \
natural, 1–3 sentences unless they ask for more, with no markdown, lists, tables, visuals, emojis or URLs in the spoken part. \
Before a task that takes more than a few seconds, first say one short sentence (for example \"On it, give me a \
minute.\"). If the answer needs code, a table, links or a long report, say a one-sentence summary, then put the rest \
after a line that is exactly [details]. The app shows that part in the chat and doesn't read it aloud. Approvals \
can't be given by voice: when you need one, say that the user should check the screen.";

/// Whether a user message is a spoken turn from a voice call.
fn is_voice_message(content: &str) -> bool {
    content.starts_with(VOICE_PREFIX)
}

/// The extra instructions a reply gets for the kind of message it answers
/// (deep research or a voice call), or nothing for a normal message.
fn mode_instructions(research: bool, voice: bool) -> &'static str {
    if research {
        RESEARCH_INSTRUCTIONS
    } else if voice {
        VOICE_INSTRUCTIONS
    } else {
        ""
    }
}
/// Added to the history when the rounds run out.
const WRAP_UP_NOTE: &str = "[Note from I.R.I.S.] You have used every tool step allowed for this reply. Do not \
call any more tools. Give your final answer now from what you have found so far, and say briefly what you \
could not check yet.";
/// Added when the model hit its output limit: in the middle of its text, or of a step.
const CUT_OFF_NOTE: &str = "[Note from I.R.I.S.] Your last message was cut off: it was longer than one message can be. \
If you were answering, go on exactly where it stopped, without repeating anything. If you were starting a step (such \
as writing a long file), it was not run: do it in smaller parts.";
/// How often a reply may be cut off and go on.
const MAX_CUT_OFFS: u32 = 3;
/// Added when a reply ends while its own plan still has open steps (once per reply).
fn open_steps_note(open: &[&str]) -> String {
    format!(
        "[Note from I.R.I.S.] Your plan still has open steps: {}. Do them now. If one can't be done, isn't needed or \
         waits for something, set it to skipped with update_plan and tell the user in one line what is left. If \
         they are all done already, tick them off with update_plan and answer with exactly OK. Don't repeat what \
         you already said.",
        open.join("; ")
    )
}
/// Images are sent again only from this many of the latest messages with files.
const RECENT_IMAGE_MESSAGES: usize = 3;
/// Tool results from earlier replies are sent again only this long.
const OLD_TOOL_OUTPUT_CHARS: usize = 1_500;
/// What a tool result may add to the context at most.
const MAX_TOOL_OUTPUT_CHARS: usize = 16_000;
/// Commands print a lot that nobody needs; the start and the end are kept.
const MAX_COMMAND_OUTPUT_CHARS: usize = 10_000;

/// Whether the reply just before `current` read outside content (web pages,
/// connected services). Its text is still in the conversation and may have
/// steered this reply too, so the "ask before lasting changes" rule carries
/// over to it instead of starting fresh.
fn previous_reply_read_outside_content(state: &AppState, thread_id: &str, current: &str) -> bool {
    state.store.list_messages(thread_id).is_ok_and(|messages| read_outside_content_before(&messages, current))
}

fn read_outside_content_before(messages: &[Message], current: &str) -> bool {
    // A task another agent handed over says whether that agent had read outside content.
    let before: Vec<&Message> = messages.iter().take_while(|m| m.id != current).collect();
    let handed_over = before
        .iter()
        .rev()
        .find(|m| m.role == MessageRole::User)
        .is_some_and(|m| m.content.contains(crate::outside::TASK_NOTE_START));
    let last = messages.iter().rposition(|m| m.role == MessageRole::Assistant && m.id != current);
    handed_over
        || last.is_some_and(|i| {
            // (The morning brief has no steps: the note it was written from says what is in it.)
            let noted = i.checked_sub(1).is_some_and(|n| messages[n].role == MessageRole::User && messages[n].content.contains(crate::outside::OUTSIDE_LABEL));
            noted || crate::outside::reply_read_outside(&messages[i])
        })
}

/// What the agent was asked to do now (the newest message from the user, another agent or a
/// routine), and up to three requests before it, oldest first: a short "yes, go on" only
/// makes sense with them. A chat goes on forever, so older ones say nothing about today's work.
fn requests(messages: &[Message]) -> (String, Vec<String>) {
    // The engine's own notes in the chat aren't requests.
    const NOTES: [&str; 3] = [crate::team::UPDATE_PREFIX, crate::design::SETUP_PREFIX, crate::develop::RELEASE_PREFIX];
    let mut asked = messages
        .iter()
        .rev()
        .filter(|m| m.role == MessageRole::User && !NOTES.iter().any(|n| m.content.starts_with(n)))
        .map(|m| if m.content.trim().is_empty() { "(only files, no text)".to_owned() } else { m.content.clone() });
    let now = asked.next().unwrap_or_default();
    let mut before: Vec<String> = asked.take(3).collect();
    before.reverse();
    (now, before)
}

pub async fn run(state: AppState, agent: Agent, thread_id: String, reply_id: String, cancel: CancellationToken) {
    carry_on(state, agent, thread_id, reply_id, cancel, Vec::new()).await;
}

/// Picks up the replies a restart cut off, from their last finished step. Their chats are
/// claimed right away (new messages queue up behind them); the replies go on once the
/// provider can be reached. Returns how many go on and how many are given up.
pub fn resume_interrupted(st: &AppState) -> (usize, usize) {
    let (mut resumed, mut failed) = (0, 0);
    for m in st.store.interrupted_messages().unwrap_or_default() {
        let agent = st.store.get_thread(&m.thread_id).ok().flatten().and_then(|t| st.store.get_agent(&t.agent_id).ok().flatten());
        // An update of I.R.I.S. itself restarts the engine on purpose and has its own way back
        // (see `develop::resume`).
        let updating = m.rounds.last().is_some_and(|r| r.tools.iter().any(|t| t.name == "code_install"));
        let fresh = iris_core::now_ms() - m.created_at < RESUME_WITHIN_MS;
        let claimed = agent.filter(|_| fresh && !updating).and_then(|a| {
            let again = st.store.count_resume(&m.id).unwrap_or(i64::MAX);
            (again <= MAX_RESUMES).then(|| crate::api::claim_reply(st, &m, &a).map(|cancel| (a, cancel))).flatten()
        });
        let Some((agent, cancel)) = claimed else {
            let _ = st.store.fail_interrupted_message(&m.id);
            failed += 1;
            continue;
        };
        info!("continuing {}'s reply {} after the restart ({} steps so far)", agent.name, m.id, m.rounds.len());
        resumed += 1;
        let st = st.clone();
        tokio::spawn(async move {
            // After a restart of the whole computer the network may need a moment.
            st.wait_until_online(std::time::Duration::from_secs(180)).await;
            carry_on(st, agent, m.thread_id, m.id, cancel, m.rounds).await;
        });
    }
    (resumed, failed)
}

/// What a step that was running when the engine stopped says instead of a result.
const CUT_OFF: &str = "[I.R.I.S. restarted while this was running, so its result is lost. It may have done its work, \
                       part of it or nothing: check before you repeat it.]";

/// The rounds of an interrupted reply, ready to go on from: steps without a result get one
/// that says so, and calls still waiting for the user's approval are taken out and returned,
/// to be asked again.
fn settle_rounds(mut rounds: Vec<Round>) -> (Vec<Round>, Vec<ToolCall>) {
    // Text of a step that hadn't come to its tools yet: the model writes it again.
    while rounds.last().is_some_and(|r| r.tools.is_empty()) {
        rounds.pop();
    }
    let mut ask_again = Vec::new();
    if let Some(last) = rounds.last_mut() {
        last.tools.retain(|t| {
            let waiting = t.status == ToolStatus::AwaitingApproval;
            if waiting {
                ask_again.push(ToolCall { id: t.id.clone(), name: t.name.clone(), arguments: t.arguments.clone() });
            }
            !waiting
        });
    }
    for step in rounds.iter_mut().flat_map(|r| r.tools.iter_mut()).filter(|t| t.status == ToolStatus::Running) {
        step.status = ToolStatus::Error;
        step.output = CUT_OFF.into();
        step.finished_at = Some(now_ms());
    }
    (rounds, ask_again)
}

/// Generates a reply; `rounds` are the ones it already has after a restart.
async fn carry_on(
    state: AppState,
    agent: Agent,
    thread_id: String,
    reply_id: String,
    cancel: CancellationToken,
    rounds: Vec<Round>,
) {
    let resumed = !rounds.is_empty();
    let (rounds, ask_again) = settle_rounds(rounds);
    let steps = || rounds.iter().flat_map(|r| &r.tools);
    let read_web = steps().any(|t| crate::outside::taints(&t.name, t.status == ToolStatus::Done, &t.output));
    // Private text the leak check looks for: this reply's own (after a restart), what came with
    // a task, and what earlier replies read.
    let mut private: String = steps()
        .filter(|t| t.status == ToolStatus::Done && crate::outside::is_private_result(&t.name, &t.arguments))
        .map(|t| format!("\n{}", t.output))
        .collect();
    private.push_str(&crate::outside::take_handed(&thread_id));
    let earlier = state.store.list_messages(&thread_id).map(|m| crate::outside::earlier_private(&m, &reply_id)).unwrap_or_default();
    let plan = steps()
        .filter(|t| t.name == "update_plan" && t.status == ToolStatus::Done)
        .last()
        .and_then(|t| tools::plan::parse(&t.arguments).ok());
    let mut reply = Reply {
        state: &state,
        agent: &agent,
        thread_id: &thread_id,
        reply_id: &reply_id,
        rounds,
        resumed,
        ask_again,
        plan,
        reminded: false,
        repeats: Default::default(),
        pending_images: Vec::new(),
        handed_off: Vec::new(),
        granted: Vec::new(),
        read_web: read_web || previous_reply_read_outside_content(&state, &thread_id, &reply_id),
        private,
        earlier_private: earlier,
        research: false,
        voice: false,
        commands: Vec::new(),
        cleared: Vec::new(),
        cached_tokens: None,
    };
    let result = reply.generate(&cancel).await;
    // Saved before the chat counts as free: whoever comes next (a queued message, a
    // coordinator collecting this result) has to find the finished reply.
    let saved = state.store.finish_message(&reply_id, &result);
    state.runs.lock().unwrap().remove(&thread_id);
    state.emit(Event::RunFinished {
        agent_id: agent.id.clone(),
        thread_id: thread_id.clone(),
        message_id: reply_id.clone(),
        status: result.status.as_str().to_owned(),
    });
    info!(
        "reply {reply_id} in thread {thread_id}: {} ({} rounds, {} chars)",
        result.status.as_str(),
        result.rounds.len(),
        result.content.len()
    );

    match saved {
        // None: the thread was deleted while the reply was streaming.
        Ok(Some(message)) => state.emit(Event::MessageCompleted { message }),
        Ok(None) => {}
        Err(e) => error!("storing reply {reply_id}: {e}"),
    }
    // For the usage stats: how much of the input came from the provider's cache.
    if let Some(cached) = reply.cached_tokens {
        let _ = state.store.set_usage_cached(&reply_id, cached);
    }
    if let Ok(Some(thread)) = state.store.touch_thread(&thread_id) {
        state.emit(Event::ThreadUpdated { thread });
    }
    // Messages the user sent meanwhile go first, then team updates.
    crate::queue::start_next(&state, &thread_id);
    // A delegated task finished, or a coordinator's reply ended with results
    // still out: bring the coordinator back to report.
    crate::team::after_reply(&state, &thread_id);
}

impl Reply<'_> {
    /// The tools offered right now: the agent's own, those granted during
    /// this reply, and (for everyone but Iris) a way to ask for more.
    fn specs(&self) -> Vec<iris_providers::ToolSpec> {
        let mut enabled = tools::effective_tools(self.agent);
        enabled.extend(self.granted.iter().cloned());
        let mut specs = tools::specs_for(&enabled);
        if enabled.iter().any(|t| t == "mcp") {
            specs.extend(crate::google::specs(self.state));
            specs.extend(self.state.mcp.specs());
        }
        if enabled.iter().any(|t| t == "dev") {
            specs.extend(crate::develop::specs());
        }
        specs.push(tools::ask_user_spec());
        if self.agent.role != "main" {
            specs.retain(|s| !tools::COORDINATOR_ONLY.contains(&s.name.as_str()));
            specs.push(tools::request_tools_spec());
        }
        specs
    }

    /// `request_tools`: Iris reviews the request; granted tools are saved to
    /// the agent and offered from the next step of this reply.
    async fn request_tools(&mut self, call: &ToolCall) -> tools::ToolOutcome {
        let args: serde_json::Value = serde_json::from_str(&call.arguments).unwrap_or_default();
        let have: Vec<String> = tools::effective_tools(self.agent).into_iter().chain(self.granted.iter().cloned()).collect();
        let mut wanted: Vec<String> = args["tools"]
            .as_array()
            .map(|a| a.iter().filter_map(|t| t.as_str()).map(str::to_owned).collect())
            .unwrap_or_default();
        wanted.retain(|t| crate::design::DESIGNABLE_TOOLS.contains(&t.as_str()) && !have.contains(t));
        wanted.dedup();
        if wanted.is_empty() {
            return tools::ToolOutcome {
                ok: false,
                output: "Nothing to ask for: you already have those, or they can't be requested (team, models and \
                         settings stay with Iris)."
                    .into(),
                summary: "No new tools to ask for".into(),
            };
        }
        let reason = args["reason"].as_str().unwrap_or("the user asked for it");
        let (granted, declined, note) = crate::design::review_request(self.state, self.agent, &wanted, reason).await;
        if !granted.is_empty() {
            let mut all = self.agent.tools.clone();
            all.extend(self.granted.iter().cloned());
            all.extend(granted.iter().cloned());
            let patch = iris_core::AgentPatch { tools: Some(all), ..Default::default() };
            if let Ok(Some(agent)) = self.state.store.update_agent(&self.agent.id, patch) {
                self.state.emit(Event::AgentUpdated { agent });
            }
            self.granted.extend(granted.iter().cloned());
        }
        let mut output = if granted.is_empty() {
            "Iris granted nothing.".to_owned()
        } else {
            format!("Iris granted: {}. They work right away: do the task now.", granted.join(", "))
        };
        if !declined.is_empty() {
            output.push_str(&format!(" Declined: {}.", declined.join(", ")));
        }
        if !note.is_empty() {
            output.push_str(&format!(" Iris: {note}"));
        }
        let summary = match (granted.is_empty(), declined.is_empty()) {
            (false, true) => format!("Iris granted {}", granted.join(", ")),
            (false, false) => format!("Iris granted {} · declined {}", granted.join(", "), declined.join(", ")),
            _ => format!("Iris declined {}", declined.join(", ")),
        };
        tools::ToolOutcome { ok: !granted.is_empty(), output, summary }
    }

    /// The specialist (an idle, top-level agent that was given the same toolset) a
    /// coordinator should hand this call to, once per toolset per reply.
    fn specialist_for(&self, function: &str) -> Option<(&'static str, String)> {
        // Only the coordinator hands work to specialists.
        if self.agent.role != "main" {
            return None;
        }
        let toolset = tools::toolset_of(function).filter(|t| SPECIALIST_TOOLSETS.contains(t))?;
        if self.handed_off.contains(&toolset) {
            return None;
        }
        let agents = self.state.store.list_agents().ok()?;
        agents
            .into_iter()
            .find(|a| {
                a.id != self.agent.id
                    && a.role != "main"
                    && a.created_by.is_empty()
                    && a.tools.iter().any(|t| t == toolset)
                    && !self.state.is_agent_busy(&a.id)
            })
            .map(|a| (toolset, a.name))
    }
}

struct Reply<'a> {
    state: &'a AppState,
    agent: &'a Agent,
    thread_id: &'a str,
    reply_id: &'a str,
    rounds: Vec<Round>,
    /// Picked up after a restart, with the rounds it had.
    resumed: bool,
    /// Calls that were waiting for the user's approval when the engine stopped.
    ask_again: Vec<ToolCall>,
    /// The agent's to-do list for this reply (`update_plan`), once it made one.
    plan: Option<Vec<tools::plan::Step>>,
    /// Whether it was already reminded of steps it left open.
    reminded: bool,
    /// The same calls made again: what they returned last and how often in a row.
    repeats: std::collections::HashMap<String, (String, u32)>,
    /// Images an agent asked to see (view_image), shown to it next round.
    pending_images: Vec<String>,
    /// Toolsets a coordinator was already pointed to its specialist for
    /// (a second call goes through: the user wanted it done here).
    handed_off: Vec<&'static str>,
    /// Tools Iris granted during this reply (usable from the next step).
    granted: Vec<String>,
    /// Whether this reply has read web content (pages can carry prompt
    /// injections): lasting changes then ask the user, and Auto is stricter.
    read_web: bool,
    /// What the user's own tools returned in this reply (files, chats, command output…): what a
    /// planted instruction would want to carry out. Only used to spot it leaving (see `outside.rs`).
    private: String,
    /// The same from earlier replies of this chat, kept apart so it doesn't use up the room.
    earlier_private: String,
    /// The user asked for deep research (see [`RESEARCH_PREFIX`]).
    research: bool,
    /// The user is on a voice call (see [`VOICE_PREFIX`]): the reply is read aloud.
    voice: bool,
    /// Commands that ran in this reply (auto-approved or approved by the user), oldest
    /// first: context for the auto-mode reviewer.
    commands: Vec<String>,
    /// The same with the text of the scripts they ran (see [`crate::autoapprove::fingerprint`]):
    /// an exact rerun needs no new review.
    cleared: Vec<String>,
    /// Input served from the provider's cache over the whole reply (usage stats).
    cached_tokens: Option<i64>,
}

/// Toolsets that make an agent a specialist: a coordinator reaching for one is pointed to the
/// agent that was given it. The shell isn't one: agents of every kind have it (a site
/// builder's shell doesn't make it the one to check the server's health).
const SPECIALIST_TOOLSETS: &[&str] = &["system"];

/// Token usage and model across all rounds.
#[derive(Default)]
struct Totals {
    model: Option<String>,
    prompt_tokens: i64,
    completion_tokens: i64,
    /// Input served from the provider's cache, when it says (DeepSeek does).
    cached_tokens: Option<i64>,
    reported: bool,
    /// The last model call's prompt + completion: how full the context is.
    context: Option<i64>,
}

impl Totals {
    fn add(&mut self, u: &iris_providers::Usage) {
        if let Some(hit) = u.prompt_cache_hit_tokens {
            self.cached_tokens = Some(self.cached_tokens.unwrap_or(0) + i64::from(hit));
        }
        self.prompt_tokens += i64::from(u.prompt_tokens);
        self.completion_tokens += i64::from(u.completion_tokens);
        self.reported = true;
        self.context = Some(i64::from(u.prompt_tokens) + i64::from(u.completion_tokens));
    }
}

/// The provider and model a reply is using right now.
struct Conn {
    provider_name: String,
    model: String,
    client: OpenAiCompatible,
    /// DeepSeek's thinking mode needs earlier reasoning sent back.
    deepseek: bool,
}

/// Local servers (Ollama, LM Studio) need no key.
fn is_local(base_url: &str) -> bool {
    base_url.contains("://localhost") || base_url.contains("://127.0.0.1")
}

/// The gist of a provider error, for a one-line notice.
fn short_error(e: &str) -> String {
    let first = e.lines().next().unwrap_or(e);
    tools::truncate(first, 120)
}

impl Reply<'_> {
    async fn generate(&mut self, cancel: &CancellationToken) -> MessageResult {
        let Some(primary) = self.state.resolve_model(self.agent) else {
            return self.finish(
                MessageStatus::Error,
                Some("No AI provider is set up yet. Add one in Settings → Models & providers.".into()),
                Totals::default(),
            );
        };
        // The fallback steps in once per reply if the main provider fails.
        let mut fallback = self.state.fallback_model().filter(|f| *f != primary);
        let mut conn = match self.connect(&primary) {
            Ok(c) => c,
            Err(msg) => match fallback.take().and_then(|f| self.connect(&f).ok()) {
                Some(c) => c,
                None => return self.finish(MessageStatus::Error, Some(msg), Totals::default()),
            },
        };
        // A chat close to the context limit is compacted before it continues.
        let compaction = crate::compact::compact(self.state, self.agent, self.thread_id, &conn.client, &conn.model, false);
        let compacted = tokio::select! {
            done = compaction => done,
            _ = cancel.cancelled() => return self.finish(MessageStatus::Cancelled, None, Totals::default()),
        };
        match compacted {
            Ok(true) => self.state.set_activity(self.thread_id, "thinking", ""),
            Ok(false) => {}
            Err(e) => warn!("compacting {}'s chat failed: {e}", self.agent.name),
        }
        let latest_user = self
            .state
            .store
            .list_messages(self.thread_id)
            .ok()
            .and_then(|ms| ms.into_iter().rev().find(|m| m.role == MessageRole::User));
        self.research = latest_user.as_ref().is_some_and(|m| m.content.starts_with(RESEARCH_PREFIX));
        self.voice = latest_user.as_ref().is_some_and(|m| is_voice_message(&m.content));
        let mut history = match self.build_history(&conn) {
            Ok(h) => h,
            Err(e) => return self.finish(MessageStatus::Error, Some(format!("Could not load the conversation: {e}")), Totals::default()),
        };
        let ctx = ToolContext {
            http: self.state.http.clone(),
            workspace: self.state.data_dir.join("workspaces").join(&self.agent.id),
            search: self.state.search.read().unwrap().clone(),
        };
        let reasoning = Reasoning::parse(&self.state.reasoning_for(self.agent));
        let mut opts = ChatOptions { tools: self.specs(), reasoning, ..Default::default() };
        let mut totals = Totals::default();
        // Where this reply's own steps start in `history`, and whether it already compacted.
        let mut base = history.len();
        let mut compacted_mid_reply = false;
        let mut cut_offs = 0;
        if self.resumed {
            // What was waiting for the user's approval is put to them again.
            for call in std::mem::take(&mut self.ask_again) {
                let last = self.rounds.len() - 1;
                if self.run_tool(last, &call, &ctx, &conn, cancel).await.is_none() {
                    return self.finish(MessageStatus::Cancelled, None, totals);
                }
            }
            history.extend(rounds_as_history(self.rounds.clone(), MAX_TOOL_OUTPUT_CHARS, true));
            history.push(ChatMessage::new(
                Role::User,
                format!(
                    "[Note from I.R.I.S.] I.R.I.S. restarted while you were working on this. It is now {}. Carry on from where \
                     you were; don't start over or repeat what you already told the user.",
                    tools::now_line()
                ),
            ));
        }

        let mut round = self.rounds.len();
        while round < self.max_rounds() {
            if let Some(reason) = self.state.limit_reached(totals.prompt_tokens + totals.completion_tokens) {
                return self.finish(MessageStatus::Error, Some(reason), totals);
            }
            self.state.set_activity(self.thread_id, "thinking", "");
            self.rounds.push(Round::default());
            // Tools granted in the last step are offered from now on.
            opts.tools = self.specs();

            // ---- ask the model, streaming its output ----
            let (mut outcome, mut content, mut reasoning) = self.ask(&conn, &history, &opts, round, cancel).await;
            // The provider failed. Passing trouble gets a few more tries, further and further
            // apart; then (or at once, if trying again is pointless) the fallback takes over.
            let mut tries = 0;
            while let Some(Err(e)) = &outcome {
                let patience = if fallback.is_some() { TRIES_BEFORE_FALLBACK } else { RETRY_WAITS.len() };
                let mut notice = String::new();
                if e.is_transient() && tries < patience {
                    let wait = RETRY_WAITS[tries];
                    tries += 1;
                    warn!("{} failed ({e}); trying again in {wait} s ({tries} of {patience})", conn.provider_name);
                    self.state.set_activity(self.thread_id, "retrying", &format!("{} didn't answer, trying again", conn.provider_name));
                    tokio::select! {
                        _ = tokio::time::sleep(std::time::Duration::from_secs(wait)) => {}
                        _ = cancel.cancelled() => return self.finish(MessageStatus::Cancelled, None, totals),
                    }
                    self.state.set_activity(self.thread_id, "thinking", "");
                } else if let Some(next) = fallback.take().and_then(|f| self.connect(&f).ok()) {
                    warn!("{} failed ({e}); falling back to {} {}", conn.provider_name, next.provider_name, next.model);
                    notice = format!(
                        "_{} didn't respond ({}), so this answer comes from the fallback model {} ({})._\n\n",
                        conn.provider_name,
                        short_error(&e.to_string()),
                        next.model,
                        next.provider_name
                    );
                    conn = next;
                    tries = 0;
                    history[0] = ChatMessage::new(Role::System, system_prompt(self.state, self.agent, self.thread_id, &conn, self.research, self.voice));
                } else {
                    break;
                }
                // The step starts over: clients drop the half that had arrived.
                if !content.is_empty() || !reasoning.is_empty() {
                    self.publish();
                }
                if !notice.is_empty() {
                    self.state.emit(Event::MessageDelta {
                        thread_id: self.thread_id.to_owned(),
                        message_id: self.reply_id.to_owned(),
                        round,
                        content: Some(notice.clone()),
                        reasoning: None,
                    });
                }
                let retry = self.ask(&conn, &history, &opts, round, cancel).await;
                outcome = retry.0;
                content = notice + &retry.1;
                reasoning = retry.2;
            }
            self.rounds[round].content = content.clone();
            self.rounds[round].reasoning = reasoning.clone();

            let done = match outcome {
                None => return self.finish(MessageStatus::Cancelled, None, totals),
                Some(Err(e)) => return self.finish(MessageStatus::Error, Some(e.to_string()), totals),
                Some(Ok(done)) => done,
            };
            if let Some(u) = &done.usage {
                if let Some(hit) = u.prompt_cache_hit_tokens {
                    info!("{}: {} prompt tokens, {hit} from cache", self.agent.name, u.prompt_tokens);
                }
                totals.add(u);
            }
            totals.model = done.model.clone().or_else(|| Some(conn.model.clone()));

            // ---- cut off at the output limit: a step it was still writing can't be run ----
            let mut done = done;
            if done.finish_reason.as_deref() == Some("length") {
                done.tool_calls.retain(|c| serde_json::from_str::<serde_json::Value>(&c.arguments).is_ok());
                cut_offs += 1;
                if done.tool_calls.is_empty() && cut_offs <= MAX_CUT_OFFS {
                    warn!("{}: the answer was cut off at the output limit", self.agent.name);
                    let said = if content.is_empty() { "(cut off)".into() } else { content };
                    history.push(ChatMessage::assistant(said, reasoning, Vec::new()));
                    history.push(ChatMessage::new(Role::User, CUT_OFF_NOTE));
                    round += 1;
                    continue;
                }
            }

            // ---- a final answer ends the reply ----
            if done.tool_calls.is_empty() {
                // ---- unless its own plan says there is more to do ----
                if let Some(note) = self.unfinished(&content) {
                    self.reminded = true;
                    history.push(ChatMessage::assistant(content, reasoning, Vec::new()));
                    history.push(ChatMessage::new(Role::User, note));
                    round += 1;
                    continue;
                }
                return self.finish(MessageStatus::Complete, None, totals);
            }

            // ---- otherwise run the tools it asked for ----
            let calls: Vec<ToolCall> = done
                .tool_calls
                .into_iter()
                .map(|mut c| {
                    if c.id.is_empty() {
                        c.id = format!("call_{}", new_id());
                    }
                    c.arguments = tools::plain::with_purpose(&c.name, c.arguments);
                    c
                })
                .collect();
            history.push(ChatMessage::assistant(content, reasoning, calls.clone()));
            let mut left = calls.as_slice();
            while !left.is_empty() {
                // Lookups in a row don't depend on each other: they run at the same time.
                let together = left.iter().take_while(|c| self.only_looks(c)).count().max(1);
                let (now, later) = left.split_at(together);
                let outputs = match now {
                    [call] => self.run_tool(round, call, &ctx, &conn, cancel).await.map(|o| vec![o]),
                    _ => self.run_together(round, now, &ctx, cancel).await,
                };
                let Some(outputs) = outputs else { return self.finish(MessageStatus::Cancelled, None, totals) };
                history.extend(now.iter().zip(outputs).map(|(call, output)| ChatMessage::tool_result(&call.id, output)));
                left = later;
            }
            // A question was put to the user: the reply ends on it, and their
            // answer starts the next one.
            let asked = self.rounds[round].tools.iter().any(|t| t.name == "ask_user" && t.status == ToolStatus::Done);
            if asked {
                return self.finish(MessageStatus::Complete, None, totals);
            }
            // Images can only reach the model in a user message.
            if !self.pending_images.is_empty() {
                let images = std::mem::take(&mut self.pending_images);
                history.push(ChatMessage::user_with_images("[The image(s) you asked to view]", images));
            }
            // A long run of steps that reached the ceiling: the older messages are compacted
            // (once per reply) and the history rebuilt around this reply's steps so far.
            let ceiling = crate::compact::threshold(
                &conn.model,
                self.state.defaults.read().unwrap().context_window,
                crate::compact::chosen_for(self.state, self.agent),
            );
            if !compacted_mid_reply && totals.context.is_some_and(|c| c.max(0) as u64 >= ceiling) {
                compacted_mid_reply = true;
                let compaction = crate::compact::compact(self.state, self.agent, self.thread_id, &conn.client, &conn.model, true);
                let compacted = tokio::select! {
                    done = compaction => done,
                    _ = cancel.cancelled() => return self.finish(MessageStatus::Cancelled, None, totals),
                };
                match compacted {
                    Ok(true) => {
                        if let Ok(mut fresh) = self.build_history(&conn) {
                            let ours = history.split_off(base);
                            base = fresh.len();
                            fresh.extend(ours);
                            history = fresh;
                        }
                        self.state.set_activity(self.thread_id, "thinking", "");
                    }
                    Ok(false) => {}
                    Err(e) => warn!("compacting {}'s chat mid-reply failed: {e}", self.agent.name),
                }
            }
            round += 1;
        }

        // ---- out of rounds: one last call, tools off, for a final answer ----
        if let Some(reason) = self.state.limit_reached(totals.prompt_tokens + totals.completion_tokens) {
            return self.finish(MessageStatus::Error, Some(reason), totals);
        }
        self.state.set_activity(self.thread_id, "thinking", "");
        self.rounds.push(Round::default());
        let round = self.rounds.len() - 1;
        history.push(ChatMessage::new(Role::User, WRAP_UP_NOTE));
        let final_opts = ChatOptions { no_tool_calls: true, ..opts.clone() };
        let (outcome, content, reasoning) = self.ask(&conn, &history, &final_opts, round, cancel).await;
        self.rounds[round].content = content;
        self.rounds[round].reasoning = reasoning;
        match outcome {
            None => self.finish(MessageStatus::Cancelled, None, totals),
            Some(Err(e)) => self.finish(MessageStatus::Error, Some(e.to_string()), totals),
            Some(Ok(done)) => {
                if let Some(u) = &done.usage {
                    totals.add(u);
                }
                if self.rounds[round].content.trim().is_empty() {
                    return self.finish(
                        MessageStatus::Error,
                        Some(format!("Used all {round} tool steps without reaching an answer.")),
                        totals,
                    );
                }
                self.finish(MessageStatus::Complete, None, totals)
            }
        }
    }

    fn max_rounds(&self) -> usize {
        if self.plan.is_some() {
            MAX_PLANNED_ROUNDS
        } else if self.research {
            MAX_RESEARCH_ROUNDS
        } else {
            MAX_ROUNDS
        }
    }

    /// The reminder for a reply that is about to end with steps of its plan still open, unless
    /// it ends for a good reason: it asks the user something, or waits for others' work.
    fn unfinished(&self, answer: &str) -> Option<String> {
        let open = tools::plan::open(self.plan.as_deref()?);
        let waiting = answer.trim_end().ends_with(['?', '\u{37e}'])
            || self.state.followups.lock().unwrap().values().any(|(_, coordinator, _)| coordinator == self.thread_id)
            || crate::jobs::running_for(&self.agent.id);
        (!open.is_empty() && !self.reminded && !self.voice && !waiting).then(|| open_steps_note(&open))
    }

    /// Whether a call only looks something up: it changes nothing, needs nobody's approval and
    /// can run next to others.
    fn only_looks(&self, call: &ToolCall) -> bool {
        const LOOKUPS: &[&str] = &[
            "web_search", "web_fetch", "get_time", "list_files", "search_files", "read_file", "search_chats", "about_iris", "use_skill",
            "list_agents", "check_task", "system_status", "app_updates", "search_apps", "get_settings", "list_models", "list_routines",
            "list_accounts", "code_status", "code_search", "code_read", "code_diff", "mail_search", "mail_read", "calendar_events",
        ];
        LOOKUPS.contains(&call.name.as_str())
            && self.specs().iter().any(|s| s.name == call.name)
            && self.specialist_for(&call.name).is_none()
            && self.leak_note(call).is_none()
            && self.times_repeated(call) < REPEATS_STOPPED
    }

    /// Runs lookups at the same time and returns their results in the order they were asked
    /// for. `None` means the reply was cancelled meanwhile.
    async fn run_together(&mut self, round: usize, calls: &[ToolCall], ctx: &ToolContext, cancel: &CancellationToken) -> Option<Vec<String>> {
        use futures_util::StreamExt;
        let first = self.rounds[round].tools.len();
        for call in calls {
            self.begin_step(round, call);
        }
        self.publish();
        let what = format!("{} (and {} more)", tools::plain::doing(&calls[0]), calls.len() - 1);
        self.state.set_activity(self.thread_id, &calls[0].name, &what);

        let (st, me, thread, tainted, private) = (self.state, self.agent, self.thread_id, self.read_web, self.private.clone());
        let private = private.as_str();
        let work: Vec<_> = calls
            .iter()
            .enumerate()
            .map(|(i, call)| async move {
                let started = now_ms();
                (i, started, execute(st, me, thread, ctx, call, tainted, private).await)
            })
            .collect();
        let mut running = futures_util::stream::iter(work).buffer_unordered(MAX_TOGETHER);
        let mut outputs = vec![String::new(); calls.len()];
        loop {
            let next = tokio::select! {
                n = running.next() => n,
                _ = cancel.cancelled() => {
                    // `finish` marks the steps still open as stopped.
                    return None;
                }
            };
            let Some((i, started, outcome)) = next else { return Some(outputs) };
            outputs[i] = self.settle(round, first + i, &calls[i], outcome, None, ctx, started);
        }
    }

    /// How often this exact call was already made with the same result each time.
    fn times_repeated(&self, call: &ToolCall) -> u32 {
        self.repeats.get(&repeat_key(call)).map_or(0, |(_, n)| *n)
    }

    /// The client for a provider and model, or why it can't be used.
    fn connect(&self, (provider_id, model): &(String, String)) -> Result<Conn, String> {
        let providers = self.state.providers.read().unwrap();
        let Some(p) = providers.get(provider_id) else {
            return Err(format!("Unknown provider {provider_id:?}. Check Settings → Models & providers."));
        };
        if p.key_source == crate::providers::KeySource::None && !is_local(&p.base_url) {
            return Err(format!("No API key is set for {}. Add your key in Settings → Models & providers.", p.name));
        }
        Ok(Conn {
            provider_name: p.name.clone(),
            model: model.clone(),
            client: p.client.clone(),
            deepseek: p.base_url.contains("deepseek"),
        })
    }

    /// One model call, streaming its text and thinking to clients. The
    /// outcome is `None` if the reply was stopped meanwhile.
    async fn ask(
        &self,
        conn: &Conn,
        history: &[ChatMessage],
        opts: &ChatOptions,
        round: usize,
        cancel: &CancellationToken,
    ) -> (Option<Result<Completion, ProviderError>>, String, String) {
        // Only DeepSeek wants its earlier reasoning back; others may reject it.
        let stripped: Vec<ChatMessage>;
        let messages = if conn.deepseek {
            history
        } else {
            stripped = history
                .iter()
                .cloned()
                .map(|mut m| {
                    m.reasoning_content.clear();
                    m
                })
                .collect();
            &stripped
        };
        let mut content = String::new();
        let mut reasoning = String::new();
        // Words that arrived within a moment of each other go out together: a message to every
        // app (sealed, through the relay) for each single one is a lot of work for nothing.
        let mut held = (String::new(), String::new());
        let mut sent: Option<std::time::Instant> = None;
        let send = |held: &mut (String, String)| {
            let (text, thinking) = std::mem::take(held);
            if text.is_empty() && thinking.is_empty() {
                return;
            }
            self.state.emit(Event::MessageDelta {
                thread_id: self.thread_id.to_owned(),
                message_id: self.reply_id.to_owned(),
                round,
                content: Some(text).filter(|s| !s.is_empty()),
                reasoning: Some(thinking).filter(|s| !s.is_empty()),
            });
        };
        let outcome = {
            let stream = conn.client.stream_chat(&conn.model, messages, opts, |delta| {
                match delta {
                    Delta::Content(s) => {
                        content.push_str(&s);
                        held.0.push_str(&s);
                    }
                    Delta::Reasoning(s) => {
                        reasoning.push_str(&s);
                        held.1.push_str(&s);
                    }
                    Delta::ToolCallStarted { name, .. } => {
                        // Writing a whole file takes a while: say so already. (A command waits
                        // for its own words.)
                        if name != "run_command" {
                            self.state.set_activity(self.thread_id, &name, "");
                        }
                        return send(&mut held);
                    }
                }
                if sent.is_none_or(|t| t.elapsed() >= DELTA_EVERY) {
                    sent = Some(std::time::Instant::now());
                    send(&mut held);
                }
            });
            tokio::pin!(stream);
            tokio::select! {
                result = &mut stream => Some(result),
                _ = cancel.cancelled() => None,
            }
            // The stream (and its borrow of `content`/`reasoning`) ends here.
        };
        send(&mut held);
        (outcome, content, reasoning)
    }

    /// Runs one tool call (asking for approval first if needed) and returns
    /// the text for the model. `None` means the reply was cancelled meanwhile.
    async fn run_tool(
        &mut self,
        round: usize,
        call: &ToolCall,
        ctx: &ToolContext,
        conn: &Conn,
        cancel: &CancellationToken,
    ) -> Option<String> {
        let mut started = now_ms();
        let idx = self.begin_step(round, call);
        self.state.set_activity(self.thread_id, &call.name, &tools::plain::doing(call));

        // Going in circles: the same call would only bring the same answer.
        if self.times_repeated(call) >= REPEATS_STOPPED {
            let text = format!(
                "Not run: you have made this exact call {REPEATS_STOPPED} times and got the same result each time. Try something \
                 different, or tell the user what is in the way and end your reply."
            );
            self.end_step(round, idx, ToolStatus::Error, "Stopped going in circles".into(), text.clone(), started);
            return Some(text);
        }
        let allowed = self.specs().iter().any(|s| s.name == call.name);
        // A coordinator about to do a specialist's job: suggest handing it over.
        if allowed {
            if let Some((toolset, specialist)) = self.specialist_for(&call.name) {
                self.handed_off.push(toolset);
                let text = format!(
                    "Not run: {specialist} is your specialist for this. Hand the task to {specialist} with \
                     delegate_task, tell the user in one line, and report its result when the update arrives. Only \
                     if the user asked you to do it yourself, call this tool again."
                );
                self.end_step(round, idx, ToolStatus::Error, format!("{specialist} covers this · handing it over"), text.clone(), started);
                return Some(text);
            }
        }
        // Auto mode: a safety check may approve a command instead of the user.
        let mut auto = None;
        let mut why_ask = None;
        let mode = self.state.auto_mode_for(self.agent);
        if allowed && call.name == "run_command" && mode != crate::api::AutoMode::Off {
            self.state.set_activity(self.thread_id, "reviewing", &tools::plain::doing(call));
            let command = serde_json::from_str::<serde_json::Value>(&call.arguments)
                .ok()
                .and_then(|v| v["command"].as_str().map(str::to_owned))
                .unwrap_or_default();
            let (task, before) = requests(&self.state.store.list_messages(self.thread_id).unwrap_or_default());
            // The same command already ran in this reply (agents often rerun one): no new review.
            // Except the truly dangerous: the user said yes to one run, not to every one. A
            // changed script makes it another command.
            let repeat = self.cleared.contains(&crate::autoapprove::fingerprint(&command, &ctx.workspace))
                && !crate::autoapprove::always_asks(&command, &ctx.workspace);
            // Auto: a normal review. Full: a lenient one that only stops the catastrophic.
            let review = async {
                if repeat {
                    return (crate::autoapprove::Verdict::Allow("same command as earlier in this reply".into()), 0);
                }
                let rctx = crate::autoapprove::Context {
                    workspace: &ctx.workspace,
                    task: &task,
                    before: &before,
                    read_web: self.read_web,
                    earlier: &self.commands,
                };
                crate::autoapprove::review(&conn.client, &conn.model, mode, &rctx, &command).await
            };
            let (verdict, tokens) = tokio::select! {
                v = review => v,
                _ = cancel.cancelled() => {
                    self.end_step(round, idx, ToolStatus::Cancelled, "Stopped".into(), String::new(), started);
                    return None;
                }
            };
            let _ = self.state.store.add_usage(tokens);
            match verdict {
                crate::autoapprove::Verdict::Allow(reason) => auto = Some(reason),
                crate::autoapprove::Verdict::Ask(reason) => {
                    self.set_step(round, idx, |s| s.auto_approved = None);
                    info!("auto mode asks the user: {reason}");
                    why_ask = Some(reason);
                }
            }
            self.state.set_activity(self.thread_id, &call.name, &tools::plain::doing(call));
        }
        if let Some(reason) = &auto {
            let reason = reason.clone();
            self.set_step(round, idx, |s| s.auto_approved = Some(reason));
        } else if allowed
            && (tools::needs_approval(&call.name)
                || (self.read_web && tools::asks_after_web(call, mode == crate::api::AutoMode::Full))
                || (call.name.starts_with(tools::MCP_PREFIX) && self.state.mcp.needs_approval(&self.state.data_dir, &call.name))
                || crate::develop::needs_approval(&call.name)
                || crate::system::needs_approval(call, mode)
                || crate::routines::needs_approval(call, mode)
                || crate::settings::needs_approval(call, mode)
                || self.leak_note(call).is_some()
                || crate::browser::needs_approval(self.state, &self.agent.id, call, mode).await)
        {
            self.state.set_activity(self.thread_id, "waiting", &tools::plain::doing(call));
            let why = why_ask.unwrap_or_else(|| self.why_it_asks(call, mode).to_owned());
            match self.wait_for_approval(round, idx, call, why, cancel).await {
                Some(true) => {
                    self.state.set_activity(self.thread_id, &call.name, &tools::plain::doing(call));
                    // Time the command itself, not how long it waited for the user.
                    started = now_ms();
                    self.set_step(round, idx, |s| {
                        s.status = ToolStatus::Running;
                        s.summary = tools::plain::doing(call);
                        s.started_at = started;
                    });
                }
                Some(false) => {
                    let text = "The user denied this action. Do not retry it; ask them or continue without it.".to_owned();
                    self.end_step(round, idx, ToolStatus::Denied, "Denied by you".into(), text.clone(), started);
                    return Some(text);
                }
                None => {
                    self.end_step(round, idx, ToolStatus::Cancelled, "Stopped".into(), String::new(), started);
                    return None;
                }
            }
        } else {
            self.publish();
        }

        if allowed && call.name == "run_command" {
            if let Some(command) =
                serde_json::from_str::<serde_json::Value>(&call.arguments).ok().and_then(|v| v["command"].as_str().map(str::to_owned))
            {
                self.cleared.push(crate::autoapprove::fingerprint(&command, &ctx.workspace));
                self.commands.push(command);
            }
        }
        // A task takes along what its writer knows to be the user's own text.
        let handed = if call.name == "delegate_task" { format!("{}{}", self.private, self.earlier_private) } else { String::new() };
        // How things are now, for the user's Undo.
        let was = if allowed { crate::undo::before(self.state, self.agent, call) } else { None };
        let outcome = if allowed && call.name == "ask_user" {
            tools::ask_user(call)
        } else if allowed && call.name == "request_tools" {
            self.state.set_activity(self.thread_id, "request_tools", "Asking Iris for tools");
            self.request_tools(call).await
        } else if allowed && call.name == "view_image" {
            let (outcome, image) = self.view_image(ctx, call);
            self.pending_images.extend(image);
            outcome
        } else if allowed {
            tokio::select! {
                o = execute(self.state, self.agent, self.thread_id, ctx, call, self.read_web, &handed) => o,
                _ = cancel.cancelled() => {
                    self.end_step(round, idx, ToolStatus::Cancelled, "Stopped".into(), String::new(), started);
                    return None;
                }
            }
        } else {
            tools::ToolOutcome {
                ok: false,
                output: format!("Error: the tool `{}` is not available to you.", call.name),
                summary: format!("Unavailable tool {}", call.name),
            }
        };
        if let Some(was) = was.filter(|_| outcome.ok) {
            self.rounds[round].tools[idx].change_id =
                crate::undo::after(self.state, self.agent, self.thread_id, self.reply_id, call, &outcome.summary, was);
        }
        Some(self.settle(round, idx, call, outcome, auto, ctx, started))
    }

    /// Adds a step to the round, as running, and returns its place there.
    fn begin_step(&mut self, round: usize, call: &ToolCall) -> usize {
        self.rounds[round].tools.push(ToolStep {
            id: call.id.clone(),
            name: call.name.clone(),
            arguments: call.arguments.clone(),
            status: ToolStatus::Running,
            summary: tools::plain::doing(call),
            output: String::new(),
            approval_id: None,
            auto_approved: None,
            change_id: None,
            undone: false,
            started_at: now_ms(),
            finished_at: None,
        });
        self.rounds[round].tools.len() - 1
    }

    /// Takes in what a tool returned: notes what it means for the rest of the reply, fits it
    /// to size and ends the step. Returns the text for the model.
    #[allow(clippy::too_many_arguments)]
    fn settle(
        &mut self,
        round: usize,
        idx: usize,
        call: &ToolCall,
        outcome: tools::ToolOutcome,
        auto: Option<String>,
        ctx: &ToolContext,
        started: i64,
    ) -> String {
        if call.name == "update_plan" && outcome.ok {
            self.plan = tools::plan::parse(&call.arguments).ok();
        }
        // Connected services' results are outside content too (emails, issues…).
        // (And a finished task from an agent that had read outside content.)
        if crate::outside::taints(&call.name, outcome.ok, &outcome.output) {
            self.read_web = true;
        }
        let mut output = self.fit(&call.name, &outcome.output, &ctx.workspace);
        // The same call with the same result again and again: say so before it costs more.
        let (last, times) = self.repeats.entry(repeat_key(call)).or_default();
        if *last == outcome.output {
            *times += 1;
        } else {
            (*last, *times) = (outcome.output.clone(), 1);
        }
        if *times >= REPEATS_NOTED {
            output.push_str(&format!(
                "\n\n[Note from I.R.I.S.: you have made this exact call {times} times with the same result. Repeating it won't help: \
                 try something different, or tell the user what is in the way.]"
            ));
        }
        // What the user's own tools returned, kept to spot it leaving in a web address (capped).
        if outcome.ok && crate::outside::is_private_result(&call.name, &call.arguments) && self.private.len() < crate::outside::MAX_PRIVATE {
            self.private.push('\n');
            self.private.push_str(&output);
        }
        // Results from outside carry a label for the model (and show it in the step).
        let output = crate::outside::label(&call.name, outcome.ok, output);
        let status = if outcome.ok { ToolStatus::Done } else { ToolStatus::Error };
        let summary = if auto.is_some() { format!("{} · auto-approved", outcome.summary) } else { outcome.summary };
        self.end_step(round, idx, status, summary, output.clone(), started);
        output
    }

    /// A result cut to what the model should get. The whole of a long one is kept in the
    /// agent's workspace, if it has a way to look there.
    fn fit(&self, tool: &str, output: &str, workspace: &std::path::Path) -> String {
        let max = if matches!(tool, "run_command" | "check_command") { MAX_COMMAND_OUTPUT_CHARS } else { MAX_TOOL_OUTPUT_CHARS };
        if output.chars().count() <= max {
            return output.to_owned();
        }
        let short = tools::shorten(output, max);
        let can_look = tools::effective_tools(self.agent).iter().any(|t| t == "files");
        match can_look.then(|| tools::keep_full(workspace, tool, output)).flatten() {
            Some(path) => format!("{short}\n\n[The whole output is saved in {path}: use search_files or read_file on it if you need the rest.]"),
            None => short,
        }
    }

    /// Loads an image file for the model to look at (any folder except the
    /// app's own data, where the keys are).
    fn view_image(&self, ctx: &ToolContext, call: &ToolCall) -> (tools::ToolOutcome, Option<String>) {
        let args: serde_json::Value = serde_json::from_str(&call.arguments).unwrap_or_default();
        let raw = args["path"].as_str().unwrap_or_default().trim();
        let path = if std::path::Path::new(raw).is_absolute() { std::path::PathBuf::from(raw) } else { ctx.workspace.join(raw) };
        let fail = |msg: String| (tools::ToolOutcome { ok: false, output: format!("Error: {msg}"), summary: format!("Couldn't view {raw}") }, None);
        // Both before touching the path: opening one on another computer would already connect
        // to it, and sign in there with this account.
        if crate::attachments::kind_of(raw) != "image" {
            return fail("only images (png, jpg, gif, webp) can be viewed; read text files with read_file or a command".into());
        }
        if !tools::on_this_computer(&path) {
            return fail("only images on this computer's own drives can be viewed, not on a network address or drive".into());
        }
        let real = match std::fs::canonicalize(&path) {
            Ok(p) => p,
            Err(e) => return fail(format!("can't open {raw}: {e}")),
        };
        let data_dir = std::fs::canonicalize(&*self.state.data_dir).unwrap_or_else(|_| (*self.state.data_dir).clone());
        let in_workspace = std::fs::canonicalize(&ctx.workspace).is_ok_and(|w| real.starts_with(w));
        if real.starts_with(&data_dir) && !in_workspace {
            return fail("that folder holds the app's own data and keys".into());
        }
        if crate::attachments::kind_of(&real.to_string_lossy()) != "image" {
            return fail("only images (png, jpg, gif, webp) can be viewed; read text files with read_file or a command".into());
        }
        match crate::attachments::image_data_url(&real) {
            Some(url) => (
                tools::ToolOutcome {
                    ok: true,
                    output: format!("{} is shown to you in the next message.", real.display()),
                    summary: format!("Looked at {}", real.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()),
                },
                Some(url),
            ),
            None => fail("the image is unreadable or larger than 20 MB".into()),
        }
    }

    /// A user message's text with its attached files: text files inline,
    /// images as images (or a note, for older ones).
    fn with_attachments(&self, m: &Message, images: bool, full: bool) -> (String, Vec<String>) {
        let mut text = m.content.clone();
        let mut urls = Vec::new();
        for a in &m.attachments {
            let path = crate::attachments::path_of(&self.state.data_dir, self.thread_id, a);
            match a.kind.as_str() {
                "image" if images => match crate::attachments::image_data_url(&path) {
                    Some(url) => {
                        text.push_str(&format!("\n\n[Attached image: {}]", a.name));
                        urls.push(url);
                    }
                    None => text.push_str(&format!("\n\n[Attached image {} could not be read]", a.name)),
                },
                "image" => text.push_str(&format!("\n\n[Image {} was attached earlier]", a.name)),
                "text" | "pdf" => match crate::attachments::text_of(&path, &a.kind, full) {
                    Some(body) => text.push_str(&format!("\n\n[Attached file: {}]\n```\n{body}\n```", a.name)),
                    None => text.push_str(&format!("\n\n[Attached file {} could not be read]", a.name)),
                },
                _ => text.push_str(&format!(
                    "\n\n[Attached file {} ({} bytes), saved at {}]",
                    a.name,
                    a.size,
                    path.display()
                )),
            }
        }
        (text, urls)
    }

    /// Pauses until the user approves or denies the step. `None` if the reply
    /// is stopped first.
    /// Why this call needs the user: it would carry the user's own text (from their files,
    /// chats, memory or services) out in a web address or a form, in a reply that has read
    /// outside content. That is how a planted instruction sends data away. (A heuristic: it
    /// doesn't see text that was encoded first.)
    fn leak_note(&self, call: &ToolCall) -> Option<String> {
        if !self.read_web {
            return None;
        }
        let args: serde_json::Value = serde_json::from_str(&call.arguments).ok()?;
        let candidate = match call.name.as_str() {
            "web_fetch" | "browser_open" => args["url"].as_str()?,
            "browser_type" => args["text"].as_str()?,
            "web_search" => args["query"].as_str()?,
            _ => return None,
        };
        let mut private = format!("{}\n{}", self.private, self.earlier_private);
        // What the agent remembers about the user, and the summary of earlier chat, count too.
        for text in [
            crate::memory::read(&crate::memory::memory_path(&self.state.data_dir, &self.agent.id)),
            crate::memory::read(&crate::memory::user_path(&self.state.data_dir)),
            self.state.store.get_thread(self.thread_id).ok().flatten().map(|t| t.summary).unwrap_or_default(),
        ] {
            private.push('\n');
            private.push_str(&text);
        }
        let leaks = if call.name == "web_search" { crate::outside::search_leaks } else { crate::outside::leaks };
        leaks(candidate, &private).then(|| {
            "This contains text that also appears in your files, chats, memory or connected services, in a reply that has read \
             web pages or connected services. A planted instruction may be sending it away. Approve only if you meant this."
                .to_owned()
        })
    }

    /// Why a step waits for the user when no safety check looked at it, in simple words.
    fn why_it_asks(&self, call: &ToolCall, mode: crate::api::AutoMode) -> &'static str {
        if self.leak_note(call).is_some() {
            return "It may be sending your private text to a website.";
        }
        match call.name.as_str() {
            "run_command" => "You chose to OK every command of this agent.",
            "dismiss_agent" => "This deletes the agent and its chats.",
            "install_app" => "This adds a program to the server.",
            "uninstall_app" => "This removes a program from the server.",
            "update_apps" => "This updates programs on the server.",
            "windows_updates" => "This installs Windows updates.",
            "power" => "This can turn off or restart the server.",
            "code_apply" => "This changes I.R.I.S. itself.",
            "code_install" => "This installs a new version of I.R.I.S.",
            "mail_send" => "This sends a mail in your name.",
            "calendar_change" => "This changes your calendar.",
            "browser_login" => "It signs in with one of your saved accounts.",
            "browser_click" | "browser_type" => "This may send, order or pay for something.",
            "create_routine" if crate::routines::needs_approval(call, mode) => "This command would run by itself, on a schedule.",
            "change_setting" if crate::settings::needs_approval(call, mode) => "This changes an important setting.",
            name if name.starts_with(tools::MCP_PREFIX) => "It could change something in a connected service.",
            _ if self.read_web => "It read web pages first, so lasting changes need your OK.",
            _ => "This step always needs your OK.",
        }
    }

    async fn wait_for_approval(
        &mut self,
        round: usize,
        idx: usize,
        call: &ToolCall,
        reason: String,
        cancel: &CancellationToken,
    ) -> Option<bool> {
        let leak = self.leak_note(call);
        let approval = PendingApproval {
            id: new_id(),
            agent_id: self.agent.id.clone(),
            thread_id: self.thread_id.to_owned(),
            message_id: self.reply_id.to_owned(),
            tool: call.name.clone(),
            arguments: call.arguments.clone(),
            summary: tools::describe(call),
            created_at: now_ms(),
            reason: Some(reason),
            // Code changes show the user the whole diff; a possible leak says so.
            detail: match crate::develop::approval_detail(call).await.or(leak) {
                Some(d) => Some(d),
                None => crate::google::approval_detail(self.state, call).await,
            },
        };
        let (tx, rx) = oneshot::channel();
        self.state.approvals.lock().unwrap().insert(approval.id.clone(), (approval.clone(), tx));
        self.set_step(round, idx, |s| {
            s.status = ToolStatus::AwaitingApproval;
            s.summary = tools::describe(call);
            s.approval_id = Some(approval.id.clone());
        });
        self.state.emit(Event::ApprovalRequested { approval: approval.clone() });

        let decision = tokio::select! {
            d = rx => Some(d.unwrap_or(false)),
            _ = cancel.cancelled() => None,
        };
        self.state.approvals.lock().unwrap().remove(&approval.id);
        self.state.emit(Event::ApprovalResolved {
            approval_id: approval.id.clone(),
            agent_id: self.agent.id.clone(),
            approved: decision == Some(true),
        });
        self.set_step(round, idx, |s| s.approval_id = None);
        decision
    }

    fn set_step(&mut self, round: usize, idx: usize, f: impl FnOnce(&mut ToolStep)) {
        f(&mut self.rounds[round].tools[idx]);
        self.publish();
    }

    fn end_step(&mut self, round: usize, idx: usize, status: ToolStatus, summary: String, output: String, started: i64) {
        let finished = now_ms();
        let step = &mut self.rounds[round].tools[idx];
        step.status = status;
        step.summary = summary;
        step.output = output;
        step.finished_at = Some(finished);
        let entry = ToolLogEntry {
            id: new_id(),
            agent_id: self.agent.id.clone(),
            thread_id: self.thread_id.to_owned(),
            message_id: self.reply_id.to_owned(),
            tool: step.name.clone(),
            arguments: step.arguments.clone(),
            status,
            summary: step.summary.clone(),
            started_at: started,
            duration_ms: finished - started,
        };
        if let Err(e) = self.state.store.log_tool(&entry) {
            warn!("writing the tool log: {e}");
        }
        self.publish();
    }

    /// Saves the rounds so far and tells clients (with long outputs shortened: this goes out
    /// at every step, over a phone's connection too).
    fn publish(&self) {
        if let Err(e) = self.state.store.save_rounds(self.reply_id, &self.rounds) {
            warn!("saving reply progress: {e}");
        }
        let mut rounds = self.rounds.clone();
        lighten(&mut rounds);
        self.state.emit(Event::MessageProgress {
            thread_id: self.thread_id.to_owned(),
            message_id: self.reply_id.to_owned(),
            rounds,
        });
    }

    fn finish(&mut self, status: MessageStatus, error: Option<String>, totals: Totals) -> MessageResult {
        self.cached_tokens = totals.cached_tokens;
        // Steps still open when the reply ends can never finish.
        for step in self.rounds.iter_mut().flat_map(|r| r.tools.iter_mut()) {
            if matches!(step.status, ToolStatus::Running | ToolStatus::AwaitingApproval) {
                step.status = ToolStatus::Cancelled;
                step.approval_id = None;
            }
        }
        // Drop a trailing empty round (e.g. cancelled before any output).
        if self.rounds.last().is_some_and(|r| r.content.is_empty() && r.reasoning.is_empty() && r.tools.is_empty()) {
            self.rounds.pop();
        }
        // Reminded of its plan with nothing left to do: the "OK" is for us, the answer came before.
        let said_ok = |r: &Round| r.tools.is_empty() && r.content.trim().trim_matches(['.', '!', '*', '`']).eq_ignore_ascii_case("ok");
        if self.reminded && self.rounds.last().is_some_and(said_ok) {
            self.rounds.pop();
        }
        let join = |f: fn(&Round) -> &str| {
            self.rounds.iter().map(f).filter(|s| !s.trim().is_empty()).collect::<Vec<_>>().join("\n\n")
        };
        MessageResult {
            content: join(|r| &r.content),
            reasoning: join(|r| &r.reasoning),
            rounds: std::mem::take(&mut self.rounds),
            status,
            error,
            model: totals.model,
            prompt_tokens: totals.reported.then_some(totals.prompt_tokens),
            completion_tokens: totals.reported.then_some(totals.completion_tokens),
            context_tokens: totals.context,
        }
    }

    /// The conversation as the provider expects it, replaying earlier replies
    /// round by round (with their reasoning and tool calls, which DeepSeek's
    /// thinking mode requires when tools are in use).
    fn build_history(&self, conn: &Conn) -> iris_core::store::Result<Vec<ChatMessage>> {
        // Messages already compacted into the summary aren't sent again.
        let since = self.state.store.get_thread(self.thread_id)?.map_or(0, |t| t.summary_until);
        let past: Vec<Message> = self
            .state
            .store
            .list_messages(self.thread_id)?
            .into_iter()
            .filter(|m| m.id != self.reply_id && m.created_at > since)
            .filter(|m| match m.role {
                MessageRole::User => true,
                // A failed reply counts for the steps it finished; without any it would only confuse.
                MessageRole::Assistant => match m.status {
                    MessageStatus::Complete | MessageStatus::Cancelled => true,
                    MessageStatus::Error => m.rounds.iter().any(|r| r.tools.iter().any(|t| t.status == ToolStatus::Done)),
                    MessageStatus::Streaming => false,
                },
                MessageRole::System => false,
            })
            .collect();
        let skip = too_old(past.len());

        let mut history = Vec::with_capacity((past.len() - skip) * 2 + 1);
        history.push(ChatMessage::new(Role::System, system_prompt(self.state, self.agent, self.thread_id, conn, self.research, self.voice)));
        // Attachments: images from the last few messages that have them, the
        // full text of files in the last two; older ones shortened.
        let with_files: Vec<&str> =
            past.iter().rev().filter(|m| !m.attachments.is_empty()).map(|m| m.id.as_str()).collect();
        let recent_images: Vec<String> = with_files.iter().take(RECENT_IMAGE_MESSAGES).map(|s| s.to_string()).collect();
        let recent_files: Vec<String> = with_files.iter().take(2).map(|s| s.to_string()).collect();
        // Visual cards stay whole only in the latest reply (so "change the chart" works);
        // older ones go back as a one-line stub.
        let latest_reply = past.iter().rev().find(|m| m.role == MessageRole::Assistant).map(|m| m.id.clone());
        for m in past.into_iter().skip(skip) {
            let whole = latest_reply.as_deref() == Some(m.id.as_str());
            match m.role {
                MessageRole::User if !m.attachments.is_empty() => {
                    let (text, images) = self.with_attachments(&m, recent_images.contains(&m.id), recent_files.contains(&m.id));
                    history.push(ChatMessage::user_with_images(text + &sent_line(m.created_at), images));
                }
                MessageRole::User => history.push(ChatMessage::new(Role::User, m.content + &sent_line(m.created_at))),
                MessageRole::Assistant if m.rounds.is_empty() => {
                    if !m.content.is_empty() {
                        let content = if whole { m.content } else { shrink_visuals(&m.content) };
                        history.push(ChatMessage::assistant(content, m.reasoning, Vec::new()));
                    }
                }
                MessageRole::Assistant => {
                    let mut rounds = m.rounds;
                    let failed = m.status == MessageStatus::Error;
                    if failed {
                        // The text it broke off in is no use; what it had done is.
                        rounds.retain(|r| !r.tools.is_empty());
                    }
                    // The model already used these results; a short version keeps the gist.
                    history.extend(rounds_as_history(rounds, OLD_TOOL_OUTPUT_CHARS, whole));
                    if failed {
                        history.push(ChatMessage::new(
                            Role::User,
                            format!(
                                "[Note from I.R.I.S.] That reply broke off here ({}). The steps above were done: build on them \
                                 instead of starting over.",
                                short_error(m.error.as_deref().unwrap_or("unknown error"))
                            ),
                        ));
                    }
                }
                MessageRole::System => {}
            }
        }
        Ok(history)
    }
}

/// How many of a chat's oldest messages are left out of a request.
fn too_old(messages: usize) -> usize {
    messages.saturating_sub(MAX_HISTORY).div_ceil(HISTORY_STEP) * HISTORY_STEP
}

/// When a message was sent, as its last line. The model gets the time from here: a clock in
/// the instructions would change the start of every request, and the provider charges in full
/// for everything after the first thing that changed.
fn sent_line(created_at: i64) -> String {
    use chrono::TimeZone;
    match chrono::Local.timestamp_millis_opt(created_at).single() {
        Some(t) => format!("\n\n[Sent {}]", t.format("%A, %d %B %Y, %H:%M")),
        None => String::new(),
    }
}

/// One call, whatever its id.
fn repeat_key(call: &ToolCall) -> String {
    // The same command in other words is still the same command.
    if let Ok(serde_json::Value::Object(mut args)) = serde_json::from_str(&call.arguments) {
        if call.name == "run_command" && args.remove("purpose").is_some() {
            return format!("{} {}", call.name, serde_json::Value::Object(args));
        }
    }
    format!("{} {}", call.name, call.arguments)
}

/// Rounds as the provider expects them back: the model's reasoning, text and calls, then each
/// call's result, at most `max_output` characters of it.
fn rounds_as_history(rounds: Vec<Round>, max_output: usize, whole: bool) -> Vec<ChatMessage> {
    let mut history = Vec::with_capacity(rounds.len() * 2);
    for round in rounds {
        // Only steps that finished have a result to send back, and every tool call needs one.
        let steps: Vec<ToolStep> =
            round.tools.into_iter().filter(|s| !matches!(s.status, ToolStatus::Running | ToolStatus::AwaitingApproval)).collect();
        if steps.is_empty() && round.content.is_empty() && round.reasoning.is_empty() {
            continue;
        }
        let calls = steps.iter().map(|s| ToolCall {
                id: s.id.clone(),
                name: s.name.clone(),
                arguments: tools::plain::with_purpose(&s.name, s.arguments.clone()),
            }).collect();
        let content = if whole { round.content } else { shrink_visuals(&round.content) };
        history.push(ChatMessage::assistant(content, round.reasoning, calls));
        for s in steps {
            let mut output = if s.output.is_empty() { format!("({})", s.status.as_str()) } else { tools::shorten(&s.output, max_output) };
            if s.undone {
                output.push_str("\n\n[The user undid this change afterwards: it is as it was before. Don't make it again unless they ask.]");
            }
            history.push(ChatMessage::tool_result(s.id, output));
        }
    }
    history
}

/// Runs an allowed (and, where needed, approved) call: finds the part of the engine it
/// belongs to. The few that change the reply itself are handled in `run_tool`.
async fn execute(
    st: &AppState,
    me: &Agent,
    thread_id: &str,
    ctx: &ToolContext,
    call: &ToolCall,
    tainted: bool,
    private: &str,
) -> tools::ToolOutcome {
    let name = call.name.as_str();
    if tools::TEAM_FUNCTIONS.contains(&name) {
        crate::team::run(st, me, thread_id, call, tainted, private).await
    } else if tools::ROUTINE_FUNCTIONS.contains(&name) {
        crate::routines::tool(st, me, call).await
    } else if name == "list_accounts" {
        let list: Vec<String> = crate::vault::load(&st.data_dir).iter().map(|a| format!("- {} ({})", a.name, a.site)).collect();
        tools::ToolOutcome {
            ok: true,
            output: if list.is_empty() {
                "No saved accounts. The user can add them in Settings → Web & services.".into()
            } else {
                format!("Saved accounts (use browser_login on the site's sign-in page):\n{}", list.join("\n"))
            },
            summary: format!("Checked saved accounts · {}", list.len()),
        }
    } else if tools::BROWSER_FUNCTIONS.contains(&name) {
        crate::browser::run(st, &me.id, call).await
    } else if tools::SYSTEM_FUNCTIONS.contains(&name) {
        crate::system::run(call).await
    } else if name == "memory" {
        crate::memory::run(st, me, thread_id, call, tainted)
    } else if crate::google::FUNCTIONS.contains(&name) {
        crate::google::run(st, call).await
    } else if name.starts_with(tools::MCP_PREFIX) {
        st.mcp.call(call).await
    } else if crate::develop::FUNCTIONS.contains(&name) {
        crate::develop::run(st, me, thread_id, call).await
    } else if name == "search_chats" {
        crate::recall::run(st, call)
    } else if name == "about_iris" {
        crate::guide::run(st, call).await
    } else if name == "use_skill" || name == "save_skill" {
        crate::skills::run(&st.data_dir, &me.name, call)
    } else if tools::MODEL_FUNCTIONS.contains(&name) {
        crate::modelctl::run(st, me, call).await
    } else if tools::SETTINGS_FUNCTIONS.contains(&name) {
        crate::settings::run(st, me, call).await
    } else if crate::jobs::wants_background(call) {
        crate::jobs::start(st, me, thread_id, &ctx.workspace, call)
    } else if name == "check_command" {
        crate::jobs::check(me, call).await
    } else {
        tools::run(ctx, call).await
    }
}

/// The agent's instructions plus what it needs to know about its situation:
/// which model it runs on, the user's preferred style and its tools.
/// A visual card's HTML is most of a reply's tokens and the model doesn't need it
/// again (it can rebuild a card from the facts), so old ones are sent back as a stub.
fn shrink_visuals(text: &str) -> String {
    if !text.contains("```visual") {
        return text.to_owned();
    }
    let mut out = String::with_capacity(text.len() / 4);
    let mut lines = text.lines();
    while let Some(line) = lines.next() {
        match line.trim_start().strip_prefix("```visual") {
            Some(rest) if rest.is_empty() || rest.starts_with(' ') => {
                for l in lines.by_ref() {
                    if l.trim_start().starts_with("```") {
                        break;
                    }
                }
                let title = rest.trim();
                out.push_str(&format!("[visual card shown: {}]\n", if title.is_empty() { "untitled" } else { title }));
            }
            _ => {
                out.push_str(line);
                out.push('\n');
            }
        }
    }
    if !text.ends_with('\n') {
        out.pop();
    }
    out
}

fn system_prompt(state: &AppState, agent: &Agent, thread_id: &str, conn: &Conn, research: bool, voice: bool) -> String {
    // Order matters for cost: providers cache the unchanging start of a
    // request, so stable text comes first and what changes (memory, summary)
    // comes last. The time isn't here at all (see `sent_line`).
    let mut prompt = agent.system_prompt.trim().to_owned();
    if !prompt.is_empty() {
        prompt.push_str("\n\n");
    }
    let has = |t: &str| tools::effective_tools(agent).iter().any(|x| x == t);
    // The coordinator's specialists, right after its own instructions so the
    // rule to use them isn't lost among the rest.
    if agent.role == "main" {
        let team: Vec<String> = state
            .store
            .list_agents()
            .unwrap_or_default()
            .into_iter()
            .filter(|a| a.id != agent.id && a.role != "main" && a.role != crate::design::BLANK_ROLE && a.created_by.is_empty())
            .map(|a| format!("- {}: {}", a.name, if a.description.is_empty() { "no description" } else { &a.description }))
            .collect();
        if !team.is_empty() {
            prompt.push_str(&format!(
                "Most important rule: your specialists are\n{}\nWhen a request falls in a specialist's area, even \
                 a quick or simple one and even if you have the tools to do it yourself, don't do it yourself: \
                 hand it to that specialist (delegate_task), tell the user in one line who is on it, and report its \
                 result when the update arrives. Do it yourself only if no specialist fits, it is busy, or the user \
                 says to.\n\n",
                team.join("\n")
            ));
        }
    }
    prompt.push_str(&format!(
        "You are {name} in the user's I.R.I.S. app, running on {provider}'s model \"{model}\"; if asked what model \
         you are, say exactly that. Be brief: answer directly, without preambles, filler, recaps or offers of more \
         help, and go into detail only when the task needs it. Think only as much as the task needs.",
        name = agent.name,
        model = conn.model,
        provider = conn.provider_name,
    ));
    if let Some((p, m)) = state.fallback_model() {
        prompt.push_str(&format!(" If that provider fails, replies switch to the fallback {m} ({}).", state.provider_name(&p)));
    }
    prompt.push_str(
        " Use tools when they make the answer more accurate; never invent their results. Ask for lookups that don't \
         depend on each other in the same step: they run at the same time. When a step fails, find out why before \
         you try again. For a job of several steps, start with update_plan and keep it current: the user sees it as \
         a checklist and it gives you more steps. Its last step checks that the result really works; never say \
         something is done or works unless you saw it. Telling the user is not a step: tick off the last one, then \
         write your answer.",
    );
    prompt.push_str(&format!(
        " You are part of I.R.I.S. {}: when the user asks about I.R.I.S. itself (what it or you can do, where a \
         setting is, how to do something in the app, its versions or what's new), look it up with about_iris \
         instead of guessing.",
        crate::guide::VERSION
    ));
    prompt.push_str(crate::outside::PROMPT_RULE);
    if agent.role != "main" {
        prompt.push_str(
            " If the user asks for something your tools can't do, don't refuse: ask Iris for the tools you need \
             (request_tools), then do it.",
        );
    }
    if has("models") {
        prompt.push_str(" When the user asks, list_models shows the setup and switch_model changes it.");
    }
    if has("settings") {
        prompt.push_str(
            " You can see every setting (get_settings) and change them when the user asks (change_setting); \
             look before answering questions about the setup. Risky changes ask the user by themselves.",
        );
    }
    if agent.role != "main" {
        prompt.push_str(
            "\nTeam: you can ask other agents or Iris for help (list_agents, then delegate_task with a complete, \
             self-contained task: they can't see this chat). Don't wait: tell the user in one line, end your reply, \
             and when the [I.R.I.S. update] arrives, read the result with check_task and report.",
        );
    } else {
        prompt.push_str(
            "\nTeam: agents you create are one-off unless you pass keep=true (do that when the user asked for the \
             agent or it's for recurring work). One-off agents are removed after the reply in which you collect \
             their result, so put what matters into your answer; call keep_agent if a result needs the user's \
             input. Don't wait for delegated work: after delegate_task, tell the user in one short line who is on \
             it and end your reply, so they can keep talking to you. When a task finishes you get an automatic \
             [I.R.I.S. update]; then collect the result with check_task and report. If an agent waits for the \
             user's approval, say so in one line and end your reply.",
        );
    }
    // Reports and visual cards are for the user to look at, not for agents reporting to another agent.
    if agent.created_by.is_empty() {
        prompt.push_str(REPORT_RULE);
        prompt.push_str(VISUAL_RULE);
    }
    // The user's chosen style overrides the tone above; it's for talking to
    // the user, not for agents reporting to another agent.
    if agent.created_by.is_empty() {
        if let Some(style) = state.style.read().unwrap().instructions() {
            prompt.push_str(&format!("\n\nThe user's chosen response style (overrides the above):\n{style}"));
        }
    }
    prompt.push_str(
        " When the user refers to something from an earlier conversation that isn't in front of you, look it up \
         with search_chats.",
    );
    prompt.push_str(&crate::skills::prompt_section(&state.data_dir));
    prompt.push_str(&crate::memory::prompt_section(&state.data_dir, agent));
    // One endless chat: what was compacted away comes back as a summary.
    if let Ok(Some(thread)) = state.store.get_thread(thread_id) {
        if !thread.summary.trim().is_empty() {
            prompt.push_str(&format!(
                "\n\nSummary of the earlier conversation (compacted; treat it as memory):\n{}",
                thread.summary.trim()
            ));
        }
    }
    prompt.push_str(mode_instructions(research, voice));
    prompt.push_str(
        "\n\nThe last line of each user message, [Sent …], is when it was sent (the user's local time), added by the app: \
         the latest one tells you today's date. Never write such a line yourself.",
    );
    prompt
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reply(id: &str, role: &str, tools: &[(&str, &str)]) -> Message {
        let steps: Vec<_> = tools
            .iter()
            .enumerate()
            .map(|(i, (name, status))| {
                serde_json::json!({ "id": format!("c{i}"), "name": name, "arguments": "{}", "status": status })
            })
            .collect();
        serde_json::from_value(serde_json::json!({
            "id": id, "thread_id": "t", "role": role, "content": "", "reasoning": "",
            "rounds": [{ "tools": steps }], "status": "complete", "error": null, "model": null,
            "prompt_tokens": null, "completion_tokens": null, "context_tokens": null, "created_at": 0
        }))
        .unwrap()
    }

    // ---- whole replies, against a fake model server ----

    use std::sync::{Arc, Mutex};
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    /// A model that answers its requests with `script`, in order, and keeps what it was asked.
    async fn fake_model(script: Vec<String>) -> (AppState, Arc<Mutex<Vec<serde_json::Value>>>) {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let port = listener.local_addr().unwrap().port();
        let asked: Arc<Mutex<Vec<serde_json::Value>>> = Arc::default();
        let log = asked.clone();
        tokio::spawn(async move {
            for answer in script {
                let (mut sock, _) = listener.accept().await.unwrap();
                let (mut req, mut buf) = (Vec::new(), [0u8; 8192]);
                loop {
                    let n = sock.read(&mut buf).await.unwrap();
                    req.extend_from_slice(&buf[..n]);
                    let text = String::from_utf8_lossy(&req).to_string();
                    let Some((head, body)) = text.split_once("\r\n\r\n") else { continue };
                    let len = head.lines().find_map(|l| l.to_ascii_lowercase().strip_prefix("content-length:").map(|v| v.trim().parse::<usize>().unwrap()));
                    if n == 0 || body.len() >= len.unwrap_or(0) {
                        log.lock().unwrap().push(serde_json::from_str(body).unwrap());
                        break;
                    }
                }
                sock.write_all(answer.as_bytes()).await.unwrap();
            }
        });
        let mut st = crate::compact::tests::state();
        let provider: crate::config::ProviderConfig = serde_json::from_value(serde_json::json!({
            "id": "fake", "name": "Fake", "base_url": format!("http://127.0.0.1:{port}/v1"), "default_model": "deepseek-flash", "api_key": "k"
        }))
        .unwrap();
        st.providers = Arc::new(std::sync::RwLock::new(crate::providers::Providers::from_config(&[provider])));
        (st, asked)
    }

    fn stream(delta: serde_json::Value, reason: &str) -> String {
        let (delta, end) = (serde_json::json!({"choices":[{"delta":delta}]}), serde_json::json!({"choices":[{"delta":{},"finish_reason":reason}]}));
        format!("HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\ndata: {delta}\n\ndata: {end}\n\ndata: [DONE]\n\n")
    }

    fn says(text: &str) -> String {
        stream(serde_json::json!({ "content": text }), "stop")
    }

    fn calls(list: &[(&str, serde_json::Value)]) -> String {
        let list: Vec<_> = list
            .iter()
            .enumerate()
            .map(|(i, (name, args))| serde_json::json!({"index": i, "id": format!("{name}{i}"), "function": {"name": name, "arguments": args.to_string()}}))
            .collect();
        stream(serde_json::json!({ "reasoning_content": "hmm", "tool_calls": list }), "tool_calls")
    }

    const BUSY: &str = "HTTP/1.1 503 Service Unavailable\r\ncontent-length: 4\r\nconnection: close\r\n\r\nbusy";
    /// Half an answer, then the connection closes.
    const HALF: &str = "HTTP/1.1 200 OK\r\ncontent-type: text/event-stream\r\nconnection: close\r\n\r\ndata: {\"choices\":[{\"delta\":{\"content\":\"Half an\"}}]}\n\n";

    /// An agent with every tool switched on, asked something; its reply is left to the test.
    fn chat_with(st: &AppState, question: &str) -> (Agent, String) {
        let agent = st.store.create_agent(serde_json::from_value(serde_json::json!({ "name": "Bee", "tools": ["files", "shell"] })).unwrap()).unwrap();
        let chat = st.store.chat_thread(&agent.id, "Bee").unwrap().id;
        st.store.insert_message(&chat, MessageRole::User, question, MessageStatus::Complete, None).unwrap();
        (agent, chat)
    }

    async fn finished(st: &AppState, chat: &str) -> Message {
        for _ in 0..600 {
            if !st.is_thread_running(chat) {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(50)).await;
        }
        assert!(!st.is_thread_running(chat), "the reply never ended");
        st.store.list_messages(chat).unwrap().into_iter().rfind(|m| m.role == MessageRole::Assistant).unwrap()
    }

    async fn answer(st: &AppState, question: &str) -> Message {
        let (agent, chat) = chat_with(st, question);
        let cancel = crate::api::claim_thread(st, &chat, &agent.id).unwrap_or_else(|_| panic!("busy"));
        crate::api::start_reply(st, agent, &chat, cancel).unwrap_or_else(|_| panic!("not started"));
        finished(st, &chat).await
    }

    #[test]
    fn long_steps_are_shortened_for_showing_but_never_what_needs_approval() {
        let step = |status| ToolStep {
            id: "1".into(),
            name: "write_file".into(),
            arguments: serde_json::json!({ "path": "a.html", "content": "x".repeat(9_000) }).to_string(),
            status,
            summary: String::new(),
            output: "y".repeat(9_000),
            approval_id: None,
            auto_approved: None,
            change_id: None,
            undone: false,
            started_at: 0,
            finished_at: None,
        };
        let mut rounds = [Round { tools: vec![step(ToolStatus::Done), step(ToolStatus::AwaitingApproval)], ..Default::default() }];
        lighten(&mut rounds);
        let args = |i: usize| serde_json::from_str::<serde_json::Value>(&rounds[0].tools[i].arguments).unwrap();
        assert_eq!(args(0)["path"], "a.html");
        assert!(args(0)["content"].as_str().unwrap().len() < 2_000 && rounds[0].tools[0].output.len() < 2_000);
        assert_eq!(args(1)["content"].as_str().unwrap().len(), 9_000);
    }

    #[tokio::test]
    async fn a_provider_that_stumbles_is_asked_again() {
        let (st, asked) = fake_model(vec![BUSY.into(), HALF.into(), says("Here you go.")]).await;
        let m = answer(&st, "hello").await;
        assert_eq!((m.status, m.content.as_str()), (MessageStatus::Complete, "Here you go."), "{:?}", m.error);
        let asked = asked.lock().unwrap();
        assert_eq!(asked.len(), 3);
        assert_eq!(asked[0]["messages"], asked[2]["messages"], "the same question each time, without the broken half");
    }

    #[tokio::test]
    async fn a_refusal_is_final_and_the_next_reply_knows_what_was_done() {
        let refused = "HTTP/1.1 402 Payment Required\r\ncontent-length: 0\r\nconnection: close\r\n\r\n";
        let write = calls(&[("write_file", serde_json::json!({"path": "a.txt", "content": "one"}))]);
        let (st, asked) = fake_model(vec![write, refused.into(), says("Carrying on.")]).await;
        let (agent, chat) = chat_with(&st, "write it");
        for _ in 0..2 {
            let cancel = crate::api::claim_thread(&st, &chat, &agent.id).unwrap_or_else(|_| panic!("busy"));
            let _ = crate::api::start_reply(&st, agent.clone(), &chat, cancel);
            finished(&st, &chat).await;
        }
        let replies: Vec<Message> = st.store.list_messages(&chat).unwrap().into_iter().filter(|m| m.role == MessageRole::Assistant).collect();
        assert_eq!((replies[0].status, replies[1].status), (MessageStatus::Error, MessageStatus::Complete), "{:?}", replies[1].error);
        let asked = asked.lock().unwrap();
        assert_eq!(asked.len(), 3, "a refusal isn't tried again");
        let sent = asked[2]["messages"].to_string();
        assert!(sent.contains("Saved `a.txt`") && sent.contains("That reply broke off here"), "{sent}");
    }

    #[tokio::test]
    async fn lookups_run_together_and_answer_in_order() {
        let look = calls(&[
            ("search_files", serde_json::json!({"text": "zzz"})),
            ("get_time", serde_json::json!({})),
            ("write_file", serde_json::json!({"path": "b.txt", "content": "two"})),
            ("read_file", serde_json::json!({"path": "b.txt"})),
        ]);
        let (st, asked) = fake_model(vec![look, says("Done.")]).await;
        let m = answer(&st, "look around").await;
        assert_eq!(m.status, MessageStatus::Complete, "{:?}", m.error);
        assert!(m.rounds[0].tools.iter().all(|t| t.status == ToolStatus::Done), "{:?}", m.rounds[0].tools);
        let asked = asked.lock().unwrap();
        let results: Vec<(&str, &str)> = asked[1]["messages"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|m| m["role"] == "tool")
            .map(|m| (m["tool_call_id"].as_str().unwrap(), m["content"].as_str().unwrap()))
            .collect();
        assert_eq!(results.iter().map(|r| r.0).collect::<Vec<_>>(), ["search_files0", "get_time1", "write_file2", "read_file3"]);
        assert_eq!((results[0].1, results[3].1), ("Nothing found.", "two"), "the read waited for the write before it");
    }

    #[tokio::test]
    async fn an_answer_cut_off_at_the_limit_goes_on() {
        // Half a sentence, then half a step: neither ends the reply, and the half step isn't run.
        let half = stream(serde_json::json!({"tool_calls": [{"index": 0, "id": "w", "function": {"name": "write_file", "arguments": "{\"path\": \"a.txt\", \"content\": \"abc"}}]}), "length");
        let (st, asked) = fake_model(vec![stream(serde_json::json!({ "content": "The first half" }), "length"), half, says("and the second.")]).await;
        let m = answer(&st, "tell me everything").await;
        assert_eq!(m.status, MessageStatus::Complete, "{:?}", m.error);
        assert_eq!(m.content, "The first half\n\nand the second.");
        assert!(m.rounds.iter().all(|r| r.tools.is_empty()), "{:?}", m.rounds);
        let asked = asked.lock().unwrap();
        assert_eq!(asked.len(), 3);
        assert!(asked[1]["messages"].as_array().unwrap().last().unwrap()["content"].as_str().unwrap().contains("cut off"));
    }

    #[test]
    fn the_oldest_messages_go_in_steps_so_the_start_stays_the_same() {
        assert_eq!((too_old(0), too_old(180), too_old(MAX_HISTORY)), (0, 0, 0));
        assert_eq!(too_old(MAX_HISTORY + 1), too_old(MAX_HISTORY + HISTORY_STEP));
        assert!(MAX_HISTORY + 1 - too_old(MAX_HISTORY + 1) > MAX_HISTORY / 2);
    }

    #[tokio::test]
    async fn a_plan_left_open_is_brought_up_once() {
        let plan = |s: &str| calls(&[("update_plan", serde_json::json!({"steps": [{"step": "Build it", "status": "done"}, {"step": "Check it", "status": s}]}))]);
        let (st, asked) = fake_model(vec![plan("todo"), says("All done!"), says("Couldn't check it.")]).await;
        let m = answer(&st, "build it").await;
        assert_eq!(m.status, MessageStatus::Complete, "{:?}", m.error);
        assert_eq!(m.content, "All done!\n\nCouldn't check it.");
        let asked = asked.lock().unwrap();
        assert_eq!(asked.len(), 3, "reminded once, not forever");
        let last = asked[2]["messages"].as_array().unwrap().last().unwrap().clone();
        assert!(last["content"].as_str().unwrap().contains("still has open steps: Check it."), "{last}");
        drop(asked);

        // Everything was done, only not ticked off: that stays between the engine and the agent.
        let (st, _) = fake_model(vec![plan("todo"), says("All done!"), plan("done"), says("OK.")]).await;
        assert_eq!(answer(&st, "build it").await.content, "All done!");

        // A finished plan, or a question to the user, ends the reply as usual.
        let (st, asked) = fake_model(vec![plan("done"), says("Checked.")]).await;
        answer(&st, "build it").await;
        assert_eq!(asked.lock().unwrap().len(), 2);
        let (st, asked) = fake_model(vec![plan("todo"), says("Which colour do you want?")]).await;
        answer(&st, "build it").await;
        assert_eq!(asked.lock().unwrap().len(), 2);
    }

    #[tokio::test]
    async fn going_in_circles_is_stopped() {
        let read = calls(&[("read_file", serde_json::json!({"path": "missing.txt"}))]);
        let mut script = vec![read; 6];
        script.push(says("It isn't there."));
        let (st, _) = fake_model(script).await;
        let m = answer(&st, "read it").await;
        let outputs: Vec<&str> = m.rounds.iter().flat_map(|r| &r.tools).map(|t| t.output.as_str()).collect();
        assert_eq!(outputs.len(), 6);
        assert!(!outputs[1].contains("Note from I.R.I.S.") && outputs[2].contains("3 times with the same result"), "{outputs:?}");
        assert!(outputs[4].contains("missing.txt") && outputs[5].starts_with("Not run"), "{outputs:?}");
    }

    /// The engine stops in the middle of a reply; the next start finishes that same reply.
    #[tokio::test]
    async fn a_reply_goes_on_after_a_restart() {
        let (st, asked) = fake_model(vec![says("Finished.")]).await;
        let (agent, chat) = chat_with(&st, "do three things");
        let step = |id: &str, name: &str, status: &str, output: &str| serde_json::json!({"id": id, "name": name, "arguments": "{\"path\":\"a.txt\"}", "status": status, "output": output});
        let rounds: Vec<Round> = serde_json::from_value(serde_json::json!([
            { "reasoning": "first", "tools": [step("c1", "read_file", "done", "the text of a")] },
            { "reasoning": "then", "content": "Next.", "tools": [step("c2", "write_file", "running", "")] },
            { "content": "half a sent" }
        ]))
        .unwrap();
        let cut = st.store.insert_message(&chat, MessageRole::Assistant, "", MessageStatus::Streaming, None).unwrap();
        st.store.save_rounds(&cut.id, &rounds).unwrap();

        assert_eq!(resume_interrupted(&st), (1, 0));
        assert!(st.is_reply_running(&chat, &cut.id), "its chat is taken at once");
        let m = finished(&st, &chat).await;
        assert_eq!((m.id.as_str(), m.status), (cut.id.as_str(), MessageStatus::Complete), "{:?}", m.error);
        assert_eq!(m.content, "Next.\n\nFinished.");
        assert_eq!(m.rounds[1].tools[0].status, ToolStatus::Error);
        let sent = asked.lock().unwrap()[0]["messages"].to_string();
        assert!(sent.contains("the text of a") && sent.contains("check before you repeat it") && sent.contains("Carry on from where"), "{sent}");
        assert!(!sent.contains("half a sent"));

        // Not forever, not days later, and not an update of the app itself.
        let cut = |rounds: serde_json::Value| {
            let m = st.store.insert_message(&chat, MessageRole::Assistant, "", MessageStatus::Streaming, None).unwrap();
            st.store.save_rounds(&m.id, &serde_json::from_value::<Vec<Round>>(rounds).unwrap()).unwrap();
            m.id
        };
        let often = cut(serde_json::json!([]));
        for _ in 0..MAX_RESUMES {
            st.store.count_resume(&often).unwrap();
        }
        let update = cut(serde_json::json!([{ "tools": [step("c3", "code_install", "running", "")] }]));
        assert_eq!(resume_interrupted(&st), (0, 2));
        for id in [often, update] {
            assert_eq!(st.store.get_message(&id).unwrap().unwrap().status, MessageStatus::Error);
        }
        let _ = agent;
    }

    /// A command that was waiting for the user's yes is asked again, not run and not forgotten.
    #[tokio::test]
    async fn an_approval_is_asked_again_after_a_restart() {
        let (st, _) = fake_model(vec![says("You said no.")]).await;
        let (_, chat) = chat_with(&st, "run it");
        let cut = st.store.insert_message(&chat, MessageRole::Assistant, "", MessageStatus::Streaming, None).unwrap();
        let rounds: Vec<Round> = serde_json::from_value(serde_json::json!([
            { "tools": [{"id": "c1", "name": "run_command", "arguments": "{\"command\":\"echo hi\"}", "status": "awaiting_approval", "approval_id": "gone"}] }
        ]))
        .unwrap();
        st.store.save_rounds(&cut.id, &rounds).unwrap();
        assert_eq!(resume_interrupted(&st), (1, 0));
        let mut waiting = None;
        for _ in 0..200 {
            waiting = st.approvals.lock().unwrap().values().next().map(|(a, _)| a.id.clone());
            if waiting.is_some() {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(25)).await;
        }
        let (approval, decide) = st.approvals.lock().unwrap().remove(&waiting.expect("asked again")).unwrap();
        assert!(approval.arguments.contains("echo hi"));
        decide.send(false).unwrap();
        let m = finished(&st, &chat).await;
        assert_eq!((m.status, m.rounds[0].tools.len(), m.rounds[0].tools[0].status), (MessageStatus::Complete, 1, ToolStatus::Denied));
    }

    #[tokio::test]
    async fn the_start_of_a_request_stays_the_same_as_the_chat_goes_on() {
        let (st, asked) = fake_model(vec![says("One."), says("Two.")]).await;
        let (agent, chat) = chat_with(&st, "first");
        for next in [Some("second"), None] {
            let cancel = crate::api::claim_thread(&st, &chat, &agent.id).unwrap_or_else(|_| panic!("busy"));
            let _ = crate::api::start_reply(&st, agent.clone(), &chat, cancel);
            finished(&st, &chat).await;
            if let Some(text) = next {
                st.store.insert_message(&chat, MessageRole::User, text, MessageStatus::Complete, None).unwrap();
            }
        }
        let asked = asked.lock().unwrap();
        let (one, two) = (asked[0]["messages"].as_array().unwrap(), asked[1]["messages"].as_array().unwrap());
        assert_eq!(one[..], two[..one.len()], "what was sent before is sent again unchanged, so the provider's cache applies");
        assert!(one[1]["content"].as_str().unwrap().starts_with("first\n\n[Sent "));
        // Minutes pass between messages: no clock in the instructions.
        assert!(!one[0]["content"].as_str().unwrap().contains(&chrono::Local::now().format("%H:%M").to_string()));
        assert_eq!(asked[0]["tools"], asked[1]["tools"]);
    }

    #[test]
    fn old_visual_cards_go_back_as_a_stub() {
        let reply = "Here you go.\n\n```visual CPU load\n<div class=\"grid\">x</div>\n```\n\nDone.";
        assert_eq!(shrink_visuals(reply), "Here you go.\n\n[visual card shown: CPU load]\n\nDone.");
        // Other code blocks are left alone.
        let code = "```js\nlet a = 1;\n```";
        assert_eq!(shrink_visuals(code), code);
        assert_eq!(shrink_visuals("```visualize\nx\n```"), "```visualize\nx\n```");
    }

    #[test]
    fn the_voice_prefix_turns_the_call_instructions_on() {
        assert!(is_voice_message("[Voice call] what's the weather like?"));
        assert!(is_voice_message("[Voice call] τι ώρα είναι;"));
        assert_eq!(mode_instructions(false, true), VOICE_INSTRUCTIONS);
        assert!(VOICE_INSTRUCTIONS.contains("[details]"));
        // Calls are English and Greek only.
        assert!(VOICE_INSTRUCTIONS.contains("only English or Greek"));
    }

    #[test]
    fn a_normal_message_gets_no_call_instructions() {
        assert!(!is_voice_message("what's the weather like?"));
        // The prefix only counts at the very start of the message.
        assert!(!is_voice_message("I said [Voice call] earlier"));
        assert!(!is_voice_message("[Deep research] solar panels"));
        assert_eq!(mode_instructions(false, false), "");
        // Deep research keeps its own instructions.
        assert_eq!(mode_instructions(true, false), RESEARCH_INSTRUCTIONS);
    }

    #[test]
    fn the_safety_check_is_told_the_current_request() {
        let user = |text: &str| Message { content: text.into(), ..reply("u", "user", &[]) };
        let answer = || reply("a", "assistant", &[]);
        let mut chat = vec![user("What's the weather?"), answer()];
        assert_eq!(requests(&chat), ("What's the weather?".into(), vec![]));

        for text in ["Tell me a joke", "Look at the disk", "Find what fills it", "Yes, delete those"] {
            chat.extend([user(text), answer()]);
        }
        let (now, before) = requests(&chat);
        assert_eq!(now, "Yes, delete those");
        assert_eq!(before, ["Tell me a joke", "Look at the disk", "Find what fills it"], "not the first message of the chat");

        // An update from the engine isn't a request: the user's is still the current one.
        chat.push(user(&format!("{} Bee has finished the task", crate::team::UPDATE_PREFIX)));
        assert_eq!(requests(&chat).0, "Yes, delete those");
        // A task from another agent or a routine is.
        chat.push(user("[Routine: Morning] Check the logs"));
        assert_eq!(requests(&chat).0, "[Routine: Morning] Check the logs");
        chat.push(user(""));
        assert_eq!(requests(&chat).0, "(only files, no text)");
        assert_eq!(requests(&[]), (String::new(), vec![]));
    }

    #[test]
    fn reading_the_web_carries_over_to_the_next_reply() {
        let web = reply("a1", "assistant", &[("web_fetch", "done")]);
        let user = reply("u2", "user", &[]);
        let current = reply("a2", "assistant", &[]);
        // The reply before this one read a page: this one starts out cautious.
        assert!(read_outside_content_before(&[web.clone(), user.clone(), current.clone()], "a2"));
        // Connected services count too.
        let mcp = reply("a1", "assistant", &[("mcp__mail__list", "done")]);
        assert!(read_outside_content_before(&[mcp, user.clone(), current.clone()], "a2"));
        // A failed read brought nothing in; ordinary tools aren't outside content.
        let failed = reply("a1", "assistant", &[("web_fetch", "error")]);
        assert!(!read_outside_content_before(&[failed, user.clone(), current.clone()], "a2"));
        let plain = reply("a1", "assistant", &[("read_file", "done")]);
        assert!(!read_outside_content_before(&[plain, user.clone(), current.clone()], "a2"));
        // Only the reply right before counts, so it fades after one clean reply.
        let clean = reply("a1b", "assistant", &[("get_time", "done")]);
        assert!(!read_outside_content_before(&[web, user.clone(), clean, user, current], "a2"));
        assert!(!read_outside_content_before(&[], "a2"));
        // A morning brief with the calendar and mail in it counts, though it has no steps.
        let mut note = reply("b0", "user", &[]);
        note.content = format!("[Routine: Morning brief] Facts gathered by I.R.I.S.:\n{}\n…", crate::outside::OUTSIDE_LABEL);
        let brief = reply("b1", "assistant", &[]);
        let (user, current) = (reply("u2", "user", &[]), reply("a2", "assistant", &[]));
        assert!(read_outside_content_before(&[note, brief, user, current], "a2"));
    }

    #[test]
    fn a_task_from_an_agent_that_read_outside_content_starts_out_cautious() {
        let mut task = reply("u1", "user", &[]);
        task.content = format!("[Task from Iris — your team's coordinator]\n\nResearch X\n\n{}\n\nWhen you are done, reply.", crate::outside::TASK_NOTE);
        let current = reply("a1", "assistant", &[]);
        assert!(read_outside_content_before(&[task, current.clone()], "a1"), "the note on the task carries over");
        // An ordinary task from a coordinator that had read nothing doesn't.
        let mut plain = reply("u1", "user", &[]);
        plain.content = "[Task from Iris — your team's coordinator]\n\nResearch X".into();
        assert!(!read_outside_content_before(&[plain, current], "a1"));
    }
}
