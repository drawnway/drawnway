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
/// How many cancelled utterances are remembered while their answers are on the way. An answer
/// takes milliseconds and a cancellation at most one per prompt, so this many outstanding at
/// once means the platform stopped answering. The limit only keeps the memory bounded then.
const CANCELLED_KEPT: usize = 256;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Speaking {
    id: EffectId,
    priority: Priority,
    topic: Topic,
    names_units: bool,
    started_ms: u64,
}

/// The maneuver a prompt tells of, by its place in the list it is in.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Turn {
    Route(usize),
    WayBack(usize),
}

impl Turn {
    /// Whether it comes after `other` on the same way. One of another way does not.
    fn is_after(self, other: Self) -> bool {
        match (self, other) {
            (Self::Route(this), Self::Route(that)) | (Self::WayBack(this), Self::WayBack(that)) => {
                this > that
            }
            _ => false,
        }
    }
}

/// What a prompt is about, which decides what it may take the turn of.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Topic {
    /// It tells of this maneuver, and is wrong once that one is made.
    Maneuver(Turn),
    /// A stop or the destination is reached. It is true once and always said.
    Reached,
    Other,
}

impl Topic {
    fn is_maneuver(self) -> bool {
        self.maneuver().is_some()
    }

    fn maneuver(self) -> Option<Turn> {
        match self {
            Self::Maneuver(turn) => Some(turn),
            Self::Reached | Self::Other => None,
        }
    }
}

/// What one prompt sounds like: the words, and the recorded clips that say them.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Utterance {
    pub(crate) text: String,
    pub(crate) locale: Locale,
    pub(crate) clips: Vec<String>,
    pub(crate) topic: Topic,
    /// It names a distance or a speed, and is wrong once the units change.
    pub(crate) names_units: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Waiting {
    utterance: Utterance,
    priority: Priority,
    expires_ms: u64,
}

/// Whether it warns of something on the road just ahead, which does not wait well.
fn is_warning(utterance: &Utterance, priority: Priority) -> bool {
    priority == Priority::Normal && utterance.topic == Topic::Other
}

impl Waiting {
    /// Whether it keeps its turn against a new prompt: it is still of use, and either more
    /// urgent or about a turn when the new one is not. A turn counts as told once it is
    /// queued, so one replaced by anything else would never be said.
    fn holds_against(&self, utterance: &Utterance, priority: Priority, now_ms: u64) -> bool {
        let turn_first = self.utterance.topic.is_maneuver() && !utterance.topic.is_maneuver();
        self.expires_ms >= now_ms
            && (self.priority > priority || (self.priority == priority && turn_first))
    }

    /// Whether it still waits after urgent speech cuts in. A turn does: nothing would tell it
    /// again. The urgent sentence itself tells the turn it is about, and any before it.
    fn outlives_urgent(&self, urgent: &Utterance) -> bool {
        match (self.utterance.topic, urgent.topic) {
            (Topic::Maneuver(waits), Topic::Maneuver(told)) => waits.is_after(told),
            (topic, _) => topic.is_maneuver(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub(crate) struct SpeechQueue {
    speaking: Option<Speaking>,
    /// One slot is enough: a newer prompt of the same or higher priority replaces the one
    /// waiting, because it describes the road better. Only a turn is not given up for
    /// something that is not one.
    waiting: Option<Waiting>,
    /// Places reached and not said to the end, the one being said included. They wait apart,
    /// so that no prompt takes their turn and none of them grows too old: each is told once by
    /// the engine. One cut off by urgent speech is still here, and said again after it.
    reached: VecDeque<Utterance>,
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

    /// Whether something is being said at `now_ms`. Speech that can wait asks before it
    /// queues. An utterance the platform never answered for stops counting after the time
    /// `say` gives it, so one lost answer cannot hold back what waits for a quiet moment.
    pub(crate) fn is_busy(&self, now_ms: u64) -> bool {
        self.speaking
            .is_some_and(|current| now_ms.saturating_sub(current.started_ms) <= SPEAKING_LIMIT_MS)
    }

    /// Says the text now, after the current utterance, or never. True when it is said now:
    /// one left waiting may still lose its turn or grow too old to say. A place reached is
    /// always said, again from the start if urgent speech cuts it off.
    pub(crate) fn say(
        &mut self,
        utterance: Utterance,
        priority: Priority,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) -> bool {
        if utterance.topic == Topic::Reached {
            self.reached.push_back(utterance.clone());
        }
        match self.speaking {
            // A place reached goes first, except before what is said at once.
            None if utterance.topic != Topic::Reached
                && !self.reached.is_empty()
                && priority != Priority::High
                && !is_warning(&utterance, priority) =>
            {
                self.start_next(now_ms, ids, effects);
                return self.say(utterance, priority, now_ms, ids, effects);
            }
            None => self.start(utterance, priority, now_ms, ids, effects),
            Some(current) if now_ms.saturating_sub(current.started_ms) > SPEAKING_LIMIT_MS => {
                self.cancel(current.id, effects);
                self.speaking = None;
                self.told(current, now_ms);
                return self.say_after_lost(utterance, priority, now_ms, ids, effects);
            }
            Some(_) if utterance.topic == Topic::Reached => return false,
            // Urgent speech cuts off anything less urgent. Nothing cuts off urgent speech.
            Some(current) if priority == Priority::High && current.priority < Priority::High => {
                self.cancel(current.id, effects);
                if current.topic == Topic::Reached {
                    self.renew_turn(current.started_ms, now_ms);
                }
                self.waiting
                    .take_if(|waiting| !waiting.outlives_urgent(&utterance));
                self.start(utterance, priority, now_ms, ids, effects);
            }
            Some(current) => {
                let replaces = self.waiting.as_ref().is_none_or(|waiting| {
                    // A turn does not grow old behind a place reached.
                    let behind_place =
                        current.topic == Topic::Reached && waiting.utterance.topic.is_maneuver();
                    let age_at = if behind_place {
                        current.started_ms
                    } else {
                        now_ms
                    };
                    !waiting.holds_against(&utterance, priority, age_at)
                });
                if replaces {
                    let expires_ms = now_ms.saturating_add(WAITING_EXPIRES_MS);
                    self.waiting = Some(Waiting {
                        utterance,
                        priority,
                        expires_ms,
                    });
                }
                return false;
            }
        }
        true
    }

    /// Whether `utterance` is the one to be said next.
    pub(crate) fn waits(&self, utterance: &Utterance) -> bool {
        self.waiting
            .as_ref()
            .is_some_and(|waiting| waiting.utterance.text == utterance.text)
    }

    /// Takes a new prompt when the platform never answered for the one before. An urgent
    /// one is said at once, and so is a warning, unless something urgent waits: it is soon of
    /// no use, and a turn or a place reached can follow it. Otherwise what was waiting goes
    /// next, if it still matters, and the new prompt takes its place behind it.
    fn say_after_lost(
        &mut self,
        utterance: Utterance,
        priority: Priority,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) -> bool {
        if utterance.topic == Topic::Reached {
            self.start_next(now_ms, ids, effects);
            // It is the last in line: said now only if it is alone there and nothing urgent
            // went first.
            return self.reached.len() == 1
                && self
                    .speaking
                    .is_some_and(|current| current.topic == Topic::Reached);
        }
        let warning = is_warning(&utterance, priority);
        self.waiting.take_if(|waiting| {
            let kept = priority == Priority::High && waiting.outlives_urgent(&utterance);
            !kept && !waiting.holds_against(&utterance, priority, now_ms)
        });
        let urgent_waits = self
            .waiting
            .as_ref()
            .is_some_and(|waiting| waiting.priority == Priority::High);
        if priority == Priority::High || (warning && !urgent_waits) {
            self.renew_turn(now_ms, now_ms);
            self.start(utterance, priority, now_ms, ids, effects);
            return true;
        }
        self.start_next(now_ms, ids, effects);
        self.say(utterance, priority, now_ms, ids, effects)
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
        let Some(current) = self.speaking.filter(|current| current.id == id) else {
            let cancelled = self.cancelled.iter().position(|&known| known == id);
            return cancelled.and_then(|at| self.cancelled.remove(at)).is_some();
        };
        self.speaking = None;
        self.told(current, now_ms);
        self.start_next(now_ms, ids, effects);
        true
    }

    /// Takes a place reached out of the line, now that it is told or the platform lost it.
    fn told(&mut self, current: Speaking, now_ms: u64) {
        if current.topic != Topic::Reached {
            return;
        }
        self.reached.pop_front();
        self.renew_turn(current.started_ms, now_ms);
    }

    /// Gives the turn that waits its time anew, if it was still of use at `ahead_ms`, when
    /// something else went ahead of it: it is dropped once made, so it is still ahead. Nothing
    /// says that of an alert, which may be about a point already passed.
    fn renew_turn(&mut self, ahead_ms: u64, now_ms: u64) {
        if let Some(waiting) = &mut self.waiting
            && waiting.utterance.topic.is_maneuver()
            && waiting.expires_ms >= ahead_ms
        {
            waiting.expires_ms = now_ms.saturating_add(WAITING_EXPIRES_MS);
        }
    }

    /// Starts what is next in line: urgent speech or a warning still fresh, which soon is of no
    /// use, then a place reached, then a turn or what matters less.
    fn start_next(&mut self, now_ms: u64, ids: &mut EffectIds, effects: &mut Vec<Effect>) {
        let waiting = self
            .waiting
            .take()
            .filter(|waiting| waiting.expires_ms >= now_ms);
        let goes_first = waiting.as_ref().is_some_and(|waiting| {
            waiting.priority == Priority::High || is_warning(&waiting.utterance, waiting.priority)
        });
        if !goes_first && let Some(reached) = self.reached.front().cloned() {
            self.waiting = waiting;
            self.start(reached, Priority::Normal, now_ms, ids, effects);
        } else if let Some(waiting) = waiting {
            self.start(waiting.utterance, waiting.priority, now_ms, ids, effects);
        }
    }

    /// Stops talking and forgets what was waiting.
    pub(crate) fn clear(&mut self, effects: &mut Vec<Effect>) {
        if let Some(current) = self.speaking.take() {
            self.cancel(current.id, effects);
        }
        self.waiting = None;
        self.reached.clear();
    }

    /// Stops and forgets what names a distance or a speed, as when the units change. A turn that
    /// waits is kept, for the caller to make again in the new ones first. Gives the maneuver of
    /// the sentence cut, when it was about one: it was ahead of what waits, so the caller says
    /// it again first, and then calls [`Self::go_on`].
    pub(crate) fn forget_units(&mut self, now_ms: u64, effects: &mut Vec<Effect>) -> Option<Turn> {
        // One too old to say is no reason to leave out the sentence that is cut.
        // A turn does not grow old behind a place reached.
        let age_at = match self.speaking {
            Some(current) if current.topic == Topic::Reached => current.started_ms,
            _ => now_ms,
        };
        self.waiting.take_if(|waiting| {
            let kept = waiting.utterance.topic.is_maneuver() || !waiting.utterance.names_units;
            !kept || waiting.expires_ms < age_at
        });
        let cut = self.speaking.take_if(|current| current.names_units)?;
        self.cancel(cut.id, effects);
        self.renew_turn(now_ms, now_ms);
        cut.topic.maneuver()
    }

    /// Says what is next in line, unless something is being said.
    pub(crate) fn go_on(&mut self, now_ms: u64, ids: &mut EffectIds, effects: &mut Vec<Effect>) {
        if self.speaking.is_none() {
            self.start_next(now_ms, ids, effects);
        }
    }

    /// Stops and forgets what is about a maneuver. Everything else is still said.
    pub(crate) fn drop_maneuvers(
        &mut self,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) {
        self.forget_maneuver();
        if let Some(current) = self.speaking.take_if(|current| current.topic.is_maneuver()) {
            self.cancel(current.id, effects);
            self.start_next(now_ms, ids, effects);
        }
    }

    /// Whether `id` is the sentence being said.
    pub(crate) fn is_saying(&self, id: EffectId) -> bool {
        self.speaking.is_some_and(|current| current.id == id)
    }

    /// Whether `turn` is being told, or waits to be.
    pub(crate) fn tells_of(&self, turn: Turn) -> bool {
        self.waiting_maneuver() == Some(turn)
            || self.speaking.and_then(|current| current.topic.maneuver()) == Some(turn)
    }

    /// Puts other words in the place of the sentence that waits. It keeps its turn and its time.
    pub(crate) fn reword_waiting(&mut self, utterance: Utterance) {
        if let Some(waiting) = &mut self.waiting {
            waiting.utterance = utterance;
        }
    }

    /// Follows the maneuvers of the route to their new places in the list, which `place` gives
    /// for the old ones. False when the one that waits has none and is dropped.
    pub(crate) fn renumber(&mut self, place: impl Fn(usize) -> Option<usize>) -> bool {
        if let Some(current) = &mut self.speaking
            && let Topic::Maneuver(Turn::Route(index)) = current.topic
        {
            current.topic =
                place(index).map_or(Topic::Other, |index| Topic::Maneuver(Turn::Route(index)));
        }
        let Some(Turn::Route(index)) = self.waiting_maneuver() else {
            return true;
        };
        match (place(index), &mut self.waiting) {
            (Some(index), Some(waiting)) => {
                waiting.utterance.topic = Topic::Maneuver(Turn::Route(index));
            }
            _ => self.waiting = None,
        }
        self.waiting.is_some()
    }

    /// The maneuver the sentence that waits its turn is about.
    pub(crate) fn waiting_maneuver(&self) -> Option<Turn> {
        self.waiting.as_ref()?.utterance.topic.maneuver()
    }

    /// Drops the sentence about a maneuver that waits its turn. False when there is none.
    pub(crate) fn forget_maneuver(&mut self) -> bool {
        self.waiting
            .take_if(|waiting| waiting.utterance.topic.is_maneuver())
            .is_some()
    }

    /// Drops the sentence that waits its turn, unless it is about a maneuver after `last`, which
    /// the driver asked for. False when there is none about a maneuver to drop.
    pub(crate) fn forget_maneuvers_to(&mut self, last: Turn) -> bool {
        self.waiting
            .take_if(|waiting| {
                let about = waiting.utterance.topic.maneuver();
                about.is_some_and(|turn| !turn.is_after(last))
            })
            .is_some()
    }

    fn start(
        &mut self,
        utterance: Utterance,
        priority: Priority,
        now_ms: u64,
        ids: &mut EffectIds,
        effects: &mut Vec<Effect>,
    ) {
        let id = ids.next();
        let Utterance {
            text,
            locale,
            clips,
            topic,
            names_units,
        } = utterance;
        self.speaking = Some(Speaking {
            id,
            priority,
            topic,
            names_units,
            started_ms: now_ms,
        });
        effects.push(Effect::Speak {
            id,
            text,
            locale,
            clips,
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn say(queue: &mut SpeechQueue, ids: &mut EffectIds, now_ms: u64) -> Vec<Effect> {
        say_as(queue, ids, "turn", Priority::Normal, now_ms)
    }

    fn say_as(
        queue: &mut SpeechQueue,
        ids: &mut EffectIds,
        text: &str,
        priority: Priority,
        now_ms: u64,
    ) -> Vec<Effect> {
        let mut effects = Vec::new();
        let utterance = Utterance {
            text: text.to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic: Topic::Other,
            names_units: false,
        };
        queue.say(utterance, priority, now_ms, ids, &mut effects);
        effects
    }

    #[test]
    fn a_turn_behind_a_place_the_platform_lost_is_still_said() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let mut effects = Vec::new();
        let mut take = |text: &str, topic, now_ms| {
            let utterance = Utterance {
                text: text.to_owned(),
                locale: Locale::En,
                clips: Vec::new(),
                topic,
                names_units: false,
            };
            queue.say(utterance, Priority::Normal, now_ms, &mut ids, &mut effects);
        };
        take("stop", Topic::Reached, 0);
        take("turn", Topic::Maneuver(Turn::Route(0)), 1_000);
        // The warning is soon of no use and goes first, the turn right after it.
        let late = SPEAKING_LIMIT_MS + 1;
        take("camera", Topic::Other, late);
        effects.extend(finish(&mut queue, &mut ids, late + WAITING_EXPIRES_MS));

        let said: Vec<&str> = effects
            .iter()
            .filter_map(|effect| match effect {
                Effect::Speak { text, .. } => Some(text.as_str()),
                Effect::Cancel(_) => None,
            })
            .collect();
        assert_eq!(said, ["stop", "camera", "turn"]);
    }

    #[test]
    fn only_a_sentence_said_now_is_reported_as_said() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let mut effects = Vec::new();
        let mut take = |text: &str, priority| {
            let utterance = Utterance {
                text: text.to_owned(),
                locale: Locale::En,
                clips: Vec::new(),
                topic: Topic::Other,
                names_units: false,
            };
            queue.say(utterance, priority, 0, &mut ids, &mut effects)
        };

        assert!(take("speaking", Priority::Normal));
        // One waits and may lose its turn, the other is dropped at once.
        assert!(!take("turn", Priority::Normal));
        assert!(!take("bump", Priority::Low));
    }

    #[test]
    fn recovery_from_a_lost_utterance_says_the_urgent_prompt_first() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        // An urgent prompt is lost by the platform, and another urgent one waits behind it.
        say_as(&mut queue, &mut ids, "lost", Priority::High, 0);
        let waits_at = SPEAKING_LIMIT_MS - 1_000;
        assert_eq!(
            say_as(&mut queue, &mut ids, "wrong way", Priority::High, waits_at),
            Vec::new()
        );
        let recovered = say_as(
            &mut queue,
            &mut ids,
            "turn",
            Priority::Normal,
            waits_at + 2_000,
        );
        assert!(
            matches!(
                recovered.as_slice(),
                [Effect::Cancel(_), Effect::Speak { text, .. }] if text == "wrong way"
            ),
            "{recovered:?}"
        );
        assert_eq!(
            queue
                .waiting
                .map(|waiting| waiting.utterance.text)
                .as_deref(),
            Some("turn")
        );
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

    #[test]
    fn a_turn_that_waits_is_not_given_up_for_an_alert_as_urgent() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let mut effects = Vec::new();
        let utterance = |text: &str, topic| Utterance {
            text: text.to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic,
            names_units: false,
        };
        let normal = Priority::Normal;
        queue.say(
            utterance("first", Topic::Other),
            normal,
            0,
            &mut ids,
            &mut effects,
        );
        queue.say(
            utterance("turn", Topic::Maneuver(Turn::Route(0))),
            normal,
            0,
            &mut ids,
            &mut effects,
        );
        queue.say(
            utterance("camera", Topic::Other),
            normal,
            0,
            &mut ids,
            &mut effects,
        );
        let waiting = |queue: &SpeechQueue| {
            queue
                .waiting
                .as_ref()
                .map(|waiting| waiting.utterance.text.clone())
        };
        assert_eq!(waiting(&queue).as_deref(), Some("turn"));

        // Too old to be said, it holds nothing back.
        let later = WAITING_EXPIRES_MS + 1;
        queue.say(
            utterance("zone", Topic::Other),
            normal,
            later,
            &mut ids,
            &mut effects,
        );
        assert_eq!(waiting(&queue).as_deref(), Some("zone"));
    }

    #[test]
    fn a_reached_place_is_not_replaced_never_grows_old_and_is_said_again_when_cut_off() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let mut effects = Vec::new();
        let utterance = |text: &str, topic| Utterance {
            text: text.to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic,
            names_units: false,
        };
        let normal = Priority::Normal;
        queue.say(
            utterance("first", Topic::Other),
            normal,
            0,
            &mut ids,
            &mut effects,
        );
        let stop = utterance("stop", Topic::Reached);
        queue.say(stop, normal, 0, &mut ids, &mut effects);
        let turn = utterance("turn", Topic::Maneuver(Turn::Route(0)));
        queue.say(turn, normal, 0, &mut ids, &mut effects);
        // Urgent speech cuts off the first sentence and leaves the stop in line.
        let now = utterance("now", Topic::Maneuver(Turn::Route(0)));
        queue.say(now, Priority::High, 0, &mut ids, &mut effects);

        let later = WAITING_EXPIRES_MS + 1;
        let speaking = queue.speaking.map(|current| current.id).unwrap();
        let mut said = Vec::new();
        assert!(queue.finished(speaking, later, &mut ids, &mut said));
        assert!(
            matches!(said.as_slice(), [Effect::Speak { text, .. }] if text == "stop"),
            "{said:?}"
        );
        let mut after = Vec::new();
        let urgent = utterance("wrong way", Topic::Other);
        queue.say(urgent, Priority::High, later, &mut ids, &mut after);
        assert!(
            matches!(
                after.as_slice(),
                [Effect::Cancel(_), Effect::Speak { text, .. }] if text == "wrong way"
            ),
            "{after:?}"
        );
        let again = finish(&mut queue, &mut ids, later);
        assert!(
            matches!(again.as_slice(), [Effect::Speak { text, .. }] if text == "stop"),
            "{again:?}"
        );
        // Told to the end, it is not said a third time.
        assert_eq!(finish(&mut queue, &mut ids, later), Vec::new());
    }

    #[test]
    fn a_lost_utterance_does_not_take_a_reached_place_with_it() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let mut effects = Vec::new();
        say(&mut queue, &mut ids, 0);
        let stop = Utterance {
            text: "stop".to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic: Topic::Reached,
            names_units: false,
        };
        queue.say(stop, Priority::Normal, 0, &mut ids, &mut effects);

        let late = say(&mut queue, &mut ids, SPEAKING_LIMIT_MS + 1);

        assert!(
            matches!(
                late.as_slice(),
                [Effect::Cancel(_), Effect::Speak { text, .. }] if text == "turn"
            ),
            "{late:?}"
        );
        // A fresh warning goes before the place here too, as in the line.
        let next = finish(&mut queue, &mut ids, SPEAKING_LIMIT_MS + 2_000);
        assert!(
            matches!(next.as_slice(), [Effect::Speak { text, .. }] if text == "stop"),
            "{next:?}"
        );
    }

    fn say_about(
        queue: &mut SpeechQueue,
        ids: &mut EffectIds,
        text: &str,
        topic: Topic,
        priority: Priority,
        now_ms: u64,
    ) -> Vec<Effect> {
        let mut effects = Vec::new();
        let utterance = Utterance {
            text: text.to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic,
            names_units: false,
        };
        queue.say(utterance, priority, now_ms, ids, &mut effects);
        effects
    }

    fn finish(queue: &mut SpeechQueue, ids: &mut EffectIds, now_ms: u64) -> Vec<Effect> {
        let mut effects = Vec::new();
        let speaking = queue.speaking.map(|current| current.id).unwrap();
        assert!(queue.finished(speaking, now_ms, ids, &mut effects));
        effects
    }

    /// "first" being said at 0, with a stop and a turn queued behind it.
    fn a_stop_and_a_turn_queued() -> (SpeechQueue, EffectIds) {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        for (text, topic) in [
            ("first", Topic::Other),
            ("stop", Topic::Reached),
            ("turn", Topic::Maneuver(Turn::Route(0))),
        ] {
            say_about(&mut queue, &mut ids, text, topic, Priority::Normal, 0);
        }
        (queue, ids)
    }

    #[test]
    fn a_turn_does_not_grow_old_while_a_reached_place_goes_ahead_of_it() {
        let (mut queue, mut ids) = a_stop_and_a_turn_queued();
        let stop = finish(&mut queue, &mut ids, 4_000);
        assert!(
            matches!(stop.as_slice(), [Effect::Speak { text, .. }] if text == "stop"),
            "{stop:?}"
        );

        let turn = finish(&mut queue, &mut ids, 7_000);

        assert!(
            matches!(turn.as_slice(), [Effect::Speak { text, .. }] if text == "turn"),
            "{turn:?}"
        );
    }

    #[test]
    fn a_turn_held_behind_a_reached_place_is_not_given_up_for_a_later_alert() {
        let (mut queue, mut ids) = a_stop_and_a_turn_queued();
        finish(&mut queue, &mut ids, 4_000);

        let later = WAITING_EXPIRES_MS + 1_000;
        say_about(
            &mut queue,
            &mut ids,
            "camera",
            Topic::Other,
            Priority::Normal,
            later,
        );

        assert_eq!(
            queue
                .waiting
                .map(|waiting| waiting.utterance.text)
                .as_deref(),
            Some("turn")
        );
    }

    #[test]
    fn recovery_says_an_urgent_prompt_before_a_reached_place() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        say(&mut queue, &mut ids, 0);
        say_about(
            &mut queue,
            &mut ids,
            "stop",
            Topic::Reached,
            Priority::Normal,
            0,
        );

        let late = SPEAKING_LIMIT_MS + 1;
        let said = say_as(&mut queue, &mut ids, "wrong way", Priority::High, late);

        assert!(
            matches!(
                said.as_slice(),
                [Effect::Cancel(_), Effect::Speak { text, .. }] if text == "wrong way"
            ),
            "{said:?}"
        );
        assert_eq!(queue.reached.len(), 1);
    }

    #[test]
    fn a_reached_place_said_in_recovery_takes_no_waiting_prompt_away() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        say(&mut queue, &mut ids, 0);
        let waits_at = SPEAKING_LIMIT_MS - 1_000;
        say_as(&mut queue, &mut ids, "camera", Priority::Normal, waits_at);

        let late = SPEAKING_LIMIT_MS + 1;
        let said = say_about(
            &mut queue,
            &mut ids,
            "stop",
            Topic::Reached,
            Priority::Normal,
            late,
        );

        assert!(
            matches!(
                said.as_slice(),
                [Effect::Cancel(_), Effect::Speak { text, .. }] if text == "camera"
            ),
            "{said:?}"
        );
        assert_eq!(queue.reached.len(), 1);
    }

    /// A prompt that names a distance or a speed, or one that does not.
    fn prompt(text: &str, topic: Topic, names_units: bool) -> Utterance {
        Utterance {
            text: text.to_owned(),
            locale: Locale::En,
            clips: Vec::new(),
            topic,
            names_units,
        }
    }

    #[test]
    fn a_change_of_units_cuts_only_what_names_them() {
        for (said_names, waits_names) in
            [(false, false), (false, true), (true, false), (true, true)]
        {
            let mut queue = SpeechQueue::default();
            let mut ids = EffectIds::default();
            let mut effects = Vec::new();
            let said = prompt("back on route", Topic::Other, said_names);
            let waits = prompt("turn", Topic::Maneuver(Turn::Route(1)), waits_names);
            queue.say(said, Priority::Normal, 0, &mut ids, &mut effects);
            queue.say(waits, Priority::Normal, 0, &mut ids, &mut effects);
            effects.clear();

            assert_eq!(queue.forget_units(1_000, &mut effects), None);
            queue.go_on(1_000, &mut ids, &mut effects);

            assert_eq!(!effects.is_empty(), said_names, "{effects:?}");
            let turn_said = effects
                .iter()
                .any(|effect| matches!(effect, Effect::Speak { text, .. } if text == "turn"));
            // The turn waits on: its words are made again before this.
            assert_eq!(turn_said, said_names);
            assert_eq!(queue.waiting.is_some(), !said_names);
        }
    }

    #[test]
    fn a_reached_place_being_said_is_not_cut_when_the_units_change() {
        let (mut queue, mut ids) = a_stop_and_a_turn_queued();
        finish(&mut queue, &mut ids, 1_000);

        let mut effects = Vec::new();
        assert_eq!(queue.forget_units(2_000, &mut effects), None);
        queue.go_on(2_000, &mut ids, &mut effects);

        assert_eq!(effects, Vec::new());
        assert!(queue.speaking.is_some());
    }

    #[test]
    fn an_alert_grows_old_behind_a_reached_place() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let normal = Priority::Normal;
        say_about(&mut queue, &mut ids, "stop", Topic::Reached, normal, 0);
        say_about(&mut queue, &mut ids, "camera", Topic::Other, normal, 0);

        let after = finish(&mut queue, &mut ids, WAITING_EXPIRES_MS + 1);

        assert_eq!(after, Vec::new());
    }

    #[test]
    fn a_turn_further_ahead_is_kept_when_the_one_before_it_is_made() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        say(&mut queue, &mut ids, 0);
        let asked = Topic::Maneuver(Turn::Route(3));
        say_about(
            &mut queue,
            &mut ids,
            "after next",
            asked,
            Priority::Normal,
            0,
        );

        assert!(!queue.forget_maneuvers_to(Turn::Route(2)));
        assert!(queue.forget_maneuvers_to(Turn::Route(3)));
    }

    #[test]
    fn a_turn_outlives_an_urgent_warning_that_cuts_a_reached_place() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let normal = Priority::Normal;
        say_about(&mut queue, &mut ids, "stop", Topic::Reached, normal, 0);
        say_about(
            &mut queue,
            &mut ids,
            "turn",
            Topic::Maneuver(Turn::Route(0)),
            normal,
            0,
        );
        let urgent = Priority::High;
        say_about(&mut queue, &mut ids, "camera", Topic::Other, urgent, 1_000);

        let mut said = Vec::new();
        for now_ms in [2_000, 4_000] {
            for effect in finish(&mut queue, &mut ids, now_ms) {
                if let Effect::Speak { text, .. } = effect {
                    said.push(text);
                }
            }
        }
        assert_eq!(said, ["stop", "turn"]);
    }

    #[test]
    fn a_fresh_warning_is_said_before_a_reached_place_that_waits() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let normal = Priority::Normal;
        say(&mut queue, &mut ids, 0);
        say_about(&mut queue, &mut ids, "stop", Topic::Reached, normal, 0);
        say_about(&mut queue, &mut ids, "camera", Topic::Other, normal, 0);

        for expected in ["camera", "stop"] {
            let said = finish(&mut queue, &mut ids, 1_000);
            assert!(
                matches!(said.as_slice(), [Effect::Speak { text, .. }] if text == expected),
                "{said:?}"
            );
        }
    }

    #[test]
    fn a_turn_keeps_its_time_when_an_urgent_warning_cuts_a_long_reached_place() {
        let (mut queue, mut ids) = a_stop_and_a_turn_queued();
        finish(&mut queue, &mut ids, 4_000);
        // The turn was fresh when the stop went ahead of it, and is past its first time by now.
        let cut_at = WAITING_EXPIRES_MS + 1_000;
        let urgent = Priority::High;
        say_about(
            &mut queue,
            &mut ids,
            "wrong way",
            Topic::Other,
            urgent,
            cut_at,
        );

        for (expected, now_ms) in [("stop", cut_at + 2_000), ("turn", cut_at + 4_000)] {
            let said = finish(&mut queue, &mut ids, now_ms);
            assert!(
                matches!(said.as_slice(), [Effect::Speak { text, .. }] if text == expected),
                "{said:?}"
            );
        }
    }

    #[test]
    fn a_turn_too_old_to_say_does_not_stand_for_the_one_cut_by_new_units() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let turn = Topic::Maneuver(Turn::Route(0));
        for text in ["turn", "again"] {
            say_about(&mut queue, &mut ids, text, turn, Priority::Normal, 0);
        }
        queue.speaking.as_mut().unwrap().names_units = true;

        let cut = queue.forget_units(WAITING_EXPIRES_MS + 1, &mut Vec::new());

        assert_eq!(cut, Some(Turn::Route(0)));
        assert!(!queue.tells_of(Turn::Route(0)));
    }

    #[test]
    fn a_turn_said_again_in_new_units_goes_behind_a_reached_place() {
        let mut queue = SpeechQueue::default();
        let mut ids = EffectIds::default();
        let turn = Topic::Maneuver(Turn::Route(0));
        say_about(&mut queue, &mut ids, "turn", turn, Priority::Normal, 0);
        say_about(
            &mut queue,
            &mut ids,
            "stop",
            Topic::Reached,
            Priority::Normal,
            0,
        );
        queue.speaking.as_mut().unwrap().names_units = true;
        queue.forget_units(1_000, &mut Vec::new());

        let first = say_about(&mut queue, &mut ids, "again", turn, Priority::Normal, 1_000);
        let then = finish(&mut queue, &mut ids, 3_000);

        assert!(
            matches!(first.as_slice(), [Effect::Speak { text, .. }] if text == "stop"),
            "{first:?}"
        );
        assert!(
            matches!(then.as_slice(), [Effect::Speak { text, .. }] if text == "again"),
            "{then:?}"
        );
    }

    #[test]
    fn new_units_keep_the_turn_that_waits_behind_a_reached_place() {
        let (mut queue, mut ids) = a_stop_and_a_turn_queued();
        finish(&mut queue, &mut ids, 4_000);

        queue.forget_units(WAITING_EXPIRES_MS + 1_000, &mut Vec::new());
        let turn = finish(&mut queue, &mut ids, WAITING_EXPIRES_MS + 2_000);

        assert!(
            matches!(turn.as_slice(), [Effect::Speak { text, .. }] if text == "turn"),
            "{turn:?}"
        );
    }
}
