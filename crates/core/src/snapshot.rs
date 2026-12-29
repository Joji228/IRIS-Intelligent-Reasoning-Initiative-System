//! Copies of the whole database for backups, and putting one back.
//!
//! SQLite's own backup API copies page by page, so the copy is exact (a `VACUUM` could
//! renumber rows, and the message search goes by row number) and safe while the engine works.

use std::path::Path;

use rusqlite::{Connection, OpenFlags, backup::{Backup, StepResult}, params};

use crate::store::{Result, SCHEMA, Store};

/// What a copy holds, for showing it to the user.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Contents {
    pub agents: i64,
    pub messages: i64,
}

/// Whether opening this database will change its structure (it comes from an older version).
pub fn needs_upgrade(path: &Path) -> bool {
    path.exists() && schema_of(path).is_ok_and(|v| v > 0 && v < SCHEMA)
}

pub fn schema_of(path: &Path) -> Result<i64> {
    Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_WRITE)?.query_row("PRAGMA user_version", [], |r| r.get(0))
}

fn copy_pages(from: &Connection, to: &mut Connection) -> Result<()> {
    let backup = Backup::new(from, to)?;
    // All in one step: a copy in pieces starts over whenever a message is saved meanwhile.
    for _ in 0..200 {
        match backup.step(-1)? {
            StepResult::Done => return Ok(()),
            _ => std::thread::sleep(std::time::Duration::from_millis(50)),
        }
    }
    Err(rusqlite::Error::SqliteFailure(rusqlite::ffi::Error::new(rusqlite::ffi::SQLITE_BUSY), Some("the database stayed busy".into())))
}

/// Copies the database at `live` into a new file, through a connection of its own so nothing
/// waits for it. Devices' access is left out: whoever finds a backup can't sign in with it.
pub fn copy(live: &Path, dest: &Path) -> Result<Contents> {
    let from = Connection::open_with_flags(live, OpenFlags::SQLITE_OPEN_READ_WRITE)?;
    from.pragma_update(None, "busy_timeout", 5000)?;
    let mut to = Connection::open(dest)?;
    copy_pages(&from, &mut to)?;
    drop(from);
    to.query_row("PRAGMA journal_mode = DELETE", [], |_| Ok(()))?;
    to.pragma_update(None, "secure_delete", "ON")?;
    to.execute("DELETE FROM devices", [])?;
    check(&to)?;
    let count = |table: &str| to.query_row(&format!("SELECT COUNT(*) FROM {table}"), [], |r| r.get(0));
    Ok(Contents { agents: count("agents")?, messages: count("messages")? })
}

/// Fails if SQLite finds anything wrong in the file.
fn check(conn: &Connection) -> Result<()> {
    let found: String = conn.query_row("PRAGMA integrity_check(1)", [], |r| r.get(0))?;
    if found == "ok" {
        return Ok(());
    }
    Err(rusqlite::Error::SqliteFailure(rusqlite::ffi::Error::new(rusqlite::ffi::SQLITE_CORRUPT), Some(found)))
}

/// Gets a backup's database ready to take over from the live one: brought up to this
/// version, checked, with what must not go back in time taken from the live one.
pub fn prepare(staged: &Path, live: &Path) -> Result<()> {
    let store = Store::open(staged)?;
    store.with(|c| {
        check(c)?;
        c.execute("ATTACH DATABASE ?1 AS live", params![live.to_string_lossy()])?;
        // Devices as they are now: nobody is locked out, and a removed one stays removed.
        // Usage too, or a restore would give the token limits a fresh start.
        let done = c.execute_batch(
            "BEGIN;
             DELETE FROM main.devices; INSERT INTO main.devices SELECT * FROM live.devices;
             DELETE FROM main.usage; INSERT INTO main.usage SELECT * FROM live.usage;
             -- What was under way back then is not picked up again.
             UPDATE main.messages SET status = 'cancelled' WHERE status = 'streaming';
             DELETE FROM main.engine_state WHERE key IN ('queues', 'followups');
             UPDATE main.problems SET resolved_at = created_at WHERE resolved_at IS NULL;
             COMMIT;",
        );
        let _ = c.execute_batch("DETACH DATABASE live");
        done?;
        // One file, nothing left in a -wal next to it.
        c.query_row("PRAGMA journal_mode = DELETE", [], |_| Ok(()))
    })
}

impl Store {
    /// Replaces everything in this database with what a (prepared) file holds, in one step.
    pub fn replace_with(&self, staged: &Path) -> Result<()> {
        let from = Connection::open_with_flags(staged, OpenFlags::SQLITE_OPEN_READ_ONLY)?;
        let mut conn = self.conn.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        copy_pages(&from, &mut conn)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{MessageRole, MessageStatus};

    #[test]
    fn a_copy_goes_back_and_keeps_what_must_not_go_back() {
        let dir = std::env::temp_dir().join(format!("iris-snap-{}", uuid::Uuid::new_v4().simple()));
        std::fs::create_dir_all(&dir).unwrap();
        let (live, copied) = (dir.join("live.db"), dir.join("copy.db"));
        let s = Store::open(&live).unwrap();
        let agent = s.create_agent(serde_json::from_str(r#"{"name":"Bee"}"#).unwrap()).unwrap();
        let chat = s.chat_thread(&agent.id, "Bee").unwrap().id;
        let gone = s.insert_message(&chat, MessageRole::User, "filler", MessageStatus::Complete, None).unwrap();
        s.insert_message(&chat, MessageRole::User, "καλημέρα kangaroo", MessageStatus::Complete, None).unwrap();
        s.insert_message(&chat, MessageRole::Assistant, "", MessageStatus::Streaming, None).unwrap();
        s.delete_message(&gone.id).unwrap(); // a gap in the row numbers
        s.create_device("old phone", "hash1").unwrap();

        let found = copy(&live, &copied).unwrap();
        assert_eq!(found, Contents { agents: 1, messages: 2 });
        assert_eq!(schema_of(&copied).unwrap(), SCHEMA);
        assert!(!String::from_utf8_lossy(&std::fs::read(&copied).unwrap()).contains("hash1"), "no trace of the devices");

        // Life goes on: a device goes, another comes, tokens are used, the agent is deleted.
        let old = s.list_devices().unwrap()[0].id.clone();
        s.delete_device(&old).unwrap();
        s.create_device("new phone", "hash2").unwrap();
        s.add_usage(77).unwrap();
        s.delete_agent(&agent.id).unwrap();
        assert!(s.search_messages("kangaroo", None, 5).unwrap().is_empty());

        prepare(&copied, &live).unwrap();
        s.replace_with(&copied).unwrap();
        assert_eq!(s.get_agent(&agent.id).unwrap().unwrap().name, "Bee");
        assert_eq!(s.search_messages("kangaroo", None, 5).unwrap().len(), 1, "search still finds the right message");
        assert_eq!(s.list_devices().unwrap().iter().map(|d| d.name.clone()).collect::<Vec<_>>(), ["new phone"]);
        assert_eq!(s.tokens_used_since(0).unwrap(), 77);
        assert!(s.interrupted_messages().unwrap().is_empty());
        // And it is a normal, writable database afterwards.
        s.insert_message(&chat, MessageRole::User, "after zebra", MessageStatus::Complete, None).unwrap();
        assert_eq!(s.search_messages("zebra", None, 5).unwrap().len(), 1);
        drop(s);
        assert_eq!(Store::open(&live).unwrap().list_agents().unwrap().len(), 1, "it is on disk");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn a_damaged_file_is_refused() {
        let dir = std::env::temp_dir().join(format!("iris-snap-{}", uuid::Uuid::new_v4().simple()));
        std::fs::create_dir_all(&dir).unwrap();
        let (live, bad) = (dir.join("live.db"), dir.join("bad.db"));
        Store::open(&live).unwrap();
        std::fs::write(&bad, b"this is not a database, whatever its name says").unwrap();
        assert!(prepare(&bad, &live).is_err());
        assert!(copy(&bad, &dir.join("x.db")).is_err());
        assert!(!needs_upgrade(&live) && !needs_upgrade(&dir.join("missing.db")));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
