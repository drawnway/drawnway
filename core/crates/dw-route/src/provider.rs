//! Answers of the services a route or a place is asked from, read into this crate's own
//! types. What a service calls things stays in here.

use std::collections::{BTreeSet, HashSet};
use std::f64::consts::PI;
use std::fmt::Write as _;

use dw_geo::{Bearing, LatLng, Meters, Nearby, Polyline, SegmentIndex};
use serde_json::Value;

use crate::enforcement::{
    ZoneGate, red_light_devices, watched_from, watched_heading, watches_red_light, zone_id,
};
use crate::xml::{check_size, clean_name, push_line};
use crate::{DrawnFile, RouteError};

/// A road route is a few thousand positions. More than this is not one.
const MAX_SHAPE_POINTS: usize = 500_000;
/// Places are a short list to pick from.
pub(crate) const MAX_PLACES: usize = 20;
/// The shape of a route keeps six decimals of a degree.
const SHAPE_SCALE: f64 = 1e6;
const CHUNK_BITS: u32 = 5;
const CHUNK_MASK: u8 = 0x1f;
const MORE_CHUNKS: u8 = 0x20;
const FIRST_CHAR: u8 = 63;
/// A coordinate fits in seven chunks of five bits. More is not a coordinate.
const MAX_CHUNKS: u32 = 7;

/// The query for things beside a road names the road in this many positions at most.
const MAX_QUERY_POINTS: usize = 300;
/// How close to the line a thing has to be to be asked for. The line asked with is a
/// simplified one, so the distance it was simplified by is added.
const QUERY_REACH_M: f64 = 35.0;
/// A speed camera this close to the line is told of as near it, when it is not on it.
pub const NEAR_CAMERA_M: f64 = 100.0;
/// The first try at how far the line asked with may stray from the route.
const QUERY_TOLERANCE_M: f64 = 10.0;
/// In how many places, evenly spaced, a route is asked which country it is in: enough to
/// meet one only crossed, and few enough for a public server.
const COUNTRY_SAMPLES: u32 = 8;
/// A bump or a crossing is a point of the road itself, not a post beside it: one farther than
/// this from the line is likely on a side street, and is neither drawn nor told of.
pub const HAZARD_REACH_M: f64 = 15.0;
/// More cameras or signals than this along one route is not an answer to keep whole.
const MAX_ROAD_POINTS: usize = 5_000;
/// A speed limit above this is not one of a road.
const MAX_LIMIT_KPH: f64 = 200.0;
const KPH_PER_MPH: f64 = 1.609_344;
/// The zoom of the map tiles the roadside files are cut into.
const TILE_ZOOM: u32 = 7;
/// A route across more tiles than this is read for its first ones.
const MAX_TILES: usize = 64;
/// How far apart the line is looked at, to find the tiles and the points near it.
const TILE_STEP_M: f64 = 100.0;
/// The side of the squares the line is marked in, in degrees: about 200 m.
const CELL_DEG: f64 = 0.002;
/// A drive with no route keeps the points this close to the vehicle.
pub(crate) const AROUND_M: f64 = 3_000.0;

/// A speed camera beside the road.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Camera {
    pub position: LatLng,
    /// The speed it enforces, in km/h, when the map says it.
    pub limit_kph: Option<u16>,
}

/// The way a camera looks at the road, when the map says it.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WatchedWay {
    /// Where the camera is, as in the list it is in.
    pub position: LatLng,
    /// The direction of travel of those it watches.
    pub heading: Bearing,
}

/// A camera whose ways differ by more than this watches more than one.
const SAME_WAY_DEG: f64 = 45.0;
/// Past this angle to the way a camera watches, the vehicle goes the other way.
const OTHER_WAY_DEG: f64 = 135.0;

/// What the map knows beside a route that the driver is told of or shown.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct RoadPoints {
    pub cameras: Vec<Camera>,
    /// Cameras that watch a red light.
    pub red_lights: Vec<LatLng>,
    /// Which way some of the cameras of both kinds look. A camera with none here is told of
    /// whichever way it is passed.
    pub watched: Vec<WatchedWay>,
    /// Where average speed zones start.
    pub zone_starts: Vec<ZoneGate>,
    /// Where average speed zones end.
    pub zone_ends: Vec<ZoneGate>,
    /// Traffic lights.
    pub signals: Vec<LatLng>,
    /// Speed bumps, and any other raised traffic calming.
    pub bumps: Vec<LatLng>,
    /// Level crossings of a railway or a tram line.
    pub crossings: Vec<LatLng>,
    /// The countries the route was found in, as two-letter codes in capitals. What may be
    /// said about a camera depends on the law there.
    pub countries: Vec<String>,
}

/// A place a search found.
#[derive(Debug, Clone, PartialEq)]
pub struct FoundPlace {
    /// What the place is called, or its street and number.
    pub name: String,
    /// Where it is, from the street outwards. Empty when the service says nothing.
    pub detail: String,
    pub position: LatLng,
}

impl DrawnFile {
    /// Reads the answer of a Valhalla route request as one line to follow, its legs joined.
    ///
    /// # Errors
    /// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a
    /// route answer, [`RouteError::BadPoint`] for a shape that cannot be read,
    /// [`RouteError::NoLine`] when the route has no length, and the size errors of any file.
    pub fn from_road_route(bytes: &[u8], name: Option<&str>) -> Result<Self, RouteError> {
        check_size(bytes)?;
        let answer: Value =
            serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
        let trip = answer.get("trip").ok_or(RouteError::UnknownFormat)?;
        line_of_trip(trip, name).map(|(file, _)| file)
    }
}

/// The line of one route of an answer, its legs joined, and where each of its legs ends.
pub(crate) fn line_of_trip(
    trip: &Value,
    name: Option<&str>,
) -> Result<(DrawnFile, Vec<LatLng>), RouteError> {
    let legs = trip
        .get("legs")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let mut positions: Vec<LatLng> = Vec::new();
    let mut leg_ends = Vec::new();
    for leg in legs {
        let shape = leg
            .get("shape")
            .and_then(Value::as_str)
            .ok_or(RouteError::UnknownFormat)?;
        decode_shape(shape, &mut positions)?;
        leg_ends.extend(positions.last().copied());
    }
    let mut lines = Vec::new();
    push_line(&mut lines, name.and_then(clean_name), positions)?;
    if lines.is_empty() {
        return Err(RouteError::NoLine);
    }
    let file = DrawnFile {
        lines,
        waypoints: Vec::new(),
    };
    Ok((file, leg_ends))
}

/// Appends the positions of an encoded shape. Each is the one before plus a small step, the
/// steps written five bits to a character.
pub(crate) fn decode_shape(shape: &str, positions: &mut Vec<LatLng>) -> Result<(), RouteError> {
    let mut bytes = shape.bytes();
    let (mut lat, mut lng) = (0_i64, 0_i64);
    loop {
        let index = positions.len();
        let Some(lat_step) = next_step(&mut bytes, index, "lat")? else {
            return Ok(());
        };
        let lng_step = next_step(&mut bytes, index, "lon")?.ok_or(RouteError::BadPoint {
            index,
            attribute: "lon",
        })?;
        lat = lat.saturating_add(lat_step);
        lng = lng.saturating_add(lng_step);
        if index >= MAX_SHAPE_POINTS {
            return Err(RouteError::TooComplex {
                limit: MAX_SHAPE_POINTS,
            });
        }
        #[expect(
            clippy::cast_precision_loss,
            reason = "a coordinate in millionths of a degree is far below 2^52"
        )]
        let position =
            LatLng::new(lat as f64 / SHAPE_SCALE, lng as f64 / SHAPE_SCALE).map_err(|_| {
                RouteError::BadPoint {
                    index,
                    attribute: "lat",
                }
            })?;
        positions.push(position);
    }
}

/// The next step of a shape, or none at its end.
fn next_step(
    bytes: &mut impl Iterator<Item = u8>,
    index: usize,
    attribute: &'static str,
) -> Result<Option<i64>, RouteError> {
    let bad = RouteError::BadPoint { index, attribute };
    let mut value = 0_i64;
    let mut chunks = 0_u32;
    loop {
        let Some(byte) = bytes.next() else {
            return if chunks == 0 { Ok(None) } else { Err(bad) };
        };
        let Some(chunk) = byte.checked_sub(FIRST_CHAR).filter(|chunk| *chunk < 64) else {
            return Err(bad);
        };
        if chunks >= MAX_CHUNKS {
            return Err(bad);
        }
        value |= i64::from(chunk & CHUNK_MASK) << (CHUNK_BITS * chunks);
        chunks += 1;
        if chunk & MORE_CHUNKS == 0 {
            // The lowest bit is the sign.
            let step = if value & 1 == 1 {
                !(value >> 1)
            } else {
                value >> 1
            };
            return Ok(Some(step));
        }
    }
}

/// Reads the answer of a Photon place search: the places in the order the service ranked
/// them, at most a short list. One it gives no position or no name for is left out.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a list
/// of places, and the size errors of any file.
pub fn found_places(bytes: &[u8]) -> Result<Vec<FoundPlace>, RouteError> {
    places_of(bytes, MAX_PLACES)
}

/// As [`found_places`], with no more than `limit` places read.
pub(crate) fn places_of(bytes: &[u8], limit: usize) -> Result<Vec<FoundPlace>, RouteError> {
    Ok(places_in(bytes)?
        .iter()
        .filter_map(found_place)
        .take(limit)
        .collect())
}

/// What a Photon answer lists, not read yet.
pub(crate) fn places_in(bytes: &[u8]) -> Result<Vec<Value>, RouteError> {
    check_size(bytes)?;
    let mut answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    match answer.get_mut("features").map(Value::take) {
        Some(Value::Array(features)) => Ok(features),
        _ => Err(RouteError::UnknownFormat),
    }
}

/// The positions that name `line` in a query, and how far in meters the line they make may
/// be from the real one.
pub(crate) fn query_points(line: &Polyline) -> (Vec<LatLng>, f64) {
    let mut tolerance = QUERY_TOLERANCE_M;
    let mut points = line.simplified(Meters::new(tolerance));
    // A long route is asked with a rougher line and a wider reach, never with more positions.
    while points.len() > MAX_QUERY_POINTS && tolerance < 5_000.0 {
        tolerance *= 2.0;
        points = line.simplified(Meters::new(tolerance));
    }
    points.truncate(MAX_QUERY_POINTS);
    (points, tolerance)
}

/// The Overpass query for the speed cameras and traffic lights beside `line`, and for the
/// countries at its ends and at places evenly spaced between them. One request for a whole
/// route: the line is named in few positions, however many the route has.
#[must_use]
pub fn road_points_query(line: &Polyline) -> String {
    let (points, tolerance) = query_points(line);
    let reach = QUERY_REACH_M + tolerance;
    let cameras = NEAR_CAMERA_M + tolerance;
    let mut around = String::new();
    for point in &points {
        // Writing to a String cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    // The relations say which of these nodes watch a red light: many cameras have no tag
    // of their own for it.
    let mut query = format!(
        "[out:json][timeout:25];(node(around:{cameras:.0}{around})[highway=speed_camera];\
         node(around:{reach:.0}{around})[highway=traffic_signals];)->.beside;\
         .beside out body {MAX_ROAD_POINTS};\
         rel(bn.beside:\"device\")[enforcement~\"^(maxspeed|traffic_signals)$\"]->.watching;\
         .watching out body {MAX_ROAD_POINTS};\
         (node(r.watching:\"from\");node(r.watching:\"to\"););out skel {MAX_ROAD_POINTS};"
    );
    query_countries(&mut query, line, COUNTRY_SAMPLES);
    query
}

/// Adds to a query the countries at the ends of `line` and at places between them.
pub(crate) fn query_countries(query: &mut String, line: &Polyline, samples: u32) {
    let length = line.length().get();
    for sample in 0..samples {
        let share = f64::from(sample) / f64::from(samples.saturating_sub(1).max(1));
        let at = line.point_at(Meters::new(length * share));
        let _ = write!(
            query,
            "is_in({:.5},{:.5});area._[\"ISO3166-1\"][admin_level=2];out tags;",
            at.lat(),
            at.lng()
        );
    }
}

/// One file of the roadside data: a Web Mercator tile at the zoom the data is cut into.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub struct RoadTile {
    /// The column, from the west.
    pub x: u32,
    /// The row, from the north.
    pub y: u32,
}

impl RoadTile {
    fn of(lat: f64, lng: f64) -> Self {
        let n = f64::from(1_u32 << TILE_ZOOM);
        let lat = lat.clamp(-85.0511, 85.0511).to_radians();
        let x = (lng + 180.0) / 360.0 * n;
        let y = (1.0 - lat.tan().asinh() / PI) / 2.0 * n;
        #[expect(
            clippy::cast_possible_truncation,
            clippy::cast_sign_loss,
            reason = "clamped to the tiles there are just before"
        )]
        let index = |value: f64| value.clamp(0.0, n - 1.0) as u32;
        Self {
            x: index(x),
            y: index(y),
        }
    }
}

/// The line with a point at least every [`TILE_STEP_M`], or as it is when that is too many.
fn stepped(line: &Polyline) -> Vec<LatLng> {
    line.densified(Meters::new(TILE_STEP_M))
        .map_or_else(|_| line.points().to_vec(), |dense| dense.points().to_vec())
}

/// The tiles of the roadside data a route runs through, in a steady order. A place within
/// reach of the line in the next tile counts, so the tiles a little to each side are in.
#[must_use]
pub fn road_tiles(line: &Polyline) -> Vec<RoadTile> {
    let margin = CELL_DEG / 2.0;
    let mut tiles = BTreeSet::new();
    for point in stepped(line) {
        for (lat, lng) in [
            (-margin, -margin),
            (-margin, margin),
            (margin, -margin),
            (margin, margin),
        ] {
            tiles.insert(RoadTile::of(point.lat() + lat, point.lng() + lng));
        }
    }
    tiles.into_iter().take(MAX_TILES).collect()
}

pub(crate) fn cell(lat: f64, lng: f64) -> (i32, i32) {
    #[expect(
        clippy::cast_possible_truncation,
        reason = "a latitude or longitude over the cell size is far inside an i32"
    )]
    let index = |degrees: f64| (degrees / CELL_DEG).floor() as i32;
    (index(lat), index(lng))
}

/// The squares `line` passes through, and those next to them.
pub(crate) fn cells_beside(line: &Polyline) -> HashSet<(i32, i32)> {
    let mut near = HashSet::new();
    for point in stepped(line) {
        let (lat, lng) = cell(point.lat(), point.lng());
        for (north, east) in (-1..=1).flat_map(|north| (-1..=1).map(move |east| (north, east))) {
            near.insert((lat + north, lng + east));
        }
    }
    near
}

/// Reads tiles of the roadside data and keeps what stands beside `line`. Each tile is text,
/// a point a line: `kind,lat,lon,limit,country`, and a zone id for the ends of average speed
/// zones. `docs/roadside-data-format.md` says what each kind is. A line that is not a point,
/// or of a kind not known, is skipped.
///
/// # Errors
/// [`RouteError::UnknownFormat`] for a tile that is not text, and the size errors of any file.
pub fn road_points_in_tiles(tiles: &[&[u8]], line: &Polyline) -> Result<RoadPoints, RouteError> {
    // The line is long and the points are many, so a point is measured against the line
    // only when it is in a square the line passes through or next to one.
    let near = cells_beside(line);
    let index = SegmentIndex::build(line);
    let mut beside = Nearby::default();
    read_rows(tiles, |kind, position| {
        if !near.contains(&cell(position.lat(), position.lng())) {
            return false;
        }
        let reach = match kind {
            Some("b" | "x") => HAZARD_REACH_M,
            Some("c") => NEAR_CAMERA_M,
            _ => QUERY_REACH_M,
        };
        index.find(line, position, Meters::new(reach), &mut beside);
        !beside.hits.is_empty()
    })
}

/// The tiles of the roadside data around a vehicle, in a steady order.
#[must_use]
pub fn road_tiles_around(position: LatLng) -> Vec<RoadTile> {
    let reach = Meters::new(AROUND_M);
    let side = |degrees| position.destination(Bearing::new(degrees), reach);
    let lats = [side(0.0).lat(), side(180.0).lat()];
    let lngs = [side(90.0).lng(), side(270.0).lng()];
    let tiles: BTreeSet<RoadTile> = lats
        .iter()
        .flat_map(|&lat| lngs.iter().map(move |&lng| RoadTile::of(lat, lng)))
        .collect();
    tiles.into_iter().collect()
}

/// The tiles of the roadside data that a box touches, in a steady order: those that are of use
/// inside it. All of them, for no part of a region to be left out: a zoom this low has a few thousand.
#[must_use]
pub fn road_tiles_in_box(one: LatLng, other: LatLng) -> Vec<RoadTile> {
    let (a, b) = (
        RoadTile::of(one.lat(), one.lng()),
        RoadTile::of(other.lat(), other.lng()),
    );
    (a.x.min(b.x)..=a.x.max(b.x))
        .flat_map(|x| (a.y.min(b.y)..=a.y.max(b.y)).map(move |y| RoadTile { x, y }))
        .collect()
}

/// What stands around a vehicle, out of the files [`road_tiles_around`] names, for a drive
/// with no route to place it on.
///
/// # Errors
/// As [`road_points_in_tiles`].
pub fn road_points_around(tiles: &[&[u8]], position: LatLng) -> Result<RoadPoints, RouteError> {
    read_rows(tiles, |_, at| position.distance_to(at).get() <= AROUND_M)
}

/// The rows of the roadside files that `wanted` keeps.
fn read_rows(
    tiles: &[&[u8]],
    mut wanted: impl FnMut(Option<&str>, LatLng) -> bool,
) -> Result<RoadPoints, RouteError> {
    let mut found = RoadPoints::default();
    for tile in tiles {
        check_size(tile)?;
        let text = std::str::from_utf8(tile).map_err(|_| RouteError::UnknownFormat)?;
        for row in text.lines() {
            let mut fields = row.split(',');
            let kind = fields.next();
            let number = |field: Option<&str>| field?.parse::<f64>().ok();
            let (Some(lat), Some(lng)) = (number(fields.next()), number(fields.next())) else {
                continue;
            };
            let Ok(position) = LatLng::new(lat, lng) else {
                continue;
            };
            // The cheap question first: what `wanted` asks may cost a search of the line.
            if !found.has_room(kind) || !wanted(kind, position) {
                continue;
            }
            let limit = fields.next().and_then(limit_kph);
            let country = fields.next().unwrap_or_default();
            let kept = found.keep_row(kind, position, limit, fields.next());
            if kept {
                found.in_country(country);
            }
        }
    }
    Ok(found)
}

/// Reads the answer to [`road_points_query`].
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, and the size errors of any file.
pub fn road_points(bytes: &[u8]) -> Result<RoadPoints, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    // The service says in a remark that it gave up part way. Such an answer is not kept.
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    let elements = answer
        .get("elements")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let watching = red_light_devices(elements);
    let ways = watched_from(elements);
    let mut found = RoadPoints::default();
    for element in elements {
        let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
        let position = || {
            let lat = element.get("lat")?.as_f64()?;
            let lng = element.get("lon")?.as_f64()?;
            LatLng::new(lat, lng).ok()
        };
        let id = element.get("id").and_then(Value::as_u64);
        let device = id.is_some_and(|id| watching.contains(&id));
        if let Some(headings) = id.and_then(|id| ways.get(&id))
            && let Some(position) = position()
        {
            for &heading in headings {
                found.keep_way(position, heading);
            }
        }
        match (tag("highway"), tag("ISO3166-1")) {
            (Some("speed_camera"), _) => {
                let limit = tag("maxspeed").and_then(limit_kph);
                let red = device || watches_red_light(tag);
                // A camera with a speed of its own checks it, whatever else it watches.
                if (!red || limit.is_some()) && found.cameras.len() < MAX_ROAD_POINTS {
                    found.cameras.extend(position().map(|position| Camera {
                        position,
                        limit_kph: limit,
                    }));
                }
                if red && found.red_lights.len() < MAX_ROAD_POINTS {
                    found.red_lights.extend(position());
                }
            }
            (Some("traffic_signals"), _) => {
                if found.signals.len() < MAX_ROAD_POINTS {
                    found.signals.extend(position());
                }
                if device && found.red_lights.len() < MAX_ROAD_POINTS {
                    found.red_lights.extend(position());
                }
            }
            (_, Some(code)) => found.in_country(code),
            // A device with no highway tag is a camera only the relation names.
            _ if device && found.red_lights.len() < MAX_ROAD_POINTS => {
                found.red_lights.extend(position());
            }
            _ => {}
        }
    }
    Ok(found)
}

impl RoadPoints {
    /// The way the camera at `position` looks, when the map says one and only one.
    #[must_use]
    pub fn watched_way(&self, position: LatLng) -> Option<Bearing> {
        let mut ways = self
            .watched
            .iter()
            .filter(|way| way.position == position)
            .map(|way| way.heading);
        let first = ways.next()?;
        ways.all(|other| other.difference(first) <= SAME_WAY_DEG)
            .then_some(first)
    }

    /// Whether a camera that looks `way` says nothing to a vehicle that goes `heading`.
    #[must_use]
    pub fn looks_the_other_way(way: Bearing, heading: Bearing) -> bool {
        heading.difference(way) > OTHER_WAY_DEG
    }

    fn keep_way(&mut self, position: LatLng, heading: Bearing) {
        if self.watched.len() < MAX_ROAD_POINTS {
            self.watched.push(WatchedWay { position, heading });
        }
    }

    /// Whether a row of this kind would be kept. False for a kind not known.
    fn has_room(&self, kind: Option<&str>) -> bool {
        let held = match kind {
            Some("c") => self.cameras.len(),
            Some("s") => self.signals.len(),
            Some("r") => self.red_lights.len(),
            Some("b") => self.bumps.len(),
            Some("x") => self.crossings.len(),
            Some("a") => self.zone_starts.len(),
            Some("z") => self.zone_ends.len(),
            _ => return false,
        };
        held < MAX_ROAD_POINTS
    }

    /// Keeps a row of a roadside file. False for one that names no camera, whose country
    /// then says nothing.
    fn keep_row(
        &mut self,
        kind: Option<&str>,
        position: LatLng,
        limit_kph: Option<u16>,
        extra: Option<&str>,
    ) -> bool {
        // The sixth field: the zone of an end of one, or the way a camera looks.
        if matches!(kind, Some("c" | "r"))
            && let Some(heading) = watched_heading(extra)
        {
            self.keep_way(position, heading);
        }
        match kind {
            Some("c") if self.cameras.len() < MAX_ROAD_POINTS => {
                self.cameras.push(Camera {
                    position,
                    limit_kph,
                });
                true
            }
            Some("s") if self.signals.len() < MAX_ROAD_POINTS => {
                self.signals.push(position);
                false
            }
            Some("r") if self.red_lights.len() < MAX_ROAD_POINTS => {
                self.red_lights.push(position);
                true
            }
            // Neither says anything of the law on cameras, so their country is not kept.
            Some("b") if self.bumps.len() < MAX_ROAD_POINTS => {
                self.bumps.push(position);
                false
            }
            Some("x") if self.crossings.len() < MAX_ROAD_POINTS => {
                self.crossings.push(position);
                false
            }
            Some(end @ ("a" | "z")) => {
                let gates = if end == "a" {
                    &mut self.zone_starts
                } else {
                    &mut self.zone_ends
                };
                let Some(id) = zone_id(extra).filter(|_| gates.len() < MAX_ROAD_POINTS) else {
                    return false;
                };
                gates.push(ZoneGate {
                    position,
                    limit_kph,
                    id,
                });
                true
            }
            _ => false,
        }
    }

    fn in_country(&mut self, code: &str) {
        let upper = code.to_ascii_uppercase();
        if is_country_code(code) && !self.countries.contains(&upper) {
            self.countries.push(upper);
        }
    }
}

fn is_country_code(code: &str) -> bool {
    code.len() == 2 && code.bytes().all(|byte| byte.is_ascii_alphabetic())
}

/// A speed limit as the map writes it: a number in km/h, or one followed by `mph`.
pub(crate) fn limit_kph(text: &str) -> Option<u16> {
    let text = text.trim();
    let (number, factor) = text
        .strip_suffix("mph")
        .map_or((text, 1.0), |miles| (miles.trim_end(), KPH_PER_MPH));
    let kph = number.parse::<f64>().ok()? * factor;
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "checked to be between 1 and 200 just before"
    )]
    (1.0..=MAX_LIMIT_KPH)
        .contains(&kph)
        .then(|| kph.round() as u16)
}

pub(crate) fn found_place(feature: &Value) -> Option<FoundPlace> {
    let coordinates = feature.pointer("/geometry/coordinates")?.as_array()?;
    let lng = coordinates.first()?.as_f64()?;
    let lat = coordinates.get(1)?.as_f64()?;
    let position = LatLng::new(lat, lng).ok()?;
    let properties = feature.get("properties")?;
    let text = |key: &str| {
        properties
            .get(key)
            .and_then(Value::as_str)
            .and_then(clean_name)
    };
    let street = match (text("street"), text("housenumber")) {
        (Some(street), Some(number)) => Some(format!("{street}, {number}")),
        (street, _) => street,
    };
    let name = text("name").or_else(|| street.clone())?;
    // Each part once, from the street outwards, without what the name already says.
    let mut parts: Vec<String> = Vec::new();
    let places = ["district", "city", "county", "state", "country"];
    for part in street
        .into_iter()
        .chain(places.iter().filter_map(|key| text(key)))
    {
        if part != name && !parts.contains(&part) {
            parts.push(part);
        }
    }
    Some(FoundPlace {
        name,
        detail: parts.join(", "),
        position,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The example of the polyline format, at six decimals.
    fn encode(points: &[(f64, f64)]) -> String {
        let mut out = String::new();
        let (mut last_lat, mut last_lng) = (0_i64, 0_i64);
        for &(lat, lng) in points {
            #[expect(
                clippy::cast_possible_truncation,
                reason = "test coordinates are small"
            )]
            let (lat, lng) = (
                (lat * SHAPE_SCALE).round() as i64,
                (lng * SHAPE_SCALE).round() as i64,
            );
            for step in [lat - last_lat, lng - last_lng] {
                let mut value = if step < 0 { !(step << 1) } else { step << 1 };
                while value >= 0x20 {
                    out.push(char::from(
                        u8::try_from((value & 0x1f) | 0x20).unwrap() + FIRST_CHAR,
                    ));
                    value >>= 5;
                }
                out.push(char::from(u8::try_from(value).unwrap() + FIRST_CHAR));
            }
            (last_lat, last_lng) = (lat, lng);
        }
        out
    }

    #[test]
    fn a_road_route_is_read_as_one_line_with_its_legs_joined() {
        let first = encode(&[(48.858_370, 2.294_481), (48.860_000, 2.300_000)]);
        let second = encode(&[(48.860_000, 2.300_000), (48.853_000, 2.349_900)]);
        let answer = format!(
            r#"{{"trip":{{"legs":[{{"shape":"{first}"}},{{"shape":"{second}"}}],"status":0}}}}"#
        );
        let file = DrawnFile::from_road_route(answer.as_bytes(), Some(" Notre-Dame ")).unwrap();
        assert_eq!(file.lines.len(), 1);
        let line = &file.lines[0];
        assert_eq!(line.name.as_deref(), Some("Notre-Dame"));
        // The point where the legs meet is there once.
        assert_eq!(line.line.points().len(), 3);
        let end = line.line.points()[2];
        assert!((end.lat() - 48.853).abs() < 1e-6 && (end.lng() - 2.3499).abs() < 1e-6);
    }

    #[test]
    fn an_answer_that_is_no_route_is_refused_with_its_reason() {
        let no_route = br#"{"error_code":442,"error":"No path could be found for input"}"#;
        assert!(matches!(
            DrawnFile::from_road_route(no_route, None),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            DrawnFile::from_road_route(b"{", None),
            Err(RouteError::Json(_))
        ));
        let cut = r#"{"trip":{"legs":[{"shape":"_p~iF~ps|U_"}]}}"#;
        assert!(matches!(
            DrawnFile::from_road_route(cut.as_bytes(), None),
            Err(RouteError::BadPoint { .. })
        ));
        let nowhere = r#"{"trip":{"legs":[{"shape":"!!!!"}]}}"#;
        assert!(matches!(
            DrawnFile::from_road_route(nowhere.as_bytes(), None),
            Err(RouteError::BadPoint { .. })
        ));
        let one = format!(
            r#"{{"trip":{{"legs":[{{"shape":"{}"}}]}}}}"#,
            encode(&[(1.0, 1.0)])
        );
        assert!(matches!(
            DrawnFile::from_road_route(one.as_bytes(), None),
            Err(RouteError::NoLine)
        ));
    }

    #[test]
    fn places_are_read_with_a_name_and_where_they_are() {
        let answer = br#"{"type":"FeatureCollection","features":[
            {"geometry":{"coordinates":[2.2945,48.8584],"type":"Point"},"type":"Feature",
             "properties":{"name":"Tour Eiffel","street":"Avenue Gustave Eiffel","city":"Paris","state":"Paris","country":"France"}},
            {"geometry":{"coordinates":[2.3499,48.853],"type":"Point"},"type":"Feature",
             "properties":{"street":"Parvis Notre-Dame","housenumber":"6","city":"Paris","country":"France"}},
            {"geometry":{"coordinates":[999,48.853],"type":"Point"},"properties":{"name":"Nowhere"}},
            {"geometry":{"coordinates":[2.0,48.0],"type":"Point"},"properties":{"country":"France"}}
        ]}"#;
        let places = found_places(answer).unwrap();
        assert_eq!(places.len(), 2);
        assert_eq!(places[0].name, "Tour Eiffel");
        assert_eq!(places[0].detail, "Avenue Gustave Eiffel, Paris, France");
        assert_eq!(places[1].name, "Parvis Notre-Dame, 6");
        assert_eq!(places[1].detail, "Paris, France");
        assert!((places[1].position.lng() - 2.3499).abs() < 1e-9);
    }

    #[test]
    fn a_long_answer_gives_a_short_list_and_a_wrong_one_is_refused() {
        let one = r#"{"geometry":{"coordinates":[1.0,1.0]},"properties":{"name":"A"}}"#;
        let many = format!(r#"{{"features":[{}]}}"#, vec![one; 60].join(","));
        assert_eq!(found_places(many.as_bytes()).unwrap().len(), MAX_PLACES);
        assert!(matches!(
            found_places(b"{}"),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(found_places(b"nope"), Err(RouteError::Json(_))));
    }

    #[test]
    fn cameras_signals_and_countries_are_read() {
        let answer = br#"{"elements":[
            {"type":"node","id":1,"lat":-23.56,"lon":-46.65,"tags":{"highway":"speed_camera","maxspeed":"50"}},
            {"type":"node","id":2,"lat":51.5,"lon":-0.1,"tags":{"highway":"speed_camera","maxspeed":"30 mph"}},
            {"type":"node","id":3,"lat":-23.57,"lon":-46.66,"tags":{"highway":"speed_camera","maxspeed":"signals"}},
            {"type":"node","id":4,"lat":-23.58,"lon":-46.66,"tags":{"highway":"traffic_signals"}},
            {"type":"node","id":5,"lat":95.0,"lon":0.0,"tags":{"highway":"traffic_signals"}},
            {"type":"area","id":6,"tags":{"ISO3166-1":"br","admin_level":"2"}},
            {"type":"area","id":7,"tags":{"ISO3166-1":"BR"}},
            {"type":"area","id":8,"tags":{"ISO3166-1":"Brazil"}}
        ]}"#;
        let found = road_points(answer).unwrap();
        let limits: Vec<_> = found
            .cameras
            .iter()
            .map(|camera| camera.limit_kph)
            .collect();
        assert_eq!(limits, [Some(50), Some(48), None]);
        assert_eq!(found.signals.len(), 1);
        assert_eq!(found.countries, ["BR"]);
        assert!(matches!(road_points(b"{}"), Err(RouteError::UnknownFormat)));
    }

    #[test]
    fn a_long_route_is_asked_for_in_few_positions() {
        // A zigzag of 20,000 corners, 100 m apart.
        let points: Vec<LatLng> = (0..20_000)
            .map(|step| {
                let lat = f64::from(step % 2) * 0.001;
                LatLng::new(lat, f64::from(step) * 0.001).unwrap()
            })
            .collect();
        let query = road_points_query(&Polyline::new(points).unwrap());
        let positions = query.split("[highway=speed_camera]").next().unwrap();
        assert!(positions.matches(',').count() <= 2 * MAX_QUERY_POINTS);
        assert!(query.contains("[highway=traffic_signals]"));
        assert_eq!(query.matches("is_in(").count(), 8);
    }

    /// Avenida Paulista, from the museum toward Consolação, in Sao Paulo.
    fn avenue() -> Polyline {
        Polyline::new(vec![
            LatLng::new(-23.561_41, -46.655_88).unwrap(),
            LatLng::new(-23.556_64, -46.662_30).unwrap(),
        ])
        .unwrap()
    }

    #[test]
    fn a_route_names_the_tile_it_runs_through() {
        // Zoom 7 around Sao Paulo, as the pipeline that writes the files works it out.
        assert_eq!(road_tiles(&avenue()), vec![RoadTile { x: 47, y: 72 }]);
        // A line across the meridian of Greenwich runs through the tiles on both sides.
        let across = Polyline::new(vec![
            LatLng::new(51.5, -0.05).unwrap(),
            LatLng::new(51.5, 0.05).unwrap(),
        ])
        .unwrap();
        assert_eq!(
            road_tiles(&across),
            vec![RoadTile { x: 63, y: 42 }, RoadTile { x: 64, y: 42 }]
        );
    }

    #[test]
    fn bumps_and_crossings_are_read_from_a_tile() {
        let tile = b"b,-23.56000,-46.65778,,br\n\
            x,-23.55903,-46.65909,30,DE\n\
            b,-23.50000,-46.65909,,br\n";
        let found = road_points_in_tiles(&[tile.as_slice()], &avenue()).unwrap();
        assert_eq!(found.bumps.len(), 1);
        assert_eq!(found.crossings.len(), 1);
        assert_eq!(found.cameras, []);
        // Only a camera makes the law of a country matter.
        assert_eq!(found.countries, Vec::<String>::new());
    }

    #[test]
    fn only_what_stands_beside_the_route_is_kept_from_a_tile() {
        let tile = b"c,-23.56000,-46.65778,50,br\n\
            c,-23.56000,-46.60000,60,DE\n\
            s,-23.55903,-46.65909,,\n\
            s,-23.50000,-46.65909,,\n\
            q,-23.56000,-46.65778,,\n\
            not a point\n\
            c,91,0,50,BR\n";
        let found = road_points_in_tiles(&[tile.as_slice()], &avenue()).unwrap();
        assert_eq!(found.cameras.len(), 1);
        assert_eq!(found.cameras[0].limit_kph, Some(50));
        // The camera far from the route says nothing of the countries the route is in.
        assert_eq!(found.countries, vec!["BR".to_owned()]);
        assert_eq!(found.signals.len(), 1);
        assert!(matches!(
            road_points_in_tiles(&[[0xff_u8, 0xfe].as_slice()], &avenue()),
            Err(RouteError::UnknownFormat)
        ));
        assert_eq!(
            road_points_in_tiles(&[], &avenue()).unwrap(),
            RoadPoints::default()
        );
    }

    #[test]
    fn a_speed_camera_within_a_hundred_meters_is_asked_for_and_kept() {
        // About 80 m and 130 m north west of a line that runs north west.
        let tile = b"c,-23.55849,-46.65872,50,br\n\
            c,-23.55812,-46.65826,60,br\n\
            s,-23.55849,-46.65872,,br\n";
        let found = road_points_in_tiles(&[tile.as_slice()], &avenue()).unwrap();
        let limits: Vec<_> = found.cameras.iter().map(|c| c.limit_kph).collect();
        assert_eq!(limits, [Some(50)]);
        // Only cameras are looked for that far.
        assert_eq!(found.signals, []);
        let query = road_points_query(&avenue());
        assert!(query.contains("node(around:110,"), "{query}");
    }

    #[test]
    fn an_answer_the_service_gave_up_on_part_way_is_refused() {
        let answer = br#"{"elements":[{"type":"node","id":1,"lat":-23.56,"lon":-46.65,
            "tags":{"highway":"speed_camera"}}],"remark":"runtime error: Query timed out"}"#;
        assert!(matches!(
            road_points(answer),
            Err(RouteError::UnknownFormat)
        ));
    }

    #[test]
    fn a_country_only_crossed_on_the_way_is_asked_about() {
        // From the Eiffel Tower to the Duomo of Milan by way of the Federal Palace in Bern.
        let line = Polyline::new(vec![
            LatLng::new(48.858_37, 2.294_48).unwrap(),
            LatLng::new(46.946_59, 7.444_28).unwrap(),
            LatLng::new(45.464_20, 9.191_90).unwrap(),
        ])
        .unwrap();
        let query = road_points_query(&line);
        let asked: Vec<f64> = query
            .split("is_in(")
            .skip(1)
            .filter_map(|part| part.split(',').next()?.parse().ok())
            .collect();
        assert_eq!(asked.len(), 8);
        assert!(
            asked.iter().any(|lat| (46.0..47.5).contains(lat)),
            "{asked:?}"
        );
        assert!((asked[0] - 48.858_37).abs() < 1e-4);
        assert!((asked[7] - 45.464_20).abs() < 1e-4);
    }

    #[test]
    fn a_tile_keeps_the_very_points_a_scan_of_the_whole_line_would() {
        let line = avenue();
        let spots: Vec<LatLng> = (0..40)
            .flat_map(|north| (0..40).map(move |east| (north, east)))
            .map(|(north, east)| {
                LatLng::new(
                    -23.5615 + f64::from(north) * 0.000_13,
                    -46.6624 + f64::from(east) * 0.000_17,
                )
                .unwrap()
            })
            .collect();
        let tile = spots.iter().fold(String::new(), |mut rows, spot| {
            let _ = writeln!(rows, "b,{},{},,br", spot.lat(), spot.lng());
            rows
        });
        let found = road_points_in_tiles(&[tile.as_bytes()], &line).unwrap();
        let expected: Vec<LatLng> = spots
            .into_iter()
            .filter(|&spot| line.project(spot).lateral.get() <= HAZARD_REACH_M)
            .collect();
        assert!(expected.len() > 1);
        assert_eq!(found.bumps, expected);
    }
}
