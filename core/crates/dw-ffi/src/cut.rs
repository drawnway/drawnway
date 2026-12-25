//! Cuts a saved route in two and joins two, as new route files. The ones given are not changed.

use dw_geo::{LatLng, Meters};

use crate::{CoreError, Point};

/// The route files of the two parts of a route.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CutRoute {
    pub first: Vec<u8>,
    pub second: Vec<u8>,
}

/// What joining two routes came to.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct JoinedRoute {
    /// From the end of the first to the start of the second, in metres.
    pub gap_m: f64,
    /// Far enough apart that the driver is told before the route is kept.
    pub warn: bool,
    /// The route file of both, or absent when they are too far apart to join.
    pub route: Option<Vec<u8>>,
}

/// The two parts of a route cut `at_m` metres from its start. Absent when that is at or too near
/// an end.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn cut_route(bytes: &[u8], at_m: f64) -> Result<Option<CutRoute>, CoreError> {
    let parts = dw_route::cut_file(bytes, Meters::new(at_m))?;
    Ok(parts.map(|(first, second)| CutRoute {
        first: first.into_bytes(),
        second: second.into_bytes(),
    }))
}

/// How far along a route the point of it nearest to `place` is, in metres.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read, and [`CoreError::BadPlace`] when
/// `place` is not on Earth.
#[uniffi::export]
pub fn route_distance_at(bytes: &[u8], place: Point) -> Result<f64, CoreError> {
    let place = LatLng::new(place.lat, place.lng).map_err(|_| CoreError::BadPlace)?;
    Ok(dw_route::distance_in_file(bytes, place)?.get())
}

/// The first route followed by the second.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when one of them cannot be read.
#[uniffi::export]
pub fn join_routes(first: &[u8], second: &[u8]) -> Result<JoinedRoute, CoreError> {
    let joined = dw_route::join_files(first, second)?;
    Ok(JoinedRoute {
        gap_m: joined.gap.get(),
        warn: joined.gap.get() > dw_route::JOIN_WARN_M,
        route: joined.gpx.map(String::into_bytes),
    })
}

/// Whether two routes go from the same place to the same place.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when one of them cannot be read.
#[uniffi::export]
pub fn routes_share_ends(first: &[u8], second: &[u8]) -> Result<bool, CoreError> {
    Ok(dw_route::same_ends(first, second)?)
}
