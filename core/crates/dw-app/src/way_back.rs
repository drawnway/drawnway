//! When a driver who left the line is led back, and how often the road service is asked.
//!
//! The core asks for nothing itself: [`crate::Model::way_back_due`] is state the platform
//! reads after each step, as with the points around a drive with no route. It answers with
//! [`crate::Input::WayBackAsked`] and then with a path, a route or an error.

/// The least time between two requests, and the wait after a first error before it doubles.
const LEAST_WAIT_MS: u64 = 10_000;
/// The wait after a new route came. A driver who missed its first turn needs another one now.
const NEW_ROUTE_WAIT_MS: u64 = 3_000;
const MOST_WAIT_MS: u64 = 60_000;
/// Past this many doublings the wait is at its longest.
const MOST_DOUBLINGS: u32 = 3;
/// After this many ways ignored in a row the driver is going their own way.
const MOST_IGNORED: u32 = 3;
/// A request the platform never answered for stops counting as under way after this.
const ANSWER_LIMIT_MS: u64 = 60_000;
/// How long the driver may wait to hear they left the line, so that one sentence can also
/// say they are led back. Without an answer by then they hear the first part alone.
const SENTENCE_WAIT_MS: u64 = 4_000;
/// A new route left before this much of it was driven was not followed.
const FOLLOWED_M: f64 = 300.0;
/// The driver is told again of leaving only after this much of the route: said at each of several wrong
/// turns in a row it only annoys.
const TOLD_AGAIN_M: f64 = 300.0;

/// What is done when the driver leaves the line.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum WayBackMode {
    /// A way back is asked for at once.
    #[default]
    Automatic,
    /// Only when the driver taps the button.
    Ask,
    /// Nothing is asked for: the line is pointed at, with its distance.
    Never,
}

/// What the driver was told of having left the line.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
enum Word {
    /// The screen shows it, or they did not leave it.
    #[default]
    Told,
    /// They were told aloud.
    Heard,
    /// The sentence waits since then, in milliseconds, for the way back.
    Waits(u64),
    /// They left again too soon to be told once more. The screen shows it.
    Spared,
}

/// The requests for a way back on one trip.
#[derive(Debug, Clone, Default)]
pub(crate) struct Rejoining {
    asked_ms: Option<u64>,
    waiting: bool,
    /// Errors in a row.
    errors: u32,
    /// Ways back in a row the driver did not take.
    ignored: u32,
    due: bool,
    word: Word,
    /// How far the trip had gone when a new route took the place of the one left.
    rerouted_at_m: Option<f64>,
    /// The shorter wait of a driver whose last request brought the route now under the trip.
    route_wait_ms: Option<u64>,
    /// The driver left the line for a charger: the way asked for leads there, and nothing is
    /// said about leaving.
    to_charger: bool,
    /// How far the trip had gone when the driver last came back to the line, or got another route.
    back_at_m: Option<f64>,
}

impl Rejoining {
    /// Starts or ends the way to a charger. Either way the next request is due at once.
    pub(crate) fn set_to_charger(&mut self, on: bool) {
        self.to_charger = on;
        self.asked_ms = None;
        self.waiting = false;
        self.errors = 0;
        self.ignored = 0;
        self.word = Word::Told;
    }

    fn wait_ms(&self) -> u64 {
        // One turn missed, not a driver who goes their own way.
        if let Some(wait) = self.route_wait_ms.filter(|_| self.ignored <= 1) {
            return wait;
        }
        (LEAST_WAIT_MS << self.errors.min(MOST_DOUBLINGS)).min(MOST_WAIT_MS)
    }

    pub(crate) fn may_ask(&self, now_ms: u64) -> bool {
        let since = self.asked_ms.map(|asked| now_ms.saturating_sub(asked));
        let under_way = self.waiting && since.is_some_and(|since| since < ANSWER_LIMIT_MS);
        self.ignored < MOST_IGNORED
            && !under_way
            && since.is_none_or(|since| since >= self.wait_ms())
    }

    /// The driver left the line, `driven_m` into the trip. True when nothing is to be said of it now:
    /// they were told a moment ago, or the sentence waits for the way back, which `leads` tells that one is asked for at once and then followed.
    pub(crate) fn left(&mut self, now_ms: u64, driven_m: f64, leads: bool) -> bool {
        if let Some(from) = self.rerouted_at_m.take() {
            let followed = driven_m - from >= FOLLOWED_M;
            self.ignored = if followed { 0 } else { self.ignored + 1 };
        }
        if self.to_charger {
            self.word = Word::Told;
            return true;
        }
        let again = self
            .back_at_m
            .take()
            .is_some_and(|from| driven_m - from < TOLD_AGAIN_M);
        if again {
            self.word = Word::Spared;
            return true;
        }
        let holds = leads && self.errors == 0 && self.may_ask(now_ms);
        self.word = if holds {
            Word::Waits(now_ms)
        } else {
            Word::Told
        };
        holds
    }

    /// It was spoken that the driver left the line, or is led back to it.
    pub(crate) fn heard(&mut self) {
        self.word = Word::Heard;
    }

    /// The next leaving is spared the voice only after one that was spoken, or was spared itself.
    fn count_told(&mut self, driven_m: f64) {
        if matches!(self.word, Word::Heard | Word::Spared) {
            self.back_at_m = Some(driven_m);
        }
    }

    /// The driver is on the line again. True when they were told they had left it, if only on the screen.
    pub(crate) fn back(&mut self, driven_m: f64) -> bool {
        // On a new route the count goes on until enough of it was driven. See [`Self::left`].
        if self.rerouted_at_m.is_none() {
            self.ignored = 0;
        }
        self.count_told(driven_m);
        matches!(std::mem::take(&mut self.word), Word::Told | Word::Heard)
    }

    pub(crate) fn asked(&mut self, now_ms: u64) {
        self.asked_ms = Some(now_ms);
        self.waiting = true;
        self.route_wait_ms = None;
        self.due = false;
    }

    /// A way back came. True when the driver was not told yet that they left the line.
    pub(crate) fn answered(&mut self) -> bool {
        self.waiting = false;
        self.errors = 0;
        let waited = matches!(self.word, Word::Waits(_));
        self.hush();
        waited
    }

    /// Whether a request made for this route has had no answer yet.
    pub(crate) const fn is_waiting(&self) -> bool {
        self.waiting
    }

    /// No way back came. It is an error only while the driver still needs one, and once for
    /// each request: none counts for a route that is no longer under the trip.
    pub(crate) fn failed(&mut self, needed: bool) {
        let waited = std::mem::take(&mut self.waiting);
        if needed && waited {
            self.errors = self.errors.saturating_add(1);
        }
    }

    pub(crate) fn ignored(&mut self) {
        self.ignored = self.ignored.saturating_add(1);
    }

    /// Another route is under the trip. One `rerouted` that answers a request goes on with the count of
    /// ways ignored; one the driver chose starts anew.
    pub(crate) fn route_changed(&mut self, now_ms: u64, driven_m: f64, rerouted: bool) -> bool {
        let answers = rerouted
            && self.waiting
            && self
                .asked_ms
                .is_some_and(|asked| now_ms.saturating_sub(asked) <= ANSWER_LIMIT_MS);
        if answers {
            self.answered();
            self.route_wait_ms = Some(NEW_ROUTE_WAIT_MS);
            self.rerouted_at_m = Some(driven_m);
            self.count_told(driven_m);
            self.word = Word::Told;
        } else {
            *self = Self::default();
        }
        self.due = false;
        answers
    }

    /// The choice of the driver is about leaving the line by mistake. For a charger they asked to be led.
    const fn mode(&self, chosen: WayBackMode) -> WayBackMode {
        if self.to_charger {
            WayBackMode::Automatic
        } else {
            chosen
        }
    }

    /// Works out whether a request is due. `needed` is a driver off the line with no way back.
    pub(crate) fn judge(&mut self, now_ms: u64, needed: bool, mode: WayBackMode) {
        self.due = needed && self.mode(mode) == WayBackMode::Automatic && self.may_ask(now_ms);
    }

    pub(crate) const fn is_due(&self) -> bool {
        self.due
    }

    /// Whether the driver has waited long enough to be told only that they left the line.
    pub(crate) fn tell_left(&mut self, now_ms: u64) -> bool {
        let Word::Waits(since) = self.word else {
            return false;
        };
        let long = self.errors > 0 || now_ms.saturating_sub(since) >= SENTENCE_WAIT_MS;
        if long {
            self.word = Word::Told;
        }
        long
    }

    /// Nothing is left to say of having left the line, as when the trip pauses.
    pub(crate) fn hush(&mut self) {
        if let Word::Waits(_) = self.word {
            self.word = Word::Told;
        }
    }

    /// Whether the driver is offered a button to ask with, when they need a way back.
    pub(crate) fn offers(&self, mode: WayBackMode) -> bool {
        match self.mode(mode) {
            WayBackMode::Automatic => self.ignored >= MOST_IGNORED || self.errors > 0,
            WayBackMode::Ask => true,
            WayBackMode::Never => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The seconds at which a request is due for a driver who stays off the line, when each
    /// request ends with `answer`.
    fn asked_at(seconds: u64, mode: WayBackMode, answer: fn(&mut Rejoining)) -> Vec<u64> {
        let mut rejoining = Rejoining::default();
        let mut asked = Vec::new();
        for second in 0..seconds {
            rejoining.judge(second * 1_000, true, mode);
            if rejoining.is_due() {
                asked.push(second);
                rejoining.asked(second * 1_000);
                answer(&mut rejoining);
            }
        }
        asked
    }

    #[test]
    fn after_errors_the_wait_doubles_up_to_a_minute() {
        let asked = asked_at(250, WayBackMode::Automatic, |r| r.failed(true));
        assert_eq!(asked, [0, 20, 60, 120, 180, 240]);
    }

    #[test]
    fn after_three_ways_ignored_it_stops_and_offers_the_button() {
        let ignore = |r: &mut Rejoining| {
            r.answered();
            r.ignored();
        };
        assert_eq!(asked_at(600, WayBackMode::Automatic, ignore), [0, 10, 20]);

        let mut stopped = Rejoining::default();
        (0..3).for_each(|_| stopped.ignored());
        assert!(stopped.offers(WayBackMode::Automatic));
        stopped.back(0.0);
        assert!(!stopped.offers(WayBackMode::Automatic));
    }

    #[test]
    fn a_new_route_left_at_once_counts_as_ignored() {
        let mut rejoining = Rejoining::default();
        for turn in 0..3_u32 {
            let driven = f64::from(turn) * 100.0;
            rejoining.left(0, driven, false);
            rejoining.asked(0);
            assert!(rejoining.route_changed(0, driven, true));
        }
        rejoining.left(100_000, 300.0, false);
        rejoining.judge(100_000, true, WayBackMode::Automatic);
        assert!(!rejoining.is_due());

        // One that was followed starts the count over.
        rejoining.rerouted_at_m = Some(300.0);
        rejoining.left(200_000, 5_000.0, false);
        rejoining.judge(200_000, true, WayBackMode::Automatic);
        assert!(rejoining.is_due());
    }

    #[test]
    fn a_turn_missed_on_a_new_route_brings_another_one_within_seconds() {
        let mut rejoining = Rejoining::default();
        rejoining.asked(1_000);
        assert!(rejoining.route_changed(2_000, 0.0, true));
        rejoining.left(4_500, 60.0, false);
        rejoining.judge(4_500, true, WayBackMode::Automatic);
        assert!(rejoining.is_due());
        // That request brings nothing: the service is not asked again so soon.
        rejoining.asked(4_500);
        rejoining.answered();
        rejoining.judge(8_000, true, WayBackMode::Automatic);
        assert!(!rejoining.is_due());
    }

    #[test]
    fn only_a_new_route_soon_after_a_request_answers_it() {
        let mut rejoining = Rejoining::default();
        rejoining.asked(1_000);
        assert!(!rejoining.route_changed(1_001 + ANSWER_LIMIT_MS, 0.0, true));
        // The driver left out a stop meanwhile, which says nothing of the way back.
        rejoining.asked(1_000);
        assert!(!rejoining.route_changed(2_000, 0.0, false));
        rejoining.asked(1_000);
        assert!(rejoining.route_changed(1_000 + ANSWER_LIMIT_MS, 0.0, true));
    }

    #[test]
    fn going_to_a_charger_leaving_the_line_is_not_told_and_a_way_is_asked_for_at_once() {
        let mut rejoining = Rejoining::default();
        rejoining.asked(1_000);
        rejoining.failed(true);
        rejoining.set_to_charger(true);
        assert!(rejoining.left(2_000, 0.0, true));
        assert!(!rejoining.tell_left(60_000));
        rejoining.judge(2_000, true, WayBackMode::Automatic);
        assert!(rejoining.is_due());
        rejoining.asked(2_000);
        assert!(!rejoining.answered());
    }
}
