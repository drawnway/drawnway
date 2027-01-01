//! The route model and the parsers for route files a user brings in.
//!
//! A route is one immutable line plus maneuvers and attributes anchored at distances along it.
//! Maneuvers are data, never sentences: text and speech are built elsewhere.

mod arrival;
mod avoid_street;
mod carpool;
mod check;
mod closed_roads;
mod comfort;
mod conditional;
mod cost;
mod crossings;
mod curves;
mod cut;
mod decisions;
mod drawn;
mod electric;
mod end_street;
mod energy;
mod enforcement;
mod entrance;
mod error;
mod flood;
mod forbidden;
mod format;
mod geojson;
mod gpx;
mod heights;
mod house_number;
mod infer;
mod itn;
mod join;
mod keep_off;
mod kml;
mod lanes;
mod limits;
mod line_notes;
mod link;
mod lit;
mod map_rules;
mod model;
mod more_ways;
mod near_way;
mod nearby;
mod note;
mod opening_hours;
mod overpass;
mod pieces;
mod place_search;
mod planned;
mod plugs;
mod provider;
mod reach;
mod reasons;
mod refused;
mod regions;
mod rehearsal;
mod request;
mod restrictions;
mod returns;
mod road;
mod road_limits;
mod road_part;
mod road_rules;
mod road_surface;
mod school;
mod sign_style;
mod signs;
mod street_part;
mod tcx;
mod tolls;
mod tour;
mod tracker;
mod tracks;
mod trip_charge;
mod warnings;
mod way_match;
mod weather;
mod weaves;
mod wide;
mod xml;
mod zones_entered;

pub use arrival::{arrival_point, arrival_request};
pub use avoid_street::{
    AvoidedStreet, MAX_AVOIDED_STREETS, NamedStretch, found_streets, search_key, still_along,
    street_points,
};
pub use carpool::CarpoolStretch;
pub use check::{
    DrivenRoads, ProblemKind, RouteCheck, RouteProblem, read_driven_roads, read_route_check,
    route_check_requests,
};
pub use closed_roads::{ClosedPoint, ClosedRoad, closed_roads_around, closures_in_tiles};
pub use comfort::{Detour, Offered, around_crossings, comfort_order, most_comfortable};
pub use conditional::{LocalTime, TimedRule};
pub use cost::{TripCost, trip_cost};
pub use crossings::{crossing_count_request, unlit_crossings};
pub use curves::{Curves, bends};
pub use cut::{
    JOIN_MAX_M, JOIN_WARN_M, JoinedFile, MIN_CUT_PART_M, cut_file, cut_line, distance_in_file,
    distance_of_place, join_files, join_gap, joined_line, same_ends,
};
pub use decisions::{Choice, Decision, Keep};
pub use drawn::{DrawnFile, DrawnLine, NamedPoint};
pub use electric::{
    Battery, ChargePlan, ChargeStop, Charger, RESERVE, charge_plan, chargers_along, chargers_query,
};
pub use end_street::route_end_street;
pub use energy::{Ground, MILD_C, learned_factor, use_ratio};
pub use enforcement::ZoneGate;
pub use entrance::place_entrances;
pub use error::RouteError;
pub use flood::{
    FloodPlace, FloodShape, FloodSource, FloodStretch, Floods, driest, flood_tiles, floods_along,
    off_floods, wet_stretches,
};
pub use forbidden::{Forbidden, Stretch, WayAround, to_be_recalculated};
pub use format::file_extension;
pub use heights::{HeightAt, Heights, heights, heights_request};
pub use house_number::{TypedAddress, leading_number, typed_address};
pub use infer::infer_maneuvers;
pub use join::{LineJoin, join_line};
pub use keep_off::{
    CorrectedLine, Correction, CorrectionAnswer, Corrections, MAX_CORRECTIONS, can_go_around,
    corrected_line, corrections, off_passed, off_refused, off_zones,
};
pub use lanes::{Lane, LaneArrow, LanePlace, route_lanes};
pub use limits::{RoadContext, default_limit};
pub use line_notes::{
    LineNote, MAX_LINE_NOTE_CHARS, MAX_LINE_NOTES, MAX_NOTE_VOICE_BYTES, NoteVoice, WrittenNote,
    line_notes, marked_gpx, notes_along, notes_moved_to, with_line_note, without_line_note,
    without_notes,
};
pub use link::{LINK_BASE, LinkError, MAX_LINK_CHARS, SharedRoute, read_route_link, route_link};
pub use lit::{LitShare, MAX_LIT_ROUTE_M, better_lit, lit_query, read_lit};
pub use map_rules::{Closure, MapRules, map_rules_query, read_map_rules};
pub use model::{
    ExitSign, Maneuver, ManeuverKind, Modifier, Route, SpeedLimit, SpeedLimitSource, StreetName,
};
pub use more_ways::{MAX_OFFERED, beside_ways, distinct_ways, off_fast_roads};
pub use near_way::{NearFor, away_from_way, spots_to_avoid};
pub use nearby::{
    NearbyKind, NearbyPlace, ParkingKind, along_query, along_still_covers, is_road_route,
    near_destination, parking_near, parking_query, places_along, rewritten_gpx, road_route_gpx,
    without_road_mark,
};
pub use note::{MAX_NOTE_CHARS, NoteError, NoteKind, NoteRequest, note_request, read_note_answer};
pub use opening_hours::{
    OpenState, Opening, RestKind, RestStop, WeekTime, open_state, opening_at, place_hours,
    place_hours_query, places_open, rest_query, rest_stops,
};
pub use pieces::joined_answers;
pub use place_search::{RankedPlace, Ranking, meant_word, other_spelling, ranked_places};
pub use planned::{
    MAX_PLAN_POINTS, PlanLeg, PlanLegKind, PlanPoint, PlannedRoute, planned_gpx, planned_route,
};
pub use plugs::{ChargerNeeds, Plug, PlugPower, fitting, usable};
pub use provider::{
    Camera, FoundPlace, HAZARD_REACH_M, NEAR_CAMERA_M, RoadPoints, RoadTile, WatchedWay,
    found_places, road_points, road_points_around, road_points_in_tiles, road_points_query,
    road_tiles, road_tiles_around, road_tiles_in_box,
};
pub use reach::{Reach, reach_from};
pub use reasons::{
    ChoiceFacts, ChoiceReason, TAKEN_KEPT, choice_reasons, telling_roads, usual_choice,
};
pub use refused::{
    MAX_REFUSED_AREAS, MAX_REFUSED_SPOTS, Refused, RefusedEntry, RefusedError, RefusedHours,
    RefusedPlace, RefusedStreet, check_route,
};
pub use regions::{
    OrderedRequest, Region, RegionCoverage, RegionFile, RegionFileKind, RegionsError, best_order,
    matrix_request, read_regions,
};
pub use rehearsal::{MAX_REHEARSED, rehearsal};
pub use request::{
    MAX_AVOIDED, RouteOptions, RouteStyle, VehicleKind, VehicleSize, leaving_at, reaching_further,
    road_leg_request, road_leg_ways_request, road_route_request, way_back_request,
};
pub use restrictions::{
    OutOfDateZone, RestrictedVehicle, RestrictionHit, RestrictionRules, RestrictionsError,
    RouteRestrictions, expected_duration_ms, plate_last_digit,
};
pub use road::{
    LegWay, MAX_FILE_STOPS, MAX_ROAD_CHOICES, MAX_STOPS, RoadChoice, road_choices, road_leg_ways,
    road_route_time, route_stops, stop_order, waypoint_stops, with_stops, with_stops_at,
};
pub use road_limits::{
    LimitStretch, RoadLimits, read_road_here, read_road_limits, road_here_request,
    road_limits_requests,
};
pub use road_part::road_part;
pub use road_rules::{RoadRules, TimedStretch, ZoneStretch, read_road_rules, road_rules_query};
pub use road_surface::{RoughStretch, SurfaceKind};
pub use school::SchoolStretch;
pub use sign_style::SignStyle;
pub use signs::RoadSigns;
pub use street_part::{HouseNumber, HousePlace, StreetMap, street_map, street_query};
pub use tolls::{OwnToll, TollPlaza, TollSum, Tolls, tolls_along, tolls_query};
pub use tour::{MAX_TOUR, TourEnd, round_trip, tour_order};
pub use tracker::{TrackedDevice, TrackedPosition, tracked_devices, tracked_position};
pub use tracks::{MAX_TRACKS, Track, joined_tracks, one_track, tracks};
pub use trip_charge::{ChargerAhead, LiveCharge, TripCharge, is_at_charger};
pub use warnings::{
    OfficialWarning, WarningAnswer, WarningLevel, WarningQuestion, WarningSource, Warnings,
    warning_questions, warnings_along,
};
pub use weather::{
    Forecast, WeatherAhead, WeatherKind, read_weather, same_weather_place, weather_request,
};
pub use weaves::short_weaves;
pub use wide::{mean_lanes, straight_share};
pub use zones_entered::{ZoneEntered, read_zones_entered, zones_entered_query};
