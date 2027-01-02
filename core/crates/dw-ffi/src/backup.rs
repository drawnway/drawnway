//! The archive of a backup, as records.

/// One part of a backup.
#[derive(Debug, Clone, uniffi::Record)]
pub struct BackupPart {
    pub name: String,
    pub bytes: Vec<u8>,
}

/// Why a file is not taken as a backup.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum BackupProblem {
    #[error("the backup is too large")]
    TooLarge,
    #[error("not a backup, or a damaged one")]
    Damaged,
}

impl From<dw_backup::BackupProblem> for BackupProblem {
    fn from(problem: dw_backup::BackupProblem) -> Self {
        match problem {
            dw_backup::BackupProblem::TooLarge => Self::TooLarge,
            dw_backup::BackupProblem::Damaged => Self::Damaged,
        }
    }
}

/// Takes a backup apart, in the order its parts were written in.
///
/// # Errors
/// A [`BackupProblem`]. Nothing is given unless all of it could be read.
#[uniffi::export]
#[allow(clippy::needless_pass_by_value)] // What the interface hands over is owned.
pub fn read_backup(archive: Vec<u8>) -> Result<Vec<BackupPart>, BackupProblem> {
    let parts = dw_backup::read_backup(&archive)?;
    Ok(parts
        .into_iter()
        .map(|part| BackupPart {
            name: part.name,
            bytes: part.bytes,
        })
        .collect())
}

/// Writes the archive that [`read_backup`] reads.
///
/// # Errors
/// A [`BackupProblem`] for what could not be read back.
#[uniffi::export]
pub fn write_backup(parts: Vec<BackupPart>) -> Result<Vec<u8>, BackupProblem> {
    let parts: Vec<_> = parts
        .into_iter()
        .map(|part| dw_backup::BackupPart {
            name: part.name,
            bytes: part.bytes,
        })
        .collect();
    Ok(dw_backup::write_backup(&parts)?)
}

/// What all the parts of one backup may add up to.
#[uniffi::export]
#[must_use]
pub fn max_backup_bytes() -> u64 {
    dw_backup::MAX_BACKUP_BYTES as u64
}
