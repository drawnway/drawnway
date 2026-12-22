//! The answers of the driver's own tracker server, as records.

use crate::{CoreError, Point};

/// Where a tracker last said its vehicle was.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TrackedPosition {
    pub point: Point,
    /// Milliseconds since 1970 UTC.
    pub fix_time_ms: i64,
    pub speed_kph: Option<f64>,
    pub course_deg: Option<f64>,
}

/// A device of the tracker account, to pick from a list.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TrackedDevice {
    pub id: i64,
    pub name: String,
}

/// The position in the answer of the tracker, or none when it has none yet.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer is not a list of positions.
#[uniffi::export]
pub fn tracked_position(answer: &[u8]) -> Result<Option<TrackedPosition>, CoreError> {
    Ok(
        dw_route::tracked_position(answer)?.map(|found| TrackedPosition {
            point: Point {
                lat: found.position.lat(),
                lng: found.position.lng(),
            },
            fix_time_ms: found.fix_time_ms,
            speed_kph: found.speed_kph,
            course_deg: found.course_deg,
        }),
    )
}

/// The devices in the answer of the tracker.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer is not a list of devices.
#[uniffi::export]
pub fn tracked_devices(answer: &[u8]) -> Result<Vec<TrackedDevice>, CoreError> {
    Ok(dw_route::tracked_devices(answer)?
        .into_iter()
        .map(|device| TrackedDevice {
            id: device.id,
            name: device.name,
        })
        .collect())
}
