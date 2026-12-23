//! Whether the junction ahead needs a picture, for the caller that draws it.

use dw_geo::{Kph, LatLng, Meters, Polyline};
use dw_nav::NavConfig;

use crate::Point;

/// How far before a turn its junction is shown, at this speed.
#[uniffi::export]
#[must_use]
pub fn junction_show_distance_m(speed_kph: f64) -> f64 {
    let speed = Kph::new(speed_kph).meters_per_second();
    dw_nav::junction_show_from(&NavConfig::default(), speed).get()
}

/// Whether the junction at `at_m` along `line`, the stretch of the route around a turn, is
/// easy to get wrong, by the drivable `roads` of the map there. For a route whose junctions
/// the map service did not tell. False when it is plain or cannot be told. It needs no
/// core, so it can run on any thread. Points that are not places on Earth are left out.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the bindings hand over owned lists"
)]
pub fn junction_is_hard(
    line: Vec<Point>,
    at_m: f64,
    roads: Vec<Vec<Point>>,
    roundabout: bool,
) -> bool {
    let places = |points: &[Point]| -> Vec<LatLng> {
        points
            .iter()
            .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
            .collect()
    };
    let roads: Vec<Vec<LatLng>> = roads.iter().map(|road| places(road)).collect();
    Polyline::new(places(&line)).is_ok_and(|line| {
        dw_nav::junction_view(&line, Meters::new(at_m), &roads, roundabout).is_some()
    })
}
