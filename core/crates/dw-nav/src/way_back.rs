//! A way back to the line, for a driver who left it.
//!
//! The route is never replaced. A path from the road service is only held beside it, to be
//! drawn, and it is let go once the driver is back on the line or goes another way.

use dw_geo::{Bearing, LatLng, Meters, Polyline};

use crate::trip::Beginning;
use crate::{Deviation, Fix, RouteKind, Trip};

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
/// The direction of the line at the point is taken over this much to each side.
const HEADING_HALF_M: f64 = 20.0;
/// A path that starts further from the driver than this is not one for where they are now.
const START_WITHIN_M: f64 = 100.0;
/// While the answer was on its way the driver went on, so they may be this far along it.
const START_ALONG_M: f64 = 500.0;
/// This far from the path, more than the accuracy of the position, is going another way.
const AWAY_M: f64 = 60.0;
const AWAY_FIXES: u32 = 3;

/// The path held for the driver.
#[derive(Debug, Clone)]
pub(crate) struct WayBack {
    path: Polyline,
    away_fixes: u32,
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

impl Trip {
    /// What to ask for a way back. None on the route, and on a trip with no line to go back to.
    #[must_use]
    pub fn way_back_ask(&self) -> Option<WayBackAsk> {
        if self.kind == RouteKind::Direct || self.arrived {
            return None;
        }
        let (from, heading) = self.away_at()?;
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
        let line = self.route.line();
        let next_stop = self.stops.get(self.next_stop).copied().map(Meters::new);
        let along = rejoin_along(line, from, left_at, next_stop);
        Some(WayBackAsk {
            from,
            heading,
            to: line.point_at(along),
            to_heading: line.bearing_around(along, Meters::new(HEADING_HALF_M)),
        })
    }

    /// Holds the path the road service gave. Refused when the driver is no longer off the
    /// route, or the path does not start about where they are.
    pub fn take_way_back(&mut self, path: Vec<LatLng>) -> bool {
        let here = self
            .seen_at
            .filter(|_| self.deviation == Deviation::OffRoute);
        let (Some(here), Ok(path)) = (here, Polyline::new(path)) else {
            return false;
        };
        let nearest = path.project(here);
        if nearest.lateral.get() > START_WITHIN_M || nearest.along.get() > START_ALONG_M {
            return false;
        }
        self.way_back = Some(WayBack {
            path,
            away_fixes: 0,
        });
        true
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

    /// Lets the path go once it has served, or the driver goes another way.
    pub(crate) fn follow_way_back(&mut self, fix: &Fix) {
        if self.deviation != Deviation::OffRoute {
            self.way_back = None;
            return;
        }
        let Some(way) = self.way_back.as_mut() else {
            return;
        };
        let away = way.path.project(fix.position).lateral.get() > AWAY_M + fix.accuracy.get();
        way.away_fixes = if away { way.away_fixes + 1 } else { 0 };
        if way.away_fixes >= AWAY_FIXES {
            self.way_back = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use dw_geo::Kph;
    use dw_route::{Route, SegmentTable};

    use super::*;
    use crate::{NavConfig, NavEngine, NavEvent};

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
        let route = Arc::new(Route::new(line, Vec::new(), SegmentTable::default()).unwrap());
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
        let events = drive(&mut trip, &back, &mut clock_s);
        assert!(events.contains(&NavEvent::BackOnRoute));
        assert!(!trip.has_way_back());
        assert!(Arc::ptr_eq(trip.route(), &route));
        assert_eq!(trip.route().line().points(), line_before);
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
        let route = Route::new(line, Vec::new(), SegmentTable::default()).unwrap();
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
        drive(&mut trip, &elsewhere, &mut clock_s);
        assert!(!trip.has_way_back());
        assert!(Arc::ptr_eq(trip.route(), &route));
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
}
