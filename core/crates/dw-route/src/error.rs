use std::error::Error as StdError;

use dw_geo::GeoError;
use thiserror::Error;

/// Errors from reading a route file or building a route.
#[derive(Debug, Error)]
pub enum RouteError {
    #[error("file is {size} bytes, the limit is {limit}")]
    TooLarge { size: usize, limit: usize },
    #[error("file has more nested values than a route needs, the limit is {limit}")]
    TooComplex { limit: usize },
    #[error("file is not valid UTF-8 text")]
    NotText(#[source] std::str::Utf8Error),
    #[error("archive holds no KML document")]
    Compressed,
    #[error("archive cannot be read")]
    Archive(#[source] Box<dyn StdError + Send + Sync>),
    #[error("file is not well-formed JSON")]
    Json(#[source] Box<dyn StdError + Send + Sync>),
    #[error("file is in no route format this app reads")]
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
