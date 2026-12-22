//! `update_plan`: a short to-do list the agent keeps for a job with several steps. The user
//! sees it as a checklist, and the chat loop uses it: a reply with a plan may take more
//! steps, and one that stops with steps still open is asked about them once.

use serde::Serialize;
use serde_json::Value;

use super::ToolOutcome;

const MAX_STEPS: usize = 20;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Progress {
    Todo,
    Doing,
    Done,
    /// Turned out not to be needed or possible.
    Skipped,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Step {
    pub step: String,
    pub status: Progress,
}

/// The plan in an `update_plan` call's arguments.
pub fn parse(arguments: &str) -> Result<Vec<Step>, String> {
    let args: Value = serde_json::from_str(arguments).map_err(|e| format!("arguments are not valid JSON: {e}"))?;
    let items = args["steps"].as_array().filter(|a| !a.is_empty()).ok_or("`steps` must list the plan's steps, all of them, every time")?;
    if items.len() > MAX_STEPS {
        return Err(format!("at most {MAX_STEPS} steps; combine small ones"));
    }
    items
        .iter()
        .map(|i| {
            let step = i["step"].as_str().unwrap_or_default().split_whitespace().collect::<Vec<_>>().join(" ");
            if step.is_empty() {
                return Err("every step needs a `step` text".into());
            }
            let status = match i["status"].as_str().unwrap_or("todo") {
                "todo" | "pending" => Progress::Todo,
                "doing" | "in_progress" => Progress::Doing,
                "done" | "completed" => Progress::Done,
                "skipped" | "cancelled" => Progress::Skipped,
                other => return Err(format!("unknown status `{other}`: use todo, doing, done or skipped")),
            };
            Ok(Step { step, status })
        })
        .collect()
}

/// Steps that are neither done nor given up.
pub fn open(plan: &[Step]) -> Vec<&str> {
    plan.iter().filter(|s| matches!(s.status, Progress::Todo | Progress::Doing)).map(|s| s.step.as_str()).collect()
}

pub fn run(arguments: &str) -> ToolOutcome {
    let plan = match parse(arguments) {
        Ok(p) => p,
        Err(e) => return ToolOutcome::err("Planning failed", e),
    };
    let open = open(&plan);
    let output = match open.first() {
        Some(next) => format!("Saved: {} of {} steps left. Go on with: {next}", open.len(), plan.len()),
        None => "Every step is done. Before you tell the user: if you made or changed something, make sure it really works (read \
                 the file, run it, open the page) unless you just did, and say plainly what you could not check."
            .into(),
    };
    ToolOutcome::ok(format!("Plan · {} of {} done", plan.len() - open.len(), plan.len()), output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_plan_is_read_and_its_open_steps_found() {
        let args = r#"{"steps":[{"step":"Look  around","status":"done"},{"step":"Build it","status":"doing"},{"step":"Check it"},{"step":"Extra","status":"skipped"}]}"#;
        let plan = parse(args).unwrap();
        assert_eq!(plan[0], Step { step: "Look around".into(), status: Progress::Done });
        assert_eq!(open(&plan), ["Build it", "Check it"]);
        let r = run(args);
        assert!(r.ok && r.summary == "Plan · 2 of 4 done" && r.output.contains("Go on with: Build it"), "{} {}", r.summary, r.output);
        let all = run(r#"{"steps":[{"step":"a","status":"done"}]}"#);
        assert!(all.output.contains("make sure it really works"));
        for bad in ["{}", "nonsense", r#"{"steps":[]}"#, r#"{"steps":[{"step":" "}]}"#, r#"{"steps":[{"step":"a","status":"maybe"}]}"#] {
            assert!(!run(bad).ok, "{bad}");
        }
    }
}
