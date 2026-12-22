use dw_voice::Locale;

/// Identifies one request to the platform. Ids are never reused within a model.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct EffectId(u64);

impl EffectId {
    /// The raw value, for the platform to send back with the result.
    #[must_use]
    pub fn get(self) -> u64 {
        self.0
    }

    /// Rebuilds an id the platform is answering.
    #[must_use]
    pub fn from_raw(raw: u64) -> Self {
        Self(raw)
    }
}

/// Hands out effect ids in order.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) struct EffectIds {
    last: u64,
}

impl EffectIds {
    pub(crate) fn next(&mut self) -> EffectId {
        self.last += 1;
        EffectId(self.last)
    }
}

/// Work the platform must do. A request is data, so it can be logged and compared in tests.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Effect {
    /// Say this text. Answer once with [`EffectResult::SpeechDone`] or
    /// [`EffectResult::SpeechFailed`].
    Speak {
        id: EffectId,
        text: String,
        locale: Locale,
        /// The clips of a recorded voice that say the same, in order. Empty when the sentence
        /// cannot be built from clips. The platform uses them only when it has all of them.
        clips: Vec<String>,
    },
    /// Stop the request with this id. Answer with [`EffectResult::Cancelled`], or not at all
    /// if it had already finished.
    Cancel(EffectId),
}

/// The platform's answer to an effect.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum EffectResult {
    SpeechDone,
    SpeechFailed,
    Cancelled,
}
