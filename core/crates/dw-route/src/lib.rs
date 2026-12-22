//! The route model and the parsers for route files a user brings in.
//!
//! A route is one immutable line plus maneuvers and attributes anchored at distances along it.
//! Maneuvers are data, never sentences: text and speech are built elsewhere.

mod drawn;
mod error;
mod format;
mod geojson;
mod gpx;
mod infer;
mod itn;
mod kml;
mod model;
mod provider;
mod tcx;
mod xml;

pub use drawn::{DrawnFile, DrawnLine, NamedPoint};
pub use error::RouteError;
pub use format::file_extension;
pub use infer::infer_maneuvers;
pub use model::{
    Maneuver, ManeuverKind, Modifier, RoadClass, Route, SegmentAttrs, SegmentTable, SpeedLimit,
    SpeedLimitSource, StreetName,
};
pub use provider::{
    Camera, FoundPlace, RoadPoints, RoadTile, found_places, road_points, road_points_in_tiles,
    road_points_query, road_tiles,
};
