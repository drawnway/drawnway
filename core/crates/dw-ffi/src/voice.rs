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
