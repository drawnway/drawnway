//! Places a driver may want to stop at: beside the route ahead, or around the destination.
//! The queries are asked of the same map service as what stands beside the road, and only
//! when the driver asks.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline, Projection, SegmentIndex};
use serde_json::Value;

use crate::electric::{Charger, charger_of};
use crate::line_notes::{openable, waypoint_marks};
use crate::provider::query_points;
use crate::xml::{check_size, clean_name};
use crate::{DrawnFile, RouteError};

/// How far from the line a place may be.
const BESIDE_M: f64 = 150.0;
/// How far ahead along the route places are asked for.
const AHEAD_M: f64 = 50_000.0;
/// Once the driver is this far past where a list was asked from, it is asked again.
const ASK_AGAIN_AFTER_M: f64 = 10_000.0;
/// How far from the destination a car park may be.
const PARKING_REACH_M: f64 = 500.0;
/// The most places a list holds.
const MAX_LISTED: usize = 40;
/// The most elements asked for and read. The service sends them in no order of distance, so
/// this is far above the list, for the nearest ones to be among them.
pub(crate) const MAX_ELEMENTS: usize = 1_000;
/// Hits this close along the line to the first one are the same pass of the route.
pub(crate) const SAME_PASS_M: f64 = 500.0;
/// A car park with more spaces than this is a mistake in the map.
const MAX_CAPACITY: u32 = 100_000;

/// Within this much left to drive, the car parks at the destination are offered.
const NEAR_DESTINATION_M: f64 = 1_000.0;
/// How the file of a calculated road route says what it is, so that it is still known after
/// it is kept and opened again. A line the driver drew has no destination to park at.
const ROAD_CREATOR: &str = r#"creator="Drawnway road route""#;
const CREATOR: &str = r#"creator="Drawnway""#;
/// The marker stands in the second line of the file.
const HEAD_BYTES: usize = 256;

/// What a list is of.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NearbyKind {
    Fuel,
    Charging,
    Parking,
    Food,
}

impl NearbyKind {
    /// The Overpass tag filter of the places of this kind.
    const fn filter(self) -> &'static str {
        match self {
            Self::Fuel => "[amenity=fuel]",
            Self::Charging => "[amenity=charging_station]",
            Self::Parking => r#"[amenity=parking][access!~"^(private|no)$"]"#,
            Self::Food => r#"[amenity~"^(restaurant|fast_food|cafe)$"]"#,
        }
    }

    fn holds(self, amenity: &str) -> bool {
        match self {
            Self::Fuel => amenity == "fuel",
            Self::Charging => amenity == "charging_station",
            Self::Parking => amenity == "parking",
            Self::Food => matches!(amenity, "restaurant" | "fast_food" | "cafe"),
        }
    }
}

/// How a car park is built, when the map says it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ParkingKind {
    Surface,
    MultiStorey,
    Underground,
}

/// One place of a list.
#[derive(Debug, Clone, PartialEq)]
pub struct NearbyPlace {
    /// Its name or brand. Absent when the map has neither.
    pub name: Option<String>,
    pub kind: NearbyKind,
    pub position: LatLng,
    /// How far ahead along the route it is, or how far from the destination.
    pub distance: Meters,
    /// How far from the route line it stands, or from the destination.
    pub off: Meters,
    /// Whether parking there is paid.
    pub fee: Option<bool>,
    pub parking: Option<ParkingKind>,
    /// How many cars fit.
    pub capacity: Option<u32>,
    /// Only for a charging station.
    pub charger: Option<Charger>,
}

/// The query for the places of `kind` beside the next stretch of `line`, from `from` along
/// it. Absent when nothing of the route is left.
#[must_use]
pub fn along_query(line: &Polyline, kind: NearbyKind, from: Meters) -> Option<String> {
    let (points, tolerance) = query_points(&stretch(line, from)?);
    let reach = BESIDE_M + tolerance;
    let mut around = String::new();
    for point in points {
        // Writing to a String cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    Some(query(&format!("(around:{reach:.0}{around})"), kind))
}

/// The query for the car parks around `destination`.
#[must_use]
pub fn parking_query(destination: LatLng) -> String {
    let around = format!(
        "(around:{PARKING_REACH_M:.0},{:.5},{:.5})",
        destination.lat(),
        destination.lng()
    );
    query(&around, NearbyKind::Parking)
}

fn query(around: &str, kind: NearbyKind) -> String {
    format!(
        "[out:json][timeout:25];nwr{around}{};out center {MAX_ELEMENTS};",
        kind.filter()
    )
}

/// Reads the answer to [`along_query`]: the places beside the line that are still ahead of
/// `from`, the next one first.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a whole
/// answer of the map service, and the size errors of any file.
pub fn places_along(
    answer: &[u8],
    line: &Polyline,
    kind: NearbyKind,
    from: Meters,
) -> Result<Vec<NearbyPlace>, RouteError> {
    let places = read_places(answer, kind)?;
    let Some(ahead) = stretch(line, from) else {
        return Ok(Vec::new());
    };
    let index = SegmentIndex::build(&ahead);
    let under_way = from.get() > 0.0;
    let found = places.into_iter().filter_map(|mut place| {
        let hits = index.within(&ahead, place.position, Meters::new(BESIDE_M));
        // Under way, what projects on the very start of the stretch is behind the driver.
        let hit = first_pass(
            hits.into_iter()
                .filter(|hit| !under_way || hit.along.get() > 0.0),
        )?;
        place.distance = hit.along;
        place.off = hit.lateral;
        Some(place)
    });
    Ok(shortest(found.collect()))
}

/// Reads the answer to [`parking_query`]: the car parks, the closest to the destination first.
/// The answer of a place search is read too, which knows where they are and little else.
///
/// # Errors
/// As [`places_along`].
pub fn parking_near(answer: &[u8], destination: LatLng) -> Result<Vec<NearbyPlace>, RouteError> {
    let places = match searched_parking(answer)? {
        Some(places) => places,
        None => read_places(answer, NearbyKind::Parking)?,
    };
    let found = places.into_iter().filter_map(|mut place| {
        let away = place.position.distance_to(destination);
        place.distance = away;
        place.off = away;
        (away.get() <= PARKING_REACH_M).then_some(place)
    });
    Ok(shortest(found.collect()))
}

/// Whether a list asked from `asked_from` still serves a driver at `from` on a route of
/// `length`.
#[must_use]
pub fn along_still_covers(asked_from: Meters, from: Meters, length: Meters) -> bool {
    let past = from.get() - asked_from.get();
    past >= 0.0 && (past <= ASK_AGAIN_AFTER_M || asked_from.get() + AHEAD_M >= length.get())
}

/// Whether the destination is close enough to offer where to park there.
#[must_use]
pub fn near_destination(remaining: Meters) -> bool {
    (0.0..=NEAR_DESTINATION_M).contains(&remaining.get())
}

/// The route file of a calculated road route.
#[must_use]
pub fn road_route_gpx(file: &DrawnFile) -> String {
    file.to_gpx().replacen(CREATOR, ROAD_CREATOR, 1)
}

/// The route file that takes the place of `original` with another line: its stops and notes stay
/// marked, and a road route is still known as one. Driven `reversed` it ends where it
/// started, which is no destination. The waypoints of `file` are those of `original`, in
/// the order driven.
///
/// # Errors
/// [`RouteError::TooLarge`] when it could not be opened again.
pub fn rewritten_gpx(
    file: &DrawnFile,
    original: &[u8],
    reversed: bool,
) -> Result<String, RouteError> {
    let mut marks = waypoint_marks(original);
    if reversed {
        marks.reverse();
    }
    let gpx = file.to_gpx_marked(&marks);
    openable(if !reversed && is_road_route(original) {
        gpx.replacen(CREATOR, ROAD_CREATOR, 1)
    } else {
        gpx
    })
}

/// A route file somebody brings in, as the drawn line it is to the person, whoever calculated it:
/// only a route the app calculated itself may be calculated again. Absent when nothing changes.
#[must_use]
pub fn without_road_mark(bytes: &[u8]) -> Option<Vec<u8>> {
    let mark = ROAD_CREATOR.as_bytes();
    let head = bytes.get(..HEAD_BYTES).unwrap_or(bytes);
    let at = head.windows(mark.len()).position(|part| part == mark)?;
    let (before, rest) = bytes.split_at_checked(at)?;
    let after = rest.get(mark.len()..)?;
    Some([before, CREATOR.as_bytes(), after].concat())
}

/// Whether a route file was written by [`road_route_gpx`].
#[must_use]
pub fn is_road_route(bytes: &[u8]) -> bool {
    let head = bytes.get(..HEAD_BYTES).unwrap_or(bytes);
    String::from_utf8_lossy(head).contains(ROAD_CREATOR)
}

/// The part of the route a list is about.
fn stretch(line: &Polyline, from: Meters) -> Option<Polyline> {
    let from = if from.get().is_finite() {
        from.get().max(0.0)
    } else {
        0.0
    };
    line.slice(Meters::new(from), Meters::new(from + AHEAD_M))
        .ok()
}

/// Where the route first passes a place: a route that comes back would otherwise say the
/// later, farther time. `hits` are in route order.
fn first_pass(hits: impl Iterator<Item = Projection>) -> Option<Projection> {
    let mut hits = hits.peekable();
    let start = hits.peek()?.along.get();
    hits.take_while(|hit| hit.along.get() - start <= SAME_PASS_M)
        .min_by(|a, b| a.lateral.get().total_cmp(&b.lateral.get()))
}

fn shortest(mut places: Vec<NearbyPlace>) -> Vec<NearbyPlace> {
    places.sort_by(|a, b| a.distance.get().total_cmp(&b.distance.get()));
    places.truncate(MAX_LISTED);
    places
}

/// The car parks in the answer of a place search. Absent when it is the answer of a map service.
fn searched_parking(answer: &[u8]) -> Result<Option<Vec<NearbyPlace>>, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    let features = answer.get("features").and_then(Value::as_array);
    Ok(features.map(|features| {
        features
            .iter()
            .take(MAX_ELEMENTS)
            .filter_map(read_searched)
            .collect()
    }))
}

fn read_searched(feature: &Value) -> Option<NearbyPlace> {
    let text = |key: &str| feature.get("properties")?.get(key)?.as_str();
    if text("osm_key")? != "amenity" || !NearbyKind::Parking.holds(text("osm_value")?) {
        return None;
    }
    let at = feature.get("geometry")?.get("coordinates")?;
    Some(NearbyPlace {
        name: text("name").and_then(clean_name),
        kind: NearbyKind::Parking,
        position: LatLng::new(at.get(1)?.as_f64()?, at.get(0)?.as_f64()?).ok()?,
        distance: Meters::ZERO,
        off: Meters::ZERO,
        fee: None,
        parking: None,
        capacity: None,
        charger: None,
    })
}

fn read_places(answer: &[u8], kind: NearbyKind) -> Result<Vec<NearbyPlace>, RouteError> {
    Ok(read_elements(answer, kind, MAX_ELEMENTS)?.0)
}

/// Reads the places of an answer, no more than the `most` that were asked for.
pub(crate) fn read_elements(
    answer: &[u8],
    kind: NearbyKind,
    most: usize,
) -> Result<(Vec<NearbyPlace>, usize), RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    // The service says in a remark that it gave up part way. Such a list is not kept.
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    let elements = answer
        .get("elements")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let places = elements
        .iter()
        .take(most)
        .filter_map(|element| read_place(element, kind))
        .collect();
    Ok((places, elements.len()))
}

fn read_place(element: &Value, kind: NearbyKind) -> Option<NearbyPlace> {
    let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
    if !kind.holds(tag("amenity")?) {
        return None;
    }
    if kind == NearbyKind::Parking && matches!(tag("access"), Some("private" | "no")) {
        return None;
    }
    // A node has its position, a way or a relation has the middle of its outline.
    let at = element.get("center").unwrap_or(element);
    let lat = at.get("lat")?.as_f64()?;
    let lng = at.get("lon")?.as_f64()?;
    Some(NearbyPlace {
        name: tag("name")
            .and_then(clean_name)
            .or_else(|| tag("brand").and_then(clean_name)),
        kind,
        position: LatLng::new(lat, lng).ok()?,
        distance: Meters::ZERO,
        off: Meters::ZERO,
        fee: match tag("fee") {
            Some("yes") => Some(true),
            Some("no") => Some(false),
            _ => None,
        },
        parking: match tag("parking") {
            Some("surface") => Some(ParkingKind::Surface),
            Some("multi-storey") => Some(ParkingKind::MultiStorey),
            Some("underground") => Some(ParkingKind::Underground),
            _ => None,
        },
        capacity: tag("capacity")
            .and_then(|text| text.trim().parse().ok())
            .filter(|cars| (1..=MAX_CAPACITY).contains(cars)),
        charger: (kind == NearbyKind::Charging)
            .then(|| element.get("tags").map(charger_of))
            .flatten(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::route_stops;

    /// 2 km east along the equator.
    fn road() -> Polyline {
        Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 0.018).unwrap(),
        ])
        .unwrap()
    }

    fn answer(elements: &[String]) -> Vec<u8> {
        format!(r#"{{"elements":[{}]}}"#, elements.join(",")).into_bytes()
    }

    fn node(lat: f64, lng: f64, tags: &str) -> String {
        format!(r#"{{"type":"node","lat":{lat},"lon":{lng},"tags":{{{tags}}}}}"#)
    }

    #[test]
    fn the_query_names_the_kind_and_the_line_ahead() {
        let text = along_query(&road(), NearbyKind::Fuel, Meters::ZERO).unwrap();
        assert_eq!(
            text,
            "[out:json][timeout:25];nwr(around:160,0.00000,0.00000,0.00000,0.01800)\
             [amenity=fuel];out center 1000;"
        );
        let parking = along_query(&road(), NearbyKind::Parking, Meters::ZERO).unwrap();
        assert!(parking.contains(r#"[amenity=parking][access!~"^(private|no)$"]"#));
        let food = along_query(&road(), NearbyKind::Food, Meters::new(1_000.0)).unwrap();
        assert!(food.contains("restaurant|fast_food|cafe"));
        // Asked from a kilometer on, the line starts there.
        assert!(food.contains(",0.00000,0.00899,0.00000,0.01800)"), "{food}");
        assert_eq!(
            along_query(&road(), NearbyKind::Fuel, Meters::new(9_000.0)),
            None
        );
        assert!(
            parking_query(LatLng::new(48.858_37, 2.294_48).unwrap())
                .contains("(around:500,48.85837,2.29448)[amenity=parking]")
        );
    }

    #[test]
    fn places_ahead_are_read_in_the_order_they_come() {
        let answer = answer(&[
            node(0.000_5, 0.012, r#""amenity":"fuel","name":" Second ""#),
            node(-0.000_2, 0.004, r#""amenity":"fuel","brand":"First""#),
            r#"{"type":"way","center":{"lat":0.0,"lon":0.016},"tags":{"amenity":"fuel"}}"#
                .to_owned(),
            node(0.005, 0.01, r#""amenity":"fuel","name":"Far off""#),
            node(0.0, 0.01, r#""amenity":"cafe","name":"Not fuel""#),
            node(95.0, 0.01, r#""amenity":"fuel""#),
        ]);
        let all = places_along(&answer, &road(), NearbyKind::Fuel, Meters::ZERO).unwrap();
        let names: Vec<_> = all.iter().map(|place| place.name.as_deref()).collect();
        assert_eq!(names, [Some("First"), Some("Second"), None]);
        assert!((all[0].distance.get() - 445.0).abs() < 2.0);
        assert!((all[0].off.get() - 22.0).abs() < 1.0);

        // A kilometer on, the first one is behind and the others are that much closer.
        let later = places_along(&answer, &road(), NearbyKind::Fuel, Meters::new(1_000.0)).unwrap();
        assert_eq!(later.len(), 2);
        assert!((later[0].distance.get() - 334.0).abs() < 3.0);
    }

    #[test]
    fn a_route_that_comes_back_says_the_first_time_it_passes() {
        let there_and_back = Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 0.018).unwrap(),
            LatLng::new(0.000_1, 0.0).unwrap(),
        ])
        .unwrap();
        let answer = answer(&[node(0.000_2, 0.004, r#""amenity":"fuel""#)]);
        let found = places_along(&answer, &there_and_back, NearbyKind::Fuel, Meters::ZERO).unwrap();
        assert!(found[0].distance.get() < 500.0, "{found:?}");
    }

    #[test]
    fn car_parks_leave_out_the_private_and_say_what_is_tagged() {
        let here = LatLng::new(0.0, 0.0).unwrap();
        let answer = answer(&[
            node(
                0.002,
                0.0,
                r#""amenity":"parking","fee":"no","parking":"surface""#,
            ),
            node(
                0.001,
                0.0,
                r#""amenity":"parking","fee":"yes","parking":"multi-storey","capacity":"120""#,
            ),
            node(0.001, 0.0, r#""amenity":"parking","access":"private""#),
            node(0.001, 0.0, r#""amenity":"parking","access":"no""#),
            node(
                0.003,
                0.0,
                r#""amenity":"parking","fee":"interval","parking":"lane","capacity":"many""#,
            ),
            node(0.01, 0.0, r#""amenity":"parking""#),
        ]);
        let found = parking_near(&answer, here).unwrap();
        assert_eq!(found.len(), 3);
        assert_eq!(found[0].fee, Some(true));
        assert_eq!(found[0].parking, Some(ParkingKind::MultiStorey));
        assert_eq!(found[0].capacity, Some(120));
        assert_eq!(found[1].fee, Some(false));
        assert_eq!(
            (found[2].fee, found[2].parking, found[2].capacity),
            (None, None, None)
        );
    }

    #[test]
    fn car_parks_are_read_from_the_answer_of_a_place_search_too() {
        let here = LatLng::new(0.0, 0.0).unwrap();
        let feature = |lat: f64, kind: &str, name: &str| {
            format!(
                r#"{{"geometry":{{"type":"Point","coordinates":[0.0,{lat}]}},"properties":{{"osm_key":"amenity","osm_value":"{kind}"{name}}}}}"#
            )
        };
        let answer = format!(
            r#"{{"type":"FeatureCollection","features":[{},{},{},{},{{}}]}}"#,
            feature(0.002, "parking", ""),
            feature(0.001, "parking", r#","name":"Museum Garage""#),
            feature(0.001, "cafe", ""),
            feature(0.01, "parking", ""),
        );
        let found = parking_near(answer.as_bytes(), here).unwrap();
        let names: Vec<_> = found.iter().map(|place| place.name.as_deref()).collect();
        assert_eq!(names, [Some("Museum Garage"), None]);
        assert!((found[0].distance.get() - 111.0).abs() < 1.0);
        assert_eq!(found[0].fee, None);

        let none = parking_near(br#"{"features":[]}"#, here).unwrap();
        assert_eq!(none, []);
    }

    #[test]
    fn a_long_answer_keeps_the_closest_and_a_wrong_or_partial_one_is_refused() {
        let here = LatLng::new(0.0, 0.0).unwrap();
        let many: Vec<String> = (0..60)
            .rev()
            .map(|step| node(f64::from(step) * 0.000_05, 0.0, r#""amenity":"parking""#))
            .collect();
        let found = parking_near(&answer(&many), here).unwrap();
        assert_eq!(found.len(), MAX_LISTED);
        assert!(found[0].distance.get() < 1.0);
        assert!(matches!(
            parking_near(b"{}", here),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            parking_near(b"<html>", here),
            Err(RouteError::Json(_))
        ));
        assert!(matches!(
            parking_near(br#"{"elements":[],"remark":"timed out"}"#, here),
            Err(RouteError::UnknownFormat)
        ));
    }

    #[test]
    fn a_list_serves_until_the_driver_is_well_past_where_it_was_asked() {
        let m = Meters::new;
        assert!(along_still_covers(m(0.0), m(9_000.0), m(200_000.0)));
        assert!(!along_still_covers(m(0.0), m(11_000.0), m(200_000.0)));
        // It reached the end of the route, so nothing new can come of asking again.
        assert!(along_still_covers(m(0.0), m(30_000.0), m(40_000.0)));
        assert!(!along_still_covers(m(5_000.0), m(0.0), m(40_000.0)));
    }

    #[test]
    fn a_road_route_is_still_known_as_one_once_written() {
        let file = DrawnFile {
            lines: vec![crate::DrawnLine {
                name: Some("Louvre".to_owned()),
                line: road(),
            }],
            waypoints: Vec::new(),
        };
        let written = road_route_gpx(&file);
        assert!(is_road_route(written.as_bytes()));
        assert!(!is_road_route(file.to_gpx().as_bytes()));
        assert!(!is_road_route(b""));
        assert_eq!(
            DrawnFile::from_gpx(written.as_bytes()).unwrap().lines.len(),
            1
        );
    }

    #[test]
    fn the_destination_is_near_within_a_kilometer() {
        assert!(near_destination(Meters::new(1_000.0)));
        assert!(near_destination(Meters::ZERO));
        assert!(!near_destination(Meters::new(1_001.0)));
    }

    #[test]
    fn a_route_turned_around_keeps_the_same_stops_when_the_file_marks_too_many() {
        let marked = (0..=crate::MAX_STOPS)
            .map(|at| format!(r#"<wpt lat="-23.55" lon="-46.6{at}"><type>dw-stop</type></wpt>"#))
            .collect::<Vec<_>>()
            .concat();
        let original = format!(
            r#"<gpx version="1.1">{marked}<trk><trkseg><trkpt lat="-23.55" lon="-46.60"/><trkpt lat="-23.55" lon="-46.69"/></trkseg></trk></gpx>"#
        );
        let mut before = route_stops(original.as_bytes());
        let mut file = DrawnFile::from_gpx(original.as_bytes()).unwrap();
        file.waypoints.reverse();

        let turned = rewritten_gpx(&file, original.as_bytes(), true).unwrap();

        before.reverse();
        assert_eq!(route_stops(turned.as_bytes()), before);
    }

    #[test]
    fn a_place_that_shares_the_spot_of_a_stop_is_not_written_as_a_stop() {
        let original = br#"<gpx version="1.1">
<wpt lat="-23.5503" lon="-46.6339"><name>Bakery</name><type>dw-stop</type></wpt>
<wpt lat="-23.5503" lon="-46.6339"><name>Cathedral</name></wpt>
<trk><trkseg><trkpt lat="-23.5503" lon="-46.6345"/><trkpt lat="-23.5503" lon="-46.6330"/></trkseg></trk></gpx>"#;
        let mut file = DrawnFile::from_gpx(original).unwrap();

        let written = rewritten_gpx(&file, original, false).unwrap();

        assert_eq!(route_stops(written.as_bytes()).len(), 1);
        assert!(written.contains("<name>Bakery</name><type>dw-stop</type>"));

        file.waypoints.reverse();
        let turned = rewritten_gpx(&file, original, true).unwrap();

        assert_eq!(route_stops(turned.as_bytes()).len(), 1);
        assert!(turned.contains("<name>Bakery</name><type>dw-stop</type>"));
    }

    #[test]
    fn a_calculated_route_brought_in_is_a_drawn_line() {
        let line = Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 0.01).unwrap(),
        ])
        .unwrap();
        let file = DrawnFile {
            lines: vec![crate::DrawnLine { name: None, line }],
            waypoints: Vec::new(),
        };
        let calculated = road_route_gpx(&file);
        let brought = without_road_mark(calculated.as_bytes()).unwrap();
        assert_eq!(brought, file.to_gpx().into_bytes());
        assert_eq!(without_road_mark(&brought), None);
    }
}
