use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Nearby, Seconds};
use dw_route::{Maneuver, ManeuverKind, Modifier, RoadLimits, Route};

use crate::arrival::Outlook;
use crate::missed::Missed;
use crate::way_back::WayBack;
use crate::{Fix, RouteKind, Stage};

/// A fork this close to a turn that is gone has taken its place.
const RETOLD_M: f64 = 20.0;

/// Which way a maneuver goes: below zero to the left, above to the right.
const fn side(maneuver: &Maneuver) -> Option<i8> {
    match maneuver.modifier {
        None => None,
        Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => Some(-1),
        Some(Modifier::Straight) => Some(0),
        Some(Modifier::SlightRight | Modifier::Right | Modifier::SharpRight) => Some(1),
        Some(Modifier::UTurn) => Some(2),
    }
}

/// How much the position along the route can be trusted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Confidence {
    High,
    /// Fixes are being ignored, or a jump along the route is waiting to be confirmed.
    Low,
}

/// Where the driver is on the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Cursor {
    pub along: Meters,
    /// The position on the route line.
    pub snapped: LatLng,
    /// The direction of the route at that position.
    pub bearing: Bearing,
    pub speed: Kph,
    /// Position in the route's list of the next maneuver ahead.
    pub next_maneuver: usize,
    pub confidence: Confidence,
}

/// Where the vehicle is taken to be while no position comes, in a tunnel or between tall
/// buildings: further along the route, at the speed it was last seen with, which fades. It is
/// for the screen only. Nothing is said and nothing is counted from it. The same shape says
/// where a moving vehicle will be a moment after a position, for a map that glides there.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Estimate {
    pub along: Meters,
    pub position: LatLng,
    /// The direction of the route there.
    pub bearing: Bearing,
}

/// What an estimate starts from: the last position believed on the route, its speed and how
/// long after the position before it came.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct CoastFrom {
    pub along: f64,
    pub speed_mps: f64,
    pub gap_s: f64,
}

/// Whether the driver is on the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Deviation {
    OnRoute,
    /// Beyond the threshold, not yet for long enough to say so.
    Leaving {
        fixes: u32,
    },
    OffRoute,
}

/// A jump along the route that is waiting for more fixes before it is believed.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct PendingJump {
    pub along: f64,
    pub confirmations: u32,
}

/// The time left as it was last worked out.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct TimeLeft {
    pub seconds: f64,
    /// The time of the fix it was worked out at.
    pub at_ms: u64,
    /// Something new is known: it is due at the next position, without waiting for the hold.
    pub stale: bool,
}

/// Whether the trip was followed from where it began.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum Beginning {
    Seen,
    /// It goes on with a trip the app was closed on.
    Unseen,
}

/// A place on one route is on another when that passes this close to it.
const SAME_PLACE_M: f64 = 15.0;

/// No instruction takes longer than this to say: more is a mistake in the measure.
const LONGEST_SENTENCE_S: f64 = 12.0;

/// The state of one drive along one route. Small on purpose: the geometry lives in the route.
#[derive(Debug, Clone)]
pub struct Trip {
    pub(crate) route: Arc<Route>,
    pub(crate) kind: RouteKind,
    pub(crate) cursor: Option<Cursor>,
    pub(crate) deviation: Deviation,
    pub(crate) last_fix: Option<Fix>,
    /// Where the vehicle was last seen. Unlike `last_fix` it is never dropped: it is what
    /// is drawn, and an old place beats a jump back to a line the driver left.
    pub(crate) seen_at: Option<LatLng>,
    /// On a trip straight to a place, where the vehicle was when distance was last added.
    pub(crate) driven_from: Option<LatLng>,
    /// Where the step the course is measured over began.
    pub(crate) course_from: Option<LatLng>,
    /// The way the vehicle moves over the ground, from its own positions.
    pub(crate) course: Option<Bearing>,
    /// Where an estimate would start from, while the last position allows one.
    pub(crate) coast_from: Option<CoastFrom>,
    pub(crate) estimate: Option<Estimate>,
    /// The last course known, for drawing only. It outlives a break in which the course is
    /// forgotten: nothing is decided from it, and a vehicle that stays where it was seen
    /// must not turn on the map with no new position.
    pub(crate) drawn_course: Option<Bearing>,
    /// The direction of the nearest point of the line from the last position.
    pub(crate) back_toward: Option<Bearing>,
    /// On a trip straight to a place, the smallest distance mark already passed.
    pub(crate) mark_passed_m: Option<f64>,
    /// On a trip straight to a place, the nearest the driver came to it.
    pub(crate) closest_m: Option<f64>,
    /// The driver was told they are moving away, and has not come nearer than before since.
    pub(crate) told_moving_away: bool,
    pub(crate) rejected_in_a_row: u32,
    pub(crate) pending_jump: Option<PendingJump>,
    pub(crate) reversing_since_ms: Option<u64>,
    /// How far back along the route the vehicle went since then.
    pub(crate) reversed_m: f64,
    pub(crate) wrong_way_reported: bool,
    pub(crate) progress_m: f64,
    /// The furthest place on the route a believed position reached, for telling a slow
    /// vehicle that gets somewhere from a receiver thrown forward and back.
    pub(crate) reached_along: Option<f64>,
    pub(crate) arrived: bool,
    /// How far along the route each stop on the way is, and how many are behind.
    pub(crate) stops: Vec<f64>,
    pub(crate) next_stop: usize,
    /// The turns of the route the driver missed on earlier trips.
    pub(crate) missed: Missed,
    /// The last stage announced, and for which maneuver.
    pub(crate) announced: Option<(usize, Stage)>,
    /// A maneuver of the route and how many seconds it takes to say what to do there.
    pub(crate) sentence: Option<(usize, f64)>,
    /// The speed shown, in meters per second, smoothed over the last readings.
    pub(crate) shown_speed_mps: Option<f64>,
    /// The reading before this one, as the receiver gave it. The top speed is taken from two
    /// readings in a row.
    pub(crate) last_speed_mps: Option<f64>,
    /// The driver's usual speed while moving, in meters per second.
    pub(crate) pace_mps: Option<f64>,
    /// How far beside the route line the last position was, in meters.
    pub(crate) lateral_m: f64,
    /// How many positions in a row were beside the route, going another way and further from it.
    pub(crate) turned_away: u32,
    /// The highest speed shown during the trip, in meters per second.
    pub(crate) top_speed_mps: f64,
    pub(crate) time_left: Option<TimeLeft>,
    /// What the time left is worked out from, with what it is worked out of: the limits of
    /// the roads and the lights along the route.
    pub(crate) outlook: Option<Outlook>,
    pub(crate) limits: Option<Arc<RoadLimits>>,
    pub(crate) lights: Vec<f64>,
    /// How fast the driver goes against what the limits lead to expect.
    pub(crate) pace_ratio: f64,
    /// How far along the route the driver last was while on it.
    pub(crate) left_at: Option<f64>,
    /// The furthest place along the line the driver told is closed.
    pub(crate) closed_at: Option<f64>,
    /// The same, but none since the last break: a turn passed meanwhile was not missed.
    pub(crate) followed_to: Option<f64>,
    pub(crate) beginning: Beginning,
    /// The path back to the line, while the driver is off it and one is held.
    pub(crate) way_back: Option<WayBack>,
    /// How far along the route the last way back asked for was to join it.
    pub(crate) asked_join: Option<f64>,
    /// The one asked for before it at the same leaving, which that request was to better.
    pub(crate) asked_before: Option<f64>,
    /// The time of the first fix the trip accepted.
    pub(crate) started_ms: Option<u64>,
    /// The time of the last fix the trip accepted. Unlike `last_fix` it is never dropped.
    pub(crate) latest_ms: Option<u64>,
    /// The distance driven forward along the route: only what went past `furthest_along`.
    pub(crate) driven_m: f64,
    /// The farthest place along the route reached since the last jump.
    pub(crate) furthest_along: Option<f64>,
    /// Buffers for the search around each fix, kept so that a fix allocates nothing.
    pub(crate) nearby: Nearby,
    /// On a trip straight to a place: how far the place is from the last position, in
    /// meters, and in which direction.
    pub(crate) to_place: Option<(f64, Bearing)>,
}

impl Trip {
    #[must_use]
    pub fn new(route: Arc<Route>, kind: RouteKind) -> Self {
        let stops = route
            .maneuvers()
            .iter()
            .filter(|maneuver| maneuver.kind == ManeuverKind::Stop)
            .map(|maneuver| maneuver.at.get())
            .collect();
        Self {
            stops,
            next_stop: 0,
            route,
            kind,
            cursor: None,
            deviation: Deviation::OnRoute,
            last_fix: None,
            seen_at: None,
            driven_from: None,
            course_from: None,
            course: None,
            drawn_course: None,
            coast_from: None,
            estimate: None,
            back_toward: None,
            mark_passed_m: None,
            closest_m: None,
            told_moving_away: false,
            rejected_in_a_row: 0,
            pending_jump: None,
            reversing_since_ms: None,
            reversed_m: 0.0,
            wrong_way_reported: false,
            progress_m: 0.0,
            reached_along: None,
            arrived: false,
            missed: Missed::default(),
            announced: None,
            sentence: None,
            shown_speed_mps: None,
            last_speed_mps: None,
            pace_mps: None,
            lateral_m: 0.0,
            turned_away: 0,
            top_speed_mps: 0.0,
            time_left: None,
            outlook: None,
            limits: None,
            lights: Vec::new(),
            pace_ratio: 1.0,
            left_at: None,
            closed_at: None,
            followed_to: None,
            beginning: Beginning::Seen,
            way_back: None,
            asked_join: None,
            asked_before: None,
            started_ms: None,
            latest_ms: None,
            driven_m: 0.0,
            furthest_along: None,
            nearby: Nearby::default(),
            to_place: None,
        }
    }

    /// The trip as one that goes on after the app was closed on the way.
    #[must_use]
    pub fn taken_up(mut self) -> Self {
        self.beginning = Beginning::Unseen;
        self
    }

    #[must_use]
    pub fn route(&self) -> &Arc<Route> {
        &self.route
    }

    #[must_use]
    pub fn kind(&self) -> RouteKind {
        self.kind
    }

    /// The position on the route, once a first fix has been matched.
    #[must_use]
    pub fn cursor(&self) -> Option<&Cursor> {
        self.cursor.as_ref()
    }

    #[must_use]
    pub fn deviation(&self) -> Deviation {
        self.deviation
    }

    /// The stops on the way still ahead.
    #[must_use]
    pub fn stops_left(&self) -> usize {
        self.stops.len().saturating_sub(self.next_stop)
    }

    /// Which maneuver of `route` tells what the one at `index` told: the same one, or the fork
    /// that took its place.
    #[must_use]
    pub fn retold(&self, index: usize, route: &Route) -> Option<usize> {
        let before = self.route.maneuvers().get(index)?;
        let away = |maneuver: &Maneuver| (maneuver.at.get() - before.at.get()).abs();
        let maneuvers = || route.maneuvers().iter().enumerate();
        maneuvers()
            .find(|(_, maneuver)| maneuver.at == before.at && maneuver.kind == before.kind)
            .or_else(|| {
                maneuvers()
                    .filter(|(_, maneuver)| {
                        maneuver.kind == ManeuverKind::Fork && away(maneuver) <= RETOLD_M
                    })
                    .min_by(|a, b| away(a.1).total_cmp(&away(b.1)))
            })
            .map(|(index, _)| index)
    }

    /// Goes on along `route`, the same line with other maneuvers, as when the junctions of the
    /// map become known during the drive. What was already announced is not said again unless
    /// it now goes another way, and what was already passed does not come back.
    pub(crate) fn retell(&mut self, route: Arc<Route>) {
        // The places in the list may have moved.
        self.sentence = None;
        self.announced = self.announced.and_then(|(index, stage)| {
            let now = self.retold(index, &route)?;
            let said = self.route.maneuvers().get(index)?;
            let same_way = side(said) == side(route.maneuvers().get(now)?);
            same_way.then_some((now, stage))
        });
        let still_ahead = self
            .cursor
            .and_then(|cursor| self.retold(cursor.next_maneuver, &route));
        let past = self
            .cursor
            .and_then(|cursor| self.retold(cursor.next_maneuver.checked_sub(1)?, &route))
            .map_or(0, |passed| passed + 1);
        if let Some(cursor) = self.cursor.as_mut() {
            let ahead = route
                .next_maneuver(cursor.along)
                .map_or_else(|| route.maneuvers().len(), |(index, _)| index);
            // A turn just behind is still the next one while the vehicle stands past it.
            cursor.next_maneuver = still_ahead
                .map_or(ahead, |index| index.min(ahead))
                .max(past);
        }
        self.route = route;
        self.find_missed();
    }

    /// The sentence that tells to act at this maneuver takes `seconds` to say, so it has to
    /// start that much earlier. Kept for one maneuver, the one coming.
    pub fn now_takes(&mut self, maneuver: usize, seconds: f64) {
        let seconds = if seconds.is_finite() {
            seconds.clamp(0.0, LONGEST_SENTENCE_S)
        } else {
            0.0
        };
        self.sentence = Some((maneuver, seconds));
    }

    /// The maneuver whose sentence is timed.
    #[must_use]
    pub fn timed_maneuver(&self) -> Option<usize> {
        self.sentence.map(|(maneuver, _)| maneuver)
    }

    /// What was timed is of words that changed, as with another language.
    pub fn forget_sentence(&mut self) {
        self.sentence = None;
    }

    /// The next maneuver is announced again, as when what was made to say of it was never said.
    pub fn announce_again(&mut self) {
        self.announced = None;
        if let Some(way) = self.way_back.as_mut() {
            way.announce_again();
        }
    }

    /// Goes on from where `before` had got to on this same route. Found anew from a position, a
    /// route that takes one road twice would go on from the first time.
    pub fn go_on_from(&mut self, before: &Self) {
        let line = self.route.line();
        let length = line.length().get();
        let turns = self.route.maneuvers().len();
        let reached = before.cursor.map(|cursor| cursor.along);
        // It may be what failed.
        let Some(along) = reached.filter(|along| (0.0..=length).contains(&along.get())) else {
            return;
        };
        self.cursor = Some(Cursor {
            along,
            snapped: line.point_at(along),
            bearing: line.bearing_around(along, Meters::new(SAME_PLACE_M)),
            speed: Kph::ZERO,
            next_maneuver: self
                .route
                .next_maneuver(along)
                .map_or(turns, |(index, _)| index),
            confidence: Confidence::Low,
        });
        self.next_stop = before.next_stop.min(self.stops.len());
        self.reached_along = Some(along.get());
        self.furthest_along = Some(along.get());
        if before.progress_m.is_finite() {
            self.progress_m = before.progress_m;
        }
    }

    /// Takes over what was driven on `before`, for a drive that goes on along another route.
    pub fn carry_from(&mut self, before: &Self) {
        self.started_ms = before.started_ms;
        self.latest_ms = before.latest_ms;
        self.driven_m = before.driven_m;
        self.top_speed_mps = before.top_speed_mps;
        self.pace_mps = before.pace_mps;
        self.pace_ratio = before.pace_ratio;
        // The road is as closed on the new route, where that goes through the same place.
        self.closed_at = before.closed_at.and_then(|at| {
            let place = before.route.line().point_at(Meters::new(at));
            let here = self.route.line().project(place);
            (here.lateral.get() <= SAME_PLACE_M).then_some(here.along.get())
        });
    }

    #[must_use]
    pub fn has_arrived(&self) -> bool {
        self.arrived
    }

    /// Distance left to the end of the route.
    #[must_use]
    pub fn remaining(&self) -> Meters {
        // Straight to a place there is no line to measure along: it is as far as it is.
        if let Some((left, _)) = self.to_place {
            return Meters::new(left);
        }
        let length = self.route.line().length();
        self.shown_along().map_or(length, |along| {
            Meters::new((length.get() - along.get()).max(0.0))
        })
    }

    /// Where the vehicle is taken to be while no position comes. None while positions come.
    #[must_use]
    pub fn estimate(&self) -> Option<Estimate> {
        self.estimate
    }

    /// Drops the estimate and what it would start from, when the driver says the trip waits:
    /// a vehicle that is parked does not go on along the route.
    pub fn end_estimate(&mut self) {
        self.coast_from = None;
        self.estimate = None;
    }

    /// How far along the route the screen shows the vehicle: the estimate while there is one.
    pub(crate) fn shown_along(&self) -> Option<Meters> {
        self.estimate
            .map(|estimate| estimate.along)
            .or_else(|| self.cursor.map(|cursor| cursor.along))
    }

    /// The driving time left to the end of the route, once a position is known. It is an
    /// estimate from the roads ahead where their limits are known and from the driver's own
    /// pace elsewhere, and it only counts down between two estimates.
    #[must_use]
    pub fn time_left(&self) -> Option<Seconds> {
        let left = self.time_left?;
        let now_ms = self.latest_ms.unwrap_or(left.at_ms);
        let passed = millis_as_seconds(now_ms.saturating_sub(left.at_ms));
        Some(Seconds::new((left.seconds - passed).max(0.0)))
    }

    /// How far round to the right of the way the vehicle moves the thing to head for is, from
    /// 0 up to 360 degrees: the place of a trip straight to it or, off the route, the nearest
    /// point of the line. None on the route, and anywhere until the vehicle has moved enough
    /// for its course to be known: before that, a side would be a guess.
    #[must_use]
    pub fn turn_toward(&self) -> Option<f64> {
        let (toward, course) = match (self.to_place, self.deviation) {
            (Some((_, toward)), _) => (toward, self.course?),
            (None, Deviation::OffRoute) => (self.back_toward?, self.course?),
            (None, Deviation::OnRoute | Deviation::Leaving { .. }) => return None,
        };
        Some((toward.degrees() - course.degrees()).rem_euclid(360.0))
    }

    /// How far from the route line the driver is, while off it.
    #[must_use]
    pub fn off_route_by(&self) -> Option<Meters> {
        (self.deviation == Deviation::OffRoute).then(|| Meters::new(self.lateral_m))
    }

    /// Where the driver is while off the route, and the way they move if it is known: the
    /// position on the line is then not where the vehicle is. None on the route. With the
    /// signal gone it stays the last place seen, since the driver is no nearer the line.
    #[must_use]
    pub fn away_at(&self) -> Option<(LatLng, Option<Bearing>)> {
        let seen = self
            .seen_at
            .filter(|_| self.deviation == Deviation::OffRoute)?;
        Some((seen, self.course.or(self.drawn_course)))
    }

    /// The highest speed of the trip, smoothed the way the shown speed is.
    #[must_use]
    pub fn top_speed(&self) -> Kph {
        Kph::from_meters_per_second(self.top_speed_mps)
    }

    /// The distance driven along the route so far. A position that wanders back and forth
    /// while the vehicle stands still adds nothing, and neither does a jump.
    #[must_use]
    pub fn driven(&self) -> Meters {
        Meters::new(self.driven_m)
    }

    /// Drops the fix the next one is compared with, after a break in which the vehicle may
    /// have gone anywhere. The position on the route stays, so a far one is still confirmed
    /// as a jump before it is believed. An estimate under way goes on: it is what the break
    /// is bridged with.
    pub fn forget_last_fix(&mut self) {
        let moved_since = self.last_fix.take().is_some();
        // Leaving the line already, the turn missed was before the break. A second break with no
        // position between them changes nothing.
        if moved_since && !matches!(self.deviation, Deviation::Leaving { .. }) {
            self.followed_to = None;
        }
        // The way the vehicle moved before the break says nothing of the way it moves after,
        // and a detour made meanwhile is not a move away from the place.
        self.driven_from = None;
        self.course_from = None;
        self.course = None;
        self.back_toward = None;
        self.closest_m = None;
        self.told_moving_away = false;
        // The speed after the break is read anew, not smoothed with the one before it.
        self.shown_speed_mps = None;
        self.last_speed_mps = None;
        // Counts started before the break are not finished by one fix after it.
        self.pending_jump = None;
        self.reversing_since_ms = None;
        self.wrong_way_reported = false;
        self.turned_away = 0;
        if matches!(self.deviation, Deviation::Leaving { .. }) {
            self.deviation = Deviation::OnRoute;
        }
        self.rejected_in_a_row = 0;
        // The place held is from before the break. It stays for the screen, and nothing is
        // said or judged from it until a position confirms it.
        if let Some(cursor) = self.cursor.as_mut() {
            cursor.confidence = Confidence::Low;
        }
    }

    /// Lets the next maneuver be announced again from wherever the vehicle is, after guidance
    /// went quiet and dropped what it was saying.
    pub fn rearm_announcement(&mut self) {
        self.announce_again();
    }

    /// The time since the first position of the trip.
    #[must_use]
    pub fn elapsed(&self) -> Seconds {
        let (Some(started), Some(latest)) = (self.started_ms, self.latest_ms) else {
            return Seconds::ZERO;
        };
        Seconds::new(millis_as_seconds(latest.saturating_sub(started)))
    }
}

pub(crate) fn millis_as_seconds(millis: u64) -> f64 {
    #[expect(
        clippy::cast_precision_loss,
        reason = "durations stay far below 2^53 ms"
    )]
    let seconds = millis as f64 / 1000.0;
    seconds
}
