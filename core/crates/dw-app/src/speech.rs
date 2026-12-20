//! The speech queue. The platform plays one utterance at a time and knows nothing about
//! priorities: every decision about what is said next is made here.

use dw_voice::{Locale, Priority};

use crate::effect::{Effect, EffectId, EffectIds};

/// A prompt that waited longer than this is about something already behind the driver.
const WAITING_EXPIRES_MS: u64 = 5_000;

#[derive(Debug, Clone, PartialEq, Eq)]
struct Waiting {
    text: String,
    locale: Locale,
    priority: Priority,
    expires_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct SpeechQueue {
    speaking: Option<(EffectId, Priority)>,
    /// One slot is enough: a newer prompt of the same or higher priority replaces the one
    /// waiting, because it describes the road better.
    waiting: Option<Waiting>,
}

impl SpeechQueue {
    /// Says the text now, after the current utterance, or never.
    pub(crate) fn say(
        &mut self,
        text: String,
        locale: Locale,
        priority: Priority,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) {
        match self.speaking {
            None => self.start(text, locale, priority, ids, effects),
            // Urgent speech cuts off anything less urgent. Nothing cuts off urgent speech.
            Some((current, speaking))
                if priority == Priority::High && speaking < Priority::High =>
            {
                effects.push(Effect::Cancel(current));
                self.waiting = None;
                self.start(text, locale, priority, ids, effects);
            }
            Some(_) => {
                let replaces = self
                    .waiting
                    .as_ref()
                    .is_none_or(|waiting| priority >= waiting.priority);
                if replaces {
                    let expires_ms = now_ms.saturating_add(WAITING_EXPIRES_MS);
                    self.waiting = Some(Waiting {
                        text,
                        locale,
                        priority,
                        expires_ms,
                    });
                }
            }
        }
    }

    /// Handles the end of an utterance. Returns false when `id` is not the one being spoken,
    /// which makes the answer stale.
    pub(crate) fn finished(
        &mut self,
        id: EffectId,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) -> bool {
        if self.speaking.is_none_or(|(current, _)| current != id) {
            return false;
        }
        self.speaking = None;
        if let Some(waiting) = self
            .waiting
            .take()
            .filter(|waiting| waiting.expires_ms >= now_ms)
        {
            self.start(waiting.text, waiting.locale, waiting.priority, ids, effects);
        }
        true
    }

    /// Stops talking and forgets what was waiting.
    pub(crate) fn clear(&mut self, effects: &mut Vec<Effect>) {
        if let Some((current, _)) = self.speaking.take() {
            effects.push(Effect::Cancel(current));
        }
        self.waiting = None;
    }

    fn start(
        &mut self,
        text: String,
        locale: Locale,
        priority: Priority,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) {
        let id = ids.next();
        self.speaking = Some((id, priority));
        effects.push(Effect::Speak { id, text, locale });
    }
}
