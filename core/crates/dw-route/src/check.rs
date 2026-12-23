//! A drawn or imported line held against the map: where a car cannot follow it, and the line
//! with one such stretch replaced.
//!
//! The service matches points taken along the line to its roads, in one request:
//! <https://valhalla.github.io/valhalla/api/map-matching/api-reference/>

use std::fmt::Write as _;
use std::iter;

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::xml::{check_size, clean_name};

/// The service takes 200 km and 16 000 points. The margin covers its own way of measuring.
pub(crate) const MAX_CHECK_M: f64 = 190_000.0;
/// The distance between the points sent. At the longest route this stays under the point limit.
pub(crate) const SPACING_M: f64 = 20.0;
/// How far from a point a road is looked for, and how far a road may be from the drawn line.
pub(crate) const OFF_M: f64 = 30.0;
/// How far off a hand drawn point is expected to be.
pub(crate) const ACCURACY_M: f64 = 10.0;
/// Shorter stretches are noise: a gap at a junction, a point snapped to a side street.
const MIN_NO_ROAD_M: f64 = 50.0;
const MIN_ON_ROAD_M: f64 = 40.0;
/// Stretches of one kind closer than this are one problem.
const MERGE_GAP_M: f64 = 50.0;
const MAX_PROBLEMS: usize = 50;
pub(crate) const MAX_EDGES: usize = 20_000;
/// A fix leaves and rejoins the line this far before and after the stretch, on good road.
const FIX_MARGIN_M: f64 = 30.0;

/// What a road is used for when it is not for cars.
pub(crate) const NOT_FOR_CARS: [&str; 10] = [
    "footway",
    "sidewalk",
    "pedestrian_crossing",
    "pedestrian",
    "path",
    "steps",
    "cycleway",
    "mountain_bike",
    "bridleway",
    "track",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProblemKind {
    /// No road of the map lies along the line here.
    NoRoad,
    /// The line runs along a one-way road against its direction.
    WrongWay,
    /// The road under the line is a track, a path or closed to cars.
    NotForCars,
}

/// One stretch of the line a car cannot follow.
#[derive(Debug, Clone, PartialEq)]
pub struct RouteProblem {
    pub kind: ProblemKind,
    pub from: Meters,
    pub to: Meters,
    /// The middle of the stretch, on the drawn line.
    pub at: LatLng,
    pub road: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RouteCheck {
    /// In route order.
    pub problems: Vec<RouteProblem>,
    /// How much of the line, from its start, was sent to the service.
    pub checked: Meters,
    /// False when the service did not say which way the roads run.
    pub one_ways_checked: bool,
}

/// The distances along the line of the points sent.
pub(crate) fn samples(line: &Polyline) -> Vec<f64> {
    let checked = line.length().get().min(MAX_CHECK_M);
    // Bounded by more steps than the longest line checked has.
    (0..10_000_u32)
        .map(|step| f64::from(step) * SPACING_M)
        .take_while(|&along| along < checked)
        .chain(iter::once(checked))
        .collect()
}

/// The start of a matching request: the points taken along the line, the same ones for every
/// question asked about it.
pub(crate) fn request_shape(line: &Polyline) -> String {
    let mut body = String::from(r#"{"shape":["#);
    for (index, along) in samples(line).into_iter().enumerate() {
        let point = line.point_at(Meters::new(along));
        let comma = if index == 0 { "" } else { "," };
        // Writing to a `String` cannot fail.
        let _ = write!(
            body,
            r#"{comma}{{"lat":{:.6},"lon":{:.6}}}"#,
            point.lat(),
            point.lng()
        );
    }
    body.push(']');
    body
}

/// The body of the one request that matches the line to the roads. One-way roads are matched
/// both ways, so that driving one against its direction shows instead of being routed around.
#[must_use]
pub fn route_check_request(line: &Polyline) -> String {
    let mut body = request_shape(line);
    let _ = write!(
        body,
        concat!(
            r#","costing":"auto","costing_options":{{"auto":{{"ignore_oneways":true}}}},"#,
            r#""shape_match":"map_snap","units":"kilometers","#,
            r#""trace_options":{{"search_radius":{radius},"gps_accuracy":{accuracy}}},"#,
            r#""filters":{{"action":"include","attributes":["edge.traversability","edge.forward","#,
            r#""edge.use","edge.names","matched.type","matched.edge_index","#,
            r#""matched.distance_from_trace_point"]}}}}"#,
        ),
        radius = OFF_M,
        accuracy = ACCURACY_M,
    );
    body
}

/// What a matched road says of the point on it.
struct Edge {
    fault: Option<ProblemKind>,
    name: Option<String>,
    /// A one-way road whose direction of travel was not told.
    unknown_way: bool,
}

fn edge_of(edge: &Value) -> Edge {
    let text = |key: &str| edge.get(key).and_then(Value::as_str);
    let traversability = text("traversability");
    let forward = edge.get("forward").and_then(Value::as_bool);
    let not_for_cars = traversability == Some("none")
        || text("use").is_some_and(|used| NOT_FOR_CARS.contains(&used));
    // Traversability is told along the road as mapped, and `forward` whether the line goes
    // that way too.
    let against = matches!(
        (forward, traversability),
        (Some(true), Some("backward")) | (Some(false), Some("forward"))
    );
    let fault = if not_for_cars {
        Some(ProblemKind::NotForCars)
    } else {
        against.then_some(ProblemKind::WrongWay)
    };
    let name = edge
        .get("names")
        .and_then(Value::as_array)
        .and_then(|names| names.first())
        .and_then(Value::as_str)
        .and_then(clean_name);
    Edge {
        fault,
        name,
        unknown_way: forward.is_none() && matches!(traversability, Some("forward" | "backward")),
    }
}

/// What is wrong at one point, with the name of the road there.
type Fault<'a> = Option<(ProblemKind, Option<&'a str>)>;

fn fault_of<'a>(matched: &Value, edges: &'a [Edge]) -> Fault<'a> {
    let far = matched
        .get("distance_from_trace_point")
        .and_then(Value::as_f64)
        .is_some_and(|away| away > OFF_M);
    if far || matched.get("type").and_then(Value::as_str) == Some("unmatched") {
        return Some((ProblemKind::NoRoad, None));
    }
    let index = matched.get("edge_index").and_then(Value::as_u64)?;
    let edge = edges.get(usize::try_from(index).ok()?)?;
    edge.fault.map(|kind| (kind, edge.name.as_deref()))
}

/// The first and last point of a run of one fault.
struct Run<'a> {
    first: f64,
    last: f64,
    road: Option<&'a str>,
}

/// The runs of one kind of fault that are long enough to be a problem.
fn runs_of(
    line: &Polyline,
    faults: &[(f64, Fault<'_>)],
    kind: ProblemKind,
    checked: f64,
) -> Vec<RouteProblem> {
    let mut runs: Vec<Run<'_>> = Vec::new();
    for &(along, fault) in faults {
        let Some((_, road)) = fault.filter(|&(found, _)| found == kind) else {
            continue;
        };
        match runs.last_mut() {
            Some(run) if along - run.last <= MERGE_GAP_M => {
                run.last = along;
                run.road = run.road.or(road);
            }
            _ => runs.push(Run {
                first: along,
                last: along,
                road,
            }),
        }
    }
    let shortest = if kind == ProblemKind::NoRoad {
        MIN_NO_ROAD_M
    } else {
        MIN_ON_ROAD_M
    };
    runs.into_iter()
        .filter_map(|run| {
            // Each point stands for the line half a step to either side of it.
            let from = (run.first - SPACING_M / 2.0).max(0.0);
            let to = (run.last + SPACING_M / 2.0).min(checked);
            (to - from >= shortest).then(|| RouteProblem {
                kind,
                from: Meters::new(from),
                to: Meters::new(to),
                at: line.point_at(Meters::new(f64::midpoint(from, to))),
                road: run.road.map(str::to_owned),
            })
        })
        .collect()
}

/// Reads the answer to [`route_check_request`] for the same line.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not the answer
/// for this line, and [`RouteError::TooLarge`] or [`RouteError::TooComplex`] for an answer too
/// big to be one.
pub fn read_route_check(answer: &[u8], line: &Polyline) -> Result<RouteCheck, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    let list = |key: &str| {
        answer
            .get(key)
            .and_then(Value::as_array)
            .ok_or(RouteError::UnknownFormat)
    };
    let edges = list("edges")?;
    if edges.len() > MAX_EDGES {
        return Err(RouteError::TooComplex { limit: MAX_EDGES });
    }
    let edges: Vec<Edge> = edges.iter().map(edge_of).collect();
    let matched = list("matched_points")?;
    let along = samples(line);
    if matched.len() != along.len() {
        return Err(RouteError::UnknownFormat);
    }
    let checked = line.length().get().min(MAX_CHECK_M);
    let faults: Vec<(f64, Fault<'_>)> = along
        .into_iter()
        .zip(matched)
        .map(|(along, point)| (along, fault_of(point, &edges)))
        .collect();
    let kinds = [
        ProblemKind::NoRoad,
        ProblemKind::WrongWay,
        ProblemKind::NotForCars,
    ];
    let mut problems: Vec<RouteProblem> = kinds
        .into_iter()
        .flat_map(|kind| runs_of(line, &faults, kind, checked))
        .collect();
    problems.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    problems.truncate(MAX_PROBLEMS);
    Ok(RouteCheck {
        problems,
        checked: Meters::new(checked),
        one_ways_checked: !edges.iter().any(|edge| edge.unknown_way),
    })
}

/// Where a fix of the stretch leaves the line and where it rejoins it, as distances.
fn fix_span(line: &Polyline, from: Meters, to: Meters) -> (f64, f64) {
    let length = line.length().get();
    // `max` and `min` take the other side over a distance that is not a number, where `clamp`
    // would panic on it.
    let start = (from.get() - FIX_MARGIN_M).max(0.0).min(length);
    let end = (to.get() + FIX_MARGIN_M).max(start).min(length);
    (start, end)
}

/// The two points a route is asked between to fix the stretch.
#[must_use]
pub fn fix_anchors(line: &Polyline, from: Meters, to: Meters) -> (LatLng, LatLng) {
    let (start, end) = fix_span(line, from, to);
    (
        line.point_at(Meters::new(start)),
        line.point_at(Meters::new(end)),
    )
}

/// The line with the stretch between `from` and `to`, and its margins, replaced. The rest of
/// the line is kept as drawn.
///
/// # Errors
/// [`RouteError::Geometry`] when what is left is not a line.
pub fn splice_route(
    line: &Polyline,
    from: Meters,
    to: Meters,
    replacement: &[LatLng],
) -> Result<Polyline, RouteError> {
    let (start, end) = fix_span(line, from, to);
    let length = line.length().get();
    let mut points = Vec::new();
    if start > 0.0 {
        points.extend_from_slice(line.slice(Meters::ZERO, Meters::new(start))?.points());
    }
    points.extend_from_slice(replacement);
    if end < length {
        points.extend_from_slice(line.slice(Meters::new(end), line.length())?.points());
    }
    Ok(Polyline::new(points)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    /// Eastwards on the equator, about 111 m for each thousandth of a degree.
    fn east(degrees: f64) -> Polyline {
        Polyline::new(vec![p(0.0, 0.0), p(0.0, degrees)]).unwrap()
    }

    #[test]
    fn a_stretch_given_as_no_number_is_fixed_from_an_end_of_the_line_and_never_panics() {
        let line = east(0.01);
        let length = line.length().get();

        assert_eq!(
            fix_span(&line, Meters::new(f64::NAN), Meters::new(500.0)).0,
            0.0
        );
        let (start, end) = fix_span(&line, Meters::new(200.0), Meters::new(f64::NAN));
        assert!(start <= end && end <= length);
        let (start, end) = fix_span(&line, Meters::new(f64::INFINITY), Meters::new(0.0));
        assert_eq!((start, end), (length, length));
    }

    const ROAD: &str =
        r#"{"use":"road","traversability":"both","forward":true,"names":["Main Street"]}"#;
    const FOOTWAY: &str = r#"{"use":"footway","traversability":"none","forward":true}"#;
    const AGAINST: &str =
        r#"{"use":"road","traversability":"forward","forward":false,"names":["One Way"]}"#;
    const WITH_IT: &str = r#"{"use":"road","traversability":"backward","forward":false}"#;

    /// An answer for `line` whose point `index` lies on the edge `edge_of` says, or nowhere.
    fn answer(
        line: &Polyline,
        edges: &[&str],
        edge_of: impl Fn(usize) -> Option<usize>,
    ) -> Vec<u8> {
        let points: Vec<String> = (0..samples(line).len())
            .map(|index| match edge_of(index) {
                Some(edge) => format!(
                    r#"{{"type":"matched","edge_index":{edge},"distance_from_trace_point":3.5}}"#
                ),
                None => r#"{"type":"unmatched"}"#.to_owned(),
            })
            .collect();
        format!(
            r#"{{"edges":[{}],"matched_points":[{}]}}"#,
            edges.join(","),
            points.join(",")
        )
        .into_bytes()
    }

    fn read(line: &Polyline, edges: &[&str], at: impl Fn(usize) -> Option<usize>) -> RouteCheck {
        read_route_check(&answer(line, edges, at), line).unwrap()
    }

    fn kinds(check: &RouteCheck) -> Vec<ProblemKind> {
        check.problems.iter().map(|problem| problem.kind).collect()
    }

    #[test]
    fn a_clean_route_has_no_problem() {
        let line = east(0.005);

        let check = read(&line, &[ROAD, WITH_IT], |index| Some(index % 2));

        assert_eq!(check.problems.len(), 0);
        assert!(check.one_ways_checked);
        assert_eq!(check.checked, line.length());
    }

    #[test]
    fn a_footway_stretch_is_found_where_it_is() {
        let line = east(0.005);

        let check = read(&line, &[ROAD, FOOTWAY], |index| {
            Some(usize::from((10..15).contains(&index)))
        });

        assert_eq!(kinds(&check), [ProblemKind::NotForCars]);
        let problem = &check.problems[0];
        assert!((problem.from.get() - 190.0).abs() < 1e-9);
        assert!((problem.to.get() - 290.0).abs() < 1e-9);
        assert!((line.project(problem.at).along.get() - 240.0).abs() < 0.5);
    }

    #[test]
    fn a_one_way_driven_against_is_found_with_its_name() {
        let line = east(0.005);

        let check = read(&line, &[ROAD, AGAINST], |index| {
            Some(usize::from((5..12).contains(&index)))
        });

        assert_eq!(kinds(&check), [ProblemKind::WrongWay]);
        assert_eq!(check.problems[0].road.as_deref(), Some("One Way"));
    }

    #[test]
    fn an_unmatched_stretch_is_no_road_and_a_short_one_is_noise() {
        let line = east(0.005);

        let long = read(&line, &[ROAD], |index| {
            (!(8..14).contains(&index)).then_some(0)
        });
        let short = read(&line, &[ROAD], |index| {
            (!(8..10).contains(&index)).then_some(0)
        });

        assert_eq!(kinds(&long), [ProblemKind::NoRoad]);
        assert_eq!(short.problems.len(), 0);
    }

    #[test]
    fn stretches_of_one_kind_close_together_are_one() {
        let line = east(0.01);
        let off = |index: usize| (5..9).contains(&index) || (10..14).contains(&index) || index > 30;

        let check = read(&line, &[ROAD], |index| (!off(index)).then_some(0));

        assert_eq!(check.problems.len(), 2);
        assert!((check.problems[0].from.get() - 90.0).abs() < 1e-9);
        assert!((check.problems[0].to.get() - 270.0).abs() < 1e-9);
    }

    #[test]
    fn the_list_is_capped() {
        let line = east(0.1);

        let check = read(&line, &[ROAD], |index| (index % 8 >= 3).then_some(0));

        assert_eq!(check.problems.len(), MAX_PROBLEMS);
    }

    #[test]
    fn a_long_route_is_checked_as_far_as_the_service_takes() {
        let line = east(2.0);

        let request = route_check_request(&line);
        let check = read(&line, &[ROAD], |_| Some(0));

        assert_eq!(request.matches(r#""lat""#).count(), 9_501);
        assert!((check.checked.get() - MAX_CHECK_M).abs() < 1e-6);
        assert!(line.length().get() > check.checked.get());
    }

    #[test]
    fn the_request_is_json_that_matches_one_ways_both_ways() {
        let body: Value = serde_json::from_str(&route_check_request(&east(0.001))).unwrap();

        assert_eq!(body["shape"].as_array().unwrap().len(), 7);
        assert_eq!(body["costing_options"]["auto"]["ignore_oneways"], true);
        assert_eq!(body["shape_match"], "map_snap");
    }

    #[test]
    fn a_one_way_with_no_direction_told_is_said_to_be_unchecked() {
        let line = east(0.002);
        let edge = r#"{"use":"road","traversability":"forward"}"#;

        let check = read(&line, &[edge], |_| Some(0));

        assert_eq!(check.problems.len(), 0);
        assert!(!check.one_ways_checked);
    }

    #[test]
    fn what_is_not_an_answer_for_the_line_is_refused() {
        let line = east(0.002);

        assert!(matches!(
            read_route_check(b"{", &line),
            Err(RouteError::Json(_))
        ));
        for answer in [
            r#"{"error_code":171}"#,
            r#"{"edges":[],"matched_points":[]}"#,
        ] {
            assert!(matches!(
                read_route_check(answer.as_bytes(), &line),
                Err(RouteError::UnknownFormat)
            ));
        }
    }

    #[test]
    fn a_splice_replaces_the_stretch_and_keeps_the_rest() {
        let line = east(0.01);
        let detour = [p(0.0, 0.0024), p(0.001, 0.005), p(0.0, 0.0076)];

        let fixed = splice_route(&line, Meters::new(300.0), Meters::new(800.0), &detour).unwrap();

        assert_eq!(fixed.points().first(), line.points().first());
        assert_eq!(fixed.points().last(), line.points().last());
        assert!(fixed.points().contains(&detour[1]));
        assert!(fixed.length().get() > line.length().get());
    }

    #[test]
    fn a_stretch_at_an_end_is_replaced_up_to_that_end() {
        let line = east(0.01);
        let detour = [p(0.001, 0.0), p(0.0, 0.003)];

        let fixed = splice_route(&line, Meters::ZERO, Meters::new(200.0), &detour).unwrap();
        let (start, _) = fix_anchors(&line, Meters::ZERO, Meters::new(200.0));

        assert_eq!(fixed.points().first(), detour.first());
        assert_eq!(start, p(0.0, 0.0));
    }
}
