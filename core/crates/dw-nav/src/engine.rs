use std::sync::Arc;

use dw_geo::{Bearing, Kph, Meters, Projection};
use dw_route::{Maneuver, ManeuverKind, Modifier, Route};

use crate::matcher::{Expected, Match, match_fix};
use crate::trip::{CoastFrom, Estimate, PendingJump, TimeLeft, millis_as_seconds};
use crate::{
    Confidence, Cursor, Deviation, Fix, NavConfig, NavEvent, RouteKind, Side, Stage, Trip, arrival,
};

/// Which way a vehicle off the route goes, as far as it can be told.
#[derive(Debug, Clone, Copy, PartialEq)]
enum Facing {
    Along(Bearing),
    /// The receiver and the positions say different things, and none was measured just now.
    Contested,
    /// Nothing tells it, as while the vehicle stands.
    Unknown,
}

/// A vehicle that leaves the route gets this much further from it each second, at the least.
const AWAY_STEP_M: f64 = 2.0;
/// Far enough past a corner to be on the road after it.
const ONWARD_M: f64 = 10.0;
/// Enough past the nearest point to be on the leg that begins there.
const PAST_CORNER_M: f64 = 0.5;

/// Advances a trip one fix at a time.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct NavEngine {
    config: NavConfig,
}

/// The early cue is skipped when "prepare" would follow within this many times its distance.
const FAR_GAP: f64 = 2.0;
/// At motorway speed "prepare" comes earlier than the fixed early distance, so the early cue
/// reaches out to this many times the "prepare" distance. Without it the window is empty.
const FAR_REACH: f64 = 2.5;

/// The way the vehicle moves is measured over steps of at least this length: shorter ones
/// are within the error of a position.
pub const COURSE_STEP_M: f64 = 10.0;

/// The driver is told they are moving away once they are this much farther from the place
/// than the nearest they came to it: this share of that distance, and never less than
/// [`AWAY_MIN_M`], so that a way round a block or a lake is not taken for a mistake.
const AWAY_SHARE: f64 = 0.25;
const AWAY_MIN_M: f64 = 200.0;

/// How far past a stop a vehicle is still told it reached it: positions come a second apart.
const STOP_PAST_M: f64 = 150.0;

/// How far ahead of a position the vehicle is placed, at most: the time a map takes to glide
/// to it at one position a second, and a distance no road vehicle passes in that time.
const AHEAD_MAX_S: f64 = 1.0;
const AHEAD_MAX_M: f64 = 60.0;

impl NavEngine {
    #[must_use]
    pub fn new(config: NavConfig) -> Self {
        Self { config }
    }

    #[must_use]
    pub const fn config(&self) -> &NavConfig {
        &self.config
    }

    /// Changes the distances at which a trip to a place says how far the place is, when the
    /// driver changes the units they hear.
    pub const fn set_place_marks(&mut self, marks_m: [f64; 5]) {
        self.config.place_marks_m = marks_m;
    }

    /// Feeds one fix to the trip and appends what happened to `events`.
    ///
    /// The order is fixed: check the fix, find the position on the route, update progress, then
    /// judge whether the driver is on the route from that new position.
    ///
    /// Returns whether the fix was used. One that is too inaccurate, out of order or after
    /// the arrival changes nothing, and tells the caller nothing new about where the driver is.
    pub fn update(&self, trip: &mut Trip, fix: &Fix, events: &mut Vec<NavEvent>) -> bool {
        if trip.arrived {
            return false;
        }
        if !self.passes_gate(trip, fix) {
            trip.rejected_in_a_row += 1;
            if trip.rejected_in_a_row > self.config.gate_reset_after {
                // Several rejections in a row mean the reference is the bad one. Drop it so
                // the next fix is judged on its own, and nothing is measured from where the
                // vehicle was before: the step to the next position is not a step driven.
                trip.last_fix = None;
                trip.driven_from = None;
                trip.course_from = None;
                trip.course = None;
            }
            if let Some(cursor) = trip.cursor.as_mut() {
                cursor.confidence = Confidence::Low;
            }
            return false;
        }
        trip.rejected_in_a_row = 0;
        let speed_mps = self.speed(trip, fix);
        if trip.kind == RouteKind::Direct {
            self.head_for(trip, fix, speed_mps, events);
            return true;
        }
        // With a position but no trusted last fix, the driver is expected where they were, so
        // a far position still has to be confirmed as a jump.
        let estimated = trip.estimate.take();
        trip.coast_from = None;
        let expected = trip.cursor.map(|cursor| {
            let step = trip.last_fix.map_or(0.0, |last| {
                speed_mps * seconds_between(last.time_ms, fix.time_ms)
            });
            // After a break bridged by an estimate, the vehicle is expected where the
            // estimate got to: coming out of a tunnel is then no jump to be confirmed.
            estimated.map_or_else(
                || Expected {
                    along: cursor.along.get() + step,
                    step,
                },
                |estimate| Expected {
                    along: estimate.along.get(),
                    step: estimate.along.get() - cursor.along.get(),
                },
            )
        });
        let moving = speed_mps >= self.config.min_heading_speed_mps;
        Self::track_course(trip, fix, moving);
        let heading = self.trusted_heading(trip, fix, moving);
        let matched = match_fix(
            &trip.route,
            fix,
            heading,
            expected,
            &self.config,
            &mut trip.nearby,
        );
        let projection = match matched {
            Match::Accepted(projection) => {
                trip.pending_jump = None;
                Some((self.held_still(trip, fix, projection, speed_mps), false))
            }
            Match::Jump(projection) => self.confirm_jump(trip, projection).map(|p| (p, true)),
        };
        trip.last_fix = Some(*fix);
        trip.seen_at = Some(fix.position);

        // The distance from the route is judged on what was seen, even while a jump is pending.
        let seen = match matched {
            Match::Accepted(projection) | Match::Jump(projection) => projection,
        };
        trip.back_toward = Some(fix.position.bearing_to(seen.point));
        let facing = Self::facing(trip, fix, heading, moving);
        self.judge_deviation(trip, fix, seen, facing, events);
        self.follow_way_back(trip, fix, speed_mps, events);

        let Some((projection, jumped)) = projection else {
            // A good fix in a place not believed yet: the receiver works, the place waits.
            // Its speed is a reading of now all the same, so the one shown follows it.
            let shown_speed = self.read_speed(trip, speed_mps);
            if let Some(cursor) = trip.cursor.as_mut() {
                cursor.confidence = Confidence::Low;
                cursor.speed = Kph::from_meters_per_second(shown_speed);
            }
            return true;
        };
        self.advance(trip, fix, projection, jumped, speed_mps, events);
        true
    }

    /// One fix of a trip straight to a place. There is no line to be on or off, so nothing is
    /// matched and nothing is judged: the trip says how far the place is and which way, and
    /// ends within reach of it.
    fn head_for(&self, trip: &mut Trip, fix: &Fix, speed_mps: f64, events: &mut Vec<NavEvent>) {
        let line = trip.route.line();
        let Some(&place) = line.points().last() else {
            return;
        };
        let length = line.length().get();
        let left = fix.position.distance_to(place).get();
        let toward = fix.position.bearing_to(place);
        let moving = speed_mps >= self.config.min_heading_speed_mps;
        // A receiver standing still drifts. Only a moving vehicle adds distance, and then all
        // of it since it last did: what was crawled in a queue is driven too.
        let from = *trip.driven_from.get_or_insert(fix.position);
        if moving {
            trip.driven_m += from.distance_to(fix.position).get();
            trip.driven_from = Some(fix.position);
        }
        trip.last_fix = Some(*fix);
        trip.seen_at = Some(fix.position);
        let shown_speed = self.read_speed(trip, speed_mps);
        trip.started_ms.get_or_insert(fix.time_ms);
        trip.latest_ms = Some(fix.time_ms);
        trip.to_place = Some((left, toward));
        // No time left is given: the way there is not known, so neither is how long it is.
        // The vehicle points the way it moves. Standing still it keeps the way it pointed, and
        // before any move it faces the place.
        Self::track_course(trip, fix, moving);
        let bearing = trip.course.or(trip.drawn_course).unwrap_or(toward);
        trip.cursor = Some(Cursor {
            along: Meters::new((length - left).clamp(0.0, length)),
            snapped: fix.position,
            bearing,
            speed: Kph::from_meters_per_second(shown_speed),
            next_maneuver: trip.route.maneuvers().len(),
            confidence: Confidence::High,
        });
        if left <= self.config.arrival_m {
            trip.arrived = true;
            events.push(NavEvent::Arrived);
            return;
        }
        self.tell_of_place(trip, left, toward, moving, events);
    }

    /// What a trip to a place says on the way: how far the place is and on which side as each
    /// mark is passed, once for each mark, and that the driver is moving away from it.
    fn tell_of_place(
        &self,
        trip: &mut Trip,
        left: f64,
        toward: Bearing,
        moving: bool,
        events: &mut Vec<NavEvent>,
    ) {
        let closest = trip.closest_m.map_or(left, |closest| closest.min(left));
        if trip.closest_m.is_some_and(|before| left < before) {
            trip.told_moving_away = false;
        }
        trip.closest_m = Some(closest);
        let mark = self
            .config
            .place_marks_m
            .iter()
            .copied()
            .find(|&mark| left <= mark)
            .unwrap_or(f64::INFINITY);
        // A side is known only for a vehicle that moves and has a course: standing still, or
        // before the first steps, it would be a guess. The mark waits until it is known.
        let course = trip.course.filter(|_| moving);
        match (trip.mark_passed_m, course) {
            // The trip has just said what it is: the marks already behind are not news.
            (None, _) => trip.mark_passed_m = Some(mark),
            (Some(passed), Some(course)) if mark < passed => {
                trip.mark_passed_m = Some(mark);
                events.push(NavEvent::PlaceAt {
                    distance: Meters::new(left),
                    side: Side::of(toward, course),
                });
            }
            (Some(_), _) => {}
        }
        let away = left - closest > AWAY_MIN_M.max(closest * AWAY_SHARE);
        if moving && away && !trip.told_moving_away {
            trip.told_moving_away = true;
            events.push(NavEvent::MovingAway);
        }
    }

    /// Keeps the course the vehicle made over the ground, measured over steps of at least
    /// [`COURSE_STEP_M`]. It comes from the positions and not from the receiver: not every
    /// receiver reports a heading, and some report north when they have none.
    fn track_course(trip: &mut Trip, fix: &Fix, moving: bool) {
        if !moving {
            // A step starts where the vehicle last stood or crawled: one begun before a long
            // queue would give the way across the queue, not the way the vehicle moves now.
            trip.course_from = Some(fix.position);
            return;
        }
        let from = *trip.course_from.get_or_insert(fix.position);
        if from.distance_to(fix.position).get() >= COURSE_STEP_M {
            trip.course_from = Some(fix.position);
            trip.course = Some(from.bearing_to(fix.position));
            trip.drawn_course = trip.course;
        }
    }

    /// The heading of the receiver, while the vehicle moves and its own positions do not say
    /// otherwise. A receiver that reports north when it has no heading would else place the
    /// vehicle on whichever stretch near it runs north, as where a ramp crosses over itself.
    fn trusted_heading(&self, trip: &Trip, fix: &Fix, moving: bool) -> Option<Bearing> {
        fix.bearing.filter(|heading| {
            moving
                && trip.course.is_none_or(|course| {
                    heading.difference(course) <= self.config.heading_course_degrees
                })
        })
    }

    /// Which way the vehicle goes. A heading that was not trusted says nothing, and the course
    /// that spoke against it only counts when it was measured up to this very fix: right after
    /// a corner it is still the way before it.
    fn facing(trip: &Trip, fix: &Fix, heading: Option<Bearing>, moving: bool) -> Facing {
        match heading {
            Some(heading) => Facing::Along(heading),
            None if moving && fix.bearing.is_some() => trip
                .course
                .filter(|_| trip.course_from == Some(fix.position))
                .map_or(Facing::Contested, Facing::Along),
            None => Facing::Unknown,
        }
    }

    /// Goes on along `route`, the same line with other maneuvers, as when the junctions of the
    /// map become known during the drive. What was already announced is said again only when
    /// something new comes right after it.
    pub fn retell(&self, trip: &mut Trip, route: Arc<Route>) {
        if Arc::ptr_eq(trip.route(), &route) {
            return;
        }
        let before = self.told_after(trip);
        trip.retell(route);
        let after = self.told_after(trip);
        if after.is_some() && after != before {
            trip.announced = None;
        }
    }

    /// What is told in one sentence with the maneuver announced last.
    fn told_after(&self, trip: &Trip) -> Option<(ManeuverKind, Option<Modifier>)> {
        let (index, _) = trip.announced?;
        let speed_mps = trip.cursor?.speed.meters_per_second();
        let next = self.follows(trip, index, speed_mps)?;
        let maneuver = trip.route.maneuvers().get(next)?;
        Some((maneuver.kind, maneuver.modifier))
    }

    /// The maneuver so soon after another that both are told in one sentence: the driver has
    /// no time to hear the second once the first is made.
    #[must_use]
    pub fn follows(&self, trip: &Trip, index: usize, speed_mps: f64) -> Option<usize> {
        self.follows_in(trip.route.maneuvers(), index, speed_mps)
    }

    /// The same as [`Self::follows`], among the turns of any way.
    #[must_use]
    pub fn follows_in(
        &self,
        maneuvers: &[Maneuver],
        index: usize,
        speed_mps: f64,
    ) -> Option<usize> {
        let first = maneuvers.get(index)?;
        let next = index.checked_add(1)?;
        let second = maneuvers.get(next)?;
        let gap = second.at.get() - first.at.get();
        let within = self.config.then_m.max(self.config.then_seconds * speed_mps);
        (is_told(first.kind) && is_told(second.kind) && gap <= within).then_some(next)
    }

    /// The maneuvers that come close after one, each soon after the one before: to leave the
    /// middle roadway for the one beside it and then take the ramp are two choices, and the
    /// first is only understood with the second in sight. Empty when nothing comes soon.
    #[must_use]
    pub fn run_after<'a>(&self, trip: &'a Trip, index: usize) -> &'a [Maneuver] {
        let maneuvers = trip.route.maneuvers().get(index..).unwrap_or_default();
        let Some((first, rest)) = maneuvers.split_first() else {
            return &[];
        };
        if !is_told(first.kind) {
            return &[];
        }
        let mut last = first.at.get();
        let count = rest
            .iter()
            .take_while(|next| {
                let at = next.at.get();
                let near =
                    at - last <= self.config.run_gap_m && at - first.at.get() <= self.config.run_m;
                last = at;
                near && is_told(next.kind)
            })
            .count();
        rest.get(..count).unwrap_or_default()
    }

    fn passes_gate(&self, trip: &Trip, fix: &Fix) -> bool {
        if !self.config.believes(fix.accuracy) {
            return false;
        }
        // A fix older than one already used is a late delivery, also after the reference
        // fix was dropped: time never runs backwards in a trip.
        if trip.latest_ms.is_some_and(|latest| fix.time_ms < latest) {
            return false;
        }
        let Some(last) = trip.last_fix else {
            return true;
        };
        if fix.time_ms <= last.time_ms {
            return false;
        }
        let seconds = seconds_between(last.time_ms, fix.time_ms);
        last.position.distance_to(fix.position).get() / seconds <= self.config.max_speed_mps
    }

    /// The speed to plan with: the device's, or the one implied by the last two fixes.
    fn speed(&self, trip: &Trip, fix: &Fix) -> f64 {
        let implied = trip.last_fix.map(|last| {
            last.position.distance_to(fix.position).get()
                / seconds_between(last.time_ms, fix.time_ms)
        });
        // A speed that is not a number is no speed: the one the positions imply stands in.
        fix.speed
            .map(Kph::meters_per_second)
            .filter(|speed| speed.is_finite())
            .or(implied)
            .filter(|speed| speed.is_finite())
            .map_or(0.0, |speed| speed.clamp(0.0, self.config.max_speed_mps))
    }

    /// Where a vehicle standing still is taken to be: where it was, while its positions stay
    /// within what the receiver may be wrong by. A receiver at a red light drifts, and each
    /// drifted position would otherwise move the vehicle along the line and back.
    fn held_still(
        &self,
        trip: &Trip,
        fix: &Fix,
        projection: Projection,
        speed_mps: f64,
    ) -> Projection {
        let Some(cursor) = trip.cursor else {
            return projection;
        };
        let hold = self.config.standstill_hold_m.max(fix.accuracy.get());
        let drifted = (projection.along.get() - cursor.along.get()).abs() <= hold;
        if speed_mps < self.config.min_heading_speed_mps && drifted {
            Projection {
                along: cursor.along,
                point: cursor.snapped,
                ..projection
            }
        } else {
            projection
        }
    }

    /// A jump is believed once enough fixes in a row point to the same far stretch.
    fn confirm_jump(&self, trip: &mut Trip, projection: Projection) -> Option<Projection> {
        let along = projection.along.get();
        let confirmations = match trip.pending_jump {
            Some(pending) if (along - pending.along).abs() <= self.config.jump_m => {
                pending.confirmations + 1
            }
            _ => 1,
        };
        if confirmations >= self.config.jump_confirmations {
            trip.pending_jump = None;
            Some(projection)
        } else {
            trip.pending_jump = Some(PendingJump {
                along,
                confirmations,
            });
            None
        }
    }

    /// Whether the vehicle took another road, told by where it goes and not only by how far it is:
    /// for some positions in a row it is beside the route, goes another way and gets further
    /// from it. A poor position does the one or the other, seldom all of it twice.
    fn turned_away(&self, trip: &mut Trip, fix: &Fix, seen: Projection, facing: Facing) -> bool {
        let lateral = seen.lateral.get();
        let beside = lateral >= self.config.turned_away_m(trip.kind, fix.accuracy.get());
        let away = beside && lateral > trip.lateral_m + AWAY_STEP_M && {
            // Past a turn not taken, the nearest point is the corner itself, and the route goes on
            // another way from there. Up to that turn, going on as the road does is no other way.
            matches!(facing, Facing::Along(way) if [PAST_CORNER_M, ONWARD_M].iter().all(|ahead| {
                let on = Meters::new(seen.along.get() + ahead);
                way.difference(trip.route.line().bearing_at(on)) > self.config.turned_away_degrees
            }))
        };
        trip.turned_away = if away { trip.turned_away + 1 } else { 0 };
        trip.turned_away >= self.config.turned_away_fixes
    }

    fn judge_deviation(
        &self,
        trip: &mut Trip,
        fix: &Fix,
        seen: Projection,
        facing: Facing,
        events: &mut Vec<NavEvent>,
    ) {
        let (leave_at, return_at) = self
            .config
            .off_route_thresholds(trip.kind, fix.accuracy.get());
        let lateral = seen.lateral.get();
        let turned_away = self.turned_away(trip, fix, seen, facing);
        // Kept from what was seen, also while a jump is pending: the distance shown off the
        // route is the one the route was left by.
        trip.lateral_m = lateral;
        // So far aside that another way counts as leaving, the same way is no coming back.
        let beside = self.config.turned_away_m(trip.kind, fix.accuracy.get());
        if lateral < return_at.min(beside) {
            // On the line, the nearest point of it is where the vehicle is: no way to show.
            trip.back_toward = None;
        }
        trip.deviation = match trip.deviation {
            Deviation::OnRoute | Deviation::Leaving { .. } if turned_away => {
                events.push(NavEvent::OffRoute {
                    lateral: seen.lateral,
                    rejoin_at: seen.along,
                });
                Deviation::OffRoute
            }
            Deviation::OnRoute | Deviation::Leaving { .. } if lateral <= leave_at => {
                Deviation::OnRoute
            }
            Deviation::OnRoute => Deviation::Leaving { fixes: 1 },
            Deviation::Leaving { fixes } if fixes + 1 >= self.config.off_route_fixes => {
                events.push(NavEvent::OffRoute {
                    lateral: seen.lateral,
                    rejoin_at: seen.along,
                });
                Deviation::OffRoute
            }
            Deviation::Leaving { fixes } => Deviation::Leaving { fixes: fixes + 1 },
            Deviation::OffRoute => {
                let most_apart = if lateral >= beside {
                    self.config.turned_away_degrees
                } else {
                    self.config.back_on_route_heading_degrees
                };
                let heading_fits = match facing {
                    Facing::Along(way) => {
                        way.difference(trip.route.line().bearing_at(seen.along)) <= most_apart
                    }
                    Facing::Contested => false,
                    // Waiting at a light of the other road, nothing tells which way it goes.
                    Facing::Unknown => lateral < beside,
                };
                if lateral < return_at && heading_fits {
                    events.push(NavEvent::BackOnRoute);
                    Deviation::OnRoute
                } else {
                    Deviation::OffRoute
                }
            }
        };
    }

    fn advance(
        &self,
        trip: &mut Trip,
        fix: &Fix,
        projection: Projection,
        jumped: bool,
        speed_mps: f64,
        events: &mut Vec<NavEvent>,
    ) {
        let along = projection.along.get();
        let moved = trip.cursor.map_or(0.0, |cursor| along - cursor.along.get());
        let on_route = trip.deviation != Deviation::OffRoute;

        let moving = speed_mps >= self.config.min_heading_speed_mps;
        // Standing, a maneuver is behind only when it is well behind: one position thrown
        // ahead of a corner the vehicle waits at would drop that corner for good.
        let passed_m = if moving {
            0.0
        } else {
            self.config.passed_standing_m
        };
        let next_maneuver =
            Self::next_maneuver(trip, projection, jumped, on_route, passed_m, events);
        // A slow vehicle makes progress only past the furthest place it reached, and at a
        // time no more than what it is held still within plus what its speed allows: a
        // receiver thrown forward and back at the kerb near the end of the route has not
        // driven to it, and a vehicle crawling the whole way there has.
        let reached = trip.reached_along.filter(|_| !jumped);
        if !jumped && on_route && moved > 0.0 {
            trip.progress_m += if moving {
                moved
            } else {
                let since_s = trip.latest_ms.map_or(0.0, |before| {
                    millis_as_seconds(fix.time_ms.saturating_sub(before))
                });
                let hold = self.config.standstill_hold_m.max(fix.accuracy.get());
                let within_reach = hold + self.config.min_heading_speed_mps * since_s;
                reached.map_or(0.0, |reached| (along - reached).clamp(0.0, within_reach))
            };
        }
        trip.reached_along = Some(reached.map_or(along, |reached| reached.max(along)));
        self.watch_direction(trip, fix, moved, jumped, speed_mps, events);
        if trip.deviation == Deviation::OnRoute {
            self.announce(trip, along, next_maneuver, speed_mps, events);
        }

        let shown_speed = self.read_speed(trip, speed_mps);
        trip.started_ms.get_or_insert(fix.time_ms);
        let gap_ms = trip
            .latest_ms
            .map_or(0, |before| fix.time_ms.saturating_sub(before));
        trip.latest_ms = Some(fix.time_ms);
        match trip.furthest_along {
            Some(furthest) if !jumped => {
                // A receiver standing still drifts forward as well as back. Only a moving
                // vehicle adds distance, and what it crawled meanwhile is added then.
                if on_route && moving && along > furthest {
                    trip.driven_m += along - furthest;
                    trip.furthest_along = Some(along);
                }
            }
            // The first position and the one after a jump are where the count starts from.
            _ => trip.furthest_along = Some(along),
        }
        if jumped {
            // The distance left changed at once, so the time held for it is wrong.
            trip.time_left = None;
        }
        self.estimate_time_left(trip, fix, along, speed_mps);
        if trip.deviation == Deviation::OnRoute {
            trip.left_at = Some(along);
            trip.followed_to = Some(along);
        }

        trip.cursor = Some(Cursor {
            along: projection.along,
            snapped: projection.point,
            bearing: trip
                .route
                .line()
                .bearing_around(projection.along, Meters::new(self.config.bearing_half_m)),
            speed: Kph::from_meters_per_second(shown_speed),
            next_maneuver,
            confidence: Confidence::High,
        });
        if on_route {
            self.reach_stops(trip, along, events);
        }
        if on_route && self.has_arrived(trip, along) {
            trip.arrived = true;
            events.push(NavEvent::Arrived);
        } else if trip.deviation == Deviation::OnRoute && !jumped && moving && moved >= 0.0 {
            // Only a vehicle seen moving forward on the route is taken to go on along it.
            trip.coast_from = Some(CoastFrom {
                along,
                speed_mps,
                gap_s: millis_as_seconds(gap_ms),
            });
        } else if moved < 0.0 {
            // Going back along the line, it is not estimated forward from an earlier place.
            trip.coast_from = None;
        }
    }

    /// Where the vehicle will be when the next position is due: further along the line, at
    /// the speed of the last one. A map that glides to each position as it comes runs that
    /// long behind; one that glides here does not.
    ///
    /// None unless the last position was trusted, on the route and moving forward: a guess
    /// from anything less would draw the vehicle where it may never be. Nothing else reads
    /// it, so distances, turns and the part driven stay those of the real position.
    #[must_use]
    pub fn ahead(&self, trip: &Trip) -> Option<Estimate> {
        let from = trip.coast_from?;
        trip.cursor
            .filter(|cursor| cursor.confidence == Confidence::High)?;
        let reach = (from.speed_mps * from.gap_s.min(AHEAD_MAX_S)).min(AHEAD_MAX_M);
        if reach <= 0.0 {
            return None;
        }
        let line = trip.route.line();
        let along = Meters::new((from.along + reach).min(line.length().get()));
        Some(Estimate {
            along,
            position: line.point_at(along),
            bearing: line.bearing_around(along, Meters::new(self.config.bearing_half_m)),
        })
    }

    /// Moves the estimate of where the vehicle is, `silent_ms` after the last position, and
    /// returns whether it is still moving. With nothing to estimate from it changes nothing.
    ///
    /// The estimate never passes the next maneuver: whether the driver took a turn is not
    /// something to guess. Nothing is announced from it, and the position on the route is
    /// marked as not trusted until a position confirms it.
    pub fn coast(&self, trip: &mut Trip, silent_ms: u64) -> bool {
        let (Some(from), Some(cursor)) = (trip.coast_from, trip.cursor.as_mut()) else {
            return false;
        };
        let decay = self.config.coast_decay_s;
        let fade = (-millis_as_seconds(silent_ms) / decay).exp();
        let line = trip.route.line();
        let limit = trip
            .route
            .maneuvers()
            .get(cursor.next_maneuver)
            .map_or_else(|| line.length().get(), |maneuver| maneuver.at.get());
        let reach = from.along + from.speed_mps * decay * (1.0 - fade);
        // Never behind where the vehicle was seen, also when the next maneuver is behind it.
        let along = Meters::new(reach.min(limit).max(from.along));
        cursor.confidence = Confidence::Low;
        trip.estimate = Some(Estimate {
            along,
            position: line.point_at(along),
            bearing: line.bearing_around(along, Meters::new(self.config.bearing_half_m)),
        });
        reach < limit && from.speed_mps * fade >= self.config.coast_min_speed_mps
    }

    /// Smooths the speed shown over the last readings and returns it.
    /// Takes one speed reading: the speed to show, and the top speed of the trip with it.
    fn read_speed(&self, trip: &mut Trip, speed_mps: f64) -> f64 {
        let shown = self.show_speed(trip, speed_mps);
        // One reading alone can be wrong, and the smoothing carries a wrong one into those
        // after it. So the top speed is the highest that two readings in a row reached.
        if let Some(last) = trip.last_speed_mps {
            trip.top_speed_mps = trip.top_speed_mps.max(last.min(speed_mps));
        }
        trip.last_speed_mps = Some(speed_mps);
        shown
    }

    fn show_speed(&self, trip: &mut Trip, speed_mps: f64) -> f64 {
        let shown = trip.shown_speed_mps.map_or(speed_mps, |shown| {
            shown + self.config.speed_smoothing * (speed_mps - shown)
        });
        trip.shown_speed_mps = Some(shown);
        shown
    }

    /// Learns the driver's pace and, when the last estimate is old enough, works out the
    /// time left again.
    fn estimate_time_left(&self, trip: &mut Trip, fix: &Fix, along: f64, speed_mps: f64) {
        if speed_mps >= self.config.pace_min_speed_mps {
            let pace = trip.pace_mps.unwrap_or(self.config.pace_start_mps);
            trip.pace_mps = Some(pace + self.config.pace_smoothing * (speed_mps - pace));
            let expected = trip.outlook.as_ref().and_then(|o| o.expected_mps(along));
            if let Some(expected) = expected {
                let smoothing = self.config.pace_smoothing;
                trip.pace_ratio = arrival::blend(trip.pace_ratio, speed_mps, expected, smoothing);
            }
        }
        let due = trip.time_left.is_none_or(|left| {
            left.stale || fix.time_ms.saturating_sub(left.at_ms) >= self.config.time_left_hold_ms
        });
        if due {
            let pace = trip
                .pace_mps
                .unwrap_or(self.config.pace_start_mps)
                .max(self.config.pace_min_speed_mps);
            let remaining = (trip.route.line().length().get() - along).max(0.0);
            let seconds = trip.outlook.as_ref().map_or_else(
                || remaining / pace,
                |outlook| outlook.seconds_left(along, trip.pace_ratio, pace),
            );
            trip.time_left = Some(TimeLeft {
                seconds,
                at_ms: fix.time_ms,
                stale: false,
            });
        }
    }

    /// The position in the route's list of the maneuver ahead, reporting the ones just driven
    /// past.
    fn next_maneuver(
        trip: &Trip,
        projection: Projection,
        jumped: bool,
        on_route: bool,
        passed_m: f64,
        events: &mut Vec<NavEvent>,
    ) -> usize {
        let maneuvers = trip.route.maneuvers();
        let Some(previous) = trip.cursor.filter(|_| !jumped) else {
            // A fresh position: maneuvers behind it were never driven, so none is reported.
            return trip
                .route
                .next_maneuver(projection.along)
                .map_or(maneuvers.len(), |(index, _)| index);
        };
        let mut next = previous.next_maneuver;
        while on_route
            && maneuvers
                .get(next)
                .is_some_and(|maneuver| maneuver.at.get() + passed_m <= projection.along.get())
        {
            events.push(NavEvent::ManeuverPassed { index: next });
            next += 1;
        }
        next
    }

    /// Reports each stop once, as the vehicle comes to it. One found well behind, as when
    /// the route is joined beyond it, is passed over in silence.
    fn reach_stops(&self, trip: &mut Trip, along: f64, events: &mut Vec<NavEvent>) {
        while let Some(&at) = trip.stops.get(trip.next_stop) {
            if along < at - self.config.arrival_m {
                break;
            }
            trip.next_stop += 1;
            if along <= at + STOP_PAST_M {
                events.push(NavEvent::StopReached);
            }
        }
    }

    /// At the end of the line, having driven enough of it that a route which ends where it
    /// starts is not finished at the first fix.
    fn has_arrived(&self, trip: &Trip, along: f64) -> bool {
        let length = trip.route.line().length().get();
        let required = self.config.arrival_min_progress_m.min(length / 2.0);
        along >= length - self.config.arrival_m && trip.progress_m >= required
    }

    /// Announces the next maneuver when a stage it has not reached yet is due. A stage that
    /// was skipped, because the driver joined the route close to the maneuver, is never said.
    fn announce(
        &self,
        trip: &mut Trip,
        along: f64,
        next_maneuver: usize,
        speed_mps: f64,
        events: &mut Vec<NavEvent>,
    ) {
        let Some(maneuver) = trip.route.maneuvers().get(next_maneuver) else {
            return;
        };
        if maneuver.kind == ManeuverKind::Depart {
            return;
        }
        let distance = (maneuver.at.get() - along).max(0.0);
        let Some(stage) = self.stage_on_route(trip, next_maneuver, distance, speed_mps) else {
            return;
        };
        let already = trip
            .announced
            .is_some_and(|(index, last)| index == next_maneuver && last >= stage);
        if !already {
            trip.announced = Some((next_maneuver, stage));
            events.push(NavEvent::Announce {
                maneuver: next_maneuver,
                stage,
                distance: Meters::new(distance),
            });
        }
    }

    /// The announcement due this far ahead of a maneuver, if any.
    pub(crate) fn stage_at(&self, distance: f64, speed_mps: f64) -> Option<Stage> {
        let now_at = self.config.now_m.max(self.config.now_seconds * speed_mps);
        let prepare_at = self
            .config
            .prepare_m
            .max(self.config.prepare_seconds * speed_mps);
        if distance <= now_at {
            Some(Stage::Now)
        } else if distance <= prepare_at {
            Some(Stage::Prepare)
        } else if distance <= self.config.far_m.max(FAR_REACH * prepare_at)
            && distance >= FAR_GAP * prepare_at
        {
            Some(Stage::Far)
        } else {
            None
        }
    }

    fn watch_direction(
        &self,
        trip: &mut Trip,
        fix: &Fix,
        moved: f64,
        jumped: bool,
        speed_mps: f64,
        events: &mut Vec<NavEvent>,
    ) {
        let reversing = !jumped && moved < 0.0 && speed_mps >= self.config.wrong_way_min_speed_mps;
        if !reversing {
            trip.reversing_since_ms = None;
            trip.wrong_way_reported = false;
            return;
        }
        let since = *trip.reversing_since_ms.get_or_insert(fix.time_ms);
        trip.reversed_m = if since == fix.time_ms {
            0.0
        } else {
            trip.reversed_m - moved
        };
        let lasted_ms = fix.time_ms.saturating_sub(since);
        // On a road across the route the errors of the positions alone can drift back along it.
        // Only a vehicle that really covers the route backwards goes the wrong way.
        let covered =
            trip.reversed_m >= self.config.wrong_way_min_speed_mps * millis_as_seconds(lasted_ms);
        let long_enough = lasted_ms >= self.config.wrong_way_after_ms;
        if long_enough && covered && !trip.wrong_way_reported {
            trip.wrong_way_reported = true;
            events.push(NavEvent::WrongWay);
        }
    }
}

/// Seconds from `earlier` to `later`, never less than a millisecond so it can divide.
fn seconds_between(earlier_ms: u64, later_ms: u64) -> f64 {
    let millis = later_ms.saturating_sub(earlier_ms).max(1);
    #[expect(
        clippy::cast_precision_loss,
        reason = "gaps between fixes are far below 2^53 ms"
    )]
    let seconds = millis as f64 / 1000.0;
    seconds
}

/// The distance left to the next maneuver, for callers that show it.
impl Trip {
    #[must_use]
    pub fn distance_to_next_maneuver(&self) -> Option<Meters> {
        let cursor = self.cursor?;
        let maneuver = self.route.maneuvers().get(cursor.next_maneuver)?;
        let along = self.shown_along()?;
        Some(Meters::new((maneuver.at.get() - along.get()).max(0.0)))
    }
}

/// Whether a maneuver is something to do on the road, and not where the trip starts or stops.
const fn is_told(kind: ManeuverKind) -> bool {
    !matches!(
        kind,
        ManeuverKind::Depart | ManeuverKind::Arrive | ManeuverKind::Stop
    )
}
