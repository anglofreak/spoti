use redb::{
    Database, DatabaseError, Durability, ReadableDatabase, ReadableTable, StorageError,
    TableDefinition,
    backends::{FileBackend, InMemoryBackend},
};
use std::{
    fmt,
    fs::{File, OpenOptions},
    io::{self, Read},
    path::Path,
};

const META: TableDefinition<&str, u64> = TableDefinition::new("meta");
const ROOMS: TableDefinition<&str, &[u8]> = TableDefinition::new("rooms");
const ROOM_QUEUES: TableDefinition<&str, &[u8]> = TableDefinition::new("room_queues");
const SCHEMA_VERSION: u64 = 1;
const CACHE_BYTES: usize = 4 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoreError(pub String);
impl fmt::Display for StoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}
impl std::error::Error for StoreError {}
impl From<redb::Error> for StoreError {
    fn from(error: redb::Error) -> Self {
        Self(error.to_string())
    }
}

pub struct SavedRoom {
    pub metadata: Vec<u8>,
    /// `None` keeps the stored queue.
    pub queue: Option<Vec<u8>>,
}
pub struct Changes {
    pub rooms: Vec<(String, SavedRoom)>,
    pub removed: Vec<String>,
    pub flushed_at_ms: i64,
}
#[derive(Debug, PartialEq, Eq)]
pub struct Saved {
    /// Code, metadata and queue of every room.
    pub rooms: Vec<(String, Vec<u8>, Vec<u8>)>,
    pub flushed_at_ms: Option<i64>,
}

/// The redb database. Loading and saving block on disk; everything else stays in memory.
pub struct Store {
    db: Database,
}
impl Store {
    pub fn open(path: &Path) -> Result<Self, StoreError> {
        let fail = |e: &dyn fmt::Display| StoreError(format!("open {}: {e}", path.display()));
        let db = match Self::open_file(path, false).map_err(|e| fail(&e))? {
            Ok(db) => db,
            // The rooms are lost, but a server that never starts again would be worse.
            Err(failure) if is_damaged(&failure, path) => {
                tracing::error!("The database is damaged, so the server begins with an empty one");
                Self::open_file(path, true)
                    .map_err(|e| fail(&e))?
                    .map_err(|e| fail(&e))?
            }
            Err(failure) => return Err(fail(&failure)),
        };
        Self::new(db)
    }
    fn open_file(path: &Path, empty: bool) -> io::Result<Result<Database, DatabaseError>> {
        // Session tokens let their holder take over a seat, so only the server may read the file.
        let mut options = OpenOptions::new();
        options.read(true).write(true).create(true).truncate(empty);
        #[cfg(unix)]
        std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600);
        let file = options.open(path)?;
        #[cfg(unix)]
        file.set_permissions(std::os::unix::fs::PermissionsExt::from_mode(0o600))?;
        Ok(redb::Builder::new()
            .set_cache_size(CACHE_BYTES)
            // Without the check, a damaged page would end the program at every start.
            .set_check_integrity_on_open(true)
            .create_with_backend(FileBackend::new(file)))
    }
    pub fn open_in_memory() -> Result<Self, StoreError> {
        Self::new(
            redb::Builder::new()
                .set_cache_size(CACHE_BYTES)
                .create_with_backend(InMemoryBackend::new())
                .map_err(redb::Error::from)?,
        )
    }
    fn new(db: Database) -> Result<Self, StoreError> {
        let version = schema_version(&db)?;
        if version != SCHEMA_VERSION {
            return Err(StoreError(format!(
                "unsupported database schema version {version}"
            )));
        }
        Ok(Self { db })
    }

    pub fn load(&self) -> Result<Saved, StoreError> {
        Ok(self.read_rooms()?)
    }
    fn read_rooms(&self) -> Result<Saved, redb::Error> {
        let tx = self.db.begin_read()?;
        let queues = tx.open_table(ROOM_QUEUES)?;
        let mut rooms = Vec::new();
        for entry in tx.open_table(ROOMS)?.iter()? {
            let (code, metadata) = entry?;
            let queue = queues
                .get(code.value())?
                .map_or_else(Vec::new, |queue| queue.value().to_vec());
            rooms.push((code.value().to_owned(), metadata.value().to_vec(), queue));
        }
        let flushed_at_ms = tx
            .open_table(META)?
            .get("flushed_at_ms")?
            .map(|at| at.value() as i64);
        Ok(Saved {
            rooms,
            flushed_at_ms,
        })
    }

    /// Saves every change in one transaction.
    pub fn save(&self, changes: &Changes) -> Result<(), StoreError> {
        Ok(self.write(changes)?)
    }
    fn write(&self, changes: &Changes) -> Result<(), redb::Error> {
        let mut tx = self.db.begin_write()?;
        tx.set_durability(Durability::Immediate)?;
        {
            let mut rooms = tx.open_table(ROOMS)?;
            let mut queues = tx.open_table(ROOM_QUEUES)?;
            for (code, room) in &changes.rooms {
                rooms.insert(code.as_str(), room.metadata.as_slice())?;
                if let Some(queue) = &room.queue {
                    queues.insert(code.as_str(), queue.as_slice())?;
                }
            }
            for code in &changes.removed {
                rooms.remove(code.as_str())?;
                queues.remove(code.as_str())?;
            }
            tx.open_table(META)?
                .insert("flushed_at_ms", changes.flushed_at_ms as u64)?;
        }
        tx.commit()?;
        Ok(())
    }
}

/// Whether this is a database of the server that can no longer be read. A file of another kind is
/// never touched, and neither is a database that another process has open.
fn is_damaged(failure: &DatabaseError, path: &Path) -> bool {
    let unreadable = match failure {
        DatabaseError::Storage(StorageError::Corrupted(_)) => true,
        DatabaseError::Storage(StorageError::Io(e)) => e.kind() == io::ErrorKind::UnexpectedEof,
        _ => false,
    };
    let mut start = [0; 4];
    unreadable
        && File::open(path)
            .and_then(|mut file| file.read_exact(&mut start))
            .is_ok()
        && start == *b"redb"
}

/// Creates missing tables and returns the version of the database.
fn schema_version(db: &Database) -> Result<u64, redb::Error> {
    let tx = db.begin_write()?;
    let version = {
        let mut meta = tx.open_table(META)?;
        let version = meta.get("schema_version")?.map(|v| v.value());
        if version.is_none() {
            meta.insert("schema_version", SCHEMA_VERSION)?;
        }
        tx.open_table(ROOMS)?;
        tx.open_table(ROOM_QUEUES)?;
        version.unwrap_or(SCHEMA_VERSION)
    };
    if version == SCHEMA_VERSION {
        tx.commit()?;
    }
    Ok(version)
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failed_save_writes_no_rooms() {
        let store = Store::open_in_memory().unwrap();
        let wrong_type = TableDefinition::<&str, &str>::new("room_queues");
        let tx = store.db.begin_write().unwrap();
        tx.delete_table(ROOM_QUEUES).unwrap();
        tx.open_table(wrong_type).unwrap();
        tx.commit().unwrap();
        let changes = Changes {
            rooms: vec![(
                "A".into(),
                SavedRoom {
                    metadata: vec![1],
                    queue: Some(vec![2]),
                },
            )],
            removed: Vec::new(),
            flushed_at_ms: 456,
        };
        assert!(store.save(&changes).is_err());
        let tx = store.db.begin_write().unwrap();
        tx.delete_table(wrong_type).unwrap();
        tx.open_table(ROOM_QUEUES).unwrap();
        tx.commit().unwrap();
        assert!(store.load().unwrap().rooms.is_empty());
        store.save(&changes).unwrap();
        assert_eq!(
            store.load().unwrap(),
            Saved {
                rooms: vec![("A".into(), vec![1], vec![2])],
                flushed_at_ms: Some(456),
            }
        );
    }
}
