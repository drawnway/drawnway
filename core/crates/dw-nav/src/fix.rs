use dw_geo::{Bearing, Kph, LatLng, Meters};

/// One position reading from the device.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Fix {
    pub position: LatLng,
    /// Radius of the 68% confidence circle reported by the device.
    pub accuracy: Meters,
    /// Speed over ground, when the device reports one.
    pub speed: Option<Kph>,
    /// Direction of travel, when the device reports one. It is noise at walking speed.
    pub bearing: Option<Bearing>,
    /// When the reading was taken, in milliseconds on the device's monotonic clock.
    pub time_ms: u64,
}
