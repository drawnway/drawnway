//! Checking a drawn or imported route against the map, and fixing one stretch of it.
//!
//! All of it works on the route file, so it needs no loaded route and no lock. The distances
//! are those of the line as driven, the same ones the loaded route has.

use dw_geo::{Meters, Polyline};
use dw_route::{DrawnFile, RouteError, rewritten_gpx};

use crate::{CoreError, Point, RouteOptions};

/// How far a drawn stretch may stray from the line, so a long one does not cross the interface
/// with every point of it.
const STRETCH_TOLERANCE_M: f64 = 3.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ProblemKind {
    NoRoad,
    WrongWay,
    NotForCars,
}

/// One stretch of the route a car cannot follow.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteProblem {
    pub kind: ProblemKind,
    pub from_m: f64,
    pub to_m: f64,
    /// The middle of the stretch.
    pub at: Point,
    pub road: Option<String>,
    /// The part of the line to mark on the map.
    pub stretch: Vec<Point>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteCheck {
    pub problems: Vec<RouteProblem>,
    /// Less than `total_m` for a route too long to be checked whole.
    pub checked_m: f64,
    pub total_m: f64,
    pub one_ways_checked: bool,
}

/// The first line of the file, in the direction it is driven, with the rest of the file.
fn driven(bytes: &[u8], reversed: bool) -> Result<(DrawnFile, Polyline), CoreError> {
    let file = DrawnFile::from_bytes(bytes)?;
    let line = &file.lines.first().ok_or(RouteError::NoLine)?.line;
    let line = if reversed {
        Polyline::new(line.points().iter().rev().copied().collect())
            .map_err(RouteError::Geometry)?
    } else {
        line.clone()
    };
    Ok((file, line))
}

/// The one request that matches the route to the roads of the map.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_check_request(bytes: &[u8], reversed: bool) -> Result<String, CoreError> {
    Ok(dw_route::route_check_request(&driven(bytes, reversed)?.1))
}

/// Reads the answer to [`route_check_request`] for the same file and direction.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file or the answer cannot be read.
#[uniffi::export]
pub fn route_check(bytes: &[u8], reversed: bool, answer: &[u8]) -> Result<RouteCheck, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let check = dw_route::read_route_check(answer, &line)?;
    let problems = check
        .problems
        .into_iter()
        .map(|problem| {
            let stretch = line
                .slice(problem.from, problem.to)
                .map_err(RouteError::Geometry)?;
            Ok(RouteProblem {
                kind: match problem.kind {
                    dw_route::ProblemKind::NoRoad => ProblemKind::NoRoad,
                    dw_route::ProblemKind::WrongWay => ProblemKind::WrongWay,
                    dw_route::ProblemKind::NotForCars => ProblemKind::NotForCars,
                },
                from_m: problem.from.get(),
                to_m: problem.to.get(),
                at: problem.at.into(),
                road: problem.road,
                stretch: stretch
                    .simplified(Meters::new(STRETCH_TOLERANCE_M))
                    .into_iter()
                    .map(Point::from)
                    .collect(),
            })
        })
        .collect::<Result<_, CoreError>>()?;
    Ok(RouteCheck {
        problems,
        checked_m: check.checked.get(),
        total_m: line.length().get(),
        one_ways_checked: check.one_ways_checked,
    })
}

/// The request for a road way around the stretch between `from_m` and `to_m`.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_fix_request(
    bytes: &[u8],
    reversed: bool,
    from_m: f64,
    to_m: f64,
    options: RouteOptions,
) -> Result<String, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let (from, to) = dw_route::fix_anchors(&line, Meters::new(from_m), Meters::new(to_m));
    Ok(dw_route::road_route_request(
        from,
        &[],
        to,
        options.into(),
        &[],
        &[],
    ))
}

/// A new GPX route named `name`: the line with the stretch replaced by the way in the answer
/// to [`route_fix_request`]. The named places of the file are kept, with its stops and, driven
/// as written, the mark of a calculated road route.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file or the answer cannot be read.
#[uniffi::export]
pub fn route_fix(
    bytes: &[u8],
    reversed: bool,
    from_m: f64,
    to_m: f64,
    answer: &[u8],
    name: &str,
) -> Result<Vec<u8>, CoreError> {
    let (mut file, line) = driven(bytes, reversed)?;
    let way = DrawnFile::from_road_route(answer, None)?;
    let way = way.lines.first().ok_or(RouteError::NoLine)?;
    let fixed = dw_route::splice_route(
        &line,
        Meters::new(from_m),
        Meters::new(to_m),
        way.line.points(),
    )?;
    // Stops are read in the order of the file, which is now the order driven.
    if reversed {
        file.waypoints.reverse();
    }
    file.lines.truncate(1);
    if let Some(first) = file.lines.first_mut() {
        first.name = Some(name.to_owned());
        first.line = fixed;
    }
    Ok(rewritten_gpx(&file, bytes, reversed).into_bytes())
}

#[cfg(test)]
mod tests {
    use dw_route::{is_road_route, route_stops};

    use super::*;
    use crate::{RouteStyle, VehicleKind, route_info};

    /// About 556 m eastwards on the equator, with a named place.
    const ROUTE: &[u8] = br#"<gpx version="1.1"><wpt lat="0" lon="0.005"><name>End</name></wpt>
<trk><name>Test</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;

    /// A way from (0, 0) north and back down, in the encoding of the service.
    fn way() -> Vec<u8> {
        br#"{"trip":{"legs":[{"shape":"??_ibE_ibE~hbE_ibE"}]}}"#.to_vec()
    }

    #[test]
    fn a_checked_route_says_where_its_problem_is_and_what_to_mark() {
        let body = route_check_request(ROUTE, false).unwrap();
        let points = body.matches(r#""lat""#).count();
        let matched: Vec<&str> = (0..points)
            .map(|index| {
                if (10..15).contains(&index) {
                    r#"{"type":"unmatched"}"#
                } else {
                    r#"{"type":"matched","edge_index":0}"#
                }
            })
            .collect();
        let answer = format!(
            r#"{{"edges":[{{"use":"road"}}],"matched_points":[{}]}}"#,
            matched.join(",")
        );

        let check = route_check(ROUTE, false, answer.as_bytes()).unwrap();

        assert_eq!(check.problems.len(), 1);
        assert_eq!(check.problems[0].kind, ProblemKind::NoRoad);
        assert_eq!(check.problems[0].stretch.len(), 2);
        assert!((check.checked_m - check.total_m).abs() < 1e-6);
    }

    #[test]
    fn a_fix_is_a_new_route_that_keeps_the_places() {
        let fixed = route_fix(ROUTE, false, 200.0, 300.0, &way(), "Test (fixed)").unwrap();
        let info = route_info(&fixed).unwrap();

        assert_eq!(info.name.as_deref(), Some("Test (fixed)"));
        assert_eq!(info.places.len(), 1);
        assert!(info.length_m > route_info(ROUTE).unwrap().length_m);
    }

    #[test]
    fn a_fix_is_asked_for_with_the_choices_of_the_driver() {
        let options = RouteOptions {
            style: RouteStyle::Shortest,
            avoid_highways: false,
            avoid_tolls: false,
            vehicle_kind: VehicleKind::Car,
            vehicle: None,
        };

        let body = route_fix_request(ROUTE, true, 200.0, 300.0, options).unwrap();

        assert!(body.contains(r#""shortest":true"#));
    }

    #[test]
    fn a_fix_keeps_the_stops_and_that_it_is_a_road_route() {
        let original = br#"<gpx version="1.1" creator="Drawnway road route">
<wpt lat="0" lon="0.002"><name>First</name><type>dw-stop</type></wpt>
<wpt lat="0" lon="0.004"><name>Second</name><type>dw-stop</type></wpt>
<trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;

        let fixed = route_fix(original, false, 200.0, 300.0, &way(), "Fixed").unwrap();

        assert!(is_road_route(&fixed));
        assert_eq!(route_stops(&fixed), route_stops(original));

        let turned = route_fix(original, true, 200.0, 300.0, &way(), "Fixed").unwrap();

        assert!(!is_road_route(&turned));
        let mut backwards = route_stops(original);
        backwards.reverse();
        assert_eq!(route_stops(&turned), backwards);
    }
}
