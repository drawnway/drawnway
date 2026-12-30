//! Geographic primitives and line geometry.
//!
//! Everything here is pure math on WGS84 coordinates. Distances use the haversine formula and
//! projections use a local flat approximation around each segment, which is accurate to well
//! under a meter at the scale of a road segment.

mod encoded;
mod error;
mod index;
mod latlng;
mod place_text;
mod plus_code;
mod polygon;
mod polyline;
mod sun;
mod tiles;
mod units;

pub use encoded::{decode, decode_onto, encode};
pub use error::GeoError;
pub use index::{Nearby, SegmentIndex};
pub use latlng::LatLng;
pub use place_text::{PlaceError, parse_place, place_name};
pub use polygon::{Polygon, PolygonError};
pub use polyline::{Polyline, Projection, nearest_on};
pub use sun::{is_night, sun_elevation_deg, sun_position};
pub use tiles::{Area, Corridor, Tile, corridor_areas, covered_length};
pub use units::{Bearing, Kph, Meters, Seconds, Timestamp};
