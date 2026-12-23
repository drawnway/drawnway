//! Road routes with their choices and stops, as other languages ask for them.

use dw_app::Input;

use crate::avoid_street::{AvoidedStreet, StreetStretch, known, stretches};
use crate::{Core, CoreError, Place, Point, Update, advance};

/// One way to drive to the destination, to choose among before the drive.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RoadChoice {
    /// The route file to open when this one is chosen.
    pub gpx: Vec<u8>,
    /// The line to draw, without the points a screen cannot show.
    pub line: Vec<Point>,
    /// The driving time the service estimates, in seconds. Zero when it gave none.
    pub time_s: f64,
    pub length_m: f64,
    pub has_toll: bool,
    pub has_highway: bool,
    /// Where it runs along a street it was asked to stay off.
    pub still_along: Vec<StreetStretch>,
}

/// How far the line shown for a choice may be from the route.
const PREVIEW_TOLERANCE_M: f64 = 10.0;

/// The routes in the answer of the route service, the preferred one first, each as a route
/// file named `name` that is kept and followed like any other. `stops` are the stops asked
/// for, whose names go into the files, and `streets` the ones to stay off.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer holds no route.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_choices(
    answer: &[u8],
    name: &str,
    stops: Vec<Place>,
    streets: Vec<AvoidedStreet>,
) -> Result<Vec<RoadChoice>, CoreError> {
    let streets = known(streets)?;
    let names: Vec<Option<String>> = stops.iter().map(|stop| stop.name.clone()).collect();
    Ok(dw_route::road_choices(answer, Some(name), &names)?
        .into_iter()
        .map(|choice| RoadChoice {
            line: choice
                .line
                .simplified(dw_geo::Meters::new(PREVIEW_TOLERANCE_M))
                .into_iter()
                .map(Point::from)
                .collect(),
            time_s: choice.time.get(),
            length_m: choice.line.length().get(),
            has_toll: choice.has_toll,
            has_highway: choice.has_highway,
            still_along: stretches(&choice.roads, &streets),
            gpx: choice.gpx.into_bytes(),
        })
        .collect())
}

/// The order the route service found best for `stops` stops, each as the place it had in the
/// order asked for. Empty when the answer gives no such order.
#[uniffi::export]
#[must_use]
pub fn road_stop_order(answer: &[u8], stops: u32) -> Vec<u32> {
    let order = usize::try_from(stops)
        .ok()
        .and_then(|stops| dw_route::stop_order(answer, stops))
        .unwrap_or_default();
    order
        .into_iter()
        .filter_map(|stop| u32::try_from(stop).ok())
        .collect()
}

#[uniffi::export]
impl Core {
    /// Takes the trip under way onto the route just loaded, keeping what was driven. With
    /// no trip it does nothing. `rerouted` says that the driver left the route before and this one
    /// was asked for because of it.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] when no route was loaded.
    pub fn follow_loaded_route(&self, now_ms: u64, rerouted: bool) -> Result<Update, CoreError> {
        let mut state = self.lock();
        let route = state.route.clone().ok_or(CoreError::NoRoute)?;
        let kind = state.kind;
        let changed = advance(
            &mut state,
            Input::ChangeRoute {
                route,
                kind,
                rerouted,
            },
            now_ms,
        );
        state.follow_limits(now_ms);
        Ok(changed)
    }
}
