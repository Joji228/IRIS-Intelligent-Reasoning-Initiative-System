//! `run_command`: PowerShell in the agent's workspace. The chat loop only gets
//! here after the exact command was approved (by the user or by auto mode).

use std::{
    collections::VecDeque,
    fs,
    path::Path,
    process::{ExitStatus, Stdio},
    sync::{Arc, Mutex},
    time::Duration,
};

use tokio::{process::Child, task::JoinHandle};

use super::ToolOutcome;

/// How long output may still trickle in after the command itself has ended. A program it
/// left running keeps the pipes open; waiting for that one would never end.
const LAST_OUTPUT: Duration = Duration::from_millis(1500);

/// `Ran `Get-ChildItem``, for people.
pub fn title(command: &str) -> String {
    let short: String = command.chars().take(80).collect();
    format!("Ran `{short}`{}", if command.chars().count() > 80 { "…" } else { "" })
}

/// Runs a command to its end (or `timeout`) and returns everything it printed, up to about
/// 1 MB per stream; the chat loop shortens it for the model. A command that takes too long,
/// or whose reply is stopped, is ended together with every program it started.
pub async fn run(workspace: &Path, command: &str, timeout: Duration) -> ToolOutcome {
    let summary = title(command);
    let mut p = match Process::start(workspace, command, false) {
        Ok(p) => p,
        Err(e) => return ToolOutcome::err(summary, e),
    };
    match tokio::time::timeout(timeout, p.child.wait()).await {
        Ok(Ok(status)) => {
            let left_running = !p.last_output().await;
            p.group.release();
            let mut output = format!("Exit code: {}\n\n{}", code(status), p.output.text());
            if left_running {
                output.push_str("\n[A program this command started is still running in the background.]");
            }
            ToolOutcome { ok: status.success(), output, summary: format!("{summary} · exit {}", code(status)) }
        }
        Ok(Err(e)) => ToolOutcome::err(summary, format!("the command failed to run: {e}")),
        Err(_) => {
            p.kill();
            p.last_output().await;
            ToolOutcome::err(
                format!("{summary} · stopped after {} s", timeout.as_secs()),
                format!(
                    "timed out after {} seconds and was stopped, with everything it had started. If it needs longer, give \
                     it more `timeout_seconds` or start it with `background`: true. What it printed until then:\n\n{}",
                    timeout.as_secs(),
                    p.output.text()
                ),
            )
        }
    }
}

pub fn code(status: ExitStatus) -> i32 {
    status.code().unwrap_or(-1)
}

/// A running command: its process, the group it and its children belong to, and its output.
pub struct Process {
    pub child: Child,
    pub group: Group,
    pub output: Output,
    readers: Vec<JoinHandle<()>>,
}

impl Process {
    /// `tied`: the command ends with the engine (background jobs); otherwise programs it
    /// deliberately leaves running live on.
    pub fn start(workspace: &Path, command: &str, tied: bool) -> Result<Self, String> {
        let _ = fs::create_dir_all(workspace);

        #[cfg(windows)]
        let mut cmd = {
            let mut c = tokio::process::Command::new("powershell.exe");
            // UTF-8 output so non-English text survives.
            let script = format!("[Console]::OutputEncoding = [Text.Encoding]::UTF8; {command}");
            c.args(["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", &script]);
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            c.creation_flags(CREATE_NO_WINDOW);
            c
        };
        #[cfg(not(windows))]
        let mut cmd = {
            let mut c = tokio::process::Command::new("sh");
            c.args(["-c", command]);
            c.process_group(0);
            c
        };
        cmd.current_dir(workspace).stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true);

        let mut child = cmd.spawn().map_err(|e| format!("could not start the shell: {e}"))?;
        let group = Group::around(&child, tied);
        let (Some(stdout), Some(stderr)) = (child.stdout.take(), child.stderr.take()) else {
            return Err("could not read the command's output".into());
        };
        let output = Output::default();
        // Both pipes are drained as they fill, whatever happens: a full pipe would freeze the
        // command, and a command that prints without end can't use up the server's memory.
        let readers = vec![tokio::spawn(read(stdout, output.out.clone())), tokio::spawn(read(stderr, output.err.clone()))];
        Ok(Self { child, group, output, readers })
    }

    /// Ends the command and every program it started.
    pub fn kill(&mut self) {
        self.group.kill();
        let _ = self.child.start_kill();
    }

    /// Waits a moment for the last of the output; false if something still holds the pipes.
    pub async fn last_output(&mut self) -> bool {
        tokio::time::timeout(LAST_OUTPUT, futures_util::future::join_all(self.readers.iter_mut())).await.is_ok()
    }
}

/// What a command has printed so far. Readable while it is still running.
#[derive(Clone, Default)]
pub struct Output {
    out: Arc<Mutex<Captured>>,
    err: Arc<Mutex<Captured>>,
}

impl Output {
    pub fn text(&self) -> String {
        let mut text = self.out.lock().unwrap().text();
        let err = self.err.lock().unwrap().text();
        if !err.trim().is_empty() {
            text.push_str("\n[stderr]\n");
            text.push_str(&err);
        }
        let text = text.trim();
        if text.is_empty() { "(no output)".into() } else { text.to_owned() }
    }
}

/// The most kept of a stream's start and of its end (bytes each); the middle is dropped.
const KEEP: usize = 512 * 1024;

/// The start and the end of a stream: errors and results are usually at the end.
#[derive(Default)]
struct Captured {
    head: Vec<u8>,
    tail: VecDeque<u8>,
    dropped: usize,
}

impl Captured {
    fn push(&mut self, bytes: &[u8]) {
        let (first, rest) = bytes.split_at(bytes.len().min(KEEP - self.head.len()));
        self.head.extend_from_slice(first);
        self.tail.extend(rest);
        let extra = self.tail.len().saturating_sub(KEEP);
        self.tail.drain(..extra);
        self.dropped += extra;
    }

    fn text(&self) -> String {
        let tail: Vec<u8> = self.tail.iter().copied().collect();
        if self.dropped == 0 {
            return String::from_utf8_lossy(&[self.head.as_slice(), &tail].concat()).into_owned();
        }
        format!(
            "{}\n[… the command printed more than the limit: {} bytes in the middle were dropped …]\n{}",
            String::from_utf8_lossy(&self.head),
            self.dropped,
            String::from_utf8_lossy(&tail)
        )
    }
}

async fn read(mut pipe: impl tokio::io::AsyncRead + Unpin, into: Arc<Mutex<Captured>>) {
    use tokio::io::AsyncReadExt;
    let mut chunk = [0u8; 16 * 1024];
    while let Ok(n @ 1..) = pipe.read(&mut chunk).await {
        into.lock().unwrap().push(&chunk[..n]);
    }
}

/// The command's process and everything it starts, so stopping it leaves nothing behind.
/// Dropping it (a stopped reply) ends them too, unless it was released.
pub struct Group {
    #[cfg(windows)]
    job: Option<windows::Job>,
    #[cfg(not(windows))]
    pid: Option<u32>,
    released: bool,
}

impl Group {
    #[cfg(windows)]
    fn around(child: &Child, tied: bool) -> Self {
        Self { job: child.raw_handle().and_then(|h| windows::Job::around(h, tied)), released: false }
    }

    #[cfg(not(windows))]
    fn around(child: &Child, _tied: bool) -> Self {
        Self { pid: child.id(), released: false }
    }

    /// The command ended by itself: what it left running on purpose may stay.
    pub fn release(&mut self) {
        self.released = true;
    }

    pub fn kill(&mut self) {
        #[cfg(windows)]
        if let Some(job) = &self.job {
            job.terminate();
        }
        #[cfg(not(windows))]
        if let Some(pid) = self.pid {
            let _ = std::process::Command::new("kill").args(["-9", "--", &format!("-{pid}")]).status();
        }
        self.released = true;
    }
}

impl Drop for Group {
    fn drop(&mut self) {
        if !self.released {
            self.kill();
        }
    }
}

#[cfg(windows)]
mod windows {
    use std::os::windows::io::RawHandle;

    use windows_sys::Win32::{
        Foundation::{CloseHandle, HANDLE},
        System::JobObjects::{
            AssignProcessToJobObject, CreateJobObjectW, JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
            JobObjectExtendedLimitInformation, SetInformationJobObject, TerminateJobObject,
        },
    };

    /// A Windows job object: processes started inside it belong to it too.
    pub struct Job(HANDLE);

    // SAFETY: a job handle is just a kernel reference; Windows allows using it from any thread.
    unsafe impl Send for Job {}
    unsafe impl Sync for Job {}

    impl Job {
        /// A job holding this process. `tied`: Windows ends them all when the engine goes away.
        pub fn around(process: RawHandle, tied: bool) -> Option<Self> {
            // SAFETY: no name and default security; the result is checked before use.
            let handle = unsafe { CreateJobObjectW(std::ptr::null(), std::ptr::null()) };
            if handle.is_null() {
                return None;
            }
            let job = Self(handle);
            if tied {
                // SAFETY: the struct is plain data for which all zeros is valid, and Windows
                // reads exactly its size.
                unsafe {
                    let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
                    info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
                    SetInformationJobObject(
                        job.0,
                        JobObjectExtendedLimitInformation,
                        (&raw const info).cast(),
                        std::mem::size_of_val(&info) as u32,
                    );
                }
            }
            // SAFETY: both handles are open; the child is owned by the caller during the call.
            (unsafe { AssignProcessToJobObject(job.0, process as HANDLE) } != 0).then_some(job)
        }

        pub fn terminate(&self) {
            // SAFETY: the handle is open until this is dropped.
            unsafe { TerminateJobObject(self.0, 1) };
        }
    }

    impl Drop for Job {
        fn drop(&mut self) {
            // SAFETY: opened in `around`, closed once.
            unsafe { CloseHandle(self.0) };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp() -> std::path::PathBuf {
        let ws = std::env::temp_dir().join(format!("iris-sh-{}", uuid::Uuid::new_v4().simple()));
        std::fs::create_dir_all(&ws).unwrap();
        ws
    }

    #[tokio::test]
    async fn runs_in_the_workspace_and_reports_the_exit_code() {
        let ws = temp();
        std::fs::write(ws.join("marker.txt"), "x").unwrap();
        let listing = if cfg!(windows) { "Get-ChildItem -Name" } else { "ls" };
        let r = run(&ws, listing, Duration::from_secs(60)).await;
        assert!(r.ok, "{}", r.output);
        assert!(r.output.contains("marker.txt"), "{}", r.output);

        let fail = run(&ws, "exit 3", Duration::from_secs(60)).await;
        assert!(!fail.ok);
        assert!(fail.output.contains("Exit code: 3"), "{}", fail.output);
        let _ = std::fs::remove_dir_all(&ws);
    }

    /// A command that takes too long keeps what it printed, and the program it started ends with it.
    #[tokio::test]
    async fn a_timeout_keeps_the_output_and_stops_the_children() {
        let ws = temp();
        let slow = if cfg!(windows) {
            "Write-Output 'step one'; powershell -NoProfile -Command \"Start-Sleep 14; Set-Content late.txt x\"; Start-Sleep 60"
        } else {
            "echo step one; sh -c 'sleep 14; echo x > late.txt'; sleep 60"
        };
        let t = run(&ws, slow, Duration::from_secs(8)).await;
        assert!(!t.ok);
        assert!(t.output.contains("timed out") && t.output.contains("step one"), "{}", t.output);
        tokio::time::sleep(Duration::from_secs(11)).await;
        assert!(!ws.join("late.txt").exists(), "the child kept running");
        let _ = std::fs::remove_dir_all(&ws);
    }

    /// A program left running on purpose doesn't hold up the command that started it.
    #[tokio::test]
    async fn a_program_left_running_does_not_block() {
        let ws = temp();
        let leave = if cfg!(windows) {
            "Start-Process powershell -NoNewWindow -ArgumentList '-NoProfile','-Command','Start-Sleep 25'; 'started'"
        } else {
            "sleep 25 & echo started"
        };
        let begun = std::time::Instant::now();
        let r = run(&ws, leave, Duration::from_secs(60)).await;
        assert!(r.ok && r.output.contains("started"), "{}", r.output);
        assert!(begun.elapsed() < Duration::from_secs(20), "{:?}", begun.elapsed());
        let _ = std::fs::remove_dir_all(&ws);
    }

    /// A flood of output is read in bounded memory, and its end survives.
    #[tokio::test]
    async fn a_flood_of_output_keeps_its_start_and_end() {
        let ws = temp();
        // (3 MB in a few thousand big lines: quick even on a slow computer.)
        let flood = if cfg!(windows) {
            "'first'; 1..3000 | ForEach-Object { 'x' * 1000 }; 'last'"
        } else {
            "echo first; head -c 3000000 /dev/zero | tr '\\0' 'x'; echo last"
        };
        let big = run(&ws, flood, Duration::from_secs(120)).await;
        assert!(big.ok && big.output.contains("more than the limit"));
        assert!(big.output.contains("first") && big.output.trim_end().ends_with("last"));
        assert!(big.output.len() < 1_200_000, "{}", big.output.len());
        let _ = std::fs::remove_dir_all(&ws);
    }
}
