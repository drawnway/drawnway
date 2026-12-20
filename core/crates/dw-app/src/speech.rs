//! The speech queue. The platform plays one utterance at a time and knows nothing about
//! priorities: every decision about what is said next is made here.

use std::collections::VecDeque;

use dw_voice::{Locale, Priority};

use crate::effect::{Effect, EffectId, EffectIds};

/// A prompt that waited longer than this is about something already behind the driver.
const WAITING_EXPIRES_MS: u64 = 5_000;
/// No prompt takes a minute to say. An utterance still unanswered after it means the platform
/// lost it, and the queue must not stay silent for the rest of the trip because of that.
const SPEAKING_LIMIT_MS: u64 = 60_000;
/// How many cancelled utterances are remembered while their answers are on the way.
const CANCELLED_KEPT: usize = 8;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Speaking {
    id: EffectId,
    priority: Priority,
    started_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Waiting {
    text: String,
    locale: Locale,
    priority: Priority,
    expires_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct SpeechQueue {
    speaking: Option<Speaking>,
    /// One slot is enough: a newer prompt of the same or higher priority replaces the one
    /// waiting, because it describes the road better.
    waiting: Option<Waiting>,
    /// Utterances this queue stopped. The platform still answers for each, and that answer
    /// is expected, not a sign of a platform bug.
    cancelled: VecDeque<EffectId>,
}

impl SpeechQueue {
    fn cancel(&mut self, id: EffectId, effects: &mut Vec<Effect>) {
        if self.cancelled.len() == CANCELLED_KEPT {
            self.cancelled.pop_front();
        }
        self.cancelled.push_back(id);
        effects.push(Effect::Cancel(id));
    }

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
            None => self.start(text, locale, priority, now_ms, ids, effects),
            // Urgent speech cuts off anything less urgent. Nothing cuts off urgent speech,
            // except an utterance the platform never answered.
            Some(current)
                if (priority == Priority::High && current.priority < Priority::High)
                    || now_ms.saturating_sub(current.started_ms) > SPEAKING_LIMIT_MS =>
            {
                self.cancel(current.id, effects);
                self.waiting = None;
                self.start(text, locale, priority, now_ms, ids, effects);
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

    /// Handles the end of an utterance. Returns false when `id` is neither the one being
    /// spoken nor one this queue cancelled, which makes the answer stale.
    pub(crate) fn finished(
        &mut self,
        id: EffectId,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) -> bool {
        if self.speaking.is_none_or(|current| current.id != id) {
            let cancelled = self.cancelled.iter().position(|&known| known == id);
            return cancelled.and_then(|at| self.cancelled.remove(at)).is_some();
        }
        self.speaking = None;
        if let Some(waiting) = self
            .waiting
            .take()
            .filter(|waiting| waiting.expires_ms >= now_ms)
        {
            self.start(
                waiting.text,
                waiting.locale,
                waiting.priority,
                now_ms,
                ids,
                effects,
            );
        }
        true
    }

    /// Stops talking and forgets what was waiting.
    pub(crate) fn clear(&mut self, effects: &mut Vec<Effect>) {
        if let Some(current) = self.speaking.take() {
            self.cancel(current.id, effects);
        }
        self.waiting = None;
    }

    fn start(
        &mut self,
        text: String,
        locale: Locale,
        priority: Priority,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) {
        let id = ids.next();
        self.speaking = Some(Speaking {
            id,
            priority,
            started_ms: now_ms,
        });
        effects.push(Effect::Speak { id, text, locale });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn say(queue: &mut SpeechQueue, ids: &mut EffectIds, now_ms: u64) -> Vec<Effect> {
        let mut effects = Vec::new();
        queue.say(
            "turn".to_owned(),
            Locale::En,
            Priority::Normal,
            now_ms,
            ids,
            &mut effects,
        );
        effects
    }

    #[test]
    fn an_utterance_the_platform_never_answered_does_not_silence_the_trip() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let first = say(&mut queue, &mut ids, 0);
        assert!(matches!(first.as_slice(), [Effect::Speak { .. }]));
        // Still inside the limit: the new prompt waits its turn.
        assert_eq!(say(&mut queue, &mut ids, SPEAKING_LIMIT_MS), Vec::new());
        // Past it: the lost utterance is cancelled and the new prompt is said.
        let late = say(&mut queue, &mut ids, SPEAKING_LIMIT_MS + 1);
        assert!(matches!(
            late.as_slice(),
            [Effect::Cancel(_), Effect::Speak { .. }]
        ));
    }
}
