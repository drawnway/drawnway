//! The route model and the parsers for route files a user brings in.
//!
//! A route is one immutable line plus maneuvers and attributes anchored at distances along it.
//! Maneuvers are data, never sentences: text and speech are built elsewhere.

mod avoid_street;
mod check;
mod crossings;
mod decisions;
mod drawn;
mod enforcement;
mod error;
mod format;
mod geojson;
mod gpx;
mod infer;
mod itn;
mod kml;
mod limits;
mod link;
mod model;
mod nearby;
mod note;
mod provider;
mod request;
mod restrictions;
mod road;
mod road_limits;
mod road_surface;
mod signs;
mod tcx;
mod tracker;
mod xml;

pub use avoid_street::{
    AvoidedStreet, MAX_AVOIDED_STREETS, NamedStretch, found_streets, still_along, street_points,
};
pub use check::{
    ProblemKind, RouteCheck, RouteProblem, fix_anchors, read_route_check, route_check_request,
    splice_route,
};
pub use crossings::{crossing_count_request, crossing_counts};
pub use decisions::{Choice, Decision, Keep};
pub use drawn::{DrawnFile, DrawnLine, NamedPoint};
pub use enforcement::ZoneGate;
pub use error::RouteError;
pub use format::file_extension;
pub use infer::infer_maneuvers;
pub use limits::{RoadContext, default_limit};
pub use link::{LINK_BASE, LinkError, MAX_LINK_CHARS, SharedRoute, read_route_link, route_link};
pub use model::{
    ExitSign, Maneuver, ManeuverKind, Modifier, RoadClass, Route, SegmentAttrs, SegmentTable,
    SpeedLimit, SpeedLimitSource, StreetName,
};
pub use nearby::{
    NearbyKind, NearbyPlace, ParkingKind, along_query, along_still_covers, is_road_route,
    near_destination, parking_near, parking_query, places_along, rewritten_gpx, road_route_gpx,
};
pub use note::{MAX_NOTE_CHARS, NoteError, NoteKind, NoteRequest, note_request, read_note_answer};
pub use provider::{
    Camera, FoundPlace, HAZARD_REACH_M, RoadPoints, RoadTile, found_places, road_points,
    road_points_around, road_points_in_tiles, road_points_query, road_tiles, road_tiles_around,
};
pub use request::{
    MAX_AVOIDED, RouteOptions, RouteStyle, VehicleKind, VehicleSize, road_leg_request,
    road_route_request, way_back_request,
};
pub use restrictions::{
    OutOfDateZone, RestrictedVehicle, RestrictionHit, RestrictionRules, RestrictionsError,
    RouteRestrictions, expected_duration_ms, plate_last_digit,
};
pub use road::{
    MAX_FILE_STOPS, MAX_ROAD_CHOICES, MAX_STOPS, RoadChoice, road_choices, route_stops, stop_order,
    waypoint_stops, with_stops, with_stops_at,
};
pub use road_limits::{LimitStretch, RoadLimits, read_road_limits, road_limits_request};
pub use road_surface::{RoughStretch, SurfaceKind};
pub use signs::RoadSigns;
pub use tracker::{TrackedDevice, TrackedPosition, tracked_devices, tracked_position};
