//! The driving time left, from what is known of the road ahead.
//!
//! `left = known / ratio + missing / pace + costs`
//!
//! `known` is the time the stretches with a limit take at a share of that limit, `ratio` is how
//! fast the driver goes against that expectation, `missing` is the length with no limit, taken
//! at the driver's own `pace`, and `costs` are the waits at turns, stops and lights that sit on
//! the known stretches. With no road data only `missing / pace` remains. The map's kind of road
//! reaches this through the limit: where none is posted, the default of that kind is given.

use std::sync::Arc;

use dw_geo::{LatLng, Meters, Nearby};
use dw_route::{ManeuverKind, RoadLimits, Route, SpeedLimitSource};

use crate::Trip;

/// Traffic and bends keep the average moving speed under a posted limit.
const SIGNED_SHARE: f64 = 0.85;
/// A default is the legal most for a kind of road, and many streets of the kind are slower.
const DEFAULT_SHARE: f64 = 0.75;
/// The least and most one reading counts as against the expected speed. Under half is a jam
/// that does not last the whole way, and over 1.3 would promise speeding all the way.
const RATIO_RANGE: (f64, f64) = (0.5, 1.3);
/// Slowing into a turn and pulling away again.
const TURN_COST_S: f64 = 8.0;
/// A stop on the way: braking, halting and leaving. How long the driver stays is not known.
const STOP_COST_S: f64 = 30.0;
/// About half the lights are red, for about half a minute.
const LIGHT_COST_S: f64 = 15.0;
/// A light further than this from the line is one of another road.
const LIGHT_BESIDE_M: f64 = 12.0;
/// The lights of one junction, mapped one by one, are one wait.
const SAME_LIGHT_M: f64 = 40.0;

/// One stretch with a limit, and what the stretches before it add up to.
#[derive(Debug, Clone, Copy)]
struct Piece {
    from: f64,
    to: f64,
    mps: f64,
    before_s: f64,
    before_m: f64,
}

/// A wait at one place, and the waits before it added up.
#[derive(Debug, Clone, Copy)]
struct Wait {
    along: f64,
    before_s: f64,
}

/// What a route is expected to take, worked out once so that asking is a binary search.
#[derive(Debug, Clone)]
pub(crate) struct Outlook {
    pieces: Vec<Piece>,
    waits: Vec<Wait>,
    known_s: f64,
    known_m: f64,
    waits_s: f64,
    length_m: f64,
}

impl Outlook {
    /// `None` when no stretch has a limit. `lights` are the places of the lights along the
    /// line, in route order.
    fn new(route: &Route, limits: &RoadLimits, lights: &[f64]) -> Option<Self> {
        let length_m = route.line().length().get();
        let (mut known_s, mut known_m) = (0.0, 0.0);
        let pieces: Vec<Piece> = limits
            .stretches()
            .iter()
            .filter_map(|stretch| {
                let from = stretch.from.get();
                let to = stretch.to.get().min(length_m);
                let share = match stretch.source {
                    SpeedLimitSource::Signed => SIGNED_SHARE,
                    SpeedLimitSource::Default => DEFAULT_SHARE,
                };
                let mps = f64::from(stretch.kph) / 3.6 * share;
                if to <= from || mps <= 0.0 {
                    return None;
                }
                let piece = Piece {
                    from,
                    to,
                    mps,
                    before_s: known_s,
                    before_m: known_m,
                };
                known_s += (to - from) / mps;
                known_m += to - from;
                Some(piece)
            })
            .collect();
        if pieces.is_empty() {
            return None;
        }
        let mut outlook = Self {
            pieces,
            waits: Vec::new(),
            known_s,
            known_m,
            waits_s: 0.0,
            length_m,
        };
        outlook.add_waits(route, lights);
        Some(outlook)
    }

    /// The waits on stretches with a limit. Elsewhere the driver's pace already holds them.
    fn add_waits(&mut self, route: &Route, lights: &[f64]) {
        let turns = route.maneuvers().iter().filter_map(|maneuver| {
            let cost = match maneuver.kind {
                ManeuverKind::Turn | ManeuverKind::Roundabout { .. } => TURN_COST_S,
                ManeuverKind::Stop => STOP_COST_S,
                ManeuverKind::Depart
                | ManeuverKind::Continue
                | ManeuverKind::Fork
                | ManeuverKind::Merge
                | ManeuverKind::OnRamp
                | ManeuverKind::OffRamp
                | ManeuverKind::Arrive => return None,
            };
            Some((maneuver.at.get(), cost))
        });
        let lights = lights.iter().map(|&along| (along, LIGHT_COST_S));
        let mut all: Vec<(f64, f64)> = turns
            .chain(lights)
            .filter(|&(along, _)| self.piece_at(along).is_some_and(|p| along < p.to))
            .collect();
        all.sort_by(|a, b| a.0.total_cmp(&b.0));
        let mut total = 0.0;
        self.waits = all
            .into_iter()
            .map(|(along, cost)| {
                let wait = Wait {
                    along,
                    before_s: total,
                };
                total += cost;
                wait
            })
            .collect();
        self.waits_s = total;
    }

    /// The last stretch that starts at or before a place.
    fn piece_at(&self, along: f64) -> Option<&Piece> {
        let after = self.pieces.partition_point(|piece| piece.from <= along);
        self.pieces.get(after.checked_sub(1)?)
    }

    /// The speed expected at a place, in meters per second. None where no limit is known.
    pub(crate) fn expected_mps(&self, along: f64) -> Option<f64> {
        self.piece_at(along)
            .filter(|piece| along < piece.to)
            .map(|piece| piece.mps)
    }

    /// The seconds from a place to the end of the route.
    pub(crate) fn seconds_left(&self, along: f64, ratio: f64, pace_mps: f64) -> f64 {
        let (done_s, done_m) = self.piece_at(along).map_or((0.0, 0.0), |piece| {
            let into = along.min(piece.to) - piece.from;
            (piece.before_s + into / piece.mps, piece.before_m + into)
        });
        let known_s = (self.known_s - done_s).max(0.0);
        let missing_m = (self.length_m - along - (self.known_m - done_m)).max(0.0);
        let passed = self.waits.partition_point(|wait| wait.along <= along);
        let waits_passed_s = self
            .waits
            .get(passed)
            .map_or(self.waits_s, |wait| wait.before_s);
        known_s / ratio + missing_m / pace_mps + (self.waits_s - waits_passed_s)
    }
}

/// Takes one reading of the speed against the expected one into the ratio.
pub(crate) fn blend(ratio: f64, seen_mps: f64, expected_mps: f64, smoothing: f64) -> f64 {
    let sample = (seen_mps / expected_mps).clamp(RATIO_RANGE.0, RATIO_RANGE.1);
    ratio + smoothing * (sample - ratio)
}

/// Where along the route the lights on it are, in route order, the close ones as one.
fn lights_along(route: &Route, signals: &[LatLng]) -> Vec<f64> {
    let mut nearby = Nearby::default();
    let mut found = Vec::new();
    for &signal in signals {
        route.near(signal, Meters::new(LIGHT_BESIDE_M), &mut nearby);
        found.extend(
            nearby
                .hits
                .iter()
                .filter(|hit| hit.lateral.get() <= LIGHT_BESIDE_M)
                .map(|hit| hit.along.get()),
        );
    }
    found.sort_by(f64::total_cmp);
    found.dedup_by(|later, kept| *later - *kept < SAME_LIGHT_M);
    found
}

impl Trip {
    /// Takes the limits of the roads of this route, for the time left.
    pub fn learn_limits(&mut self, limits: Arc<RoadLimits>) {
        self.limits = Some(limits);
        self.look_ahead();
    }

    /// Takes the traffic lights of the map, for the time left.
    pub fn learn_lights(&mut self, signals: &[LatLng]) {
        self.lights = lights_along(&self.route, signals);
        self.look_ahead();
    }

    fn look_ahead(&mut self) {
        let limits = self.limits.as_deref();
        self.outlook = limits.and_then(|limits| Outlook::new(&self.route, limits, &self.lights));
        if self.outlook.is_some()
            && let Some(left) = &mut self.time_left
        {
            left.stale = true;
        }
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::{Kph, Polyline};
    use dw_route::{Maneuver, SegmentTable};

    use super::*;
    use crate::{Fix, NavConfig, NavEngine, RouteKind};

    const DEGREE_M: f64 = 111_195.0;

    fn route(maneuvers: &[(f64, ManeuverKind)]) -> Arc<Route> {
        let points = vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 10_000.0 / DEGREE_M).unwrap(),
        ];
        let maneuvers = maneuvers
            .iter()
            .map(|&(at, kind)| Maneuver {
                at: Meters::new(at),
                kind,
                modifier: None,
                street: None,
            })
            .collect();
        let line = Polyline::new(points).unwrap();
        Arc::new(Route::new(line, maneuvers, SegmentTable::default()).unwrap())
    }

    /// Limits in the form they are kept with a route: `from,to,kph,s|e`.
    fn limits(route: &Route, rows: &str) -> Arc<RoadLimits> {
        let text = format!(
            "dwlimits1,{:.0}\n{rows}",
            route.line().length().get().round()
        );
        Arc::new(RoadLimits::from_bytes(text.as_bytes(), route.line()).unwrap())
    }

    fn fix(route: &Route, along: f64, speed_mps: f64, time_ms: u64) -> Fix {
        Fix {
            position: route.line().point_at(Meters::new(along)),
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(speed_mps)),
            bearing: Some(route.line().bearing_at(Meters::new(along))),
            time_ms,
        }
    }

    fn close(seen: f64, expected: f64) {
        assert!((seen - expected).abs() < 1.0, "{seen} {expected}");
    }

    #[test]
    fn known_stretches_go_by_their_limit_and_the_rest_by_the_pace() {
        let route = route(&[]);
        // 2 km posted at 36 km/h, 2 km by default at 72 km/h, 6 km unknown.
        let limits = limits(&route, "0,2000,36,s\n2000,4000,72,e\n");
        let outlook = Outlook::new(&route, &limits, &[]).unwrap();
        let signed = 2_000.0 / (10.0 * SIGNED_SHARE);
        let default = 2_000.0 / (20.0 * DEFAULT_SHARE);
        close(
            outlook.seconds_left(0.0, 1.0, 12.0),
            signed + default + 500.0,
        );
        close(outlook.seconds_left(3_000.0, 0.5, 12.0), default + 500.0);
        close(outlook.seconds_left(8_000.0, 1.0, 10.0), 200.0);
        assert_eq!(outlook.expected_mps(5_000.0), None);
    }

    #[test]
    fn a_route_with_no_limit_has_no_outlook() {
        let route = route(&[]);
        assert!(Outlook::new(&route, &limits(&route, ""), &[1_000.0]).is_none());
    }

    #[test]
    fn waits_count_on_known_stretches_only_and_are_dropped_once_passed() {
        let route = route(&[
            (1_000.0, ManeuverKind::Turn),
            (2_000.0, ManeuverKind::Stop),
            (3_000.0, ManeuverKind::Fork),
            (9_000.0, ManeuverKind::Turn),
        ]);
        let limits = limits(&route, "0,5000,36,s\n");
        let bare = Outlook::new(&route, &limits, &[]).unwrap();
        let lit = Outlook::new(&route, &limits, &[1_500.0, 7_000.0]).unwrap();
        let driving = 5_000.0 / (10.0 * SIGNED_SHARE) + 500.0;
        close(
            bare.seconds_left(0.0, 1.0, 10.0),
            driving + TURN_COST_S + STOP_COST_S,
        );
        close(
            lit.seconds_left(0.0, 1.0, 10.0) - bare.seconds_left(0.0, 1.0, 10.0),
            LIGHT_COST_S,
        );
        close(
            lit.seconds_left(1_600.0, 1.0, 10.0),
            3_400.0 / (10.0 * SIGNED_SHARE) + 500.0 + STOP_COST_S,
        );
    }

    #[test]
    fn lights_beside_the_line_and_twins_of_one_junction_are_left_out() {
        let route = route(&[]);
        let at =
            |east_m: f64, north_m: f64| LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap();
        let found = lights_along(
            &route,
            &[at(1_000.0, 5.0), at(1_020.0, -5.0), at(3_000.0, 60.0)],
        );
        assert_eq!(found.len(), 1);
        close(found.first().copied().unwrap(), 1_000.0);
    }

    #[test]
    fn the_ratio_is_bounded_and_moves_a_little_with_each_reading() {
        close(blend(1.0, 100.0, 10.0, 0.5) * 100.0, 115.0);
        let mut ratio = 1.0;
        for _ in 0..1_000 {
            ratio = blend(ratio, 1.0, 20.0, 0.02);
        }
        assert!((ratio - RATIO_RANGE.0).abs() < 1e-6, "{ratio}");
    }

    #[test]
    fn new_road_data_is_used_at_the_next_position_and_then_held() {
        let route = route(&[]);
        let engine = NavEngine::new(NavConfig::default());
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        let mut events = Vec::new();
        engine.update(&mut trip, &fix(&route, 0.0, 10.0, 0), &mut events);
        let by_pace = trip.time_left().unwrap().get();

        trip.learn_limits(limits(&route, "0,10000,18,s\n"));
        engine.update(&mut trip, &fix(&route, 10.0, 10.0, 1_000), &mut events);
        let first = trip.time_left().unwrap().get();
        // 18 km/h is far slower than the pace the trip started with.
        assert!(first > 2.0 * by_pace, "{first} {by_pace}");

        // The ratio moves on, and what is shown only counts down until the hold ends.
        for second in 2..=30_u32 {
            let along = 10.0 * f64::from(second);
            let at_ms = 1_000 * u64::from(second);
            engine.update(&mut trip, &fix(&route, along, 10.0, at_ms), &mut events);
            let left = trip.time_left().unwrap().get();
            close(left, first - f64::from(second - 1));
        }
        engine.update(&mut trip, &fix(&route, 310.0, 10.0, 31_000), &mut events);
        let next = trip.time_left().unwrap().get();
        assert!(next < first - 30.0, "driving fast shortens it: {next}");
    }
}
