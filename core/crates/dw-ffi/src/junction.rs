//! The picture of the junction ahead, as records.

use dw_geo::{Kph, LatLng, Meters, Polyline};
use dw_nav::NavConfig;

use crate::Point;

/// One way out of a junction.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct JunctionBranch {
    /// Degrees from straight ahead, positive to the right. The way in is at 180 and not listed.
    pub turn_deg: f64,
    pub taken: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct JunctionView {
    pub branches: Vec<JunctionBranch>,
}

/// How far before a turn its junction is shown, at this speed.
#[uniffi::export]
#[must_use]
pub fn junction_show_distance_m(speed_kph: f64) -> f64 {
    let speed = Kph::new(speed_kph).meters_per_second();
    dw_nav::junction_show_from(&NavConfig::default(), speed).get()
}

/// The junction at `at_m` along `line`, the stretch of the route around a turn, seen in the
/// drivable `roads` of the map there. None when it is plain or cannot be told. It needs no
/// core, so it can run on any thread. Points that are not places on Earth are left out.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the bindings hand over owned lists"
)]
pub fn junction_view(
    line: Vec<Point>,
    at_m: f64,
    roads: Vec<Vec<Point>>,
    roundabout: bool,
) -> Option<JunctionView> {
    let places = |points: &[Point]| -> Vec<LatLng> {
        points
            .iter()
            .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
            .collect()
    };
    let line = Polyline::new(places(&line)).ok()?;
    let roads: Vec<Vec<LatLng>> = roads.iter().map(|road| places(road)).collect();
    let view = dw_nav::junction_view(&line, Meters::new(at_m), &roads, roundabout)?;
    Some(JunctionView {
        branches: view
            .branches
            .into_iter()
            .map(|branch| JunctionBranch {
                turn_deg: branch.turn_deg,
                taken: branch.taken,
            })
            .collect(),
    })
}
