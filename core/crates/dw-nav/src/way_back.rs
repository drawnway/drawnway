//! A way back to the line, for a driver who left it.
//!
//! The route is never replaced. A path from the road service is held beside it as a leg of its
//! own, with its own turns, and it is let go once the driver is back on the line or goes
//! another way. The line, its turns and the progress along it stay as they were.

use dw_geo::{Bearing, LatLng, Meters, Polyline};
use dw_route::{Maneuver, ManeuverKind, infer_maneuvers};

use crate::trip::Beginning;
use crate::{Deviation, Fix, NavEngine, NavEvent, RouteKind, Stage, Trip};

/// The point to rejoin at is at least this far past where the line was left, so that the way
/// there does not end in a turn back.
const LEAST_AHEAD_M: f64 = 100.0;
/// How far ahead places to rejoin at are looked for, and no less than this many times the
/// distance to where the line was left.
const WINDOW_M: f64 = 3_000.0;
const WINDOW_PER_AWAY: f64 = 3.0;
const MAX_WINDOW_M: f64 = 20_000.0;
const STEP_M: f64 = 50.0;
/// Meters the driver would rather go to than leave out one meter more of the drawn line.
const SKIP_WEIGHT: f64 = 0.5;
/// A path runs along the line where it stays this near to it for this much of its way: a road
/// that only crosses the line, over a bridge maybe, does not.
const ON_LINE_M: f64 = 12.0;
const ALONG_LINE_M: f64 = 60.0;
const ALONG_STEP_M: f64 = 10.0;
/// No more than this of the line is left out to spare the driver a loop, a block or two, and
/// the way without the loop is at least this much shorter.
const MOST_SPARED_M: f64 = 300.0;
const LEAST_LOOP_M: f64 = 100.0;
/// The direction of the line at the point is taken over this much to each side.
const HEADING_HALF_M: f64 = 20.0;
/// A path that starts further from the driver than this is not one for where they are now.
const START_WITHIN_M: f64 = 100.0;
/// While the answer was on its way the driver went on, so they may be this far along it.
const START_ALONG_M: f64 = 500.0;
/// This far from the path, more than the accuracy of the position, is going another way.
const AWAY_M: f64 = 60.0;
const AWAY_FIXES: u32 = 3;
/// This much of the line after the path is looked at with it, so that the turn from the path
/// onto the line is found too.
const TAIL_M: f64 = 60.0;
/// A turn found this far past the end of the path is still the one onto the line.
const JOIN_SLACK_M: f64 = 15.0;
/// A path that ends further from the line than this joins it by a road that is not known.
const JOIN_WITHIN_M: f64 = 60.0;
/// Two places of the line this close to a point are as near to it.
const SAME_PLACE_M: f64 = 1.0;
/// Progress along the path is looked for this far behind and ahead of the last place, so that
/// a path that turns around on one street is not taken for its way back too early.
const PROGRESS_BEHIND_M: f64 = 20.0;
const PROGRESS_AHEAD_M: f64 = 100.0;

/// A closure told of from the wheel is taken to be this far ahead: past the hood, and not
/// yet around the next corner.
const CLOSED_AHEAD_M: f64 = 60.0;
/// With a turn this near it is the street turned into that is seen to be closed.
const CLOSED_AFTER_TURN_WITHIN_M: f64 = 150.0;
const CLOSED_PAST_TURN_M: f64 = 25.0;

/// The path held for the driver.
#[derive(Debug, Clone)]
pub(crate) struct WayBack {
    path: Polyline,
    /// The turns along the path, the one onto the line included, in order.
    turns: Vec<Maneuver>,
    /// The position in `turns` of the next one.
    next: usize,
    /// How far along the path the driver is.
    along: f64,
    announced: Option<(usize, Stage)>,
    away_fixes: u32,
}

impl WayBack {
    pub(crate) fn announce_again(&mut self) {
        self.announced = None;
    }

    /// How far along the path `position` is, near the last place unless it is not there.
    fn progress(&self, position: LatLng) -> f64 {
        let from = (self.along - PROGRESS_BEHIND_M).max(0.0);
        self.path
            .slice(
                Meters::new(from),
                Meters::new(self.along + PROGRESS_AHEAD_M),
            )
            .ok()
            .map(|near| near.project(position))
            .filter(|near| near.lateral.get() <= AWAY_M)
            .map_or_else(
                || self.path.project(position).along.get(),
                |near| from + near.along.get(),
            )
    }
}

/// What comes next on the way back.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum WayBackNext<'a> {
    Turn {
        /// Its position in [`Trip::way_back_turns`].
        index: usize,
        maneuver: &'a Maneuver,
        distance: Meters,
    },
    /// No turn is left: the line is this far ahead.
    Join { distance: Meters },
}

/// The turns of `path`, with the one onto `line`, which it joins at `join`.
fn turns_of(path: &Polyline, line: &Polyline, join: Option<f64>) -> Vec<Maneuver> {
    let length = path.length().get();
    let tail = join.and_then(|join| {
        line.slice(Meters::new(join), Meters::new(join + TAIL_M))
            .ok()
    });
    let joined = tail.and_then(|tail| {
        let points = path.points().iter().chain(tail.points()).copied().collect();
        Polyline::new(points).ok()
    });
    infer_maneuvers(joined.as_ref().unwrap_or(path))
        .into_iter()
        .filter(|turn| {
            !matches!(turn.kind, ManeuverKind::Depart | ManeuverKind::Arrive)
                && turn.at.get() <= length + JOIN_SLACK_M
        })
        .collect()
}

/// What to ask the road service for: a path from where the driver is to a point of the line.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WayBackAsk {
    pub from: LatLng,
    /// The way the driver moves, when it is known.
    pub heading: Option<Bearing>,
    pub to: LatLng,
    /// The way the line runs there, so that the path joins it in that direction.
    pub to_heading: Bearing,
}

/// Where along `line` a driver at `driver` should join it, having left it at `left_at`, or
/// from its start on when they were never on it.
/// Never behind that place, never past the next stop on the way nor past the end. Among the
/// places ahead, the nearest wins, weighed against how much of the line it would leave out:
/// that keeps a loop or a road driven both ways from being joined on its way back.
#[must_use]
pub fn rejoin_along(
    line: &Polyline,
    driver: LatLng,
    left_at: Option<Meters>,
    next_stop: Option<Meters>,
) -> Meters {
    let length = line.length().get();
    let least_ahead = left_at.map_or(0.0, |_| LEAST_AHEAD_M);
    let left_at = left_at.map_or(0.0, |at| at.get().clamp(0.0, length));
    let limit = next_stop.map_or(length, Meters::get).clamp(left_at, length);
    let first = (left_at + least_ahead).min(limit);
    let away = driver
        .distance_to(line.point_at(Meters::new(left_at)))
        .get();
    let window = (away * WINDOW_PER_AWAY).clamp(WINDOW_M, MAX_WINDOW_M);
    let last = (first + window).min(limit);
    let cost = |along: f64| {
        let there = line.point_at(Meters::new(along));
        driver.distance_to(there).get() + SKIP_WEIGHT * (along - left_at)
    };
    let mut best = (first, cost(first));
    let mut along = first;
    while along < last {
        along = (along + STEP_M).min(last);
        let here = cost(along);
        if here < best.1 {
            best = (along, here);
        }
    }
    Meters::new(best.0)
}

/// Whether `other`, asked for past where `answer` met the line, is shorter by a loop.
#[must_use]
pub fn spares_a_loop(answer: &Polyline, other: &Polyline) -> bool {
    other.length().get() + LEAST_LOOP_M <= answer.length().get()
}

impl Trip {
    /// What to ask for a way back. None on the route, and on a trip with no line to go back to.
    ///
    /// The point to join at is remembered: a line can pass a place twice, and the path that
    /// answers is for the pass that was asked for.
    #[must_use]
    pub fn way_back_ask(&mut self) -> Option<WayBackAsk> {
        self.way_back_ask_past(None)
    }

    /// The same, to join the line just past the place [`Self::way_back_loops`] gave. None when
    /// the driver has gone on past it meanwhile: the first answer is the one to keep then.
    #[must_use]
    pub fn way_back_ask_past(&mut self, past: Option<Meters>) -> Option<WayBackAsk> {
        if self.kind == RouteKind::Direct || self.arrived {
            return None;
        }
        let (from, heading) = self.away_at()?;
        let nearest = self.rejoin_from(from);
        let along = match past {
            Some(past) => {
                let along = (past.get() + STEP_M).min(self.join_limit());
                // Joined further on, more of the line would be left out than a loop is worth.
                (along > nearest.get()).then(|| Meters::new(along))?
            }
            None => nearest,
        };
        // The answer to the first ask may still be the one kept.
        self.asked_before = past.and_then(|_| self.asked_before.or(self.asked_join));
        self.asked_join = Some(along.get());
        let line = self.route.line();
        Some(WayBackAsk {
            from,
            heading,
            to: line.point_at(along),
            to_heading: line.bearing_around(along, Meters::new(HEADING_HALF_M)),
        })
    }

    /// The furthest a way back may join: no stop left to come is passed.
    fn join_limit(&self) -> f64 {
        let length = self.route.line().length().get();
        let stop = self.stops.get(self.next_stop);
        stop.map_or(length, |stop| stop.min(length))
    }

    /// Whether `path`, the answer to the last ask, meets the line past the place asked for and
    /// then drives a loop to come to that place from behind. Gives where it meets the line, for
    /// [`Self::way_back_ask_past`]: joined there, the loop is spared.
    #[must_use]
    pub fn way_back_loops(&self, path: Vec<LatLng>) -> Option<Meters> {
        // A driver who was never on the line is not spared its beginning.
        self.left_at?;
        let asked = self.asked_join?;
        let path = Polyline::new(path).ok()?;
        let length = path.length().get();
        if length > MAX_WINDOW_M {
            return None;
        }
        let end = (asked + MOST_SPARED_M).min(self.join_limit());
        let ahead = self
            .route
            .line()
            .slice(Meters::new(asked), Meters::new(end))
            .ok()?;
        let on_line = |along: f64| {
            let near = ahead.project(path.point_at(Meters::new(along)));
            (near.lateral.get() <= ON_LINE_M).then(|| near.along.get())
        };
        let mut along = 0.0;
        while along + ALONG_LINE_M <= length {
            let third = ALONG_LINE_M / 3.0;
            if let Some(met) = on_line(along)
                && on_line(along + third).is_some()
                && on_line(along + 2.0 * third).is_some()
                && let Some(then) = on_line(along + ALONG_LINE_M)
                && (then - met).abs() >= ALONG_LINE_M / 2.0
            {
                // Met near the end of what was looked at, joining past it leaves out too much.
                let allowed = met + STEP_M <= ahead.length().get();
                let spared = length - along - SKIP_WEIGHT * met;
                return (allowed && spared >= LEAST_LOOP_M).then(|| Meters::new(asked + met));
            }
            along += ALONG_STEP_M;
        }
        None
    }

    /// The driver sees that the road ahead is closed. The route stays as it is: from here on a
    /// way back joins it past that place, which is given. None off the route, with no line, and
    /// where the route ends first.
    /// With no way out before that place, it is tried `further` ahead.
    pub fn mark_closed(&mut self, further: Meters) -> Option<LatLng> {
        if self.kind == RouteKind::Direct || self.arrived || self.deviation == Deviation::OffRoute {
            return None;
        }
        let along = self.cursor?.along.get();
        let line = self.route.line();
        let turn = self
            .route
            .maneuvers()
            .iter()
            .filter(|turn| {
                // At the others the vehicle stays on its street.
                !matches!(
                    turn.kind,
                    ManeuverKind::Depart
                        | ManeuverKind::Arrive
                        | ManeuverKind::Stop
                        | ManeuverKind::Continue
                )
            })
            .map(|turn| turn.at.get())
            .find(|at| *at > along)
            .filter(|at| at - along <= CLOSED_AFTER_TURN_WITHIN_M);
        let at = turn.map_or(along + CLOSED_AHEAD_M, |at| at + CLOSED_PAST_TURN_M);
        let at = at + further.get().max(0.0);
        if !at.is_finite() || at >= line.length().get() {
            return None;
        }
        self.closed_at = Some(at);
        Some(line.point_at(Meters::new(at)))
    }

    /// Where a driver at `from` should join the line.
    fn rejoin_from(&self, from: LatLng) -> Meters {
        let left_at = self
            .left_at
            .or_else(|| {
                // Taken up again off the line, the nearest place on it is the best guess of
                // where the driver had got to.
                self.cursor
                    .filter(|_| self.beginning == Beginning::Unseen)
                    .map(|cursor| cursor.along.get())
            })
            .map(Meters::new);
        let next_stop = self.stops.get(self.next_stop).copied().map(Meters::new);
        // Joined before the closure, the line would only lead into it again. A stop before it
        // is still one to be driven to.
        let closed = self
            .closed_at
            .map(Meters::new)
            .filter(|at| next_stop.is_none_or(|stop| stop > *at));
        let left_at = match (left_at, closed) {
            (Some(left), Some(closed)) if closed > left => Some(closed),
            (None, Some(closed)) => Some(closed),
            _ => left_at,
        };
        rejoin_along(self.route.line(), from, left_at, next_stop)
    }

    /// Where along the line a path that ends at `end`, and was `asked` to join it there, does.
    fn joins_at(&self, end: LatLng, asked: Option<f64>) -> Option<f64> {
        let line = self.route.line();
        // Guessed from the end only for a path that does not end where it was asked to.
        let away = |at: f64| line.point_at(Meters::new(at)).distance_to(end).get();
        let asked = asked.filter(|&at| away(at) <= JOIN_WITHIN_M);
        let about = asked.unwrap_or_else(|| self.rejoin_from(end).get());
        let from = (about - STEP_M).max(0.0);
        let near = line
            .slice(Meters::new(from), Meters::new(about + STEP_M))
            .ok()?
            .project(end);
        // The line can pass there twice within those few meters: nothing nearer, it is as asked.
        let as_asked = asked.filter(|&at| away(at) <= near.lateral.get() + SAME_PLACE_M);
        as_asked.or_else(|| (near.lateral.get() <= JOIN_WITHIN_M).then(|| from + near.along.get()))
    }

    /// Holds the path the road service gave to the first ask. Refused when the driver is no
    /// longer off the route, or the path does not start about where they are.
    pub fn take_way_back(&mut self, path: Vec<LatLng>) -> bool {
        self.hold_way_back(path, self.asked_before.or(self.asked_join))
    }

    /// The same for the path given to [`Self::way_back_ask_past`]. The line can pass one place
    /// twice, so where the path ends does not tell which ask it answers.
    pub fn take_way_back_past(&mut self, path: Vec<LatLng>) -> bool {
        self.hold_way_back(path, self.asked_join)
    }

    /// Lets go of the path held, when the driver goes somewhere else.
    pub fn drop_way_back(&mut self) {
        self.way_back = None;
    }

    fn hold_way_back(&mut self, path: Vec<LatLng>, asked: Option<f64>) -> bool {
        let Ok(path) = Polyline::new(path) else {
            return false;
        };
        let Some(along) = self.way_back_begins(&path) else {
            return false;
        };
        let join = path
            .points()
            .last()
            .and_then(|&end| self.joins_at(end, asked));
        let turns = turns_of(&path, self.route.line(), join);
        self.way_back = Some(WayBack {
            next: turns.partition_point(|turn| turn.at.get() <= along),
            path,
            turns,
            along,
            announced: None,
            away_fixes: 0,
        });
        true
    }

    /// How far along `path` the driver is, when it still begins about where they are. None on
    /// the route.
    #[must_use]
    pub fn way_back_begins(&self, path: &Polyline) -> Option<f64> {
        let here = self
            .seen_at
            .filter(|_| self.deviation == Deviation::OffRoute)?;
        let nearest = path.project(here);
        let along = nearest.along.get();
        (nearest.lateral.get() <= START_WITHIN_M && along <= START_ALONG_M).then_some(along)
    }

    /// The path back that is held, to be drawn.
    #[must_use]
    pub fn way_back_path(&self) -> Option<&[LatLng]> {
        self.way_back.as_ref().map(|way| way.path.points())
    }

    #[must_use]
    pub fn has_way_back(&self) -> bool {
        self.way_back.is_some()
    }

    /// The turns of the way back held, in order. Empty with none held.
    #[must_use]
    pub fn way_back_turns(&self) -> &[Maneuver] {
        self.way_back
            .as_ref()
            .map_or(&[], |way| way.turns.as_slice())
    }

    /// What comes next on the way back held.
    #[must_use]
    pub fn way_back_next(&self) -> Option<WayBackNext<'_>> {
        let way = self.way_back.as_ref()?;
        let left = |at: f64| Meters::new((at - way.along).max(0.0));
        Some(match way.turns.get(way.next) {
            Some(maneuver) => WayBackNext::Turn {
                index: way.next,
                maneuver,
                distance: left(maneuver.at.get()),
            },
            None => WayBackNext::Join {
                distance: left(way.path.length().get()),
            },
        })
    }
}

impl NavEngine {
    /// Follows the way back held: reports its turns, and lets it go once it has served or the
    /// driver goes another way.
    pub(crate) fn follow_way_back(
        &self,
        trip: &mut Trip,
        fix: &Fix,
        speed_mps: f64,
        events: &mut Vec<NavEvent>,
    ) {
        if trip.deviation != Deviation::OffRoute {
            trip.way_back = None;
            return;
        }
        let Some(way) = trip.way_back.as_mut() else {
            return;
        };
        let away = way.path.project(fix.position).lateral.get() > AWAY_M + fix.accuracy.get();
        if away {
            way.away_fixes += 1;
            if way.away_fixes >= AWAY_FIXES {
                trip.way_back = None;
                events.push(NavEvent::WayBackIgnored);
            }
            // Nothing is said of a path the driver may be leaving.
            return;
        }
        way.away_fixes = 0;
        way.along = way.progress(fix.position);
        while way
            .turns
            .get(way.next)
            .is_some_and(|turn| turn.at.get() <= way.along)
        {
            events.push(NavEvent::WayBackTurnPassed { index: way.next });
            way.next += 1;
        }
        let Some(turn) = way.turns.get(way.next) else {
            return;
        };
        let distance = turn.at.get() - way.along;
        let Some(stage) = self.stage_at(distance, speed_mps) else {
            return;
        };
        let said = way
            .announced
            .is_some_and(|(index, last)| index == way.next && last >= stage);
        if !said {
            way.announced = Some((way.next, stage));
            events.push(NavEvent::AnnounceWayBack {
                maneuver: way.next,
                stage,
                distance: Meters::new(distance),
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use dw_geo::Kph;
    use dw_route::{Modifier, Route};

    use super::*;
    use crate::NavConfig;

    const DEGREE_M: f64 = 111_195.0;

    fn at(east_m: f64, north_m: f64) -> LatLng {
        LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
    }

    fn line(points: &[(f64, f64)]) -> Polyline {
        Polyline::new(points.iter().map(|&(e, n)| at(e, n)).collect()).unwrap()
    }

    fn rejoin(line: &Polyline, driver: LatLng, left_at: f64, stop: Option<f64>) -> f64 {
        rejoin_along(
            line,
            driver,
            Some(Meters::new(left_at)),
            stop.map(Meters::new),
        )
        .get()
    }

    #[test]
    fn it_is_never_behind_where_the_line_was_left() {
        let line = line(&[(0.0, 0.0), (5_000.0, 0.0)]);
        // Beside a place long passed: still ahead of where the line was left.
        let along = rejoin(&line, at(200.0, 300.0), 2_000.0, None);
        assert!(along >= 2_100.0 - 1.0, "{along}");
    }

    #[test]
    fn it_does_not_pass_the_next_stop_or_the_end() {
        let line = line(&[(0.0, 0.0), (5_000.0, 0.0)]);
        let driver = at(4_000.0, 300.0);
        assert!((rejoin(&line, driver, 1_000.0, Some(2_000.0)) - 2_000.0).abs() < 1.0);
        assert!(rejoin(&line, at(9_000.0, 0.0), 4_950.0, None) <= line.length().get());
        // A stop behind where the line was left does not pull the point back.
        assert!((rejoin(&line, driver, 3_000.0, Some(500.0)) - 3_000.0).abs() < 1.0);
    }

    #[test]
    fn a_road_driven_both_ways_is_joined_on_the_way_out() {
        // Out 2 km and back on the other side of the street.
        let line = line(&[(0.0, 0.0), (2_000.0, 0.0), (2_000.0, 10.0), (0.0, 10.0)]);
        let along = rejoin(&line, at(600.0, 100.0), 400.0, None);
        assert!((500.0..800.0).contains(&along), "{along}");
    }

    #[test]
    fn a_loop_is_not_joined_at_its_end() {
        let line = line(&[
            (0.0, 0.0),
            (1_000.0, 0.0),
            (1_000.0, 1_000.0),
            (0.0, 1_000.0),
            (0.0, 0.0),
        ]);
        let along = rejoin(&line, at(100.0, 60.0), 50.0, None);
        assert!(along < 600.0, "{along}");
    }

    fn fix(position: LatLng, time_ms: u64) -> Fix {
        Fix {
            position,
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(10.0)),
            bearing: None,
            time_ms,
        }
    }

    fn drive(trip: &mut Trip, places: &[(f64, f64)], clock_s: &mut u64) -> Vec<NavEvent> {
        let engine = NavEngine::new(NavConfig::default());
        let mut events = Vec::new();
        for &(east, north) in places {
            *clock_s += 1;
            engine.update(trip, &fix(at(east, north), *clock_s * 1_000), &mut events);
        }
        events
    }

    /// A trip along 3 km to the east, left at 300 m for a street 80 m to the north.
    fn off_the_line() -> (Arc<Route>, Trip, u64) {
        let line = line(&[(0.0, 0.0), (3_000.0, 0.0)]);
        let route = Arc::new(Route::new(line, Vec::new()).unwrap());
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        let mut clock_s = 0;
        let on: Vec<(f64, f64)> = (0..=30).map(|i| (f64::from(i) * 10.0, 0.0)).collect();
        drive(&mut trip, &on, &mut clock_s);
        assert_eq!(trip.way_back_ask(), None);
        let off: Vec<(f64, f64)> = (1..=8)
            .map(|i| (300.0 + f64::from(i) * 10.0, f64::from(i) * 10.0))
            .collect();
        drive(&mut trip, &off, &mut clock_s);
        (route, trip, clock_s)
    }

    fn path() -> Vec<LatLng> {
        vec![at(380.0, 80.0), at(480.0, 80.0), at(480.0, 0.0)]
    }

    #[test]
    fn the_path_is_held_beside_the_route_and_no_reroute_happens() {
        let (route, mut trip, mut clock_s) = off_the_line();
        let line_before = route.line().points().to_vec();
        let ask = trip.way_back_ask().unwrap();
        assert!(
            ask.to.lng() > at(400.0, 0.0).lng(),
            "ahead of where it was left"
        );
        assert!(trip.take_way_back(path()));
        assert!(trip.has_way_back());

        let back = [
            (400.0, 80.0),
            (430.0, 80.0),
            (460.0, 80.0),
            (480.0, 60.0),
            (480.0, 30.0),
            (480.0, 0.0),
            (500.0, 0.0),
            (520.0, 0.0),
            (540.0, 0.0),
            (560.0, 0.0),
            (580.0, 0.0),
        ];
        assert_eq!(
            trip.way_back_turns().len(),
            2,
            "right, then left onto the line"
        );
        let events = drive(&mut trip, &back, &mut clock_s);
        let joined = events
            .iter()
            .position(|event| *event == NavEvent::BackOnRoute)
            .unwrap();
        let told = |event: &NavEvent| matches!(event, NavEvent::AnnounceWayBack { .. });
        assert!(events[..joined].iter().any(told), "{events:?}");
        assert!(!events[joined..].iter().any(told), "{events:?}");
        assert!(!trip.has_way_back());
        assert!(Arc::ptr_eq(trip.route(), &route));
        assert_eq!(trip.route().line().points(), line_before);
    }

    /// Asked to join at about 480 m, by a street that meets the line at `street`.
    fn round_the_block(street: f64) -> Vec<LatLng> {
        vec![
            at(380.0, 80.0),
            at(street, 80.0),
            at(street, 0.0),
            at(300.0, 0.0),
            at(300.0, -100.0),
            at(200.0, -100.0),
            at(200.0, 0.0),
            at(480.0, 0.0),
        ]
    }

    #[test]
    fn a_way_back_round_the_block_is_asked_for_again_past_where_it_meets_the_line() {
        let (_, mut trip, _) = off_the_line();
        let first = trip.way_back_ask().unwrap();
        let met = trip.way_back_loops(round_the_block(600.0)).unwrap();
        assert!((590.0..=605.0).contains(&met.get()), "{met:?}");

        let second = trip.way_back_ask_past(Some(met)).unwrap();
        assert!(second.to.distance_to(at(met.get() + 50.0, 0.0)).get() < 2.0);
        assert!(second.to.lng() > first.to.lng());
        let straight = vec![at(380.0, 80.0), at(600.0, 80.0), at(600.0, 0.0), second.to];
        // Asked about, it is not taken yet. From elsewhere it would not do.
        let line = |points: &[LatLng]| Polyline::new(points.to_vec()).unwrap();
        assert!(trip.way_back_begins(&line(&straight)).is_some());
        assert_eq!(trip.way_back_begins(&line(&straight[2..])), None);
        assert!(!trip.has_way_back());
        assert_eq!(trip.way_back_loops(straight.clone()), None);
        assert!(trip.take_way_back_past(straight));
    }

    #[test]
    fn a_way_back_that_spares_nothing_or_too_much_is_kept() {
        let (_, mut trip, _) = off_the_line();
        let to = trip.way_back_ask().unwrap().to;
        // Straight to the place asked for, along the line at its end.
        let direct = vec![at(380.0, 80.0), at(400.0, 80.0), at(400.0, 0.0), to];
        assert_eq!(trip.way_back_loops(direct), None);
        // Meeting it so far ahead would leave out too much of what was drawn.
        assert_eq!(trip.way_back_loops(round_the_block(1_200.0)), None);
        // Over the line by a bridge at a slant, and back under it.
        let slanted = vec![
            at(380.0, 80.0),
            at(500.0, 80.0),
            at(700.0, -80.0),
            at(410.0, -300.0),
            to,
        ];
        assert_eq!(trip.way_back_loops(slanted), None);
        let bridge = vec![
            at(380.0, 80.0),
            at(600.0, 80.0),
            at(600.0, -300.0),
            at(410.0, -300.0),
            to,
        ];
        assert_eq!(trip.way_back_loops(bridge), None);
    }

    #[test]
    fn a_way_back_a_little_shorter_leaves_out_no_line_for_that() {
        let of = |length: f64| line(&[(0.0, 0.0), (length, 0.0)]);
        assert!(spares_a_loop(&of(1_079.0), &of(409.0)));
        assert!(!spares_a_loop(&of(1_079.0), &of(1_000.0)));
        assert!(!spares_a_loop(&of(409.0), &of(1_079.0)));
    }

    #[test]
    fn the_first_answer_still_joins_where_it_was_asked_to_after_a_second_ask() {
        // Out and back on one street. The trip is on its way back, off the line at 4,300 m.
        let line = line(&[(0.0, 0.0), (3_000.0, 0.0), (0.0, 0.0)]);
        let route = Arc::new(Route::new(line, Vec::new()).unwrap());
        let mut trip = Trip::new(route, RouteKind::Drawn);
        trip.asked_join = Some(4_400.0);
        trip.asked_before = None;
        trip.left_at = Some(4_300.0);
        trip.seen_at = Some(at(1_700.0, 80.0));
        trip.deviation = Deviation::OffRoute;
        assert!(trip.way_back_ask_past(Some(Meters::new(4_600.0))).is_some());
        assert_eq!(trip.asked_before, Some(4_400.0));
        let joined = trip.joins_at(at(1_600.0, 0.0), trip.asked_before).unwrap();
        assert!((joined - 4_400.0).abs() < 2.0, "{joined}");
        // The next leaving starts anew.
        assert!(trip.way_back_ask().is_some());
        assert_eq!(trip.asked_before, None);
    }

    #[test]
    fn a_junction_the_line_passes_twice_is_joined_as_each_answer_was_asked_to() {
        // East over the junction at 400 m, round a small block, and west over it at 600 m.
        let junction = (400.0, 0.0);
        let line = line(&[
            (0.0, 0.0),
            junction,
            (450.0, 0.0),
            (450.0, 50.0),
            (400.0, 50.0),
            junction,
            (-1_000.0, 0.0),
        ]);
        let turned_back = |second: bool| {
            let route = Arc::new(Route::new(line.clone(), Vec::new()).unwrap());
            let mut trip = Trip::new(route, RouteKind::Drawn);
            trip.asked_before = Some(400.0);
            trip.asked_join = Some(600.0);
            trip.seen_at = Some(at(100.0, 0.0));
            trip.deviation = Deviation::OffRoute;
            // Both come to the junction from the west.
            let path = vec![at(100.0, 0.0), at(400.0, 0.0)];
            assert!(if second {
                trip.take_way_back_past(path)
            } else {
                trip.take_way_back(path)
            });
            let turns = trip.way_back_turns().iter();
            turns
                .filter(|turn| turn.modifier == Some(Modifier::UTurn))
                .count()
        };
        assert_eq!(turned_back(false), 0);
        assert_eq!(turned_back(true), 1);
    }

    #[test]
    fn a_junction_passed_twice_within_a_few_meters_is_joined_at_the_pass_asked_for() {
        // Round a block of 30 m, back over the junction at 400 m.
        let line = line(&[
            (0.0, 0.0),
            (400.0, 0.0),
            (408.0, 0.0),
            (408.0, 7.0),
            (400.0, 7.0),
            (400.0, -500.0),
        ]);
        let route = Arc::new(Route::new(line, Vec::new()).unwrap());
        let trip = Trip::new(route, RouteKind::Drawn);
        for pass in [400.0, 430.0] {
            let joined = trip.joins_at(at(400.0, 0.0), Some(pass)).unwrap();
            assert!((joined - pass).abs() < 0.5, "{joined} for {pass}");
        }
        // An end that is clearly further along is joined there.
        let joined = trip.joins_at(at(400.0, -12.0), Some(430.0)).unwrap();
        assert!((joined - 442.0).abs() < 0.5, "{joined}");
    }

    #[test]
    fn a_driver_who_went_on_past_the_meeting_place_is_not_sent_further_along() {
        let (_, mut trip, _) = off_the_line();
        assert!(trip.way_back_ask().is_some());
        let met = trip.way_back_loops(round_the_block(600.0)).unwrap();
        let asked = trip.asked_join;
        // The answer took its time, and the driver drove on beside the line.
        trip.seen_at = Some(at(1_100.0, 80.0));
        assert_eq!(trip.way_back_ask_past(Some(met)), None);
        assert_eq!((trip.asked_join, trip.asked_before), (asked, None));
    }

    #[test]
    fn a_driver_who_was_never_on_the_line_is_not_spared_its_beginning() {
        let (_, mut trip, _) = off_the_line();
        assert!(trip.way_back_ask().is_some());
        trip.left_at = None;
        assert_eq!(trip.way_back_loops(round_the_block(600.0)), None);
    }

    #[test]
    fn a_loop_is_not_spared_by_passing_a_stop() {
        let (_, mut trip, _) = off_the_line();
        trip.stops = vec![550.0];
        assert!(trip.way_back_ask().is_some());
        assert_eq!(trip.way_back_loops(round_the_block(600.0)), None);
        let ask = trip.way_back_ask_past(Some(Meters::new(540.0))).unwrap();
        assert!(ask.to.distance_to(at(550.0, 0.0)).get() < 2.0);
    }

    /// A trip along a loop of 12 km, begun 150 m beside its last kilometer.
    fn beside_the_end_of_a_loop() -> Trip {
        let line = line(&[
            (0.0, 0.0),
            (3_000.0, 0.0),
            (3_000.0, 3_000.0),
            (0.0, 3_000.0),
            (0.0, 0.0),
        ]);
        let route = Route::new(line, Vec::new()).unwrap();
        Trip::new(Arc::new(route), RouteKind::Drawn)
    }

    fn go_north_beside_it(trip: &mut Trip) {
        let beside: Vec<(f64, f64)> = (0..10)
            .map(|i| (-150.0, 900.0 + f64::from(i) * 10.0))
            .collect();
        drive(trip, &beside, &mut 0);
        assert_eq!(trip.deviation(), Deviation::OffRoute);
    }

    #[test]
    fn a_driver_who_was_never_on_the_line_is_led_to_its_start() {
        let mut trip = beside_the_end_of_a_loop();
        go_north_beside_it(&mut trip);

        let to = trip.way_back_ask().unwrap().to;

        let off = to.distance_to(at(0.0, 0.0)).get();
        assert!(off < 1.0, "{off} m from the start");
    }

    #[test]
    fn a_trip_taken_up_again_off_the_line_goes_on_from_there() {
        let mut trip = beside_the_end_of_a_loop().taken_up();
        go_north_beside_it(&mut trip);

        let to = trip.way_back_ask().unwrap().to;

        let off = to.distance_to(at(0.0, 890.0)).get();
        assert!(off < 60.0, "{off} m from the last kilometer");
    }

    #[test]
    fn a_path_that_starts_far_behind_the_driver_is_refused() {
        let (_, mut trip, _) = off_the_line();
        assert!(!trip.take_way_back(vec![at(-620.0, 80.0), at(480.0, 80.0), at(480.0, 0.0)]));
    }

    #[test]
    fn going_another_way_lets_the_path_go() {
        let (route, mut trip, mut clock_s) = off_the_line();
        assert!(trip.take_way_back(path()));
        let elsewhere = [
            (380.0, 110.0),
            (380.0, 160.0),
            (380.0, 190.0),
            (380.0, 220.0),
        ];
        let events = drive(&mut trip, &elsewhere, &mut clock_s);
        assert!(!trip.has_way_back());
        assert!(Arc::ptr_eq(trip.route(), &route));
        assert!(events.contains(&NavEvent::WayBackIgnored));
        assert!(trip.way_back_next().is_none());
    }

    #[test]
    fn what_comes_next_is_each_turn_and_then_the_line() {
        let (_, mut trip, mut clock_s) = off_the_line();
        assert!(trip.take_way_back(path()));
        let Some(WayBackNext::Turn {
            index: 0,
            maneuver,
            distance,
        }) = trip.way_back_next()
        else {
            panic!("a turn comes first");
        };
        assert_eq!(maneuver.modifier, Some(Modifier::Right));
        assert!((80.0..120.0).contains(&distance.get()), "{distance:?}");

        drive(
            &mut trip,
            &[(410.0, 80.0), (440.0, 80.0), (470.0, 80.0), (480.0, 65.0)],
            &mut clock_s,
        );
        assert!(matches!(
            trip.way_back_next(),
            Some(WayBackNext::Turn { index: 1, .. })
        ));
    }

    #[test]
    fn a_path_that_turns_around_on_its_street_is_followed_out_first() {
        let (_, mut trip, mut clock_s) = off_the_line();
        // On to the east, around, and back west along the other side.
        let around = vec![
            at(380.0, 80.0),
            at(700.0, 80.0),
            at(700.0, 88.0),
            at(300.0, 88.0),
            at(300.0, 0.0),
        ];
        assert!(trip.take_way_back(around));
        drive(
            &mut trip,
            &[(400.0, 85.0), (420.0, 85.0), (440.0, 85.0)],
            &mut clock_s,
        );
        let Some(WayBackNext::Turn { distance, .. }) = trip.way_back_next() else {
            panic!("the turn around is ahead");
        };
        assert!(distance.get() > 200.0, "{distance:?}");
    }

    #[test]
    fn a_path_joins_the_pass_that_was_asked_for() {
        // Out 2 km, 100 m aside, and back.
        let line = line(&[(0.0, 0.0), (2_000.0, 0.0), (2_000.0, 100.0), (0.0, 100.0)]);
        let route = Route::new(line, Vec::new()).unwrap();
        let mut trip = Trip::new(Arc::new(route), RouteKind::Drawn);
        let mut clock_s = 0;
        let on: Vec<(f64, f64)> = (0..=30).map(|i| (f64::from(i) * 10.0, 0.0)).collect();
        drive(&mut trip, &on, &mut clock_s);
        let off: Vec<(f64, f64)> = (1..=8)
            .map(|i| (300.0 + f64::from(i) * 10.0, f64::from(i) * -10.0))
            .collect();
        drive(&mut trip, &off, &mut clock_s);
        assert!(trip.way_back_ask().is_some());
        assert!(trip.asked_join.is_some());
        // As if the way back asked for joined the return leg, at 1500 m east.
        trip.asked_join = Some(2_600.0);

        assert!(trip.take_way_back(vec![
            at(380.0, -80.0),
            at(1_500.0, -80.0),
            at(1_500.0, 100.0),
        ]));

        // North at 1500 m, and left onto the line.
        let turns = trip.way_back_turns();
        assert_eq!(turns.len(), 2, "{turns:?}");
        assert_eq!(turns[1].modifier, Some(Modifier::Left), "{turns:?}");
    }

    #[test]
    fn a_path_for_another_place_or_on_the_route_is_refused() {
        let (route, mut trip, _) = off_the_line();
        assert!(trip.take_way_back(path()));
        let held = trip.way_back_path().map(<[LatLng]>::to_vec);
        assert!(held.is_some());
        assert!(!trip.take_way_back(vec![at(2_000.0, 500.0), at(2_100.0, 500.0)]));
        assert!(!trip.take_way_back(vec![at(380.0, 80.0)]));
        assert_eq!(trip.way_back_path(), held.as_deref());
        let mut fresh = Trip::new(route, RouteKind::Drawn);
        assert!(!fresh.take_way_back(path()));
    }

    #[test]
    fn past_a_closed_road_the_line_is_joined_after_it() {
        let line = line(&[(0.0, 0.0), (3_000.0, 0.0)]);
        let route = Arc::new(Route::new(line, Vec::new()).unwrap());
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        assert!(trip.mark_closed(Meters::ZERO).is_none(), "no position yet");
        let mut clock_s = 0;
        let on: Vec<(f64, f64)> = (0..=30).map(|i| (f64::from(i) * 10.0, 0.0)).collect();
        drive(&mut trip, &on, &mut clock_s);

        let closed = trip.mark_closed(Meters::ZERO).unwrap();
        assert!(
            closed.distance_to(at(360.0, 0.0)).get() < 15.0,
            "{closed:?}"
        );

        let off: Vec<(f64, f64)> = (1..=8).map(|i| (300.0, f64::from(i) * 10.0)).collect();
        drive(&mut trip, &off, &mut clock_s);
        let ask = trip.way_back_ask().unwrap();
        let past = at(0.0, 0.0).distance_to(ask.to).get();
        assert!(past >= 450.0, "joined at {past} m");
        assert!(Arc::ptr_eq(trip.route(), &route));
        assert!(trip.mark_closed(Meters::ZERO).is_none(), "off the route");
    }

    #[test]
    fn a_closed_road_stays_closed_on_the_route_that_takes_over() {
        let whole = line(&[(0.0, 0.0), (2_000.0, 0.0)]);
        let route = Arc::new(Route::new(whole, Vec::new()).unwrap());
        let mut trip = Trip::new(route, RouteKind::Drawn);
        let on: Vec<(f64, f64)> = (0..=30).map(|i| (f64::from(i) * 10.0, 0.0)).collect();
        drive(&mut trip, &on, &mut 0);
        trip.mark_closed(Meters::ZERO).unwrap();
        let next = |from: (f64, f64), to: (f64, f64)| {
            let route = Arc::new(Route::new(line(&[from, to]), Vec::new()).unwrap());
            let mut next = Trip::new(route, RouteKind::Drawn);
            next.carry_from(&trip);
            next.closed_at
        };
        let closed = next((200.0, 0.0), (2_000.0, 0.0)).unwrap();
        assert!((closed - 160.0).abs() < 5.0, "{closed}");
        assert_eq!(next((200.0, 500.0), (2_000.0, 500.0)), None);
    }

    #[test]
    fn with_a_turn_just_ahead_the_street_after_it_is_the_closed_one() {
        let line = line(&[(0.0, 0.0), (400.0, 0.0), (400.0, 2_000.0)]);
        let mut turns = infer_maneuvers(&line);
        // A stop on the way there is no turn.
        let turn = turns
            .iter()
            .position(|turn| turn.kind == ManeuverKind::Turn);
        let mut stop = turns[turn.unwrap()].clone();
        stop.kind = ManeuverKind::Stop;
        stop.at = Meters::new(320.0);
        turns.insert(turn.unwrap(), stop);
        let route = Route::new(line, turns).unwrap();
        let mut trip = Trip::new(Arc::new(route), RouteKind::Drawn);
        let on: Vec<(f64, f64)> = (0..=30).map(|i| (f64::from(i) * 10.0, 0.0)).collect();
        drive(&mut trip, &on, &mut 0);
        let closed = trip.mark_closed(Meters::ZERO).unwrap();
        assert!(
            closed.distance_to(at(400.0, 25.0)).get() < 5.0,
            "{closed:?}"
        );
        // With no way out before it, a place further on is tried.
        let further = trip.mark_closed(Meters::new(100.0)).unwrap();
        assert!(further.distance_to(at(400.0, 125.0)).get() < 5.0);
    }
}
