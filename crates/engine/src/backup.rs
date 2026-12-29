//! Daily backups, and putting one back.
//!
//! Each backup is one ordinary `.zip` in `backups/` under the data dir: a checked copy of the
//! database (chats, agents, routines) plus the agents' files, the memory, the skills and
//! `iris.toml`. Files attached to chats never change, so they are kept once, next to the
//! zips, and not again in every backup. How many are kept follows from how far back the user
//! wants to go (see [`keep`]), and they can be copied to a second folder too, for the day the
//! disk dies.
//!
//! What is left out on purpose: the `secrets` folder (API keys, saved logins, connected
//! services) and every device's access, so whoever finds a backup can't use them. Also the
//! agents' work folders and the browser's sign-ins. Restoring here leaves all of those as
//! they are, so on the same server everything goes on working.

use std::{
    collections::{BTreeMap, HashMap, HashSet},
    fs,
    io::{self, Read, Write},
    path::{Path, PathBuf},
    sync::{
        Mutex, RwLock,
        atomic::{AtomicBool, Ordering},
    },
    time::Duration,
};

use anyhow::{Context, Result, bail};
use chrono::{DateTime, Datelike, Days, Local, NaiveDate, NaiveTime, TimeZone};
use iris_core::snapshot;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use tracing::{info, warn};

use crate::{api::AppState, config, events::Event};

/// When the daily backup is made (local time): nobody is likely to be waiting for an answer.
const AT: (u32, u32) = (3, 30);
/// After a failure, try again this much later.
const RETRY_AFTER: Duration = Duration::from_secs(60 * 60);
/// At least this much disk stays free: a backup must never be what fills the disk.
const MIN_FREE: u64 = 1024 * 1024 * 1024;
/// How many of each other kind stay. (The daily ones follow the user's choice.)
const KEEP_MANUAL: usize = 5;
const KEEP_SAFETY: usize = 3;
const KEEP_UPGRADE: usize = 2;
/// The folders that are backed up whole.
const FOLDERS: &[&str] = &["agents", "memory", "skills"];
const PREFIX: &str = "iris-backup-";
const FORMAT: u32 = 1;

/// How far back the user can go. The first one counts until they choose.
pub const CHOICES: &[&str] = &["week", "month", "year", "off"];

/// `[backup]` in iris.toml.
#[derive(Debug, Clone, Default, PartialEq, Deserialize, Serialize)]
pub struct BackupConfig {
    /// One of [`CHOICES`]; empty until the user has chosen.
    #[serde(default)]
    pub keep: String,
    /// A second folder that gets a copy of every backup; empty for none.
    #[serde(default)]
    pub copy_to: String,
}

impl BackupConfig {
    pub fn keep(&self) -> &str {
        if self.keep.is_empty() { "week" } else { &self.keep }
    }
    fn second(&self) -> Option<PathBuf> {
        (!self.copy_to.trim().is_empty()).then(|| PathBuf::from(self.copy_to.trim()))
    }
}

/// Why a backup was made.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    /// The daily one.
    Auto,
    /// The user asked for it.
    Manual,
    /// Made right before another one was restored.
    Safety,
    /// Made before a new version changed the database.
    Upgrade,
}

/// `manifest.json` in every backup.
#[derive(Debug, Clone, Serialize, Deserialize)]
struct Manifest {
    format: u32,
    kind: Kind,
    created_at: i64,
    version: String,
    schema: i64,
    agents: i64,
    messages: i64,
    /// The copy of the database, to tell a damaged one.
    db_sha256: String,
    /// Which I.R.I.S. made it: one never cleans up another's backups in a shared folder.
    #[serde(default)]
    install: String,
    /// Files attached to chats, with their size, kept in the folder next to the backups.
    #[serde(default)]
    attachments: BTreeMap<String, u64>,
}

/// A backup, as the apps show it.
#[derive(Debug, Clone, Serialize)]
pub struct Backup {
    /// The file's name.
    pub id: String,
    pub kind: Kind,
    pub created_at: i64,
    pub bytes: u64,
    pub version: String,
    pub agents: i64,
    pub messages: i64,
    /// Kept on this server's own disk, and in the second folder.
    pub here: bool,
    pub copied: bool,
    #[serde(skip)]
    manifest: Manifest,
}

/// What the engine remembers about backups while it runs.
#[derive(Default)]
pub struct Backups {
    pub config: RwLock<BackupConfig>,
    /// One backup or restore at a time.
    busy: tokio::sync::Mutex<()>,
    running: AtomicBool,
    /// A backup is being put back: no new replies until that is done.
    restoring: AtomicBool,
    last: Mutex<Last>,
}

#[derive(Default, Clone)]
struct Last {
    error: String,
    /// The backup itself is fine but the second folder didn't get it.
    copy_error: String,
}

impl Backups {
    pub fn new(config: BackupConfig) -> Self {
        Self { config: RwLock::new(config), ..Default::default() }
    }
    pub fn restoring(&self) -> bool {
        self.restoring.load(Ordering::SeqCst)
    }
}

pub fn dir(data_dir: &Path) -> PathBuf {
    data_dir.join("backups")
}

// ---- when and what to keep ----------------------------------------------------

/// Today at `AT`, also on the night the clocks jump over that time.
fn slot(date: NaiveDate) -> Option<DateTime<Local>> {
    let t = date.and_time(NaiveTime::from_hms_opt(AT.0, AT.1, 0)?);
    Local.from_local_datetime(&t).earliest().or_else(|| Local.from_local_datetime(&(t + chrono::Duration::hours(1))).earliest())
}

/// The latest time a daily backup should have been made.
fn last_slot(now: DateTime<Local>) -> Option<DateTime<Local>> {
    let today = now.date_naive();
    [today, today - Days::new(1)].into_iter().filter_map(slot).find(|t| *t <= now)
}

fn next_slot(now: DateTime<Local>) -> Option<DateTime<Local>> {
    let today = now.date_naive();
    [today, today + Days::new(1)].into_iter().filter_map(slot).find(|t| *t > now)
}

/// Which daily backups stay, the way grown-up backup programs thin them out: the newest of
/// each of the last 7 days, of each of the last 6 weeks (month, year) and of each of the last
/// 14 months (year). (The newest of a week or month can be from its end, so a few more than 4
/// and 12: the oldest one is then really a month, or a year, old.) Only days that have a backup count, so a server that was off for a while
/// doesn't lose its last good ones.
fn keep(choice: &str, times: &[i64]) -> HashSet<i64> {
    let (weeks, months) = match choice {
        "year" => (6, 14),
        "month" => (6, 0),
        _ => (0, 0),
    };
    let mut newest_first: Vec<(i64, NaiveDate)> =
        times.iter().filter_map(|ms| Some((*ms, Local.timestamp_millis_opt(*ms).single()?.date_naive()))).collect();
    newest_first.sort_by_key(|(ms, _)| -ms);
    let mut kept = HashSet::new();
    let mut take = |count: usize, period: &dyn Fn(NaiveDate) -> (i32, u32)| {
        let mut seen = Vec::new();
        for (ms, day) in &newest_first {
            let p = period(*day);
            if seen.last() == Some(&p) {
                continue;
            }
            if seen.len() == count {
                break;
            }
            seen.push(p);
            kept.insert(*ms);
        }
    };
    take(7, &|d| (d.year(), d.ordinal()));
    take(weeks, &|d| (d.iso_week().year(), d.iso_week().week()));
    take(months, &|d| (d.year(), d.month()));
    kept
}

// ---- files --------------------------------------------------------------------

/// Free space on the disk holding `path`, if the system tells.
fn free_space(path: &Path) -> Option<u64> {
    #[cfg(windows)]
    {
        use std::os::windows::ffi::OsStrExt;
        let wide: Vec<u16> = path.as_os_str().encode_wide().chain([0]).collect();
        let mut free = 0u64;
        let ok = unsafe {
            windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW(wide.as_ptr(), &mut free, std::ptr::null_mut(), std::ptr::null_mut())
        };
        (ok != 0).then_some(free)
    }
    #[cfg(not(windows))]
    {
        let _ = path;
        None
    }
}

/// Every file under `root`, as `a/b.txt` relative to it, with its size. Links are left alone.
fn files_in(root: &Path) -> Vec<(String, u64)> {
    let (mut out, mut todo) = (Vec::new(), vec![(root.to_path_buf(), String::new())]);
    while let Some((folder, at)) = todo.pop() {
        for entry in fs::read_dir(&folder).into_iter().flatten().flatten() {
            let Ok(meta) = entry.metadata() else { continue };
            let name = format!("{at}{}", entry.file_name().to_string_lossy());
            if meta.is_dir() {
                todo.push((entry.path(), format!("{name}/")));
            } else if meta.is_file() {
                out.push((name, meta.len()));
            }
        }
    }
    out.sort();
    out
}

/// Copies a file so that `to` is either complete or not there.
fn copy_whole(from: &Path, to: &Path) -> io::Result<()> {
    if let Some(parent) = to.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = PathBuf::from(format!("{}.part", to.display()));
    let done = (|| {
        let mut out = fs::File::create(&tmp)?;
        io::copy(&mut fs::File::open(from)?, &mut out)?;
        out.sync_all()?;
        drop(out);
        fs::rename(&tmp, to)
    })();
    if done.is_err() {
        let _ = fs::remove_file(&tmp);
    }
    done
}

fn sha_of(mut from: impl Read) -> io::Result<String> {
    let mut hash = Sha256::new();
    io::copy(&mut from, &mut hash)?;
    Ok(hex::encode(hash.finalize()))
}

/// Who made the backups: a random id, made up once, that says nothing about the server.
fn install_id(backups: &Path) -> String {
    let path = backups.join("made-by.txt");
    if let Ok(id) = fs::read_to_string(&path) {
        if !id.trim().is_empty() {
            return id.trim().to_owned();
        }
    }
    let id = uuid::Uuid::new_v4().simple().to_string();
    let _ = fs::write(&path, &id);
    id
}

type Zip = zip::ZipArchive<io::BufReader<fs::File>>;

fn open(path: &Path) -> Result<(Zip, Manifest)> {
    let mut zip = zip::ZipArchive::new(io::BufReader::new(fs::File::open(path)?))?;
    let mut text = String::new();
    zip.by_name("manifest.json")?.take(16 * 1024 * 1024).read_to_string(&mut text)?;
    let manifest: Manifest = serde_json::from_str(&text)?;
    if manifest.format > FORMAT {
        bail!("this backup was made by a newer I.R.I.S.; update first");
    }
    Ok((zip, manifest))
}

/// The backups in a folder, newest first. Files that aren't ours, or can't be read, are skipped.
fn list_in(folder: &Path) -> Vec<Backup> {
    let mut found: Vec<Backup> = fs::read_dir(folder)
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|e| {
            let id = e.file_name().to_string_lossy().into_owned();
            if !valid_id(&id) {
                return None;
            }
            let (_, m) = open(&e.path()).map_err(|err| warn!("the backup {id} can't be read: {err}")).ok()?;
            Some(Backup {
                id,
                kind: m.kind,
                created_at: m.created_at,
                bytes: e.metadata().map(|m| m.len()).unwrap_or(0),
                version: m.version.clone(),
                agents: m.agents,
                messages: m.messages,
                here: false,
                copied: false,
                manifest: m,
            })
        })
        .collect();
    found.sort_by_key(|b| -b.created_at);
    found
}

/// A backup's file name, and nothing that could be a path.
fn valid_id(id: &str) -> bool {
    id.strip_prefix(PREFIX)
        .and_then(|r| r.strip_suffix(".zip"))
        .is_some_and(|r| !r.is_empty() && r.len() < 60 && r.chars().all(|c| c.is_ascii_alphanumeric() || c == '-'))
}

/// `iris.toml` without the keys someone may have typed right into it.
fn without_keys(toml: &str) -> Result<String> {
    let mut doc: toml_edit::DocumentMut = toml.parse()?;
    if let Some(providers) = doc.get_mut("providers").and_then(|p| p.as_array_of_tables_mut()) {
        for p in providers.iter_mut() {
            p.remove("api_key");
        }
    }
    Ok(doc.to_string())
}

/// The settings of a backup, except what belongs to this server as it is now: its address,
/// remote access, the backups themselves and where the keys are.
fn merge_settings(backup: &str, now: &str) -> Result<String> {
    let mut doc: toml_edit::DocumentMut = backup.parse()?;
    let now: toml_edit::DocumentMut = now.parse()?;
    for section in ["server", "link", "backup"] {
        match now.get(section) {
            Some(item) => doc[section] = item.clone(),
            None => {
                doc.remove(section);
            }
        }
    }
    let current = now.get("providers").and_then(|p| p.as_array_of_tables());
    if let Some(providers) = doc.get_mut("providers").and_then(|p| p.as_array_of_tables_mut()) {
        for p in providers.iter_mut() {
            let id = p.get("id").and_then(|v| v.as_str()).unwrap_or_default().to_owned();
            let same = current.into_iter().flat_map(|c| c.iter()).find(|c| c.get("id").and_then(|v| v.as_str()) == Some(&id));
            if let Some(same) = same {
                for key in ["api_key", "api_key_env", "api_key_file"] {
                    p.remove(key);
                    if let Some(v) = same.get(key) {
                        p[key] = v.clone();
                    }
                }
            }
        }
    }
    Ok(doc.to_string())
}

// ---- making one ---------------------------------------------------------------

/// Makes a backup of everything under `data_dir` now. It only counts once it is complete,
/// on the disk, and was read back without a fault.
pub fn make(data_dir: &Path, kind: Kind) -> Result<Backup> {
    let folder = dir(data_dir);
    fs::create_dir_all(&folder).context("creating the backups folder")?;
    let live = data_dir.join("iris.db");
    let size = fs::metadata(&live).map(|m| m.len()).unwrap_or(0);
    if let Some(free) = free_space(&folder) {
        if free < MIN_FREE + size * 2 {
            bail!("the disk is nearly full ({} MB free); free some space and try again", free / 1024 / 1024);
        }
    }
    // Left over from one that was cut off.
    let work = folder.join("tmp");
    let _ = fs::remove_dir_all(&work);
    fs::create_dir_all(&work)?;
    let made = make_in(data_dir, &folder, &work, kind);
    let _ = fs::remove_dir_all(&work);
    made
}

fn make_in(data_dir: &Path, folder: &Path, work: &Path, kind: Kind) -> Result<Backup> {
    let db = work.join("iris.db");
    let contents = snapshot::copy(&data_dir.join("iris.db"), &db).context("copying the database")?;

    // Files from chats: they never change, so each is kept once for all backups.
    let from = data_dir.join("attachments");
    let kept = folder.join("attachments");
    let mut attachments = BTreeMap::new();
    for (name, size) in files_in(&from) {
        let to = kept.join(&name);
        if fs::metadata(&to).map(|m| m.len()).ok() != Some(size) {
            match copy_whole(&from.join(&name), &to) {
                Ok(()) => {}
                // Its chat was deleted this very moment.
                Err(e) if e.kind() == io::ErrorKind::NotFound => continue,
                Err(e) => return Err(e).with_context(|| format!("copying the attached file {name}")),
            }
        }
        attachments.insert(name, size);
    }

    let now = Local::now();
    let manifest = Manifest {
        format: FORMAT,
        kind,
        created_at: now.timestamp_millis(),
        version: env!("CARGO_PKG_VERSION").into(),
        schema: snapshot::schema_of(&db)?,
        agents: contents.agents,
        messages: contents.messages,
        db_sha256: sha_of(fs::File::open(&db)?)?,
        install: install_id(folder),
        attachments,
    };

    let packed = work.join("backup.zip");
    let mut zip = zip::ZipWriter::new(io::BufWriter::new(fs::File::create(&packed)?));
    let options = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated).large_file(true);
    let mut files = vec![("iris.db".to_owned(), db)];
    for top in FOLDERS {
        files.extend(files_in(&data_dir.join(top)).into_iter().map(|(name, _)| (format!("{top}/{name}"), data_dir.join(top).join(&name))));
    }
    zip.start_file("manifest.json", options)?;
    zip.write_all(serde_json::to_string_pretty(&manifest)?.as_bytes())?;
    if let Ok(settings) = fs::read_to_string(config::config_path(data_dir)) {
        zip.start_file("iris.toml", options)?;
        zip.write_all(without_keys(&settings).context("reading iris.toml")?.as_bytes())?;
    }
    for (name, path) in files {
        zip.start_file(name.as_str(), options)?;
        io::copy(&mut fs::File::open(&path).with_context(|| format!("reading {name}"))?, &mut zip)?;
    }
    zip.finish()?.into_inner().map_err(|e| e.into_error())?.sync_all()?;
    verify(&packed)?;

    let name = match kind {
        Kind::Auto => "daily",
        Kind::Manual => "manual",
        Kind::Safety => "before-restore",
        Kind::Upgrade => "before-update",
    };
    let id = format!("{PREFIX}{}-{name}.zip", now.format("%Y-%m-%d-%H%M%S"));
    fs::rename(&packed, folder.join(&id))?;
    let bytes = fs::metadata(folder.join(&id))?.len();
    Ok(Backup {
        id,
        kind,
        created_at: manifest.created_at,
        bytes,
        version: manifest.version.clone(),
        agents: manifest.agents,
        messages: manifest.messages,
        here: true,
        copied: false,
        manifest,
    })
}

/// Reads a backup from start to end: every part has to match its checksum.
fn verify(path: &Path) -> Result<()> {
    let (mut zip, manifest) = open(path)?;
    for i in 0..zip.len() {
        let mut file = zip.by_index(i)?;
        if file.name() == "iris.db" {
            if sha_of(&mut file)? != manifest.db_sha256 {
                bail!("the copy of the chats in the backup is damaged");
            }
        } else {
            io::copy(&mut file, &mut io::sink())?;
        }
    }
    Ok(())
}

/// Deletes the backups that are no longer needed, and attached files no backup has any more.
/// Only what this I.R.I.S. made itself.
fn prune(folder: &Path, choice: &str, install: &str) {
    let all = list_in(folder);
    // One that can't be read (made by a newer version, say) may need any of the attached files.
    let names = fs::read_dir(folder).into_iter().flatten().flatten().filter(|e| valid_id(&e.file_name().to_string_lossy()));
    let all_read = names.count() == all.len();
    let (mine, others): (Vec<_>, Vec<_>) = all.into_iter().partition(|b| b.manifest.install == install);
    let daily: Vec<i64> = mine.iter().filter(|b| b.kind == Kind::Auto).map(|b| b.created_at).collect();
    // Turned off: what is there stays.
    let stay = if choice == "off" { daily.iter().copied().collect() } else { keep(choice, &daily) };
    let mut counts: HashMap<Kind, usize> = HashMap::new();
    let mut needed: HashSet<String> = others.iter().flat_map(|b| b.manifest.attachments.keys().cloned()).collect();
    for b in mine {
        let n = counts.entry(b.kind).or_default();
        *n += 1;
        let stays = match b.kind {
            Kind::Auto => stay.contains(&b.created_at),
            Kind::Manual => *n <= KEEP_MANUAL,
            Kind::Safety => *n <= KEEP_SAFETY,
            Kind::Upgrade => *n <= KEEP_UPGRADE,
        };
        if stays || fs::remove_file(folder.join(&b.id)).is_err() {
            needed.extend(b.manifest.attachments.into_keys());
        }
    }
    let kept = folder.join("attachments");
    for (name, _) in files_in(&kept) {
        if all_read && !needed.contains(&name) {
            let _ = fs::remove_file(kept.join(&name));
            // The chat's folder, once it is empty.
            if let Some(parent) = kept.join(&name).parent() {
                let _ = fs::remove_dir(parent);
            }
        }
    }
}

/// Brings the second folder up to date: whatever it is missing, not just the latest one (the
/// drive may have been unplugged for a while).
fn copy_out(folder: &Path, second: &Path) -> Result<()> {
    if !second.is_dir() {
        bail!("the folder {} isn't there (is the drive connected?)", second.display());
    }
    let there: HashSet<String> = list_in(second).into_iter().map(|b| b.id).collect();
    for b in list_in(folder).into_iter().filter(|b| !there.contains(&b.id)) {
        if let Some(free) = free_space(second) {
            if free < b.bytes + 100 * 1024 * 1024 {
                bail!("the second folder's disk is full");
            }
        }
        for (name, size) in &b.manifest.attachments {
            let to = second.join("attachments").join(name);
            if fs::metadata(&to).map(|m| m.len()).ok() != Some(*size) {
                copy_whole(&folder.join("attachments").join(name), &to)?;
            }
        }
        copy_whole(&folder.join(&b.id), &second.join(&b.id))?;
        verify(&second.join(&b.id))?;
    }
    Ok(())
}

/// Before a new version changes the database's structure: a copy to go back to.
pub fn before_upgrade(data_dir: &Path) {
    if !snapshot::needs_upgrade(&data_dir.join("iris.db")) {
        return;
    }
    match make(data_dir, Kind::Upgrade) {
        Ok(b) => {
            info!("made the backup {} before updating the database", b.id);
            let folder = dir(data_dir);
            let choice = config::load(data_dir).map(|c| c.backup.keep().to_owned()).unwrap_or_else(|_| "week".into());
            prune(&folder, &choice, &install_id(&folder));
        }
        // Going on is still right: updating the database is a transaction of its own.
        Err(e) => warn!("no backup before updating the database: {e:#}"),
    }
}

/// Makes a backup, copies it to the second folder, and cleans up. Tells the apps, and keeps
/// one entry in the problems list while backups fail.
pub async fn run(st: &AppState, kind: Kind) -> Result<Backup, String> {
    let _one = st.backups.busy.lock().await;
    st.backups.running.store(true, Ordering::Relaxed);
    st.emit(Event::BackupsChanged);
    let (data_dir, cfg) = (st.data_dir.clone(), st.backups.config.read().unwrap().clone());
    let since = std::time::Instant::now();
    let done = tokio::task::spawn_blocking(move || {
        let made = make(&data_dir, kind)?;
        let folder = dir(&data_dir);
        let install = install_id(&folder);
        prune(&folder, cfg.keep(), &install);
        let copied = cfg.second().map(|second| {
            copy_out(&folder, &second)?;
            prune(&second, cfg.keep(), &install);
            anyhow::Ok(())
        });
        anyhow::Ok((made, copied))
    })
    .await
    .unwrap_or_else(|e| Err(anyhow::anyhow!("the backup stopped: {e}")));
    st.backups.running.store(false, Ordering::Relaxed);

    let (result, last) = match done {
        Ok((made, copied)) => {
            info!("backup {} made in {} ms, {} KB", made.id, since.elapsed().as_millis(), made.bytes / 1024);
            let copy_error = copied.and_then(Result::err).map(|e| format!("{e:#}")).unwrap_or_default();
            (Ok(made), Last { error: String::new(), copy_error })
        }
        Err(e) => {
            warn!("the backup failed: {e:#}");
            (Err(format!("{e:#}")), Last { error: format!("{e:#}"), copy_error: String::new() })
        }
    };
    let (title, detail) = match (last.error.is_empty(), last.copy_error.is_empty()) {
        (false, _) => ("The backup failed", last.error.clone()),
        (_, false) => ("The backup's second copy failed", format!("The backup on the server is fine, but {}.", last.copy_error)),
        _ => ("", String::new()),
    };
    // One entry at most: the latest state.
    if st.store.resolve_problem_kind("backup").unwrap_or(0) > 0 {
        st.emit(Event::ProblemsChanged);
    }
    if !title.is_empty() {
        crate::problems::record(st, "backup", "", "", "", "", title.into(), detail);
    }
    *st.backups.last.lock().unwrap() = last;
    st.emit(Event::BackupsChanged);
    result
}

/// Makes the daily backup, also a missed one once the server is on again.
pub async fn run_forever(st: AppState) {
    tokio::time::sleep(Duration::from_secs(3 * 60)).await;
    let newest = |folder: &Path| list_in(folder).into_iter().filter(|b| b.kind == Kind::Auto).map(|b| b.created_at).max();
    let mut last = newest(&dir(&st.data_dir));
    loop {
        let on = st.backups.config.read().unwrap().keep() != "off";
        let due = last_slot(Local::now()).is_some_and(|slot| last.is_none_or(|l| l < slot.timestamp_millis()));
        let mut wait = Duration::from_secs(5 * 60);
        if on && due {
            match run(&st, Kind::Auto).await {
                Ok(b) => last = Some(b.created_at),
                Err(_) => wait = RETRY_AFTER,
            }
            let st = st.clone();
            let _ = tokio::task::spawn_blocking(move || crate::undo::prune(&st)).await;
        }
        tokio::time::sleep(wait).await;
    }
}

// ---- what the apps see --------------------------------------------------------

#[derive(Serialize)]
pub struct Status {
    /// "week", "month", "year" or "off", and whether the user chose it (if not, the apps ask).
    keep: String,
    chosen: bool,
    copy_to: String,
    running: bool,
    /// Why the last one failed, if it did; and why the second folder didn't get its copy.
    error: String,
    copy_error: String,
    next: Option<i64>,
    /// Everything the backups take on the server's disk.
    bytes: u64,
    free: Option<u64>,
    list: Vec<Backup>,
}

pub fn status(st: &AppState) -> Status {
    let cfg = st.backups.config.read().unwrap().clone();
    let folder = dir(&st.data_dir);
    let mut list = list_in(&folder);
    list.iter_mut().for_each(|b| b.here = true);
    for other in cfg.second().map(|s| list_in(&s)).unwrap_or_default() {
        match list.iter_mut().find(|b| b.id == other.id) {
            Some(b) => b.copied = true,
            // Only there: from before the disk was replaced, or from another server.
            None => list.push(Backup { copied: true, ..other }),
        }
    }
    list.sort_by_key(|b| -b.created_at);
    let last = st.backups.last.lock().unwrap().clone();
    Status {
        next: (cfg.keep() != "off").then(|| next_slot(Local::now())).flatten().map(|t| t.timestamp_millis()),
        keep: cfg.keep().to_owned(),
        chosen: !cfg.keep.is_empty(),
        copy_to: cfg.copy_to,
        running: st.backups.running.load(Ordering::Relaxed),
        error: last.error,
        copy_error: last.copy_error,
        bytes: files_in(&folder).iter().map(|(_, size)| size).sum(),
        free: free_space(&folder),
        list,
    }
}

/// Whether the user still has to choose how long backups are kept (cheap: for the apps' start).
pub fn asked(st: &AppState) -> bool {
    !st.backups.config.read().unwrap().keep.is_empty()
}

/// Saves the user's choices, checking that the second folder can really be written to.
pub fn set_config(st: &AppState, keep: Option<String>, copy_to: Option<String>) -> Result<(), String> {
    let mut cfg = st.backups.config.read().unwrap().clone();
    if let Some(k) = keep {
        if !CHOICES.contains(&k.as_str()) {
            return Err("keep must be week, month, year or off".into());
        }
        cfg.keep = k;
    }
    if let Some(folder) = copy_to {
        let folder = folder.trim().trim_matches('"').to_owned();
        if !folder.is_empty() {
            let path = Path::new(&folder);
            if !path.is_absolute() {
                return Err("write the whole path of the folder, like D:\\Backups".into());
            }
            fs::create_dir_all(path).map_err(|e| format!("can't use that folder: {e}"))?;
            let real = |p: &Path| fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
            if real(path).starts_with(real(&st.data_dir)) {
                return Err("choose a folder outside I.R.I.S.'s own data, best on another disk".into());
            }
            let probe = path.join("iris-write-test.tmp");
            fs::write(&probe, b"ok").map_err(|e| format!("can't write to that folder: {e}"))?;
            let _ = fs::remove_file(&probe);
        }
        cfg.copy_to = folder;
    }
    config::set_backup(&st.data_dir, &cfg).map_err(|e| e.to_string())?;
    *st.backups.config.write().unwrap() = cfg;
    st.emit(Event::BackupsChanged);
    Ok(())
}

// ---- putting one back ---------------------------------------------------------

/// Unpacks and checks a backup in a work folder, without touching anything live.
fn unpack(data_dir: &Path, path: &Path, work: &Path) -> Result<Manifest> {
    let _ = fs::remove_dir_all(work);
    fs::create_dir_all(work)?;
    verify(path).context("the backup is damaged")?;
    let (mut zip, manifest) = open(path)?;
    if manifest.schema > iris_core::store::SCHEMA {
        bail!("this backup was made by a newer I.R.I.S.; update first");
    }
    for i in 0..zip.len() {
        let mut file = zip.by_index(i)?;
        // Only what a backup holds, and only inside the work folder.
        let Some(name) = file.enclosed_name() else { continue };
        let top = name.components().next().map(|c| c.as_os_str().to_string_lossy().into_owned()).unwrap_or_default();
        if file.is_dir() || !(FOLDERS.contains(&top.as_str()) || matches!(name.to_str(), Some("iris.db" | "iris.toml"))) {
            continue;
        }
        let to = work.join(&name);
        fs::create_dir_all(to.parent().context("no folder")?)?;
        io::copy(&mut file, &mut fs::File::create(&to)?)?;
    }
    if !work.join("iris.db").exists() {
        bail!("there are no chats in this backup");
    }
    snapshot::prepare(&work.join("iris.db"), &data_dir.join("iris.db")).context("the chats in the backup can't be read")?;
    Ok(manifest)
}

/// Swaps the live data for the unpacked one. If anything fails, everything is as before.
fn swap(st: &AppState, work: &Path) -> Result<()> {
    let data_dir: &Path = &st.data_dir;
    let old = work.join("old");
    fs::create_dir_all(&old)?;
    let settings = config::config_path(data_dir);
    let now = fs::read_to_string(&settings)?;
    let merged = match fs::read_to_string(work.join("iris.toml")) {
        Ok(backup) => merge_settings(&backup, &now)?,
        Err(_) => now.clone(),
    };
    let mut moved: Vec<&str> = Vec::new();
    let done = (|| -> Result<()> {
        for top in FOLDERS {
            let (live, new) = (data_dir.join(top), work.join(top));
            if live.exists() {
                fs::rename(&live, old.join(top)).with_context(|| format!("the folder {top} is in use"))?;
            }
            moved.push(top);
            if new.exists() {
                fs::rename(&new, &live)?;
            }
        }
        write_whole(&settings, &merged)?;
        // Last, and all or nothing by itself.
        st.store.replace_with(&work.join("iris.db"))?;
        Ok(())
    })();
    if done.is_err() {
        let _ = write_whole(&settings, &now);
        for top in moved {
            let _ = fs::remove_dir_all(data_dir.join(top));
            let _ = fs::rename(old.join(top), data_dir.join(top));
        }
    }
    done
}

fn write_whole(path: &Path, text: &str) -> io::Result<()> {
    let tmp = path.with_extension("tmp");
    fs::write(&tmp, text)?;
    fs::rename(&tmp, path)
}

/// Files attached to the restored chats that are no longer there.
fn bring_attachments(data_dir: &Path, from: &Path, manifest: &Manifest) {
    for (name, size) in &manifest.attachments {
        // (The names come from the backup: nothing may lead out of the folder.)
        if name.split(['/', '\\']).any(|part| part == ".." || part.contains(':')) || name.starts_with(['/', '\\']) {
            continue;
        }
        let to = data_dir.join("attachments").join(name);
        if fs::metadata(&to).map(|m| m.len()).ok() != Some(*size) {
            if let Err(e) = copy_whole(&from.join("attachments").join(name), &to) {
                warn!("the attached file {name} is not in the backup: {e}");
            }
        }
    }
}

/// Puts a backup back: stops what the agents are doing, makes a backup of how things are now,
/// and swaps the data. The engine keeps running; the apps reload everything.
pub async fn restore(st: &AppState, id: &str) -> Result<Backup, String> {
    if !valid_id(id) {
        return Err("there is no such backup".into());
    }
    let _one = st.backups.busy.lock().await;
    let second = st.backups.config.read().unwrap().second();
    let folder = [Some(dir(&st.data_dir)), second]
        .into_iter()
        .flatten()
        .find(|f| f.join(id).is_file())
        .ok_or("that backup is no longer there")?;
    let work = st.data_dir.join("restore");

    let (data_dir, path, to) = (st.data_dir.clone(), folder.join(id), work.clone());
    let unpacked = blocking(move || unpack(&data_dir, &path, &to)).await;
    let manifest = match unpacked {
        Ok(m) => m,
        Err(e) => {
            let _ = fs::remove_dir_all(&work);
            return Err(e);
        }
    };

    st.backups.restoring.store(true, Ordering::SeqCst);
    let done = replace(st, &work, folder, manifest).await;
    st.backups.restoring.store(false, Ordering::SeqCst);
    let _ = fs::remove_dir_all(&work);
    match &done {
        Ok(safety) => info!("restored {id}; how it was before is in {}", safety.id),
        Err(e) => warn!("restoring {id} failed: {e}"),
    }
    // Everything may be different: every app loads it all again.
    st.emit(Event::Lagged { missed: 0 });
    done
}

async fn blocking<T: Send + 'static>(f: impl FnOnce() -> Result<T> + Send + 'static) -> Result<T, String> {
    tokio::task::spawn_blocking(f).await.map_err(|e| e.to_string())?.map_err(|e| format!("{e:#}"))
}

async fn replace(st: &AppState, work: &Path, folder: PathBuf, manifest: Manifest) -> Result<Backup, String> {
    // Messages waiting to be sent belong to the chats as they are now.
    st.queues.lock().unwrap().clear();
    st.followups.lock().unwrap().clear();
    for run in st.runs.lock().unwrap().values() {
        run.cancel.cancel();
    }
    for _ in 0..150 {
        if st.runs.lock().unwrap().is_empty() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }
    if !st.runs.lock().unwrap().is_empty() {
        return Err("an agent is still working and didn't stop; try again in a minute".into());
    }

    let data_dir = st.data_dir.clone();
    let safety = blocking(move || make(&data_dir, Kind::Safety).context("no backup of how things are now, so nothing was changed")).await?;
    let (state, from) = (st.clone(), work.to_path_buf());
    blocking(move || {
        swap(&state, &from)?;
        bring_attachments(&state.data_dir, &folder, &manifest);
        // The one that was just made may be one too many.
        let own = dir(&state.data_dir);
        prune(&own, state.backups.config.read().unwrap().keep(), &install_id(&own));
        Ok(())
    })
    .await?;
    reload(st).map_err(|e| format!("{e:#}"))?;
    Ok(safety)
}

/// Takes over the restored settings, and doesn't run everything that was "due" since then.
fn reload(st: &AppState) -> Result<()> {
    let cfg = config::load(&st.data_dir)?;
    *st.defaults.write().unwrap() = cfg.defaults.clone();
    *st.limits.write().unwrap() = cfg.limits.clone();
    *st.style.write().unwrap() = cfg.style.clone();
    *st.quiet.write().unwrap() = cfg.quiet.clone();
    *st.setup.write().unwrap() = cfg.setup.clone();
    *st.search.write().unwrap() = config::search_settings(&st.data_dir, &cfg);
    st.reload_providers()?;
    let now = Local::now();
    for mut r in st.store.list_routines()? {
        if r.enabled && r.next_run.is_some_and(|t| t < now.timestamp_millis()) {
            r.next_run = crate::routines::next_run(&r.schedule, now).ok().flatten();
            r.enabled = r.next_run.is_some();
            st.store.save_routine(&r)?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use iris_core::{MessageRole, MessageStatus, Store};
    use std::sync::Arc;

    fn at(y: i32, m: u32, d: u32, h: u32, min: u32) -> DateTime<Local> {
        Local.with_ymd_and_hms(y, m, d, h, min, 0).unwrap()
    }

    /// An engine with its data on disk, like the real one.
    fn engine() -> AppState {
        let mut st = crate::compact::tests::state();
        st.store = Arc::new(Store::open(&st.data_dir.join("iris.db")).unwrap());
        config::load(&st.data_dir).unwrap();
        st
    }

    fn files(st: &AppState) -> Vec<String> {
        list_in(&dir(&st.data_dir)).into_iter().map(|b| b.id).collect()
    }

    #[test]
    fn daily_times() {
        assert_eq!(last_slot(at(2026, 11, 2, 10, 0)), Some(at(2026, 11, 2, 3, 30)));
        assert_eq!(last_slot(at(2026, 11, 2, 3, 29)), Some(at(2026, 11, 1, 3, 30)));
        assert_eq!(next_slot(at(2026, 11, 2, 10, 0)), Some(at(2026, 11, 3, 3, 30)));
        // Every day of a year has a time, clock changes included (whatever zone this runs in).
        let first = NaiveDate::from_ymd_opt(2026, 1, 1).unwrap();
        assert!((0..365).all(|i| slot(first + Days::new(i)).is_some()));
    }

    #[test]
    fn thinning_keeps_days_then_weeks_then_months() {
        // One backup a day for two years.
        let times: Vec<i64> = (0..730).map(|i| slot(NaiveDate::from_ymd_opt(2026, 11, 2).unwrap() - Days::new(i)).unwrap().timestamp_millis()).collect();
        let day = |ms: i64| Local.timestamp_millis_opt(ms).unwrap().date_naive();
        let kept = |choice: &str| {
            let mut v: Vec<NaiveDate> = keep(choice, &times).into_iter().map(day).collect();
            v.sort_by_key(|d| std::cmp::Reverse(*d));
            v
        };
        let week = kept("week");
        assert_eq!(week.len(), 7);
        assert_eq!(week[6].to_string(), "2026-10-27");
        let month = kept("month");
        assert!((10..=12).contains(&month.len()), "{month:?}");
        assert!((*month.last().unwrap() - week[0]).num_days() <= -28, "about a month back: {month:?}");
        let year = kept("year");
        assert!(year.len() <= 27, "a year stays small: {}", year.len());
        assert!((*year.last().unwrap() - week[0]).num_days() <= -365, "a whole year back: {year:?}");
        // Thinning day by day over a year ends up with the same number: nothing is dropped too early.
        let mut have: Vec<i64> = Vec::new();
        for t in times.iter().rev() {
            have.push(*t);
            let stay = keep("year", &have);
            have.retain(|t| stay.contains(t));
        }
        assert!(have.len() >= 20 && (day(have[0]) - week[0]).num_days() <= -365, "{}", have.len());
        // A server that was off for months keeps its last ones.
        assert_eq!(keep("week", &times[300..305]).len(), 5);
        // Two on one day: the newer.
        let twice = [at(2026, 11, 2, 3, 30).timestamp_millis(), at(2026, 11, 2, 9, 0).timestamp_millis()];
        assert_eq!(keep("week", &twice).into_iter().collect::<Vec<_>>(), [twice[1]]);
    }

    #[tokio::test]
    async fn a_backup_holds_no_keys_and_brings_everything_back() {
        let st = engine();
        let d = st.data_dir.clone();
        config::set_style(&d, &config::StyleConfig { preset: "witty".into(), custom: "Call me Sam.".into() }).unwrap();
        let settings = config::config_path(&d);
        let with_key = fs::read_to_string(&settings).unwrap().replace("api_key_env = \"DEEPSEEK_API_KEY\"", "api_key = \"sk-very-secret\"");
        assert!(with_key.contains("sk-very-secret"));
        fs::write(&settings, with_key).unwrap();
        fs::create_dir_all(d.join("secrets")).unwrap();
        fs::write(d.join("secrets").join("deepseek.key"), "sk-also-secret").unwrap();
        let bee = st.store.create_agent(serde_json::from_value(serde_json::json!({ "name": "Bee" })).unwrap()).unwrap();
        let chat = st.store.chat_thread(&bee.id, "Bee").unwrap().id;
        st.store.insert_message(&chat, MessageRole::User, "remember the tortoise", MessageStatus::Complete, None).unwrap();
        let file = crate::attachments::save(&d, &chat, "photo.png", b"pixels").unwrap();
        crate::memory::write(&crate::memory::memory_path(&d, &bee.id), "- likes tea").unwrap();
        crate::memory::write(&crate::memory::user_path(&d), "- is called Sam").unwrap();
        crate::skills::save(&d, "make tea", "How to make tea", "Boil water.").unwrap();
        st.store.create_device("phone", "token-hash-1").unwrap();

        let made = run(&st, Kind::Auto).await.unwrap();
        assert_eq!((made.agents, made.messages), (1, 1));
        // Nothing secret in it, in any part.
        let (mut zip, _) = open(&dir(&d).join(&made.id)).unwrap();
        for i in 0..zip.len() {
            let mut f = zip.by_index(i).unwrap();
            assert!(!f.name().contains("secrets"));
            let mut bytes = Vec::new();
            f.read_to_end(&mut bytes).unwrap();
            let text = String::from_utf8_lossy(&bytes);
            assert!(!text.contains("secret") && !text.contains("token-hash-1"), "{}", f.name());
        }

        // Everything goes wrong.
        st.store.delete_agent(&bee.id).unwrap();
        crate::attachments::remove_threads(&d, std::slice::from_ref(&chat));
        crate::memory::remove_agent_files(&d, &bee.id);
        crate::memory::write(&crate::memory::user_path(&d), "- nonsense").unwrap();
        crate::skills::delete(&d, "make tea");
        crate::skills::save(&d, "new skill", "Made later", "Anything.").unwrap();
        config::set_style(&d, &config::StyleConfig::default()).unwrap();
        config::set_link(&d, &crate::link::LinkConfig { url: "https://relay.example".into(), enabled: true }).unwrap();

        let mut events = st.events.subscribe();
        let safety = restore(&st, &made.id).await.unwrap();
        assert_eq!(safety.kind, Kind::Safety);
        assert_eq!(st.store.get_agent(&bee.id).unwrap().unwrap().name, "Bee");
        assert_eq!(st.store.search_messages("tortoise", None, 5).unwrap().len(), 1);
        assert_eq!(fs::read(crate::attachments::path_of(&d, &chat, &file)).unwrap(), b"pixels");
        assert_eq!(crate::memory::read(&crate::memory::memory_path(&d, &bee.id)), "- likes tea");
        assert_eq!(crate::memory::read(&crate::memory::user_path(&d)), "- is called Sam");
        assert_eq!(crate::skills::list(&d).iter().map(|s| s.name.as_str()).collect::<Vec<_>>(), ["make-tea"]);
        assert_eq!(st.style.read().unwrap().custom, "Call me Sam.", "the running engine uses it at once");
        let cfg = config::load(&d).unwrap();
        assert_eq!(cfg.link.url, "https://relay.example", "remote access stays as it is now");
        assert_eq!(cfg.providers[0].resolve_api_key().unwrap().as_deref(), Some("sk-very-secret"), "and so do the keys");
        assert_eq!(fs::read_to_string(d.join("secrets").join("deepseek.key")).unwrap(), "sk-also-secret");
        assert_eq!(st.store.list_devices().unwrap().len(), 1);
        assert!(!d.join("restore").exists());
        let mut told = false;
        while let Ok(e) = events.try_recv() {
            told |= matches!(e, Event::Lagged { .. });
        }
        assert!(told, "the apps load everything again");

        // And the restore itself can be taken back.
        restore(&st, &safety.id).await.unwrap();
        assert!(st.store.get_agent(&bee.id).unwrap().is_none());
        assert_eq!(crate::memory::read(&crate::memory::user_path(&d)), "- nonsense");
        assert_eq!(crate::skills::list(&d)[0].name, "new-skill");
        let _ = fs::remove_dir_all(&*d);
    }

    #[tokio::test]
    async fn damaged_or_foreign_backups_change_nothing() {
        let st = engine();
        st.store.create_agent(serde_json::from_value(serde_json::json!({ "name": "Bee" })).unwrap()).unwrap();
        let made = run(&st, Kind::Manual).await.unwrap();
        let path = dir(&st.data_dir).join(&made.id);
        let mut bytes = fs::read(&path).unwrap();
        let middle = bytes.len() / 2;
        bytes[middle..middle + 64].fill(0);
        fs::write(&path, bytes).unwrap();
        st.store.create_agent(serde_json::from_value(serde_json::json!({ "name": "Owl" })).unwrap()).unwrap();
        assert!(restore(&st, &made.id).await.is_err());
        assert_eq!(st.store.list_agents().unwrap().len(), 2, "nothing was touched");
        assert!(!st.backups.restoring());
        for id in ["../iris.db", "iris-backup-..\\x.zip", "iris-backup-2026.zip", "local-token.txt", ""] {
            assert!(restore(&st, id).await.is_err(), "{id}");
        }
        let _ = fs::remove_dir_all(&*st.data_dir);
    }

    #[tokio::test]
    async fn a_second_folder_gets_what_it_missed_and_keeps_what_isnt_ours() {
        let st = engine();
        let second = std::env::temp_dir().join(format!("iris-second-{}", uuid::Uuid::new_v4().simple()));
        assert!(set_config(&st, None, Some("backups".into())).is_err(), "not a whole path");
        assert!(set_config(&st, None, Some(st.data_dir.join("x").display().to_string())).is_err(), "inside our own data");
        run(&st, Kind::Manual).await.unwrap();
        set_config(&st, Some("month".into()), Some(second.display().to_string())).unwrap();
        assert_eq!(config::load(&st.data_dir).unwrap().backup, *st.backups.config.read().unwrap());

        // Another server's backup is in that folder too.
        let other = engine();
        let theirs = run(&other, Kind::Auto).await.unwrap();
        fs::copy(dir(&other.data_dir).join(&theirs.id), second.join(&theirs.id)).unwrap();

        tokio::time::sleep(Duration::from_millis(1100)).await; // (names go by the second)
        for _ in 0..KEEP_MANUAL {
            run(&st, Kind::Manual).await.unwrap();
            tokio::time::sleep(Duration::from_millis(1100)).await;
        }
        assert_eq!(files(&st).len(), KEEP_MANUAL);
        let there: Vec<String> = list_in(&second).into_iter().map(|b| b.id).collect();
        assert_eq!(there.len(), KEEP_MANUAL + 1, "{there:?}");
        assert!(there.contains(&theirs.id));
        let shown = status(&st);
        assert!(shown.list.iter().any(|b| b.id == theirs.id && !b.here && b.copied), "it can be restored from there");

        // The drive is unplugged: the backup is made all the same, and it says so once.
        fs::remove_dir_all(&second).unwrap();
        run(&st, Kind::Manual).await.unwrap();
        tokio::time::sleep(Duration::from_millis(1100)).await;
        run(&st, Kind::Manual).await.unwrap();
        let problems = st.store.open_problems().unwrap();
        assert_eq!(problems.len(), 1);
        assert_eq!(problems[0].kind, "backup");
        set_config(&st, None, Some(String::new())).unwrap();
        tokio::time::sleep(Duration::from_millis(1100)).await;
        run(&st, Kind::Manual).await.unwrap();
        assert!(st.store.open_problems().unwrap().is_empty(), "fine again");
        let _ = fs::remove_dir_all(&*st.data_dir);
        let _ = fs::remove_dir_all(&*other.data_dir);
    }

    /// What a backup costs with a lot of data: `cargo test --release backup_cost -- --ignored --nocapture`.
    #[tokio::test]
    #[ignore]
    async fn backup_cost() {
        let st = engine();
        let bee = st.store.create_agent(serde_json::from_value(serde_json::json!({ "name": "Bee" })).unwrap()).unwrap();
        let chat = st.store.chat_thread(&bee.id, "Bee").unwrap().id;
        for wanted in [2_000, 20_000] {
            let have = st.store.list_messages(&chat).unwrap().len();
            for i in have..wanted {
                let text: String = (0..60).map(|w| format!("{} ", (i * 7919 + w * 104_729) % 50_021)).collect();
                st.store.insert_message(&chat, MessageRole::User, &format!("{text}{}", "and some ordinary words ".repeat(20)), MessageStatus::Complete, None).unwrap();
            }
            let db = fs::metadata(st.data_dir.join("iris.db")).unwrap().len();
            let since = std::time::Instant::now();
            let made = run(&st, Kind::Manual).await.unwrap();
            let make_ms = since.elapsed().as_millis();
            let since = std::time::Instant::now();
            restore(&st, &made.id).await.unwrap();
            println!(
                "{wanted} messages: database {} KB, backup {} KB in {make_ms} ms, restore {} ms",
                db / 1024,
                made.bytes / 1024,
                since.elapsed().as_millis()
            );
        }
        let _ = fs::remove_dir_all(&*st.data_dir);
    }
}
