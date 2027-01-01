//! The one surface other languages see.
//!
//! This crate adapts: it turns foreign values into core types, calls the core, and turns the
//! answer back. No decision about navigation is made here. Every type is a plain record or
//! enum, so the Kotlin and Swift sides stay free of logic too.

use std::panic::{AssertUnwindSafe, catch_unwind};
use std::sync::{Arc, MutexGuard};

use crate::avoid_street::{AvoidedStreet, known};
use crate::file_parts::RouteNote;
use crate::locked::Locked;
pub use assist::{Lane, LaneArrow, LitShare, LowEmission, SignStyle, ZoneOnRoute};
use dw_app::HazardKind as AppHazardKind;
use dw_app::KeptStretch;
use dw_app::Sign as CoreSign;
use dw_app::{Effect, EffectId, EffectResult, Event, Input, Model, Output, Settings, step};
use dw_geo::{
    Area, Bearing, Kph, LatLng, Meters, PlaceError, Polyline, Seconds, Timestamp, corridor_areas,
    parse_place, place_name,
};
use dw_nav::{NavConfig, RouteKind, Trip};
use dw_route::{
    DrawnFile, LineNote, MAX_STOPS, RoadLimits, RoadPoints, RoadRules, Route, RouteError,
    file_extension, infer_maneuvers, is_road_route, line_notes, notes_along, road_points,
    road_points_in_tiles, road_points_query, road_tiles, route_lanes, route_stops, waypoint_stops,
    with_stops, with_stops_at, without_notes,
};
use dw_voice::Units as CoreUnits;
use dw_voice::{Locale, SpokenDistance, Verbosity};
pub use tolls::TollAhead;

uniffi::setup_scaffolding!();

mod around;
mod assist;
mod avoid_street;
mod backup;
mod check;
mod command;
mod coverage;
mod crossings;
mod cut;
mod electric;
mod file_parts;
mod floods;
mod forbidden;
mod junction;
mod limits;
mod link;
mod locked;
mod near_way;
mod nearby;
mod note;
mod opening_hours;
mod own_alerts;
mod planned;
mod qr;
mod refused;
mod regions;
mod restrictions;
mod road;
mod road_ahead;
mod tolls;
mod tracker;
mod voice;
mod warnings;
mod way_back;
mod weather;

/// Why a call failed. The message is for logs; the kind is for the screen to choose its text.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("the route file could not be read: {reason}")]
    BadRouteFile {
        problem: RouteFileProblem,
        reason: String,
    },
    #[error("no route is loaded")]
    NoRoute,
    #[error("another route was loaded since")]
    OtherRoute,
    #[error("the place cannot be driven to from here")]
    BadPlace,
    #[error("the core could not start: {reason}")]
    Startup { reason: String },
}

/// What is wrong with a route file, so the screen can say something the user can act on.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RouteFileProblem {
    TooLarge,
    /// Broken, or in no route format the core reads.
    NotRouteFile,
    /// A compressed archive with no KML document inside.
    Compressed,
    /// A point without a usable latitude or longitude.
    BadPoint,
    /// No track or route with at least two different points.
    NoLine,
    /// Longer than any drive.
    TooLong,
    /// The file was read but a route could not be built from it.
    Unusable,
}

impl From<RouteError> for CoreError {
    fn from(error: RouteError) -> Self {
        let problem = match error {
            RouteError::TooLarge { .. } | RouteError::TooComplex { .. } => {
                RouteFileProblem::TooLarge
            }
            RouteError::NotText(_)
            | RouteError::Xml(_)
            | RouteError::Json(_)
            | RouteError::Archive(_)
            | RouteError::UnknownFormat => RouteFileProblem::NotRouteFile,
            RouteError::Compressed => RouteFileProblem::Compressed,
            RouteError::BadPoint { .. } => RouteFileProblem::BadPoint,
            RouteError::NoLine => RouteFileProblem::NoLine,
            RouteError::TooLong { .. } => RouteFileProblem::TooLong,
            RouteError::ManeuverOutOfOrder { .. } | RouteError::Geometry(_) => {
                RouteFileProblem::Unusable
            }
        };
        // The interface carries no error chain, so the whole of it goes into the message.
        Self::BadRouteFile {
            problem,
            reason: chain(&error),
        }
    }
}

/// An error and everything that caused it, in one line for the log.
fn chain(error: &dyn std::error::Error) -> String {
    let mut text = error.to_string();
    let mut source = error.source();
    while let Some(cause) = source {
        text.push_str(": ");
        text.push_str(&cause.to_string());
        source = cause.source();
    }
    text
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Point {
    pub lat: f64,
    pub lng: f64,
}

/// A route that was loaded and is ready to follow.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteInfo {
    pub name: Option<String>,
    pub length_m: f64,
    /// The maneuvers between leaving and arriving.
    pub turns: u32,
    /// The line to draw on the map, without the points a screen cannot show. It crosses the
    /// interface once per route. Guidance follows the full line, which stays in the core.
    pub geometry: Vec<Point>,
    /// How far along the full line each point of `geometry` is, in meters. A remaining
    /// distance is placed on the drawn line with it.
    pub geometry_along_m: Vec<f64>,
    /// The named places stored in the file next to the line, for markers on the map.
    pub places: Vec<Place>,
    /// The stops on the way, in the order they are driven, to number on the map.
    pub stops: Vec<Point>,
    /// Which loading of a route this was, to say later which one something is about. Zero for
    /// a file that was only looked at.
    pub load: u64,
    /// What the driver wrote along the way, in the order it is driven past.
    #[uniffi(default = [])]
    pub notes: Vec<RouteNote>,
    /// How long it takes to drive, as it was worked out when the route was planned here.
    #[uniffi(default = None)]
    pub time_s: Option<f64>,
    /// The street a route calculated here ends on, to show for a place that has no name.
    #[uniffi(default = None)]
    pub end_street: Option<String>,
}

/// A named place of a route file.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Place {
    pub name: Option<String>,
    pub position: Point,
}

/// The most places of a file shown on the map. A recorded track can carry thousands.
const MAX_PLACES: usize = 200;

/// One reading from the device's location provider.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct LocationFix {
    pub lat: f64,
    pub lng: f64,
    pub accuracy_m: f64,
    pub speed_mps: Option<f64>,
    pub bearing_deg: Option<f64>,
    /// Milliseconds on the device's monotonic clock when the reading was taken. It is the
    /// same clock as the `now_ms` of every call: this one dates the position, `now_ms` dates
    /// the call, and a reading can be delivered late.
    pub time_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Language {
    English,
    PortugueseBrazil,
    Spanish,
    ChineseSimplified,
}

/// The units distances are spoken and shown in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Units {
    Metric,
    /// Feet and miles.
    Imperial,
}

impl From<Units> for CoreUnits {
    fn from(units: Units) -> Self {
        match units {
            Units::Metric => Self::Metric,
            Units::Imperial => Self::Imperial,
        }
    }
}

/// The unit a rounded distance is written in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DistanceUnit {
    Meters,
    Kilometers,
    Feet,
    Miles,
}

/// A distance as the screen writes it: the same rounding the voice uses.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ShownDistance {
    pub amount: f64,
    /// How many decimal places `amount` is written with.
    pub decimals: u8,
    pub unit: DistanceUnit,
}

/// The usual file extension of a route file the core accepted, for a copy handed to another app.
#[uniffi::export]
#[must_use]
pub fn route_file_extension(bytes: &[u8]) -> String {
    file_extension(bytes).to_owned()
}

/// The route file written again as GPX, the format every navigation app reads.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_as_gpx(bytes: &[u8]) -> Result<Vec<u8>, CoreError> {
    let file = DrawnFile::from_bytes(bytes)?;
    Ok(dw_route::marked_gpx(&file, bytes)?.into_bytes())
}

/// The line of the preferred route in an answer of the route service, every point of it, to
/// be one leg of a line the driver draws. What comes out is a drawn line, not a road route.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer holds no line.
#[uniffi::export]
pub fn road_leg(answer: &[u8]) -> Result<Vec<Point>, CoreError> {
    let file = DrawnFile::from_road_route(answer, None)?;
    Ok(file
        .lines
        .iter()
        .flat_map(|drawn| drawn.line.points())
        .copied()
        .map(Point::from)
        .collect())
}

/// How long the leg in an answer of the route service takes to drive, in seconds. Absent when
/// the service does not tell.
#[uniffi::export]
#[must_use]
pub fn road_leg_time(answer: &[u8]) -> Option<f64> {
    dw_route::road_route_time(answer).map(dw_geo::Seconds::get)
}

/// How far into a line that is joined its direction is looked at.
const ONTO_M: f64 = 15.0;

/// The body to send the route service for one leg of a line the driver draws, staying off the
/// road nearest each of the `avoided` points. [`road_leg`] reads the answer. A leg that leads
/// `onto` the start of a line already there arrives the way that line runs. Empty for none.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth.
#[uniffi::export]
pub fn road_leg_request(
    from: Point,
    to: Point,
    options: RouteOptions,
    avoided: Vec<Point>,
    streets: Vec<AvoidedStreet>,
    onto: Vec<Point>,
) -> Result<String, CoreError> {
    let away = places(avoided)?;
    let onto = places(onto)?;
    // The first point alone can be a step to the side.
    let onto = dw_geo::Polyline::new(onto)
        .ok()
        .map(|line| line.bearing_around(dw_geo::Meters::new(ONTO_M), dw_geo::Meters::new(ONTO_M)));
    Ok(dw_route::road_leg_request(
        place(from)?,
        place(to)?,
        options.into(),
        &away,
        &known(streets)?,
        onto,
    ))
}

fn place(point: Point) -> Result<LatLng, CoreError> {
    LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace)
}

fn places(points: Vec<Point>) -> Result<Vec<LatLng>, CoreError> {
    points.into_iter().map(place).collect()
}

/// The body to send the route service for a leg already drawn, to be offered the other ways to
/// drive it. [`road_leg_ways`] reads the answer.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth.
#[uniffi::export]
pub fn road_leg_ways_request(
    from: Point,
    to: Point,
    options: RouteOptions,
    avoided: Vec<Point>,
    streets: Vec<AvoidedStreet>,
) -> Result<String, CoreError> {
    Ok(dw_route::road_leg_ways_request(
        place(from)?,
        place(to)?,
        options.into(),
        &places(avoided)?,
        &known(streets)?,
    ))
}

/// One way to drive a leg.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LegWay {
    pub line: Vec<Point>,
    /// Absent when the service does not tell.
    pub time_s: Option<f64>,
}

/// The ways to drive a leg in the answer to [`road_leg_ways_request`], the preferred one first.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer holds no line.
#[uniffi::export]
pub fn road_leg_ways(answer: &[u8]) -> Result<Vec<LegWay>, CoreError> {
    let ways = dw_route::road_leg_ways(answer)?;
    Ok(ways
        .into_iter()
        .map(|way| LegWay {
            line: way.line.into_iter().map(Point::from).collect(),
            time_s: way.time.map(Seconds::get),
        })
        .collect())
}

/// Which road route to ask for.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RouteStyle {
    Comfortable,
    Fastest,
    Shortest,
    FewerTurns,
    /// The road that bends the most, within what `curves` of the options accepts.
    Curvy,
}

/// How much longer a drive may take for its curves.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Curves {
    Few,
    Many,
    Most,
}

impl From<Curves> for dw_route::Curves {
    fn from(curves: Curves) -> Self {
        match curves {
            Curves::Few => Self::Few,
            Curves::Many => Self::Many,
            Curves::Most => Self::Most,
        }
    }
}

/// The size of a large vehicle, in metres and metric tons.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct VehicleSize {
    pub height_m: f64,
    pub width_m: f64,
    pub length_m: f64,
    pub weight_t: f64,
}

/// What the driver rides, which decides the roads a road route may take.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum VehicleKind {
    Car,
    Motorcycle,
    Scooter,
}

/// The choices of the driver for a road route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each one is a switch of its own the driver sees"
)]
pub struct RouteOptions {
    pub style: RouteStyle,
    pub avoid_highways: bool,
    pub avoid_tolls: bool,
    /// A motorcycle or a scooter is asked for as such, and `vehicle` is then not used.
    pub vehicle_kind: VehicleKind,
    /// Set for a large vehicle. A size out of range is left out, as if there were none.
    #[uniffi(default = None)]
    pub vehicle: Option<VehicleSize>,
    #[uniffi(default = false)]
    pub avoid_ferries: bool,
    /// There may then be no route at all, where only an unpaved road leads.
    #[uniffi(default = false)]
    pub avoid_unpaved: bool,
    /// Used with the curvy style only.
    #[uniffi(default = None)]
    pub curves: Option<Curves>,
    /// How many people are in the car, for the carpool lanes it may use.
    #[uniffi(default = 1)]
    pub aboard: u8,
}

impl From<VehicleKind> for dw_route::VehicleKind {
    fn from(kind: VehicleKind) -> Self {
        match kind {
            VehicleKind::Car => Self::Car,
            VehicleKind::Motorcycle => Self::Motorcycle,
            VehicleKind::Scooter => Self::Scooter,
        }
    }
}

impl VehicleSize {
    /// `None` for a size out of range.
    fn checked(self) -> Option<dw_route::VehicleSize> {
        dw_route::VehicleSize::new(self.height_m, self.width_m, self.length_m, self.weight_t)
    }
}

impl From<RouteOptions> for dw_route::RouteOptions {
    fn from(options: RouteOptions) -> Self {
        let style = match options.style {
            RouteStyle::Comfortable => dw_route::RouteStyle::Comfortable,
            RouteStyle::Fastest => dw_route::RouteStyle::Fastest,
            RouteStyle::Shortest => dw_route::RouteStyle::Shortest,
            RouteStyle::FewerTurns => dw_route::RouteStyle::FewerTurns,
            RouteStyle::Curvy => dw_route::RouteStyle::Curvy(
                options
                    .curves
                    .map(dw_route::Curves::from)
                    .unwrap_or_default(),
            ),
        };
        Self {
            style,
            avoid_highways: options.avoid_highways,
            avoid_tolls: options.avoid_tolls,
            avoid_ferries: options.avoid_ferries,
            avoid_unpaved: options.avoid_unpaved,
            vehicle_kind: options.vehicle_kind.into(),
            vehicle: options.vehicle.and_then(VehicleSize::checked),
            aboard: options.aboard,
        }
    }
}

/// A route request for a car that leaves at `local_time`, such as `2027-01-10T11:00`, by the
/// clock where it is, so that roads closed at that hour are gone around. As it is for what is not
/// a time.
#[uniffi::export]
#[must_use]
pub fn request_leaving_at(request: &str, local_time: &str) -> String {
    dw_route::leaving_at(request, local_time)
}

/// A route request that may also start, stop and end on the roads around its places, for when
/// the nearest road lets no car through. With `moving` the start is left where the vehicle is.
/// Absent for what is not a route request.
#[uniffi::export]
#[must_use]
pub fn request_reaching_further(request: &str, moving: bool) -> Option<String> {
    dw_route::reaching_further(request, moving)
}

/// The body to send the route service for a road route between two points, through `stops`
/// in order, staying off the road nearest each of the `avoided` points and off the `streets`.
/// With no stops the
/// answer can offer other routes too. `heading_deg` is [`Core::off_route_heading`], for a
/// route asked for again on the move.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth.
#[uniffi::export]
pub fn road_route_request(
    from: Point,
    heading_deg: Option<f64>,
    stops: Vec<Point>,
    to: Point,
    options: RouteOptions,
    avoided: Vec<Point>,
    streets: Vec<AvoidedStreet>,
) -> Result<String, CoreError> {
    let place = |point: Point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace);
    if stops.len() > MAX_STOPS {
        return Err(CoreError::BadPlace);
    }
    let through = stops
        .into_iter()
        .map(place)
        .collect::<Result<Vec<_>, _>>()?;
    let away = avoided
        .into_iter()
        .map(place)
        .collect::<Result<Vec<_>, _>>()?;
    let heading = heading_deg
        .filter(|degrees| degrees.is_finite())
        .map(Bearing::new);
    Ok(dw_route::road_route_request(
        (place(from)?, heading),
        &through,
        place(to)?,
        options.into(),
        &away,
        &known(streets)?,
    ))
}

/// A place a search found, to pick from a list.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FoundPlace {
    pub name: String,
    /// Where it is, from the street outwards. Can be empty.
    pub detail: String,
    pub point: Point,
    /// How far it is in a straight line from where the driver is, when that is known.
    #[uniffi(default = None)]
    pub away_m: Option<f64>,
    /// It is a street that has every word typed, but for the house number.
    #[uniffi(default = false)]
    pub is_street: bool,
    /// The map does not have the house typed, and the point is only about where it should be.
    #[uniffi(default = false)]
    pub approximate: bool,
}

/// An address typed as one text: all but the house number, and the number as it was typed.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TypedAddress {
    pub street: String,
    pub number: String,
}

/// The street and the house number in a text. Absent when it has no number, or nothing else. The
/// number can be part of a name, which only a search tells.
#[uniffi::export]
#[must_use]
pub fn typed_address(text: &str) -> Option<TypedAddress> {
    dw_route::typed_address(text).map(|it| TypedAddress {
        street: it.street,
        number: it.number,
    })
}

/// The places in the answer of the place search, in the order the service ranked them.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer is not a list of places.
#[uniffi::export]
pub fn found_places(answer: &[u8]) -> Result<Vec<FoundPlace>, CoreError> {
    let places = dw_route::found_places(answer)?;
    Ok(places.into_iter().map(|it| shown(it, None)).collect())
}

/// The places a search found, the one most likely meant first.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlaceRanking {
    pub places: Vec<FoundPlace>,
    /// Whether any of them has every word typed. When not, one of the words may be a slip.
    pub all_said: bool,
}

/// A word of the map, and how many places have it in their name.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KnownWord {
    pub word: String,
    pub uses: u32,
}

/// The word that `typed`, which `uses` places have, was meant to be. `None` when it stands.
#[uniffi::export]
#[must_use]
pub fn meant_word(typed: &str, uses: u32, known: Vec<KnownWord>) -> Option<String> {
    let known: Vec<_> = known.into_iter().map(|it| (it.word, it.uses)).collect();
    dw_route::meant_word(typed, uses, &known)
}

/// The places in the `answers` to a search for `text`: those with every word typed first, and of
/// these the nearest to `around`. How far each is comes from `here`, where the driver is.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when an answer is not a list of places, and
/// [`CoreError::BadPlace`] when `around` or `here` is not on Earth.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "a list crosses the boundary only by value"
)]
pub fn ranked_places(
    answers: Vec<Vec<u8>>,
    text: &str,
    around: Option<Point>,
    here: Option<Point>,
) -> Result<PlaceRanking, CoreError> {
    let on_earth = |point: Option<Point>| {
        point
            .map(|it| LatLng::new(it.lat, it.lng).map_err(|_| CoreError::BadPlace))
            .transpose()
    };
    let (around, here) = (on_earth(around)?, on_earth(here)?);
    let ranking = dw_route::ranked_places(&answers, text, around)?;
    let places = ranking
        .places
        .into_iter()
        .map(|it| {
            let away = here.map(|here| here.distance_to(it.place.position));
            FoundPlace {
                is_street: it.is_street,
                ..shown(it.place, away)
            }
        })
        .collect();
    Ok(PlaceRanking {
        places,
        all_said: ranking.all_said,
    })
}

/// The text of a search with a name in it written the other way, as Luis and Luiz.
#[uniffi::export]
#[must_use]
pub fn other_spelling(text: &str) -> Option<String> {
    dw_route::other_spelling(text)
}

fn shown(place: dw_route::FoundPlace, away: Option<Meters>) -> FoundPlace {
    FoundPlace {
        away_m: away.map(Meters::get),
        is_street: false,
        approximate: false,
        name: place.name,
        detail: place.detail,
        point: Point {
            lat: place.position.lat(),
            lng: place.position.lng(),
        },
    }
}

/// Rounds a distance for the screen. It needs no core, so a list can call it for every row.
#[uniffi::export]
#[must_use]
pub fn shown_distance(meters: f64, units: Units) -> ShownDistance {
    let rounded = SpokenDistance::round(Meters::new(meters), units.into());
    let (amount, unit) = match rounded {
        SpokenDistance::Meters(n) => (f64::from(n), DistanceUnit::Meters),
        SpokenDistance::KilometerTenths(n) => (f64::from(n) / 10.0, DistanceUnit::Kilometers),
        SpokenDistance::Feet(n) => (f64::from(n), DistanceUnit::Feet),
        SpokenDistance::MileTenths(n) => (f64::from(n) / 10.0, DistanceUnit::Miles),
    };
    ShownDistance {
        amount,
        decimals: rounded.decimals(),
        unit,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Talk {
    Full,
    Less,
    AlertsOnly,
    Mute,
}

/// The picture for the turn banner.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Sign {
    Depart,
    Straight,
    UTurn,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    KeepLeft,
    KeepMiddle,
    KeepRight,
    Merge,
    Ramp,
    Exit,
    Roundabout,
    Arrive,
    /// A stop on the way: the trip goes on after it.
    Stop,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NextTurn {
    pub sign: Sign,
    /// The roundabout exit to take, counted from the entry, when the sign is a roundabout.
    pub roundabout_exit: Option<u8>,
    pub street: Option<String>,
    pub distance_m: f64,
    /// What has to be done right after it, when there is no time to be told of it later.
    pub then: Option<Sign>,
    /// Whether a wrong road is easily taken there, by the roads that meet. Absent when that
    /// is not known.
    pub tricky: Option<bool>,
    /// The number of the motorway exit to take, when it has one.
    #[uniffi(default = None)]
    pub exit_number: Option<String>,
    /// What the sign of that exit says it leads to.
    #[uniffi(default = None)]
    pub toward: Option<String>,
    /// The signs of those that come close after it, each soon after the one before, for the
    /// driver to see the whole of it from the start.
    #[uniffi(default = [])]
    pub after: Vec<Sign>,
    /// The lanes before the maneuver, left to right. Empty where the map does not tell them.
    #[uniffi(default = [])]
    pub lanes: Vec<Lane>,
}

/// What the driving screen shows.
#[expect(
    clippy::struct_excessive_bools,
    reason = "separate facts the screen shows, not one state"
)]
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DriveState {
    pub position: Point,
    pub bearing_deg: f64,
    pub speed_kph: f64,
    pub remaining_m: f64,
    /// The driving time left, in seconds, estimated from the limits of the roads ahead and
    /// the driver's own pace.
    pub time_left_s: Option<f64>,
    pub next: Option<NextTurn>,
    /// Over the speed limit in force.
    pub speeding: bool,
    pub off_route: bool,
    /// How far away the route line is, in meters, while off it.
    pub off_route_by_m: Option<f64>,
    pub confident: bool,
    /// How far round to the right of the way the vehicle moves the thing to head for is, from
    /// 0 up to 360 degrees. On a trip straight to a place that is the place, `remaining_m`
    /// away in a straight line. Off a route it is the nearest point of the line.
    pub turn_toward_deg: Option<f64>,
    /// The speed camera the driver was told of, until it is behind them.
    pub camera: Option<CameraAhead>,
    /// The average speed zone the driver is in.
    pub zone: Option<ZoneAhead>,
    /// Where the vehicle will be when the next position is due, for the map to glide to.
    pub ahead: Option<AheadPoint>,
    /// The stops on the way still ahead.
    #[uniffi(default = 0)]
    pub stops_left: u32,
    /// The speed limit of the road here. None off the route and where nothing is known.
    #[uniffi(default = None)]
    pub road_limit: Option<RoadLimit>,
    /// The mark of the driver's own they were told of, until it is behind them.
    #[uniffi(default = None)]
    pub own: Option<own_alerts::OwnAlertAhead>,
    /// The speed bump or level crossing the driver was told of, until it is behind them, or
    /// the rough stretch, until it starts.
    #[uniffi(default = None)]
    pub hazard: Option<HazardAhead>,
    /// A path back to the route is held, to be drawn.
    #[uniffi(default = false)]
    pub way_back: bool,
    /// The route service is to be asked now, by itself, for a way back.
    #[uniffi(default = false)]
    pub way_back_due: bool,
    /// The driver is offered to ask for a way back.
    #[uniffi(default = false)]
    pub way_back_offered: bool,
    /// The way back is a new route through the stops left, not a path to the line.
    #[uniffi(default = false)]
    pub reroutes: bool,
    /// The low emission zone the driver was told of, until it is left.
    #[uniffi(default = None)]
    pub low_emission: Option<LowEmission>,
    /// How far the school zone is that the driver was told of, until it is left. Zero in it.
    #[uniffi(default = None)]
    pub school_m: Option<f64>,
    /// The toll the driver was told of, until it is behind them.
    #[uniffi(default = None)]
    pub toll: Option<TollAhead>,
    /// The carpool lane or road that starts here.
    #[uniffi(default = None)]
    pub carpool: Option<Carpool>,
    /// The low sun is ahead, whatever the weather.
    #[uniffi(default = false)]
    pub sun_glare: bool,
    /// The route is in a long tunnel here, also while the place is only estimated.
    #[uniffi(default = false)]
    pub in_tunnel: bool,
    /// The road signs of the country of the route. None where the map points do not tell it.
    #[uniffi(default = None)]
    pub sign_style: Option<SignStyle>,
}

/// A lane, or a whole road, for cars with several people.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct Carpool {
    pub whole_road: bool,
    /// The fewest people in the car. None where the map does not say.
    pub people: Option<u8>,
}

/// The speed limit of the road the vehicle is on.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct RoadLimit {
    pub kph: u16,
    /// The default of the country for that kind of road, not a limit the map has.
    pub estimated: bool,
}

/// A place on the route line a moment ahead of the vehicle.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct AheadPoint {
    pub position: Point,
    pub bearing_deg: f64,
}

/// What a camera watches.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CameraKind {
    Speed,
    RedLight,
}

/// The average speed zone the driver is in.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ZoneAhead {
    /// The average speed allowed, when the map says it.
    pub limit_kph: Option<u16>,
    /// The speed averaged since the driver entered. None in the first moments.
    pub average_kph: Option<f64>,
    /// The average is above the limit.
    pub over: bool,
}

/// A camera coming up on the route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct CameraAhead {
    pub kind: CameraKind,
    /// How far it is, in meters. Absent where the law lets only a stretch be named.
    pub distance_m: Option<f64>,
    /// The speed it enforces, in km/h, when the map says it.
    pub limit_kph: Option<u16>,
    /// It stands near the route, not on it: to be worded as near, with no speed.
    #[uniffi(default = false)]
    pub near: bool,
}

/// A thing on the road itself to slow down for.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum HazardKind {
    SpeedBump,
    LevelCrossing,
    Unpaved,
    RoughPaving,
    /// The road is closed to cars at this hour.
    ClosedRoad,
    /// A stretch that floods, where it rains hard.
    Flood,
}

/// A bump, crossing or rough stretch coming up on the route.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct HazardAhead {
    pub kind: HazardKind,
    /// How far it is, in meters.
    pub distance_m: f64,
    /// How long a rough stretch goes on, in meters. None for what is one place.
    pub length_m: Option<f64>,
}

/// One file of the roadside data, by its column and row among the map tiles.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct RoadTile {
    pub x: u32,
    pub y: u32,
}

/// What the map draws beside the loaded route.
#[derive(Debug, Clone, PartialEq, Default, uniffi::Record)]
pub struct RoadMarks {
    /// Speed cameras. Empty where the law does not let their place be shown.
    pub cameras: Vec<Point>,
    /// Red light cameras, under the same law.
    pub red_lights: Vec<Point>,
    /// Where average speed zones start and end, under the same law.
    pub zones: Vec<Point>,
    /// Traffic lights.
    pub signals: Vec<Point>,
    /// Speed bumps.
    #[uniffi(default = [])]
    pub bumps: Vec<Point>,
    /// Level crossings of a railway or a tram line.
    #[uniffi(default = [])]
    pub crossings: Vec<Point>,
    /// The road signs of the country of these points. None where they do not tell it.
    #[uniffi(default = None)]
    pub sign_style: Option<SignStyle>,
}

/// Something that happened once.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CoreEvent {
    /// The core failed on an input and started over. A trip under way goes on.
    Recovered,
    TripStarted,
    TripStopped,
    TripPaused,
    TripResumed,
    Arrived,
    LeftRoute,
    BackOnRoute,
    WrongWay,
    /// No position has arrived for a while.
    SignalLost,
    SignalBack,
    /// The driver went over the speed limit in force.
    Speeding,
    SpeedOk,
    /// A speed camera, or a stretch where speed is checked, is coming up.
    CameraAhead,
    /// A speed bump, a level crossing or a rough surface is coming up.
    HazardAhead,
    /// A hole, bump or camera the driver marked is coming up.
    OwnAlertAhead,
    /// An average speed zone starts here.
    ZoneEntered,
    /// The average speed zone the driver was in is behind them.
    ZoneLeft,
    /// A low emission zone is coming up, or the trip is in one.
    LowEmissionAhead,
    /// A school zone is coming up, or the trip is in one.
    SchoolZoneAhead,
    /// A toll is coming up.
    TollAhead,
    /// The low sun is ahead.
    SunGlare,
    /// The driver has been at the wheel for the time they chose.
    BreakSuggested,
    /// The vehicle stood long enough to be the break that was suggested.
    BreakTaken,
}

/// What a trip came to, for the screen shown when it ends.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct TripTotals {
    pub distance_m: f64,
    pub duration_s: f64,
    /// The distance over the whole time, stops included, in km/h.
    pub average_kph: f64,
    pub top_kph: f64,
    /// Seconds driven over the speed the driver chose to be warned at.
    pub over_limit_s: f64,
    pub arrived: bool,
    /// Where the vehicle was when the trip arrived. Absent for a trip that was stopped.
    pub arrived_at: Option<Point>,
    /// Whether [`Core::driven_route_gpx`] has a way to give for this trip.
    pub way_driven: bool,
}

/// Work the platform must do.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum CoreEffect {
    /// Say `text` with a voice for `language_tag`, then call `speech_finished` with this id.
    Speak {
        id: u64,
        text: String,
        language_tag: String,
        /// The clips of a recorded voice that say the same, in order. Empty when the sentence
        /// cannot be built from clips.
        clips: Vec<String>,
    },
    /// Stop the utterance with this id, if it is still playing.
    StopSpeaking { id: u64 },
}

/// The answer to every call that can change something.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Update {
    pub events: Vec<CoreEvent>,
    /// To be started in this order.
    pub effects: Vec<CoreEffect>,
    /// Absent when no trip is running or its first position is not known yet.
    pub drive: Option<DriveState>,
    /// When to call `tick` if no other call is made before, on the clock of `now_ms`. Each
    /// answer replaces the one before it, and an absent one means there is nothing to wait for.
    pub wake_at_ms: Option<u64>,
    /// Guidance is paused by the driver: `drive` is the view of the moment they paused.
    pub paused: bool,
    /// The signal is lost, but positions still arrive, all too vague to use.
    pub signal_weak: bool,
}

/// Points closer than this to the drawn line are left out of it: under a pixel on the map.
const DRAWN_TOLERANCE_M: f64 = 1.0;

struct State {
    model: Model,
    route: Option<Arc<Route>>,
    /// Whether the loaded route was calculated or is a line of the driver's.
    kind: RouteKind,
    /// Counts the routes loaded. A route that gained its junctions is still the same loading.
    load: u64,
    /// What the map knows beside the loaded route. It goes with the route.
    beside: Option<Arc<RoadPoints>>,
    /// The speed limits along the loaded route. They go with it.
    limits: Option<Arc<RoadLimits>>,
    /// The limits of some hours and the low emission zones of the loaded route.
    rules: Option<Arc<RoadRules>>,
    /// The stretches of the loaded route with a problem that the driver drives anyway.
    kept: Arc<[KeptStretch]>,
    /// What the driver wrote on the loaded route.
    notes: Vec<LineNote>,
    /// The last step failed.
    failed: bool,
    /// What came of the inputs that are not answered with an [`Update`]. It goes out with the
    /// next one.
    held: Output,
}

impl State {
    /// Takes an input whose call has no [`Update`] to answer with.
    fn take(&mut self, input: Input, now_ms: u64) {
        let output = step(&mut self.model, input, Timestamp::new(now_ms));
        self.hold(output);
    }

    fn hold(&mut self, output: Output) {
        append(&mut self.held, output);
    }

    /// Runs `act` between two answers. A defect of ours in it does not end the trip, as in
    /// [`guarded`].
    fn between(&mut self, now_ms: u64, act: impl FnOnce(&mut Self)) {
        if catch_unwind(AssertUnwindSafe(|| act(self))).is_err() {
            let output = recover(self, now_ms);
            self.hold(output);
        }
    }

    /// Gives a trip along the loaded route what was read beside that route.
    fn hand_beside(&mut self, now_ms: u64) {
        if !self.is_on_loaded_route() {
            return;
        }
        if let Some(beside) = self.beside.clone() {
            self.take(Input::SetRoadPoints(beside), now_ms);
        }
        self.follow_limits(now_ms);
        self.follow_rules(now_ms);
        self.follow_kept(now_ms);
        self.follow_notes(now_ms);
    }
}

/// Reads a route file into the route to follow and what the screen shows of it.
fn read_route(
    bytes: &[u8],
    reversed: bool,
) -> Result<(Route, RouteInfo, Vec<LineNote>), CoreError> {
    let mut file = DrawnFile::from_bytes(bytes)?;
    // A note is a waypoint of the file too, and neither a place to mark nor a stop.
    let mut written = line_notes(bytes);
    without_notes(&mut file, bytes);
    let named: Vec<LatLng> = file.waypoints.iter().map(|place| place.position).collect();
    let places = file
        .waypoints
        .into_iter()
        .take(MAX_PLACES)
        .map(|place| Place {
            name: place.name,
            position: place.position.into(),
        })
        .collect();
    let drawn = file.lines.into_iter().next().ok_or(RouteError::NoLine)?;
    let line = if reversed {
        let backwards = drawn.line.points().iter().rev().copied().collect();
        Polyline::new(backwards).map_err(RouteError::Geometry)?
    } else {
        drawn.line
    };
    if reversed {
        // The file counts from its own start, which is where this way ends.
        for note in &mut written {
            note.along = note
                .along
                .map(|along| Meters::new((line.length().get() - along.get()).max(0.0)));
        }
    }
    let line_notes = notes_along(&line, &written);
    let mut stops = route_stops(bytes);
    if reversed {
        stops.reverse();
    }
    let inferred = infer_maneuvers(&line);
    // The first and last maneuvers are the departure and the arrival.
    let turns = inferred.len().saturating_sub(2);
    // A file this app wrote marks its stops. In any other, the named points on the line are.
    let maneuvers = if stops.is_empty() {
        let on_line = waypoint_stops(&line, &named);
        stops = on_line.iter().map(|stop| stop.1).collect();
        with_stops_at(inferred, on_line.into_iter().map(|stop| stop.0))
    } else {
        with_stops(inferred, &line, &stops)
    };
    // Turned around, the lanes are of the other side of the road.
    let lanes = if reversed {
        Vec::new()
    } else {
        route_lanes(bytes)
    };
    let route = Route::new(line, maneuvers)?.with_lanes(&lanes);
    let (geometry, geometry_along_m) = route
        .line()
        .simplified_measured(Meters::new(DRAWN_TOLERANCE_M))
        .into_iter()
        .map(|(point, along)| (Point::from(point), along.get()))
        .unzip();
    let info = RouteInfo {
        name: drawn.name,
        length_m: route.line().length().get(),
        turns: u32::try_from(turns).unwrap_or(u32::MAX),
        geometry,
        geometry_along_m,
        places,
        stops: stops.into_iter().map(Point::from).collect(),
        load: 0,
        end_street: dw_route::route_end_street(bytes),
        // The other way round is another drive.
        time_s: (!reversed)
            .then(|| dw_route::planned_route(bytes)?.time())
            .flatten()
            .map(dw_geo::Seconds::get),
        notes: line_notes
            .iter()
            .map(|note| RouteNote {
                text: note.text.clone(),
                point: note.position.into(),
                at_m: note.at.get(),
                clip: note.clip.clone(),
            })
            .collect(),
    };
    Ok((route, info, line_notes))
}

/// What a route file holds, without making it the route to follow. A file from a backup is
/// checked with this, so the route the driver has open stays the one a trip starts on.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read or holds no line to follow.
#[uniffi::export]
pub fn route_info(bytes: &[u8]) -> Result<RouteInfo, CoreError> {
    read_route(bytes, false).map(|(_, info, _)| info)
}

/// A box on the map, as an offline map download takes it. `west` greater than `east` means it
/// crosses the 180th meridian.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct MapArea {
    pub south: f64,
    pub west: f64,
    pub north: f64,
    pub east: f64,
}

impl From<Area> for MapArea {
    fn from(area: Area) -> Self {
        Self {
            south: area.south,
            west: area.west,
            north: area.north,
            east: area.east,
        }
    }
}

/// How many map tiles `area` needs at the zooms from `min_zoom` to `max_zoom`. A download is
/// checked against the limits of the map server with it, before it starts.
///
/// A box that is not on Earth, or a zoom range that cannot be counted, answers `u64::MAX`, so
/// the check refuses what it cannot measure.
#[must_use]
#[uniffi::export]
pub fn area_tiles(area: MapArea, min_zoom: u8, max_zoom: u8) -> u64 {
    Area::new(area.south, area.west, area.north, area.east)
        .map_or(u64::MAX, |area| area.tile_count(min_zoom, max_zoom))
}

/// Whether it is night at a place, at `unix_ms` milliseconds since 1970 UTC. The screen and
/// the map go dark with it. A point that is not a place on Earth counts as day.
#[must_use]
#[uniffi::export]
pub fn is_night(lat: f64, lng: f64, unix_ms: i64) -> bool {
    LatLng::new(lat, lng).is_ok_and(|place| dw_geo::is_night(place, unix_ms))
}

/// Whether a trip can use a position with this accuracy, in meters.
#[must_use]
#[uniffi::export]
pub fn is_usable_accuracy(accuracy_m: f64) -> bool {
    NavConfig::default().believes(Meters::new(accuracy_m))
}

/// Why a text is not a place, so the screen can say what to change.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum PlaceReadError {
    #[error("no text to read")]
    Empty,
    /// Too long, or not coordinates at all: an address, a name, numbers that do not pair up.
    #[error("the text is not coordinates")]
    NotCoordinates,
    /// It reads as two different places, and the app does not guess which.
    #[error("the text can be read as more than one place")]
    Ambiguous,
    #[error("the coordinates are not on Earth")]
    OutOfRange,
    /// A short plus code, with no position known to tell which of its places is meant.
    #[error("a short plus code needs a known place nearby")]
    NeedsPlaceNearby,
}

impl From<PlaceError> for PlaceReadError {
    fn from(error: PlaceError) -> Self {
        match error {
            PlaceError::Empty => Self::Empty,
            PlaceError::TooLong | PlaceError::NotCoordinates => Self::NotCoordinates,
            PlaceError::Ambiguous => Self::Ambiguous,
            PlaceError::OutOfRange => Self::OutOfRange,
            PlaceError::NeedsPlaceNearby => Self::NeedsPlaceNearby,
        }
    }
}

/// The place a typed or pasted text names: coordinates in decimal degrees, with minutes and
/// seconds, as a `geo:` address or as a plus code. Read on the device, with no network. `near`
/// is where the driver is, for a short plus code. `language` is the one the text was written
/// in, when that is known: the language of the app for what the driver typed, and none for a
/// text that came from somebody else.
///
/// # Errors
/// A [`PlaceReadError`] when the text is not one place. Nothing is guessed.
#[uniffi::export]
pub fn read_place(
    text: &str,
    near: Option<Point>,
    language: Option<Language>,
) -> Result<Point, PlaceReadError> {
    let near = near.and_then(|point| LatLng::new(point.lat, point.lng).ok());
    // The letter O is west (oeste) in these languages. In others it can be east, so there,
    // and where the language of the writer is not known, a text with it is refused as having
    // two readings.
    let west_o = matches!(
        language,
        Some(Language::PortugueseBrazil | Language::Spanish)
    );
    let place = parse_place(text, near, west_o)?;
    Ok(Point {
        lat: place.lat(),
        lng: place.lng(),
    })
}

/// The name another app gave the place of its `geo:` address. None when it gave none.
#[uniffi::export]
#[must_use]
pub fn name_in_place(text: &str) -> Option<String> {
    place_name(text)
}

/// The surroundings of a route, cut into the downloads that keep its map.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteAreas {
    /// The areas in the order they are driven. None crosses the 180th meridian.
    pub areas: Vec<MapArea>,
    /// Whether the areas reach the end of the route. A very long one is covered from its start
    /// as far as the areas allowed go.
    pub complete: bool,
}

/// The surroundings of a route, `margin_m` to each side, as areas in the order they are
/// driven. Each needs at most `max_tiles` tiles, so each is one download the map server
/// allows, unless `margin_m` around a single point already needs more: check each with
/// [`area_tiles`]. Points that are not places on Earth are left out.
#[must_use]
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the bindings hand over an owned list"
)]
pub fn route_areas(
    line: Vec<Point>,
    margin_m: f64,
    min_zoom: u8,
    max_zoom: u8,
    max_tiles: u64,
) -> RouteAreas {
    let line: Vec<LatLng> = line
        .iter()
        .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
        .collect();
    let margin = Meters::new(if margin_m.is_finite() { margin_m } else { 0.0 });
    let corridor = corridor_areas(&line, margin, min_zoom, max_zoom, max_tiles);
    RouteAreas {
        areas: corridor.areas.into_iter().map(MapArea::from).collect(),
        complete: corridor.complete,
    }
}

/// The app core. One per process; every method is safe to call from any thread.
#[derive(uniffi::Object)]
pub struct Core {
    state: Locked<State>,
}

impl std::fmt::Debug for Core {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Core").finish_non_exhaustive()
    }
}

#[uniffi::export]
impl Core {
    /// `language_tag` is what the device reports, such as `pt-BR`. The closest supported
    /// language is used.
    ///
    /// # Errors
    /// [`CoreError::Startup`] when the built-in prompt files cannot be loaded.
    #[uniffi::constructor]
    pub fn new(language_tag: &str) -> Result<Arc<Self>, CoreError> {
        let settings = Settings {
            locale: Some(Locale::negotiate(language_tag)),
            ..Settings::default()
        };
        let model = Model::new(settings).map_err(|error| CoreError::Startup {
            reason: chain(&error),
        })?;
        Ok(Arc::new(Self {
            state: Locked::new(State {
                model,
                route: None,
                kind: RouteKind::Drawn,
                load: 0,
                beside: None,
                limits: None,
                rules: None,
                kept: Arc::default(),
                notes: Vec::new(),
                failed: false,
                held: Output::default(),
            }),
        }))
    }

    /// Reads a route file (GPX, KML, KMZ, TCX, `GeoJSON` or ITN) and keeps its first line as
    /// the route to follow. Parsing is the slow part and runs before the core is locked, so
    /// position updates are never held up by it. Call it from a background thread.
    ///
    /// With `reversed` the line is followed from its end to its start, with the turns found
    /// again for that direction.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when the file cannot be read or holds no line to follow.
    pub fn load_route(&self, bytes: &[u8], reversed: bool) -> Result<RouteInfo, CoreError> {
        let (route, mut info, notes) = read_route(bytes, reversed)?;
        // Turned around it is a line like any other: no service would answer with it.
        let kind = if !reversed && is_road_route(bytes) {
            RouteKind::Calculated
        } else {
            RouteKind::Drawn
        };
        // The previous route can be large: it is freed after the lock is released.
        let previous = {
            let mut state = self.lock();
            // What was beside the route before says nothing of this one.
            state.beside = None;
            state.limits = None;
            state.rules = None;
            state.kept = Arc::default();
            state.notes = notes;
            state.load += 1;
            state.kind = kind;
            info.load = state.load;
            state.route.replace(Arc::new(route))
        };
        drop(previous);
        Ok(info)
    }

    /// Starts following the loaded route.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] when no route was loaded.
    pub fn start_trip(&self, now_ms: u64) -> Result<Update, CoreError> {
        self.begin_route(now_ms, |route, kind| Input::StartTrip { route, kind })
    }

    /// Goes on along the loaded route with a trip the app was closed on.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] when no route was loaded.
    pub fn take_up_trip(&self, now_ms: u64) -> Result<Update, CoreError> {
        self.begin_route(now_ms, |route, kind| Input::TakeUpTrip { route, kind })
    }

    /// What to ask the map service for the speed cameras and traffic lights beside the route
    /// of a `load`. Absent when it is not the loaded one: another route is told to nobody on
    /// its behalf.
    #[must_use]
    pub fn road_points_query(&self, load: u64) -> Option<String> {
        // The line is walked with the core free: a position must not wait for it.
        let route = self.route_of(load).ok()?;
        Some(road_points_query(route.line()))
    }

    /// Takes the answer to [`Self::road_points_query`] for the route of a `load`: from here on the
    /// driver is told of its speed cameras, also on a trip under way. Answers with what the
    /// map draws.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since, and [`CoreError::BadRouteFile`] when the answer is not one of the map
    /// service.
    pub fn set_road_points(
        &self,
        load: u64,
        answer: &[u8],
        now_ms: u64,
    ) -> Result<RoadMarks, CoreError> {
        self.route_of(load)?;
        self.take_road_points(load, road_points(answer)?, now_ms)
    }

    /// The files of the roadside data the loaded route runs through. Empty with no route.
    #[must_use]
    pub fn road_tiles(&self) -> Vec<RoadTile> {
        let route = self.lock().route.clone();
        route.map_or_else(Vec::new, |route| {
            road_tiles(route.line())
                .into_iter()
                .map(|tile| RoadTile {
                    x: tile.x,
                    y: tile.y,
                })
                .collect()
        })
    }

    /// Takes the files [`Self::road_tiles`] named, as many of them as could be had, and keeps
    /// what stands beside the route of a `load`. Answers with what the map draws.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since, and [`CoreError::BadRouteFile`] when a file is not one of the roadside
    /// data.
    #[expect(
        clippy::needless_pass_by_value,
        reason = "the binding hands a list over by value"
    )]
    pub fn set_road_tiles(
        &self,
        load: u64,
        files: Vec<Vec<u8>>,
        now_ms: u64,
    ) -> Result<RoadMarks, CoreError> {
        let route = self.route_of(load)?;
        let files: Vec<&[u8]> = files.iter().map(Vec::as_slice).collect();
        let points = road_points_in_tiles(&files, route.line())?;
        self.take_road_points(load, points, now_ms)
    }

    /// Whether the driver is told of speed cameras.
    pub fn set_camera_alerts(&self, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetCameraAlerts(on), now_ms)
    }

    /// Whether the driver is told of red light cameras.
    pub fn set_red_light_alerts(&self, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetRedLightAlerts(on), now_ms)
    }

    /// Whether the driver is told of average speed zones.
    pub fn set_zone_alerts(&self, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetZoneAlerts(on), now_ms)
    }

    /// Whether the driver is told of speed bumps.
    pub fn set_bump_alerts(&self, on: bool, now_ms: u64) -> Update {
        let input = Input::SetHazardAlerts(AppHazardKind::SpeedBump, on);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Whether the driver is told of level crossings.
    pub fn set_crossing_alerts(&self, on: bool, now_ms: u64) -> Update {
        let input = Input::SetHazardAlerts(AppHazardKind::LevelCrossing, on);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Whether the driver is told, with no route, of a road ahead closed at this hour.
    pub fn set_closed_alerts(&self, on: bool, now_ms: u64) -> Update {
        let input = Input::SetHazardAlerts(AppHazardKind::ClosedRoad, on);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Whether the driver is told of a place ahead that floods, while it rains hard there.
    pub fn set_flood_alerts(&self, on: bool, now_ms: u64) -> Update {
        let input = Input::SetHazardAlerts(AppHazardKind::Flood, on);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Whether the driver is told of rough surfaces: unpaved roads and cobbles.
    pub fn set_rough_alerts(&self, on: bool, now_ms: u64) -> Update {
        // Either kind turns the one switch.
        let input = Input::SetHazardAlerts(AppHazardKind::Unpaved, on);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Starts a trip straight to a place no road is known to reach. It begins where the
    /// first position finds the driver. The loaded route, if any, stays loaded. The trip says
    /// how far the place is and in which direction, and ends within reach of it. `taken_up`
    /// says the trip is one begun before the app was closed: the way driven from here is
    /// then not offered as a route, since its beginning was not seen.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] when the point is not on Earth.
    pub fn start_trip_to(
        &self,
        place: Point,
        taken_up: bool,
        now_ms: u64,
    ) -> Result<Update, CoreError> {
        let place = LatLng::new(place.lat, place.lng).map_err(|_| CoreError::BadPlace)?;
        Ok(advance(
            &mut self.lock(),
            Input::StartTripTo { place, taken_up },
            now_ms,
        ))
    }

    pub fn stop_trip(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::StopTrip, now_ms)
    }

    /// Stops guiding without ending the trip, until [`Core::resume_trip`].
    pub fn pause_trip(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::PauseTrip, now_ms)
    }

    pub fn resume_trip(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::ResumeTrip, now_ms)
    }

    /// Says the next maneuver again, with the distance to it now.
    pub fn repeat_prompt(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::RepeatPrompt, now_ms)
    }

    /// Says the maneuver after the next one, with the distance to it now.
    pub fn say_what_follows(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SayWhatFollows, now_ms)
    }

    /// Tells the core that the moment it asked to be woken at has come.
    pub fn tick(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::Tick, now_ms)
    }

    /// The way driven on the last trip straight to a place, as a GPX file that can be kept as
    /// a route. Absent while a trip runs, after a trip on a route, when the vehicle hardly
    /// moved and when a stretch of the way was not seen.
    pub fn driven_route_gpx(&self) -> Option<Vec<u8>> {
        self.lock().model.driven_gpx().map(String::into_bytes)
    }

    /// The stretches seen of the last drive when part of it was not seen, in the order driven.
    /// Empty when [`Self::driven_route_gpx`] has the whole of it, and when they tell too little.
    pub fn driven_parts(&self) -> Vec<Vec<Point>> {
        self.lock()
            .model
            .driven_parts()
            .into_iter()
            .map(|part| part.into_iter().map(Point::from).collect())
            .collect()
    }

    /// The stretches driven up to now, also while the trip runs, to be kept in case the system
    /// closes the app before the drive ends.
    pub fn driven_so_far(&self) -> Vec<Vec<Point>> {
        let parts = self.lock().model.driven_so_far();
        let points = |part: Vec<LatLng>| part.into_iter().map(Point::from).collect();
        parts.into_iter().map(points).collect()
    }

    /// What the last trip came to. Absent before a trip ends and while one runs.
    pub fn trip_totals(&self) -> Option<TripTotals> {
        let state = self.lock();
        let way_driven = state.model.has_driven_way();
        state.model.summary().map(|summary| TripTotals {
            distance_m: summary.distance.get(),
            duration_s: summary.duration.get(),
            average_kph: summary.average_speed.get(),
            top_kph: summary.top_speed.get(),
            over_limit_s: summary.over_limit.get(),
            arrived: summary.arrived,
            arrived_at: summary.arrived_at.map(Point::from),
            way_driven,
        })
    }

    /// Feeds one position. A reading with impossible coordinates is ignored.
    pub fn location(&self, fix: LocationFix, now_ms: u64) -> Update {
        let mut state = self.lock();
        match LatLng::new(fix.lat, fix.lng) {
            Ok(position) => {
                let fix = dw_nav::Fix {
                    position,
                    accuracy: Meters::new(fix.accuracy_m),
                    speed: fix.speed_mps.map(Kph::from_meters_per_second),
                    bearing: fix
                        .bearing_deg
                        .filter(|degrees| degrees.is_finite())
                        .map(Bearing::new),
                    time_ms: fix.time_ms,
                };
                advance(&mut state, Input::Location(fix), now_ms)
            }
            Err(_) => reply(&mut state, Output::default()),
        }
    }

    /// Reports the end of an utterance started by a `Speak` effect.
    pub fn speech_finished(&self, id: u64, succeeded: bool, now_ms: u64) -> Update {
        let result = if succeeded {
            EffectResult::SpeechDone
        } else {
            EffectResult::SpeechFailed
        };
        let input = Input::EffectResult {
            id: EffectId::from_raw(id),
            result,
        };
        advance(&mut self.lock(), input, now_ms)
    }

    pub fn set_language(&self, language: Language, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetLocale(language.into()), now_ms)
    }

    /// The language of the recorded voice the driver chose, or none for the voice of the
    /// device. Its clips are named in the word order of that language.
    pub fn set_voice_pack_language(&self, language: Option<Language>, now_ms: u64) -> Update {
        let input = Input::SetClipLocale(language.map(Locale::from));
        advance(&mut self.lock(), input, now_ms)
    }

    /// The units the voice speaks distances in. The screen asks [`shown_distance`] itself.
    pub fn set_units(&self, units: Units, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetUnits(units.into()), now_ms)
    }

    /// The driver is going to a charger, or no longer: leaving the line is then not told.
    pub fn set_charger_stop(&self, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetChargerStop(on), now_ms)
    }

    /// Tells the driver that the battery will not take them to the end of the route.
    pub fn say_charge_short(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SayChargeShort, now_ms)
    }

    /// The speed to warn above, in whole km/h. Absent turns the warning off.
    pub fn set_speed_limit(&self, kph: Option<u16>, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetSpeedLimit(kph), now_ms)
    }

    /// How far over that speed the driver may be before the warning, in whole km/h.
    pub fn set_speed_tolerance(&self, kph: u8, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetSpeedTolerance(kph), now_ms)
    }

    /// The same as a share of the limit, in percent. The larger of the two counts.
    pub fn set_speed_tolerance_percent(&self, percent: u8, now_ms: u64) -> Update {
        advance(
            &mut self.lock(),
            Input::SetSpeedTolerancePercent(percent),
            now_ms,
        )
    }

    /// After how many minutes at the wheel with no stop a break is suggested. Absent turns the
    /// suggestion off.
    pub fn set_break_reminder(&self, minutes: Option<u16>, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetBreakReminder(minutes), now_ms)
    }

    /// The weather forecast along the route of the trip under way, in meters along it. The
    /// driver is told of heavy rain, storms and freezing rain before reaching them.
    pub fn set_weather_ahead(&self, ahead: Vec<weather::WeatherAhead>, now_ms: u64) -> Update {
        let ahead = ahead
            .into_iter()
            .take(weather::MOST_AHEAD)
            .map(Into::into)
            .collect();
        advance(&mut self.lock(), Input::SetWeatherAhead(ahead), now_ms)
    }

    /// The stretches of the route of the trip under way that flood, only those where it rains
    /// hard, in meters along it. The driver is told before reaching each.
    pub fn set_floods_ahead(&self, ahead: Vec<floods::FloodStretch>, now_ms: u64) -> Update {
        let ahead = ahead
            .into_iter()
            .take(floods::MOST_AHEAD)
            .map(Into::into)
            .collect();
        advance(&mut self.lock(), Input::SetFloodsAhead(ahead), now_ms)
    }

    /// The turns the driver missed on earlier trips, the newest first. They are told of from
    /// farther away. A place that is not on Earth is left out.
    pub fn set_missed_turns(&self, places: Vec<Point>, now_ms: u64) -> Update {
        let places = places
            .into_iter()
            .filter_map(|place| LatLng::new(place.lat, place.lng).ok())
            .collect();
        advance(&mut self.lock(), Input::SetMissedTurns(places), now_ms)
    }

    /// The turn the driver did not take when they last left the route. Given once, and absent
    /// when they left it at no turn.
    pub fn take_missed_turn(&self) -> Option<Point> {
        self.lock().model.take_missed_turn().map(Point::from)
    }

    pub fn set_talk(&self, talk: Talk, now_ms: u64) -> Update {
        let verbosity = match talk {
            Talk::Full => Verbosity::Full,
            Talk::Less => Verbosity::Less,
            Talk::AlertsOnly => Verbosity::AlertsOnly,
            Talk::Mute => Verbosity::Mute,
        };
        advance(&mut self.lock(), Input::SetVerbosity(verbosity), now_ms)
    }
}

impl Core {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock()
    }
}

fn advance(state: &mut State, input: Input, now_ms: u64) -> Update {
    guarded(state, now_ms, |model| {
        step(model, input, Timestamp::new(now_ms))
    })
}

/// Runs a step that may panic on a defect of ours. The driver is not left without guidance for
/// it: the core starts over, and the trip goes on from the next position.
fn guarded(state: &mut State, now_ms: u64, act: impl FnOnce(&mut Model) -> Output) -> Update {
    // Whatever the step left half done is thrown away by the recovery.
    let done = catch_unwind(AssertUnwindSafe(|| act(&mut state.model)));
    let output = if let Ok(output) = done {
        state.failed = false;
        output
    } else {
        recover(state, now_ms)
    };
    reply(state, output)
}

/// The answer to a call: what was held since the last one, and then what came of this one.
fn reply(state: &mut State, output: Output) -> Update {
    let parts = [std::mem::take(&mut state.held), output];
    let events = parts.iter().flat_map(|part| part.events.iter().copied());
    let events = events.map(CoreEvent::from).collect();
    let effects = parts.into_iter().flat_map(|part| part.effects);
    let effects = effects.map(CoreEffect::from).collect();
    update(&state.model, events, effects)
}

fn append(first: &mut Output, then: Output) {
    first.events.extend(then.events);
    first.effects.extend(then.effects);
}

/// Starts the core over. What was held before stays held, and is older than this answer.
fn recover(state: &mut State, now_ms: u64) -> Output {
    let before = std::mem::take(&mut state.held);
    let now = Timestamp::new(now_ms);
    let again = std::mem::replace(&mut state.failed, true);
    let mut output = state.model.recover(again, now).unwrap_or_default();
    // What was read beside the route may be what the core fails on. Guidance goes on without it.
    let handed = !again && catch_unwind(AssertUnwindSafe(|| state.hand_beside(now_ms))).is_ok();
    // To be told after the recovery, which stops whatever was being said.
    append(&mut output, std::mem::replace(&mut state.held, before));
    if !handed {
        (state.beside, state.limits, state.rules) = (None, None, None);
        state.notes.clear();
        if !again {
            let more = state.model.recover(false, now).unwrap_or_default();
            output.effects.extend(more.effects);
        }
    }
    output
}

fn update(model: &Model, events: Vec<CoreEvent>, effects: Vec<CoreEffect>) -> Update {
    let drive = model.drive_view().map(|view| DriveState {
        position: view.position.into(),
        bearing_deg: view.bearing.degrees(),
        speed_kph: view.speed.get(),
        remaining_m: view.remaining.get(),
        time_left_s: view.time_left.map(Seconds::get),
        next: view.next.map(|next| NextTurn {
            sign: next.sign.into(),
            roundabout_exit: next.roundabout_exit,
            street: next.street,
            distance_m: next.distance.get(),
            then: next.then.map(Sign::from),
            tricky: next.tricky,
            exit_number: next.exit_number,
            toward: next.toward,
            after: next.after.into_iter().map(Sign::from).collect(),
            lanes: assist::lanes(next.lanes.as_deref()),
        }),
        off_route: view.off_route,
        off_route_by_m: view.off_route_by.map(Meters::get),
        speeding: view.speeding,
        confident: view.confident,
        turn_toward_deg: view.turn_toward,
        zone: view.zone.map(|zone| ZoneAhead {
            limit_kph: zone.limit_kph,
            average_kph: zone.average.map(Kph::get),
            over: zone.over,
        }),
        camera: view.camera.map(|camera| CameraAhead {
            kind: match camera.kind {
                dw_app::CameraKind::Speed => CameraKind::Speed,
                dw_app::CameraKind::RedLight => CameraKind::RedLight,
            },
            distance_m: camera.distance.map(Meters::get),
            limit_kph: camera.limit_kph,
            near: camera.near,
        }),
        own: (model.own_alert_ahead())
            .filter(|_| !view.off_route)
            .map(own_alerts::OwnAlertAhead::from),
        hazard: view.hazard.map(|hazard| HazardAhead {
            kind: match hazard.kind {
                AppHazardKind::SpeedBump => HazardKind::SpeedBump,
                AppHazardKind::LevelCrossing => HazardKind::LevelCrossing,
                AppHazardKind::Unpaved => HazardKind::Unpaved,
                AppHazardKind::RoughPaving => HazardKind::RoughPaving,
                AppHazardKind::ClosedRoad => HazardKind::ClosedRoad,
                AppHazardKind::Flood => HazardKind::Flood,
            },
            distance_m: hazard.distance.get(),
            length_m: hazard.length.map(Meters::get),
        }),
        way_back: model.trip().is_some_and(Trip::has_way_back),
        way_back_due: model.way_back_due(),
        way_back_offered: model.way_back_offered(),
        reroutes: model.reroutes(),
        low_emission: view.low_emission.map(|zone| LowEmission {
            distance_m: zone.distance.get(),
            name: zone.name.as_deref().map(str::to_owned),
        }),
        school_m: view.school.map(Meters::get),
        toll: view.toll.map(TollAhead::from),
        carpool: view.carpool.map(|lane| Carpool {
            whole_road: lane.whole,
            people: lane.people,
        }),
        sun_glare: view.sun_glare,
        in_tunnel: view.in_tunnel,
        sign_style: view.sign_style.map(SignStyle::from),
        ahead: view.ahead.map(|ahead| AheadPoint {
            position: ahead.position.into(),
            bearing_deg: ahead.bearing.degrees(),
        }),
        stops_left: u32::try_from(view.stops_left).unwrap_or(u32::MAX),
        road_limit: view.road_limit.map(|limit| RoadLimit {
            kph: limit.kph,
            estimated: limit.estimated,
        }),
    });
    Update {
        events,
        effects,
        drive,
        paused: model.is_paused(),
        signal_weak: model.signal_is_weak(),
        wake_at_ms: model.wake_at_ms(),
    }
}

impl From<CoreSign> for Sign {
    fn from(sign: CoreSign) -> Self {
        match sign {
            CoreSign::Depart => Self::Depart,
            CoreSign::Straight => Self::Straight,
            CoreSign::UTurn => Self::UTurn,
            CoreSign::SharpLeft => Self::SharpLeft,
            CoreSign::Left => Self::Left,
            CoreSign::SlightLeft => Self::SlightLeft,
            CoreSign::SlightRight => Self::SlightRight,
            CoreSign::Right => Self::Right,
            CoreSign::SharpRight => Self::SharpRight,
            CoreSign::KeepLeft => Self::KeepLeft,
            CoreSign::KeepMiddle => Self::KeepMiddle,
            CoreSign::KeepRight => Self::KeepRight,
            CoreSign::Merge => Self::Merge,
            CoreSign::Ramp => Self::Ramp,
            CoreSign::Exit => Self::Exit,
            CoreSign::Roundabout => Self::Roundabout,
            CoreSign::Arrive => Self::Arrive,
            CoreSign::Stop => Self::Stop,
        }
    }
}

impl From<LatLng> for Point {
    fn from(point: LatLng) -> Self {
        Self {
            lat: point.lat(),
            lng: point.lng(),
        }
    }
}

impl From<Event> for CoreEvent {
    fn from(event: Event) -> Self {
        match event {
            Event::Recovered => Self::Recovered,
            Event::TripStarted => Self::TripStarted,
            Event::TripStopped => Self::TripStopped,
            Event::TripPaused => Self::TripPaused,
            Event::TripResumed => Self::TripResumed,
            Event::Arrived => Self::Arrived,
            Event::LeftRoute => Self::LeftRoute,
            Event::BackOnRoute => Self::BackOnRoute,
            Event::WrongWay => Self::WrongWay,
            Event::SignalLost => Self::SignalLost,
            Event::SignalBack => Self::SignalBack,
            Event::Speeding => Self::Speeding,
            Event::BreakSuggested => Self::BreakSuggested,
            Event::BreakTaken => Self::BreakTaken,
            Event::SpeedOk => Self::SpeedOk,
            Event::CameraAhead => Self::CameraAhead,
            Event::HazardAhead => Self::HazardAhead,
            Event::ZoneEntered => Self::ZoneEntered,
            Event::ZoneLeft => Self::ZoneLeft,
            Event::LowEmissionAhead => Self::LowEmissionAhead,
            Event::SchoolZoneAhead => Self::SchoolZoneAhead,
            Event::TollAhead => Self::TollAhead,
            Event::SunGlare => Self::SunGlare,
            Event::OwnAlertAhead => Self::OwnAlertAhead,
        }
    }
}

impl From<Effect> for CoreEffect {
    fn from(effect: Effect) -> Self {
        match effect {
            Effect::Speak {
                id,
                text,
                locale,
                clips,
            } => Self::Speak {
                id: id.get(),
                text,
                language_tag: locale.tag().to_owned(),
                clips,
            },
            Effect::Cancel(id) => Self::StopSpeaking { id: id.get() },
        }
    }
}

impl Core {
    /// Keeps what stands beside the route of a `load`, unless another was loaded while it was
    /// read, and answers with what the map draws.
    fn take_road_points(
        &self,
        load: u64,
        points: RoadPoints,
        now_ms: u64,
    ) -> Result<RoadMarks, CoreError> {
        let points = Arc::new(points);
        let marks = RoadMarks::of(&points);
        let mut state = self.lock();
        if state.load != load {
            return Err(CoreError::OtherRoute);
        }
        state.beside = Some(Arc::clone(&points));
        state.between(now_ms, |state| {
            state.take(Input::SetRoadPoints(points), now_ms);
        });
        drop(state);
        Ok(marks)
    }

    /// Begins a trip along the loaded route, with what was read beside it.
    fn begin_route(
        &self,
        now_ms: u64,
        input: impl FnOnce(Arc<Route>, RouteKind) -> Input,
    ) -> Result<Update, CoreError> {
        let mut state = self.lock();
        let route = state.route.clone().ok_or(CoreError::NoRoute)?;
        let kind = state.kind;
        let started = advance(&mut state, input(route, kind), now_ms);
        state.between(now_ms, |state| state.hand_beside(now_ms));
        Ok(started)
    }
}

#[cfg(test)]
mod tests {
    use std::fmt::Write as _;

    use super::*;

    #[test]
    fn a_drawn_leg_keeps_every_point_of_the_answer() {
        // The example of the polyline format, read with the six decimals of the service.
        let answer = br#"{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC_mqNvxq`@"}]}}"#;

        let leg = road_leg(answer).unwrap();

        assert_eq!(leg.len(), 3);
        assert!((leg[0].lat - 3.85).abs() < 1e-9);
        assert!((leg[2].lng + 12.6453).abs() < 1e-9);
        assert!(road_leg(b"{}").is_err());
    }

    #[test]
    fn a_road_route_is_not_asked_for_from_a_point_off_the_earth() {
        let here = Point { lat: 0.0, lng: 0.0 };
        let off = Point {
            lat: 91.0,
            lng: 0.0,
        };
        let options = RouteOptions {
            style: RouteStyle::Shortest,
            avoid_highways: false,
            avoid_tolls: false,
            avoid_ferries: false,
            avoid_unpaved: false,
            vehicle_kind: VehicleKind::Car,
            vehicle: None,
            curves: None,
            aboard: 1,
        };

        let body = road_route_request(
            here,
            None,
            Vec::new(),
            here,
            options,
            Vec::new(),
            Vec::new(),
        )
        .unwrap();

        assert!(body.contains(r#""costing_options":{"auto":{"shortest":true}}"#));
        assert!(matches!(
            road_route_request(here, None, vec![off], here, options, Vec::new(), Vec::new()),
            Err(CoreError::BadPlace)
        ));
        assert!(matches!(
            road_route_request(
                here,
                None,
                vec![here; MAX_STOPS + 1],
                here,
                options,
                Vec::new(),
                Vec::new()
            ),
            Err(CoreError::BadPlace)
        ));
        assert!(matches!(
            road_route_request(here, None, Vec::new(), off, options, Vec::new(), Vec::new()),
            Err(CoreError::BadPlace)
        ));
        assert!(matches!(
            road_route_request(here, None, Vec::new(), here, options, vec![off], Vec::new()),
            Err(CoreError::BadPlace)
        ));
    }

    /// A straight kilometer east, then a left turn and 300 m north, one point every 10 m.
    fn gpx() -> Vec<u8> {
        let degree = 111_195.0;
        let east = (0..=100).map(|step| (f64::from(step) * 10.0, 0.0));
        let north = (1..=30).map(|step| (1_000.0, f64::from(step) * 10.0));
        let mut points = String::new();
        for (east, north) in east.chain(north) {
            write!(
                points,
                r#"<trkpt lat="{}" lon="{}"/>"#,
                north / degree,
                east / degree
            )
            .unwrap();
        }
        format!("<gpx><trk><name>Test drive</name><trkseg>{points}</trkseg></trk></gpx>")
            .into_bytes()
    }

    #[test]
    fn a_typed_place_is_read_or_refused_with_its_reason() {
        let found = read_place("17°42.804'S 178°3.9'E", None, Some(Language::English)).unwrap();
        assert!((found.lat + 17.7134).abs() < 1e-6 && (found.lng - 178.065).abs() < 1e-6);
        assert_eq!(
            read_place("Main Street 12", None, Some(Language::English)),
            Err(PlaceReadError::NotCoordinates)
        );
        assert_eq!(
            read_place("1,2,3,4", None, Some(Language::English)),
            Err(PlaceReadError::Ambiguous)
        );
        assert_eq!(
            read_place("9G8F+6X", None, Some(Language::English)),
            Err(PlaceReadError::NeedsPlaceNearby)
        );
        let near = Point {
            lat: 47.4,
            lng: 8.6,
        };
        assert!(read_place("9G8F+6X", Some(near), Some(Language::English)).is_ok());
        assert_eq!(
            read_place("8.05 S 34.9 O", None, Some(Language::English)),
            Err(PlaceReadError::Ambiguous)
        );
        // A text from somebody else says nothing of the language it was written in.
        assert!(matches!(
            read_place("8.05 S 34.9 O", None, None),
            Err(PlaceReadError::Ambiguous)
        ));
        let west = read_place("8.05 S 34.9 O", None, Some(Language::PortugueseBrazil)).unwrap();
        assert!((west.lng + 34.9).abs() < 1e-6);
    }

    #[test]
    fn an_area_that_cannot_be_measured_is_too_large_for_any_download() {
        let block = MapArea {
            south: 10.0,
            west: 10.0,
            north: 10.1,
            east: 10.1,
        };
        assert_eq!(area_tiles(block, 0, 10), 11);
        assert_eq!(area_tiles(block, 10, 0), u64::MAX);
        let nowhere = MapArea {
            south: f64::NAN,
            ..block
        };
        assert_eq!(area_tiles(nowhere, 0, 10), u64::MAX);
        let upside_down = MapArea {
            south: 11.0,
            ..block
        };
        assert_eq!(area_tiles(upside_down, 0, 10), u64::MAX);
    }

    #[test]
    fn a_route_is_cut_into_areas_that_each_fit_one_download() {
        let line: Vec<Point> = (0..=45)
            .map(|step| Point {
                lat: f64::from(step) / 10.0,
                lng: f64::from(step) / 10.0,
            })
            .chain([Point {
                lat: f64::NAN,
                lng: 0.0,
            }])
            .collect();
        let route = route_areas(line, 2_000.0, 0, 14, 3_000);
        assert!(route.complete);
        assert!(route.areas.len() > 1);
        for area in route.areas {
            assert!(area_tiles(area, 0, 14) <= 3_000, "{area:?}");
        }
    }

    #[test]
    fn night_is_asked_of_a_place_and_nowhere_counts_as_day() {
        // Midnight UTC on the first of January 2026, on the prime meridian and opposite it.
        let midnight = 1_767_225_600_000;
        assert!(is_night(0.0, 0.0, midnight));
        assert!(!is_night(0.0, 180.0, midnight));
        assert!(!is_night(f64::NAN, 0.0, midnight));
    }

    #[test]
    fn a_reversed_route_runs_from_the_end_of_the_file_to_its_start() {
        let core = Core::new("en").unwrap();
        let forward = core.load_route(&gpx(), false).unwrap();
        let backward = core.load_route(&gpx(), true).unwrap();
        assert_eq!(backward.geometry.first(), forward.geometry.last());
        assert_eq!(backward.geometry.last(), forward.geometry.first());
        assert_eq!(backward.turns, forward.turns);
        assert!((backward.length_m - forward.length_m).abs() < 0.001);
    }

    #[test]
    fn the_screen_gets_the_distance_the_voice_says() {
        let shown = |meters, units| shown_distance(meters, units);
        let near = shown(289.0, Units::Metric);
        assert_eq!(
            (near.amount, near.decimals, near.unit),
            (300.0, 0, DistanceUnit::Meters)
        );
        let far = shown(14_340.0, Units::Metric);
        assert_eq!(
            (far.amount, far.decimals, far.unit),
            (14.3, 1, DistanceUnit::Kilometers)
        );
        let feet = shown(100.0, Units::Imperial);
        assert_eq!(
            (feet.amount, feet.decimals, feet.unit),
            (350.0, 0, DistanceUnit::Feet)
        );
        let miles = shown(200_000.0, Units::Imperial);
        assert_eq!(
            (miles.amount, miles.decimals, miles.unit),
            (124.0, 0, DistanceUnit::Miles)
        );
    }

    impl Core {
        /// Meters driven on the trip under way.
        fn trip_totals_so_far(&self) -> f64 {
            let state = self.lock();
            state.model.trip().map_or(0.0, |trip| trip.driven().get())
        }
    }

    #[test]
    fn a_reversed_route_announces_the_turn_of_its_own_direction() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), true).unwrap();
        core.start_trip(0).unwrap();
        let degree = 111_195.0;
        let mut spoken = Vec::new();
        // South along the short leg, from its far end towards the corner.
        for second in 0..=28_u32 {
            let fix = LocationFix {
                lat: (300.0 - f64::from(second) * 10.0) / degree,
                lng: 1_000.0 / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(180.0),
                time_ms: u64::from(second) * 1_000,
            };
            let update = core.location(fix, u64::from(second) * 1_000);
            for effect in update.effects {
                if let CoreEffect::Speak { id, text, .. } = effect {
                    spoken.push(text);
                    core.speech_finished(id, true, u64::from(second) * 1_000);
                }
            }
        }
        // The file turns left at this corner. Driven backwards it is a right turn.
        assert!(
            spoken.iter().any(|text| text.contains("right")),
            "{spoken:?}"
        );
        assert!(
            !spoken.iter().any(|text| text.contains("left")),
            "{spoken:?}"
        );
    }

    /// A position `east` meters along the first leg of [`gpx`], one second for each 10 m.
    fn on_first_leg(core: &Core, east: u32) -> Update {
        let time_ms = u64::from(east) * 100;
        let fix = LocationFix {
            lat: 0.0,
            lng: f64::from(east) / 111_195.0,
            accuracy_m: 5.0,
            speed_mps: Some(10.0),
            bearing_deg: Some(90.0),
            time_ms,
        };
        core.location(fix, time_ms)
    }

    #[test]
    fn guidance_goes_on_after_the_core_fails_on_an_input() {
        let core = Core::new("en").unwrap();
        core.set_units(Units::Imperial, 0);
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        for step in 0..=30 {
            on_first_leg(&core, step * 10);
        }
        let before = core.trip_totals_so_far();

        let failed = guarded(&mut core.lock(), 30_500, |_| panic!("a defect"));

        assert_eq!(failed.events, vec![CoreEvent::Recovered]);
        let mut spoken = String::new();
        for step in 31..=98 {
            let update = on_first_leg(&core, step * 10);
            assert!(!update.events.contains(&CoreEvent::LeftRoute));
            let drive = update.drive.expect("the trip goes on");
            assert!((drive.remaining_m - f64::from(1_300 - step * 10)).abs() < 15.0);
            for effect in update.effects {
                if let CoreEffect::Speak { id, text, .. } = effect {
                    spoken.push_str(&text);
                    core.speech_finished(id, true, u64::from(step) * 1_000);
                }
            }
        }
        // The turn is still told, in the units the driver chose.
        assert!(
            spoken.contains("left") && spoken.contains("miles"),
            "{spoken}"
        );
        assert!(core.trip_totals_so_far() > before + 600.0);
    }

    #[test]
    fn on_a_second_lap_the_trip_goes_on_there_after_the_core_fails() {
        let degree = 111_195.0;
        // Two laps of a square of 500 m: each side is driven twice, the same way.
        let corners = [(0.0, 0.0), (500.0, 0.0), (500.0, 500.0), (0.0, 500.0)];
        let on_lap = |along: f64| {
            let sides = [0, 1, 2, 3].map(|side| (corners[side], corners[(side + 1) % 4]));
            let mut left = along % 2_000.0;
            for ((east, north), (to_east, to_north)) in sides {
                if left < 500.0 {
                    let share = left / 500.0;
                    let position = (
                        east + (to_east - east) * share,
                        north + (to_north - north) * share,
                    );
                    return position;
                }
                left -= 500.0;
            }
            corners[0]
        };
        let mut points = String::new();
        for step in 0..=400 {
            let (east, north) = on_lap(f64::from(step) * 10.0);
            let (lat, lon) = (north / degree, east / degree);
            write!(points, r#"<trkpt lat="{lat}" lon="{lon}"/>"#).unwrap();
        }
        let laps = format!("<gpx><trk><trkseg>{points}</trkseg></trk></gpx>");
        let core = Core::new("en").unwrap();
        core.load_route(laps.as_bytes(), false).unwrap();
        core.start_trip(0).unwrap();
        let drive = |step: u32| {
            let (east, north) = on_lap(f64::from(step) * 10.0);
            let time_ms = u64::from(step) * 1_000;
            let fix = LocationFix {
                lat: north / degree,
                lng: east / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: None,
                time_ms,
            };
            core.location(fix, time_ms)
        };
        for step in 0..=220 {
            drive(step);
        }

        guarded(&mut core.lock(), 220_500, |_| panic!("a defect"));

        let left = drive(221).drive.expect("the trip goes on").remaining_m;
        assert!((left - 1_790.0).abs() < 30.0, "{left}");
    }

    #[test]
    fn a_core_that_fails_twice_in_a_row_goes_on_with_less() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        for step in 0..=30 {
            on_first_leg(&core, step * 10);
        }
        guarded(&mut core.lock(), 30_100, |_| panic!("a defect"));

        let again = guarded(&mut core.lock(), 30_200, |_| panic!("a defect"));

        assert_eq!(again.events, vec![CoreEvent::Recovered]);
        assert!(again.drive.is_none(), "its place is looked for anew");
        let drive = on_first_leg(&core, 310).drive.expect("the trip goes on");
        assert!((drive.remaining_m - 990.0).abs() < 15.0);
    }

    /// The voice says every sentence to its end at once.
    fn hear(core: &Core, update: &Update, now_ms: u64) {
        for effect in &update.effects {
            if let CoreEffect::Speak { id, .. } = effect {
                core.speech_finished(*id, true, now_ms);
            }
        }
    }

    /// Drives onto the route and then leaves it, for `seconds` after the first position off it.
    fn leave_the_route(core: &Core, seconds: u64) -> Vec<Update> {
        for step in 0..=30_u32 {
            let update = on_first_leg(core, step * 10);
            hear(core, &update, u64::from(step) * 1_000);
        }
        let away = |second: u64| {
            let fix = LocationFix {
                lat: 400.0 / 111_195.0,
                lng: 300.0 / 111_195.0,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(0.0),
                time_ms: second * 1_000,
            };
            let update = core.location(fix, second * 1_000);
            hear(core, &update, second * 1_000);
            update
        };
        (31..=31 + seconds).map(away).collect()
    }

    fn says(update: &Update, words: &str) -> bool {
        update
            .effects
            .iter()
            .any(|effect| matches!(effect, CoreEffect::Speak { text, .. } if text.contains(words)))
    }

    #[test]
    fn what_is_said_while_the_road_is_being_read_reaches_the_driver() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        let left = leave_the_route(&core, 60);
        let told = left
            .iter()
            .position(|update| says(update, "left the route"))
            .expect("the driver is told of leaving");

        // The same drive, with an answer about the road read at the moment the position that tells came.
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        let before = u64::try_from(told).unwrap() - 1;
        assert!(
            !leave_the_route(&core, before)
                .iter()
                .any(|update| says(update, "left the route"))
        );
        let now_ms = (32 + before) * 1_000;
        core.set_warned_stretches(1, Vec::new(), now_ms);

        assert!(says(&core.tick(now_ms + 1), "left the route"));
    }

    #[test]
    fn what_was_held_before_a_failure_goes_out_before_the_recovery() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        {
            let mut state = core.lock();
            state.held.events.push(Event::Arrived);
            state.between(1_000, |_| panic!("a defect"));
        }

        let events = core.tick(2_000).events;
        assert_eq!(events, vec![CoreEvent::Arrived, CoreEvent::Recovered]);
    }

    #[test]
    fn what_was_held_goes_out_with_the_answer_to_a_position_that_is_ignored() {
        let core = Core::new("en").unwrap();
        core.lock().held.events.push(Event::Arrived);
        let nowhere = LocationFix {
            lat: f64::NAN,
            lng: 0.0,
            accuracy_m: 5.0,
            speed_mps: None,
            bearing_deg: None,
            time_ms: 1_000,
        };

        assert_eq!(
            core.location(nowhere, 1_000).events,
            vec![CoreEvent::Arrived]
        );
    }

    #[test]
    fn a_paused_trip_is_still_paused_after_the_core_fails() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.start_trip(0).unwrap();
        core.pause_trip(1_000);

        assert!(guarded(&mut core.lock(), 2_000, |_| panic!("a defect")).paused);
    }

    #[test]
    fn a_failure_with_no_trip_starts_none() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();

        let failed = guarded(&mut core.lock(), 1_000, |_| panic!("a defect"));

        assert_eq!(failed.events, vec![CoreEvent::Recovered]);
        assert_eq!((failed.drive, failed.wake_at_ms), (None, None));
    }

    #[test]
    fn a_trip_straight_to_a_place_says_how_far_and_which_way_and_ends_there() {
        let core = Core::new("en").unwrap();
        let degree = 111_195.0;
        let place = Point {
            lat: 0.0,
            lng: 500.0 / degree,
        };
        let off_earth = Point {
            lat: 95.0,
            lng: 0.0,
        };
        assert!(matches!(
            core.start_trip_to(off_earth, false, 0),
            Err(CoreError::BadPlace)
        ));

        let started = core.start_trip_to(place, false, 0).unwrap();
        assert_eq!(started.events, vec![CoreEvent::TripStarted]);
        let mut events = Vec::new();
        let mut first = None;
        // A way round: 300 m north of the line the whole way, then down to the place.
        for second in 0..=80_u32 {
            let east = (f64::from(second) * 10.0).min(500.0);
            let north = (300.0 - (f64::from(second) * 10.0 - 500.0).max(0.0)).max(0.0);
            let fix = LocationFix {
                lat: north / degree,
                lng: east / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(if second <= 50 { 90.0 } else { 180.0 }),
                time_ms: u64::from(second) * 1_000,
            };
            let update = core.location(fix, u64::from(second) * 1_000);
            first = first.or(update.drive);
            events.extend(update.events);
        }
        let first = first.unwrap();
        // 300 m beside the line and never told so: the place is 583 m away, to the south east.
        assert!(!first.off_route);
        assert!((first.remaining_m - 583.1).abs() < 1.0, "{first:?}");
        // Before any move the way the vehicle faces is not known, so no side is given.
        assert_eq!(first.turn_toward_deg, None, "{first:?}");
        assert!(first.next.is_none());
        assert_eq!(events, vec![CoreEvent::Arrived]);
    }

    #[test]
    fn the_voice_follows_the_units_chosen() {
        let core = Core::new("en").unwrap();
        core.load_route(&gpx(), false).unwrap();
        core.set_units(Units::Imperial, 0);
        core.start_trip(0).unwrap();
        let degree = 111_195.0;
        let mut spoken = Vec::new();
        for second in 0..=95_u32 {
            let fix = LocationFix {
                lat: 0.0,
                lng: f64::from(second) * 10.0 / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(90.0),
                time_ms: u64::from(second) * 1_000,
            };
            let update = core.location(fix, u64::from(second) * 1_000);
            for effect in update.effects {
                if let CoreEffect::Speak { id, text, .. } = effect {
                    spoken.push(text);
                    core.speech_finished(id, true, u64::from(second) * 1_000);
                }
            }
        }
        assert!(
            spoken
                .iter()
                .any(|text| text.contains("feet") || text.contains("mile")),
            "{spoken:?}"
        );
        assert!(
            !spoken.iter().any(|text| text.contains("meters")),
            "{spoken:?}"
        );
    }

    #[test]
    fn a_route_is_loaded_driven_and_spoken_through_the_interface() {
        let core = Core::new("pt_BR").unwrap();
        assert!(matches!(core.start_trip(0), Err(CoreError::NoRoute)));

        let info = core.load_route(&gpx(), false).unwrap();
        assert_eq!(info.name.as_deref(), Some("Test drive"));
        assert!((info.length_m - 1_300.0).abs() < 1.0);
        assert_eq!(info.turns, 1);
        // Two straight stretches: the map needs their three ends, guidance keeps all 131.
        assert_eq!(info.geometry.len(), 3);
        // Each point drawn says how far along the full line it is.
        assert_eq!(info.geometry_along_m.len(), 3);
        assert_eq!(info.geometry_along_m.first(), Some(&0.0));
        assert_eq!(info.geometry_along_m.last(), Some(&info.length_m));

        let started = core.start_trip(0).unwrap();
        assert_eq!(started.events, vec![CoreEvent::TripStarted]);
        assert_eq!(started.drive, None);

        let degree = 111_195.0;
        let mut spoken = Vec::new();
        let mut events = Vec::new();
        let mut last_drive = None;
        for second in 0..=130_u32 {
            let meters = f64::from(second) * 10.0;
            let (east, north, bearing) = if meters <= 1_000.0 {
                (meters, 0.0, 90.0)
            } else {
                (1_000.0, meters - 1_000.0, 0.0)
            };
            let fix = LocationFix {
                lat: north / degree,
                lng: east / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(bearing),
                time_ms: u64::from(second) * 1_000,
            };
            let now_ms = u64::from(second) * 1_000;
            let mut pending = vec![core.location(fix, now_ms)];
            while let Some(update) = pending.pop() {
                events.extend(update.events);
                last_drive = update.drive.or(last_drive);
                for effect in update.effects {
                    if let CoreEffect::Speak {
                        id,
                        text,
                        language_tag,
                        ..
                    } = effect
                    {
                        assert_eq!(language_tag, "pt-BR");
                        spoken.push(text);
                        // A platform that finishes every utterance at once.
                        pending.push(core.speech_finished(id, true, now_ms));
                    }
                }
            }
        }
        assert_eq!(
            spoken,
            vec![
                "Em 1 quilômetro, vire à esquerda",
                "Em 300 metros, vire à esquerda",
                "Vire à esquerda",
                "Em 300 metros, você chegará ao seu destino",
                "Você chegou ao seu destino",
            ]
        );
        assert_eq!(events, vec![CoreEvent::Arrived]);
        assert!(last_drive.is_some());
    }

    #[test]
    fn bad_input_is_an_error_or_is_ignored_and_never_a_panic() {
        let core = Core::new("xx").unwrap();
        assert!(matches!(
            core.load_route(b"not a route", false),
            Err(CoreError::BadRouteFile {
                problem: RouteFileProblem::NotRouteFile,
                ..
            })
        ));
        assert!(matches!(
            core.load_route(b"<gpx/>", false),
            Err(CoreError::BadRouteFile {
                problem: RouteFileProblem::NoLine,
                ..
            })
        ));
        let nonsense = LocationFix {
            lat: f64::NAN,
            lng: 500.0,
            accuracy_m: f64::INFINITY,
            speed_mps: Some(f64::NAN),
            bearing_deg: Some(f64::NAN),
            time_ms: 0,
        };
        let update = core.location(nonsense, 0);
        assert_eq!(
            update,
            Update {
                events: vec![],
                effects: vec![],
                drive: None,
                wake_at_ms: None,
                paused: false,
                signal_weak: false,
            }
        );
        assert_eq!(core.speech_finished(42, true, 0).effects, vec![]);
        assert_eq!(core.stop_trip(0).events, vec![]);
    }

    #[test]
    fn a_paused_trip_says_so_and_the_places_of_a_file_come_with_its_route() {
        let gpx = br#"<gpx><wpt lat="0.001" lon="0.002"><name>Fuel</name></wpt><trk><trkseg>
            <trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg></trk></gpx>"#;
        let core = Core::new("en").unwrap();
        let info = core.load_route(gpx, false).unwrap();
        assert_eq!(info.places.len(), 1);
        assert_eq!(info.places[0].name.as_deref(), Some("Fuel"));

        core.start_trip(0).unwrap();
        let paused = core.pause_trip(1_000);
        assert_eq!(paused.events, vec![CoreEvent::TripPaused]);
        assert!(paused.paused);
        assert_eq!(paused.wake_at_ms, None);
        let resumed = core.resume_trip(2_000);
        assert_eq!(resumed.events, vec![CoreEvent::TripResumed]);
        assert!(!resumed.paused);
        // No position yet, so there is no place to say an instruction from.
        assert_eq!(core.repeat_prompt(2_000).effects, vec![]);
    }

    #[test]
    fn what_was_read_beside_the_route_before_is_not_taken_for_the_one_loaded_now() {
        let core = Core::new("en").unwrap();
        let before = core.load_route(&gpx(), false).unwrap().load;
        let now = core.load_route(&gpx(), true).unwrap().load;
        let answer = br#"{"elements":[]}"#;

        assert!(matches!(
            core.set_road_points(before, answer, 0),
            Err(CoreError::OtherRoute)
        ));
        assert!(matches!(
            core.set_road_tiles(before, Vec::new(), 0),
            Err(CoreError::OtherRoute)
        ));
        assert!(core.set_road_points(now, answer, 0).is_ok());
        assert!(core.set_road_tiles(now, Vec::new(), 0).is_ok());
    }

    #[test]
    fn looking_at_a_file_leaves_the_loaded_route_alone() {
        let first = br#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg></trk></gpx>"#;
        let other = br#"<gpx><trk><name>Other</name><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1" lon="1.05"/></trkseg></trk></gpx>"#;
        let core = Core::new("en").unwrap();
        core.load_route(first, false).unwrap();
        assert_eq!(route_info(other).unwrap().name.as_deref(), Some("Other"));
        assert!(route_info(b"not a route").is_err());

        core.start_trip(0).unwrap();
        let on_first = LocationFix {
            lat: 0.0,
            lng: 0.002,
            accuracy_m: 5.0,
            speed_mps: Some(8.0),
            bearing_deg: Some(90.0),
            time_ms: 1_000,
        };
        let drive = core.location(on_first, 1_000).drive.unwrap();
        assert!(!drive.off_route);
        assert!(drive.remaining_m < 1_000.0);
    }
}
