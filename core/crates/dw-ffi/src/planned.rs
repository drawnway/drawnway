//! A route planned point by point: its file, a better order for its stops, a round trip, and
//! how it climbs.

use dw_geo::{Bearing, LatLng, Meters, Polyline, Seconds};

use crate::{CoreError, Point};

/// A point of a plan.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlanPoint {
    pub point: Point,
    pub name: Option<String>,
    /// A place to halt at. Any other point only pulls the line its way.
    pub stop: bool,
}

/// How the line goes from one point of a plan to the next.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PlanLegKind {
    Road,
    Straight,
    ByHand,
}

/// The line between two points of a plan, both included.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlanLeg {
    pub kind: PlanLegKind,
    pub locked: bool,
    pub line: Vec<Point>,
    /// How long it takes to drive, where a route service told.
    #[uniffi(default = None)]
    pub time_s: Option<f64>,
}

/// A planned route: one leg less than points.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PlannedRoute {
    pub name: Option<String>,
    pub points: Vec<PlanPoint>,
    pub legs: Vec<PlanLeg>,
}

/// Where the tour of the stops ends.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TourEnd {
    Last,
    Any,
    Start,
}

/// How high the road is at a distance along the route, both in meters.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct HeightAt {
    pub at_m: f64,
    pub height_m: f64,
}

/// The heights along a route, and how much it goes up and down in all, in meters.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteHeights {
    pub along: Vec<HeightAt>,
    pub up_m: f64,
    pub down_m: f64,
}

fn place(point: Point) -> Result<LatLng, CoreError> {
    LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace)
}

fn places(points: Vec<Point>) -> Result<Vec<LatLng>, CoreError> {
    points.into_iter().map(place).collect()
}

/// The most points a plan may have.
#[uniffi::export]
#[must_use]
pub fn plan_max_points() -> u32 {
    u32::try_from(dw_route::MAX_PLAN_POINTS).unwrap_or(u32::MAX)
}

/// The route file of a plan. The notes of `before`, the file it was opened from, are kept.
///
/// # Errors
/// [`CoreError::BadPlace`] for a point not on Earth, [`CoreError::BadRouteFile`] when the legs
/// do not fit the points or the file would be too large to open.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "an optional buffer can only cross the bridge as an owned one"
)]
pub fn planned_route_file(
    plan: PlannedRoute,
    before: Option<Vec<u8>>,
) -> Result<Vec<u8>, CoreError> {
    let points = plan
        .points
        .into_iter()
        .map(|it| {
            Ok(dw_route::PlanPoint {
                position: place(it.point)?,
                name: it.name,
                stop: it.stop,
            })
        })
        .collect::<Result<Vec<_>, CoreError>>()?;
    let legs = plan
        .legs
        .into_iter()
        .map(|leg| {
            Ok(dw_route::PlanLeg {
                kind: match leg.kind {
                    PlanLegKind::Road => dw_route::PlanLegKind::Road,
                    PlanLegKind::Straight => dw_route::PlanLegKind::Straight,
                    PlanLegKind::ByHand => dw_route::PlanLegKind::ByHand,
                },
                locked: leg.locked,
                line: places(leg.line)?,
                time: leg.time_s.map(Seconds::new),
            })
        })
        .collect::<Result<Vec<_>, CoreError>>()?;
    let plan = dw_route::PlannedRoute {
        name: plan.name,
        points,
        legs,
    };
    Ok(dw_route::planned_gpx(&plan, before.as_deref())?.into_bytes())
}

/// The plan a route file was made from, to change it. Absent for any other file.
#[uniffi::export]
#[must_use]
pub fn read_planned_route(bytes: &[u8]) -> Option<PlannedRoute> {
    let plan = dw_route::planned_route(bytes)?;
    let points = plan
        .points
        .into_iter()
        .map(|it| PlanPoint {
            point: it.position.into(),
            name: it.name,
            stop: it.stop,
        })
        .collect();
    let legs = plan
        .legs
        .into_iter()
        .map(|leg| PlanLeg {
            kind: match leg.kind {
                dw_route::PlanLegKind::Road => PlanLegKind::Road,
                dw_route::PlanLegKind::Straight => PlanLegKind::Straight,
                dw_route::PlanLegKind::ByHand => PlanLegKind::ByHand,
            },
            locked: leg.locked,
            line: leg.line.into_iter().map(Point::from).collect(),
            time_s: leg.time.map(Seconds::get),
        })
        .collect();
    Some(PlannedRoute {
        name: plan.name,
        points,
        legs,
    })
}

/// The order to visit the places in for a short way, as their positions in the list. The first
/// stays first. It is told by the distance over the ground, so it is an offer.
///
/// # Errors
/// [`CoreError::BadPlace`] for a point not on Earth.
#[uniffi::export]
pub fn plan_order(points: Vec<Point>, end: TourEnd) -> Result<Vec<u32>, CoreError> {
    let end = match end {
        TourEnd::Last => dw_route::TourEnd::Last,
        TourEnd::Any => dw_route::TourEnd::Any,
        TourEnd::Start => dw_route::TourEnd::Start,
    };
    Ok(dw_route::tour_order(&places(points)?, end)
        .into_iter()
        .filter_map(|index| u32::try_from(index).ok())
        .collect())
}

/// The points to pass through for a drive of about `length_m` that leaves toward `bearing_deg`
/// and comes back to its start.
///
/// # Errors
/// [`CoreError::BadPlace`] for a start not on Earth, or a length or bearing that is no number.
#[uniffi::export]
pub fn round_trip_points(
    start: Point,
    length_m: f64,
    bearing_deg: f64,
) -> Result<Vec<Point>, CoreError> {
    if !length_m.is_finite() || !bearing_deg.is_finite() {
        return Err(CoreError::BadPlace);
    }
    let points = dw_route::round_trip(
        place(start)?,
        Meters::new(length_m),
        Bearing::new(bearing_deg),
    );
    Ok(points.map(Point::from).to_vec())
}

/// The body of the request for the heights along a line. [`route_heights`] reads the answer.
///
/// # Errors
/// [`CoreError::BadPlace`] when the points make no line.
#[uniffi::export]
pub fn heights_request(line: Vec<Point>) -> Result<String, CoreError> {
    let line = Polyline::new(places(line)?).map_err(|_| CoreError::BadPlace)?;
    Ok(dw_route::heights_request(&line))
}

/// The heights in the answer of the route service.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when it holds none.
#[uniffi::export]
pub fn route_heights(answer: &[u8]) -> Result<RouteHeights, CoreError> {
    let heights = dw_route::heights(answer)?;
    Ok(RouteHeights {
        along: heights
            .along
            .iter()
            .map(|it| HeightAt {
                at_m: it.at.get(),
                height_m: it.height.get(),
            })
            .collect(),
        up_m: heights.up.get(),
        down_m: heights.down.get(),
    })
}

/// The place where a planned route is joined on the way.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteJoin {
    /// The leg joined, by its place in the route.
    pub leg: u32,
    /// What is left of that leg, from the place joined on.
    pub rest: Vec<Point>,
    pub skipped_m: f64,
}

/// Where a driver at `from`, who is not at the start of a route of these `legs`, comes into it:
/// its nearest point, the first time it passes there. None where that is its start or its end.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth.
#[uniffi::export]
pub fn route_join(legs: Vec<Vec<Point>>, from: Point) -> Result<Option<RouteJoin>, CoreError> {
    let place = |point: Point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace);
    let legs = legs
        .into_iter()
        .map(|leg| leg.into_iter().map(place).collect())
        .collect::<Result<Vec<Vec<_>>, _>>()?;
    Ok(dw_route::join_line(&legs, place(from)?).and_then(|join| {
        Some(RouteJoin {
            leg: u32::try_from(join.leg).ok()?,
            rest: join.rest.into_iter().map(Point::from).collect(),
            skipped_m: join.skipped.get(),
        })
    }))
}

#[cfg(test)]
mod tests {
    use super::*;

    const A: Point = Point { lat: 0.0, lng: 0.0 };
    const B: Point = Point {
        lat: 0.0,
        lng: 0.01,
    };

    fn plan(to: Point) -> PlannedRoute {
        let point = |point| PlanPoint {
            point,
            name: None,
            stop: true,
        };
        PlannedRoute {
            name: Some("Loop".to_owned()),
            points: vec![point(A), point(to)],
            legs: vec![PlanLeg {
                kind: PlanLegKind::ByHand,
                locked: true,
                line: vec![A, to],
                time_s: Some(60.0),
            }],
        }
    }

    #[test]
    fn a_plan_crosses_to_a_file_and_back() {
        let file = planned_route_file(plan(B), None).unwrap();
        assert_eq!(read_planned_route(&file), Some(plan(B)));
        assert_eq!(read_planned_route(b"<gpx/>"), None);
    }

    #[test]
    fn a_point_off_the_earth_is_refused_everywhere() {
        let off = Point {
            lat: 91.0,
            lng: 0.0,
        };
        assert!(matches!(
            planned_route_file(plan(off), None),
            Err(CoreError::BadPlace)
        ));
        assert!(plan_order(vec![A, off], TourEnd::Any).is_err());
        assert!(round_trip_points(off, 1_000.0, 0.0).is_err());
        assert!(round_trip_points(A, f64::NAN, 0.0).is_err());
        assert!(heights_request(vec![A]).is_err());
    }
}
