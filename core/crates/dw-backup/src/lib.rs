//! The archive of a backup: a ZIP with a few small tables, the files of the routes and the
//! recorded voices. What each part says is for the app to read. Here it is only taken apart, and
//! the file may come from anywhere: every size and count is bounded, and sizes are counted as they
//! are read, never believed.

use std::collections::HashSet;
use std::io::{Cursor, Read, Write};

use thiserror::Error;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

const MEGABYTE: usize = 1024 * 1024;
const NAME_CHARS: usize = 128;

/// How large a backup may be.
#[derive(Debug, Clone, Copy)]
struct Limits {
    entries: usize,
    entry: usize,
    total: usize,
}

/// A phone holds all of it in memory at once, which the largest backup must leave it room for.
const LIMITS: Limits = Limits {
    // 500 routes, 50 voices and the tables.
    entries: 566,
    // A recorded voice is the largest part.
    entry: 31 * MEGABYTE,
    total: 96 * MEGABYTE,
};

/// What all the parts of one backup may add up to.
pub const MAX_BACKUP_BYTES: usize = LIMITS.total;

/// Why a file is not taken as a backup.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum BackupProblem {
    #[error("the backup is too large")]
    TooLarge,
    #[error("not a backup, or a damaged one")]
    Damaged,
}

/// One part of a backup.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupPart {
    pub name: String,
    pub bytes: Vec<u8>,
}

/// Takes a backup apart, in the order its parts were written in.
///
/// # Errors
/// A [`BackupProblem`]. Nothing of a backup is given unless all of it could be read.
pub fn read_backup(archive: &[u8]) -> Result<Vec<BackupPart>, BackupProblem> {
    read_within(archive, LIMITS)
}

fn read_within(archive: &[u8], limits: Limits) -> Result<Vec<BackupPart>, BackupProblem> {
    if archive.len() > limits.total {
        return Err(BackupProblem::TooLarge);
    }
    // Before the archive is opened, which makes room for as many as it says there are.
    if said_entries(archive).ok_or(BackupProblem::Damaged)? > limits.entries {
        return Err(BackupProblem::TooLarge);
    }
    let mut zip = ZipArchive::new(Cursor::new(archive)).map_err(|_| BackupProblem::Damaged)?;
    if zip.len() > limits.entries {
        return Err(BackupProblem::TooLarge);
    }
    // Only the last one of a name could be reached.
    if zip.is_empty() || zip.has_duplicate_names() {
        return Err(BackupProblem::Damaged);
    }
    let mut parts = Vec::with_capacity(zip.len());
    let mut total = 0;
    for at in 0..zip.len() {
        let entry = zip.by_index(at).map_err(|_| BackupProblem::Damaged)?;
        let name = entry
            .name()
            .map_err(|_| BackupProblem::Damaged)?
            .into_owned();
        if name.chars().count() > NAME_CHARS {
            return Err(BackupProblem::Damaged);
        }
        let room = limits.entry.min(limits.total - total);
        let mut bytes = Vec::new();
        entry
            .take(u64::try_from(room).unwrap_or(u64::MAX).saturating_add(1))
            .read_to_end(&mut bytes)
            .map_err(|_| BackupProblem::Damaged)?;
        if bytes.len() > room {
            return Err(BackupProblem::TooLarge);
        }
        total += bytes.len();
        parts.push(BackupPart { name, bytes });
    }
    Ok(parts)
}

/// How many files the end of the archive says there are. An archive with more than fit in that
/// place says the most that does.
fn said_entries(archive: &[u8]) -> Option<usize> {
    const MARK: &[u8] = b"PK\x05\x06";
    const RECORD: usize = 22;
    const COUNT_AT: usize = 10;
    let window = RECORD + usize::from(u16::MAX);
    let tail = archive.get(archive.len().saturating_sub(window)..)?;
    let at = tail.windows(MARK.len()).rposition(|part| part == MARK)?;
    let count = tail.get(at + COUNT_AT..at + COUNT_AT + 2)?;
    Some(usize::from(u16::from_le_bytes(count.try_into().ok()?)))
}

/// Writes the archive that [`read_backup`] reads, with the parts in the order given.
///
/// # Errors
/// [`BackupProblem::TooLarge`] for more than it would read back, [`BackupProblem::Damaged`] for a
/// name given twice or longer than it may be.
pub fn write_backup(parts: &[BackupPart]) -> Result<Vec<u8>, BackupProblem> {
    write_within(parts, LIMITS)
}

fn write_within(parts: &[BackupPart], limits: Limits) -> Result<Vec<u8>, BackupProblem> {
    let total: usize = parts.iter().map(|part| part.bytes.len()).sum();
    let largest = parts.iter().map(|part| part.bytes.len()).max().unwrap_or(0);
    if parts.len() > limits.entries || total > limits.total || largest > limits.entry {
        return Err(BackupProblem::TooLarge);
    }
    let mut names = HashSet::new();
    let bad = |name: &str| name.is_empty() || name.chars().count() > NAME_CHARS;
    if parts.is_empty()
        || parts
            .iter()
            .any(|part| bad(&part.name) || !names.insert(part.name.as_str()))
    {
        return Err(BackupProblem::Damaged);
    }
    let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
    let packed = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    for part in parts {
        zip.start_file(part.name.as_str(), packed)
            .map_err(|_| BackupProblem::Damaged)?;
        zip.write_all(&part.bytes)
            .map_err(|_| BackupProblem::TooLarge)?;
    }
    let archive = zip.finish().map_err(|_| BackupProblem::TooLarge)?;
    Ok(archive.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    const SMALL: Limits = Limits {
        entries: 3,
        entry: 1000,
        total: 1500,
    };

    fn part(name: &str, size: usize) -> BackupPart {
        BackupPart {
            name: name.to_owned(),
            bytes: vec![7; size],
        }
    }

    #[test]
    fn a_backup_comes_back_as_it_was_written() {
        let parts = [
            part("settings.tsv", 40),
            part("routes/0", 900),
            part("routes/1", 0),
        ];
        let archive = write_backup(&parts).unwrap();
        assert_eq!(read_backup(&archive).unwrap(), parts);
    }

    #[test]
    fn what_unpacks_to_more_than_it_may_is_refused() {
        let archive = |parts: &[BackupPart]| write_backup(parts).unwrap();
        let read = |parts: &[BackupPart]| read_within(&archive(parts), SMALL);
        // At each limit, and one over it.
        assert!(read(&[part("a", 1000), part("b", 500)]).is_ok());
        assert_eq!(read(&[part("a", 1001)]), Err(BackupProblem::TooLarge));
        assert_eq!(
            read(&[part("a", 1000), part("b", 501)]),
            Err(BackupProblem::TooLarge)
        );
        assert!(read(&[part("a", 1), part("b", 1), part("c", 1)]).is_ok());
        assert_eq!(
            read(&[part("a", 1), part("b", 1), part("c", 1), part("d", 1)]),
            Err(BackupProblem::TooLarge)
        );
        assert_eq!(read_within(&[0; 1501], SMALL), Err(BackupProblem::TooLarge));
    }

    #[test]
    fn what_could_not_be_read_back_is_not_written() {
        let write = |parts: &[BackupPart]| write_within(parts, SMALL);
        assert_eq!(write(&[part("a", 1001)]), Err(BackupProblem::TooLarge));
        assert_eq!(
            write(&[part("a", 800), part("b", 800)]),
            Err(BackupProblem::TooLarge)
        );
        assert_eq!(
            write(&[part("a", 1), part("a", 1)]),
            Err(BackupProblem::Damaged)
        );
        assert_eq!(
            write(&[part(&"a".repeat(129), 1)]),
            Err(BackupProblem::Damaged)
        );
        assert_eq!(write(&[]), Err(BackupProblem::Damaged));
    }

    #[test]
    fn a_file_that_is_no_backup_is_refused() {
        assert_eq!(read_backup(b""), Err(BackupProblem::Damaged));
        assert_eq!(read_backup(b"<gpx></gpx>"), Err(BackupProblem::Damaged));
    }

    #[test]
    fn a_damaged_backup_gives_nothing_and_never_panics() {
        let whole = write_backup(&[part("settings.tsv", 40), part("routes/0", 300)]).unwrap();
        for end in 0..whole.len() {
            assert!(read_backup(&whole[..end]).is_err());
        }
        for at in 0..whole.len() {
            let mut changed = whole.clone();
            changed[at] ^= 0xFF;
            // Some bytes say nothing of the content, such as the time of a file.
            if let Ok(parts) = read_backup(&changed) {
                assert!(parts.len() <= 2);
            }
        }
    }
}
