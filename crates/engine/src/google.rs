//! Gmail and Google Calendar: a sign-in button instead of an MCP server to set up.
//!
//! The user makes their own Google "personal mode" app once (Google has no other way for
//! software that isn't theirs to read a mailbox) and gives I.R.I.S. its id and secret. The
//! sign-in is Google's flow for installed apps: PKCE and a return to 127.0.0.1. Whoever has
//! the browser catches that return: this engine, when the browser runs on the same computer,
//! or the phone app; a browser elsewhere shows a page that can't be opened, and the user
//! pastes its address.
//!
//! Least privilege: reading is all that is asked for, unless the user also switches on sending
//! or changing events, and those ask before every single one, in every mode. Mail can't be
//! deleted at all: that permission is never asked for. The tokens stay here, encrypted like
//! the saved logins (`vault.rs`), and what mails and events say is outside content
//! (`outside.rs`).

use std::{
    path::{Path, PathBuf},
    sync::Mutex,
    time::{Duration, Instant},
};

use base64::{Engine as _, engine::general_purpose::{STANDARD, URL_SAFE, URL_SAFE_NO_PAD}};
use chrono::{DateTime, Days, Local, NaiveDate, NaiveDateTime, NaiveTime, TimeZone};
use iris_providers::{ToolCall, ToolSpec};
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::TcpListener,
    task::AbortHandle,
};
use tracing::{info, warn};

use crate::{api::AppState, events::Event, tools::ToolOutcome};

const MAIL_READ: &str = "https://www.googleapis.com/auth/gmail.readonly";
const MAIL_SEND: &str = "https://www.googleapis.com/auth/gmail.send";
const CALENDAR_READ: &str = "https://www.googleapis.com/auth/calendar.readonly";
const CALENDAR_CHANGE: &str = "https://www.googleapis.com/auth/calendar.events";

/// How long a started sign-in may take.
const SIGN_IN_TIME: Duration = Duration::from_secs(15 * 60);
const REQUEST_TIME: Duration = Duration::from_secs(30);
/// The longest text of one mail the model gets.
const MAX_MAIL: usize = 12_000;
/// Per mail, when a whole conversation is read.
const MAX_IN_THREAD: usize = 3_000;

pub const FUNCTIONS: &[&str] = &["mail_search", "mail_read", "mail_send", "calendar_events", "calendar_change"];
/// These bring other people's words into a reply.
pub const READS: &[&str] = &["mail_search", "mail_read", "calendar_events"];

/// Sending and changing ask every time: no mode and no setting lets them through.
pub fn needs_approval(function: &str) -> bool {
    matches!(function, "mail_send" | "calendar_change")
}

// ---- what is kept ----------------------------------------------------------------

#[derive(Clone, Default, Serialize, Deserialize)]
struct Saved {
    client_id: String,
    client_secret: String,
    #[serde(default)]
    refresh_token: String,
    /// What the user really allowed (they can untick things on Google's page).
    #[serde(default)]
    scopes: Vec<String>,
    #[serde(default)]
    email: String,
    #[serde(default)]
    since: i64,
    #[serde(default)]
    problem: String,
}

impl Saved {
    fn may(&self, scope: &str) -> bool {
        !self.refresh_token.is_empty() && self.scopes.iter().any(|s| s == scope)
    }
}

struct Pending {
    state: String,
    verifier: String,
    redirect: String,
    started: Instant,
    /// The listener waiting for the browser, when this engine has one.
    listener: Option<AbortHandle>,
}

struct Endpoints {
    auth: String,
    token: String,
    revoke: String,
    gmail: String,
    calendar: String,
}

impl Endpoints {
    fn google() -> Self {
        Self {
            auth: "https://accounts.google.com/o/oauth2/v2/auth".into(),
            token: "https://oauth2.googleapis.com/token".into(),
            revoke: "https://oauth2.googleapis.com/revoke".into(),
            gmail: "https://gmail.googleapis.com/gmail/v1/users/me".into(),
            calendar: "https://www.googleapis.com/calendar/v3".into(),
        }
    }

    /// A made-up Google on this computer, for tests.
    fn test(base: &str) -> Self {
        Self {
            auth: format!("{base}/auth"),
            token: format!("{base}/token"),
            revoke: format!("{base}/revoke"),
            gmail: format!("{base}/gmail"),
            calendar: format!("{base}/calendar"),
        }
    }
}

pub struct Google {
    ends: Endpoints,
    saved: Mutex<Option<Saved>>,
    pending: Mutex<Option<Pending>>,
    /// The short-lived access token, only ever in memory.
    access: tokio::sync::Mutex<Option<(String, Instant)>>,
}

impl Default for Google {
    fn default() -> Self {
        let test = std::env::var("IRIS_GOOGLE_TEST").ok().filter(|u| u.starts_with("http://127.0.0.1:"));
        Self {
            ends: test.map_or_else(Endpoints::google, |u| Endpoints::test(u.trim_end_matches('/'))),
            saved: Mutex::default(),
            pending: Mutex::default(),
            access: tokio::sync::Mutex::default(),
        }
    }
}

fn file(data_dir: &Path) -> PathBuf {
    data_dir.join("secrets").join("google.bin")
}

fn saved(st: &AppState) -> Saved {
    let mut cached = st.google.saved.lock().unwrap();
    cached
        .get_or_insert_with(|| {
            let Ok(sealed) = std::fs::read(file(&st.data_dir)) else { return Saved::default() };
            let kept = crate::vault::unseal(&sealed).and_then(|plain| serde_json::from_slice(&plain).ok());
            kept.unwrap_or_else(|| {
                warn!("the Google sign-in couldn't be read: it has to be done again");
                Saved::default()
            })
        })
        .clone()
}

fn save(st: &AppState, s: Saved) -> Result<(), String> {
    let path = file(&st.data_dir);
    let write = || {
        let sealed = crate::vault::seal(&serde_json::to_vec(&s).expect("serializable"))
            .ok_or_else(|| std::io::Error::other("Windows couldn't encrypt it"))?;
        std::fs::create_dir_all(path.parent().expect("has parent"))?;
        let tmp = path.with_extension("tmp");
        std::fs::write(&tmp, sealed)?;
        std::fs::rename(tmp, &path)
    };
    write().map_err(|e| format!("The sign-in couldn't be saved: {e}"))?;
    *st.google.saved.lock().unwrap() = Some(s);
    st.emit(Event::GoogleChanged);
    Ok(())
}

// ---- what the apps see --------------------------------------------------------------

/// Never the secret or a token.
#[derive(Debug, Serialize)]
pub struct Status {
    /// The user's own Google app is entered.
    pub ready: bool,
    pub connected: bool,
    pub email: String,
    pub mail: bool,
    pub calendar: bool,
    pub send: bool,
    pub change: bool,
    pub since: Option<i64>,
    /// What is wrong, in words for the user ("" when all is well).
    pub problem: String,
}

pub fn status(st: &AppState) -> Status {
    let s = saved(st);
    let connected = !s.refresh_token.is_empty();
    Status {
        ready: !s.client_id.is_empty(),
        connected,
        mail: s.may(MAIL_READ),
        calendar: s.may(CALENDAR_READ),
        send: s.may(MAIL_SEND),
        change: s.may(CALENDAR_CHANGE),
        since: connected.then_some(s.since),
        email: s.email,
        problem: s.problem,
    }
}

/// The user's own Google app: its id and secret. (An empty id forgets it.)
pub async fn set_client(st: &AppState, id: &str, secret: &str) -> Result<Status, String> {
    let (id, secret) = (id.trim(), secret.trim());
    if !id.is_empty() && !(id.ends_with(".apps.googleusercontent.com") && id.len() < 200 && !id.contains(char::is_whitespace)) {
        return Err("That isn't a client ID: it ends in .apps.googleusercontent.com.".into());
    }
    if !id.is_empty() && (secret.is_empty() || secret.len() > 200 || secret.contains(char::is_whitespace)) {
        return Err("The client secret is missing: Google shows it next to the client ID.".into());
    }
    if !saved(st).refresh_token.is_empty() {
        return Err("Disconnect first: the sign-in belongs to the app that is entered now.".into());
    }
    save(st, Saved { client_id: id.into(), client_secret: if id.is_empty() { String::new() } else { secret.into() }, ..Default::default() })?;
    Ok(status(st))
}

// ---- signing in -----------------------------------------------------------------------

#[derive(Debug, Default, Deserialize)]
pub struct Wants {
    #[serde(default)]
    pub mail: bool,
    #[serde(default)]
    pub calendar: bool,
    #[serde(default)]
    pub send: bool,
    #[serde(default)]
    pub change: bool,
    /// The app catches the return itself, on this port of its own device.
    #[serde(default)]
    pub port: Option<u16>,
}

fn random() -> String {
    let mut bytes = [0u8; 32];
    OsRng.fill_bytes(&mut bytes);
    URL_SAFE_NO_PAD.encode(bytes)
}

/// The address of Google's page for this sign-in.
pub async fn start(st: &AppState, wants: Wants) -> Result<String, String> {
    let s = saved(st);
    if s.client_id.is_empty() {
        return Err("Enter the client ID and secret first.".into());
    }
    let scopes: Vec<&str> = [
        (wants.mail, MAIL_READ),
        (wants.mail && wants.send, MAIL_SEND),
        (wants.calendar, CALENDAR_READ),
        (wants.calendar && wants.change, CALENDAR_CHANGE),
    ]
    .into_iter()
    .filter_map(|(on, scope)| on.then_some(scope))
    .collect();
    if scopes.is_empty() {
        return Err("Choose mail, calendar or both.".into());
    }
    let (state, verifier) = (random(), random());
    let (port, listener) = match wants.port {
        Some(p) if p >= 1024 => (p, None),
        Some(_) => return Err("that port can't be used".into()),
        None => {
            let l = TcpListener::bind(("127.0.0.1", 0)).await.map_err(|e| e.to_string())?;
            (l.local_addr().map_err(|e| e.to_string())?.port(), Some(l))
        }
    };
    let redirect = format!("http://127.0.0.1:{port}");
    let challenge = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
    let url = reqwest::Url::parse_with_params(
        &st.google.ends.auth,
        [
            ("client_id", s.client_id.as_str()),
            ("redirect_uri", &redirect),
            ("response_type", "code"),
            ("scope", &scopes.join(" ")),
            ("state", &state),
            ("code_challenge", &challenge),
            ("code_challenge_method", "S256"),
            // A sign-in that lasts, even when the user had allowed it before.
            ("access_type", "offline"),
            ("prompt", "consent"),
        ],
    )
    .map_err(|e| e.to_string())?;
    let listener = listener.map(|l| tokio::spawn(tokio::time::timeout(SIGN_IN_TIME, listen(st.clone(), l, state.clone()))).abort_handle());
    let old = st.google.pending.lock().unwrap().replace(Pending { state, verifier, redirect, started: Instant::now(), listener });
    if let Some(l) = old.and_then(|p| p.listener) {
        l.abort();
    }
    Ok(url.into())
}

/// Waits for the browser to come back, when it runs on this computer.
async fn listen(st: AppState, listener: TcpListener, state: String) {
    while let Ok((mut socket, _)) = listener.accept().await {
        let mut buf = vec![0u8; 8192];
        let Ok(Ok(n)) = tokio::time::timeout(Duration::from_secs(5), socket.read(&mut buf)).await else { continue };
        let head = String::from_utf8_lossy(&buf[..n]);
        // "GET /?state=…&code=… HTTP/1.1" (browsers also ask for /favicon.ico).
        let path = head.split_whitespace().nth(1).unwrap_or_default().to_owned();
        let ours = path.contains(&state);
        let said = if !ours {
            "There is nothing here.".to_owned()
        } else {
            match finish(&st, &format!("http://127.0.0.1{path}"), false).await {
                Ok(_) => "Done. You can close this page and go back to I.R.I.S.".into(),
                Err(e) => e,
            }
        };
        let said = said.replace('&', "&amp;").replace('<', "&lt;");
        let page = format!("<!doctype html><meta charset=utf-8><title>I.R.I.S.</title><body style=\"font:18px sans-serif;padding:3em;text-align:center\"><p>{said}</p>");
        let reply = format!(
            "HTTP/1.1 200 OK\r\ncontent-type: text/html; charset=utf-8\r\ncache-control: no-store\r\ncontent-length: {}\r\nconnection: close\r\n\r\n{page}",
            page.len()
        );
        let _ = socket.write_all(reply.as_bytes()).await;
        let _ = socket.shutdown().await;
        if ours {
            break;
        }
    }
}

/// Finishes the sign-in with the address Google sent the browser to. `stop_listening` is
/// false for the listener itself, which still has to answer the browser.
pub async fn finish(st: &AppState, address: &str, stop_listening: bool) -> Result<Status, String> {
    let address = address.trim();
    let full = if address.contains("://") { address.to_owned() } else { format!("http://{address}") };
    let url = reqwest::Url::parse(&full).map_err(|_| "That isn't the address: copy all of it, from the address bar.".to_owned())?;
    let of = |k: &str| url.query_pairs().find(|(n, _)| n == k).map(|(_, v)| v.into_owned()).unwrap_or_default();
    let (state, code, error) = (of("state"), of("code"), of("error"));
    if state.is_empty() || (code.is_empty() && error.is_empty()) {
        return Err("That address isn't the one from the end of the sign-in: it has “code=” in it. Copy all of it.".into());
    }
    let pending = {
        let mut p = st.google.pending.lock().unwrap();
        if !p.as_ref().is_some_and(|p| p.state == state && p.started.elapsed() < SIGN_IN_TIME) {
            return Err("That sign-in is over or belongs to another try. Press Sign in again.".into());
        }
        p.take().expect("just checked")
    };
    if let Some(l) = pending.listener.filter(|_| stop_listening) {
        l.abort();
    }
    if !error.is_empty() {
        return Err(match error.as_str() {
            "access_denied" => "Google says you didn't allow it, so nothing was connected.".into(),
            "client_user_mismatch" => "That Google account isn't the one that made the app. Sign in with the same account.".into(),
            other => format!("Google stopped the sign-in: {}", tidy(other, 80)),
        });
    }
    let before = saved(st);
    let form = [
        ("grant_type", "authorization_code"),
        ("code", &code),
        ("code_verifier", &pending.verifier),
        ("redirect_uri", &pending.redirect),
        ("client_id", &before.client_id),
        ("client_secret", &before.client_secret),
    ];
    let (ok, answer) = token_request(st, &form).await?;
    if !ok {
        return Err(match answer["error"].as_str() {
            Some("invalid_client") => "Google doesn't know that client ID and secret. Check them.".into(),
            Some("invalid_grant") => "Google didn't accept the sign-in: it may have taken too long. Try again.".into(),
            other => format!("Google didn't accept the sign-in ({}).", tidy(other.unwrap_or("no reason given"), 80)),
        });
    }
    let (Some(access), Some(refresh)) = (answer["access_token"].as_str(), answer["refresh_token"].as_str()) else {
        return Err("Google didn't give a lasting sign-in. Try again.".into());
    };
    let scopes = answer["scope"].as_str().unwrap_or_default().split_whitespace().map(str::to_owned).collect();
    *st.google.access.lock().await = Some((access.to_owned(), valid_until(&answer)));
    let s = Saved { refresh_token: refresh.to_owned(), scopes, email: String::new(), since: iris_core::now_ms(), problem: String::new(), ..before.clone() };
    if ![MAIL_READ, CALENDAR_READ].iter().any(|scope| s.may(scope)) {
        revoke(st, refresh).await;
        return Err("Nothing was allowed on Google's page: tick the boxes there, then try again.".into());
    }
    save(st, s)?;
    let now = check(st).await;
    // Another account than before: its sign-in is of no use any more. (Not for the same
    // account: taking back one sign-in there takes back all of them.)
    if !before.refresh_token.is_empty() && !before.email.is_empty() && !now.email.is_empty() && before.email != now.email {
        revoke(st, &before.refresh_token).await;
    }
    info!("Google is connected");
    Ok(now)
}

/// Asks Google for one small thing per service, so a problem shows now and not tomorrow.
pub async fn check(st: &AppState) -> Status {
    let s = saved(st);
    if s.refresh_token.is_empty() {
        return status(st);
    }
    let (mut email, mut problem) = (String::new(), String::new());
    let mail = format!("{}/profile", st.google.ends.gmail);
    let calendar = format!("{}/calendars/primary", st.google.ends.calendar);
    for (scope, url, field) in [(MAIL_READ, mail, "emailAddress"), (CALENDAR_READ, calendar, "id")] {
        if !s.may(scope) {
            continue;
        }
        match get(st, &url, &[]).await {
            Ok(v) if email.is_empty() => email = v[field].as_str().unwrap_or_default().to_owned(),
            Ok(_) => {}
            Err(e) => problem = e,
        }
    }
    let mut s = saved(st);
    // (The sign-in ending meanwhile has said so itself.)
    if !s.refresh_token.is_empty() && s.problem != ENDED {
        s.problem = problem;
        if !email.is_empty() {
            s.email = email;
        }
        if s.problem.is_empty() && st.store.resolve_problem_kind("google").unwrap_or(0) > 0 {
            st.emit(Event::ProblemsChanged);
        }
        if let Err(e) = save(st, s) {
            warn!("{e}");
        }
    }
    status(st)
}

/// Signs out: takes the permission back at Google and forgets the tokens. The app's id and
/// secret stay, so signing in again is one button. Returns whether Google confirmed it.
pub async fn disconnect(st: &AppState) -> Result<bool, String> {
    let s = saved(st);
    let old = st.google.pending.lock().unwrap().take();
    if let Some(l) = old.and_then(|p| p.listener) {
        l.abort();
    }
    let revoked = s.refresh_token.is_empty() || revoke(st, &s.refresh_token).await;
    *st.google.access.lock().await = None;
    save(st, Saved { client_id: s.client_id, client_secret: s.client_secret, ..Default::default() })?;
    if st.store.resolve_problem_kind("google").unwrap_or(0) > 0 {
        st.emit(Event::ProblemsChanged);
    }
    Ok(revoked)
}

async fn revoke(st: &AppState, token: &str) -> bool {
    let sent = st.http.post(&st.google.ends.revoke).form(&[("token", token)]).timeout(REQUEST_TIME).send().await;
    match sent {
        // 400: the token was no good any more, which is what we wanted.
        Ok(r) => r.status().is_success() || r.status().as_u16() == 400,
        Err(_) => false,
    }
}

// ---- talking to Google -------------------------------------------------------------------

const ENDED: &str = "Google ended the sign-in (this happens after a password change, or half a year without use). Sign in again.";
const UNREACHABLE: &str = "Google can't be reached right now.";

async fn token_request(st: &AppState, form: &[(&str, &str)]) -> Result<(bool, Value), String> {
    // (Without the error's own text: it can name the address, never the tokens, but nobody needs it.)
    let r = st.http.post(&st.google.ends.token).form(form).timeout(REQUEST_TIME).send().await.map_err(|_| UNREACHABLE.to_owned())?;
    let ok = r.status().is_success();
    if r.status().is_server_error() {
        return Err(UNREACHABLE.into());
    }
    Ok((ok, r.json().await.unwrap_or_default()))
}

/// A minute early, so it doesn't run out on the way.
fn valid_until(answer: &Value) -> Instant {
    Instant::now() + Duration::from_secs(answer["expires_in"].as_u64().unwrap_or(3600).clamp(60, 86_400) - 60)
}

/// A working access token, renewed when needed. `not`: this one was just refused.
async fn access(st: &AppState, not: Option<&str>) -> Result<String, String> {
    // Held while renewing: several tools at once renew it one time.
    let mut held = st.google.access.lock().await;
    if let Some((token, until)) = held.as_ref() {
        if Instant::now() < *until && Some(token.as_str()) != not {
            return Ok(token.clone());
        }
    }
    let s = saved(st);
    if s.refresh_token.is_empty() {
        return Err("Google isn't connected. The user can sign in at Settings → Web & services.".into());
    }
    let form =
        [("grant_type", "refresh_token"), ("refresh_token", &s.refresh_token), ("client_id", &s.client_id), ("client_secret", &s.client_secret)];
    let (ok, answer) = token_request(st, &form).await?;
    if let Some(token) = answer["access_token"].as_str().filter(|_| ok) {
        *held = Some((token.to_owned(), valid_until(&answer)));
        return Ok(token.to_owned());
    }
    *held = None;
    if answer["error"] == "invalid_grant" {
        if s.problem != ENDED {
            save(st, Saved { problem: ENDED.into(), ..s })?;
            crate::problems::record(st, "google", "", "", "", "", "Google signed I.R.I.S. out".into(), ENDED.into());
        }
        return Err(ENDED.into());
    }
    Err(format!("Google didn't renew the sign-in ({}).", tidy(answer["error"].as_str().unwrap_or("no reason given"), 80)))
}

async fn request(st: &AppState, method: reqwest::Method, url: &str, query: &[(&str, &str)], body: Option<&Value>) -> Result<Value, String> {
    let mut refused: Option<String> = None;
    loop {
        let token = access(st, refused.as_deref()).await?;
        let mut req = st.http.request(method.clone(), url).query(query).bearer_auth(&token).timeout(REQUEST_TIME);
        if let Some(b) = body {
            req = req.json(b);
        }
        let r = req.send().await.map_err(|_| UNREACHABLE.to_owned())?;
        let code = r.status().as_u16();
        if r.status().is_success() {
            // (Deleting answers with nothing.)
            return Ok(r.json().await.unwrap_or_default());
        }
        if code == 401 && refused.is_none() {
            refused = Some(token);
            continue;
        }
        let v: Value = r.json().await.unwrap_or_default();
        let e = &v["error"];
        let said = e.to_string();
        let service = if url.starts_with(&st.google.ends.gmail) { "Gmail" } else { "Google Calendar" };
        return Err(match code {
            403 if said.contains("SERVICE_DISABLED") || said.contains("accessNotConfigured") => {
                format!("{service} isn't switched on in your Google app: open console.cloud.google.com, search for “{service} API” and press Enable. It can take a few minutes.")
            }
            403 if said.contains("insufficient") || said.contains("INSUFFICIENT") => format!("The user hasn't allowed this for {service}: they can sign in again and tick it."),
            403 | 429 if said.contains("ateLimit") || code == 429 => format!("{service} asks to slow down. Try again in a minute."),
            404 | 410 => "It isn't there (any more).".into(),
            500.. => format!("{service} has trouble right now. Try again later."),
            _ => format!("{service} refused: {}", tidy(e["message"].as_str().unwrap_or("no reason given"), 200)),
        });
    }
}

async fn get(st: &AppState, url: &str, query: &[(&str, &str)]) -> Result<Value, String> {
    request(st, reqwest::Method::GET, url, query, None).await
}

// ---- mail --------------------------------------------------------------------------------

/// One line, without what could pass for another line.
fn tidy(text: &str, max: usize) -> String {
    let text: String = text.chars().map(|c| if c.is_control() { ' ' } else { c }).collect();
    let text = text.split_whitespace().collect::<Vec<_>>().join(" ");
    if text.chars().count() <= max { text } else { text.chars().take(max).chain(['…']).collect() }
}

/// Snippets come with their HTML escapes.
fn unescape(text: &str) -> String {
    text.replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}

fn header(message: &Value, name: &str) -> String {
    let list = message["payload"]["headers"].as_array().map(Vec::as_slice).unwrap_or_default();
    let found = list.iter().find(|h| h["name"].as_str().is_some_and(|n| n.eq_ignore_ascii_case(name)));
    tidy(found.and_then(|h| h["value"].as_str()).unwrap_or_default(), 500)
}

fn when(ms: i64) -> String {
    Local.timestamp_millis_opt(ms).single().map(|t| t.format("%a %-d %b %Y %H:%M").to_string()).unwrap_or_default()
}

fn received(message: &Value) -> i64 {
    message["internalDate"].as_str().and_then(|d| d.parse().ok()).unwrap_or(0)
}

/// An id Google gave out (it goes into an address).
fn valid_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 1100 && id.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_'))
}

fn decode(data: &str) -> String {
    let bytes = URL_SAFE.decode(data).or_else(|_| URL_SAFE_NO_PAD.decode(data)).unwrap_or_default();
    String::from_utf8_lossy(&bytes).into_owned()
}

/// The text of a mail (the plain version if it has one) and the names of its files.
fn body(message: &Value) -> (String, Vec<String>) {
    fn walk(part: &Value, depth: usize, plain: &mut String, html: &mut String, files: &mut Vec<String>) {
        if let Some(name) = part["filename"].as_str().filter(|n| !n.is_empty()) {
            files.push(tidy(name, 120));
        } else if let Some(data) = part["body"]["data"].as_str() {
            match part["mimeType"].as_str().unwrap_or_default() {
                "text/plain" => plain.push_str(&decode(data)),
                "text/html" => html.push_str(&decode(data)),
                _ => {}
            }
        }
        if depth < 12 {
            for p in part["parts"].as_array().into_iter().flatten() {
                walk(p, depth + 1, plain, html, files);
            }
        }
    }
    let (mut plain, mut html, mut files) = Default::default();
    walk(&message["payload"], 0, &mut plain, &mut html, &mut files);
    let text = if plain.trim().is_empty() && !html.is_empty() {
        // (A newsletter's page can be huge: the text is all that counts.)
        let short: String = html.chars().take(400_000).collect();
        html2text::from_read(short.as_bytes(), 100).unwrap_or_default()
    } else {
        plain
    };
    (text.trim().to_owned(), files)
}

fn list_line(m: &Value) -> String {
    let unread = m["labelIds"].as_array().is_some_and(|l| l.iter().any(|x| x == "UNREAD"));
    format!(
        "[{}] {} · {} · {}{}\n  {}",
        m["id"].as_str().unwrap_or_default(),
        when(received(m)),
        tidy(&header(m, "From"), 120),
        or(tidy(&header(m, "Subject"), 200), "(no subject)"),
        if unread { " · unread" } else { "" },
        tidy(&unescape(m["snippet"].as_str().unwrap_or_default()), 200)
    )
}

fn or(text: String, instead: &str) -> String {
    if text.is_empty() { instead.to_owned() } else { text }
}

/// The newest mails that fit Gmail's own search words, with who, what and when.
async fn search_mail(st: &AppState, query: &str, max: usize) -> Result<Vec<Value>, String> {
    let gmail = &st.google.ends.gmail;
    let count = max.to_string();
    let found = get(st, &format!("{gmail}/messages"), &[("q", query), ("maxResults", &count)]).await?;
    let ids: Vec<&str> = found["messages"].as_array().into_iter().flatten().filter_map(|m| m["id"].as_str()).filter(|id| valid_id(id)).collect();
    let one = |id: &str| {
        let url = format!("{gmail}/messages/{id}");
        async move { get(st, &url, &[("format", "metadata"), ("metadataHeaders", "From"), ("metadataHeaders", "Subject")]).await }
    };
    futures_util::future::join_all(ids.into_iter().take(max).map(one)).await.into_iter().collect()
}

async fn read_mail(st: &AppState, id: &str, conversation: bool) -> Result<(String, String), String> {
    if !valid_id(id) {
        return Err("`id` is the text in [ ] from mail_search.".into());
    }
    let gmail = &st.google.ends.gmail;
    let first = get(st, &format!("{gmail}/messages/{id}"), &[("format", "full")]).await?;
    let subject = or(header(&first, "Subject"), "(no subject)");
    let thread = first["threadId"].as_str().filter(|t| conversation && valid_id(t)).map(str::to_owned);
    let messages = match thread {
        Some(t) => get(st, &format!("{gmail}/threads/{t}"), &[("format", "full")]).await?["messages"].as_array().cloned().unwrap_or_default(),
        None => vec![first],
    };
    let limit = if messages.len() > 1 { MAX_IN_THREAD } else { MAX_MAIL };
    // The newest say the most.
    let skipped = messages.len().saturating_sub(10);
    let mut out = if skipped > 0 { format!("({skipped} older messages not shown)\n\n") } else { String::new() };
    for m in &messages[skipped..] {
        let (text, files) = body(m);
        out.push_str(&format!("[{}] {}\nFrom: {}\nTo: {}\n", m["id"].as_str().unwrap_or_default(), when(received(m)), header(m, "From"), header(m, "To")));
        let cc = header(m, "Cc");
        if !cc.is_empty() {
            out.push_str(&format!("Cc: {cc}\n"));
        }
        out.push_str(&format!("Subject: {}\n", or(header(m, "Subject"), "(no subject)")));
        if !files.is_empty() {
            out.push_str(&format!("Files (can't be opened from here): {}\n", files.join(", ")));
        }
        out.push_str(&format!("\n{}\n\n", or(crate::tools::shorten(&text, limit), "(no text)")));
    }
    Ok((out.trim_end().to_owned(), subject))
}

/// "a@b.example, Ann <ann@b.example>" checked, on one line.
fn addresses(list: &str) -> Result<String, String> {
    let list = tidy(list, 2000);
    let good = |a: &str| {
        let mail = a.rsplit_once('<').map_or(a, |(_, m)| m.trim_end_matches('>')).trim();
        let (name, host) = mail.split_once('@').unwrap_or_default();
        mail.is_ascii() && !name.is_empty() && host.contains('.') && !host.contains('@') && !mail.contains([' ', '<', '>', ':', ';', '"'])
    };
    // (Names are plain letters: anything else would need encoding of its own.)
    let parts: Vec<String> = list
        .split(',')
        .map(str::trim)
        .filter(|a| !a.is_empty())
        .map(|a| if a.is_ascii() { a.to_owned() } else { a.rsplit_once('<').map_or(a.to_owned(), |(_, m)| m.trim_end_matches('>').to_owned()) })
        .collect();
    match parts.iter().find(|a| !good(a)) {
        Some(bad) => Err(format!("“{bad}” isn't an email address.")),
        None => Ok(parts.join(", ")),
    }
}

/// A mail as it goes over the wire. Header lines are cut to one line each before this, so
/// nothing in them can add another header (a hidden recipient, say).
fn compose(to: &str, cc: &str, subject: &str, body: &str, answers: &str) -> String {
    let mut m = format!("To: {to}\r\n");
    if !cc.is_empty() {
        m.push_str(&format!("Cc: {cc}\r\n"));
    }
    let subject = tidy(subject, 500);
    // Up to 45 bytes per word, never in the middle of a letter.
    let mut words: Vec<String> = vec![String::new()];
    for c in subject.chars() {
        if words.last().is_some_and(|w| w.len() + c.len_utf8() > 45) {
            words.push(String::new());
        }
        words.last_mut().expect("never empty").push(c);
    }
    let subject = if subject.is_ascii() && subject.len() < 900 {
        subject
    } else {
        words.iter().map(|w| format!("=?UTF-8?B?{}?=", STANDARD.encode(w))).collect::<Vec<_>>().join("\r\n ")
    };
    m.push_str(&format!("Subject: {subject}\r\n"));
    if !answers.is_empty() {
        m.push_str(&format!("In-Reply-To: {answers}\r\nReferences: {answers}\r\n"));
    }
    m.push_str("MIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n");
    let text = STANDARD.encode(body.replace("\r\n", "\n").replace('\n', "\r\n"));
    for line in text.as_bytes().chunks(76) {
        m.push_str(std::str::from_utf8(line).expect("base64 is ASCII"));
        m.push_str("\r\n");
    }
    m
}

async fn send_mail(st: &AppState, to: &str, cc: &str, subject: &str, text: &str, reply_to: &str) -> Result<String, String> {
    let (to, cc) = (addresses(to)?, addresses(cc)?);
    if to.is_empty() || text.trim().is_empty() {
        return Err("A mail needs `to` and `body`.".into());
    }
    let (mut thread, mut answers, mut subject) = (None, String::new(), subject.to_owned());
    if !reply_to.is_empty() {
        let original = original(st, reply_to).await?;
        answers = header(&original, "Message-ID");
        thread = original["threadId"].as_str().map(str::to_owned);
        if subject.trim().is_empty() {
            let old = header(&original, "Subject");
            subject = if old.to_lowercase().starts_with("re:") { old } else { format!("Re: {old}") };
        }
    }
    let mut sent = json!({ "raw": URL_SAFE_NO_PAD.encode(compose(&to, &cc, &subject, text, &answers)) });
    if let Some(t) = thread {
        sent["threadId"] = t.into();
    }
    request(st, reqwest::Method::POST, &format!("{}/messages/send", st.google.ends.gmail), &[], Some(&sent)).await?;
    Ok(to)
}

async fn original(st: &AppState, id: &str) -> Result<Value, String> {
    if !valid_id(id) {
        return Err("`reply_to` is the text in [ ] of the mail you answer.".into());
    }
    let q = [("format", "metadata"), ("metadataHeaders", "From"), ("metadataHeaders", "Subject"), ("metadataHeaders", "Message-ID")];
    get(st, &format!("{}/messages/{id}", st.google.ends.gmail), &q).await
}

// ---- calendar ------------------------------------------------------------------------------

/// "2026-12-30", "2026-12-30 09:30": the day, and the time if there is one, by this
/// computer's clock.
fn moment(text: &str) -> Result<(NaiveDate, Option<DateTime<Local>>), String> {
    let text = text.trim();
    if let Ok(t) = DateTime::parse_from_rfc3339(text) {
        let t = t.with_timezone(&Local);
        return Ok((t.date_naive(), Some(t)));
    }
    if let Ok(d) = NaiveDate::parse_from_str(text, "%Y-%m-%d") {
        return Ok((d, None));
    }
    let t = ["%Y-%m-%d %H:%M", "%Y-%m-%dT%H:%M", "%Y-%m-%dT%H:%M:%S"].iter().find_map(|f| NaiveDateTime::parse_from_str(text, f).ok());
    let t = t.ok_or_else(|| format!("“{}” isn't a date: write 2026-12-30 or 2026-12-30 09:30.", tidy(text, 40)))?;
    Ok((t.date(), Some(clock(t.date(), t.time()))))
}

/// A day and a time by this computer's clock.
fn clock(d: NaiveDate, t: NaiveTime) -> DateTime<Local> {
    crate::quiet::at(d, t).unwrap_or_else(|| Local.from_utc_datetime(&d.and_time(t)))
}

fn midnight(d: NaiveDate) -> DateTime<Local> {
    clock(d, NaiveTime::MIN)
}

struct Entry {
    starts: DateTime<Local>,
    text: String,
}

/// "Tue 30 Dec 10:00–11:00", "Tue 30 Dec, all day", "Tue 30 Dec – Thu 1 Jan, all day".
fn span(event: &Value) -> Option<(DateTime<Local>, String)> {
    let side = |k: &str| {
        let v = &event[k];
        v["dateTime"].as_str().or(v["date"].as_str()).and_then(|t| moment(t).ok())
    };
    let (first, start) = side("start")?;
    let (last, end) = side("end").unwrap_or((first, start));
    let day = |d: NaiveDate| d.format("%a %-d %b").to_string();
    Some(match start {
        Some(s) => {
            let ends = match end {
                Some(e) if e.date_naive() == s.date_naive() => format!("–{}", e.format("%H:%M")),
                Some(e) => format!(" – {} {}", day(e.date_naive()), e.format("%H:%M")),
                None => String::new(),
            };
            (s, format!("{} {}{ends}", day(first), s.format("%H:%M")))
        }
        // (The end day of an all-day event is the day after it.)
        None => {
            let last = last.checked_sub_days(Days::new(1)).filter(|l| *l > first);
            (midnight(first), format!("{}{}, all day", day(first), last.map(|l| format!(" – {}", day(l))).unwrap_or_default()))
        }
    })
}

fn about(event: &Value) -> String {
    let title = or(tidy(event["summary"].as_str().unwrap_or_default(), 160), "(no title)");
    let place = tidy(event["location"].as_str().unwrap_or_default(), 120);
    if place.is_empty() { title } else { format!("{title} · at {place}") }
}

/// Every calendar the user has ticked in Google Calendar, in one list by time.
async fn events(st: &AppState, from: DateTime<Local>, to: DateTime<Local>, query: &str, max: usize, brief: bool) -> Result<Vec<String>, String> {
    let base = &st.google.ends.calendar;
    let list = get(st, &format!("{base}/users/me/calendarList"), &[("maxResults", "50")]).await?;
    let shown = list["items"].as_array().into_iter().flatten().filter(|c| c["selected"].as_bool() == Some(true) || c["primary"].as_bool() == Some(true));
    let (from, to, count) = (from.to_rfc3339(), to.to_rfc3339(), max.to_string());
    let one = |c: &Value| {
        let id = c["id"].as_str().unwrap_or_default().to_owned();
        let name = if c["primary"].as_bool() == Some(true) { String::new() } else { tidy(c["summary"].as_str().unwrap_or_default(), 60) };
        let mut q = vec![("singleEvents", "true"), ("orderBy", "startTime"), ("timeMin", &from), ("timeMax", &to), ("maxResults", &count)];
        if !query.is_empty() {
            q.push(("q", query));
        }
        async move {
            let found = get(st, &format!("{base}/calendars/{}/events", path_part(&id)), &q).await?;
            let entry = |e: &Value| {
                let me = e["attendees"].as_array().into_iter().flatten().find(|a| a["self"].as_bool() == Some(true));
                let answer = me.and_then(|a| a["responseStatus"].as_str()).unwrap_or_default();
                if e["status"] == "cancelled" || (brief && answer == "declined") {
                    return None;
                }
                let (starts, time) = span(e)?;
                let mut text = format!("{time} {}", about(e));
                if !name.is_empty() {
                    text.push_str(&format!(" · calendar “{name}”"));
                }
                if !brief {
                    text.push_str(match answer {
                        "needsAction" => " · you haven't answered",
                        "declined" => " · you declined",
                        _ => "",
                    });
                    let notes = tidy(&html2text::from_read(e["description"].as_str().unwrap_or_default().as_bytes(), 200).unwrap_or_default(), 300);
                    if !notes.is_empty() {
                        text.push_str(&format!("\n  {notes}"));
                    }
                    let guests: Vec<&str> = e["attendees"].as_array().into_iter().flatten().filter_map(|a| a["email"].as_str()).take(15).collect();
                    if !guests.is_empty() {
                        text.push_str(&format!("\n  Guests: {}", tidy(&guests.join(", "), 400)));
                    }
                    text.push_str(&format!("\n  id: {}|{id}", e["id"].as_str().unwrap_or_default()));
                }
                Some(Entry { starts, text })
            };
            Ok::<_, String>(found["items"].as_array().into_iter().flatten().filter_map(entry).collect::<Vec<_>>())
        }
    };
    let mut all = Vec::new();
    for found in futures_util::future::join_all(shown.map(one)).await {
        all.extend(found?);
    }
    all.sort_by_key(|e| e.starts);
    Ok(all.into_iter().take(max).map(|e| e.text).collect())
}

/// A calendar's id is an email address: as one piece of a web address.
fn path_part(id: &str) -> String {
    id.bytes().map(|b| if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.') { char::from(b).to_string() } else { format!("%{b:02X}") }).collect()
}

/// "event|calendar" (as calendar_events gives it) as an address.
fn event_url(st: &AppState, id: &str) -> Result<String, String> {
    let (event, calendar) = id.trim().split_once('|').unwrap_or((id.trim(), "primary"));
    if !valid_id(event) || matches!(calendar, "" | "." | "..") {
        return Err("`id` is the text after “id:” from calendar_events.".into());
    }
    Ok(format!("{}/calendars/{}/events/{event}", st.google.ends.calendar, path_part(calendar)))
}

async fn change_event(st: &AppState, args: &Value) -> Result<String, String> {
    let s = |k: &str| args[k].as_str().map(str::trim).filter(|v| !v.is_empty());
    let action = s("action").unwrap_or_default();
    // Guests hear about it: Google emails them.
    let tell = [("sendUpdates", "all")];
    if action == "delete" {
        request(st, reqwest::Method::DELETE, &event_url(st, s("id").unwrap_or_default())?, &tell, None).await?;
        return Ok("Deleted the event".into());
    }
    let mut e = json!({});
    for (ours, theirs) in [("title", "summary"), ("place", "location"), ("notes", "description")] {
        if let Some(v) = s(ours) {
            e[theirs] = v.into();
        }
    }
    if let Some(list) = s("guests") {
        e["attendees"] = addresses(list)?.split(", ").map(|a| json!({ "email": a })).collect();
    }
    if let Some(start) = s("start") {
        let (day, time) = moment(start)?;
        let end = s("end").map(moment).transpose()?;
        // (null takes back the other kind: an all-day event that gets a time, or the reverse.)
        let (from, to) = match (time, end) {
            (Some(t), Some((_, Some(end)))) if end > t => (t, end),
            (Some(t), None) => (t, t + chrono::TimeDelta::hours(1)),
            (None, Some((last, None))) if last >= day => (midnight(day), midnight(last + Days::new(1))),
            (None, None) => (midnight(day), midnight(day + Days::new(1))),
            _ => return Err("`end` has to come after `start`, and both have a time or neither.".into()),
        };
        let write = |t: DateTime<Local>| {
            if time.is_some() { json!({ "dateTime": t.to_rfc3339(), "date": null }) } else { json!({ "date": t.format("%Y-%m-%d").to_string(), "dateTime": null }) }
        };
        (e["start"], e["end"]) = (write(from), write(to));
    } else if s("end").is_some() {
        return Err("Give `start` together with `end`.".into());
    }
    let done = match action {
        "create" if e["summary"].is_null() || e["start"].is_null() => return Err("A new event needs `title` and `start`.".into()),
        "create" => request(st, reqwest::Method::POST, &format!("{}/calendars/primary/events", st.google.ends.calendar), &tell, Some(&e)).await?,
        "update" if e.as_object().is_some_and(serde_json::Map::is_empty) => return Err("Nothing to change was given.".into()),
        "update" => request(st, reqwest::Method::PATCH, &event_url(st, s("id").unwrap_or_default())?, &tell, Some(&e)).await?,
        _ => return Err("`action` is create, update or delete.".into()),
    };
    let time = span(&done).map(|(_, t)| t).unwrap_or_default();
    Ok(format!("{} {time} {}", if action == "create" { "Added" } else { "Changed" }, about(&done)))
}

// ---- the tools -----------------------------------------------------------------------------

/// Only what the user allowed: nothing to read about (or pay for) otherwise.
pub fn specs(st: &AppState) -> Vec<ToolSpec> {
    let s = status(st);
    if !s.connected {
        return Vec::new();
    }
    let spec = |name: &str, description: &str, properties: Value, required: &[&str]| ToolSpec {
        name: name.into(),
        description: description.into(),
        parameters: json!({ "type": "object", "properties": properties, "required": required }),
    };
    let text = |about: &str| json!({ "type": "string", "description": about });
    let mut all = Vec::new();
    if s.mail {
        all.push(spec(
            "mail_search",
            "Find mails in the user's Gmail, newest first: sender, subject, first words.",
            json!({ "query": text("Gmail search words, e.g. from:ann newer_than:7d is:unread. Default: unread in the inbox."),
                    "max": { "type": "integer", "description": "1-20, default 10" } }),
            &[],
        ));
        all.push(spec(
            "mail_read",
            "Read one mail in full.",
            json!({ "id": text("From mail_search"), "conversation": { "type": "boolean", "description": "The whole exchange" } }),
            &["id"],
        ));
    }
    if s.send {
        all.push(spec(
            "mail_send",
            "Send a mail from the user's address, plain text. The user sees it and approves first, so don't ask in chat too.",
            json!({ "to": text("Addresses, with commas"), "cc": text("Optional"), "subject": text("May be left out in an answer"),
                    "body": text("The text"), "reply_to": text("The id of the mail this answers") }),
            &["to", "body"],
        ));
    }
    if s.calendar {
        all.push(spec(
            "calendar_events",
            "The user's Google Calendar, all their calendars. Default: the next 7 days.",
            json!({ "from": text("2026-12-30 or 2026-12-30 09:30, the user's time"), "to": text("The last day, or a time"), "query": text("Words to look for") }),
            &[],
        ));
    }
    if s.change {
        all.push(spec(
            "calendar_change",
            "Add, change or delete an event. The user approves first, so don't ask in chat too. Guests get an email from Google.",
            json!({ "action": { "type": "string", "enum": ["create", "update", "delete"] }, "id": text("From calendar_events, for update and delete"),
                    "title": { "type": "string" }, "start": text("2026-12-30 09:30, or 2026-12-30 for all day"), "end": text("Default: an hour, or that day"),
                    "place": { "type": "string" }, "notes": { "type": "string" }, "guests": text("Email addresses, with commas (update: the whole list)") }),
            &["action"],
        ));
    }
    all
}

pub async fn run(st: &AppState, call: &ToolCall) -> ToolOutcome {
    let args: Value = serde_json::from_str(&call.arguments).unwrap_or(Value::Null);
    let s = |k: &str| args[k].as_str().unwrap_or_default().trim().to_owned();
    let result = match call.name.as_str() {
        "mail_search" => {
            let max = args["max"].as_u64().unwrap_or(10).clamp(1, 20) as usize;
            search_mail(st, &or(s("query"), "is:unread in:inbox"), max).await.map(|found| {
                let summary = format!("Looked through the mail · {}", found.len());
                (if found.is_empty() { "No mail fits.".into() } else { found.iter().map(list_line).collect::<Vec<_>>().join("\n") }, summary)
            })
        }
        "mail_read" => read_mail(st, &s("id"), args["conversation"].as_bool() == Some(true)).await.map(|(text, subject)| (text, format!("Read “{}”", tidy(&subject, 80)))),
        "mail_send" => send_mail(st, &s("to"), &s("cc"), &s("subject"), &s("body"), &s("reply_to")).await.map(|to| (format!("Sent to {to}."), format!("Sent a mail to {}", tidy(&to, 80)))),
        "calendar_events" => look_at_calendar(st, &s("from"), &s("to"), &s("query")).await,
        "calendar_change" => change_event(st, &args).await.map(|done| (format!("{done}."), done)),
        _ => Err("no such tool".into()),
    };
    match result {
        Ok((output, summary)) => ToolOutcome { ok: true, output, summary },
        Err(e) => ToolOutcome { ok: false, output: format!("Error: {e}"), summary: format!("{} didn't work", if call.name.starts_with("mail") { "Gmail" } else { "Google Calendar" }) },
    }
}

async fn look_at_calendar(st: &AppState, from: &str, to: &str, query: &str) -> Result<(String, String), String> {
    let start = if from.is_empty() { Local::now() } else { moment(from).map(|(d, t)| t.unwrap_or_else(|| midnight(d)))? };
    let end = match to {
        "" => start + chrono::TimeDelta::days(7),
        // The last day counts too.
        t => moment(t).map(|(d, t)| t.unwrap_or_else(|| midnight(d + Days::new(1))))?,
    };
    if end <= start {
        return Err("`to` has to come after `from`.".into());
    }
    let found = events(st, start, end, query, 60, false).await?;
    let summary = format!("Looked at the calendar · {}", found.len());
    Ok((if found.is_empty() { "Nothing in the calendar then.".into() } else { found.iter().map(|e| format!("- {e}")).collect::<Vec<_>>().join("\n") }, summary))
}

/// What the user can't see from the step alone: which event or mail an id stands for.
pub async fn approval_detail(st: &AppState, call: &ToolCall) -> Option<String> {
    let args: Value = serde_json::from_str(&call.arguments).ok()?;
    let id = |k: &str| args[k].as_str().map(str::trim).filter(|v| !v.is_empty());
    let unknown = |what: &str, e: String| format!("I.R.I.S. couldn't look up which {what} this is ({e}) Deny it if you aren't sure.");
    match call.name.as_str() {
        "calendar_change" if args["action"] != "create" => {
            let found = match event_url(st, id("id").unwrap_or_default()) {
                Ok(url) => get(st, &url, &[]).await,
                Err(e) => Err(e),
            };
            Some(match found {
                Ok(e) => {
                    let guests = e["attendees"].as_array().map_or(0, Vec::len);
                    let told = if guests > 0 { format!(" It has {guests} guests: Google emails them.") } else { String::new() };
                    format!("The event now: {} {}.{told}", span(&e).map(|(_, t)| t).unwrap_or_default(), about(&e))
                }
                Err(e) => unknown("event", e),
            })
        }
        "calendar_change" => id("guests").map(|_| "Google emails the guests an invitation.".into()),
        "mail_send" => {
            let mail = original(st, id("reply_to")?).await;
            Some(match mail {
                Ok(m) => format!("An answer to “{}” from {}.", tidy(&header(&m, "Subject"), 120), tidy(&header(&m, "From"), 120)),
                Err(e) => unknown("mail it answers", e),
            })
        }
        _ => None,
    }
}

// ---- the morning brief -----------------------------------------------------------------------

/// What the calendar still has today, and the unread mail Gmail marked as important (who and
/// what about, nothing of the text). Empty when not connected or not reachable.
pub async fn today(st: &AppState, now: DateTime<Local>) -> (Vec<String>, Vec<String>) {
    let s = status(st);
    let day = async {
        if !s.calendar {
            return Vec::new();
        }
        events(st, now, midnight(now.date_naive() + Days::new(1)), "", 10, true).await.unwrap_or_else(|e| {
            warn!("the brief goes without the calendar: {e}");
            Vec::new()
        })
    };
    let mail = async {
        if !s.mail {
            return Vec::new();
        }
        let found = search_mail(st, "in:inbox is:unread is:important newer_than:2d", 5).await.unwrap_or_else(|e| {
            warn!("the brief goes without the mail: {e}");
            Vec::new()
        });
        let who = |m: &Value| or(tidy(header(m, "From").split('<').next().unwrap_or_default().trim_matches([' ', '"']), 60), "Someone");
        found.iter().map(|m| format!("{}: {}", who(m), or(tidy(&header(m, "Subject"), 120), "(no subject)"))).collect()
    };
    tokio::time::timeout(Duration::from_secs(40), async { tokio::join!(day, mail) }).await.unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use axum::{
        Form, Json, Router,
        extract::{Path as P, Query, State},
        http::{HeaderMap, StatusCode},
        routing::{get as on_get, post},
    };
    use std::{collections::HashMap, sync::Arc};

    /// A made-up Google: hands out tokens, knows two mails and a few events, and remembers
    /// what it was asked.
    #[derive(Default)]
    struct Fake {
        asked: Mutex<Vec<String>>,
        scopes: Mutex<String>,
        challenge: Mutex<String>,
        ended: Mutex<bool>,
        tokens: Mutex<usize>,
        /// The access token it takes; others get a 401.
        good: Mutex<String>,
        off: Mutex<bool>,
    }
    type S = State<Arc<Fake>>;
    type Q = Query<HashMap<String, String>>;
    type Answer = (StatusCode, Json<Value>);

    fn ok(v: Value) -> Answer {
        (StatusCode::OK, Json(v))
    }

    async fn token(State(f): S, Form(q): Form<HashMap<String, String>>) -> Answer {
        f.asked.lock().unwrap().push(format!("token {}", q["grant_type"]));
        let bad = |e: &str| (StatusCode::BAD_REQUEST, Json(json!({ "error": e })));
        if q["client_secret"] != "s3cret" {
            return bad("invalid_client");
        }
        if q["grant_type"] == "authorization_code" {
            let right = URL_SAFE_NO_PAD.encode(Sha256::digest(q["code_verifier"].as_bytes())) == *f.challenge.lock().unwrap();
            if !right || q["code"] != "c0de" || !q["redirect_uri"].starts_with("http://127.0.0.1:") {
                return bad("invalid_grant");
            }
        } else if *f.ended.lock().unwrap() || q["refresh_token"] != "refresh-1" {
            return bad("invalid_grant");
        }
        let n = {
            let mut n = f.tokens.lock().unwrap();
            *n += 1;
            *n
        };
        *f.good.lock().unwrap() = format!("access-{n}");
        ok(json!({ "access_token": format!("access-{n}"), "refresh_token": "refresh-1", "expires_in": 3599, "scope": *f.scopes.lock().unwrap() }))
    }

    fn check_token(f: &Fake, h: &HeaderMap, what: String) -> Result<(), Answer> {
        f.asked.lock().unwrap().push(what);
        if h["authorization"] != format!("Bearer {}", f.good.lock().unwrap()) {
            return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": { "code": 401 } }))));
        }
        if *f.off.lock().unwrap() {
            return Err((StatusCode::FORBIDDEN, Json(json!({ "error": { "status": "PERMISSION_DENIED", "details": [{ "reason": "SERVICE_DISABLED" }] } }))));
        }
        Ok(())
    }

    fn mail(id: &str) -> Value {
        let data = |t: &str| json!({ "data": URL_SAFE.encode(t) });
        json!({ "id": id, "threadId": "t1", "internalDate": "1767000000000", "labelIds": ["UNREAD"], "snippet": "Can&#39;t wait",
            "payload": { "mimeType": "multipart/mixed",
                "headers": [{ "name": "From", "value": "Ann Example <ann@shop.example>" }, { "name": "To", "value": "me@home.example" },
                            { "name": "Subject", "value": if id == "m1" { "Dinner\r\nBcc: x" } else { "Offer" } }, { "name": "Message-Id", "value": "<abc@shop.example>" }],
                "parts": [{ "mimeType": "multipart/alternative", "parts": if id == "m1" {
                    json!([{ "mimeType": "text/plain", "body": data("Shall we say eight?") }, { "mimeType": "text/html", "body": data("<b>no</b>") }])
                } else {
                    json!([{ "mimeType": "text/html", "body": data("<h1>Half price</h1><script>evil()</script><p>Today only</p>") }])
                } }, { "mimeType": "application/pdf", "filename": "menu.pdf", "body": { "attachmentId": "a" } }] } })
    }

    async fn fake() -> (AppState, Arc<Fake>) {
        let f = Arc::new(Fake::default());
        async fn event(State(f): S, P((cal, id)): P<(String, String)>, h: HeaderMap) -> Answer {
            if let Err(e) = check_token(&f, &h, format!("event {cal} {id}")) {
                return e;
            }
            ok(json!({ "summary": "Dentist", "start": { "dateTime": "2026-12-30T10:00:00Z" }, "end": { "dateTime": "2026-12-30T11:00:00Z" }, "attendees": [{ "email": "a@b.example" }] }))
        }
        async fn change(State(f): S, m: axum::http::Method, P((cal, id)): P<(String, String)>, Query(q): Q, h: HeaderMap, body: String) -> Answer {
            if let Err(e) = check_token(&f, &h, format!("{m} {cal} {id} {} {body}", q["sendUpdates"])) {
                return e;
            }
            ok(serde_json::from_str(&body).unwrap_or_default())
        }
        let app = Router::new()
            .route("/token", post(token))
            .route("/revoke", post(|State(f): S, Form(q): Form<HashMap<String, String>>| async move { f.asked.lock().unwrap().push(format!("revoke {}", q["token"])) }))
            .route("/gmail/profile", on_get(|State(f): S, h: HeaderMap| async move { check_token(&f, &h, "profile".into()).err().unwrap_or_else(|| ok(json!({ "emailAddress": "me@home.example" }))) }))
            .route("/gmail/messages", on_get(|State(f): S, Query(q): Q, h: HeaderMap| async move {
                check_token(&f, &h, format!("search {}", q["q"])).err().unwrap_or_else(|| ok(if q["q"].contains("nothing") { json!({}) } else { json!({ "messages": [{ "id": "m1" }, { "id": "m2" }] }) }))
            }))
            .route("/gmail/messages/{id}", on_get(|State(f): S, P(id): P<String>, h: HeaderMap| async move { check_token(&f, &h, format!("mail {id}")).err().unwrap_or_else(|| ok(mail(&id))) }))
            .route("/gmail/messages/send", post(|State(f): S, h: HeaderMap, Json(v): Json<Value>| async move {
                let sent = format!("sent {} {}", v["threadId"], decode(v["raw"].as_str().unwrap()));
                check_token(&f, &h, sent).err().unwrap_or_else(|| ok(json!({ "id": "new" })))
            }))
            .route("/gmail/threads/{id}", on_get(|State(f): S, h: HeaderMap| async move { check_token(&f, &h, "thread".into()).err().unwrap_or_else(|| ok(json!({ "messages": [mail("m1"), mail("m2")] }))) }))
            .route("/calendar/calendars/primary", on_get(|State(f): S, h: HeaderMap| async move { check_token(&f, &h, "primary".into()).err().unwrap_or_else(|| ok(json!({ "id": "me@home.example" }))) }))
            .route("/calendar/users/me/calendarList", on_get(|State(f): S, h: HeaderMap| async move {
                check_token(&f, &h, "calendars".into()).err().unwrap_or_else(|| ok(json!({ "items": [{ "id": "me@home.example", "primary": true }, { "id": "fam/ily@group", "summary": "Family", "selected": true }, { "id": "hidden", "summary": "Hidden" }] })))
            }))
            .route("/calendar/calendars/{cal}/events", on_get(|State(f): S, P(cal): P<String>, h: HeaderMap| async move {
                let at = |h: u32| json!({ "dateTime": Local.with_ymd_and_hms(2026, 12, 30, h, 0, 0).unwrap().to_rfc3339() });
                check_token(&f, &h, format!("events {cal}")).err().unwrap_or_else(|| ok(json!({ "items": if cal == "me@home.example" {
                    json!([{ "id": "e2", "summary": "Call\nwith Bob", "start": at(15), "end": at(16), "location": "Room 1" },
                           { "id": "e9", "summary": "No thanks", "start": at(17), "end": at(18), "attendees": [{ "self": true, "email": "me@home.example", "responseStatus": "declined" }] }])
                } else {
                    json!([{ "id": "e1", "summary": "Holiday", "start": { "date": "2026-12-30" }, "end": { "date": "2027-01-02" } }])
                } })))
            }).post(|m: axum::http::Method, s: S, P(cal): P<String>, q: Q, h: HeaderMap, body: String| change(s, m, P((cal, "new".into())), q, h, body)))
            .route("/calendar/calendars/{cal}/events/{id}", on_get(event).patch(change).delete(change))
            .with_state(f.clone());
        let l = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let base = format!("http://{}", l.local_addr().unwrap());
        tokio::spawn(async move { axum::serve(l, app).await });
        let mut st = crate::compact::tests::state();
        st.google = Arc::new(Google { ends: Endpoints::test(&base), ..Default::default() });
        (st, f)
    }

    fn param(url: &str, k: &str) -> String {
        reqwest::Url::parse(url).unwrap().query_pairs().find(|(n, _)| n == k).map(|(_, v)| v.into_owned()).unwrap_or_default()
    }

    const ID: &str = "1-a.apps.googleusercontent.com";
    fn all() -> Wants {
        Wants { mail: true, calendar: true, send: true, change: true, port: Some(47_000) }
    }

    /// What the user does on Google's page.
    fn allow(f: &Fake, url: &str) -> String {
        *f.scopes.lock().unwrap() = param(url, "scope");
        *f.challenge.lock().unwrap() = param(url, "code_challenge");
        format!("{}/?state={}&code=c0de&scope=x", param(url, "redirect_uri"), param(url, "state"))
    }

    async fn signed_in() -> (AppState, Arc<Fake>) {
        let (st, f) = fake().await;
        set_client(&st, ID, "s3cret").await.unwrap();
        let back = allow(&f, &start(&st, all()).await.unwrap());
        assert!(finish(&st, &back, true).await.unwrap().connected);
        f.asked.lock().unwrap().clear();
        (st, f)
    }

    fn call(name: &str, args: Value) -> ToolCall {
        ToolCall { id: "1".into(), name: name.into(), arguments: args.to_string() }
    }

    #[tokio::test]
    async fn signing_in_and_out() {
        let (st, f) = fake().await;
        assert!(start(&st, all()).await.is_err(), "the app comes first");
        assert!(set_client(&st, "nonsense", "s3cret").await.is_err() && set_client(&st, ID, " ").await.is_err());
        assert!(set_client(&st, ID, "s3cret").await.unwrap().ready);
        assert!(start(&st, Wants::default()).await.is_err(), "nothing chosen");
        assert!(start(&st, Wants { port: Some(80), ..all() }).await.is_err());

        // Reading is all that is asked for, unless more is switched on.
        let url = start(&st, Wants { mail: true, calendar: true, port: Some(47_000), ..Default::default() }).await.unwrap();
        assert_eq!(param(&url, "scope"), format!("{MAIL_READ} {CALENDAR_READ}"));
        assert_eq!((param(&url, "code_challenge_method").as_str(), param(&url, "redirect_uri").as_str()), ("S256", "http://127.0.0.1:47000"));
        assert!(!url.contains("s3cret"));

        // Addresses that don't belong to it.
        for bad in ["", "hello", "http://127.0.0.1:47000/", "http://127.0.0.1:47000/?code=c0de", "http://127.0.0.1:47000/?code=c0de&state=other"] {
            assert!(finish(&st, bad, true).await.is_err(), "{bad}");
        }
        assert!(f.asked.lock().unwrap().is_empty(), "Google never saw those");
        let back = allow(&f, &url);
        let s = finish(&st, &format!("  {back} "), true).await.unwrap();
        assert!(s.connected && s.mail && s.calendar && !s.send && !s.change && s.problem.is_empty());
        assert_eq!(s.email, "me@home.example");
        assert!(finish(&st, &back, true).await.is_err(), "it works once");
        assert_eq!(specs(&st).iter().map(|s| s.name.as_str()).collect::<Vec<_>>(), READS);

        // On disk it can't be read, and what the apps see has no secret in it.
        let raw = std::fs::read(file(&st.data_dir)).unwrap();
        if cfg!(windows) {
            assert!(!raw.windows(9).any(|w| w == b"refresh-1") && !raw.windows(6).any(|w| w == b"s3cret"));
        }
        let seen = serde_json::to_string(&status(&st)).unwrap();
        assert!(!seen.contains("s3cret") && !seen.contains("refresh-1"));
        // A restart finds it again.
        *st.google.saved.lock().unwrap() = None;
        assert!(status(&st).connected);
        assert!(set_client(&st, ID, "other").await.is_err(), "not while it is in use");

        assert!(disconnect(&st).await.unwrap());
        assert_eq!(f.asked.lock().unwrap().last().unwrap(), "revoke refresh-1");
        let s = status(&st);
        assert!(!s.connected && s.ready && s.email.is_empty() && specs(&st).is_empty());
        assert!(!run(&st, &call("mail_search", json!({}))).await.ok);
    }

    #[tokio::test]
    async fn saying_no_at_google_connects_nothing() {
        let (st, f) = fake().await;
        set_client(&st, ID, "s3cret").await.unwrap();
        let url = start(&st, all()).await.unwrap();
        let no = finish(&st, &format!("http://127.0.0.1:47000/?error=access_denied&state={}", param(&url, "state")), true).await;
        assert!(no.unwrap_err().contains("didn't allow"));
        // Boxes left unticked: what was allowed is what counts.
        let back = allow(&f, &start(&st, all()).await.unwrap());
        *f.scopes.lock().unwrap() = CALENDAR_READ.into();
        let s = finish(&st, &back, true).await.unwrap();
        assert!(s.calendar && !s.mail && !s.send && !s.change);
        let back = allow(&f, &start(&st, all()).await.unwrap());
        *f.scopes.lock().unwrap() = String::new();
        assert!(finish(&st, &back, true).await.unwrap_err().contains("tick the boxes"));
        // Another try takes the place of the one before.
        let first = allow(&f, &start(&st, all()).await.unwrap());
        start(&st, all()).await.unwrap();
        assert!(finish(&st, &first, true).await.is_err());
    }

    #[tokio::test]
    async fn a_browser_on_this_computer_needs_no_pasting() {
        let (st, f) = fake().await;
        set_client(&st, ID, "s3cret").await.unwrap();
        let back = allow(&f, &start(&st, Wants { port: None, ..all() }).await.unwrap());
        let root = back.split("/?").next().unwrap().to_owned();
        assert!(st.http.get(format!("{root}/favicon.ico")).send().await.unwrap().text().await.unwrap().contains("nothing here"));
        assert!(st.http.get(&back).send().await.unwrap().text().await.unwrap().contains("Done"));
        assert!(status(&st).connected);
        tokio::time::sleep(Duration::from_millis(100)).await;
        assert!(st.http.get(&root).send().await.is_err(), "nobody listens any more");
    }

    #[tokio::test]
    async fn an_old_token_is_renewed_and_an_ended_sign_in_says_so_once() {
        let (st, f) = signed_in().await;
        *f.good.lock().unwrap() = "gone".into();
        // Several at once renew it one time.
        let ask = call("mail_search", json!({ "query": "nothing" }));
        let a = tokio::join!(run(&st, &ask), run(&st, &ask), run(&st, &ask));
        assert!(a.0.ok && a.1.ok && a.2.ok, "{}", a.0.output);
        assert_eq!(f.asked.lock().unwrap().iter().filter(|a| *a == "token refresh_token").count(), 1);

        (*f.ended.lock().unwrap(), *f.good.lock().unwrap()) = (true, "gone".into());
        for _ in 0..2 {
            assert!(run(&st, &call("mail_search", json!({}))).await.output.contains("Sign in again"));
        }
        assert_eq!(st.store.open_problems().unwrap().len(), 1);
        assert!(status(&st).problem.contains("Sign in again"));
        // Signing in again clears it.
        *f.ended.lock().unwrap() = false;
        let back = allow(&f, &start(&st, all()).await.unwrap());
        assert!(finish(&st, &back, true).await.unwrap().problem.is_empty());
        assert!(st.store.open_problems().unwrap().is_empty());
        assert!(!f.asked.lock().unwrap().iter().any(|a| a.starts_with("revoke")), "the same account keeps its sign-in");

        *f.off.lock().unwrap() = true;
        assert!(check(&st).await.problem.contains("press Enable"));
        *f.off.lock().unwrap() = false;
        assert!(check(&st).await.problem.is_empty());
    }

    #[tokio::test]
    async fn mail_is_found_read_and_sent() {
        let (st, f) = signed_in().await;
        let found = run(&st, &call("mail_search", json!({ "query": "from:ann" }))).await;
        assert!(found.output.starts_with("[m1] ") && found.output.contains("Ann Example <ann@shop.example> · Dinner Bcc: x · unread\n  Can't wait"), "{}", found.output);
        let one = run(&st, &call("mail_read", json!({ "id": "m1" }))).await.output;
        assert!(one.contains("Shall we say eight?") && !one.contains("no</b>") && one.contains("menu.pdf"), "{one}");
        let page = run(&st, &call("mail_read", json!({ "id": "m2" }))).await.output;
        assert!(page.contains("Half price") && !page.contains("evil"), "{page}");
        let both = run(&st, &call("mail_read", json!({ "id": "m1", "conversation": true }))).await.output;
        assert!(both.contains("[m1]") && both.contains("[m2]"));
        assert!(!run(&st, &call("mail_read", json!({ "id": "../profile" }))).await.ok);

        let answer = call("mail_send", json!({ "to": "Ann <ann@shop.example>", "body": "Gerne, um acht — prima!", "reply_to": "m1" }));
        assert!(approval_detail(&st, &answer).await.unwrap().contains("Dinner Bcc: x” from Ann Example"));
        assert!(run(&st, &answer).await.ok);
        let sent = f.asked.lock().unwrap().last().unwrap().clone();
        assert!(sent.starts_with("sent \"t1\" To: Ann <ann@shop.example>\r\nSubject: Re: Dinner Bcc: x\r\nIn-Reply-To: <abc@shop.example>"), "{sent}");
        assert!(sent.contains(&STANDARD.encode("Gerne, um acht — prima!")));
        // Nothing in a field can add a header of its own.
        let sneaky = run(&st, &call("mail_send", json!({ "to": "a@b.example\r\nBcc: x@evil.example", "body": "x" }))).await;
        assert!(!sneaky.ok, "{}", sneaky.output);
        run(&st, &call("mail_send", json!({ "to": "a@b.example", "subject": "Hi\r\nBcc: x@evil.example", "body": "x" }))).await;
        assert!(!f.asked.lock().unwrap().last().unwrap().contains("\nBcc:"));
        for bad in ["", "ann", "ann@shop", "a@b.example@c.example", "<a b@c.example>"] {
            assert!(!run(&st, &call("mail_send", json!({ "to": bad, "body": "x" }))).await.ok, "{bad}");
        }
    }

    #[test]
    fn long_subjects_in_other_alphabets_are_cut_between_letters() {
        let subject = "Καλημέρα σας, το ραντεβού μας μεταφέρεται για αύριο το πρωί";
        let m = compose("a@b.example", "", subject, "x", "");
        let head = m.split("Subject: ").nth(1).unwrap().split("\r\nMIME").next().unwrap();
        let back: String = head.split("\r\n ").map(|w| String::from_utf8(STANDARD.decode(w.trim_start_matches("=?UTF-8?B?").trim_end_matches("?=")).unwrap()).unwrap()).collect();
        assert_eq!(back, subject);
        assert!(head.split("\r\n ").all(|w| w.len() <= 75));
        assert_eq!(addresses("Γιώργος <g@b.example>, c@d.example").unwrap(), "g@b.example, c@d.example");
    }

    #[tokio::test]
    async fn the_calendar_is_read_and_changed() {
        let (st, f) = signed_in().await;
        let seen = run(&st, &call("calendar_events", json!({ "from": "2026-12-30", "to": "2026-12-30" }))).await.output;
        let (first, second) = (seen.find("Wed 30 Dec – Fri 1 Jan, all day Holiday · calendar “Family”"), seen.find("Wed 30 Dec 15:00–16:00 Call with Bob · at Room 1"));
        assert!(first.is_some() && first < second, "{seen}");
        assert!(seen.contains("id: e1|fam/ily@group") && seen.contains("you declined") && !seen.contains("Hidden"), "{seen}");
        assert!(!run(&st, &call("calendar_events", json!({ "from": "tomorrow" }))).await.ok);

        let last = || f.asked.lock().unwrap().last().unwrap().clone();
        let new = run(&st, &call("calendar_change", json!({ "action": "create", "title": "Dentist", "start": "2026-12-30 09:30", "guests": "a@b.example" }))).await;
        assert!(new.ok && new.summary.contains("Wed 30 Dec 09:30–10:30 Dentist"), "{}", new.output);
        assert!(last().starts_with("POST primary new all") && last().contains("a@b.example"));
        let day = run(&st, &call("calendar_change", json!({ "action": "update", "id": "e1|fam/ily@group", "start": "2026-12-31" }))).await;
        assert!(day.ok && last().starts_with("PATCH fam/ily@group e1 all") && last().contains(r#""date":"2027-01-01""#), "{}", last());
        let gone = call("calendar_change", json!({ "action": "delete", "id": "e1|fam/ily@group" }));
        // The card says which event an id is.
        let card = approval_detail(&st, &gone).await.unwrap();
        assert!(card.contains("Dentist") && card.contains("1 guests"), "{card}");
        assert!(run(&st, &gone).await.ok && last().starts_with("DELETE fam/ily@group e1 all"));
        for bad in [
            json!({ "action": "create", "title": "x" }),
            json!({ "action": "create", "title": "x", "start": "2026-12-30 09:30", "end": "2026-12-30 09:00" }),
            json!({ "action": "create", "title": "x", "start": "2026-12-30 09:30", "end": "2026-12-31" }),
            json!({ "action": "update", "id": "e1" }),
            json!({ "action": "update", "id": "../../x", "title": "x" }),
            json!({ "action": "delete" }),
            json!({ "action": "burn" }),
        ] {
            assert!(!run(&st, &call("calendar_change", bad.clone())).await.ok, "{bad}");
        }
        // Both kinds of change ask, whatever the mode; reading doesn't.
        assert!(FUNCTIONS.iter().all(|f| needs_approval(f) != READS.contains(f)));
        assert!(FUNCTIONS.iter().all(|f| crate::tools::needs_approval(f) == needs_approval(f)));
        let _ = std::fs::remove_dir_all(&*st.data_dir);
    }

    #[tokio::test]
    async fn the_brief_gets_today() {
        let (st, _) = signed_in().await;
        let now = Local.with_ymd_and_hms(2026, 12, 30, 8, 0, 0).unwrap();
        let (day, mail) = today(&st, now).await;
        assert_eq!(day.len(), 2, "without what was declined: {day:?}");
        assert!(day[1].contains("15:00–16:00 Call with Bob") && !day[1].contains("id:"), "{day:?}");
        assert_eq!(mail, ["Ann Example: Dinner Bcc: x", "Ann Example: Offer"]);
        disconnect(&st).await.unwrap();
        assert_eq!(today(&st, now).await, (vec![], vec![]));
    }
}
