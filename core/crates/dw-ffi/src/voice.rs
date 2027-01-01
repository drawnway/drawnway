//! What a recorded voice is made of, for the platform to check a pack and to record one.

use dw_geo::Meters;
use dw_voice::{Action, Catalog, Locale, Prompt, SpokenDistance};

use crate::{CoreError, Language, Units};

/// One clip a complete voice pack holds.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct VoiceClip {
    pub id: String,
    /// What is read aloud when the clip is recorded.
    pub text: String,
}

impl From<Language> for Locale {
    fn from(language: Language) -> Self {
        match language {
            Language::English => Self::En,
            Language::PortugueseBrazil => Self::PtBr,
            Language::Spanish => Self::Es,
            Language::ChineseSimplified => Self::ZhCn,
        }
    }
}

fn catalog() -> Result<Catalog, CoreError> {
    Catalog::new().map_err(|error| CoreError::Startup {
        reason: error.to_string(),
    })
}

/// Every clip a complete pack holds, in the order a recording session walks through them.
///
/// # Errors
/// [`CoreError::Startup`] when the built-in prompt files cannot be loaded.
#[uniffi::export]
pub fn voice_clips(language: Language, units: Units) -> Result<Vec<VoiceClip>, CoreError> {
    let clips = catalog()?.clips(language.into(), units.into());
    Ok(clips
        .into_iter()
        .map(|clip| VoiceClip {
            id: clip.id,
            text: clip.text,
        })
        .collect())
}

/// The clips of a sample sentence, to try a voice before driving with it.
///
/// # Errors
/// [`CoreError::Startup`] when the built-in prompt files cannot be loaded.
#[uniffi::export]
pub fn voice_sample_clips(language: Language, units: Units) -> Result<Vec<String>, CoreError> {
    let distance = SpokenDistance::round(Meters::new(300.0), units.into());
    let turn = Prompt::Maneuver {
        action: Action::Left,
        distance: Some(distance),
        street: None,
        exit: None,
        then: None,
    };
    Ok(catalog()?
        .clip_sequence(&turn, language.into())
        .unwrap_or_default())
}

/// What a voice pack says of itself. It is shown as plain text, and nothing in it is opened.
#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Record)]
pub struct PackManifest {
    pub name: String,
    /// A BCP 47 tag, such as `pt-BR`.
    pub language: String,
    pub author: String,
    pub license: String,
    pub url: Option<String>,
}

/// One recording of a pack.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PackClip {
    /// The id of the clip with the ending of its format: `wav` or `ogg`.
    pub file: String,
    pub audio: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct VoicePack {
    pub manifest: PackManifest,
    pub clips: Vec<PackClip>,
}

/// Why a voice pack is not taken.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum PackProblem {
    #[error("the pack is too large")]
    TooLarge,
    #[error("not a voice pack")]
    NotAPack,
    #[error("the pack holds a file that is not allowed")]
    BadEntry,
    #[error("the pack does not say whose it is")]
    NoManifest,
    #[error("what the pack says of itself is not valid")]
    BadManifest,
    #[error("the pack is in a language that is not spoken here")]
    UnsupportedLanguage,
    #[error("the pack has no usable clip")]
    NoClips,
    /// Not the fault of the pack.
    #[error("the app could not read it")]
    Failed,
}

impl From<dw_voice::PackProblem> for PackProblem {
    fn from(problem: dw_voice::PackProblem) -> Self {
        match problem {
            dw_voice::PackProblem::TooLarge => Self::TooLarge,
            dw_voice::PackProblem::NotAPack => Self::NotAPack,
            dw_voice::PackProblem::BadEntry => Self::BadEntry,
            dw_voice::PackProblem::NoManifest => Self::NoManifest,
            dw_voice::PackProblem::BadManifest => Self::BadManifest,
            dw_voice::PackProblem::UnsupportedLanguage => Self::UnsupportedLanguage,
            dw_voice::PackProblem::NoClips => Self::NoClips,
        }
    }
}

impl From<PackManifest> for dw_voice::PackManifest {
    fn from(from: PackManifest) -> Self {
        Self {
            name: from.name,
            language: from.language,
            author: from.author,
            license: from.license,
            url: from.url,
        }
    }
}

impl From<dw_voice::PackManifest> for PackManifest {
    fn from(from: dw_voice::PackManifest) -> Self {
        Self {
            name: from.name,
            language: from.language,
            author: from.author,
            license: from.license,
            url: from.url,
        }
    }
}

/// Reads the archive of a voice pack that comes from someone else. Clips the app never asks for
/// are left out.
///
/// # Errors
/// A [`PackProblem`]. Nothing of a pack is taken unless all of it passed.
#[uniffi::export]
#[allow(
    clippy::needless_pass_by_value,
    reason = "the foreign interface hands over the bytes"
)]
pub fn read_voice_pack(archive: Vec<u8>) -> Result<VoicePack, PackProblem> {
    let catalog = Catalog::new().map_err(|_| PackProblem::Failed)?;
    let pack = dw_voice::read_pack(&archive, &catalog)?;
    let clips = pack.clips.into_iter().map(|clip| PackClip {
        file: clip.file,
        audio: clip.audio,
    });
    Ok(VoicePack {
        manifest: pack.manifest.into(),
        clips: clips.collect(),
    })
}

/// The archive of a pack, as [`read_voice_pack`] reads it.
///
/// # Errors
/// A [`PackProblem`] for a pack that could not be read back.
#[uniffi::export]
pub fn write_voice_pack(pack: VoicePack) -> Result<Vec<u8>, PackProblem> {
    let clips = pack.clips.into_iter().map(|clip| dw_voice::PackClip {
        file: clip.file,
        audio: clip.audio,
    });
    let pack = dw_voice::VoicePack {
        manifest: pack.manifest.into(),
        clips: clips.collect(),
    };
    let catalog = Catalog::new().map_err(|_| PackProblem::Failed)?;
    Ok(dw_voice::write_pack(pack, &catalog)?)
}

/// What a pack says of itself, as it may be shown.
///
/// # Errors
/// [`PackProblem::BadManifest`] for a text that is empty or too long,
/// [`PackProblem::UnsupportedLanguage`] for a language the app does not speak.
#[uniffi::export]
pub fn checked_manifest(manifest: PackManifest) -> Result<PackManifest, PackProblem> {
    Ok(dw_voice::PackManifest::from(manifest).checked()?.into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_sample_is_made_of_clips_the_pack_lists() {
        for units in [Units::Metric, Units::Imperial] {
            let clips = voice_clips(Language::Spanish, units).unwrap();
            let sample = voice_sample_clips(Language::Spanish, units).unwrap();
            assert_eq!(sample.len(), 3);
            assert!(
                sample
                    .iter()
                    .all(|id| clips.iter().any(|clip| &clip.id == id))
            );
        }
    }
}
