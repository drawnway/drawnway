use std::error::Error as StdError;

use dw_geo::GeoError;
use thiserror::Error;

/// Errors from reading a route file or building a route.
#[derive(Debug, Error)]
pub enum RouteError {
    #[error("file is {size} bytes, the limit is {limit}")]
    TooLarge { size: usize, limit: usize },
    #[error("file is not valid UTF-8 text")]
    NotText(#[source] std::str::Utf8Error),
    #[error("file is a compressed archive, such as KMZ")]
    Compressed,
    #[error("file is XML but neither GPX nor KML")]
    UnknownFormat,
    #[error("file is not well-formed XML")]
    Xml(#[source] Box<dyn StdError + Send + Sync>),
    #[error("point {index} has a missing or unreadable `{attribute}`")]
    BadPoint {
        index: usize,
        attribute: &'static str,
    },
    #[error("file holds no line with at least two distinct points")]
    NoLine,
    #[error("line is longer than {limit_km} km")]
    TooLong { limit_km: u32 },
    #[error("maneuver {index} is out of order or beyond the end of the line")]
    ManeuverOutOfOrder { index: usize },
    #[error("attribute ranges must be ordered, non-empty and must not overlap (range {index})")]
    BadAttributeRange { index: usize },
    #[error(transparent)]
    Geometry(#[from] GeoError),
}
