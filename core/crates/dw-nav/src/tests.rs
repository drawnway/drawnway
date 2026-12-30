//! Simulated drives. Each test builds a route, a path actually driven and one fix per second.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline};
use dw_route::{Maneuver, ManeuverKind, Modifier, Route};

use crate::{
    Confidence, Deviation, Fix, NavConfig, NavEngine, NavEvent, RouteKind, Side, Stage, Trip,
};

const SPEED_MPS: f64 = 10.0;

/// Builds a line from steps in meters east and north of the equator origin.
fn line(steps: &[(f64, f64)]) -> Polyline {
    let degree = 111_195.0;
    let (mut east, mut north) = (0.0, 0.0);
    let mut points = vec![LatLng::new(0.0, 0.0).unwrap()];
    for (d_east, d_north) in steps {
        east += d_east;
        north += d_north;
        points.push(LatLng::new(north / degree, east / degree).unwrap());
    }
    Polyline::new(points).unwrap()
}

fn route(line: Polyline, maneuvers: &[(f64, ManeuverKind)]) -> Arc<Route> {
    let maneuvers = maneuvers
        .iter()
        .map(|&(at, kind)| Maneuver {
            at: Meters::new(at),
            kind,
            modifier: None,
            street: None,
        })
        .collect();
    Arc::new(Route::new(line, maneuvers).unwrap())
}

fn fix_at(path: &Polyline, along: f64, time_ms: u64) -> Fix {
    Fix {
        position: path.point_at(Meters::new(along)),
        accuracy: Meters::new(5.0),
        speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
        bearing: Some(path.bearing_at(Meters::new(along))),
        time_ms,
    }
}

/// One fix per second along `path` between two distances, starting at `start_ms`.
fn fixes(path: &Polyline, from: f64, to: f64, start_ms: u64) -> Vec<Fix> {
    let mut out = Vec::new();
    let mut along = from;
    let mut time_ms = start_ms;
    while along <= to {
        out.push(fix_at(path, along, time_ms));
        along += SPEED_MPS;
        time_ms += 1_000;
    }
    out
}

fn run_all(trip: &mut Trip, fixes: &[Fix]) -> Vec<NavEvent> {
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in fixes {
        engine.update(trip, fix, &mut events);
    }
    events
}

/// Everything that happened except announcements, which have their own tests.
fn run(trip: &mut Trip, fixes: &[Fix]) -> Vec<NavEvent> {
    let mut events = run_all(trip, fixes);
    events.retain(|event| !matches!(event, NavEvent::Announce { .. }));
    events
}

fn announced(events: &[NavEvent]) -> Vec<(usize, Stage, f64)> {
    events
        .iter()
        .filter_map(|event| match event {
            NavEvent::Announce {
                maneuver,
                stage,
                distance,
            } => Some((*maneuver, *stage, distance.get())),
            _ => None,
        })
        .collect()
}

fn l_route() -> Arc<Route> {
    route(
        line(&[(500.0, 0.0), (0.0, 500.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (500.0, ManeuverKind::Turn),
            (1_000.0, ManeuverKind::Arrive),
        ],
    )
}

#[test]
fn a_clean_drive_passes_each_maneuver_once_and_arrives() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    let mut last_along = 0.0;
    for fix in fixes(route.line(), 0.0, 1_000.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
        let along = trip.cursor().unwrap().along.get();
        assert!(along >= last_along - 0.01, "position went backwards");
        last_along = along;
    }
    events.retain(|event| !matches!(event, NavEvent::Announce { .. }));
    assert_eq!(
        events,
        vec![
            NavEvent::ManeuverPassed { index: 0 },
            NavEvent::ManeuverPassed { index: 1 },
            NavEvent::Arrived
        ]
    );
    assert!(trip.has_arrived());
    assert!(trip.remaining().get() <= 30.0);
}

#[test]
fn distance_to_the_next_maneuver_counts_down() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 300.0, 0));
    let left = trip.distance_to_next_maneuver().unwrap().get();
    assert!((left - 200.0).abs() < 1.0, "{left}");
    assert_eq!(trip.cursor().unwrap().confidence, Confidence::High);
}

#[test]
fn turns_close_after_one_another_are_one_run() {
    // Off the middle roadway, past a fork, and onto the ramp, as told on a real avenue. The
    // turn far beyond is not a part of it, and neither is the arrival.
    let turns = [363.0, 415.0, 516.0, 900.0].map(|at| (at, ManeuverKind::Fork));
    let mut all = turns.to_vec();
    all.push((980.0, ManeuverKind::Arrive));
    let route = route(line(&[(1_000.0, 0.0)]), &all);
    let engine = NavEngine::new(NavConfig::default());
    let trip = Trip::new(route, RouteKind::Drawn);
    let run = |index| engine.run_after(&trip, index).len();
    assert_eq!([0, 1, 2, 3, 4, 9].map(run), [2, 1, 0, 0, 0, 0]);
}

#[test]
fn a_run_of_turns_ends_at_a_wide_gap_or_when_it_grows_long() {
    let after_the_first = |at: &[f64]| {
        let turns: Vec<_> = at.iter().map(|&at| (at, ManeuverKind::Fork)).collect();
        let trip = Trip::new(route(line(&[(1_000.0, 0.0)]), &turns), RouteKind::Drawn);
        NavEngine::new(NavConfig::default())
            .run_after(&trip, 0)
            .len()
    };
    // Within the length of a run, but too far from the turn before it.
    assert_eq!(after_the_first(&[100.0, 230.0]), 0);
    // Each one close to the turn before it, but the last too far from the first.
    assert_eq!(after_the_first(&[100.0, 200.0, 300.0]), 1);
}

#[test]
fn a_drive_that_starts_mid_route_reports_nothing_behind_it() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let events = run(&mut trip, &fixes(route.line(), 700.0, 1_000.0, 0));
    assert_eq!(events, vec![NavEvent::Arrived]);
}

#[test]
fn leaving_and_rejoining_a_drawn_route() {
    let route = route(line(&[(2_000.0, 0.0)]), &[]);
    let detour = line(&[
        (500.0, 0.0),
        (0.0, 200.0),
        (300.0, 0.0),
        (0.0, -200.0),
        (700.0, 0.0),
    ]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let events = run(
        &mut trip,
        &fixes(&detour, 0.0, detour.length().get() - 100.0, 0),
    );
    assert_eq!(events.len(), 2, "{events:?}");
    let NavEvent::OffRoute { lateral, rejoin_at } = events[0] else {
        panic!("expected off route first, got {events:?}");
    };
    assert!(lateral.get() > 50.0 && lateral.get() < 80.0, "{lateral:?}");
    assert!((rejoin_at.get() - 500.0).abs() < 5.0, "{rejoin_at:?}");
    assert_eq!(events[1], NavEvent::BackOnRoute);
    assert_eq!(trip.deviation(), Deviation::OnRoute);
    // The driver came back at 800 m and kept going: the cursor is past it.
    assert!(trip.cursor().unwrap().along.get() > 800.0);
}

#[test]
fn a_calculated_route_is_left_sooner_than_a_drawn_one() {
    let line_ = line(&[(2_000.0, 0.0)]);
    let side = line(&[(500.0, 0.0), (0.0, 42.0), (500.0, 0.0)]);
    let route = route(line_, &[]);
    let path = fixes(&side, 0.0, 900.0, 0);
    let mut drawn = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    assert_eq!(run(&mut drawn, &path), vec![]);
    let mut calculated = Trip::new(route, RouteKind::Calculated);
    assert!(matches!(
        run(&mut calculated, &path).first(),
        Some(NavEvent::OffRoute { .. })
    ));
}

#[test]
fn an_out_and_back_route_keeps_to_the_leg_being_driven() {
    let route = route(
        line(&[(1_000.0, 0.0), (-1_000.0, 0.0)]),
        &[(1_000.0, ManeuverKind::Turn)],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let events = run(&mut trip, &fixes(route.line(), 0.0, 600.0, 0));
    assert_eq!(events, vec![]);
    assert!((trip.cursor().unwrap().along.get() - 600.0).abs() < 1.0);
    let events = run(&mut trip, &fixes(route.line(), 610.0, 2_000.0, 61_000));
    assert_eq!(
        events,
        vec![NavEvent::ManeuverPassed { index: 0 }, NavEvent::Arrived]
    );
}

#[test]
fn a_loop_starts_at_its_start_and_ends_at_its_end() {
    let route = route(
        line(&[(250.0, 0.0), (0.0, 250.0), (-250.0, 0.0), (0.0, -250.0)]),
        &[],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let events = run(&mut trip, &fixes(route.line(), 0.0, 20.0, 0));
    assert_eq!(events, vec![]);
    assert!(trip.cursor().unwrap().along.get() < 30.0);
    let events = run(&mut trip, &fixes(route.line(), 30.0, 1_000.0, 3_000));
    assert_eq!(events, vec![NavEvent::Arrived]);
}

#[test]
fn inaccurate_fixes_and_spikes_are_ignored() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 100.0, 0));
    let before = *trip.cursor().unwrap();

    let mut vague = fix_at(route.line(), 110.0, 11_000);
    vague.accuracy = Meters::new(80.0);
    let mut spike = fix_at(route.line(), 120.0, 12_000);
    spike.position = spike
        .position
        .destination(Bearing::new(0.0), Meters::new(2_000.0));
    assert_eq!(run(&mut trip, &[vague, spike]), vec![]);
    let after = *trip.cursor().unwrap();
    assert_eq!(after.along, before.along);
    assert_eq!(after.confidence, Confidence::Low);

    assert_eq!(
        run(&mut trip, &fixes(route.line(), 130.0, 200.0, 13_000)),
        vec![]
    );
    assert_eq!(trip.cursor().unwrap().confidence, Confidence::High);
    assert_eq!(trip.deviation(), Deviation::OnRoute);
}

#[test]
fn a_jump_along_the_route_needs_confirming_and_skips_what_lies_between() {
    let route = route(line(&[(5_000.0, 0.0)]), &[(1_000.0, ManeuverKind::Turn)]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 300.0, 0));

    let far = fixes(route.line(), 3_000.0, 3_040.0, 31_000);
    assert_eq!(run(&mut trip, &far), vec![]);
    let held = trip.cursor().unwrap();
    assert!(held.along.get() < 400.0, "the jump was believed too early");
    assert_eq!(held.confidence, Confidence::Low);

    let events = run(&mut trip, &fixes(route.line(), 3_050.0, 3_100.0, 36_000));
    assert_eq!(events, vec![], "the turn at 1 km was never driven");
    let cursor = trip.cursor().unwrap();
    assert!(cursor.along.get() > 3_000.0);
    assert_eq!(cursor.confidence, Confidence::High);
    assert_eq!(cursor.next_maneuver, 1);
}

#[test]
fn driving_the_route_backwards_is_reported_once() {
    let forward = line(&[(2_000.0, 0.0)]);
    let backward = line(&[(2_000.0, 0.0), (-2_000.0, 0.0)]);
    let route = route(forward, &[]);
    let mut trip = Trip::new(route, RouteKind::Drawn);
    // The second leg of `backward` runs the route from its end to its start.
    let events = run(&mut trip, &fixes(&backward, 2_500.0, 2_800.0, 0));
    assert_eq!(events, vec![NavEvent::WrongWay]);
}

#[test]
fn a_fix_that_is_not_newer_than_the_last_one_is_ignored() {
    let path = line(&[(2_000.0, 0.0)]);
    let route = route(path.clone(), &[(0.0, ManeuverKind::Depart)]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(&path, 0.0, 100.0, 10_000));
    let before = trip.cursor().unwrap().along;

    // The same instant again, then one from the past, both far ahead on the route.
    let stale = [fix_at(&path, 900.0, 20_000), fix_at(&path, 1_200.0, 5_000)];
    assert_eq!(run(&mut trip, &stale), vec![]);
    let cursor = trip.cursor().unwrap();
    assert_eq!(cursor.along, before);
    assert_eq!(cursor.confidence, Confidence::Low);

    // Time moves on and the drive continues from where it was.
    assert_eq!(run(&mut trip, &fixes(&path, 110.0, 150.0, 21_000)), vec![]);
    let cursor = trip.cursor().unwrap();
    assert!((cursor.along.get() - 150.0).abs() < 1.0);
    assert_eq!(cursor.confidence, Confidence::High);
}

#[test]
fn a_speed_that_is_not_a_number_does_not_spread() {
    let path = line(&[(1_000.0, 0.0), (0.0, 300.0)]);
    let route = route(
        path.clone(),
        &[
            (0.0, ManeuverKind::Depart),
            (1_000.0, ManeuverKind::Turn),
            (1_300.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let drive: Vec<Fix> = fixes(&path, 0.0, 1_300.0, 0)
        .into_iter()
        .map(|fix| Fix {
            speed: Some(Kph::new(f64::NAN)),
            ..fix
        })
        .collect();
    let events = run_all(&mut trip, &drive);
    assert_eq!(events.last(), Some(&NavEvent::Arrived));
    for (_, _, distance) in announced(&events) {
        assert!(distance.is_finite());
    }
    let cursor = trip.cursor().unwrap();
    assert!(cursor.speed.get().is_finite() && cursor.along.get().is_finite());
}

#[test]
fn the_early_cue_is_given_at_motorway_speed() {
    let speed_mps = 30.0;
    let path = line(&[(5_000.0, 0.0), (0.0, 500.0)]);
    let route = route(
        path.clone(),
        &[
            (0.0, ManeuverKind::Depart),
            (5_000.0, ManeuverKind::Turn),
            (5_500.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let mut drive = Vec::new();
    let (mut along, mut time_ms) = (0.0, 0);
    while along <= 4_900.0 {
        drive.push(Fix {
            speed: Some(Kph::from_meters_per_second(speed_mps)),
            ..fix_at(&path, along, time_ms)
        });
        along += speed_mps;
        time_ms += 1_000;
    }
    let said = announced(&run_all(&mut trip, &drive));
    let stages: Vec<Stage> = said.iter().map(|&(_, stage, _)| stage).collect();
    assert_eq!(stages, vec![Stage::Far, Stage::Prepare, Stage::Now]);
    // "Prepare" is 600 m out at this speed, so the early cue is 1.5 km out.
    assert!((said[0].2 - 1_500.0).abs() <= speed_mps + 1.0, "{said:?}");
}

#[test]
fn each_stage_is_announced_once_and_in_order() {
    let route = route(
        line(&[(2_000.0, 0.0), (0.0, 500.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (2_000.0, ManeuverKind::Turn),
            (2_500.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let said = announced(&run_all(&mut trip, &fixes(route.line(), 0.0, 2_500.0, 0)));
    let stages: Vec<(usize, Stage)> = said.iter().map(|&(m, stage, _)| (m, stage)).collect();
    assert_eq!(
        stages,
        vec![
            (1, Stage::Far),
            (1, Stage::Prepare),
            (1, Stage::Now),
            (2, Stage::Prepare),
            (2, Stage::Now)
        ]
    );
    assert!((said[0].2 - 1_000.0).abs() <= SPEED_MPS + 1.0, "{said:?}");
    assert!((said[1].2 - 300.0).abs() <= SPEED_MPS + 1.0, "{said:?}");
    assert!((said[2].2 - 50.0).abs() <= SPEED_MPS + 1.0, "{said:?}");
}

#[test]
fn joining_close_to_a_maneuver_skips_the_earlier_stages() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let said = announced(&run_all(&mut trip, &fixes(route.line(), 470.0, 520.0, 0)));
    assert_eq!(
        said.first().map(|&(m, stage, _)| (m, stage)),
        Some((1, Stage::Now))
    );
    assert!(
        !said
            .iter()
            .any(|&(m, stage, _)| m == 1 && stage != Stage::Now)
    );
}

#[test]
fn nothing_is_announced_off_the_route() {
    let route = route(line(&[(2_000.0, 0.0)]), &[(1_000.0, ManeuverKind::Turn)]);
    let beside = line(&[(0.0, 200.0), (2_000.0, 0.0)]);
    let mut trip = Trip::new(route, RouteKind::Drawn);
    let events = run_all(&mut trip, &fixes(&beside, 200.0, 1_500.0, 0));
    assert_eq!(announced(&events), vec![]);
}

#[test]
fn nothing_happens_after_arrival() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 900.0, 1_000.0, 0));
    assert!(trip.has_arrived());
    assert_eq!(
        run(&mut trip, &fixes(route.line(), 0.0, 100.0, 60_000)),
        vec![]
    );
}

#[test]
#[ignore = "set DW_GPX_DIR to a folder of GPX files"]
#[expect(
    clippy::disallowed_methods,
    clippy::print_stdout,
    reason = "a local test, never part of the core: it reads real routes from disk and times them"
)]
fn replays_every_route_in_a_local_folder() {
    let folder = std::env::var("DW_GPX_DIR").unwrap();
    let mut seen = 0;
    for entry in std::fs::read_dir(folder).unwrap() {
        let path = entry.unwrap().path();
        if path.extension().is_none_or(|extension| extension != "gpx") {
            continue;
        }
        let file = dw_route::DrawnFile::from_gpx(&std::fs::read(&path).unwrap()).unwrap();
        for drawn in file.lines {
            let maneuvers = dw_route::infer_maneuvers(&drawn.line);
            let count = maneuvers.len();
            let route = Arc::new(Route::new(drawn.line, maneuvers).unwrap());
            let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
            let started = std::time::Instant::now();
            let driven = fixes(route.line(), 0.0, route.line().length().get(), 0);
            let events = run(&mut trip, &driven);
            let per_fix = started.elapsed() / u32::try_from(driven.len()).unwrap();
            let passed = events
                .iter()
                .filter(|e| matches!(e, NavEvent::ManeuverPassed { .. }))
                .count();
            let other: Vec<_> = events
                .iter()
                .filter(|e| !matches!(e, NavEvent::ManeuverPassed { .. } | NavEvent::Arrived))
                .collect();
            println!(
                "route {seen}: {} fixes, {passed}/{count} maneuvers, {per_fix:?} per fix, other {other:?}",
                driven.len()
            );
            assert!(trip.has_arrived());
            assert_eq!(other.len(), 0);
            assert_eq!(
                passed,
                count - 1,
                "every maneuver but the arrival is passed"
            );
            seen += 1;
        }
    }
    assert!(seen > 0);
}

#[test]
fn the_time_left_follows_the_pace_and_only_counts_down_between_estimates() {
    let route = route(
        line(&[(20_000.0, 0.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (20_000.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    assert_eq!(trip.time_left(), None);
    run(&mut trip, &fixes(route.line(), 0.0, 0.0, 0));
    let first = trip.time_left().unwrap().get();
    // 20 km at the starting pace, nudged once towards the 10 m/s being driven.
    assert!((first - 20_000.0 / 10.98).abs() < 1.0, "{first}");

    // Twenty more seconds: the estimate is the same one, twenty seconds shorter.
    run(&mut trip, &fixes(route.line(), 10.0, 200.0, 1_000));
    let held = trip.time_left().unwrap().get();
    assert!((first - held - 20.0).abs() < 1e-6, "{first} {held}");

    // After the hold it is worked out again, from the distance left and the learned pace.
    run(&mut trip, &fixes(route.line(), 210.0, 3_000.0, 21_000));
    let pace = trip.pace_mps.unwrap();
    assert!(pace < 10.98 && pace > 10.0, "{pace}");
    let left = trip.time_left().unwrap().get();
    assert!(
        left < 17_000.0 / 10.0 && left > 17_000.0 / 11.0 - 30.0,
        "{left}"
    );
}

#[test]
fn waiting_at_a_light_does_not_change_the_pace() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 100.0, 0));
    let pace = trip.pace_mps;
    let stopped: Vec<Fix> = (0..60)
        .map(|second| Fix {
            speed: Some(Kph::ZERO),
            ..fix_at(route.line(), 100.0, 11_000 + second * 1_000)
        })
        .collect();
    run(&mut trip, &stopped);
    assert_eq!(trip.pace_mps, pace);
}

#[test]
fn the_speed_shown_moves_smoothly_and_the_trip_keeps_its_totals() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 200.0, 0));
    assert!((trip.cursor().unwrap().speed.get() - 36.0).abs() < 1e-6);
    // One reading at twice the speed moves the needle part of the way.
    let spike = Fix {
        speed: Some(Kph::from_meters_per_second(2.0 * SPEED_MPS)),
        ..fix_at(route.line(), 210.0, 21_000)
    };
    run(&mut trip, &[spike]);
    let shown = trip.cursor().unwrap().speed.get();
    assert!(shown > 40.0 && shown < 60.0, "{shown}");
    assert!((trip.driven().get() - 210.0).abs() < 1.0);
    assert!((trip.elapsed().get() - 21.0).abs() < 1e-9);
}

#[test]
fn bad_fixes_do_not_reset_the_time_driven_and_wandering_adds_no_distance() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 200.0, 0));
    assert!((trip.driven().get() - 200.0).abs() < 1.0);
    let left = trip.time_left().unwrap().get();

    // Standing at a light, the position wanders a few meters back and forth.
    let wander: Vec<Fix> = (0..20)
        .map(|step| {
            let along = if step % 2 == 0 { 196.0 } else { 200.0 };
            let mut fix = fix_at(route.line(), along, 21_000 + step * 1_000);
            fix.speed = Some(Kph::from_meters_per_second(0.0));
            fix
        })
        .collect();
    run(&mut trip, &wander);
    assert!(
        (trip.driven().get() - 200.0).abs() < 1.0,
        "{:?}",
        trip.driven()
    );

    // Three fixes too vague to use, as in a garage: the engine drops its reference fix.
    let vague: Vec<Fix> = (0..3)
        .map(|step| {
            let mut fix = fix_at(route.line(), 200.0, 41_000 + step * 1_000);
            fix.accuracy = Meters::new(80.0);
            fix
        })
        .collect();
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in &vague {
        assert!(!engine.update(&mut trip, fix, &mut events));
    }
    // The clock of the trip is the last fix that was used, 40 s in.
    assert!((trip.elapsed().get() - 40.0).abs() < 0.001);
    assert!(trip.time_left().unwrap().get() < left);
}

#[test]
fn a_receiver_standing_still_adds_no_distance_and_time_never_runs_backwards() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 200.0, 0));
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();

    // Stopped, the position drifts four meters ahead and comes back.
    for (step, along) in [204.0, 200.0, 204.0].into_iter().enumerate() {
        let mut fix = fix_at(route.line(), along, 21_000 + step as u64 * 1_000);
        fix.speed = Some(Kph::from_meters_per_second(0.0));
        assert!(engine.update(&mut trip, &fix, &mut events));
    }
    assert!(
        (trip.driven().get() - 200.0).abs() < 1.0,
        "{:?}",
        trip.driven()
    );

    // Driving on, the meters between are counted once.
    run(&mut trip, &fixes(route.line(), 210.0, 300.0, 24_000));
    assert!(
        (trip.driven().get() - 300.0).abs() < 1.0,
        "{:?}",
        trip.driven()
    );
    let elapsed = trip.elapsed().get();

    // The reference fix is dropped after vague readings, then a fix from the past arrives.
    for step in 0..3 {
        let mut vague = fix_at(route.line(), 300.0, 40_000 + step * 1_000);
        vague.accuracy = Meters::new(80.0);
        assert!(!engine.update(&mut trip, &vague, &mut events));
    }
    let late = fix_at(route.line(), 300.0, 5_000);
    assert!(!engine.update(&mut trip, &late, &mut events));
    assert!((trip.elapsed().get() - elapsed).abs() < 0.001);
}

#[test]
fn a_position_waiting_to_be_believed_still_updates_the_speed_shown() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    run(&mut trip, &fixes(route.line(), 0.0, 100.0, 0));
    let before = trip.cursor().unwrap().speed.get();
    assert!(before > 30.0);

    // Far along the route and standing still: a jump that needs more fixes to be believed.
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    let mut far = fix_at(route.line(), 900.0, 111_000);
    far.speed = Some(Kph::from_meters_per_second(0.0));
    assert!(engine.update(&mut trip, &far, &mut events));
    let cursor = trip.cursor().unwrap();
    assert!(
        (cursor.along.get() - 100.0).abs() < 15.0,
        "the place is not believed yet"
    );
    assert!(cursor.speed.get() < before, "{:?}", cursor.speed);
}

#[test]
fn a_break_in_the_trip_forgets_what_was_half_decided_before_it() {
    let line = Polyline::new(vec![
        LatLng::new(0.0, 0.0).unwrap(),
        LatLng::new(0.0, 0.01).unwrap(),
    ])
    .unwrap();
    let route = route(line, &[]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    trip.reversing_since_ms = Some(1_000);
    trip.wrong_way_reported = true;
    trip.deviation = Deviation::Leaving { fixes: 1 };
    trip.shown_speed_mps = Some(20.0);
    trip.pending_jump = Some(crate::trip::PendingJump {
        along: 500.0,
        confirmations: 1,
    });
    trip.forget_last_fix();
    // One fix after the break must not finish a count started before it.
    assert_eq!(trip.reversing_since_ms, None);
    assert!(!trip.wrong_way_reported);
    assert!(trip.pending_jump.is_none());
    assert_eq!(trip.deviation, Deviation::OnRoute);
    assert_eq!(trip.shown_speed_mps, None);

    // Being off the route is a fact, not a count: it stays.
    trip.deviation = Deviation::OffRoute;
    trip.forget_last_fix();
    assert_eq!(trip.deviation, Deviation::OffRoute);
}

fn straight() -> Arc<Route> {
    let line = Polyline::new(vec![
        LatLng::new(0.0, 0.0).unwrap(),
        LatLng::new(0.0, 0.1).unwrap(),
    ])
    .unwrap();
    route(line, &[])
}

#[test]
fn one_wild_reading_after_a_break_does_not_become_the_top_speed() {
    let route = straight();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    // The first reading is 180 km/h, the receiver then says the vehicle stands still.
    let mut wild = fix_at(route.line(), 0.0, 0);
    wild.speed = Some(Kph::from_meters_per_second(50.0));
    engine.update(&mut trip, &wild, &mut events);
    // A later reading on its own does not ride on the wild one either.
    for (second, speed) in [(1_u64, 0.0), (2, 20.0), (3, 0.0)] {
        let mut next = fix_at(route.line(), 0.0, second * 1_000);
        next.speed = Some(Kph::from_meters_per_second(speed));
        engine.update(&mut trip, &next, &mut events);
    }
    assert!(trip.top_speed_mps < 1.0, "{}", trip.top_speed_mps);
}

#[test]
fn a_speed_shown_while_a_far_place_waits_to_be_believed_counts_for_the_top_speed() {
    let route = straight();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in fixes(route.line(), 0.0, 200.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
    }
    let before = trip.top_speed_mps;
    assert!(
        (SPEED_MPS - 0.1..SPEED_MPS + 0.1).contains(&before),
        "{before}"
    );
    // After a break, a place far ahead waits to be believed. Its speed is shown meanwhile.
    trip.forget_last_fix();
    for second in 1..=2_u64 {
        let mut far = fix_at(route.line(), 8_000.0, 30_000 + second * 1_000);
        far.speed = Some(Kph::from_meters_per_second(2.0 * SPEED_MPS));
        engine.update(&mut trip, &far, &mut events);
        assert_eq!(trip.cursor().unwrap().confidence, Confidence::Low);
    }
    assert!(trip.top_speed_mps > before + 1.0, "{}", trip.top_speed_mps);
}

#[test]
fn a_trip_continued_holds_no_believed_place() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in fixes(route.line(), 0.0, 300.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
    }
    trip.forget_last_fix();
    assert_eq!(trip.cursor().unwrap().confidence, Confidence::Low);
}

/// A place a kilometer east of where the driver is, with no road known to it, and the way the
/// driver finds to it: north, east and back south.
fn place_and_the_way_found() -> (Arc<Route>, Polyline) {
    let straight = route(line(&[(1_000.0, 0.0)]), &[]);
    let found = line(&[(0.0, 600.0), (1_000.0, 0.0), (0.0, -600.0)]);
    (straight, found)
}

#[test]
fn straight_to_a_place_nobody_is_told_they_left_a_line() {
    let (straight, found) = place_and_the_way_found();
    let length = found.length().get();
    let drive = fixes(&found, 0.0, length, 0);

    let mut direct = Trip::new(Arc::clone(&straight), RouteKind::Direct);
    let mut events = run_all(&mut direct, &drive);
    events.retain(|event| !matches!(event, NavEvent::PlaceAt { .. }));
    assert_eq!(events, vec![NavEvent::Arrived]);
    assert!(direct.has_arrived());
    assert_eq!(direct.deviation(), Deviation::OnRoute);
    assert_eq!(direct.off_route_by(), None);

    // The same drive on a line that was drawn to be followed is a drive off it.
    let mut drawn = Trip::new(straight, RouteKind::Drawn);
    let events = run_all(&mut drawn, &drive);
    assert!(
        events
            .iter()
            .any(|event| matches!(event, NavEvent::OffRoute { .. }))
    );
}

#[test]
fn straight_to_a_place_the_distance_and_the_direction_are_those_of_the_place() {
    let (straight, found) = place_and_the_way_found();
    let place = *straight.line().points().last().unwrap();
    let mut trip = Trip::new(straight, RouteKind::Direct);
    assert_eq!(trip.turn_toward(), None);

    // At the start the place is a kilometer to the east. Which way the vehicle faces is not
    // known before it moves, so no side is given.
    run(&mut trip, &[fix_at(&found, 0.0, 0)]);
    assert!((trip.remaining().get() - 1_000.0).abs() < 1.0);
    assert_eq!(trip.turn_toward(), None);

    // Up north the place is farther than it was, and the trip says so.
    let corner = fix_at(&found, 600.0, 60_000);
    run(&mut trip, &[corner]);
    let left = corner.position.distance_to(place).get();
    assert!(left > 1_100.0);
    assert!((trip.remaining().get() - left).abs() < 1e-6);
    // The vehicle is drawn where the driver is, not on the straight line.
    assert_eq!(trip.cursor().unwrap().snapped, corner.position);

    // Right above the place, it is due south.
    run(&mut trip, &[fix_at(&found, 1_600.0, 160_000)]);
    assert!((trip.remaining().get() - 600.0).abs() < 1.0);
    // It was reached driving east, so it is a quarter turn to the right.
    assert!((trip.turn_toward().unwrap() - 90.0).abs() < 0.5);
    assert!(!trip.has_arrived());
}

#[test]
fn straight_to_a_place_the_trip_ends_within_reach_and_counts_what_was_driven() {
    let (straight, found) = place_and_the_way_found();
    let length = found.length().get();
    let mut trip = Trip::new(straight, RouteKind::Direct);
    let events = run_all(&mut trip, &fixes(&found, 0.0, length, 0));
    assert_eq!(
        events
            .iter()
            .filter(|event| **event == NavEvent::Arrived)
            .count(),
        1
    );
    // It ends once the place is within reach, a little before the last fix of the drive.
    assert!(trip.remaining().get() <= NavConfig::default().arrival_m);
    let driven = trip.driven().get();
    assert!(
        (length - 2.0 * NavConfig::default().arrival_m..=length).contains(&driven),
        "{driven} of {length}"
    );
    // The way there is not known, so no time left is made up for it.
    assert!(trip.time_left().is_none());
}

#[test]
fn straight_to_a_place_a_driver_standing_still_keeps_the_way_they_pointed() {
    let (straight, found) = place_and_the_way_found();
    let mut trip = Trip::new(straight, RouteKind::Direct);
    // Driving north: the vehicle points north, though the place is to the east.
    run(&mut trip, &fixes(&found, 0.0, 100.0, 0));
    let north = trip.cursor().unwrap().bearing;
    assert!(north.difference(Bearing::new(0.0)) < 0.5);
    let driven = trip.driven().get();

    // Stopped, with a receiver that reports a heading of its own and wanders a little.
    let mut stopped = fix_at(&found, 102.0, 20_000);
    stopped.speed = Some(Kph::from_meters_per_second(0.0));
    stopped.bearing = Some(Bearing::new(250.0));
    run(&mut trip, &[stopped]);
    assert_eq!(trip.cursor().unwrap().bearing, north);
    assert!((trip.driven().get() - driven).abs() < 1e-9);
}

#[test]
fn straight_to_a_place_the_vehicle_points_the_way_it_moved_whatever_the_receiver_says() {
    let (straight, found) = place_and_the_way_found();
    let mut trip = Trip::new(straight, RouteKind::Direct);
    // An emulator, and some receivers, report north for a heading they do not have.
    let with_no_heading = |from: f64, to: f64, start_ms: u64| {
        let mut drive = fixes(&found, from, to, start_ms);
        for fix in &mut drive {
            fix.bearing = Some(Bearing::new(0.0));
        }
        drive
    };
    // Before any move the vehicle faces the place, to the east.
    run(&mut trip, &with_no_heading(0.0, 0.0, 0));
    assert!(
        trip.cursor()
            .unwrap()
            .bearing
            .difference(Bearing::new(90.0))
            < 0.5
    );
    // North along the first stretch, then east along the second.
    run(&mut trip, &with_no_heading(15.0, 600.0, 1_000));
    assert!(trip.cursor().unwrap().bearing.difference(Bearing::new(0.0)) < 0.5);
    run(&mut trip, &with_no_heading(615.0, 900.0, 60_000));
    assert!(
        trip.cursor()
            .unwrap()
            .bearing
            .difference(Bearing::new(90.0))
            < 0.5
    );
}

#[test]
fn straight_to_a_place_the_driver_is_told_how_far_it_is_at_each_mark_once() {
    let (straight, found) = place_and_the_way_found();
    let mut trip = Trip::new(straight, RouteKind::Direct);
    let events = run_all(&mut trip, &fixes(&found, 0.0, found.length().get(), 0));
    let told: Vec<(f64, Side)> = events
        .iter()
        .filter_map(|event| match event {
            NavEvent::PlaceAt { distance, side } => Some((distance.get(), *side)),
            _ => None,
        })
        .collect();
    // The way found first goes 600 m north, away from the place, so each mark is passed on
    // the way back in: 1 km and 500 m going east and then south, 200 m with the place ahead.
    let marks: Vec<f64> = told
        .iter()
        .map(|(left, _)| (left / 10.0).round() * 10.0)
        .collect();
    assert_eq!(marks, vec![990.0, 490.0, 190.0], "{told:?}");
    assert!(
        told.iter().all(|&(_, side)| side == Side::Ahead),
        "{told:?}"
    );
    assert_eq!(events.last(), Some(&NavEvent::Arrived));
}

#[test]
fn straight_to_a_place_a_side_is_a_quarter_of_the_way_round() {
    let east = Bearing::new(90.0);
    assert_eq!(Side::of(east, Bearing::new(90.0)), Side::Ahead);
    assert_eq!(Side::of(east, Bearing::new(50.0)), Side::Ahead);
    assert_eq!(Side::of(east, Bearing::new(0.0)), Side::Right);
    assert_eq!(Side::of(east, Bearing::new(270.0)), Side::Behind);
    assert_eq!(Side::of(east, Bearing::new(180.0)), Side::Left);
    // Across north the turn does not go the long way round.
    assert_eq!(
        Side::of(Bearing::new(10.0), Bearing::new(350.0)),
        Side::Ahead
    );
    assert_eq!(
        Side::of(Bearing::new(350.0), Bearing::new(80.0)),
        Side::Left
    );
}

#[test]
fn straight_to_a_place_moving_away_is_said_once_until_the_driver_comes_nearer() {
    let straight = route(line(&[(1_000.0, 0.0)]), &[]);
    // West, away from the place; back east past the start; then west again.
    let away = line(&[(-600.0, 0.0)]);
    let back = line(&[(-600.0, 0.0), (800.0, 0.0)]);
    let again = line(&[(200.0, 0.0), (-500.0, 0.0)]);
    let count = |events: &[NavEvent]| {
        events
            .iter()
            .filter(|event| matches!(event, NavEvent::MovingAway))
            .count()
    };
    let mut trip = Trip::new(straight, RouteKind::Direct);
    // A way round of 200 m is not a mistake. Past a quarter more than the nearest, it is.
    let first = run_all(&mut trip, &fixes(&away, 0.0, 200.0, 0));
    assert_eq!(count(&first), 0);
    let farther = run_all(&mut trip, &fixes(&away, 210.0, 600.0, 20_000));
    assert_eq!(count(&farther), 1);
    // Coming back says nothing, and going away again is news again.
    let returning = run_all(&mut trip, &fixes(&back, 600.0, 1_400.0, 60_000));
    assert_eq!(count(&returning), 0);
    let leaving = run_all(&mut trip, &fixes(&again, 0.0, 700.0, 200_000));
    assert_eq!(count(&leaving), 1);
}

#[test]
fn off_the_route_the_driver_is_shown_the_way_back_to_the_line() {
    // A line going north, and a driver who leaves it to the east and then drives north,
    // 200 m beside it.
    let route = route(line(&[(0.0, 2_000.0)]), &[]);
    let beside = line(&[(0.0, 300.0), (200.0, 0.0), (0.0, 600.0)]);
    let mut trip = Trip::new(route, RouteKind::Drawn);
    run(&mut trip, &fixes(&beside, 0.0, 250.0, 0));
    // On the line there is nothing to head for.
    assert_eq!(trip.turn_toward(), None);

    // Leaving it eastwards, the line is straight behind.
    run(&mut trip, &fixes(&beside, 260.0, 500.0, 30_000));
    assert_eq!(trip.deviation(), Deviation::OffRoute);
    assert!((trip.turn_toward().unwrap() - 180.0).abs() < 2.0);

    // Driving north beside it, the line is to the left.
    run(&mut trip, &fixes(&beside, 510.0, 900.0, 60_000));
    assert_eq!(trip.deviation(), Deviation::OffRoute);
    assert!((trip.turn_toward().unwrap() - 270.0).abs() < 2.0);

    // Back on the line but driving it the wrong way, the nearest point of the line is under
    // the vehicle: there is no way to show, whatever the trip makes of the driver.
    let wrong_way = line(&[(0.0, 900.0), (0.0, -400.0)]);
    run(&mut trip, &fixes(&wrong_way, 910.0, 1_200.0, 100_000));
    assert_eq!(trip.turn_toward(), None);
}

#[test]
fn straight_to_a_place_a_break_forgets_the_way_the_vehicle_moved() {
    let straight = route(line(&[(1_000.0, 0.0)]), &[]);
    let away = line(&[(-3_000.0, 0.0)]);
    let mut trip = Trip::new(straight, RouteKind::Direct);
    // Moving west, the place is behind.
    let before = run_all(&mut trip, &fixes(&away, 0.0, 100.0, 0));
    assert!((trip.turn_toward().unwrap() - 180.0).abs() < 1.0);
    assert_eq!(before, Vec::<NavEvent>::new());

    // A pause, and the driver is found 900 m farther: a detour made meanwhile is not a move
    // away from the place, and the old course says nothing of the new one.
    trip.forget_last_fix();
    let after = run_all(&mut trip, &[fix_at(&away, 1_000.0, 600_000)]);
    assert_eq!(trip.turn_toward(), None);
    assert!(!after.contains(&NavEvent::MovingAway), "{after:?}");
    // Going on away from there is news, counted from where the driver was found.
    let on = run_all(&mut trip, &fixes(&away, 1_012.0, 2_000.0, 601_000));
    assert_eq!(
        on.iter()
            .filter(|event| matches!(event, NavEvent::MovingAway))
            .count(),
        1
    );
}

#[test]
fn straight_to_a_place_what_is_crawled_in_a_queue_is_driven_too() {
    let straight = route(line(&[(5_000.0, 0.0)]), &[]);
    let way = line(&[(5_000.0, 0.0)]);
    let mut trip = Trip::new(straight, RouteKind::Direct);
    run(&mut trip, &fixes(&way, 0.0, 120.0, 0));
    let before = trip.driven().get();
    // A hundred meters at a meter a second: under the speed at which a heading counts.
    let crawl: Vec<Fix> = (1..=100_u32)
        .map(|second| Fix {
            speed: Some(Kph::from_meters_per_second(1.0)),
            ..fix_at(
                &way,
                120.0 + f64::from(second),
                11_000 + u64::from(second) * 1_000,
            )
        })
        .collect();
    run(&mut trip, &crawl);
    assert!((trip.driven().get() - before).abs() < 1e-6);
    // Moving again, the crawl is counted with the next step.
    run(&mut trip, &[fix_at(&way, 232.0, 112_000)]);
    assert!((trip.driven().get() - before - 112.0).abs() < 0.5);
}

#[test]
fn straight_to_a_place_a_jump_after_positions_were_refused_is_not_driven() {
    let straight = route(line(&[(5_000.0, 0.0)]), &[]);
    let way = line(&[(5_000.0, 0.0)]);
    let mut trip = Trip::new(straight, RouteKind::Direct);
    run(&mut trip, &fixes(&way, 0.0, 120.0, 0));
    let before = trip.driven().get();
    // Positions too vague to believe, until the one before them is no longer measured from.
    let vague: Vec<Fix> = (1..=4_u32)
        .map(|second| Fix {
            accuracy: Meters::new(500.0),
            ..fix_at(&way, 120.0, 12_000 + u64::from(second) * 1_000)
        })
        .collect();
    run(&mut trip, &vague);
    // Two kilometers on a moment later: nobody drove that, so none of it is counted.
    run(&mut trip, &[fix_at(&way, 2_120.0, 17_000)]);
    assert!(
        (trip.driven().get() - before).abs() < 1.0,
        "{}",
        trip.driven().get() - before
    );
    // What is driven from there is counted as before.
    run(&mut trip, &fixes(&way, 2_130.0, 2_200.0, 18_000));
    let after = trip.driven().get() - before;
    assert!((60.0..=90.0).contains(&after), "{after}");
}

#[test]
fn straight_to_a_place_the_marks_are_those_of_the_configuration() {
    let straight = route(line(&[(1_000.0, 0.0)]), &[]);
    let way = line(&[(1_000.0, 0.0)]);
    let engine = NavEngine::new(NavConfig {
        place_marks_m: [160.934, 402.336, 804.672, 1_609.344, 4_828.032],
        ..NavConfig::default()
    });
    let mut trip = Trip::new(straight, RouteKind::Direct);
    let mut events = Vec::new();
    for fix in fixes(&way, 0.0, 900.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
    }
    let told: Vec<f64> = events
        .iter()
        .filter_map(|event| match event {
            NavEvent::PlaceAt { distance, .. } => Some(distance.get().round()),
            _ => None,
        })
        .collect();
    // Half a mile, a quarter and a tenth, each at the first fix under it.
    assert_eq!(told.len(), 3, "{told:?}");
    assert!(told[0] <= 805.0 && told[0] > 805.0 - SPEED_MPS);
    assert!(told[2] <= 161.0 && told[2] > 161.0 - SPEED_MPS);
}

#[test]
fn out_of_a_tunnel_the_vehicle_is_believed_at_once_where_the_estimate_expected_it() {
    let route = straight();
    let engine = NavEngine::new(NavConfig::default());
    let tunnel = |estimated: bool| {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        run(&mut trip, &fixes(route.line(), 0.0, 500.0, 0));
        if estimated {
            assert!(engine.coast(&mut trip, 10_000));
        }
        // What the app does once the signal counts as lost.
        trip.forget_last_fix();
        if estimated {
            assert!(engine.coast(&mut trip, 30_000));
            let estimate = trip.estimate().unwrap();
            // Thirty seconds at a fading 10 m/s: well on, and short of the 300 m of a steady drive.
            assert!((150.0..250.0).contains(&(estimate.along.get() - 500.0)));
            assert_eq!(trip.cursor().unwrap().confidence, Confidence::Low);
        }
        // Thirty seconds later the vehicle comes out 300 m further on.
        run(&mut trip, &[fix_at(route.line(), 800.0, 81_000)]);
        (trip.cursor().unwrap().confidence, trip.estimate())
    };
    // With no estimate, a place 300 m on has to be confirmed first.
    assert_eq!(tunnel(false), (Confidence::Low, None));
    assert_eq!(tunnel(true), (Confidence::High, None));
}

#[test]
fn nothing_is_estimated_for_a_vehicle_that_stood_still_or_had_left_the_route() {
    let route = straight();
    let engine = NavEngine::new(NavConfig::default());

    let mut standing = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let mut still = fix_at(route.line(), 100.0, 0);
    still.speed = Some(Kph::from_meters_per_second(0.0));
    run(&mut standing, &[still]);
    assert!(!engine.coast(&mut standing, 5_000));
    assert_eq!(standing.estimate(), None);

    let mut away = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let beside = Polyline::new(vec![
        LatLng::new(0.001, 0.0).unwrap(),
        LatLng::new(0.001, 0.1).unwrap(),
    ])
    .unwrap();
    run(&mut away, &fixes(&beside, 0.0, 100.0, 0));
    assert_eq!(away.deviation(), Deviation::OffRoute);
    assert!(!engine.coast(&mut away, 5_000));
    assert_eq!(away.estimate(), None);

    // Nor before the first position, nor on a trip that has no line to go along.
    let mut fresh = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    assert!(!engine.coast(&mut fresh, 5_000));
}

/// A fix beside `path`: `lateral` meters to the right of the point `along` it.
fn fix_beside(path: &Polyline, along: f64, lateral: f64, speed_mps: f64, time_ms: u64) -> Fix {
    let on = path.point_at(Meters::new(along));
    let right = Bearing::new(path.bearing_at(Meters::new(along)).degrees() + 90.0);
    Fix {
        position: on.destination(right, Meters::new(lateral)),
        accuracy: Meters::new(8.0),
        speed: Some(Kph::from_meters_per_second(speed_mps)),
        bearing: None,
        time_ms,
    }
}

#[test]
fn a_road_driven_both_ways_entered_on_the_way_back_is_followed_on_the_way_back() {
    // North for a kilometer and back south along the same road.
    let path = line(&[(0.0, 1_000.0), (0.0, -1_000.0)]);
    let route = route(path.clone(), &[(0.0, ManeuverKind::Depart)]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    // The driver starts standing on the way back, 300 m before its end. With no heading the
    // way out is as good, and it comes first.
    let start = 1_700.0;
    let standing = Fix {
        speed: Some(Kph::ZERO),
        bearing: None,
        ..fix_at(&path, start, 0)
    };
    engine.update(&mut trip, &standing, &mut events);
    assert!(trip.cursor().unwrap().along.get() < 1_000.0);
    // Driving south, the way out stays near and is against the heading every time.
    for step in 1..=6_u32 {
        let along = start + f64::from(step) * SPEED_MPS;
        let fix = fix_at(&path, along, u64::from(step) * 1_000);
        engine.update(&mut trip, &fix, &mut events);
    }
    let along = trip.cursor().unwrap().along.get();
    assert!(along > 1_000.0, "{along}");
    assert!(!events.contains(&NavEvent::WrongWay), "{events:?}");
}

#[test]
fn a_receiver_drifting_at_a_corner_neither_moves_the_vehicle_nor_drops_the_corner() {
    let path = line(&[(0.0, 500.0), (500.0, 0.0)]);
    let turns = [(0.0, ManeuverKind::Depart), (500.0, ManeuverKind::Turn)];
    let route = route(path.clone(), &turns);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in fixes(&path, 400.0, 490.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
    }
    let stopped_at = trip.cursor().unwrap().along.get();
    let turn = trip.cursor().unwrap().next_maneuver;
    // Waiting before the corner, positions land around the vehicle, within what the
    // receiver says it may be wrong by: the vehicle stays where it stopped.
    let mut time_ms = 60_000;
    for drift in [6.0, -5.0, 7.0, -7.0] {
        time_ms += 1_000;
        let fix = fix_beside(&path, stopped_at + drift, 3.0, 0.2, time_ms);
        engine.update(&mut trip, &fix, &mut events);
        let along = trip.cursor().unwrap().along.get();
        assert!((along - stopped_at).abs() < 0.01, "{along}");
    }
    // One position is thrown past the corner. The corner is still ahead.
    let thrown = fix_beside(&path, 512.0, 0.0, 0.2, time_ms + 1_000);
    engine.update(&mut trip, &thrown, &mut events);
    assert_eq!(trip.cursor().unwrap().next_maneuver, turn);
    let passed = NavEvent::ManeuverPassed { index: turn };
    assert!(!events.contains(&passed), "{events:?}");
    // Driving on through the corner passes it as before.
    for fix in fixes(&path, 495.0, 560.0, 120_000) {
        engine.update(&mut trip, &fix, &mut events);
    }
    assert!(events.contains(&passed));
}

#[test]
fn a_receiver_drifting_near_the_end_of_the_route_does_not_arrive() {
    let path = line(&[(0.0, 200.0)]);
    let ends = [(0.0, ManeuverKind::Depart), (200.0, ManeuverKind::Arrive)];
    let route = route(path.clone(), &ends);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    // Parked 25 m before the end, with positions thrown 30 m forward and back for a minute.
    for step in 0..60_u32 {
        let along = if step.is_multiple_of(2) { 160.0 } else { 190.0 };
        let fix = fix_beside(&path, along, 2.0, 0.3, u64::from(step) * 1_000);
        engine.update(&mut trip, &fix, &mut events);
    }
    assert!(!events.contains(&NavEvent::Arrived), "{events:?}");

    // Stopped at 150 m, thrown to either side of it by more than the progress an arrival needs.
    let mut stopped = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let mut events = Vec::new();
    for (step, along) in [120.0, 180.0, 120.0, 180.0].into_iter().enumerate() {
        let fix = fix_beside(&path, along, 2.0, 0.3, step as u64 * 1_000);
        engine.update(&mut stopped, &fix, &mut events);
    }
    assert!(!events.contains(&NavEvent::Arrived), "{events:?}");
}

#[test]
fn positions_a_receiver_is_unsure_of_do_not_take_a_drawn_route_for_left() {
    let path = line(&[(0.0, 2_000.0)]);
    let route = route(path.clone(), &[(0.0, ManeuverKind::Depart)]);
    let engine = NavEngine::new(NavConfig::default());
    let left_the_route = |accuracy: f64, lateral: f64| {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        let mut events = Vec::new();
        for fix in fixes(&path, 0.0, 150.0, 0) {
            engine.update(&mut trip, &fix, &mut events);
        }
        for step in 0..4_u32 {
            let along = 165.0 + f64::from(step) * SPEED_MPS;
            let time_ms = 60_000 + u64::from(step) * 1_000;
            let fix = Fix {
                accuracy: Meters::new(accuracy),
                bearing: Some(path.bearing_at(Meters::new(along))),
                ..fix_beside(&path, along, lateral, SPEED_MPS, time_ms)
            };
            engine.update(&mut trip, &fix, &mut events);
        }
        let left = |event: &NavEvent| matches!(event, NavEvent::OffRoute { .. });
        events.iter().any(left)
    };
    // Between tall buildings: 60 m to the side, and the receiver says it may be 40 m wrong.
    assert!(!left_the_route(40.0, 60.0));
    // Sure of itself and 60 m to the side, the driver has left the line.
    assert!(left_the_route(5.0, 60.0));
}

#[test]
fn the_direction_shown_on_a_jagged_recorded_line_is_the_way_the_road_goes() {
    // North, in steps of 2 m thrown a meter to each side, as a recorded track is.
    let side = |step: u32| if step.is_multiple_of(2) { 1.0 } else { -1.0 };
    let jagged: Vec<(f64, f64)> = (0..200).map(|step| (side(step), 2.0)).collect();
    let path = line(&jagged);
    let route = route(path.clone(), &[(0.0, ManeuverKind::Depart)]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for fix in fixes(&path, 50.0, 200.0, 0) {
        engine.update(&mut trip, &fix, &mut events);
        let shown = trip.cursor().unwrap().bearing;
        assert!(
            shown.difference(Bearing::new(0.0)) < 8.0,
            "{}",
            shown.degrees()
        );
    }
}

#[test]
fn a_vehicle_crawling_the_whole_route_arrives() {
    let path = line(&[(0.0, 200.0)]);
    let ends = [(0.0, ManeuverKind::Depart), (200.0, ManeuverKind::Arrive)];
    let route = route(path.clone(), &ends);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    // One meter a second, below the speed at which a heading is trusted, all the way.
    for step in 0..=200_u32 {
        let fix = fix_beside(&path, f64::from(step), 0.0, 1.0, u64::from(step) * 1_000);
        engine.update(&mut trip, &fix, &mut events);
    }
    assert!(events.contains(&NavEvent::Arrived), "{events:?}");
}

#[test]
fn a_vehicle_going_back_along_the_line_is_not_estimated_forward() {
    let route = straight();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    run(&mut trip, &fixes(route.line(), 400.0, 500.0, 0));
    for (step, along) in [490.0, 480.0, 470.0].into_iter().enumerate() {
        let mut back = fix_at(route.line(), along, 20_000 + step as u64 * 1_000);
        back.bearing = None;
        run(&mut trip, &[back]);
    }
    assert!(!engine.coast(&mut trip, 3_000));
    assert_eq!(trip.estimate(), None);
}

/// One fix a second at `speed` along `path`, from `from` for `count` fixes.
fn drive_at(trip: &mut Trip, path: &Polyline, from: f64, speed: f64, count: u32) {
    let fixes: Vec<Fix> = (0..count)
        .map(|second| Fix {
            speed: Some(Kph::from_meters_per_second(speed)),
            ..fix_at(
                path,
                from + speed * f64::from(second),
                u64::from(second) * 1_000,
            )
        })
        .collect();
    run(trip, &fixes);
}

/// How far past the position of the vehicle it is expected to be a second later.
fn ahead_by(trip: &Trip) -> Option<f64> {
    let ahead = NavEngine::default().ahead(trip)?;
    Some(ahead.along.get() - trip.cursor()?.along.get())
}

fn straight_trip() -> (Arc<Route>, Trip) {
    let route = route(line(&[(2_000.0, 0.0)]), &[(2_000.0, ManeuverKind::Arrive)]);
    let trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    (route, trip)
}

#[test]
fn a_moving_vehicle_is_expected_a_second_further_along() {
    let (route, mut trip) = straight_trip();
    // One position says nothing of how long until the next.
    drive_at(&mut trip, route.line(), 0.0, 12.0, 1);
    assert_eq!(ahead_by(&trip), None);

    run(
        &mut trip,
        &[Fix {
            speed: Some(Kph::from_meters_per_second(12.0)),
            ..fix_at(route.line(), 12.0, 1_000)
        }],
    );
    assert!((ahead_by(&trip).unwrap() - 12.0).abs() < 1e-6);
    // What is left and where the vehicle is are those of the position seen.
    assert!((trip.cursor().unwrap().along.get() - 12.0).abs() < 0.1);
    assert!((trip.remaining().get() - 1_988.0).abs() < 0.1);
}

#[test]
fn the_expected_place_stays_on_the_line_around_a_corner() {
    let route = l_route();
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    drive_at(&mut trip, route.line(), 471.0, 12.0, 3);
    let ahead = NavEngine::default().ahead(&trip).unwrap();
    assert!((ahead.along.get() - 507.0).abs() < 0.1, "{ahead:?}");
    assert_eq!(ahead.position, route.line().point_at(ahead.along));
    // Seven meters up the second leg, not twelve meters on past the corner.
    let corner = route.line().point_at(Meters::new(500.0));
    assert!((ahead.position.distance_to(corner).get() - 7.0).abs() < 0.2);
}

#[test]
fn the_expected_place_never_passes_the_end_nor_a_gap_of_more_than_a_second() {
    let (route, mut trip) = straight_trip();
    drive_at(&mut trip, route.line(), 1_949.0, 12.0, 2);
    let ahead = NavEngine::default().ahead(&trip).unwrap();
    assert!((ahead.along.get() - 1_973.0).abs() < 0.1, "{ahead:?}");

    let (route, mut trip) = straight_trip();
    let near = |along, time_ms| fix_at(route.line(), along, time_ms);
    run(&mut trip, &[near(100.0, 0), near(150.0, 5_000)]);
    assert!((ahead_by(&trip).unwrap() - SPEED_MPS).abs() < 1e-6);

    // Within reach of the end without the drive behind it to have arrived.
    let (route, mut trip) = straight_trip();
    drive_at(&mut trip, route.line(), 1_983.0, 12.0, 2);
    let ahead = NavEngine::default().ahead(&trip).unwrap();
    assert!((ahead.along.get() - 2_000.0).abs() < 0.1, "{ahead:?}");
}

#[test]
fn a_wild_speed_reading_is_not_followed_far() {
    let (route, mut trip) = straight_trip();
    let wild = |along, time_ms| Fix {
        speed: Some(Kph::from_meters_per_second(500.0)),
        ..fix_at(route.line(), along, time_ms)
    };
    run(&mut trip, &[wild(0.0, 0), wild(10.0, 1_000)]);
    assert!((ahead_by(&trip).unwrap() - 60.0).abs() < 1e-6);
}

#[test]
fn nothing_is_expected_of_a_slow_an_untrusted_or_a_waiting_vehicle() {
    let (route, mut trip) = straight_trip();
    drive_at(&mut trip, route.line(), 0.0, 1.0, 5);
    assert_eq!(ahead_by(&trip), None, "slow");

    let (route_2, mut trip) = straight_trip();
    drive_at(&mut trip, route_2.line(), 0.0, 12.0, 5);
    assert!(ahead_by(&trip).is_some());
    let vague = Fix {
        accuracy: Meters::new(500.0),
        ..fix_at(route.line(), 60.0, 5_000)
    };
    run(&mut trip, &[vague]);
    assert_eq!(ahead_by(&trip), None, "not confident");

    let (route, mut trip) = straight_trip();
    drive_at(&mut trip, route.line(), 0.0, 12.0, 5);
    trip.end_estimate();
    assert_eq!(ahead_by(&trip), None, "paused");

    let (_, mut trip) = straight_trip();
    let beside = line(&[(0.0, 100.0), (2_000.0, 0.0)]);
    drive_at(&mut trip, &beside, 100.0, 12.0, 8);
    assert_eq!(trip.deviation(), Deviation::OffRoute);
    assert_eq!(ahead_by(&trip), None, "off the route");
}

#[test]
fn a_stop_is_reported_once_and_the_drive_goes_on_to_the_end() {
    let route = route(
        line(&[(1_000.0, 0.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (400.0, ManeuverKind::Stop),
            (1_000.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    assert_eq!(trip.stops_left(), 1);

    let mut events = run(&mut trip, &fixes(route.line(), 0.0, 1_000.0, 0));

    events.retain(|event| !matches!(event, NavEvent::ManeuverPassed { .. }));
    assert_eq!(events, vec![NavEvent::StopReached, NavEvent::Arrived]);
    assert_eq!(trip.stops_left(), 0);
}

#[test]
fn a_stop_far_behind_where_the_route_is_joined_is_passed_over_in_silence() {
    let route = route(
        line(&[(1_000.0, 0.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (100.0, ManeuverKind::Stop),
            (1_000.0, ManeuverKind::Arrive),
        ],
    );
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);

    let events = run(&mut trip, &fixes(route.line(), 600.0, 700.0, 0));

    assert!(!events.contains(&NavEvent::StopReached));
    assert_eq!(trip.stops_left(), 0);
}

/// A ramp that climbs, turns back on itself and crosses over the road it came from.
fn crossing_itself() -> Polyline {
    line(&[
        (0.0, 300.0),
        (100.0, 0.0),
        (0.0, -150.0),
        (-300.0, 0.0),
        (0.0, 300.0),
    ])
}

#[test]
fn a_receiver_that_always_says_north_does_not_move_the_vehicle_to_another_stretch() {
    // Southward beside the first stretch, which runs north 30 m away.
    let path = line(&[(0.0, 300.0), (30.0, 0.0), (0.0, -250.0), (200.0, 0.0)]);
    let route = route(path, &[]);
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let engine = NavEngine::new(NavConfig::default());
    let mut events = Vec::new();
    for (second, mut fix) in fixes(route.line(), 0.0, 700.0, 0).into_iter().enumerate() {
        fix.bearing = Some(Bearing::new(0.0));
        engine.update(&mut trip, &fix, &mut events);
        let along = f64::from(u32::try_from(second).unwrap()) * SPEED_MPS;
        let found = trip.cursor().unwrap().along.get();
        assert!((found - along).abs() <= 35.0, "at {along} found {found}");
    }
}

#[test]
fn a_route_that_crosses_itself_is_followed_through_the_crossing() {
    let route = route(crossing_itself(), &[]);
    for heading in [None, Some(0.0)] {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        let engine = NavEngine::new(NavConfig::default());
        let mut events = Vec::new();
        for (second, mut fix) in fixes(route.line(), 0.0, 1_100.0, 0).into_iter().enumerate() {
            fix.bearing = heading.map(Bearing::new);
            engine.update(&mut trip, &fix, &mut events);
            let along = f64::from(u32::try_from(second).unwrap()) * SPEED_MPS;
            let found = trip.cursor().unwrap().along.get();
            assert!((found - along).abs() <= 35.0, "at {along} found {found}");
        }
    }
}

#[test]
fn a_turn_that_becomes_a_fork_during_the_drive_is_not_announced_again() {
    let line = line(&[(1_000.0, 0.0)]);
    let before = route(line.clone(), &[(500.0, ManeuverKind::Turn)]);
    let after = route(line, &[(505.0, ManeuverKind::Fork)]);
    let stages = |retold: bool| {
        let mut trip = Trip::new(Arc::clone(&before), RouteKind::Drawn);
        let mut events = run_all(&mut trip, &fixes(before.line(), 0.0, 400.0, 0));
        if retold {
            NavEngine::new(NavConfig::default()).retell(&mut trip, Arc::clone(&after));
        }
        events.extend(run_all(
            &mut trip,
            &fixes(before.line(), 410.0, 520.0, 41_000),
        ));
        announced(&events)
            .into_iter()
            .map(|(_, stage, _)| stage)
            .collect::<Vec<_>>()
    };

    assert_eq!(stages(true), stages(false));
}

#[test]
fn a_bend_that_becomes_a_fork_to_the_other_side_is_announced() {
    let path = line(&[(1_000.0, 0.0)]);
    let going = |kind, modifier| {
        let maneuver = Maneuver {
            at: Meters::new(500.0),
            kind,
            modifier: Some(modifier),
            street: None,
        };
        Arc::new(Route::new(path.clone(), vec![maneuver]).unwrap())
    };
    let bend = going(ManeuverKind::Turn, Modifier::SlightRight);
    let told_again = |fork: Modifier| {
        let mut trip = Trip::new(Arc::clone(&bend), RouteKind::Drawn);
        run_all(&mut trip, &fixes(&path, 0.0, 480.0, 0));
        let fork = going(ManeuverKind::Fork, fork);
        NavEngine::new(NavConfig::default()).retell(&mut trip, fork);
        announced(&run_all(&mut trip, &[fix_at(&path, 485.0, 49_000)])).len()
    };

    assert_eq!(told_again(Modifier::SlightLeft), 1);
    assert_eq!(told_again(Modifier::SlightRight), 0);
}

#[test]
fn other_maneuvers_do_not_take_the_turn_from_a_vehicle_that_stands_just_past_it() {
    let line = line(&[(1_000.0, 0.0)]);
    let turn = (500.0, ManeuverKind::Turn);
    let before = route(line.clone(), &[turn]);
    let mut trip = Trip::new(Arc::clone(&before), RouteKind::Drawn);
    run(&mut trip, &fixes(before.line(), 400.0, 490.0, 0));
    let still = Fix {
        speed: Some(Kph::from_meters_per_second(0.0)),
        ..fix_at(before.line(), 503.0, 10_000)
    };
    run(&mut trip, &[still]);
    assert_eq!(trip.cursor().unwrap().next_maneuver, 0);

    let after = route(line, &[turn, (800.0, ManeuverKind::Fork)]);
    NavEngine::new(NavConfig::default()).retell(&mut trip, after);

    assert_eq!(trip.cursor().unwrap().next_maneuver, 0);
}

#[test]
fn a_vehicle_that_reaches_the_line_and_turns_the_wrong_way_is_not_back_on_the_route() {
    let route = route(line(&[(2_000.0, 0.0)]), &[]);
    let driven = line(&[
        (500.0, 0.0),
        (0.0, 200.0),
        (300.0, 0.0),
        (0.0, -200.0),
        (-250.0, 0.0),
    ]);
    // With and without a receiver that tells the speed.
    for told in [true, false] {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        let mut fixes = fixes(&driven, 0.0, 1_400.0, 0);
        for fix in &mut fixes {
            fix.speed = fix.speed.filter(|_| told);
        }
        let events = run(&mut trip, &fixes);

        assert!(!events.contains(&NavEvent::BackOnRoute), "{events:?}");
        assert_eq!(trip.deviation(), Deviation::OffRoute);
    }
}

#[test]
fn a_turn_that_gains_a_side_to_keep_to_is_announced_again() {
    let line = line(&[(1_000.0, 0.0)]);
    let turn = (500.0, ManeuverKind::Turn);
    let alone = route(line.clone(), &[turn]);
    let joined = route(line, &[turn, (510.0, ManeuverKind::Fork)]);
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(Arc::clone(&alone), RouteKind::Drawn);
    run_all(&mut trip, &fixes(alone.line(), 0.0, 400.0, 0));
    let again = |trip: &mut Trip, along: f64, at_ms: u64| {
        announced(&run_all(trip, &[fix_at(alone.line(), along, at_ms)])).len()
    };
    assert_eq!(again(&mut trip, 405.0, 41_000), 0);

    engine.retell(&mut trip, Arc::clone(&joined));
    assert_eq!(again(&mut trip, 410.0, 42_000), 1);

    // Told the same once more, there is nothing new to say.
    let same = Arc::new(Route::clone(&joined));
    engine.retell(&mut trip, same);
    assert_eq!(again(&mut trip, 415.0, 43_000), 0);
}

#[test]
fn a_turn_already_made_does_not_come_back_as_a_fork() {
    let line = line(&[(1_000.0, 0.0)]);
    let before = route(line.clone(), &[(500.0, ManeuverKind::Turn)]);
    let after = route(
        line,
        &[(515.0, ManeuverKind::Fork), (800.0, ManeuverKind::Turn)],
    );
    let mut trip = Trip::new(Arc::clone(&before), RouteKind::Drawn);
    run(&mut trip, &fixes(before.line(), 400.0, 510.0, 0));
    assert_eq!(trip.cursor().unwrap().next_maneuver, 1);

    NavEngine::new(NavConfig::default()).retell(&mut trip, after);

    assert_eq!(trip.cursor().unwrap().next_maneuver, 1);
}

fn long_way_to_a_turn() -> Arc<Route> {
    route(
        line(&[(2_000.0, 0.0), (0.0, 500.0)]),
        &[
            (0.0, ManeuverKind::Depart),
            (2_000.0, ManeuverKind::Turn),
            (2_500.0, ManeuverKind::Arrive),
        ],
    )
}

#[test]
fn a_turn_missed_before_is_told_of_from_farther_away() {
    let route = long_way_to_a_turn();
    let corner = route.line().point_at(Meters::new(2_010.0));
    let told = |missed: Vec<LatLng>| {
        let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
        trip.know_missed(&missed.into());
        announced(&run_all(&mut trip, &fixes(route.line(), 0.0, 2_500.0, 0)))
    };
    let (first, second) = (told(Vec::new()), told(vec![corner]));
    let stages = |said: &[(usize, Stage, f64)]| -> Vec<(usize, Stage)> {
        said.iter().map(|&(m, stage, _)| (m, stage)).collect()
    };
    // The same words, only sooner, and the last one where it always is.
    assert_eq!(stages(&first), stages(&second));
    assert!(
        (second[0].2 - 1_500.0).abs() <= SPEED_MPS + 1.0,
        "{second:?}"
    );
    assert!((second[1].2 - 450.0).abs() <= SPEED_MPS + 1.0, "{second:?}");
    assert_eq!(first[2..], second[2..]);
}

#[test]
fn joining_the_route_between_two_early_words_still_says_one() {
    let route = long_way_to_a_turn();
    let corner = route.line().point_at(Meters::new(2_000.0));
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    trip.know_missed(&vec![corner].into());
    let said = announced(&run_all(
        &mut trip,
        &fixes(route.line(), 1_200.0, 2_000.0, 0),
    ));
    assert_eq!(said[0].1, Stage::Far, "{said:?}");
    assert!(said[0].2 > 700.0, "{said:?}");
}

#[test]
fn a_turn_taken_is_not_the_one_missed() {
    let turns = |steps: &[(f64, f64)], at: &[f64]| {
        let kinds: Vec<_> = at.iter().map(|&at| (at, ManeuverKind::Turn)).collect();
        Trip::new(route(line(steps), &kinds), RouteKind::Drawn)
    };
    let missed = |trip: &mut Trip, left_at: f64, rejoin_at: f64| {
        trip.followed_to = Some(left_at);
        let missed = trip.turn_missed_at(Meters::new(rejoin_at));
        missed.map(|place| {
            trip.route
                .maneuvers()
                .iter()
                .position(|maneuver| trip.route.line().point_at(maneuver.at) == place)
        })
    };
    // Two corners 50 m apart: ten meters past the first, the driver took it.
    let mut corners = turns(
        &[(1_950.0, 0.0), (0.0, 50.0), (500.0, 0.0)],
        &[1_950.0, 2_000.0],
    );
    assert_eq!(missed(&mut corners, 1_960.0, 2_000.0), Some(Some(1)));
    // Past a shallow fork the line and the way straight on stay close for long.
    let mut fork = turns(&[(2_000.0, 0.0), (433.0, 250.0)], &[2_000.0]);
    assert_eq!(missed(&mut fork, 2_080.0, 2_150.0), Some(Some(0)));
    assert_eq!(missed(&mut fork, 2_300.0, 2_350.0), None);
    // Before a pause the vehicle was at the fork. After it, it left the route far from there.
    let there = fix_at(&fork.route.line().clone(), 1_990.0, 0);
    fork.last_fix = Some(there);
    fork.followed_to = Some(1_990.0);
    fork.forget_last_fix();
    assert_eq!(fork.turn_missed_at(Meters::new(2_350.0)), None);
    // Leaving the line when the break began, the turn was missed before it.
    fork.last_fix = Some(there);
    fork.followed_to = Some(2_000.0);
    fork.deviation = crate::trip::Deviation::Leaving { fixes: 1 };
    fork.forget_last_fix();
    fork.forget_last_fix();
    assert_eq!(fork.followed_to, Some(2_000.0));
}

#[test]
fn leaving_the_route_at_a_turn_names_the_turn() {
    let trip = Trip::new(long_way_to_a_turn(), RouteKind::Drawn);
    let corner = trip.route.line().point_at(Meters::new(2_000.0));
    assert_eq!(trip.turn_missed_at(Meters::new(1_990.0)), Some(corner));
    // In the middle of a stretch nothing was missed, and the end cannot be.
    assert_eq!(trip.turn_missed_at(Meters::new(1_000.0)), None);
    assert_eq!(trip.turn_missed_at(Meters::new(2_490.0)), None);
}

#[test]
fn the_instruction_to_act_ends_a_few_seconds_before_the_turn_at_any_speed() {
    let straight = line(&[(3_000.0, 0.0)]);
    let turning = route(straight.clone(), &[(2_000.0, ManeuverKind::Turn)]);
    let engine = NavEngine::new(NavConfig::default());
    for kph in [30.0, 60.0, 120.0] {
        for seconds in [1.0, 2.5, 5.0, 8.0] {
            let speed_mps = kph / 3.6;
            let mut trip = Trip::new(Arc::clone(&turning), RouteKind::Drawn);
            trip.now_takes(0, seconds);
            let mut events = Vec::new();
            for second in 0_u32..1_000 {
                let along = f64::from(second) * speed_mps;
                if along > 2_000.0 {
                    break;
                }
                let mut fix = fix_at(&straight, along, u64::from(second) * 1_000);
                fix.speed = Some(Kph::new(kph));
                engine.update(&mut trip, &fix, &mut events);
            }
            let distance = announced(&events)
                .into_iter()
                .find_map(|(_, stage, distance)| (stage == Stage::Now).then_some(distance))
                .unwrap();
            let spare = distance / speed_mps - seconds;
            assert!(
                // A hair under two is the rounding of a position that falls on the mark.
                (1.99..=5.0).contains(&spare),
                "{kph} km/h, {seconds} s to say: {spare} s before the turn"
            );
        }
    }
}

#[test]
fn a_second_turn_is_told_with_the_first_when_it_comes_within_seconds() {
    let turns = [(300.0, ManeuverKind::Turn), (400.0, ManeuverKind::Turn)];
    let route = route(line(&[(1_000.0, 0.0)]), &turns);
    let engine = NavEngine::new(NavConfig::default());
    let trip = Trip::new(route, RouteKind::Drawn);
    // The 100 m between them are ten seconds in a town and four on a fast road.
    assert_eq!(engine.follows(&trip, 0, 10.0), None);
    assert_eq!(engine.follows(&trip, 0, 25.0), Some(1));
}

#[test]
fn a_second_turn_right_after_the_first_is_told_with_it_even_in_a_queue() {
    let turns = [(300.0, ManeuverKind::Turn), (350.0, ManeuverKind::Turn)];
    let route = route(line(&[(1_000.0, 0.0)]), &turns);
    let engine = NavEngine::new(NavConfig::default());
    let trip = Trip::new(route, RouteKind::Drawn);
    assert_eq!(engine.follows(&trip, 0, 1.0), Some(1));
}

#[test]
fn the_caller_is_told_whether_a_fix_was_used() {
    let route = route(line(&[(5_000.0, 0.0)]), &[]);
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(Arc::clone(&route), RouteKind::Drawn);
    let mut used = |fix: Fix| engine.update(&mut trip, &fix, &mut Vec::new());
    assert!(used(fix_at(route.line(), 100.0, 1_000)));
    // The same moment again, and a place no car reaches in a second.
    assert!(!used(fix_at(route.line(), 110.0, 1_000)));
    assert!(!used(fix_at(route.line(), 3_000.0, 2_000)));
    assert!(used(fix_at(route.line(), 120.0, 3_000)));
}

#[test]
fn a_short_route_ends_after_half_of_it_is_driven() {
    let short = route(line(&[(60.0, 0.0)]), &[]);
    let mut trip = Trip::new(Arc::clone(&short), RouteKind::Drawn);
    let events = run(&mut trip, &fixes(short.line(), 0.0, 40.0, 0));
    assert_eq!(events, vec![NavEvent::Arrived]);
    // The trip is over, so what comes later says nothing of where the driver is on it.
    let engine = NavEngine::new(NavConfig::default());
    let later = fix_at(short.line(), 50.0, 60_000);
    assert!(!engine.update(&mut trip, &later, &mut Vec::new()));
}

#[test]
fn straight_to_a_far_place_a_detour_is_no_going_away() {
    let far = route(line(&[(4_000.0, 0.0)]), &[]);
    let mut trip = Trip::new(far, RouteKind::Direct);
    let detour = line(&[(-600.0, 0.0)]);
    let events = run_all(&mut trip, &fixes(&detour, 0.0, 600.0, 0));
    assert!(!events.contains(&NavEvent::MovingAway), "{events:?}");
}

#[test]
fn straight_to_a_place_the_trip_is_as_far_along_as_the_place_has_come_nearer() {
    let straight = route(line(&[(1_000.0, 0.0)]), &[]);
    let mut trip = Trip::new(Arc::clone(&straight), RouteKind::Direct);
    run(&mut trip, &fixes(straight.line(), 0.0, 400.0, 0));
    let along = trip.cursor().unwrap().along.get();
    assert!((along - 400.0).abs() < 1.0, "{along}");
}

#[test]
fn turning_round_after_driving_the_right_way_is_told() {
    let route = route(line(&[(1_000.0, 0.0)]), &[]);
    let mut trip = Trip::new(route, RouteKind::Drawn);
    let there_and_back = line(&[(500.0, 0.0), (-500.0, 0.0)]);
    let events = run(&mut trip, &fixes(&there_and_back, 0.0, 800.0, 0));
    assert_eq!(events, vec![NavEvent::WrongWay]);
}
