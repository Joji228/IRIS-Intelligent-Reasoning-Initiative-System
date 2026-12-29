//! Quiet hours: when the phone and the browser hold their notifications back.
//!
//! The server keeps the hours and says when they begin and end; every app holds back its own
//! notifications and shows them together afterwards, because only the app knows what the user
//! has already seen. Two things come through: an approval (work is standing still until the
//! user decides; can be switched off) and the morning brief (the user chose its time).

use std::sync::atomic::{AtomicU8, Ordering};

use chrono::{DateTime, Days, Local, NaiveDate, NaiveTime, TimeZone};
use serde::{Deserialize, Serialize};

use crate::{api::AppState, config, events::Event};

/// `[quiet]` in iris.toml.
#[derive(Debug, Clone, PartialEq, Deserialize, Serialize)]
#[serde(default)]
pub struct QuietConfig {
    pub on: bool,
    /// "22:00", in the server's local time.
    pub from: String,
    pub to: String,
    /// Approvals come through all the same.
    pub approvals: bool,
}

impl Default for QuietConfig {
    fn default() -> Self {
        Self { on: false, from: "22:00".into(), to: "08:00".into(), approvals: true }
    }
}

/// What the apps need to know.
#[derive(Debug, Clone, PartialEq, Serialize)]
pub struct Quiet {
    #[serde(flatten)]
    pub config: QuietConfig,
    pub active: bool,
    /// When the current quiet hours end (ms), while they are on.
    pub until: Option<i64>,
    /// The server's clock, minutes from UTC: the hours are the server's, not the phone's.
    pub offset: i32,
}

pub fn parse_time(t: &str) -> Result<NaiveTime, String> {
    NaiveTime::parse_from_str(t.trim(), "%H:%M").map_err(|_| format!("“{t}” isn't a time like 08:00"))
}

/// That time on that day, also when the clocks jump over it (then an hour later) or show it
/// twice (then the first).
pub fn at(date: NaiveDate, time: NaiveTime) -> Option<DateTime<Local>> {
    let t = date.and_time(time);
    Local.from_local_datetime(&t).earliest().or_else(|| Local.from_local_datetime(&(t + chrono::Duration::hours(1))).earliest())
}

/// When the quiet hours `now` falls into end; `None` outside them.
fn ends(c: &QuietConfig, now: DateTime<Local>) -> Option<DateTime<Local>> {
    let (from, to) = (parse_time(&c.from).ok()?, parse_time(&c.to).ok()?);
    if !c.on || from == to {
        return None;
    }
    // Begun today or, for hours over midnight, yesterday.
    let today = now.date_naive();
    [today - Days::new(1), today].into_iter().find_map(|day| {
        let end = at(if from < to { day } else { day + Days::new(1) }, to)?;
        (at(day, from)? <= now && now < end).then_some(end)
    })
}

pub fn state(st: &AppState) -> Quiet {
    let config = st.quiet.read().unwrap().clone();
    let now = Local::now();
    let until = ends(&config, now).map(|t| t.timestamp_millis());
    Quiet { active: until.is_some(), until, offset: now.offset().local_minus_utc() / 60, config }
}

pub fn set(st: &AppState, mut c: QuietConfig) -> Result<Quiet, String> {
    let (from, to) = (parse_time(&c.from)?, parse_time(&c.to)?);
    if from == to {
        return Err("quiet hours need an end that differs from their start".into());
    }
    (c.from, c.to) = (from.format("%H:%M").to_string(), to.format("%H:%M").to_string());
    config::set_quiet(&st.data_dir, &c).map_err(|e| format!("{e:#}"))?;
    *st.quiet.write().unwrap() = c;
    let now = state(st);
    WAS.store(now.active as u8, Ordering::Relaxed);
    st.emit(Event::QuietChanged { quiet: now.clone() });
    Ok(now)
}

/// Whether it was quiet when the apps were last told; 2: not looked yet.
static WAS: AtomicU8 = AtomicU8::new(2);

/// Tells the apps when quiet hours begin or end (called by the scheduler, every 20 s).
pub fn tick(st: &AppState) {
    let quiet = state(st);
    if WAS.swap(quiet.active as u8, Ordering::Relaxed) != quiet.active as u8 {
        st.emit(Event::QuietChanged { quiet });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hours(from: &str, to: &str) -> QuietConfig {
        QuietConfig { on: true, from: from.into(), to: to.into(), approvals: true }
    }

    #[test]
    fn hours_over_midnight_and_within_a_day() {
        let now = |d: u32, h: u32, m: u32| Local.with_ymd_and_hms(2026, 11, d, h, m, 0).unwrap();
        let end = |c: &QuietConfig, t| ends(c, t).map(|e| e.format("%d %H:%M").to_string());
        let night = hours("22:00", "08:00");
        assert_eq!(end(&night, now(2, 21, 59)), None);
        assert_eq!(end(&night, now(2, 22, 0)).as_deref(), Some("03 08:00"));
        assert_eq!(end(&night, now(3, 7, 59)).as_deref(), Some("03 08:00"));
        assert_eq!(end(&night, now(3, 8, 0)), None);
        let nap = hours("13:00", "15:00");
        assert_eq!(end(&nap, now(2, 14, 0)).as_deref(), Some("02 15:00"));
        assert_eq!(end(&nap, now(2, 15, 0)), None);
        assert_eq!(end(&QuietConfig { on: false, ..night }, now(2, 23, 0)), None);
        assert_eq!(end(&hours("9", "x"), now(2, 23, 0)), None);
    }

    #[test]
    fn every_night_of_the_year_ends_once() {
        // The nights the clocks change too: at noon it is never quiet, at midnight always.
        let c = hours("22:00", "02:30");
        for i in 0..366 {
            let day = NaiveDate::from_ymd_opt(2026, 1, 1).unwrap() + Days::new(i);
            let midnight = at(day, NaiveTime::from_hms_opt(0, 0, 0).unwrap()).unwrap();
            let end = ends(&c, midnight).unwrap_or_else(|| panic!("{day} isn't quiet at midnight"));
            assert_eq!(end.date_naive(), day);
            assert!(ends(&c, end).is_none(), "{day}");
            assert!(ends(&c, at(day, NaiveTime::from_hms_opt(12, 0, 0).unwrap()).unwrap()).is_none());
        }
    }

    #[tokio::test]
    async fn saved_checked_and_told() {
        let st = crate::compact::tests::state();
        config::load(&st.data_dir).unwrap(); // writes the first iris.toml
        let mut events = st.events.subscribe();
        assert!(!state(&st).config.on);
        assert!(set(&st, hours("22:00", "22:00")).is_err());
        assert!(set(&st, hours("late", "08:00")).is_err());
        let q = set(&st, hours("7:05", "8:00")).unwrap();
        assert_eq!((q.config.from.as_str(), q.config.to.as_str()), ("07:05", "08:00"));
        assert!(matches!(events.try_recv(), Ok(Event::QuietChanged { .. })));
        assert_eq!(config::load(&st.data_dir).unwrap().quiet, q.config);
        let _ = std::fs::remove_dir_all(&*st.data_dir);
    }
}
