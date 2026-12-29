//! What a step does, in plain words, for the person watching: "Checking the disks" rather than
//! the command. Agents are asked to say it themselves (`purpose`); when one doesn't, it is worked
//! out from the command here, so the apps never have only code to show.

use iris_providers::ToolCall;
use serde_json::Value;

const NOTHING_SPECIAL: &str = "Running a command";

/// The step as something going on right now ("Checking free disk space").
/// (What the user is asked to approve goes by [`super::describe`]: that has the command.)
pub fn doing(call: &ToolCall) -> String {
    let args: Value = serde_json::from_str(&call.arguments).unwrap_or(Value::Null);
    let s = |k: &str| args[k].as_str().unwrap_or_default().trim().to_owned();
    match call.name.as_str() {
        "run_command" => match s("purpose") {
            p if p.is_empty() => label(&s("command")),
            p => p.trim_end_matches('.').to_owned(),
        },
        "power" => match s("action").as_str() {
            "restart" => "Restarting the server".into(),
            "shutdown" => "Shutting the server down".into(),
            _ => "Cancelling the restart".into(),
        },
        "ask_user" => "Asking you something".into(),
        "browser_click" => "Clicking on the page".into(),
        "browser_type" => "Typing on the page".into(),
        "browser_login" => format!("Signing in with the {} account", s("account")),
        "install_app" => format!("Installing {}", s("id")),
        "uninstall_app" => format!("Removing {}", s("id")),
        "mail_send" => "Sending a mail".into(),
        "calendar_change" => "Changing the calendar".into(),
        "dismiss_agent" => format!("Saying goodbye to {}", s("agent")),
        "change_setting" => format!("Changing {} to “{}”", s("setting").replace('_', " "), s("value")),
        "code_apply" => "Testing the change".into(),
        "code_install" => "Building and installing the new version".into(),
        n if n.starts_with(super::MCP_PREFIX) => format!("Using {}", super::describe(call)),
        _ => super::describe(call),
    }
}

/// A command's arguments with a `purpose`, worked out if the agent left it out. Everything else
/// stays exactly as it was. Old calls sent back to the model go through this too: an agent does
/// as it sees itself having done, and would keep leaving it out.
pub fn with_purpose(name: &str, arguments: String) -> String {
    if name != "run_command" {
        return arguments;
    }
    let Ok(Value::Object(args)) = serde_json::from_str::<Value>(&arguments) else { return arguments };
    let Some(command) = args.get("command").and_then(Value::as_str) else { return arguments };
    if args.contains_key("purpose") {
        return arguments;
    }
    let start = arguments.find('{').map_or(0, |i| i + 1);
    format!("{{\"purpose\":{},{}", Value::from(label(command)), &arguments[start..])
}

/// Words a command starts with, and what that means. What changes something comes before what
/// only looks, and the worst comes first: that is what the line must not leave out.
/// ("with a name|without one".)
const MEANINGS: &[(&[&str], &str)] = &[
    (&["format-volume", "clear-disk", "diskpart", "initialize-disk"], "Erasing a disk"),
    (&["stop-computer", "restart-computer", "shutdown", "shutdown.exe"], "Restarting or shutting down the server"),
    (&["remove-item", "rm", "del", "erase", "rmdir", "rd", "ri"], "Deleting {}|Deleting files"),
    (&["clear-content"], "Emptying {}|Emptying a file"),
    (&["stop-process", "taskkill", "taskkill.exe", "kill", "spps"], "Stopping a program"),
    (&["uninstall-package", "remove-appxpackage", "uninstall-module"], "Removing a program"),
    (&["stop-service", "start-service", "restart-service", "set-service", "new-service"], "Starting or stopping a service"),
    (&["register-scheduledtask", "set-scheduledtask", "unregister-scheduledtask", "new-scheduledtask"], "Changing a scheduled task"),
    (
        &["start-scheduledtask", "stop-scheduledtask", "enable-scheduledtask", "disable-scheduledtask"],
        "Starting or stopping a scheduled task",
    ),
    (&["new-netfirewallrule", "set-netfirewallrule", "remove-netfirewallrule", "set-netfirewallprofile"], "Changing the firewall"),
    (&["set-mppreference", "add-mppreference", "remove-mppreference"], "Changing the antivirus settings"),
    (&["set-itemproperty", "new-itemproperty", "remove-itemproperty", "setx", "sp"], "Changing a Windows setting"),
    (&["start-mpscan"], "Scanning for viruses"),
    (&["update-mpsignature"], "Updating the antivirus"),
    (&["install-module", "install-package", "add-appxpackage", "msiexec", "msiexec.exe"], "Installing a program"),
    (&["expand-archive"], "Unpacking {}|Unpacking files"),
    (&["compress-archive"], "Packing files into an archive"),
    (&["tar", "tar.exe"], "Packing or unpacking files"),
    (&["move-item", "move", "mv", "mi"], "Moving {}|Moving files"),
    (&["rename-item", "ren", "rni"], "Renaming {}|Renaming files"),
    (&["copy-item", "copy", "cp", "cpi", "robocopy", "xcopy"], "Copying {}|Copying files"),
    (&["set-content", "add-content", "out-file", "sc", "ac", "tee-object"], "Writing {}|Writing a file"),
    (&["new-item", "mkdir", "md", "ni"], "Creating {}|Creating a folder"),
    (&["start-process", "start", "saps"], "Starting a program"),
    (&["get-winevent", "get-eventlog", "wevtutil"], "Checking the Windows event log"),
    (&["get-mpcomputerstatus", "get-mpthreat", "get-mpthreatdetection", "get-mppreference"], "Checking the antivirus"),
    (&["get-hotfix", "get-windowsupdatelog", "get-windowsupdate"], "Checking Windows updates"),
    (
        &["get-psdrive", "get-volume", "get-physicaldisk", "get-disk", "get-partition", "get-storagereliabilitycounter", "chkdsk"],
        "Checking the disks",
    ),
    (&["resolve-dnsname", "nslookup"], "Looking up a web address"),
    (&["test-connection", "test-netconnection", "ping", "tracert", "tnc"], "Testing the connection"),
    (
        &["get-nettcpconnection", "get-netudpendpoint", "netstat", "get-netadapter", "get-netipaddress", "get-netipconfiguration", "ipconfig", "arp", "get-netneighbor"],
        "Checking the network",
    ),
    (&["get-netfirewallrule", "get-netfirewallprofile"], "Checking the firewall"),
    (&["get-scheduledtask", "get-scheduledtaskinfo"], "Checking the scheduled tasks"),
    (&["get-service"], "Checking the services"),
    (&["get-process", "tasklist", "gps", "ps"], "Checking the running programs"),
    (
        &["get-counter", "get-ciminstance", "get-wmiobject", "gcim", "gwmi", "wmic", "get-computerinfo", "systeminfo"],
        "Checking how the server is doing",
    ),
    (&["get-localuser", "get-localgroupmember", "whoami", "quser"], "Checking the user accounts"),
    (&["get-acl", "icacls"], "Checking who has access"),
    (&["get-authenticodesignature", "get-filehash", "certutil"], "Verifying {}|Verifying a file"),
    (&["select-string", "findstr", "sls", "rg", "grep"], "Searching in {}|Searching in files"),
    (&["get-content", "gc", "cat", "type", "import-csv"], "Reading {}|Reading a file"),
    (&["get-itemproperty", "gp", "get-package", "get-appxpackage"], "Checking what is installed"),
    (&["get-childitem", "gci", "ls", "dir", "tree"], "Looking through {}|Looking through files"),
    (&["get-item", "gi", "test-path", "resolve-path"], "Looking for {}|Looking for a file"),
    (&["get-command", "where.exe", "get-module"], "Checking which tools are there"),
    (&["get-date", "get-timezone"], "Checking the date and time"),
    (&["start-sleep", "sleep", "timeout"], "Waiting a moment"),
];
/// The first of those that only look.
const FIRST_LOOK: &str = "get-winevent";
/// How many at the top matter more than any program that is run.
const WORST: usize = 4;

/// What a PowerShell command does, in a few words.
pub fn label(command: &str) -> String {
    let lines = statements(command);
    let looks = MEANINGS.iter().position(|(words, _)| words[0] == FIRST_LOOK).unwrap_or(0);
    // Programs that do different things depending on what follows them.
    let programs: Vec<(bool, String)> = lines.iter().filter_map(|(head, rest)| by_what_follows(head, rest)).collect();
    let program = |changes: bool| programs.iter().find(|p| p.0 == changes).map(|p| p.1.clone());
    find(&MEANINGS[..WORST], &lines)
        .or_else(|| program(true))
        .or_else(|| find(&MEANINGS[WORST..looks], &lines))
        .or_else(|| program(false))
        .or_else(|| find(&MEANINGS[looks..], &lines))
        .unwrap_or_else(|| NOTHING_SPECIAL.into())
}

fn find(meanings: &[(&[&str], &str)], lines: &[(String, String)]) -> Option<String> {
    meanings.iter().find_map(|(words, text)| {
        let (_, rest) = lines.iter().find(|(head, _)| words.contains(&head.as_str()))?;
        Some(match (text.split_once('|'), file_in(rest)) {
            (Some((with, _)), Some(name)) => with.replace("{}", &name),
            (Some((_, without)), None) => without.to_owned(),
            (None, _) => (*text).to_owned(),
        })
    })
}

/// Programs whose first words say what they do. True: it changes (or runs) something.
fn by_what_follows(head: &str, rest: &str) -> Option<(bool, String)> {
    let low = rest.to_lowercase();
    let words: Vec<&str> = low.split_whitespace().collect();
    let has = |w: &[&str]| w.iter().any(|w| words.contains(w));
    let first = words.iter().find(|w| !w.starts_with('-')).copied().unwrap_or_default();
    let yes = |text: &str| Some((true, text.to_owned()));
    let no = |text: &str| Some((false, text.to_owned()));
    match head.trim_end_matches(".exe").trim_end_matches(".cmd") {
        "winget" | "choco" | "scoop" => match first {
            "install" => yes("Installing an app"),
            "upgrade" | "update" if has(&["--all", "--id"]) => yes("Updating apps"),
            "uninstall" => yes("Removing an app"),
            "source" => yes("Refreshing the app catalog"),
            "upgrade" | "update" => no("Checking for app updates"),
            _ => no("Checking the installed apps"),
        },
        "npm" | "pnpm" | "yarn" | "bun" => match first {
            "install" | "i" | "ci" | "add" => yes("Installing packages"),
            "ls" | "list" | "view" | "outdated" | "" => no("Checking the packages"),
            _ if low.contains("test") => yes("Running the tests"),
            _ if low.contains("build") => yes("Building the project"),
            _ => yes("Running a project script"),
        },
        "pip" | "pip3" if first == "install" => yes("Installing packages"),
        "cargo" | "dotnet" | "go" | "gradle" | "gradlew" if first == "test" => yes("Running the tests"),
        "cargo" | "dotnet" | "go" | "gradle" | "gradlew" => yes("Building the project"),
        "git" => match first {
            "clone" | "pull" | "fetch" => yes("Getting the latest code"),
            "commit" | "add" | "stash" | "tag" => yes("Saving the code changes"),
            "push" => yes("Sending the code to its repository"),
            "reset" | "checkout" | "restore" | "clean" | "switch" | "merge" | "rebase" => yes("Changing the project's code version"),
            _ => no("Checking the code changes"),
        },
        "schtasks" if has(&["/create", "/delete", "/change", "/run", "/end"]) => yes("Changing a scheduled task"),
        "schtasks" => no("Checking the scheduled tasks"),
        "reg" if matches!(first, "add" | "delete" | "import") => yes("Changing a Windows setting"),
        "reg" => no("Checking a Windows setting"),
        // (`sc` alone is PowerShell's Set-Content.)
        "sc" if head == "sc.exe" && matches!(first, "stop" | "start" | "config" | "create" | "delete") => yes("Changing a service"),
        "sc" if head == "sc.exe" => no("Checking the services"),
        "net" if matches!(first, "stop" | "start") => yes("Starting or stopping a service"),
        "netsh" if has(&["set", "add", "delete"]) => yes("Changing the network settings"),
        "netsh" => no("Checking the network"),
        "invoke-webrequest" | "invoke-restmethod" | "iwr" | "irm" | "curl" | "wget" | "start-bitstransfer" => {
            let saves = has(&["-outfile", "-o", "--output", "-destination"]) && !low.contains("nul");
            let sends = has(&["post", "put", "patch", "delete", "-d", "--data"]);
            let site = host_in(rest);
            let to = |with: &str, without: &str| site.as_ref().map_or(without.to_owned(), |h| format!("{with} {h}"));
            Some(if saves {
                (true, to("Downloading from", "Downloading a file"))
            } else if sends {
                (true, to("Sending a request to", "Sending a web request"))
            } else {
                (false, to("Checking", "Checking a web page"))
            })
        }
        "node" | "python" | "python3" | "py" => Some((true, file_in(rest).map_or("Running a small script".into(), |f| format!("Running {f}")))),
        "powershell" | "pwsh" | "cmd" | "bash" => file_in(rest).map(|f| (true, format!("Running {f}"))),
        _ if [".ps1", ".bat", ".cmd", ".py", ".js", ".mjs"].iter().any(|e| head.ends_with(e)) => {
            Some((true, format!("Running {}", short(head.rsplit(['\\', '/']).next().unwrap_or(head)))))
        }
        _ => None,
    }
}

/// Each statement's first word (lowercase) and what follows it. Longer texts in quotes are
/// left out: words inside them aren't commands.
fn statements(command: &str) -> Vec<(String, String)> {
    const BREAKS: &str = ";|(){}&=\r";
    let mut plain = String::with_capacity(command.len());
    let mut chars = command.chars().peekable();
    while let Some(c) = chars.next() {
        match c {
            '\'' | '"' => {
                // @' … '@ runs to its own end mark, over any quotes inside.
                let here = plain.ends_with('@');
                let mut text = String::new();
                while let Some(q) = chars.next() {
                    if q == '`' && c == '"' {
                        chars.next();
                    } else if q == c && (!here || (text.ends_with('\n') && chars.peek() == Some(&'@'))) {
                        break;
                    } else {
                        text.push(q);
                    }
                }
                // (A web address goes without what comes after its page.)
                let name = if text.contains("://") { text.split(['?', '&']).next().unwrap_or_default() } else { &text };
                if !here && name.len() <= 200 && !name.contains(|x: char| x.is_whitespace() || BREAKS.contains(x)) {
                    plain.push_str(name);
                } else {
                    plain.push('…');
                }
            }
            '#' if plain.is_empty() || plain.ends_with(['\n', ' ']) => while chars.next_if(|n| *n != '\n').is_some() {},
            _ if BREAKS.contains(c) => plain.push('\n'),
            _ => plain.push(c),
        }
    }
    plain
        .lines()
        .filter_map(|l| {
            let l = l.trim().trim_start_matches(". ");
            let (head, rest) = l.split_once(char::is_whitespace).unwrap_or((l, ""));
            (!head.is_empty()).then(|| (head.to_lowercase(), rest.trim().to_owned()))
        })
        .collect()
}

/// The first file or folder named in there, without the way to it.
fn file_in(rest: &str) -> Option<String> {
    let word = rest.split([' ', ',', '\t']).find(|w| {
        !w.starts_with('-')
            && w.contains(['\\', '/', '.'])
            && w.contains(char::is_alphabetic)
            && !w.contains(['*', '$', '%', '…'])
            && !w.contains("://")
    })?;
    let name = word.trim_end_matches(['\\', '/']).rsplit(['\\', '/']).next()?;
    (name.len() > 2 && name.contains(char::is_alphabetic) && !name.ends_with(':')).then(|| short(name))
}

fn host_in(rest: &str) -> Option<String> {
    let url = rest.split_whitespace().find(|w| w.contains("://"))?;
    // (Never what stands before an @: that can be a password.)
    let host = url.split("://").nth(1)?.split(['/', '?', '#']).next()?.rsplit('@').next()?.trim_start_matches("www.");
    if ["127.0.0.1", "localhost", "[::1]"].iter().any(|own| host.starts_with(own)) {
        return Some("this server".into());
    }
    (!host.is_empty() && !host.contains('$')).then(|| short(host))
}

fn short(name: &str) -> String {
    if name.chars().count() <= 40 { name.to_owned() } else { format!("{}…", name.chars().take(39).collect::<String>()) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn commands_read_as_plain_words() {
        for (command, words) in [
            (
                r"Get-ChildItem 'C:\iris' -Directory -Force | ForEach-Object { $s=(Get-ChildItem $_ -Recurse | Measure-Object Length -Sum) }",
                "Looking through iris",
            ),
            ("Get-PSDrive C | Format-Table", "Checking the disks"),
            ("$p = Get-Process | Sort-Object CPU; $p", "Checking the running programs"),
            ("Get-WinEvent -LogName System -MaxEvents 5", "Checking the Windows event log"),
            ("winget upgrade", "Checking for app updates"),
            ("winget install --id Mozilla.Firefox", "Installing an app"),
            ("curl.exe -sI 'https://www.example.com/a?b=1&c=2'", "Checking example.com"),
            ("Invoke-WebRequest https://example.com/x.zip -OutFile x.zip", "Downloading from example.com"),
            ("curl.exe https://me:pass@example.com/", "Checking example.com"),
            ("irm http://127.0.0.1:8080/health", "Checking this server"),
            (r"Copy-Item a\b C:\c", "Copying files"),
            (r#"Get-Content "logs\app.log" -Tail 20"#, "Reading app.log"),
            (r".\build.ps1 -Fast", "Running build.ps1"),
            ("node tools/check.mjs", "Running check.mjs"),
            ("cd site; npm run build", "Building the project"),
            ("git status --short", "Checking the code changes"),
            ("$x = 1; $x + 1", "Running a command"),
            ("", "Running a command"),
        ] {
            assert_eq!(label(command), words, "{command}");
        }
        assert_eq!(MEANINGS.iter().filter(|(words, _)| words[0] == FIRST_LOOK).count(), 1);
    }

    #[test]
    fn what_does_damage_is_never_left_out() {
        for (command, words) in [
            (r"Get-ChildItem C:\temp | Where-Object Length -gt 5 | Remove-Item -Recurse", "Deleting files"),
            (r"Get-Content a.txt; Remove-Item C:\data\old.txt", "Deleting old.txt"),
            (r"npm run build; rm -r dist\old", "Deleting old"),
            ("Get-Service x; Restart-Computer -Force", "Restarting or shutting down the server"),
            ("Get-Process notes | Stop-Process", "Stopping a program"),
            ("git status; git push", "Sending the code to its repository"),
        ] {
            assert_eq!(label(command), words, "{command}");
        }
        // Words in a text being written aren't commands.
        assert_eq!(label("Set-Content note.txt 'first; Remove-Item everything'"), "Writing note.txt");
        assert_eq!(label("@'\nRemove-Item 'x'\nshutdown\n'@ | Set-Content a.ps1"), "Writing a.ps1");
        // Odd ones don't panic.
        for odd in ["'", "\"`", "@'", "|||", "& {", "Remove-Item 'ό\\έ'", "=", "#"] {
            label(odd);
        }
    }

    #[test]
    fn a_missing_purpose_is_added_and_nothing_else_changes() {
        let bare = r#"{"command": "Get-PSDrive C", "timeout_seconds": 30}"#;
        let full = with_purpose("run_command", bare.into());
        assert_eq!(full, r#"{"purpose":"Checking the disks","command": "Get-PSDrive C", "timeout_seconds": 30}"#);
        assert!(serde_json::from_str::<Value>(&full).is_ok());
        assert_eq!(with_purpose("run_command", full.clone()), full);
        for same in ["{}", "", "{broken", "[]", r#"{"command":5}"#] {
            assert_eq!(with_purpose("run_command", same.into()), same);
        }
        assert_eq!(with_purpose("read_file", r#"{"command":"x"}"#.into()), r#"{"command":"x"}"#);
        let call = |name: &str, args: &str| ToolCall { id: "1".into(), name: name.into(), arguments: args.into() };
        assert_eq!(doing(&call("run_command", bare)), "Checking the disks");
        assert_eq!(doing(&call("run_command", r#"{"command":"x","purpose":"Checking free space."}"#)), "Checking free space");
        assert_eq!(doing(&call("web_search", r#"{"query":"rust"}"#)), "Searching the web for “rust”");
    }
}
