//! SQLCipher-encrypted storage: device keys, paired devices, settings and the event log.

use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{Connection, OptionalExtension, params};
use zeroize::Zeroizing;

use crate::{CoreError, DeviceKind, PeerRecord, generate_identity};

const SCHEMA: &str = "
CREATE TABLE settings (key TEXT PRIMARY KEY, value BLOB NOT NULL) WITHOUT ROWID;
CREATE TABLE peers (
    device_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    kind INTEGER NOT NULL,
    model TEXT NOT NULL,
    sign_public_key BLOB NOT NULL,
    kx_public_key BLOB NOT NULL,
    endpoints TEXT NOT NULL,
    paired_at_ms INTEGER NOT NULL,
    wake_macs BLOB NOT NULL DEFAULT x'',
    introduced TEXT NOT NULL DEFAULT '',
    wake_secret BLOB NOT NULL DEFAULT x''
) WITHOUT ROWID;
CREATE TABLE events (
    id INTEGER PRIMARY KEY,
    at_ms INTEGER NOT NULL,
    kind TEXT NOT NULL,
    device_id TEXT NOT NULL,
    device_name TEXT NOT NULL,
    detail TEXT NOT NULL
);
CREATE INDEX events_by_time ON events (at_ms);
PRAGMA user_version = 4;
";
const VERSION_1_TO_2: &str = "
ALTER TABLE peers ADD COLUMN wake_macs BLOB NOT NULL DEFAULT x'';
PRAGMA user_version = 2;
";
const VERSION_2_TO_3: &str = "
ALTER TABLE peers ADD COLUMN introduced TEXT NOT NULL DEFAULT '';
PRAGMA user_version = 3;
";
const VERSION_3_TO_4: &str = "
ALTER TABLE peers ADD COLUMN wake_secret BLOB NOT NULL DEFAULT x'';
PRAGMA user_version = 4;
";
const LOG_RETENTION_MS: i64 = 90 * 24 * 60 * 60 * 1000;
const IDENTITY: &str = "identity";

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LogEntry {
    pub id: i64,
    pub at_ms: i64,
    pub kind: String,
    pub device_id: String,
    pub device_name: String,
    pub detail: String,
}

#[derive(uniffi::Object)]
pub struct Store(Mutex<Connection>);

impl From<rusqlite::Error> for CoreError {
    fn from(error: rusqlite::Error) -> Self {
        Self::Database { reason: error.to_string() }
    }
}

fn now_ms() -> i64 {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
    now.as_millis().try_into().unwrap_or(0)
}

impl Store {
    fn db(&self) -> MutexGuard<'_, Connection> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

#[uniffi::export]
impl Store {
    /// Opens or creates the database. `key` is 32 random bytes that the platform keeps
    /// wrapped by its hardware key store.
    #[uniffi::constructor]
    pub fn open(path: String, key: Vec<u8>) -> Result<Arc<Self>, CoreError> {
        let key = Zeroizing::new(key);
        if key.len() != 32 {
            return Err(CoreError::WrongDatabaseKey);
        }
        let db = Connection::open(Path::new(&path))?;
        let hex = Zeroizing::new(data_encoding::HEXLOWER.encode(&key));
        db.execute_batch(&Zeroizing::new(format!("PRAGMA key = \"x'{}'\";", *hex)))?;
        // Plain SQLite silently ignores PRAGMA key, so make sure this really is SQLCipher.
        let cipher: Option<String> =
            db.query_row("PRAGMA cipher_version", [], |r| r.get(0)).optional()?;
        if cipher.is_none_or(|version| version.is_empty()) {
            return Err(CoreError::Database { reason: "SQLCipher is missing".into() });
        }
        let version: i64 =
            db.query_row("PRAGMA user_version", [], |r| r.get(0)).map_err(|error| {
                match error.sqlite_error_code() {
                    Some(rusqlite::ErrorCode::NotADatabase) => CoreError::WrongDatabaseKey,
                    _ => error.into(),
                }
            })?;
        db.execute_batch("PRAGMA journal_mode = WAL;")?;
        match version {
            0 => db.execute_batch(&format!("BEGIN; {SCHEMA} COMMIT;"))?,
            1..=3 => {
                let steps = [VERSION_1_TO_2, VERSION_2_TO_3, VERSION_3_TO_4];
                let steps = steps[usize::try_from(version - 1).unwrap_or(0)..].concat();
                db.execute_batch(&format!("BEGIN; {steps} COMMIT;"))?;
            }
            4 => {}
            _ => {
                let reason = "it was created by a newer version of EcoLink".into();
                return Err(CoreError::Database { reason });
            }
        }
        db.execute("DELETE FROM events WHERE at_ms < ?1", [now_ms() - LOG_RETENTION_MS])?;
        Ok(Arc::new(Self(Mutex::new(db))))
    }

    /// This device's secret keys, created on first use.
    pub fn identity(&self) -> Result<Vec<u8>, CoreError> {
        let db = self.db();
        let saved = db
            .query_row("SELECT value FROM settings WHERE key = ?1", [IDENTITY], |r| r.get(0))
            .optional()?;
        if let Some(identity) = saved {
            return Ok(identity);
        }
        let identity = generate_identity();
        db.execute("INSERT INTO settings VALUES (?1, ?2)", params![IDENTITY, identity])?;
        Ok(identity)
    }

    pub fn setting(&self, key: String) -> Result<Option<String>, CoreError> {
        let sql = "SELECT CAST(value AS TEXT) FROM settings WHERE key = 'app.' || ?1";
        Ok(self.db().query_row(sql, [key], |r| r.get(0)).optional()?)
    }

    pub fn set_setting(&self, key: String, value: String) -> Result<(), CoreError> {
        self.db()
            .execute("INSERT OR REPLACE INTO settings VALUES ('app.' || ?1, ?2)", [key, value])?;
        Ok(())
    }

    pub fn peers(&self) -> Result<Vec<PeerRecord>, CoreError> {
        let db = self.db();
        let mut statement = db.prepare("SELECT * FROM peers ORDER BY paired_at_ms, device_id")?;
        let peers = statement.query_map([], |r| {
            Ok(PeerRecord {
                device_id: r.get(0)?,
                name: r.get(1)?,
                kind: DeviceKind::from_proto(r.get(2)?),
                model: r.get(3)?,
                sign_public_key: r.get(4)?,
                kx_public_key: r.get(5)?,
                endpoints: r.get::<_, String>(6)?.lines().map(str::to_owned).collect(),
                paired_at_ms: r.get(7)?,
                wake_macs: r.get::<_, Vec<u8>>(8)?.chunks_exact(6).map(<[u8]>::to_vec).collect(),
                introduced: r.get::<_, String>(9)?.lines().map(str::to_owned).collect(),
                wake_secret: r.get(10)?,
            })
        })?;
        Ok(peers.collect::<Result<_, _>>()?)
    }

    pub fn save_peer(&self, peer: PeerRecord) -> Result<(), CoreError> {
        self.db().execute(
            "INSERT OR REPLACE INTO peers VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)",
            params![
                peer.device_id,
                peer.name,
                peer.kind.to_proto(),
                peer.model,
                peer.sign_public_key,
                peer.kx_public_key,
                peer.endpoints.join("\n"),
                peer.paired_at_ms,
                peer.wake_macs.concat(),
                peer.introduced.join("\n"),
                peer.wake_secret
            ],
        )?;
        Ok(())
    }

    pub fn delete_peer(&self, device_id: String) -> Result<(), CoreError> {
        self.db().execute("DELETE FROM peers WHERE device_id = ?1", [device_id])?;
        Ok(())
    }

    /// `detail` must never contain keys or personal content.
    pub fn log(
        &self,
        kind: String,
        device_id: String,
        device_name: String,
        detail: String,
    ) -> Result<(), CoreError> {
        self.db().execute(
            "INSERT INTO events (at_ms, kind, device_id, device_name, detail)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![now_ms(), kind, device_id, device_name, detail],
        )?;
        Ok(())
    }

    /// Newest first.
    pub fn log_entries(&self, limit: u32) -> Result<Vec<LogEntry>, CoreError> {
        let db = self.db();
        let mut statement = db.prepare("SELECT * FROM events ORDER BY id DESC LIMIT ?1")?;
        let entries = statement.query_map([limit], |r| {
            Ok(LogEntry {
                id: r.get(0)?,
                at_ms: r.get(1)?,
                kind: r.get(2)?,
                device_id: r.get(3)?,
                device_name: r.get(4)?,
                detail: r.get(5)?,
            })
        })?;
        Ok(entries.collect::<Result<_, _>>()?)
    }

    pub fn clear_log(&self) -> Result<(), CoreError> {
        self.db().execute("DELETE FROM events", [])?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn data_survives_reopening_and_is_encrypted() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("t.db").to_str().unwrap().to_owned();
        let open = |key: u8| Store::open(path.clone(), vec![key; 32]);
        let mut peer = PeerRecord {
            device_id: "a".into(),
            name: "Secret Phone Name".into(),
            kind: DeviceKind::Tablet,
            model: "M".into(),
            sign_public_key: vec![1; 32],
            kx_public_key: vec![2; 32],
            endpoints: vec!["10.0.0.1:1".into(), "10.0.0.2:2".into()],
            paired_at_ms: 5,
            wake_macs: vec![vec![2; 6], vec![4; 6]],
            introduced: vec!["a".into(), "b".into()],
            wake_secret: vec![3; 32],
        };
        let store = open(7).unwrap();
        let identity = store.identity().unwrap();
        store.save_peer(peer.clone()).unwrap();
        store.set_setting("identity".into(), "a name".into()).unwrap();
        store.log("paired".into(), "a".into(), "Secret Phone Name".into(), String::new()).unwrap();
        for file in std::fs::read_dir(dir.path()).unwrap() {
            let bytes = std::fs::read(file.unwrap().path()).unwrap();
            for plain in [b"Secret Phone Name".as_slice(), b"SQLite format 3", b"CREATE TABLE"] {
                assert!(!bytes.windows(plain.len()).any(|w| w == plain));
            }
        }
        drop(store);
        assert!(matches!(open(8), Err(CoreError::WrongDatabaseKey)));

        let store = open(7).unwrap();
        assert_eq!(store.identity().unwrap(), identity);
        assert_eq!(store.setting("identity".into()).unwrap().as_deref(), Some("a name"));
        assert_eq!(store.setting("other".into()).unwrap(), None);
        assert_eq!(store.peers().unwrap(), [peer.clone()]);
        peer.name = "New".into();
        store.save_peer(peer.clone()).unwrap();
        assert_eq!(store.peers().unwrap(), [peer]);
        store.delete_peer("a".into()).unwrap();
        assert!(store.peers().unwrap().is_empty());
        assert_eq!(store.log_entries(10).unwrap().len(), 1);
        store.clear_log().unwrap();
        assert!(store.log_entries(10).unwrap().is_empty());
    }

    #[test]
    fn older_databases_keep_their_devices() {
        for (version, missing) in [
            (1, ["wake_macs", "introduced", "wake_secret"].as_slice()),
            (2, &["introduced", "wake_secret"]),
            (3, &["wake_secret"]),
        ] {
            upgrade(version, missing);
        }
    }

    fn upgrade(version: u8, missing: &[&str]) {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("t.db").to_str().unwrap().to_owned();
        let store = Store::open(path.clone(), vec![7; 32]).unwrap();
        let drops: String =
            missing.iter().map(|column| format!("ALTER TABLE peers DROP COLUMN {column};")).collect();
        store
            .db()
            .execute_batch(&format!(
                "{drops}
                 INSERT INTO peers (device_id, name, kind, model, sign_public_key, kx_public_key, endpoints, paired_at_ms)
                 VALUES ('a', 'Old', 1, 'M', x'01', x'02', '10.0.0.1:1', 5);
                 PRAGMA user_version = {version};"
            ))
            .unwrap();
        drop(store);

        let store = Store::open(path, vec![7; 32]).unwrap();
        let mut peer = store.peers().unwrap().remove(0);
        assert_eq!((peer.name.as_str(), peer.wake_macs.len()), ("Old", 0));
        assert!(peer.wake_secret.is_empty());
        peer.wake_macs = vec![vec![2; 6]];
        peer.wake_secret = vec![3; 32];
        store.save_peer(peer.clone()).unwrap();
        assert_eq!(store.peers().unwrap(), [peer]);
    }
}
