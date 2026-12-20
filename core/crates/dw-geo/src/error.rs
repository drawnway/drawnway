use thiserror::Error;

/// Errors from building or reading geometry.
#[derive(Debug, Error, Clone, PartialEq)]
pub enum GeoError {
    #[error("coordinate out of range or not finite: lat {lat}, lng {lng}")]
    InvalidCoordinate { lat: f64, lng: f64 },
    #[error("a line needs at least two distinct points, got {0}")]
    TooFewPoints(usize),
    #[error("a line can hold at most {max} points, got {got}")]
    TooManyPoints { got: usize, max: usize },
    #[error("slice from {from} m to {to} m is empty")]
    EmptySlice { from: f64, to: f64 },
    #[error("encoded polyline is malformed at byte {0}")]
    MalformedPolyline(usize),
    #[error("polyline precision must be between 1 and 7, got {0}")]
    InvalidPrecision(u8),
}
