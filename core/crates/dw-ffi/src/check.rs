//! Checking a route against the map and against what the driver refuses.
//!
//! All of it works on the route file, so it needs no loaded route and no lock. The distances
//! are those of the line as driven, the same ones the loaded route has.

use dw_geo::{Meters, Polyline};
use dw_route::{DrawnFile, RoadLimits, RouteError, check_route, rewritten_gpx};

use crate::refused::{RefusedEntry, list_of};
use crate::{CoreError, Point};

/// How far a drawn stretch may stray from the line, so a long one does not cross the interface
/// with every point of it.
const STRETCH_TOLERANCE_M: f64 = 3.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ProblemKind {
    NoRoad,
    WrongWay,
    NotForCars,
    /// The route runs along a street the driver refuses.
    RefusedStreet,
    /// The route passes a spot the driver refuses.
    RefusedSpot,
    /// The route enters an area the driver refuses.
    RefusedArea,
}

/// One stretch of the route a car cannot follow, or the driver does not want to.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteProblem {
    pub kind: ProblemKind,
    pub from_m: f64,
    pub to_m: f64,
    /// The middle of the stretch.
    pub at: Point,
    /// The road, or the name of what the driver refuses.
    pub road: Option<String>,
    /// The part of the line to mark on the map.
    pub stretch: Vec<Point>,
    /// The id of the entry of the list of refused places this is about.
    #[uniffi(default = None)]
    pub refused: Option<u32>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteCheck {
    pub problems: Vec<RouteProblem>,
    /// Less than `total_m` for a route too long to be checked whole.
    pub checked_m: f64,
    pub total_m: f64,
    pub one_ways_checked: bool,
    /// False when nothing is known of the roads under the route: no road, one-way street or
    /// refused street was looked for, only refused spots and areas. No problem is then not a
    /// clean route.
    #[uniffi(default = true)]
    pub roads_checked: bool,
}

/// The first line of the file, in the direction it is driven, with the rest of the file.
pub(crate) fn driven(bytes: &[u8], reversed: bool) -> Result<(DrawnFile, Polyline), CoreError> {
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

/// The requests that match the route to the roads of the map: more than one for a long route.
/// Their answers go through [`joined_answers`].
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_check_requests(bytes: &[u8], reversed: bool) -> Result<Vec<String>, CoreError> {
    Ok(dw_route::route_check_requests(&driven(bytes, reversed)?.1))
}

/// Makes the answers to all the requests about one route, in their order, the one answer that
/// [`route_check`] and [`Core::take_road_limits`](crate::Core::take_road_limits) read.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when one of them is not an answer about its part of the route.
#[uniffi::export]
pub fn joined_answers(answers: Vec<Vec<u8>>) -> Result<Vec<u8>, CoreError> {
    Ok(dw_route::joined_answers(answers)?)
}

/// Reads the answer to [`route_check_requests`] for the same file and direction, and holds the
/// route against what the driver refuses.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file or the answer cannot be read, and
/// [`CoreError::BadPlace`] when `refused` is not a list the core gave.
#[uniffi::export]
pub fn route_check(
    bytes: &[u8],
    reversed: bool,
    answer: &[u8],
    refused: Vec<RefusedEntry>,
) -> Result<RouteCheck, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let refused = list_of(refused).map_err(|_| CoreError::BadPlace)?;
    let roads = dw_route::read_driven_roads(answer, &line)?;
    checked(&line, check_route(&line, Some(&roads), &refused))
}

/// The check of a route with what is on the device alone: `limits` is what was kept of its
/// speed limits, which holds the roads under it too. Without them, or with those of another
/// route or an older version, only the refused spots and areas are looked for, and
/// `roads_checked` is false.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read, and [`CoreError::BadPlace`] when
/// `refused` is not a list the core gave.
#[uniffi::export]
pub fn route_check_kept(
    bytes: &[u8],
    reversed: bool,
    limits: Option<Vec<u8>>,
    refused: Vec<RefusedEntry>,
) -> Result<RouteCheck, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let refused = list_of(refused).map_err(|_| CoreError::BadPlace)?;
    let limits = limits.and_then(|kept| RoadLimits::from_bytes(&kept, &line).ok());
    let roads = limits.as_ref().and_then(RoadLimits::driven_roads);
    checked(&line, check_route(&line, roads, &refused))
}

fn checked(line: &Polyline, check: dw_route::RouteCheck) -> Result<RouteCheck, CoreError> {
    Ok(RouteCheck {
        problems: problems_on(line, check.problems)?,
        checked_m: check.checked.get(),
        total_m: line.length().get(),
        one_ways_checked: check.one_ways_checked,
        roads_checked: check.roads_checked,
    })
}

/// The problems of a line, each with its part of the line.
pub(crate) fn problems_on(
    line: &Polyline,
    problems: Vec<dw_route::RouteProblem>,
) -> Result<Vec<RouteProblem>, CoreError> {
    problems
        .into_iter()
        .map(|problem| {
            let stretch = line
                .slice(problem.from, problem.to)
                .map_err(RouteError::Geometry)?;
            Ok(RouteProblem {
                kind: problem.kind.into(),
                from_m: problem.from.get(),
                to_m: problem.to.get(),
                at: problem.at.into(),
                road: problem.road,
                stretch: stretch
                    .simplified(Meters::new(STRETCH_TOLERANCE_M))
                    .into_iter()
                    .map(Point::from)
                    .collect(),
                refused: problem.refused,
            })
        })
        .collect()
}

impl From<dw_route::ProblemKind> for ProblemKind {
    fn from(kind: dw_route::ProblemKind) -> Self {
        match kind {
            dw_route::ProblemKind::NoRoad => Self::NoRoad,
            dw_route::ProblemKind::WrongWay => Self::WrongWay,
            dw_route::ProblemKind::NotForCars => Self::NotForCars,
            dw_route::ProblemKind::RefusedStreet => Self::RefusedStreet,
            dw_route::ProblemKind::RefusedSpot => Self::RefusedSpot,
            dw_route::ProblemKind::RefusedArea => Self::RefusedArea,
        }
    }
}

impl From<ProblemKind> for dw_route::ProblemKind {
    fn from(kind: ProblemKind) -> Self {
        match kind {
            ProblemKind::NoRoad => Self::NoRoad,
            ProblemKind::WrongWay => Self::WrongWay,
            ProblemKind::NotForCars => Self::NotForCars,
            ProblemKind::RefusedStreet => Self::RefusedStreet,
            ProblemKind::RefusedSpot => Self::RefusedSpot,
            ProblemKind::RefusedArea => Self::RefusedArea,
        }
    }
}

/// The file of `bytes` with another line, driven as `reversed` says, and another name.
pub(crate) fn file_with(
    mut file: DrawnFile,
    line: Polyline,
    bytes: &[u8],
    reversed: bool,
    name: &str,
) -> Result<Vec<u8>, CoreError> {
    // Stops are read in the order of the file, which is now the order driven.
    if reversed {
        file.waypoints.reverse();
    }
    file.lines.truncate(1);
    if let Some(first) = file.lines.first_mut() {
        first.name = Some(name.to_owned());
        first.line = line;
    }
    Ok(rewritten_gpx(&file, bytes, reversed)?.into_bytes())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::refused::RefusedPlace;

    /// About 556 m eastwards on the equator, with a named place.
    const ROUTE: &[u8] = br#"<gpx version="1.1"><wpt lat="0" lon="0.005"><name>End</name></wpt>
<trk><name>Test</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;

    #[test]
    fn a_checked_route_says_where_its_problem_is_and_what_to_mark() {
        let body = route_check_requests(ROUTE, false).unwrap().remove(0);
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

        let check = route_check(ROUTE, false, answer.as_bytes(), Vec::new()).unwrap();

        assert_eq!(check.problems.len(), 1);
        assert_eq!(check.problems[0].kind, ProblemKind::NoRoad);
        assert_eq!(check.problems[0].stretch.len(), 2);
        assert!((check.checked_m - check.total_m).abs() < 1e-6);
    }

    #[test]
    fn with_nothing_kept_of_the_roads_only_spots_and_areas_are_checked() {
        let spot = RefusedEntry {
            id: 7,
            name: Some("Bridge".to_owned()),
            enabled: true,
            place: RefusedPlace::Spot {
                point: Point {
                    lat: 0.0,
                    lng: 0.002,
                },
            },
            hours: None,
        };

        for limits in [None, Some(b"damaged".to_vec())] {
            let check = route_check_kept(ROUTE, false, limits, vec![spot.clone()]).unwrap();

            assert!(!check.roads_checked && !check.one_ways_checked);
            assert_eq!(check.problems.len(), 1);
            assert_eq!(check.problems[0].kind, ProblemKind::RefusedSpot);
            assert_eq!(check.problems[0].refused, Some(7));
            assert_eq!(check.problems[0].road.as_deref(), Some("Bridge"));
        }
    }
}
