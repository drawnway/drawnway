//! The regions of the world that can be kept on the device whole, and which of them can answer
//! a question about roads. The list is a file published for the app.

use std::f64::consts::PI;

use dw_geo::{Area, LatLng};
use serde_json::Value;
use thiserror::Error;

use crate::road::MAX_STOPS;
use crate::xml::clean_name;

/// The format this reader knows. A file of another one is refused as a whole.
const FORMAT_VERSION: u64 = 1;
/// A list for the whole world stays far below this.
const MAX_BYTES: usize = 4 * 1024 * 1024;
const MAX_REGIONS: usize = 1_000;
/// Bounds the work of asking whether a point is inside.
const MAX_CORNERS: usize = 5_000;
const MIN_CORNERS: usize = 3;
const MAX_ID_CHARS: usize = 40;
const MAX_PATH_CHARS: usize = 120;
/// What one file may take on the device. A larger number is a mistake in the list.
const MAX_FILE_BYTES: u64 = 4 * 1024 * 1024 * 1024;
/// The map has no tiles closer than this: it draws the same ones larger.
const MAX_MAP_ZOOM: u8 = 14;
const SHA256_CHARS: usize = 64;
const DATE_CHARS: usize = 10;
/// The longest request looked at: a line of 190 km with a point each 20 m is a third of it.
const MAX_REQUEST_BYTES: usize = 2 * 1024 * 1024;

/// Why a list of regions could not be read at all. A single bad region is left out instead.
#[derive(Debug, Error)]
pub enum RegionsError {
    #[error("region list is {size} bytes, the limit is {limit}")]
    TooLarge { size: usize, limit: usize },
    #[error("region list is not well-formed JSON")]
    Json(#[source] serde_json::Error),
    #[error("file is not a list of regions")]
    NotRegions,
    #[error("region list has format version {0}, which this app does not read")]
    Version(u64),
}

/// What a file of a region is for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RegionFileKind {
    /// What routes are calculated from.
    Roads,
    /// What the map is drawn from.
    Map,
    /// Streets and places, to search by name.
    Places,
}

/// One file to download.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RegionFile {
    pub kind: RegionFileKind,
    /// Where it is under the address the app downloads from. Only plain names and slashes.
    pub path: String,
    /// The bytes to download, and the bytes kept once it is unpacked.
    pub bytes: u64,
    pub unpacked: u64,
    /// Of the file as downloaded, in lower case.
    pub sha256: String,
}

/// What the map knows of a region, as the pipeline counted it. The shares are of the length of
/// the main roads, in percent.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RegionCoverage {
    pub limits: u8,
    pub lanes: u8,
    pub lit: u8,
    pub surface: u8,
    pub width: u8,
    pub cameras: u32,
    pub signals: u32,
    pub tolls: u32,
}

/// A part of the world that is kept on the device as one thing.
#[derive(Debug, Clone, PartialEq)]
pub struct Region {
    pub id: String,
    /// Two letters, as in ISO 3166.
    pub country: String,
    pub name: String,
    /// The day its data was made, as year, month and day. Later days compare greater.
    pub made: String,
    pub files: Vec<RegionFile>,
    /// None for a region made before it was counted.
    pub coverage: Option<RegionCoverage>,
    outline: Outline,
}

/// The rings around a region. A point is inside when a ray from it crosses them an odd number
/// of times, so an island is one more ring and a hole is too. As in `GeoJSON`, no ring crosses
/// the 180th meridian.
#[derive(Debug, Clone, PartialEq)]
struct Outline {
    rings: Vec<Vec<LatLng>>,
    south: f64,
    north: f64,
}

impl Outline {
    fn new(rings: Vec<Vec<LatLng>>) -> Option<Self> {
        let corners = || rings.iter().flatten().map(|corner| corner.lat());
        let count = corners().count();
        if count > MAX_CORNERS || rings.is_empty() || rings.iter().any(|r| r.len() < MIN_CORNERS) {
            return None;
        }
        let south = corners().fold(f64::INFINITY, f64::min);
        let north = corners().fold(f64::NEG_INFINITY, f64::max);
        Some(Self {
            rings,
            south,
            north,
        })
    }

    fn holds(&self, point: LatLng) -> bool {
        if point.lat() < self.south || point.lat() > self.north {
            return false;
        }
        let crossed = |ring: &Vec<LatLng>| {
            let next = ring.iter().skip(1).chain(ring.first());
            ring.iter()
                .zip(next)
                .filter(|(a, b)| {
                    (a.lat() > point.lat()) != (b.lat() > point.lat())
                        && point.lng()
                            < a.lng()
                                + (b.lng() - a.lng()) * (point.lat() - a.lat())
                                    / (b.lat() - a.lat())
                })
                .count()
        };
        self.rings.iter().map(crossed).sum::<usize>() % 2 == 1
    }
}

impl Region {
    /// The rings around it, as [`Region::holds`] reads them.
    #[must_use]
    pub fn outline(&self) -> &[Vec<LatLng>] {
        &self.outline.rings
    }

    /// How large the box around it is, in square degrees: enough to tell a region from one that
    /// surrounds it.
    #[must_use]
    pub fn extent(&self) -> f64 {
        let lngs = || self.outline.rings.iter().flatten().map(|at| at.lng());
        let east = lngs().fold(f64::NEG_INFINITY, f64::max);
        let west = lngs().fold(f64::INFINITY, f64::min);
        (self.outline.north - self.outline.south) * (east - west)
    }

    /// Whether a point is inside the region.
    #[must_use]
    pub fn holds(&self, point: LatLng) -> bool {
        self.outline.holds(point)
    }

    /// Whether the files of this region can answer a request to the router: every place it
    /// goes through, or every point of the line it asks about, is inside.
    #[must_use]
    pub fn answers(&self, request: &str) -> bool {
        request_points(request)
            .is_some_and(|points| !points.is_empty() && points.iter().all(|&at| self.holds(at)))
    }

    /// Whether a map tile lies inside the region, as far as its corners, the middle of its sides
    /// and its own middle tell. One that is only partly inside would be drawn with a part of it
    /// missing.
    #[must_use]
    pub fn holds_tile(&self, zoom: u8, column: u32, row: u32) -> bool {
        let tiles = 2_f64.powi(i32::from(zoom));
        (0..9_u8).all(|step| {
            let x = (f64::from(column) + f64::from(step % 3) / 2.0) / tiles;
            let y = (f64::from(row) + f64::from(step / 3) / 2.0) / tiles;
            let lat = (PI * (1.0 - 2.0 * y)).sinh().atan().to_degrees();
            LatLng::new(lat, x * 360.0 - 180.0).is_ok_and(|at| self.holds(at))
        })
    }

    /// Whether every tile a screen showing `area` needs lies inside the region.
    #[must_use]
    pub fn holds_view(&self, area: &Area) -> bool {
        let tiles = area.view_tiles(MAX_MAP_ZOOM);
        !tiles.is_empty()
            && tiles
                .iter()
                .all(|tile| self.holds_tile(tile.zoom, tile.column, tile.row))
    }
}

/// The places or the line of a request, as the core wrote it.
fn request_points(request: &str) -> Option<Vec<LatLng>> {
    if request.len() > MAX_REQUEST_BYTES {
        return None;
    }
    let request: Value = serde_json::from_str(request).ok()?;
    let points = request.get("locations").or_else(|| request.get("shape"))?;
    points.as_array()?.iter().map(point_of).collect()
}

fn point_of(value: &Value) -> Option<LatLng> {
    LatLng::new(value.get("lat")?.as_f64()?, value.get("lon")?.as_f64()?).ok()
}

/// Reads the published list. A region this reader cannot make sense of is left out.
///
/// # Errors
/// [`RegionsError`] when the file as a whole is not a list this app reads.
pub fn read_regions(bytes: &[u8]) -> Result<Vec<Region>, RegionsError> {
    if bytes.len() > MAX_BYTES {
        return Err(RegionsError::TooLarge {
            size: bytes.len(),
            limit: MAX_BYTES,
        });
    }
    let list: Value = serde_json::from_slice(bytes).map_err(RegionsError::Json)?;
    let version = list.get("format").and_then(Value::as_u64);
    match version {
        Some(FORMAT_VERSION) => {}
        Some(other) => return Err(RegionsError::Version(other)),
        None => return Err(RegionsError::NotRegions),
    }
    let regions = list.get("regions").and_then(Value::as_array);
    Ok(regions
        .ok_or(RegionsError::NotRegions)?
        .iter()
        .take(MAX_REGIONS)
        .filter_map(region_of)
        .collect())
}

fn region_of(value: &Value) -> Option<Region> {
    let text = |key: &str| value.get(key)?.as_str();
    let id = text("id").filter(|id| is_plain(id, MAX_ID_CHARS) && !id.contains(['/', '.']))?;
    let country = text("country")
        .filter(|code| code.len() == 2 && code.bytes().all(|b| b.is_ascii_uppercase()))?;
    let made = text("made").filter(|day| is_date(day))?;
    let rings = value.get("outline")?.as_array()?;
    let outline: Option<Vec<Vec<LatLng>>> = rings.iter().map(ring_of).collect();
    let files = value.get("files")?.as_array()?;
    let files: Vec<RegionFile> = files.iter().filter_map(file_of).collect();
    // Without roads there is nothing the app could promise about the region.
    files
        .iter()
        .find(|file| file.kind == RegionFileKind::Roads)?;
    Some(Region {
        id: id.to_owned(),
        country: country.to_owned(),
        name: clean_name(text("name")?)?,
        made: made.to_owned(),
        files,
        coverage: value.get("coverage").and_then(coverage_of),
        outline: Outline::new(outline?)?,
    })
}

fn coverage_of(value: &Value) -> Option<RegionCoverage> {
    let count = |key: &str| u32::try_from(value.get(key)?.as_u64()?).ok();
    let share = |key: &str| u8::try_from(count(key)?).ok().filter(|share| *share <= 100);
    Some(RegionCoverage {
        limits: share("limits")?,
        lanes: share("lanes")?,
        lit: share("lit")?,
        surface: share("surface")?,
        width: share("width")?,
        cameras: count("cameras")?,
        signals: count("signals")?,
        tolls: count("tolls")?,
    })
}

/// A ring as `GeoJSON` writes one: longitude first, the first corner again at the end.
fn ring_of(ring: &Value) -> Option<Vec<LatLng>> {
    let mut corners: Vec<LatLng> = ring
        .as_array()?
        .iter()
        .map(|corner| LatLng::new(corner.get(1)?.as_f64()?, corner.get(0)?.as_f64()?).ok())
        .collect::<Option<_>>()?;
    if corners.len() > 1 && corners.first() == corners.last() {
        corners.pop();
    }
    Some(corners)
}

fn file_of(value: &Value) -> Option<RegionFile> {
    let kind = match value.get("kind")?.as_str()? {
        "roads" => RegionFileKind::Roads,
        "map" => RegionFileKind::Map,
        "places" => RegionFileKind::Places,
        // A newer list may have kinds this app has no use for.
        _ => return None,
    };
    let size = |key: &str| {
        let bytes = value.get(key)?.as_u64()?;
        (1..=MAX_FILE_BYTES).contains(&bytes).then_some(bytes)
    };
    let path = value.get("path")?.as_str()?;
    let sha256 = value.get("sha256")?.as_str()?;
    let is_hash = sha256.len() == SHA256_CHARS
        && sha256
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b));
    (is_plain(path, MAX_PATH_CHARS) && !path.contains("..") && !path.starts_with('/') && is_hash)
        .then_some(RegionFile {
            kind,
            path: path.to_owned(),
            bytes: size("bytes")?,
            unpacked: size("unpacked")?,
            sha256: sha256.to_owned(),
        })
}

/// Text that can stand in a path or an address as it is.
fn is_plain(text: &str, longest: usize) -> bool {
    (1..=longest).contains(&text.len())
        && text
            .bytes()
            .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b"-._/".contains(&b))
}

fn is_date(text: &str) -> bool {
    text.len() == DATE_CHARS
        && text.bytes().enumerate().all(|(at, b)| match at {
            4 | 7 => b == b'-',
            _ => b.is_ascii_digit(),
        })
}

/// The question that comes before [`best_order`]: how long the drive is between every two of
/// the places of a route request. `None` when it has no stops to put in order.
#[must_use]
pub fn matrix_request(request: &str) -> Option<String> {
    let mut request: Value = serde_json::from_str(request).ok()?;
    let body = request.as_object_mut()?;
    let locations = body.remove("locations")?;
    let count = locations.as_array()?.len();
    if !(4..=MAX_STOPS + 2).contains(&count) {
        return None;
    }
    for unknown in ["alternates", "directions_type"] {
        body.remove(unknown);
    }
    body.insert("sources".to_owned(), locations.clone());
    body.insert("targets".to_owned(), locations);
    Some(request.to_string())
}

/// A route request with its stops in the order that makes the shortest drive.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OrderedRequest {
    pub request: String,
    /// The stops, each as the place it had in the request before.
    pub order: Vec<usize>,
}

/// Puts the stops of a route request in the order that takes the least time, the start and the
/// destination staying where they are. `matrix` is the answer to [`matrix_request`].
#[must_use]
pub fn best_order(request: &str, matrix: &[u8]) -> Option<OrderedRequest> {
    let mut body: Value = serde_json::from_str(request).ok()?;
    let places = body.get("locations")?.as_array()?.clone();
    // The table of times grows with the square of the places.
    if !(3..=MAX_STOPS + 2).contains(&places.len()) {
        return None;
    }
    let times = times_of(matrix, places.len())?;
    let order = shortest_through(&times)?;
    let mut through = vec![places.first()?.clone()];
    for &stop in &order {
        through.push(places.get(stop + 1)?.clone());
    }
    through.push(places.last()?.clone());
    *body.get_mut("locations")? = Value::Array(through);
    Some(OrderedRequest {
        request: body.to_string(),
        order,
    })
}

/// The seconds between every two places, by row and column. A pair with no way has none.
fn times_of(matrix: &[u8], places: usize) -> Option<Vec<Vec<Option<f64>>>> {
    let answer: Value = serde_json::from_slice(matrix).ok()?;
    let rows = answer.get("sources_to_targets")?.as_array()?;
    let mut times = vec![vec![None; places]; places];
    for cell in rows.iter().filter_map(Value::as_array).flatten() {
        let at = |key: &str| usize::try_from(cell.get(key)?.as_u64()?).ok();
        let (Some(from), Some(to)) = (at("from_index"), at("to_index")) else {
            continue;
        };
        *times.get_mut(from)?.get_mut(to)? = cell.get("time").and_then(Value::as_f64);
    }
    Some(times)
}

/// The order of the places between the first and the last that takes the least time. Every order
/// is worth trying: the best way to each set of stops is found once and built upon, which for
/// eight stops is a few thousand sums.
fn shortest_through(times: &[Vec<Option<f64>>]) -> Option<Vec<usize>> {
    let stops = times
        .len()
        .checked_sub(2)
        .filter(|&n| (1..=MAX_STOPS).contains(&n))?;
    let time = |from: usize, to: usize| times.get(from)?.get(to).copied().flatten();
    // For each set of stops, as bits, and the last of them: the time so far and the stop before.
    let mut best: Vec<Vec<Option<(f64, usize)>>> = vec![vec![None; stops]; 1 << stops];
    for last in 0..stops {
        *best.get_mut(1 << last)?.get_mut(last)? = time(0, last + 1).map(|t| (t, last));
    }
    for set in 1..1_usize << stops {
        for last in (0..stops).filter(|last| set & (1 << last) != 0) {
            let Some((so_far, _)) = best.get(set)?.get(last).copied().flatten() else {
                continue;
            };
            for next in (0..stops).filter(|next| set & (1 << next) == 0) {
                let Some(leg) = time(last + 1, next + 1) else {
                    continue;
                };
                let slot = best.get_mut(set | (1 << next))?.get_mut(next)?;
                if slot.is_none_or(|(known, _)| so_far + leg < known) {
                    *slot = Some((so_far + leg, last));
                }
            }
        }
    }
    let all = (1 << stops) - 1;
    let (mut last, _) = (0..stops)
        .filter_map(|last| {
            let (so_far, _) = best.get(all)?.get(last).copied().flatten()?;
            Some((last, so_far + time(last + 1, stops + 1)?))
        })
        .min_by(|a, b| a.1.total_cmp(&b.1))?;
    let mut order = Vec::with_capacity(stops);
    let mut set = all;
    while set != 0 {
        order.push(last);
        let (_, before) = best.get(set)?.get(last).copied().flatten()?;
        set &= !(1 << last);
        last = before;
    }
    order.reverse();
    Some(order)
}

#[cfg(test)]
mod tests {
    use proptest::strategy::Strategy;

    use super::*;

    const HASH: &str = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    fn list(region: &str) -> Vec<u8> {
        format!(r#"{{"format":1,"regions":[{region}]}}"#).into_bytes()
    }

    /// A square of two degrees with a hole of a tenth in its middle, and an island beside it.
    fn region() -> String {
        format!(
            r#"{{"id":"aa-one","country":"AA","name":" One ","made":"2026-12-01",
            "outline":[[[0,0],[2,0],[2,2],[0,2],[0,0]],[[0.95,0.95],[1.05,0.95],[1.05,1.05],[0.95,1.05]],
            [[5,0],[6,0],[6,1]]],
            "files":[{{"kind":"roads","path":"v1/aa-one-roads.tar.gz","bytes":10,"unpacked":20,"sha256":"{HASH}"}},
            {{"kind":"smells","path":"x","bytes":1,"unpacked":1,"sha256":"{HASH}"}}]}}"#
        )
    }

    fn one() -> Region {
        read_regions(&list(&region())).unwrap().remove(0)
    }

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn a_region_is_read_and_kinds_not_known_are_left_out() {
        let region = one();
        assert_eq!(
            (region.id.as_str(), region.name.as_str()),
            ("aa-one", "One")
        );
        assert_eq!(region.files.len(), 1);
        assert_eq!(region.files[0].kind, RegionFileKind::Roads);
    }

    #[test]
    fn an_island_is_inside_and_a_hole_is_not() {
        let region = one();
        assert!(region.holds(at(0.5, 0.5)));
        assert!(region.holds(at(0.2, 5.8)));
        assert!(!region.holds(at(1.0, 1.0)));
        assert!(!region.holds(at(0.5, 3.0)));
        assert!(!region.holds(at(2.5, 0.5)));
    }

    #[test]
    fn a_request_is_answered_only_with_every_place_inside() {
        let region = one();
        assert!(region.answers(r#"{"locations":[{"lat":0.1,"lon":0.1},{"lat":1.9,"lon":1.9}]}"#));
        assert!(region.answers(r#"{"shape":[{"lat":0.1,"lon":0.1}]}"#));
        for not_here in [
            r#"{"locations":[{"lat":0.1,"lon":0.1},{"lat":3.0,"lon":1.9}]}"#,
            r#"{"locations":[]}"#,
            r#"{"locations":[{"lat":0.1}]}"#,
            "{}",
            "not json",
        ] {
            assert!(!region.answers(not_here), "{not_here}");
        }
    }

    #[test]
    fn a_tile_over_the_edge_is_not_inside() {
        let region = one();
        // At zoom 10 a tile is about a third of a degree: 512 starts at the meridian.
        assert!(region.holds_tile(10, 513, 510));
        assert!(!region.holds_tile(10, 511, 510));
        assert!(!region.holds_tile(0, 0, 0));
    }

    #[test]
    fn a_view_near_the_edge_needs_a_tile_that_is_not_inside() {
        let region = one();
        let view = |south, west, north, east| Area::new(south, west, north, east).unwrap();
        assert!(region.holds_view(&view(0.40, 0.40, 0.44, 0.42)));
        // Its middle is inside and its west side is not.
        assert!(!region.holds_view(&view(0.40, -0.01, 0.44, 0.03)));
        // All of it is inside, and the tile under it reaches past the edge.
        assert!(!region.holds_view(&view(0.10, 1.50, 0.50, 1.99)));
        assert!(!region.holds_view(&view(-60.0, -170.0, 60.0, 170.0)));
    }

    #[test]
    fn a_region_that_could_lead_the_app_astray_is_left_out() {
        for (good, bad) in [
            ("aa-one\",\"country", "../one\",\"country"),
            ("\"AA\"", "\"aa\""),
            ("v1/aa-one-roads.tar.gz", "../../etc/passwd"),
            ("v1/aa-one-roads.tar.gz", "/v1/roads"),
            ("v1/aa-one-roads.tar.gz", "https://elsewhere.invalid/x"),
            ("\"bytes\":10", "\"bytes\":0"),
            ("\"unpacked\":20", "\"unpacked\":99999999999999"),
            ("2026-12-01", "yesterday"),
            ("[[5,0],[6,0],[6,1]]", "[[5,0],[6,0]]"),
            ("[[5,0],[6,0],[6,1]]", "[[5,0],[6,0],[600,1]]"),
            (HASH, "abc"),
        ] {
            let changed = region().replacen(good, bad, 1);
            assert_ne!(changed, region(), "{good}");
            assert!(read_regions(&list(&changed)).unwrap().is_empty(), "{bad}");
        }
    }

    #[test]
    fn a_file_of_another_kind_is_refused() {
        assert!(matches!(read_regions(b"["), Err(RegionsError::Json(_))));
        assert!(matches!(read_regions(b"{}"), Err(RegionsError::NotRegions)));
        assert!(matches!(
            read_regions(br#"{"format":2}"#),
            Err(RegionsError::Version(2))
        ));
        let large = vec![b' '; MAX_BYTES + 1];
        assert!(matches!(
            read_regions(&large),
            Err(RegionsError::TooLarge { .. })
        ));
    }

    /// Four places on a line, asked for out of order: the first, the third, the second, the last.
    const PLACES: &str = r#"{"locations":[{"lat":0,"lon":0},{"lat":0,"lon":2},{"lat":0,"lon":1},{"lat":0,"lon":3}],"costing":"auto","alternates":2}"#;

    fn matrix(places: &[f64], without: Option<(usize, usize)>) -> Vec<u8> {
        let cell = |from: usize, to: usize| {
            let time = (without != Some((from, to))).then(|| (places[from] - places[to]).abs());
            serde_json::json!({"from_index": from, "to_index": to, "time": time})
        };
        let rows: Vec<Vec<Value>> = (0..places.len())
            .map(|from| (0..places.len()).map(|to| cell(from, to)).collect())
            .collect();
        serde_json::json!({ "sources_to_targets": rows })
            .to_string()
            .into_bytes()
    }

    #[test]
    fn the_question_of_times_names_every_place_on_both_sides() {
        let asked: Value = serde_json::from_str(&matrix_request(PLACES).unwrap()).unwrap();
        assert_eq!(asked["sources"], asked["targets"]);
        assert_eq!(asked["sources"].as_array().unwrap().len(), 4);
        assert_eq!(asked["costing"], "auto");
        assert!(asked.get("locations").is_none() && asked.get("alternates").is_none());
        // One stop has only one order.
        assert_eq!(matrix_request(r#"{"locations":[{},{},{}]}"#), None);
    }

    #[test]
    fn stops_are_put_in_the_order_that_takes_least_time() {
        let ordered = best_order(PLACES, &matrix(&[0.0, 2.0, 1.0, 3.0], None)).unwrap();
        assert_eq!(ordered.order, [1, 0]);
        let request: Value = serde_json::from_str(&ordered.request).unwrap();
        let through: Vec<i64> = request["locations"]
            .as_array()
            .unwrap()
            .iter()
            .map(|place| place["lon"].as_i64().unwrap())
            .collect();
        assert_eq!(through, [0, 1, 2, 3]);
        assert_eq!(request["alternates"], 2);
    }

    #[test]
    fn a_leg_with_no_way_is_gone_around_or_there_is_no_order() {
        // No way from the second place on the line to the third.
        let ordered = best_order(PLACES, &matrix(&[0.0, 2.0, 1.0, 3.0], Some((2, 1)))).unwrap();
        assert_eq!(ordered.order, [0, 1]);
        assert_eq!(best_order(PLACES, br#"{"sources_to_targets":[]}"#), None);
        assert_eq!(best_order(PLACES, b"{}"), None);
    }

    proptest::proptest! {
        /// The answer is never slower than any order tried at random.
        #[test]
        fn no_order_beats_the_one_found(
            seconds in proptest::collection::vec(1.0..1000.0_f64, 49),
            other in proptest::sample::subsequence(vec![1_usize, 2, 3, 4, 5], 5).prop_shuffle(),
        ) {
            let times: Vec<Vec<Option<f64>>> =
                seconds.chunks(7).map(|row| row.iter().copied().map(Some).collect()).collect();
            let total = |order: &[usize]| {
                let through: Vec<usize> =
                    std::iter::once(0).chain(order.iter().copied()).chain([6]).collect();
                through.windows(2).map(|leg| times[leg[0]][leg[1]].unwrap()).sum::<f64>()
            };
            let found: Vec<usize> =
                shortest_through(&times).unwrap().into_iter().map(|stop| stop + 1).collect();
            let mut sorted = found.clone();
            sorted.sort_unstable();
            proptest::prop_assert_eq!(sorted, vec![1, 2, 3, 4, 5]);
            proptest::prop_assert!(total(&found) <= total(&other) + 1e-6);
        }
    }

    #[test]
    fn what_the_map_knows_is_read_and_a_share_over_the_whole_is_not() {
        let read = |limits: u32| {
            coverage_of(&serde_json::json!({
                "km": 4961, "limits": limits, "lanes": 60, "lit": 8, "surface": 83, "width": 0,
                "cameras": 273, "signals": 423, "tolls": 0,
            }))
        };
        let known = read(54).unwrap();
        assert_eq!((known.limits, known.lit, known.cameras), (54, 8, 273));
        assert_eq!(read(101), None);
        assert_eq!(one().coverage, None);
    }
}
