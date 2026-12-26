//! Checking a route against the map and against what the driver refuses.
//!
//! All of it works on the route file, so it needs no loaded route and no lock. The distances
//! are those of the line as driven, the same ones the loaded route has.

use std::sync::Arc;

use dw_app::{Input, KeptProblem, KeptStretch, step};
use dw_geo::{LatLng, Meters, Polyline, Timestamp};
use dw_route::{
    DrawnFile, LocalTime, MapRules, RoadLimits, RouteError, check_route, closures_in_tiles,
    map_rules_query, read_map_rules, rewritten_gpx, road_tiles, road_tiles_in_box,
};

use crate::refused::{RefusedEntry, list_of};
use crate::{Core, CoreError, Point, RoadTile, RouteOptions, State};

/// How far a drawn stretch may stray from the line, so a long one does not cross the interface
/// with every point of it.
const STRETCH_TOLERANCE_M: f64 = 3.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ProblemKind {
    NoRoad,
    WrongWay,
    NotForCars,
    /// The route makes a turn the map bans.
    BannedTurn,
    /// The road is closed to cars at this hour, and open at others.
    ClosedNow,
    /// The vehicle is taller than what the map says fits.
    LowBridge,
    /// The vehicle is wider than what the map says fits.
    NarrowRoad,
    /// The vehicle is heavier than the road or bridge takes.
    WeakRoad,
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

#[expect(
    clippy::struct_excessive_bools,
    reason = "each says on its own whether one thing was looked for"
)]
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
    /// Whether banned turns were looked for.
    #[uniffi(default = false)]
    pub turns_checked: bool,
    /// Whether roads that close at some hours were looked for.
    #[uniffi(default = false)]
    pub hours_checked: bool,
    /// Whether the limits of the map were held against the size of this vehicle. False also
    /// with no size given.
    #[uniffi(default = false)]
    pub size_checked: bool,
    /// Turns on the route that are banned at some hours only, and are not listed.
    #[uniffi(default = 0)]
    pub timed_turns: u32,
    /// The streets on the route that close at other hours than this one.
    #[uniffi(default = [])]
    pub closing_later: Vec<String>,
    /// Streets that close at times that cannot be read, such as winter or snow.
    #[uniffi(default = [])]
    pub closing_unread: Vec<String>,
    /// Bridges over the route with no height in the map.
    #[uniffi(default = 0)]
    pub unmeasured_bridges: u32,
    /// Whether a road or a turn of the route closes at some hours, so that this holds for a while.
    #[uniffi(default = false)]
    pub changes_with_the_hour: bool,
}

/// A stretch of the route with a problem that the driver drives anyway.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct WarnedStretch {
    pub from_m: f64,
    pub to_m: f64,
    pub kind: ProblemKind,
}

impl From<WarnedStretch> for KeptStretch {
    fn from(stretch: WarnedStretch) -> Self {
        let problem = match stretch.kind {
            ProblemKind::NoRoad => KeptProblem::NoRoad,
            ProblemKind::WrongWay => KeptProblem::WrongWay,
            ProblemKind::NotForCars | ProblemKind::ClosedNow => KeptProblem::NotForCars,
            ProblemKind::BannedTurn => KeptProblem::BannedTurn,
            ProblemKind::LowBridge => KeptProblem::LowBridge,
            ProblemKind::NarrowRoad => KeptProblem::NarrowRoad,
            ProblemKind::WeakRoad => KeptProblem::WeakRoad,
            ProblemKind::RefusedStreet | ProblemKind::RefusedSpot | ProblemKind::RefusedArea => {
                KeptProblem::Refused
            }
        };
        Self {
            from: Meters::new(stretch.from_m),
            to: Meters::new(stretch.to_m),
            problem,
        }
    }
}

impl State {
    /// Hands the stretches to warn of to a trip that follows the loaded route.
    pub(crate) fn follow_kept(&mut self, now_ms: u64) {
        let driving = self.route.as_ref().is_some_and(|route| {
            self.model
                .trip()
                .is_some_and(|trip| Arc::ptr_eq(trip.route(), route))
        });
        if driving {
            // Nothing is said from this alone.
            step(
                &mut self.model,
                Input::SetKeptStretches(Arc::clone(&self.kept)),
                Timestamp::new(now_ms),
            );
        }
    }
}

#[uniffi::export]
impl Core {
    /// The stretches of the route of a `load` to say before they are reached, in place of those
    /// given before. Also on a trip under way. Nothing for a route no longer loaded.
    pub fn set_warned_stretches(&self, load: u64, stretches: Vec<WarnedStretch>, now_ms: u64) {
        let mut state = self.lock();
        if state.load == load {
            state.kept = stretches.into_iter().map(KeptStretch::from).collect();
            state.follow_kept(now_ms);
        }
    }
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
        turns_checked: false,
        hours_checked: false,
        size_checked: false,
        timed_turns: 0,
        closing_later: Vec::new(),
        closing_unread: Vec::new(),
        unmeasured_bridges: 0,
        changes_with_the_hour: false,
    })
}

/// What to ask the map service about the turns and the limits of size along the route.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_rules_query(
    bytes: &[u8],
    reversed: bool,
    options: RouteOptions,
) -> Result<String, CoreError> {
    Ok(map_rules_query(&driven(bytes, reversed)?.1, options.into()))
}

/// Reads the answer to [`route_rules_query`] into the text to keep beside the route.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file or the answer cannot be read.
#[uniffi::export]
pub fn route_rules_kept(
    bytes: &[u8],
    reversed: bool,
    answer: &[u8],
    options: RouteOptions,
) -> Result<String, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let options = dw_route::RouteOptions::from(options);
    Ok(read_map_rules(answer, &line, options)?.to_kept(&line, options))
}

/// The moment where `line` starts, for the hours of its roads.
fn time_on(line: &Polyline, now_ms: i64, utc_offset_min: i16) -> LocalTime {
    let start = line.point_at(Meters::ZERO);
    LocalTime::at(start, now_ms, utc_offset_min)
}

/// `check` with what [`route_rules_kept`] wrote added to it, for a car that is there at `now_ms`
/// since 1970 UTC, on a clock that is `utc_offset_min` ahead of UTC. What was kept of another line, or
/// damaged, leaves the check as it was: turns and limits are then not checked. With `newer_hours` the
/// roads that close at some hours are left out, for [`route_check_with_hours`] to add.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[expect(
    clippy::too_many_arguments,
    reason = "each is a thing the platform knows by itself"
)]
#[uniffi::export]
pub fn route_check_with_rules(
    bytes: &[u8],
    reversed: bool,
    check: RouteCheck,
    kept: &str,
    options: RouteOptions,
    now_ms: i64,
    utc_offset_min: i16,
    newer_hours: bool,
) -> Result<RouteCheck, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let Ok(rules) = MapRules::from_kept(kept, &line, options.into()) else {
        return Ok(check);
    };
    let rules = if newer_hours {
        rules.without_closed_roads()
    } else {
        rules
    };
    let mut check = check;
    let now = time_on(&line, now_ms, utc_offset_min);
    let closed = rules.closed_at(&line, now);
    check.problems.extend(problems_on(&line, closed)?);
    check.closing_later = rules.closing_later(now);
    check.closing_unread.clone_from(&rules.unread);
    check.changes_with_the_hour |= rules.change_with_the_hour();
    check.timed_turns = rules.turns_at_other_hours(now);
    check.problems.extend(problems_on(&line, rules.problems)?);
    check.problems.sort_by(|a, b| a.from_m.total_cmp(&b.from_m));
    check.turns_checked = true;
    check.hours_checked = !newer_hours;
    check.size_checked = rules.size_checked;
    check.unmeasured_bridges = rules.unmeasured_bridges;
    Ok(check)
}

/// The files of closed roads that a route file runs through, for [`route_check_with_hours`].
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_hours_tiles(bytes: &[u8], reversed: bool) -> Result<Vec<RoadTile>, CoreError> {
    let tiles = road_tiles(&driven(bytes, reversed)?.1);
    Ok(tiles.into_iter().map(RoadTile::from).collect())
}

/// The files of closed roads of use inside a box, to keep them for when there is no network.
///
/// # Errors
/// [`CoreError::BadPlace`] when a corner is not on Earth.
#[uniffi::export]
pub fn hours_tiles_in_box(one: Point, other: Point) -> Result<Vec<RoadTile>, CoreError> {
    let corner = |at: Point| LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace);
    let tiles = road_tiles_in_box(corner(one)?, corner(other)?);
    Ok(tiles.into_iter().map(RoadTile::from).collect())
}

/// `check` with the roads of `files` that are closed at `now_ms` since 1970 UTC, on a clock
/// that is `utc_offset_min` ahead of UTC. They are written every week, so they take the place of the closures that were
/// kept beside the route when it was first asked about.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the route or one of the files cannot be read.
#[expect(
    clippy::needless_pass_by_value,
    reason = "the binding hands a list over by value"
)]
#[uniffi::export]
pub fn route_check_with_hours(
    bytes: &[u8],
    reversed: bool,
    check: RouteCheck,
    files: Vec<Vec<u8>>,
    options: RouteOptions,
    now_ms: i64,
    utc_offset_min: i16,
) -> Result<RouteCheck, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let files: Vec<&[u8]> = files.iter().map(Vec::as_slice).collect();
    let rules = closures_in_tiles(&files, &line, options.into())?;
    let mut check = check;
    check
        .problems
        .retain(|problem| problem.kind != ProblemKind::ClosedNow);
    let now = time_on(&line, now_ms, utc_offset_min);
    let closed = rules.closed_at(&line, now);
    check.problems.extend(problems_on(&line, closed)?);
    check.problems.sort_by(|a, b| a.from_m.total_cmp(&b.from_m));
    check.closing_later = rules.closing_later(now);
    check.changes_with_the_hour |= rules.change_with_the_hour();
    check.closing_unread = rules.unread;
    check.hours_checked = true;
    Ok(check)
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
            dw_route::ProblemKind::BannedTurn => Self::BannedTurn,
            dw_route::ProblemKind::ClosedNow => Self::ClosedNow,
            dw_route::ProblemKind::LowBridge => Self::LowBridge,
            dw_route::ProblemKind::NarrowRoad => Self::NarrowRoad,
            dw_route::ProblemKind::WeakRoad => Self::WeakRoad,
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
            ProblemKind::BannedTurn => Self::BannedTurn,
            ProblemKind::ClosedNow => Self::ClosedNow,
            ProblemKind::LowBridge => Self::LowBridge,
            ProblemKind::NarrowRoad => Self::NarrowRoad,
            ProblemKind::WeakRoad => Self::WeakRoad,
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

    /// The road under [`ROUTE`], closed on Sundays from 7 to 17.
    const CLOSED: &str = r#"{"elements":[{"type":"way","id":1,"tags":{"name":"Main Street",
"motor_vehicle:conditional":"no @ (Su 07:00-17:00)"},"geometry":[{"lat":0,"lon":0},{"lat":0,"lon":0.005}]}]}"#;

    fn car() -> RouteOptions {
        RouteOptions {
            style: crate::RouteStyle::Fastest,
            avoid_highways: false,
            avoid_tolls: false,
            vehicle_kind: crate::VehicleKind::Car,
            vehicle: None,
            avoid_ferries: false,
            avoid_unpaved: false,
            curves: None,
            aboard: 1,
        }
    }

    #[test]
    fn a_road_that_was_turned_round_in_the_kept_rules_is_left_to_the_newer_files() {
        let turned = CLOSED.replace(
            r#""motor_vehicle:conditional":"no @"#,
            r#""oneway:conditional":"-1 @"#,
        );
        let rules = route_rules_kept(ROUTE, false, turned.as_bytes(), car()).unwrap();
        let kinds = |newer_hours: bool| {
            let check = route_check_kept(ROUTE, false, None, Vec::new()).unwrap();
            let sunday = (20_814 * 1_440 + 660) * 60_000;
            let check =
                route_check_with_rules(ROUTE, false, check, &rules, car(), sunday, 0, newer_hours)
                    .unwrap();
            assert_eq!(check.hours_checked, !newer_hours);
            check
                .problems
                .iter()
                .map(|problem| problem.kind)
                .collect::<Vec<_>>()
        };
        assert_eq!(kinds(false), [ProblemKind::WrongWay]);
        assert_eq!(kinds(true), []);
    }

    #[test]
    fn a_road_closed_at_this_hour_is_found_with_nothing_asked_of_the_map() {
        let kept = route_check_kept(ROUTE, false, None, Vec::new()).unwrap();
        assert!(!kept.hours_checked);
        let at = |day: i32, files: &[&str], check: &RouteCheck| {
            let files = files.iter().map(|file| file.as_bytes().to_vec()).collect();
            route_check_with_hours(
                ROUTE,
                false,
                check.clone(),
                files,
                car(),
                (i64::from(day) * 1_440 + 660) * 60_000,
                0,
            )
        };

        let sunday = at(20_814, &[CLOSED], &kept).unwrap();
        assert!(sunday.hours_checked && !sunday.turns_checked);
        assert_eq!(sunday.problems.len(), 1);
        assert_eq!(sunday.problems[0].kind, ProblemKind::ClosedNow);
        assert_eq!(sunday.problems[0].road.as_deref(), Some("Main Street"));

        // The fresh files take the place of what was known before.
        let monday = at(20_815, &[CLOSED], &sunday).unwrap();
        assert_eq!(monday.problems, []);
        assert_eq!(monday.closing_later, ["Main Street"]);
        let opened = at(20_814, &[], &sunday).unwrap();
        assert!(opened.problems.is_empty() && opened.closing_later.is_empty());

        // A road with no name cannot be told of, and closes all the same.
        assert!(monday.changes_with_the_hour && !kept.changes_with_the_hour);
        let unnamed = CLOSED.replace(r#""name":"Main Street","#, "");
        let shut = at(20_814, &[&unnamed], &kept).unwrap();
        assert_eq!(shut.problems.len(), 1);
        assert_eq!(shut.problems[0].kind, ProblemKind::ClosedNow);
        assert_eq!(shut.problems[0].road, None);
        let unnamed = at(20_815, &[&unnamed], &kept).unwrap();
        assert!(unnamed.closing_later.is_empty() && unnamed.changes_with_the_hour);
        assert_eq!(unnamed.problems, []);

        let dusk = CLOSED.replace("Su 07:00-17:00", "dusk-dawn");
        let dusk = at(20_814, &[&dusk], &kept).unwrap();
        assert_eq!(dusk.closing_unread, ["Main Street"]);
        assert_eq!(dusk.problems, []);

        assert!(at(20_814, &["<html>"], &kept).is_err());
    }

    #[test]
    fn the_tiles_of_a_box_hold_those_in_the_middle_of_it() {
        let point = |lat, lng| Point { lat, lng };
        let tiles = hours_tiles_in_box(point(10.0, -10.0), point(-10.0, 10.0)).unwrap();
        let middle = &route_hours_tiles(ROUTE, false).unwrap()[0];
        assert!(
            tiles
                .iter()
                .any(|tile| (tile.x, tile.y) == (middle.x, middle.y))
        );
        assert!(tiles.len() > 4);
    }
}
