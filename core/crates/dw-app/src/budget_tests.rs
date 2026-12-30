//! How long the core may keep the phone busy. A screen is drawn every 16 ms, and a position comes
//! every second, so one step gets a small share of that even with no optimization, as here.

use std::hint::black_box;
use std::sync::Arc;
use std::time::{Duration, Instant};

use dw_geo::{Bearing, Kph, LatLng, Meters, Timestamp};
use dw_nav::{Fix, RouteKind};
use dw_route::{Maneuver, ManeuverKind, Modifier, Route};
use dw_voice::Locale;

use crate::tests::{line, model};
use crate::{Input, step};

const FIX_BUDGET: Duration = Duration::from_millis(1);
const FIXES: u64 = 301;

/// 400 km of a road that turns every 200 m.
#[test]
#[expect(
    clippy::disallowed_methods,
    reason = "the test measures the time a step takes, which the core itself never reads"
)]
fn a_position_on_a_long_route_takes_less_than_a_millisecond() {
    let corners: Vec<(f64, f64)> = (0..2_000)
        .map(|index| {
            if index % 2 == 0 {
                (200.0, 0.0)
            } else {
                (0.0, 200.0)
            }
        })
        .collect();
    let line = line(&corners);
    let turns = (0..2_000).map(|index| Maneuver {
        at: Meters::new(line.length().get() * f64::from(index) / 2_000.0),
        kind: match index {
            0 => ManeuverKind::Depart,
            _ => ManeuverKind::Turn,
        },
        modifier: (index > 0).then_some(Modifier::Left),
        street: None,
    });
    let mut turns: Vec<Maneuver> = turns.collect();
    turns.push(Maneuver {
        at: line.length(),
        kind: ManeuverKind::Arrive,
        modifier: None,
        street: None,
    });
    let route = Arc::new(Route::new(line, turns).unwrap());
    let at = |along: f64| route.line().point_at(Meters::new(along));
    let mut model = model(Locale::En);
    let mut send = |input, now_ms| {
        let _output = black_box(step(&mut model, input, Timestamp::new(now_ms)));
    };
    send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let mut took: Vec<Duration> = (1..=FIXES)
        .map(|second| {
            #[expect(clippy::cast_precision_loss, reason = "a few hundred seconds")]
            let position: LatLng = at(200_000.0 + 15.0 * second as f64);
            let fix = Fix {
                position,
                accuracy: Meters::new(5.0),
                speed: Some(Kph::new(54.0)),
                bearing: Some(Bearing::new(90.0)),
                time_ms: second * 1_000,
            };
            let before = Instant::now();
            send(Input::Location(fix), second * 1_000);
            send(Input::Tick, second * 1_000 + 500);
            before.elapsed()
        })
        .collect();
    // Each of them has to be found on the route, or the time is that of something else.
    let left = model.trip().unwrap().remaining().get();
    let along = route.line().length().get() - left;
    assert!((along - 204_500.0).abs() < 200.0, "the trip is at {along}");
    // The one in the middle: a busy machine makes some slow, a bad search makes them all slow.
    took.sort_unstable();
    let middle = took[took.len() / 2];
    assert!(middle < FIX_BUDGET, "a position took {middle:?}");
}
