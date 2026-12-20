//! The cost of one GPS fix, which is paid every second of every drive.
//!
//! Run from `core/`: `cargo bench -p dw-nav`. Compare two builds with
//! `-- --save-baseline before` and `-- --baseline before`.
#![expect(
    clippy::unwrap_used,
    reason = "a benchmark: a broken setup should stop it"
)]

use std::hint::black_box;
use std::sync::Arc;

use criterion::{Criterion, criterion_group, criterion_main};
use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline};
use dw_nav::{Fix, NavConfig, NavEngine, RouteKind, Trip};
use dw_route::{Maneuver, ManeuverKind, Route, SegmentTable};

/// A winding road of 20,000 points about 11 m apart: a long day's drive.
fn route() -> Arc<Route> {
    let points = (0..20_000)
        .map(|i| {
            let i = f64::from(i);
            LatLng::new((i / 50.0).sin() * 0.001, i * 0.0001).unwrap()
        })
        .collect();
    let line = Polyline::new(points).unwrap();
    let maneuver = |at, kind| Maneuver {
        at,
        kind,
        modifier: None,
        street: None,
    };
    let maneuvers = vec![
        maneuver(Meters::new(0.0), ManeuverKind::Depart),
        maneuver(line.length(), ManeuverKind::Arrive),
    ];
    Arc::new(Route::new(line, maneuvers, SegmentTable::default()).unwrap())
}

/// Feeds the same place again and again, one second apart, as a car stopped there would.
fn drive(criterion: &mut Criterion, name: &str, route: &Arc<Route>, position: LatLng) {
    let engine = NavEngine::new(NavConfig::default());
    let mut trip = Trip::new(Arc::clone(route), RouteKind::Drawn);
    let mut events = Vec::new();
    let mut time_ms = 0;
    criterion.bench_function(name, |bencher| {
        bencher.iter(|| {
            time_ms += 1_000;
            let fix = Fix {
                position,
                accuracy: Meters::new(5.0),
                speed: Some(Kph::new(50.0)),
                bearing: Some(Bearing::new(90.0)),
                time_ms,
            };
            events.clear();
            engine.update(&mut trip, black_box(&fix), &mut events);
            black_box(events.len())
        });
    });
}

fn fixes(criterion: &mut Criterion) {
    let route = route();
    let on_route = route.line().point_at(Meters::new(100_000.0));
    drive(criterion, "fix on the route", &route, on_route);
    // Five kilometers to the side: nothing is near, so the whole line is searched.
    let away = LatLng::new(on_route.lat() + 0.05, on_route.lng()).unwrap();
    drive(criterion, "fix far from the route", &route, away);
}

criterion_group!(benches, fixes);
criterion_main!(benches);
