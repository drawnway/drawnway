//! Whole drives as a phone would report them: a speed that changes, stops at lights, positions
//! a few meters off, a stray one now and then, the signal gone for a while and a way round off
//! the route. Every seed gives the same drive each time.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline};
use dw_route::{Maneuver, ManeuverKind, Route};

use crate::{Fix, NavConfig, NavEngine, NavEvent, RouteKind, Stage, Trip};

const SEEDS: std::ops::RangeInclusive<u64> = 1..=20;
const METERS_PER_DEGREE: f64 = 111_195.0;
const LEG_M: f64 = 900.0;
/// Where each leg ends, in meters east and north of the start: a staircase of four turns.
const CORNERS: [(f64, f64); 5] = [
    (LEG_M, 0.0),
    (LEG_M, LEG_M),
    (2.0 * LEG_M, LEG_M),
    (2.0 * LEG_M, 2.0 * LEG_M),
    (3.0 * LEG_M, 2.0 * LEG_M),
];
/// The way round: it leaves the middle of the third leg, runs this far north of it and
/// comes back down to it.
const DETOUR: [(f64, f64); 4] = [
    (LEG_M + 300.0, LEG_M),
    (LEG_M + 300.0, LEG_M + 160.0),
    (LEG_M + 600.0, LEG_M + 160.0),
    (LEG_M + 600.0, LEG_M),
];
/// No signal is lost this close before a turn: nobody could be told of a turn with no
/// position to tell it from.
const CLEAR_OF_TURN_M: f64 = 450.0;
const LONGEST_GAP_S: u32 = 20;
/// A position this close to the route is on it, whatever a few bad readings say.
const PLAINLY_ON_M: f64 = 25.0;

/// A small generator with a fixed seed, so a failure can be driven again.
struct Random(u64);

impl Random {
    fn new(seed: u64) -> Self {
        Self(seed.wrapping_mul(0x9e37_79b9_7f4a_7c15) | 1)
    }

    /// From 0 up to 1.
    fn next(&mut self) -> f64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        let high = u32::try_from(self.0 >> 32).unwrap();
        f64::from(high) / (f64::from(u32::MAX) + 1.0)
    }

    /// From `-reach` to `reach`.
    fn around(&mut self, reach: f64) -> f64 {
        (self.next() * 2.0 - 1.0) * reach
    }
}

fn at((east, north): (f64, f64)) -> LatLng {
    LatLng::new(north / METERS_PER_DEGREE, east / METERS_PER_DEGREE).unwrap()
}

fn line(points: impl IntoIterator<Item = (f64, f64)>) -> Polyline {
    Polyline::new(points.into_iter().map(at).collect()).unwrap()
}

fn planned() -> Arc<Route> {
    let line = line(std::iter::once((0.0, 0.0)).chain(CORNERS));
    let turns = CORNERS
        .iter()
        .take(CORNERS.len() - 1)
        .map(|&corner| (line.project(at(corner)).along, ManeuverKind::Turn));
    let maneuvers = std::iter::once((Meters::ZERO, ManeuverKind::Depart))
        .chain(turns)
        .chain(std::iter::once((line.length(), ManeuverKind::Arrive)))
        .map(|(at, kind)| Maneuver {
            at,
            kind,
            modifier: None,
            street: None,
        })
        .collect();
    Arc::new(Route::new(line, maneuvers).unwrap())
}

/// The line as it is driven, the way round in it or not.
fn driven(detour: bool) -> Polyline {
    let [first, second, rest @ ..] = CORNERS;
    let way_round = DETOUR.into_iter().filter(|_| detour);
    line(
        [(0.0, 0.0), first, second]
            .into_iter()
            .chain(way_round)
            .chain(rest),
    )
}

/// How wrong the phone is about where it is.
#[derive(Default)]
struct Phone {
    east: f64,
    north: f64,
}

impl Phone {
    /// What it reports of a vehicle that is at `truth`, goes `way` and does `speed`.
    fn reading(
        &mut self,
        random: &mut Random,
        (truth, way, speed): (LatLng, Bearing, f64),
        second: u32,
    ) -> Fix {
        // The error of a phone wanders: much of it stays from one second to the next.
        self.east = 0.7 * self.east + random.around(3.5);
        self.north = 0.7 * self.north + random.around(3.5);
        // One in a while is far off, and says it is not sure.
        let stray = second % 97 == 50;
        let thrown = if stray { 45.0 } else { 0.0 };
        let position = truth
            .destination(Bearing::new(90.0), Meters::new(self.east + thrown))
            .destination(Bearing::new(0.0), Meters::new(self.north + thrown));
        Fix {
            position,
            accuracy: Meters::new(if stray {
                40.0
            } else {
                5.0 + random.next() * 8.0
            }),
            speed: Some(Kph::from_meters_per_second(
                (speed + random.around(0.5)).max(0.0),
            )),
            bearing: Some(Bearing::new(way.degrees() + random.around(12.0))),
            time_ms: u64::from(second) * 1_000,
        }
    }
}

struct Drive {
    events: Vec<NavEvent>,
    /// How far from the route the vehicle really was each time it was said to have left it.
    left_at_m: Vec<f64>,
}

fn drive(seed: u64, detour: bool, kind: RouteKind) -> Drive {
    let route = planned();
    let path = driven(detour);
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(Arc::clone(&route), kind);
    let mut random = Random::new(seed);
    let mut out = Drive {
        events: Vec::new(),
        left_at_m: Vec::new(),
    };
    let turns: Vec<f64> = CORNERS
        .iter()
        .map(|&corner| path.project(at(corner)).along.get())
        .collect();
    let cruise = 8.0 + random.next() * 14.0;
    let (mut along, mut pace) = (0.0_f64, 0.0_f64);
    let mut phone = Phone::default();
    let (mut waiting, mut unseen) = (0_u32, 0_u32);
    let length = path.length().get();
    for second in 0_u32..2_000 {
        let near_turn = turns.iter().any(|&turn| (turn - along).abs() < 60.0);
        let target = if near_turn { 5.0 } else { cruise };
        pace += (target - pace).clamp(-3.0, 2.0);
        if waiting == 0 && random.next() < 0.006 {
            waiting = 5 + second % 20;
        }
        if waiting > 0 {
            waiting -= 1;
            pace = 0.0;
        }
        along = (along + pace).min(length);

        // Nor on the way round, where a gap could hide all of it.
        let on_line = route
            .line()
            .project(path.point_at(Meters::new(along)))
            .lateral;
        let clear = on_line.get() < 1.0
            && turns
                .iter()
                .all(|&turn| turn < along || turn - along > CLEAR_OF_TURN_M);
        if unseen == 0 && clear && random.next() < 0.01 {
            unseen = 1 + second % LONGEST_GAP_S;
        }
        // A gap that would run up to a turn ends before it.
        if unseen > 0 && clear {
            unseen -= 1;
            continue;
        }
        unseen = 0;

        let truth = path.point_at(Meters::new(along));
        let way = path.bearing_at(Meters::new(along));
        let fix = phone.reading(&mut random, (truth, way, pace), second);
        let before = out.events.len();
        engine.update(&mut trip, &fix, &mut out.events);
        let mut new = out.events.iter().skip(before);
        if new.any(|event| matches!(event, NavEvent::OffRoute { .. })) {
            out.left_at_m
                .push(route.line().project(truth).lateral.get());
        }
        if trip.has_arrived() {
            break;
        }
    }
    out
}

/// Every turn of the route was told in time to act and then passed.
fn assert_no_turn_missed(out: &Drive, seed: u64) {
    for turn in 1..CORNERS.len() {
        let told = out.events.iter().any(|event| {
            matches!(event, NavEvent::Announce { maneuver, stage, .. }
                if *maneuver == turn && *stage >= Stage::Prepare)
        });
        assert!(told, "seed {seed}: turn {turn} was not told");
        let passed = out
            .events
            .contains(&NavEvent::ManeuverPassed { index: turn });
        assert!(passed, "seed {seed}: turn {turn} was not passed");
    }
    assert!(
        out.events.contains(&NavEvent::Arrived),
        "seed {seed}: never arrived"
    );
    assert!(
        !out.events.contains(&NavEvent::WrongWay),
        "seed {seed}: told to be going the wrong way"
    );
}

#[test]
fn a_noisy_drive_is_never_said_to_be_off_the_route() {
    for seed in SEEDS {
        for kind in [RouteKind::Drawn, RouteKind::Calculated] {
            let out = drive(seed, false, kind);

            assert_eq!(out.left_at_m, Vec::<f64>::new(), "seed {seed} {kind:?}");
            assert_no_turn_missed(&out, seed);
        }
    }
}

#[test]
fn a_way_round_is_told_once_and_the_turns_after_it_are_not_missed() {
    for seed in SEEDS {
        for kind in [RouteKind::Drawn, RouteKind::Calculated] {
            let out = drive(seed, true, kind);

            assert_eq!(out.left_at_m.len(), 1, "seed {seed} {kind:?}");
            assert!(
                out.left_at_m.iter().all(|&m| m > PLAINLY_ON_M),
                "seed {seed} {kind:?}: {:?}",
                out.left_at_m
            );
            assert!(
                out.events.contains(&NavEvent::BackOnRoute),
                "seed {seed} {kind:?}"
            );
            assert_no_turn_missed(&out, seed);
        }
    }
}

/// Ways to leave the route: straight on at the second corner, and off to the side in the middle
/// of the third leg. Meters east and north, from the start of the route.
const LEFT_BY: [&[(f64, f64)]; 2] = [
    &[(0.0, 0.0), (LEG_M, 0.0), (LEG_M, LEG_M + 600.0)],
    &[
        (0.0, 0.0),
        (LEG_M, 0.0),
        (LEG_M, LEG_M),
        (LEG_M + 300.0, LEG_M),
        (LEG_M + 300.0, LEG_M + 600.0),
    ],
];

/// How many seconds after the vehicle left the route by `way` it is said, at a city speed.
fn seconds_to_notice(seed: u64, way: &[(f64, f64)], kind: RouteKind) -> u32 {
    let route = planned();
    let path = line(way.iter().copied());
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(Arc::clone(&route), kind);
    let mut random = Random::new(seed);
    let mut phone = Phone::default();
    let pace = 7.0 + random.next() * 5.0;
    let mut events = Vec::new();
    let mut left = None;
    let mut along = 0.0;
    for second in 0_u32..600 {
        along += pace;
        let truth = path.point_at(Meters::new(along));
        if route.line().project(truth).lateral.get() > 1.0 {
            left.get_or_insert(second);
        }
        let way = path.bearing_at(Meters::new(along));
        let fix = phone.reading(&mut random, (truth, way, pace), second);
        engine.update(&mut trip, &fix, &mut events);
        if events
            .iter()
            .any(|event| matches!(event, NavEvent::OffRoute { .. }))
        {
            let left = left.expect("said to be off the route while on it");
            return second - left;
        }
    }
    panic!("seed {seed} {kind:?}: never said to have left the route");
}

#[test]
fn a_driver_who_took_another_road_is_noticed_within_seconds() {
    for (kind, usual, most) in [(RouteKind::Calculated, 3, 5), (RouteKind::Drawn, 7, 9)] {
        for way in LEFT_BY {
            let mut took: Vec<u32> = SEEDS
                .map(|seed| seconds_to_notice(seed, way, kind))
                .collect();
            took.sort_unstable();
            assert!(took[took.len() / 2] <= usual, "{kind:?} {took:?}");
            assert!(took[took.len() - 1] <= most, "{kind:?} {took:?}");
        }
    }
}

/// A corner cut wide with positions that lag beside the road is still the corner.
#[test]
fn a_corner_taken_with_poor_positions_is_not_another_road() {
    let route = planned();
    let engine = NavEngine::new(NavConfig::default());
    for aside in [-24.0, -12.0, 12.0, 24.0] {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Calculated);
        let mut events = Vec::new();
        for second in 0_u32..160 {
            let along = Meters::new(f64::from(second) * 9.0);
            let line = route.line();
            let way = line.bearing_at(along);
            let fix = Fix {
                position: line
                    .point_at(along)
                    .destination(Bearing::new(45.0), Meters::new(aside)),
                accuracy: Meters::new(16.0),
                speed: Some(Kph::from_meters_per_second(9.0)),
                bearing: Some(way),
                time_ms: u64::from(second) * 1_000,
            };
            engine.update(&mut trip, &fix, &mut events);
        }
        assert!(
            !events
                .iter()
                .any(|event| matches!(event, NavEvent::OffRoute { .. })),
            "{aside} m aside: {events:?}"
        );
    }
}

/// Positions that shoot past a corner for a moment, as a filter that expects the car to go on does.
#[test]
fn positions_thrown_past_a_corner_are_not_another_road() {
    let route = planned();
    let engine = NavEngine::new(NavConfig::default());
    for start_m in [0.0, 1.0, 2.0, 3.0] {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Calculated);
        let mut events = Vec::new();
        let mut thrown_m = 0.0_f64;
        for second in 0_u32..160 {
            let along = start_m + f64::from(second) * 9.0;
            let past = along - LEG_M;
            let thrown = (0.0..20.0).contains(&past);
            let (position, bearing) = if thrown {
                thrown_m = thrown_m.max(past);
                let beyond = route.line().point_at(Meters::new(LEG_M));
                let on = Bearing::new(90.0);
                (beyond.destination(on, Meters::new(past)), on)
            } else {
                let at = Meters::new(along);
                (route.line().point_at(at), route.line().bearing_at(at))
            };
            let fix = Fix {
                position,
                accuracy: Meters::new(8.0),
                speed: Some(Kph::from_meters_per_second(9.0)),
                bearing: Some(bearing),
                time_ms: u64::from(second) * 1_000,
            };
            engine.update(&mut trip, &fix, &mut events);
        }
        assert!(thrown_m > 10.0, "the corner was not reached");
        assert!(
            !events
                .iter()
                .any(|event| matches!(event, NavEvent::OffRoute { .. })),
            "{start_m}: {events:?}"
        );
    }
}

/// What is said on a calculated route driven at a crawl by `at`, meters east and north for each second.
fn said_at_a_crawl(way: Bearing, seconds: u32, at: impl Fn(f64) -> (f64, f64)) -> Vec<NavEvent> {
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(planned(), RouteKind::Calculated);
    let mut events = Vec::new();
    for second in 0..seconds {
        let fix = Fix {
            position: line([(0.0, 0.0), at(f64::from(second))])
                .points()
                .last()
                .copied()
                .expect("a line has an end"),
            accuracy: Meters::new(8.0),
            speed: Some(Kph::from_meters_per_second(3.0)),
            bearing: Some(way),
            time_ms: u64::from(second) * 1_000,
        };
        engine.update(&mut trip, &fix, &mut events);
    }
    events
}

/// Positions that slide off the road while the car creeps up to a turn, still heading as the road does.
#[test]
fn a_car_creeping_up_to_a_turn_beside_the_line_has_not_taken_another_road() {
    let from = LEG_M - 60.0;
    let events = said_at_a_crawl(Bearing::new(90.0), 20, |second| {
        (from + second * 3.0, -(second * 2.5 - 26.0).clamp(0.0, 24.0))
    });

    let left = events
        .iter()
        .any(|event| matches!(event, NavEvent::OffRoute { .. }));
    assert!(!left, "{events:?}");
}

/// A fork at an angle between the one that tells of another road and the one that tells of the route.
#[test]
fn a_fork_taken_slowly_is_told_once_and_not_taken_back() {
    let angle = 50.0_f64.to_radians();
    // Where the first position past the fork falls decides how far the ones after it are.
    for forked_s in [10.0, 10.2, 10.4, 10.6, 10.8] {
        let events = said_at_a_crawl(Bearing::new(140.0), 40, |second| {
            let gone = (second - forked_s).max(0.0) * 3.0;
            (
                100.0 + second.min(forked_s) * 3.0 + gone * angle.cos(),
                -gone * angle.sin(),
            )
        });

        let left = events
            .iter()
            .filter(|event| matches!(event, NavEvent::OffRoute { .. }))
            .count();
        assert_eq!(left, 1, "{forked_s}: {events:?}");
        assert!(
            !events.contains(&NavEvent::BackOnRoute),
            "{forked_s}: {events:?}"
        );
    }
}

/// The first light of the other road is often a few meters from the corner.
#[test]
fn a_wrong_turn_is_not_taken_back_while_the_car_waits_at_a_light() {
    let engine = NavEngine::new(NavConfig::default());
    for stopped_m in [18.0, 18.5, 19.0, 19.5] {
        let mut trip = Trip::new(planned(), RouteKind::Calculated);
        let mut events = Vec::new();
        for second in 0_u32..40 {
            // The last two positions before it stops are both beside the route.
            let gone = (f64::from(second) * 2.2 - 40.0 + stopped_m % 2.2).clamp(0.0, stopped_m);
            let east = 60.0 + (f64::from(second) * 2.2 + stopped_m % 2.2).min(40.0);
            let moving = gone < stopped_m;
            let fix = Fix {
                position: line([(0.0, 0.0), (east, -gone)])
                    .points()
                    .last()
                    .copied()
                    .expect("a line has an end"),
                accuracy: Meters::new(5.0),
                speed: Some(Kph::from_meters_per_second(if moving { 2.2 } else { 0.0 })),
                bearing: moving.then(|| Bearing::new(if gone > 0.0 { 180.0 } else { 90.0 })),
                time_ms: u64::from(second) * 1_000,
            };
            engine.update(&mut trip, &fix, &mut events);
        }
        assert!(
            events
                .iter()
                .any(|event| matches!(event, NavEvent::OffRoute { .. })),
            "{stopped_m}: {events:?}"
        );
        assert!(
            !events.contains(&NavEvent::BackOnRoute),
            "{stopped_m}: {events:?}"
        );
    }
}
