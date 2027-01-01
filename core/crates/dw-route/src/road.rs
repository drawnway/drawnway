//! Road routes a service calculated: the choices it offers, the stops on the way, and the
//! route file that keeps them.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Nearby, Polyline, Seconds, SegmentIndex};
use roxmltree::Node;
use serde_json::Value;

use crate::avoid_street::{NamedStretch, distances, stretches_of_leg};
use crate::curves::curviest_first;
use crate::end_street::{end_street, with_end_street};
use crate::gpx::write_name;
use crate::lanes::{lanes_of_trip, with_lane_places};
use crate::provider::{decode_shape, line_of_trip};
use crate::reasons::telling_roads;
use crate::request::{RouteOptions, RouteStyle};
use crate::wide::straight_share;
use crate::xml::{self, check_size, clean_name, elements};
use crate::{Maneuver, ManeuverKind, NamedPoint, RouteError, road_route_gpx};

/// The most routes one answer is read for: the one the service prefers and two others.
pub const MAX_ROAD_CHOICES: usize = 3;

/// The most stops between the start and the destination of a road route.
pub const MAX_STOPS: usize = 8;

/// The most named points of a file taken for stops. A file with more of them on its line is
/// one a planner wrote a note per turn into.
pub const MAX_FILE_STOPS: usize = 20;
/// The named points of a file looked at for stops.
const MAX_WAYPOINTS_READ: usize = 500;
/// Up to this many named points are each measured against the whole line.
const MEASURED_WITHOUT_INDEX: usize = 8;

/// The most roads of one route compared by their length.
const MAX_ROADS_NAMED: usize = 500;

/// The most roads a route is told apart by.
const MAX_MAIN_ROADS: usize = 12;

/// Marks a waypoint of a route file as a stop to announce.
pub(crate) const STOP_TYPE: &str = "dw-stop";

/// How near a point of the line a stop is taken to be. A stop is where two legs meet, so it
/// is a point of the line, moved only by what writing it to a file rounds off.
const STOP_ON_LINE_M: f64 = 2.0;

/// How far from the line a named point of a file may be and still be a stop on it. A point
/// set by hand on a map lands on the kerb or the building, not on the middle of the road.
const WAYPOINT_ON_LINE_M: f64 = 30.0;

/// One way to drive to the destination.
#[derive(Debug, Clone, PartialEq)]
pub struct RoadChoice {
    /// The route file to keep and follow.
    pub gpx: String,
    pub line: Polyline,
    /// The driving time the service estimates. Zero when it gave none.
    pub time: Seconds,
    pub has_toll: bool,
    pub has_highway: bool,
    pub has_ferry: bool,
    /// How many times the driver turns, leaves the road or keeps to a side. A road that only
    /// joins another is not counted.
    pub turns: u32,
    /// The road to tell it by from the others offered. `None` when the answer names none.
    pub via: Option<String>,
    /// The roads it runs along, in order. Empty when the answer was not asked to name them.
    pub roads: Vec<NamedStretch>,
    /// The names of the roads it runs longest on, the longest first, to name it by among others.
    pub main_roads: Vec<String>,
    /// How much of it runs straight on, from 0 to 1. `None` for one too short to tell.
    pub straight: Option<f64>,
    /// How much of it runs along bends. Measured only for who asked for a curvy route.
    pub bends: Option<Meters>,
}

/// Reads the answer of a route request: the route preferred first, then the others, each
/// written as a route file named `name`. `stop_names` are the names of the stops asked for,
/// in order. An extra route that cannot be read is left out, the preferred one is not.
///
/// The service only leans away from a ferry or a toll. When one of the routes stays off what
/// the `options` avoid, those that do not are left out.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a
/// route answer, [`RouteError::BadPoint`] for a shape that cannot be read,
/// [`RouteError::NoLine`] when the route has no length, and the size errors of any file.
pub fn road_choices(
    bytes: &[u8],
    name: Option<&str>,
    stop_names: &[Option<String>],
    options: RouteOptions,
) -> Result<Vec<RoadChoice>, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let trip = answer.get("trip").ok_or(RouteError::UnknownFormat)?;
    let first = choice(trip, name, stop_names)?;
    let others = answer
        .get("alternates")
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .unwrap_or_default();
    let others = others
        .iter()
        .filter_map(|other| {
            let trip = other.get("trip")?;
            Some((choice(trip, name, stop_names).ok()?, trip))
        })
        .take(MAX_ROAD_CHOICES - 1);
    let mut choices: Vec<(RoadChoice, &Value)> =
        std::iter::once((first, trip)).chain(others).collect();
    keep_off(&mut choices, options.avoid_ferries, |choice| {
        choice.has_ferry
    });
    keep_off(&mut choices, options.avoid_tolls, |choice| choice.has_toll);
    // Told apart from those offered, not from one left out.
    let roads: Vec<Vec<String>> = choices
        .iter()
        .map(|(_, trip)| roads_by_length(trip))
        .collect();
    let mut choices: Vec<RoadChoice> = choices
        .into_iter()
        .zip(telling_roads(&roads))
        .zip(&roads)
        .map(|(((choice, _), via), roads)| RoadChoice {
            main_roads: main_roads(roads, via.as_ref()),
            via,
            ..choice
        })
        .collect();
    if let RouteStyle::Curvy(curves) = options.style {
        curviest_first(&mut choices, curves);
    }
    Ok(choices)
}

/// Leaves out the choices that take what is `avoided`, unless all of them do.
fn keep_off(
    choices: &mut Vec<(RoadChoice, &Value)>,
    avoided: bool,
    takes: impl Fn(&RoadChoice) -> bool,
) {
    if avoided && !choices.iter().all(|(choice, _)| takes(choice)) {
        choices.retain(|(choice, _)| !takes(choice));
    }
}

/// The names of the roads a route runs along, the one it runs longest on first.
fn roads_by_length(trip: &Value) -> Vec<String> {
    let mut roads: Vec<(String, f64)> = Vec::new();
    for maneuver in maneuvers(trip) {
        let name = maneuver
            .pointer("/street_names/0")
            .and_then(Value::as_str)
            .and_then(clean_name);
        let length = maneuver.get("length").and_then(Value::as_f64);
        let (Some(name), Some(length)) = (name, length.filter(|length| length.is_finite())) else {
            continue;
        };
        let room = roads.len() < MAX_ROADS_NAMED;
        match roads.iter_mut().find(|(known, _)| *known == name) {
            Some((_, total)) => *total += length,
            // An answer that names more roads than a drive has is not worth sorting.
            None if room => roads.push((name, length)),
            None => {}
        }
    }
    roads.sort_by(|a, b| b.1.total_cmp(&a.1));
    roads.into_iter().map(|(name, _)| name).collect()
}

/// Whether the driver has to turn or leave the road there. Setting out, arriving, going on and a
/// street that only changes its name are steps of the answer too.
fn is_turn(step: &Value) -> bool {
    // Turns, U turns, ramps and exits to a side, keeping to a side, and entering a roundabout.
    matches!(
        step.get("type").and_then(Value::as_u64),
        Some(9..=16 | 18..=21 | 23 | 24 | 26)
    )
}

fn maneuvers(trip: &Value) -> impl Iterator<Item = &Value> {
    let legs = trip.get("legs").and_then(Value::as_array);
    legs.into_iter()
        .flatten()
        .filter_map(|leg| leg.get("maneuvers").and_then(Value::as_array))
        .flatten()
}

fn choice(
    trip: &Value,
    name: Option<&str>,
    stop_names: &[Option<String>],
) -> Result<RoadChoice, RouteError> {
    let (file, mut leg_ends) = line_of_trip(trip, name)?;
    // The last leg ends at the destination, which the route file ends at anyway.
    leg_ends.pop();
    let stops: Vec<NamedPoint> = leg_ends
        .into_iter()
        .take(MAX_STOPS)
        .enumerate()
        .map(|(index, position)| NamedPoint {
            name: stop_names
                .get(index)
                .and_then(Option::as_deref)
                .and_then(clean_name),
            position,
        })
        .collect();
    let gpx = with_stop_points(road_route_gpx(&file), &stops);
    let gpx = with_lane_places(gpx, &lanes_of_trip(trip));
    let gpx = with_end_street(gpx, end_street(trip).as_deref());
    let line = file
        .lines
        .into_iter()
        .next()
        .ok_or(RouteError::NoLine)?
        .line;
    let summary = trip.get("summary");
    let flag = |key| {
        summary
            .and_then(|summary| summary.get(key))
            .and_then(Value::as_bool)
            .unwrap_or(false)
    };
    let time = summary
        .and_then(|summary| summary.get("time"))
        .and_then(Value::as_f64)
        .filter(|time| time.is_finite() && *time > 0.0)
        .unwrap_or(0.0);
    Ok(RoadChoice {
        gpx,
        straight: straight_share(&line),
        main_roads: Vec::new(),
        line,
        time: Seconds::new(time),
        has_toll: flag("has_toll"),
        has_highway: flag("has_highway"),
        has_ferry: flag("has_ferry"),
        turns: u32::try_from(maneuvers(trip).filter(|step| is_turn(step)).count())
            .unwrap_or(u32::MAX),
        via: None,
        roads: named_roads(trip),
        bends: None,
    })
}

/// The roads the legs of a route run along. A leg whose shape cannot be read names none.
fn named_roads(trip: &Value) -> Vec<NamedStretch> {
    let legs = trip.get("legs").and_then(Value::as_array);
    let mut driven = 0.0;
    let mut roads = Vec::new();
    for leg in legs.into_iter().flatten() {
        let mut shape = Vec::new();
        let encoded = leg.get("shape").and_then(Value::as_str).unwrap_or_default();
        if decode_shape(encoded, &mut shape).is_err() {
            continue;
        }
        let of_leg = stretches_of_leg(leg, &shape);
        roads.extend(of_leg.into_iter().map(|road| NamedStretch {
            from: driven + road.from,
            to: driven + road.to,
            ..road
        }));
        driven += distances(&shape).last().copied().unwrap_or_default();
    }
    roads
}

/// Adds the stops to a written route file, as waypoints before its track.
pub(crate) fn with_stop_points(gpx: String, stops: &[NamedPoint]) -> String {
    if stops.is_empty() {
        return gpx;
    }
    let mut points = String::new();
    for stop in stops {
        let (lat, lng) = (stop.position.lat(), stop.position.lng());
        // Writing to a `String` cannot fail, so the results carry nothing.
        let _ = write!(points, r#"<wpt lat="{lat:.7}" lon="{lng:.7}">"#);
        write_name(&mut points, stop.name.as_deref());
        let _ = writeln!(points, "<type>{STOP_TYPE}</type></wpt>");
    }
    points.push_str("<trk>");
    // Names are escaped, so the first of these is the start of the track.
    gpx.replacen("<trk>", &points, 1)
}

/// The order the service found best for `stops` stops, as the places they had in the order
/// asked for. The start and the destination stay where they are. `None` when the answer does
/// not say, or says something that is not a reordering of those stops.
#[must_use]
pub fn stop_order(bytes: &[u8], stops: usize) -> Option<Vec<usize>> {
    if stops > MAX_STOPS || check_size(bytes).is_err() {
        return None;
    }
    let answer: Value = serde_json::from_slice(bytes).ok()?;
    let locations = answer.get("trip")?.get("locations")?.as_array()?;
    let (first, rest) = locations.split_first()?;
    let (last, between) = rest.split_last()?;
    let asked_at = |location: &Value| {
        let index = location.get("original_index")?.as_u64()?;
        usize::try_from(index).ok()
    };
    if between.len() != stops || asked_at(first)? != 0 || asked_at(last)? != stops + 1 {
        return None;
    }
    let mut seen = [false; MAX_STOPS];
    between
        .iter()
        .map(|location| {
            let stop = asked_at(location)?.checked_sub(1)?;
            let taken = seen.get_mut(stop).filter(|taken| !**taken)?;
            *taken = true;
            (stop < stops).then_some(stop)
        })
        .collect()
}

/// The stops a route file asks to have announced, in order. A file in another format, or
/// one that marks none, has none.
#[must_use]
pub fn route_stops(bytes: &[u8]) -> Vec<LatLng> {
    // Most files mark none, and are not read a second time.
    if !mentions_stops(bytes) {
        return Vec::new();
    }
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt")
            .filter_map(marked_stop)
            .take(MAX_STOPS)
            .collect())
    })
    .unwrap_or_default()
}

/// For each waypoint of a GPX file, in file order, whether it is one of [`route_stops`]. Empty
/// when the file marks none.
pub(crate) fn stop_marks(bytes: &[u8]) -> Vec<bool> {
    if !mentions_stops(bytes) {
        return Vec::new();
    }
    let mut left = MAX_STOPS;
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt")
            .map(|node| {
                let taken = left > 0 && marked_stop(node).is_some();
                left -= usize::from(taken);
                taken
            })
            .collect())
    })
    .unwrap_or_default()
}

fn mentions_stops(bytes: &[u8]) -> bool {
    bytes
        .windows(STOP_TYPE.len())
        .any(|window| window == STOP_TYPE.as_bytes())
}

/// Where a waypoint marked as a stop is.
fn marked_stop(node: Node<'_, '_>) -> Option<LatLng> {
    elements(node)
        .any(|child| child.tag_name().name() == "type" && child.text() == Some(STOP_TYPE))
        .then_some(())?;
    let lat = node.attribute("lat")?.trim().parse().ok()?;
    let lng = node.attribute("lon")?.trim().parse().ok()?;
    LatLng::new(lat, lng).ok()
}

/// Puts a stop maneuver where the line reaches each stop, in the order they are driven. A
/// stop that is not on the rest of the line is left out.
#[must_use]
pub fn with_stops(
    mut maneuvers: Vec<Maneuver>,
    line: &Polyline,
    stops: &[LatLng],
) -> Vec<Maneuver> {
    let mut along = 0.0;
    let mut previous: Option<LatLng> = None;
    // Neither end of the line is a stop on the way.
    let inside = line.points().len().saturating_sub(2);
    let points: Vec<(f64, LatLng)> = line
        .points()
        .iter()
        .map(|&point| {
            along += previous.map_or(0.0, |previous| previous.distance_to(point).get());
            previous = Some(point);
            (along, point)
        })
        .skip(1)
        .take(inside)
        .collect();
    let mut rest = points.as_slice();
    let mut found = Vec::new();
    for stop in stops.iter().take(MAX_STOPS) {
        // A stop that is not on the line must not use up the line the stops after it are on.
        let on_line = rest
            .iter()
            .position(|(_, point)| stop.distance_to(*point).get() <= STOP_ON_LINE_M);
        if let Some((&(at, _), ahead)) = on_line
            .and_then(|skipped| rest.get(skipped..))
            .and_then(<[_]>::split_first)
        {
            found.push(Maneuver {
                at: Meters::new(at),
                kind: ManeuverKind::Stop,
                modifier: None,
                street: None,
            });
            rest = ahead;
        }
    }
    for stop in found {
        let index = maneuvers.partition_point(|maneuver| maneuver.at.get() <= stop.at.get());
        maneuvers.insert(index, stop);
    }
    maneuvers
}

/// The named points of a file that are stops on its line, in the order they are driven, each
/// with how far along the line it is. A point away from the line, or at either end of it, is
/// a place on the map and not a stop. With more than [`MAX_FILE_STOPS`] on the line, they are
/// taken for notes along the way, as planners write one per turn, and none is a stop.
#[must_use]
pub fn waypoint_stops(line: &Polyline, waypoints: &[LatLng]) -> Vec<(Meters, LatLng)> {
    let length = line.length().get();
    // Building the grid costs about as much as measuring a few points against the whole line.
    let index = if waypoints.len() > MEASURED_WITHOUT_INDEX {
        SegmentIndex::build(line)
    } else {
        SegmentIndex::scanning()
    };
    let mut nearby = Nearby::default();
    let radius = Meters::new(WAYPOINT_ON_LINE_M);
    let mut stops: Vec<(Meters, LatLng)> = waypoints
        .iter()
        // A file with tens of thousands of notes must not take minutes to open.
        .take(MAX_WAYPOINTS_READ)
        .filter_map(|&waypoint| {
            let on_line = index.nearest(line, waypoint, radius, &mut nearby)?;
            let along = on_line.along.get();
            let inside = along > WAYPOINT_ON_LINE_M && along < length - WAYPOINT_ON_LINE_M;
            inside.then_some((on_line.along, waypoint))
        })
        .take(MAX_FILE_STOPS + 1)
        .collect();
    if stops.len() > MAX_FILE_STOPS {
        return Vec::new();
    }
    stops.sort_by(|a, b| a.0.get().total_cmp(&b.0.get()));
    stops
}

/// Puts a stop maneuver at each distance along the line.
#[must_use]
pub fn with_stops_at(
    mut maneuvers: Vec<Maneuver>,
    stops: impl IntoIterator<Item = Meters>,
) -> Vec<Maneuver> {
    for at in stops {
        let index = maneuvers.partition_point(|maneuver| maneuver.at.get() <= at.get());
        maneuvers.insert(
            index,
            Maneuver {
                at,
                kind: ManeuverKind::Stop,
                modifier: None,
                street: None,
            },
        );
    }
    maneuvers
}

/// How long the route of an answer takes to drive. Absent when the service does not tell.
#[must_use]
pub fn road_route_time(answer: &[u8]) -> Option<Seconds> {
    check_size(answer).ok()?;
    let answer: Value = serde_json::from_slice(answer).ok()?;
    time_of_trip(answer.get("trip")?)
}

fn time_of_trip(trip: &Value) -> Option<Seconds> {
    let time = trip.get("summary")?.get("time")?.as_f64()?;
    (time.is_finite() && time > 0.0).then(|| Seconds::new(time))
}

/// One way to drive a leg of a line the driver draws.
#[derive(Debug, Clone, PartialEq)]
pub struct LegWay {
    pub line: Vec<LatLng>,
    pub time: Option<Seconds>,
}

/// The ways in the answer to [`road_leg_ways_request`](crate::road_leg_ways_request), the one
/// the service prefers first. Another way that cannot be read is left out, the first is not.
///
/// # Errors
/// As [`road_choices`].
pub fn road_leg_ways(bytes: &[u8]) -> Result<Vec<LegWay>, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let way = |trip: &Value| -> Result<LegWay, RouteError> {
        let (file, _) = line_of_trip(trip, None)?;
        let points = file.lines.iter().flat_map(|drawn| drawn.line.points());
        Ok(LegWay {
            line: points.copied().collect(),
            time: time_of_trip(trip),
        })
    };
    let first = way(answer.get("trip").ok_or(RouteError::UnknownFormat)?)?;
    let others = answer.get("alternates").and_then(Value::as_array);
    let others = others
        .into_iter()
        .flatten()
        .filter_map(|other| way(other.get("trip")?).ok())
        .take(MAX_ROAD_CHOICES - 1);
    Ok(std::iter::once(first).chain(others).collect())
}

/// The longest `roads` of a route, a bounded number of them, with the one that tells it apart
/// in any case.
fn main_roads(roads: &[String], telling: Option<&String>) -> Vec<String> {
    let mut main: Vec<String> = roads.iter().take(MAX_MAIN_ROADS).cloned().collect();
    if let Some(telling) = telling.filter(|telling| !main.contains(telling)) {
        main.truncate(MAX_MAIN_ROADS - 1);
        main.push(telling.clone());
    }
    main
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DrawnFile, infer_maneuvers, is_road_route};

    /// Writes positions the way the route service does.
    fn encode(positions: &[(f64, f64)]) -> String {
        let mut out = String::new();
        let (mut before_lat, mut before_lng) = (0_i64, 0_i64);
        for &(lat, lng) in positions {
            #[expect(
                clippy::cast_possible_truncation,
                reason = "test coordinates are small"
            )]
            let (lat, lng) = ((lat * 1e6).round() as i64, (lng * 1e6).round() as i64);
            for step in [lat - before_lat, lng - before_lng] {
                let mut value = if step < 0 { !(step << 1) } else { step << 1 };
                while value >= 0x20 {
                    push(&mut out, (0x20 | (value & 0x1f)) + 63);
                    value >>= 5;
                }
                push(&mut out, value + 63);
            }
            (before_lat, before_lng) = (lat, lng);
        }
        out
    }

    fn push(out: &mut String, value: i64) {
        let character = char::from(u8::try_from(value).unwrap());
        // The shape goes into a JSON string.
        if character == '\\' {
            out.push('\\');
        }
        out.push(character);
    }

    const EIFFEL: (f64, f64) = (48.858_370, 2.294_481);
    const INVALIDES: (f64, f64) = (48.860_000, 2.312_000);
    const LOUVRE: (f64, f64) = (48.861_000, 2.336_000);
    const NOTRE_DAME: (f64, f64) = (48.853_000, 2.349_900);

    fn trip(legs: &[&[(f64, f64)]], summary: &str) -> String {
        let legs: Vec<String> = legs
            .iter()
            .map(|leg| format!(r#"{{"shape":"{}"}}"#, encode(leg)))
            .collect();
        format!(r#"{{"legs":[{}],"summary":{{{summary}}}}}"#, legs.join(","))
    }

    fn answer(main: &str, others: &[String]) -> String {
        let others: Vec<String> = others
            .iter()
            .map(|other| format!(r#"{{"trip":{other}}}"#))
            .collect();
        format!(r#"{{"trip":{main},"alternates":[{}]}}"#, others.join(","))
    }

    #[test]
    fn the_ways_of_a_leg_come_with_their_times_and_a_broken_one_is_left_out() {
        let main = trip(&[&[EIFFEL, NOTRE_DAME]], r#""time":600.5"#);
        let other = trip(&[&[EIFFEL, LOUVRE, NOTRE_DAME]], r#""length":5"#);
        let body = answer(&main, &["{}".to_owned(), other]);

        let ways = road_leg_ways(body.as_bytes()).unwrap();

        assert_eq!(ways.len(), 2);
        assert_eq!(ways[0].time, Some(Seconds::new(600.5)));
        assert_eq!((ways[1].line.len(), ways[1].time), (3, None));
        assert!(road_leg_ways(b"{}").is_err());
    }

    #[test]
    fn each_route_of_the_answer_is_a_choice_and_the_preferred_one_comes_first() {
        let main = trip(
            &[&[EIFFEL, NOTRE_DAME]],
            r#""time":600.5,"has_toll":true,"has_highway":false"#,
        );
        let other = trip(
            &[&[EIFFEL, LOUVRE, NOTRE_DAME]],
            r#""time":700,"has_highway":true"#,
        );
        let body = answer(&main, &[other]);
        let choices = road_choices(
            body.as_bytes(),
            Some("Notre-Dame"),
            &[],
            RouteOptions::default(),
        )
        .unwrap();
        assert_eq!(choices.len(), 2);
        assert_eq!(choices[0].time, Seconds::new(600.5));
        assert!(choices[0].has_toll && !choices[0].has_highway);
        assert!(!choices[1].has_toll && choices[1].has_highway);
        assert!(choices[1].line.length().get() > choices[0].line.length().get());
        assert!(is_road_route(choices[1].gpx.as_bytes()));
        assert_eq!(route_stops(choices[0].gpx.as_bytes()), []);
        let file = DrawnFile::from_gpx(choices[0].gpx.as_bytes()).unwrap();
        assert_eq!(file.lines[0].name.as_deref(), Some("Notre-Dame"));
    }

    #[test]
    fn no_more_than_three_routes_are_read_and_a_broken_extra_one_is_left_out() {
        let good = trip(&[&[EIFFEL, NOTRE_DAME]], "");
        let others = [
            r#"{"legs":[]}"#.to_owned(),
            good.clone(),
            good.clone(),
            good.clone(),
        ];
        let body = answer(&good, &others);
        let choices = road_choices(body.as_bytes(), None, &[], RouteOptions::default()).unwrap();
        assert_eq!(choices.len(), MAX_ROAD_CHOICES);
        assert_eq!(choices[0].time, Seconds::new(0.0));
    }

    #[test]
    fn a_ferry_is_left_out_when_another_route_has_none() {
        let sails = trip(&[&[EIFFEL, NOTRE_DAME]], r#""time":60,"has_ferry":true"#);
        let dry = trip(
            &[&[EIFFEL, LOUVRE, NOTRE_DAME]],
            r#""time":90,"has_ferry":false"#,
        );
        let off = RouteOptions {
            avoid_ferries: true,
            ..RouteOptions::default()
        };
        let both = answer(&sails, &[dry]);
        assert_eq!(
            road_choices(both.as_bytes(), None, &[], RouteOptions::default())
                .unwrap()
                .len(),
            2
        );
        let kept = road_choices(both.as_bytes(), None, &[], off).unwrap();
        assert_eq!(kept.len(), 1);
        assert!(!kept[0].has_ferry);

        // With no other way the ferry is offered, and says it is one.
        let only = answer(&sails, &[]);
        let kept = road_choices(only.as_bytes(), None, &[], off).unwrap();
        assert!(kept[0].has_ferry);
    }

    #[test]
    fn a_choice_left_out_does_not_decide_the_names_of_the_others() {
        let way = |ferry: bool, first: &str, second: &str| {
            let shape = encode(&[EIFFEL, NOTRE_DAME]);
            format!(
                r#"{{"summary":{{"time":60,"has_ferry":{ferry}}},"legs":[{{"shape":"{shape}","maneuvers":[{{"length":3,"street_names":["{first}"]}},{{"length":2,"street_names":["{second}"]}}]}}]}}"#
            )
        };
        let bytes = format!(
            r#"{{"trip":{},"alternates":[{{"trip":{}}},{{"trip":{}}}]}}"#,
            way(false, "Common", "Alpha"),
            way(false, "Common", "Beta"),
            way(true, "Alpha", "Beta"),
        );
        let avoid = RouteOptions {
            avoid_ferries: true,
            ..RouteOptions::default()
        };
        let choices = road_choices(bytes.as_bytes(), None, &[], avoid).unwrap();
        let via: Vec<_> = choices.iter().map(|it| it.via.as_deref()).collect();
        assert_eq!(via, [Some("Alpha"), Some("Beta")]);
    }

    #[test]
    fn an_answer_with_no_route_is_refused() {
        assert!(matches!(
            road_choices(
                br#"{"error":"no path"}"#,
                None,
                &[],
                RouteOptions::default()
            ),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            road_choices(b"nonsense", None, &[], RouteOptions::default()),
            Err(RouteError::Json(_))
        ));
    }

    #[test]
    fn where_the_legs_meet_is_a_stop_the_file_keeps() {
        let main = trip(
            &[
                &[EIFFEL, INVALIDES],
                &[INVALIDES, LOUVRE],
                &[LOUVRE, NOTRE_DAME],
            ],
            "",
        );
        let names = [Some("Invalides <esplanade>".to_owned()), None];
        let body = answer(&main, &[]);
        let choices = road_choices(
            body.as_bytes(),
            Some("Notre-Dame"),
            &names,
            RouteOptions::default(),
        )
        .unwrap();
        let gpx = choices[0].gpx.as_bytes();
        let stops = route_stops(gpx);
        assert_eq!(stops.len(), 2);
        assert!((stops[1].lng() - LOUVRE.1).abs() < 1e-6);
        let file = DrawnFile::from_gpx(gpx).unwrap();
        assert_eq!(
            file.waypoints[0].name.as_deref(),
            Some("Invalides <esplanade>")
        );

        let line = &file.lines[0].line;
        let maneuvers = with_stops(infer_maneuvers(line), line, &stops);
        let found: Vec<f64> = maneuvers
            .iter()
            .filter(|maneuver| maneuver.kind == ManeuverKind::Stop)
            .map(|maneuver| maneuver.at.get())
            .collect();
        assert_eq!(found.len(), 2);
        assert!(found[0] > 0.0 && found[1] > found[0] && found[1] < line.length().get());
        assert!(maneuvers.windows(2).all(|pair| pair[0].at <= pair[1].at));
        assert_eq!(maneuvers.last().unwrap().kind, ManeuverKind::Arrive);
    }

    #[test]
    fn a_stop_that_is_not_on_the_line_is_not_announced() {
        let line = Polyline::new(vec![
            LatLng::new(EIFFEL.0, EIFFEL.1).unwrap(),
            LatLng::new(NOTRE_DAME.0, NOTRE_DAME.1).unwrap(),
        ])
        .unwrap();
        let away = LatLng::new(LOUVRE.0, LOUVRE.1).unwrap();
        let maneuvers = with_stops(infer_maneuvers(&line), &line, &[away]);
        assert!(maneuvers.iter().all(|m| m.kind != ManeuverKind::Stop));
    }

    #[test]
    fn a_stop_that_is_not_on_the_line_does_not_hide_the_ones_after_it() {
        let at = |lng| LatLng::new(0.0, lng).unwrap();
        let line = Polyline::new(vec![at(0.0), at(0.01), at(0.02), at(0.03)]).unwrap();
        let away = LatLng::new(1.0, 1.0).unwrap();

        let maneuvers = with_stops(Vec::new(), &line, &[away, at(0.01), at(0.02)]);

        let stops = maneuvers.iter().filter(|m| m.kind == ManeuverKind::Stop);
        assert_eq!(stops.count(), 2);
    }

    #[test]
    fn a_file_that_is_not_xml_has_no_stops() {
        assert_eq!(route_stops(b"{\"type\":\"dw-stop\"}"), []);
    }

    fn ordered(indexes: &[usize]) -> Vec<u8> {
        let locations: Vec<String> = indexes
            .iter()
            .map(|index| format!(r#"{{"type":"break","original_index":{index}}}"#))
            .collect();
        format!(r#"{{"trip":{{"locations":[{}]}}}}"#, locations.join(",")).into_bytes()
    }

    #[test]
    fn the_best_order_is_read_as_places_among_the_stops() {
        assert_eq!(
            stop_order(&ordered(&[0, 1, 3, 2, 4]), 3),
            Some(vec![0, 2, 1])
        );
    }

    #[test]
    fn an_order_that_moves_the_ends_or_repeats_a_stop_is_refused() {
        assert_eq!(stop_order(&ordered(&[1, 0, 2, 3]), 2), None);
        assert_eq!(stop_order(&ordered(&[0, 1, 1, 3]), 2), None);
        assert_eq!(stop_order(&ordered(&[0, 1, 2]), 2), None);
        assert_eq!(stop_order(b"{}", 2), None);
        assert_eq!(stop_order(b"not json", 2), None);
    }

    fn north_line() -> Polyline {
        // About 1.1 km going north.
        Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.005, 0.0).unwrap(),
            LatLng::new(0.01, 0.0).unwrap(),
        ])
        .unwrap()
    }

    #[test]
    fn named_points_on_the_line_are_stops_in_the_order_driven() {
        let line = north_line();
        let late = LatLng::new(0.008, 0.0001).unwrap();
        let early = LatLng::new(0.002, 0.0).unwrap();
        let away = LatLng::new(0.005, 0.01).unwrap();
        let at_the_start = LatLng::new(0.0, 0.0).unwrap();

        let stops = waypoint_stops(&line, &[late, away, early, at_the_start]);

        let points: Vec<LatLng> = stops.iter().map(|stop| stop.1).collect();
        assert_eq!(points, [early, late]);
        let maneuvers = with_stops_at(infer_maneuvers(&line), stops.iter().map(|stop| stop.0));
        let kinds = maneuvers.iter().filter(|m| m.kind == ManeuverKind::Stop);
        assert_eq!(kinds.count(), 2);
        assert!(
            maneuvers
                .windows(2)
                .all(|pair| pair[0].at.get() <= pair[1].at.get())
        );
    }

    /// Out 2 km going north and back along the same road, so two passes are as close.
    fn there_and_back() -> Polyline {
        let out = (0..=200).map(|step| f64::from(step) * 0.0001);
        let back = (0..200).rev().map(|step| f64::from(step) * 0.0001);
        let points = out
            .chain(back)
            .map(|lat| LatLng::new(lat, 0.0).unwrap())
            .collect();
        Polyline::new(points).unwrap()
    }

    #[test]
    fn named_points_found_by_the_grid_are_those_of_a_look_at_the_whole_line() {
        let line = there_and_back();
        let length = line.length().get();
        // On the line, beside it and away, more than are measured without the grid.
        let waypoints: Vec<LatLng> = (0..60)
            .map(|step| {
                let aside = [0.0, 0.000_2, 0.002][usize::try_from(step % 3).unwrap()];
                LatLng::new(f64::from(step) * 0.000_33, aside).unwrap()
            })
            .collect();

        for count in [3, 30] {
            let waypoints = &waypoints[..count];
            let mut expected: Vec<(Meters, LatLng)> = waypoints
                .iter()
                .filter_map(|&waypoint| {
                    let on_line = line.project(waypoint);
                    let along = on_line.along.get();
                    let inside = along > WAYPOINT_ON_LINE_M && along < length - WAYPOINT_ON_LINE_M;
                    (inside && on_line.lateral.get() <= WAYPOINT_ON_LINE_M)
                        .then_some((on_line.along, waypoint))
                })
                .collect();
            expected.sort_by(|a, b| a.0.get().total_cmp(&b.0.get()));

            assert_ne!(expected, Vec::new());
            assert_eq!(waypoint_stops(&line, waypoints), expected);
        }
    }

    #[test]
    fn stops_are_met_in_order_along_a_road_driven_both_ways() {
        let line = there_and_back();
        let at = |lat| LatLng::new(lat, 0.0).unwrap();

        // The second is behind the first on the way out, so it is met on the way back.
        let maneuvers = with_stops(Vec::new(), &line, &[at(0.015), at(1.0), at(0.005)]);

        let found: Vec<f64> = maneuvers.iter().map(|stop| stop.at.get()).collect();
        assert_eq!(found.len(), 2);
        assert!(
            (found[0] - line.length().get() * 0.375).abs() < 1.0,
            "{found:?}"
        );
        assert!(
            (found[1] - line.length().get() * 0.875).abs() < 1.0,
            "{found:?}"
        );
    }

    #[test]
    fn a_note_at_every_turn_is_not_a_stop() {
        let line = north_line();
        let notes: Vec<LatLng> = (1..=21)
            .map(|step| LatLng::new(f64::from(step) * 0.0004, 0.0).unwrap())
            .collect();

        assert_eq!(waypoint_stops(&line, &notes), []);
    }

    #[test]
    fn the_road_that_tells_a_route_apart_is_kept_among_the_main_ones() {
        let roads: Vec<String> = (0..20).map(|road| format!("Road {road}")).collect();
        let main = main_roads(&roads, roads.get(15));
        assert_eq!(main.len(), MAX_MAIN_ROADS);
        assert_eq!(main.first(), roads.first());
        assert_eq!(main.last(), roads.get(15));
        assert_eq!(main_roads(&roads, roads.get(3)), roads[..MAX_MAIN_ROADS]);
    }
}
