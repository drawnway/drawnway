//! How many crossings and turns of a route have no light to stop the others, to compare the
//! alternatives of one calculation.
//!
//! All alternatives are asked about in one matching request, joined end to end with every
//! second one backwards, so that the next begins where the last ended. The count is of what
//! the map says, so wherever the map may not say it, the count is unknown and never zero.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;

use crate::check::{ACCURACY_M, MAX_EDGES, NOT_FOR_CARS, OFF_M, request_shape, samples};
use crate::decisions::{Kind, Road, road, road_ends, tells_junctions, turn_between, way_of};
use crate::xml::check_size;

/// All alternatives together. The service takes 200 km, and its answer must stay small.
const MAX_JOINED_M: f64 = 150_000.0;
const MAX_ALTERNATIVES: usize = 4;
/// From this change of direction the road is turned into.
const TURN_DEG: f64 = 45.0;
/// How far off straight a road must run to count as one to a side.
const SIDE_DEG: f64 = 30.0;
/// A light this close along the line stops the traffic of the junction.
const LIT_M: f64 = 40.0;
/// Junctions this close are one place, as where a road of two carriageways is crossed.
const SAME_PLACE_M: f64 = 30.0;
/// How far before a crossing the road that leads into it is pointed at, to be left out.
const BEFORE_M: f64 = 15.0;
/// The junctions of leaving and of arriving are not counted.
const END_MARGIN_M: f64 = 30.0;
/// With a larger part of an alternative off the roads, or of its junctions not told, its
/// count would claim more than is known.
pub(crate) const MAX_UNKNOWN_SHARE: f64 = 0.05;
/// More roads than this do not meet at one place.
const MAX_ROADS: usize = 16;

/// Where one alternative lies along the joined line.
#[derive(Clone, Copy)]
pub(crate) struct Span {
    pub(crate) from: f64,
    pub(crate) to: f64,
    backwards: bool,
}

pub(crate) struct Joined {
    pub(crate) line: Polyline,
    pub(crate) spans: Vec<Span>,
}

pub(crate) fn join(lines: &[Polyline]) -> Option<Joined> {
    if lines.is_empty() || lines.len() > MAX_ALTERNATIVES {
        return None;
    }
    let mut points: Vec<LatLng> = Vec::new();
    let mut spans = Vec::with_capacity(lines.len());
    let mut total = 0.0;
    for (index, line) in lines.iter().enumerate() {
        let backwards = index % 2 == 1;
        let first = if backwards {
            line.points().last()
        } else {
            line.points().first()
        };
        if let (Some(&end), Some(&start)) = (points.last(), first) {
            total += end.distance_to(start).get();
        }
        let from = total;
        total += line.length().get();
        if total > MAX_JOINED_M {
            return None;
        }
        spans.push(Span {
            from,
            to: total,
            backwards,
        });
        if backwards {
            points.extend(line.points().iter().rev().copied());
        } else {
            points.extend_from_slice(line.points());
        }
    }
    let line = Polyline::new(points).ok()?;
    Some(Joined { line, spans })
}

/// The body of the one request about all the alternatives of a calculation. None when they
/// are too long together to be asked about at once; their counts are then unknown.
#[must_use]
pub fn crossing_count_request(lines: &[Polyline]) -> Option<String> {
    let line = join(lines)?.line;
    let mut body = request_shape(&line, &samples(&line));
    // Writing to a `String` cannot fail.
    let _ = write!(
        body,
        concat!(
            r#","costing":"auto","costing_options":{{"auto":{{"ignore_oneways":true}}}},"#,
            r#""shape_match":"map_snap","units":"kilometers","#,
            r#""trace_options":{{"search_radius":{radius},"gps_accuracy":{accuracy}}},"#,
            r#""filters":{{"action":"include","attributes":["edge.road_class","edge.use","#,
            r#""edge.length","edge.source_percent_along","edge.target_percent_along","#,
            r#""edge.begin_heading","edge.end_heading","edge.roundabout","#,
            r#""edge.lane_count","edge.traffic_signal","node.traffic_signal","#,
            r#""node.intersecting_edge.begin_heading","node.intersecting_edge.driveability","#,
            r#""node.intersecting_edge.use","node.intersecting_edge.road_class","#,
            r#""matched.type","matched.edge_index","matched.distance_from_trace_point","#,
            r#""matched.distance_along_edge"]}}}}"#,
        ),
        radius = OFF_M,
        accuracy = ACCURACY_M,
    );
    Some(body)
}

/// The unlit crossings and turns of each line, from the answer to
/// [`crossing_count_request`] for the same lines, each as a spot on the road that leads into
/// it. None where they cannot be told.
#[must_use]
pub fn unlit_crossings(answer: &[u8], lines: &[Polyline]) -> Vec<Option<Vec<LatLng>>> {
    join(lines)
        .and_then(|joined| found(answer, &joined))
        .unwrap_or_else(|| vec![None; lines.len()])
}

/// A junction of the joined line, as the roads of the answer meet there.
struct Junction<'r, 'a> {
    at: f64,
    before: &'r Road<'a>,
    after: &'r Road<'a>,
}

fn found(answer: &[u8], joined: &Joined) -> Option<Vec<Option<Vec<LatLng>>>> {
    check_size(answer).ok()?;
    let answer: Value = serde_json::from_slice(answer).ok()?;
    let edges = answer.get("edges")?.as_array()?;
    let matched = answer.get("matched_points")?.as_array()?;
    let along = samples(&joined.line);
    if edges.len() > MAX_EDGES || matched.len() != along.len() || !tells_junctions(edges) {
        return None;
    }
    // An answer without the roads at any junction is one that was not asked for them.
    if !edges.iter().any(|edge| {
        edge.get("end_node")
            .is_some_and(|node| node.get("intersecting_edges").is_some())
    }) {
        return None;
    }
    let on_road: Vec<(f64, &Value)> = along
        .iter()
        .copied()
        .zip(matched)
        .filter(|(_, point)| is_on_road(point))
        .collect();
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    let ends = road_ends(&roads, &on_road);
    let lights = lights(edges, &ends);
    // No light anywhere is far more likely a map without them than a drive with none.
    if lights.is_empty() {
        return None;
    }
    let junctions: Vec<Junction<'_, '_>> = roads
        .windows(2)
        .zip(&ends)
        .filter_map(|(pair, &end)| {
            let [before, after] = pair else { return None };
            Some(Junction {
                at: end?,
                before,
                after,
            })
        })
        .collect();
    Some(
        joined
            .spans
            .iter()
            .map(|&span| {
                let off_road = share_off_road(span, &along, matched);
                let spots = unlit(span, &junctions, &lights, off_road)?;
                let point = |at| joined.line.point_at(Meters::new(at));
                Some(spots.into_iter().map(point).collect())
            })
            .collect(),
    )
}

pub(crate) fn is_on_road(point: &Value) -> bool {
    point.get("type").and_then(Value::as_str) != Some("unmatched")
        && point
            .get("distance_from_trace_point")
            .and_then(Value::as_f64)
            .is_some_and(|off| off <= OFF_M)
}

/// Where the lights are along the joined line, in order.
fn lights(edges: &[Value], ends: &[Option<f64>]) -> Vec<f64> {
    let lit = |value: Option<&Value>| value.and_then(Value::as_bool) == Some(true);
    edges
        .iter()
        .zip(ends)
        .filter(|(edge, _)| {
            lit(edge.get("traffic_signal"))
                || lit(edge
                    .get("end_node")
                    .and_then(|node| node.get("traffic_signal")))
        })
        .filter_map(|(_, &end)| end)
        .collect()
}

pub(crate) fn share_off_road(span: Span, along: &[f64], matched: &[Value]) -> f64 {
    let (mut all, mut off) = (0_u32, 0_u32);
    for (&at, point) in along.iter().zip(matched) {
        // The ends of the neighbours are a sample apart at most.
        if at >= span.from && at <= span.to {
            all += 1;
            off += u32::from(!is_on_road(point));
        }
    }
    if all == 0 {
        1.0
    } else {
        f64::from(off) / f64::from(all)
    }
}

/// What one junction is to the driver.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Passing {
    /// No road for cars meets the line, or nothing about it needs the others to stop.
    Free,
    Unprotected,
    /// The answer does not say enough.
    Untold,
}

/// Where along the joined line the roads that lead into the unlit crossings of `span` are.
fn unlit(
    span: Span,
    junctions: &[Junction<'_, '_>],
    lights: &[f64],
    off_road: f64,
) -> Option<Vec<f64>> {
    if off_road > MAX_UNKNOWN_SHARE {
        return None;
    }
    let inside = span.from + END_MARGIN_M..span.to - END_MARGIN_M;
    let (mut seen, mut untold) = (0_u32, 0_u32);
    let mut found = Vec::new();
    let mut last: Option<f64> = None;
    for junction in junctions {
        // No roads listed is no junction, unless the list is there and could not be read.
        let alone = junction.before.others.is_empty();
        if !inside.contains(&junction.at) || (alone && junction.before.tells_others()) {
            continue;
        }
        seen += 1;
        let passing = if alone {
            Passing::Untold
        } else {
            passing(junction, span.backwards)
        };
        match passing {
            Passing::Untold => untold += 1,
            Passing::Unprotected if !is_lit(lights, junction.at) => {
                if last.is_none_or(|before| junction.at - before > SAME_PLACE_M) {
                    found.push(lead_in(junction, span.backwards));
                }
                last = Some(junction.at);
            }
            Passing::Unprotected | Passing::Free => {}
        }
    }
    let doubtful = f64::from(untold) > f64::from(seen) * MAX_UNKNOWN_SHARE;
    // A zero is a promise, so it takes every junction and every sample to make it.
    let unsure_zero = found.is_empty() && (untold > 0 || off_road > 0.0);
    (!doubtful && !unsure_zero).then_some(found)
}

/// A spot on the road driven before the junction, no further back than half of it.
fn lead_in(junction: &Junction<'_, '_>, backwards: bool) -> f64 {
    if backwards {
        junction.at + BEFORE_M.min(junction.after.length_m / 2.0)
    } else {
        junction.at - BEFORE_M.min(junction.before.length_m / 2.0)
    }
}

fn is_lit(lights: &[f64], at: f64) -> bool {
    let first = lights.partition_point(|&light| light < at - LIT_M);
    lights.get(first).is_some_and(|&light| light <= at + LIT_M)
}

/// The headings of the other roads for cars, and whether each is at least as important as
/// `from`. None when one of them is not told.
fn car_roads(others: &[Value], from: Kind<'_>) -> Option<Vec<(f64, bool)>> {
    let mut roads = Vec::new();
    for other in others.iter().take(MAX_ROADS) {
        let driveability = way_of(other)?;
        let kind = Kind::of(other);
        let for_cars = driveability != "none"
            && kind.class != Some("service_other")
            && kind
                .used_as
                .is_none_or(|used| !NOT_FOR_CARS.contains(&used));
        if !for_cars {
            continue;
        }
        let heading = other.get("begin_heading")?.as_f64()?;
        let ramp = matches!(kind.used_as, Some("ramp" | "turn_channel"));
        roads.push((heading, !ramp && kind.rank() <= from.rank()));
    }
    Some(roads)
}

/// The junction as it is driven, which for an alternative asked about backwards is from the
/// road after it to the road before it.
fn passing(junction: &Junction<'_, '_>, backwards: bool) -> Passing {
    let Junction { before, after, .. } = *junction;
    // A roundabout gives way by its own rule, and needs no light.
    if before.roundabout || after.roundabout {
        return Passing::Free;
    }
    let (from, to, arrive, leave) = if backwards {
        let turned = |heading: Option<f64>| heading.map(|heading| heading + 180.0);
        (after, before, turned(after.begin), turned(before.end))
    } else {
        (before, after, before.end, after.begin)
    };
    let others = car_roads(before.others, from.kind);
    let (Some(arrive), Some(leave), Some(others)) = (arrive, leave, others) else {
        return Passing::Untold;
    };
    if others.is_empty() {
        return Passing::Free;
    }
    let turns_over =
        turn_between(arrive, leave).abs() > TURN_DEG && to.kind.rank() <= from.kind.rank();
    let side = |right: bool| {
        others.iter().any(|&(heading, major)| {
            let turn = turn_between(arrive, heading);
            major && (turn > 0.0) == right && (SIDE_DEG..=180.0 - SIDE_DEG).contains(&turn.abs())
        })
    };
    if turns_over || (side(true) && side(false)) {
        Passing::Unprotected
    } else {
        Passing::Free
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    const M_PER_DEG: f64 = 111_195.0;

    fn at(north_m: f64, east_m: f64) -> LatLng {
        let lat = 10.0 + north_m / M_PER_DEG;
        let lng = 20.0 + east_m / (M_PER_DEG * 10.0_f64.to_radians().cos());
        LatLng::new(lat, lng).unwrap()
    }

    fn straight() -> Polyline {
        Polyline::new(vec![at(0.0, 0.0), at(1_000.0, 0.0)]).unwrap()
    }

    fn leg(heading: f64, class: &str) -> Value {
        json!({"begin_heading": heading, "driveability": "both", "road_class": class, "use": "road"})
    }

    fn edge(meters: f64, heading: f64, class: &str, others: Vec<Value>, lit: bool) -> Value {
        let others = Value::from(others);
        json!({
            "road_class": class, "use": "road", "length": meters / 1_000.0,
            "begin_heading": heading, "end_heading": heading,
            "end_node": {"intersecting_edges": others, "traffic_signal": lit},
        })
    }

    /// An answer whose every sample lies on edges of `each_m` meters.
    fn answer(lines: &[Polyline], edges: &[Value], each_m: f64, off: (f64, f64)) -> Vec<u8> {
        let joined = join(lines).unwrap();
        let points: Vec<Value> = samples(&joined.line)
            .into_iter()
            .map(|along| {
                if along > off.0 && along < off.1 {
                    return json!({"type": "unmatched"});
                }
                #[expect(clippy::cast_possible_truncation, clippy::cast_sign_loss)]
                let index = ((along / each_m) as usize).min(edges.len() - 1);
                #[expect(clippy::cast_precision_loss)]
                let share = (along / each_m - index as f64).clamp(0.0, 1.0);
                json!({"type": "matched", "edge_index": index,
                    "distance_from_trace_point": 1.0, "distance_along_edge": share})
            })
            .collect();
        serde_json::to_vec(&json!({"edges": edges, "matched_points": points})).unwrap()
    }

    fn crossing_counts(answer: &[u8], lines: &[Polyline]) -> Vec<Option<usize>> {
        let crossings = unlit_crossings(answer, lines);
        crossings
            .into_iter()
            .map(|spots| Some(spots?.len()))
            .collect()
    }

    const NOWHERE: (f64, f64) = (0.0, 0.0);

    fn crossing(class: &str) -> Vec<Value> {
        vec![leg(90.0, class), leg(270.0, class)]
    }

    fn five_edges(lit: bool) -> Vec<Value> {
        let footway = vec![
            json!({"begin_heading": 90.0, "driveability": "both", "road_class": "residential", "use": "footway"}),
            json!({"begin_heading": 270.0, "driveability": "both", "road_class": "service_other"}),
        ];
        vec![
            // Crosses a larger road with no light: the one that counts.
            edge(200.0, 0.0, "residential", crossing("secondary"), false),
            edge(200.0, 0.0, "residential", crossing("secondary"), lit),
            edge(200.0, 0.0, "residential", footway, false),
            // A road on one side only, passed straight.
            edge(
                200.0,
                0.0,
                "residential",
                vec![leg(90.0, "residential")],
                false,
            ),
            edge(200.0, 0.0, "residential", Vec::new(), false),
        ]
    }

    #[test]
    fn counts_only_the_crossing_without_a_light() {
        let lines = [straight()];
        let answer = answer(&lines, &five_edges(true), 200.0, NOWHERE);
        assert_eq!(crossing_counts(&answer, &lines), [Some(1)]);
    }

    #[test]
    fn a_crossing_is_pointed_at_on_the_road_that_leads_into_it() {
        let north = |answer: &[u8], lines: &[Polyline], line: usize| {
            let spots = unlit_crossings(answer, lines)[line].clone().unwrap();
            spots[0].distance_to(at(0.0, 0.0)).get()
        };
        let lines = [straight()];
        let once = answer(&lines, &five_edges(true), 200.0, NOWHERE);
        // The crossing is at 200 m.
        assert!((north(&once, &lines, 0) - 185.0).abs() < 1.0);

        let corner = Polyline::new(vec![at(0.0, 0.0), at(400.0, 0.0), at(400.0, 400.0)]).unwrap();
        let lines = [corner.clone(), corner];
        let back = answer(&lines, &out_and_back(), 400.0, NOWHERE);
        for line in 0..2 {
            assert!(
                (north(&back, &lines, line) - 385.0).abs() < 1.0,
                "line {line}"
            );
        }
    }

    #[test]
    fn no_light_anywhere_is_unknown() {
        let lines = [straight()];
        let answer = answer(&lines, &five_edges(false), 200.0, NOWHERE);
        assert_eq!(crossing_counts(&answer, &lines), [None]);
    }

    #[test]
    fn a_stretch_off_the_roads_is_unknown() {
        let lines = [straight()];
        let answer = answer(&lines, &five_edges(true), 200.0, (500.0, 800.0));
        assert_eq!(crossing_counts(&answer, &lines), [None]);
    }

    #[test]
    fn every_crossing_lit_or_round_is_zero() {
        let lines = [straight()];
        let round = || {
            let mut road = edge(200.0, 0.0, "residential", crossing("primary"), false);
            road["roundabout"] = json!(true);
            road
        };
        let edges = [
            round(),
            round(),
            edge(200.0, 0.0, "residential", crossing("primary"), true),
            edge(400.0, 0.0, "residential", Vec::new(), false),
        ];
        let answer = answer(&lines, &edges, 200.0, NOWHERE);
        assert_eq!(crossing_counts(&answer, &lines), [Some(0)]);
    }

    #[test]
    fn a_crossing_on_foot_told_with_no_way_to_drive_is_no_road() {
        let lines = [straight()];
        let mut edges = five_edges(true);
        let before = crossing_counts(&answer(&lines, &edges, 200.0, NOWHERE), &lines);
        assert!(before[0].is_some());
        for edge in &mut edges {
            if let Some(others) = edge["end_node"]["intersecting_edges"].as_array_mut() {
                others.push(json!({"begin_heading": 90.0, "road_class": "service_other", "use": "pedestrian_crossing"}));
            }
        }
        let with = crossing_counts(&answer(&lines, &edges, 200.0, NOWHERE), &lines);
        assert_eq!(with, before);
    }

    #[test]
    fn a_road_not_told_keeps_zero_unknown() {
        let lines = [straight()];
        let mut edges = five_edges(true);
        if let Some(first) = edges.first_mut() {
            let untold = vec![json!({"driveability": "both", "road_class": "primary"})];
            *first = edge(200.0, 0.0, "residential", untold, false);
        }
        let untold = answer(&lines, &edges, 200.0, NOWHERE);
        assert_eq!(crossing_counts(&untold, &lines), [None]);

        // The same when the list of roads itself cannot be read.
        edges[0]["end_node"]["intersecting_edges"] = json!("?");
        let unreadable = answer(&lines, &edges, 200.0, NOWHERE);
        assert_eq!(crossing_counts(&unreadable, &lines), [None]);
    }

    /// North then east onto the larger road, and the same in reverse.
    fn out_and_back() -> [Value; 4] {
        [
            edge(
                400.0,
                0.0,
                "residential",
                vec![leg(270.0, "primary")],
                false,
            ),
            edge(400.0, 90.0, "primary", Vec::new(), true),
            edge(400.0, 270.0, "primary", vec![leg(270.0, "primary")], false),
            edge(400.0, 180.0, "residential", Vec::new(), false),
        ]
    }

    #[test]
    fn a_turn_is_counted_as_driven_when_asked_backwards() {
        let corner = Polyline::new(vec![at(0.0, 0.0), at(400.0, 0.0), at(400.0, 400.0)]).unwrap();
        let lines = [corner.clone(), corner];
        let answer = answer(&lines, &out_and_back(), 400.0, NOWHERE);
        assert_eq!(crossing_counts(&answer, &lines), [Some(1), Some(1)]);
    }

    #[test]
    fn an_answer_that_cannot_be_read_is_unknown_for_every_line() {
        let lines = [straight(), straight()];
        assert_eq!(crossing_counts(b"{", &lines), [None, None]);
        assert_eq!(crossing_counts(b"{}", &lines), [None, None]);
    }

    #[test]
    fn alternatives_too_long_together_are_not_asked_about() {
        let long = Polyline::new(vec![at(0.0, 0.0), at(80_000.0, 0.0)]).unwrap();
        assert!(crossing_count_request(std::slice::from_ref(&long)).is_some());
        assert!(crossing_count_request(&[long.clone(), long]).is_none());
        assert!(crossing_count_request(&[]).is_none());
    }
}
