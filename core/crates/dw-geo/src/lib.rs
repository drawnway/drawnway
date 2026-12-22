//! Geographic primitives and line geometry.
//!
//! Everything here is pure math on WGS84 coordinates. Distances use the haversine formula and
//! projections use a local flat approximation around each segment, which is accurate to well
//! under a meter at the scale of a road segment.

mod encoded;
mod error;
mod index;
mod latlng;
mod polyline;
mod tiles;
mod units;

pub use encoded::{decode, encode};
pub use error::GeoError;
pub use index::{Nearby, SegmentIndex};
pub use latlng::LatLng;
pub use polyline::{Polyline, Projection};
pub use tiles::{Area, corridor_areas};
pub use units::{Bearing, Kph, Meters, Seconds, Timestamp};
