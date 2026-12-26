//! Roads that close at some hours, read from files published for the app: one for each tile of
//! the roadside data that has any. A file is `{"elements":[...]}`, the ways in the form the map
//! service answers in. They tell of a closure where no service can be asked, and on a drive with
//! no route.

use std::collections::HashSet;

use dw_geo::{Bearing, LatLng, Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::conditional::{LocalTime, TimedAccess};
use crate::map_rules::{MapRules, closing_hours, closures_along, modes, size_of};
use crate::provider::{AROUND_M, cell, cells_beside};
use crate::request::RouteOptions;
use crate::way_match::geometry_of;
use crate::xml::{check_size, clean_name};

/// Points of a closed road are no farther apart than this: one always lies a moment ahead.
const STEP_M: f64 = 25.0;
/// A tile is 313 km wide at most, and no road in it that closes is longer. Of one between two far
/// points only so much is read.
const MAX_ROAD_M: f64 = 500_000.0;
/// Roads read of one set of files. A tile of the densest cities has a few thousand.
const MAX_ROADS: usize = 50_000;
/// Points kept of the roads around a vehicle.
const MAX_POINTS: usize = 20_000;

/// A place on a road that closes, and the way a vehicle would drive on from there.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ClosedPoint {
    pub at: LatLng,
    pub onwards: Bearing,
}

/// A road that closes at some hours, one way along it.
#[derive(Debug, Clone, PartialEq)]
pub struct ClosedRoad {
    /// Of the way of the map. Its two directions have the same.
    pub id: u64,
    /// Whether this is the direction against the order of its points.
    pub back: bool,
    pub name: Option<String>,
    pub points: Vec<ClosedPoint>,
    hours: TimedAccess,
}

impl ClosedRoad {
    #[must_use]
    pub fn is_closed(&self, at: LocalTime) -> bool {
        self.hours.is_closed(at)
    }
}

/// The roads of the files, each once: one that crosses into another tile is in both.
fn roads_of(tiles: &[&[u8]]) -> Result<Vec<Value>, RouteError> {
    let mut seen = HashSet::new();
    let mut roads = Vec::new();
    for tile in tiles {
        check_size(tile)?;
        let mut file: Value =
            serde_json::from_slice(tile).map_err(|error| RouteError::Json(Box::new(error)))?;
        let Some(Value::Array(ways)) = file.get_mut("elements").map(Value::take) else {
            return Err(RouteError::UnknownFormat);
        };
        let left = MAX_ROADS.saturating_sub(roads.len());
        roads.extend(
            ways.into_iter()
                .filter(|way| {
                    let id = way.get("id").and_then(Value::as_u64);
                    id.is_some_and(|id| seen.insert(id))
                })
                .take(left),
        );
    }
    Ok(roads)
}

/// The box around some cells of the map, by latitude and longitude.
#[derive(Clone, Copy)]
struct Cells {
    low: (i32, i32),
    high: (i32, i32),
}

impl Cells {
    /// With no cell it meets no other.
    fn of(cells: impl Iterator<Item = (i32, i32)>) -> Self {
        let none = Self {
            low: (i32::MAX, i32::MAX),
            high: (i32::MIN, i32::MIN),
        };
        cells.fold(none, |all, (lat, lng)| Self {
            low: (all.low.0.min(lat), all.low.1.min(lng)),
            high: (all.high.0.max(lat), all.high.1.max(lng)),
        })
    }

    const fn meets(&self, other: &Self) -> bool {
        self.low.0 <= other.high.0
            && other.low.0 <= self.high.0
            && self.low.1 <= other.high.1
            && other.low.1 <= self.high.1
    }
}

/// The rules of `line` that are about roads that close at some hours, and no others.
///
/// # Errors
/// [`RouteError::Json`] and [`RouteError::UnknownFormat`] for a file that is not one of closed
/// roads, and the size errors of any file.
pub fn closures_in_tiles(
    tiles: &[&[u8]],
    line: &Polyline,
    options: RouteOptions,
) -> Result<MapRules, RouteError> {
    let near = cells_beside(line);
    let roads = roads_of(tiles)?;
    // Most roads of a tile are nowhere near the line, and told apart by the box around their points. Only
    // the others are looked at step by step.
    let around = Cells::of(near.iter().copied());
    let beside = roads.iter().filter(|way| {
        geometry_of(way).is_some_and(|points| {
            let place = |point: &LatLng| cell(point.lat(), point.lng());
            Cells::of(points.iter().map(place)).meets(&around)
                && (stepped(points).iter()).any(|point| near.contains(&place(point)))
        })
    });
    Ok(closures_along(beside, line, options))
}

/// The roads around a vehicle that close at some hours.
///
/// # Errors
/// As [`closures_in_tiles`].
pub fn closed_roads_around(
    tiles: &[&[u8]],
    position: LatLng,
    options: RouteOptions,
) -> Result<Vec<ClosedRoad>, RouteError> {
    let modes = modes(options.vehicle_kind, size_of(options));
    let mut left = MAX_POINTS;
    let mut found = Vec::new();
    for way in roads_of(tiles)? {
        let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
        let id = way.get("id").and_then(Value::as_u64);
        let (Some(id), Some(points)) = (id, geometry_of(&way)) else {
            continue;
        };
        if left == 0 {
            break;
        }
        if !reaches(&points, position) {
            continue;
        }
        let mut along = stepped(points);
        let ends = [("forward", false), ("backward", true)];
        for (side, back) in ends {
            if back {
                along.reverse();
            }
            // `-1` is one way against the order of its points.
            if tag("oneway") == Some(if back { "yes" } else { "-1" }) {
                continue;
            }
            let Some((hours, _)) = closing_hours(&way, modes, side) else {
                continue;
            };
            let points: Vec<ClosedPoint> = along
                .iter()
                .zip(along.iter().skip(1))
                .filter(|(at, _)| position.distance_to(**at).get() <= AROUND_M)
                .map(|(at, next)| ClosedPoint {
                    at: *at,
                    onwards: at.bearing_to(*next),
                })
                .take(left)
                .collect();
            if points.is_empty() {
                continue;
            }
            left -= points.len();
            found.push(ClosedRoad {
                id,
                back,
                name: tag("name").and_then(clean_name),
                points,
                hours,
            });
        }
    }
    Ok(found)
}

/// Whether the box around a road comes near a place: told with no point between its own.
fn reaches(way: &[LatLng], place: LatLng) -> bool {
    let reach = |degrees| place.destination(Bearing::new(degrees), Meters::new(AROUND_M));
    let (north, south) = (reach(0.0).lat(), reach(180.0).lat());
    let (east, west) = (reach(90.0).lng(), reach(270.0).lng());
    let is_all = |out: &dyn Fn(&LatLng) -> bool| way.iter().all(out);
    // Across the date line the sides are the other way round, and the box is not used.
    let beside = west < east && (is_all(&|at| at.lng() < west) || is_all(&|at| at.lng() > east));
    !(beside || is_all(&|at| at.lat() < south) || is_all(&|at| at.lat() > north))
}

fn stepped(way: Vec<LatLng>) -> Vec<LatLng> {
    Polyline::new(way.clone())
        .and_then(|line| {
            let long = line.length().get() > MAX_ROAD_M;
            if long {
                line.slice(Meters::ZERO, Meters::new(MAX_ROAD_M))
            } else {
                Ok(line)
            }
        })
        .and_then(|line| line.densified(Meters::new(STEP_M)))
        .map_or(way, |dense| dense.points().to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEGREE_M: f64 = 111_195.0;
    /// 2026-12-27 and the day after it.
    const SUNDAY: i64 = 20_814;
    const MONDAY: i64 = 20_815;

    fn noon(day: i64) -> LocalTime {
        LocalTime::at(at(0.0, 0.0), (day * 24 + 12) * 3_600_000, 0)
    }

    fn at(east_m: f64, north_m: f64) -> LatLng {
        LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
    }

    /// A road of the map 500 m eastwards from `from`, closed on Sundays.
    fn road(id: u32, from: f64, tags: &str) -> String {
        let geometry: Vec<String> = [from, from + 500.0]
            .map(|east| format!(r#"{{"lat":0,"lon":{}}}"#, east / DEGREE_M))
            .to_vec();
        format!(
            r#"{{"type":"way","id":{id},"tags":{{"name":"Main Street",
            "motor_vehicle:conditional":"no @ (Su 07:00-17:00)"{tags}}},"geometry":[{}]}}"#,
            geometry.join(",")
        )
    }

    fn file(roads: &[String]) -> String {
        format!(r#"{{"elements":[{}]}}"#, roads.join(","))
    }

    #[test]
    fn a_line_along_a_road_that_closes_is_told_with_its_hours() {
        let line = Polyline::new(vec![at(-300.0, 0.0), at(900.0, 0.0)]).unwrap();
        // The road in both files is one, and the street far off is not on the line.
        let one = file(&[road(1, 0.0, ""), road(2, 50_000.0, "")]);
        let other = file(&[road(1, 0.0, "")]);
        let files = [one.as_bytes(), other.as_bytes()];

        let rules = closures_in_tiles(&files, &line, RouteOptions::default()).unwrap();

        assert_eq!(rules.closures.len(), 1, "{rules:?}");
        let closed = rules.closed_at(&line, noon(SUNDAY));
        assert_eq!(closed.len(), 1);
        assert!((closed[0].from.get() - 300.0).abs() < 15.0);
        assert_eq!(closed[0].road.as_deref(), Some("Main Street"));
        assert_eq!(rules.closed_at(&line, noon(MONDAY)), []);
    }

    #[test]
    fn a_line_that_only_crosses_the_road_is_not_on_it() {
        let line = Polyline::new(vec![at(250.0, -400.0), at(250.0, 400.0)]).unwrap();
        let tile = file(&[road(1, 0.0, "")]);
        let found = closures_in_tiles(&[tile.as_bytes()], &line, RouteOptions::default());
        assert_eq!(found.unwrap().closures, []);
    }

    #[test]
    fn a_road_around_the_vehicle_is_given_each_way_it_may_be_driven() {
        let both = file(&[road(1, 0.0, "")]);
        let one_way = file(&[road(1, 0.0, r#","oneway":"yes""#)]);
        let read = |tile: &str| {
            closed_roads_around(&[tile.as_bytes()], at(0.0, 0.0), RouteOptions::default()).unwrap()
        };

        let roads = read(&both);
        assert_eq!(roads.len(), 2);
        assert!(roads[0].is_closed(noon(SUNDAY)) && !roads[0].is_closed(noon(MONDAY)));
        let onwards = |road: &ClosedRoad| road.points[0].onwards.degrees().round();
        assert!((onwards(&roads[0]) - 90.0).abs() < 1.0);
        assert!((onwards(&roads[1]) - 270.0).abs() < 1.0);
        let onwards_of = |tile: &str| read(tile).iter().map(onwards).collect::<Vec<_>>();
        assert_eq!(onwards_of(&one_way), [onwards(&roads[0])]);
        // Drawn against the way it is driven.
        let reverse = file(&[road(1, 0.0, r#","oneway":"-1""#)]);
        assert_eq!(onwards_of(&reverse), [onwards(&roads[1])]);
        // Far away it is of no use.
        let far = closed_roads_around(
            &[both.as_bytes()],
            at(90_000.0, 0.0),
            RouteOptions::default(),
        );
        assert_eq!(far.unwrap(), []);
    }

    #[test]
    fn what_is_not_a_file_of_closed_roads_is_refused() {
        let line = Polyline::new(vec![at(0.0, 0.0), at(900.0, 0.0)]).unwrap();
        for bytes in [&b"<html>"[..], b"{}", b"[]"] {
            assert!(closures_in_tiles(&[bytes], &line, RouteOptions::default()).is_err());
        }
        assert_eq!(
            closures_in_tiles(&[br#"{"elements":[]}"#], &line, RouteOptions::default()).unwrap(),
            MapRules::default()
        );
    }

    #[test]
    fn roads_a_quarter_of_the_world_long_cost_no_time() {
        let ways: Vec<String> = (0..5_000)
            .map(|id| {
                format!(
                    r#"{{"type":"way","id":{id},"tags":{{"motor_vehicle:conditional":"no @ (Su)"}},
                    "geometry":[{{"lat":0,"lon":0}},{{"lat":0,"lon":90}}]}}"#
                )
            })
            .collect();
        let file = format!(r#"{{"elements":[{}]}}"#, ways.join(","));
        let far = LatLng::new(40.0, 40.0).unwrap();
        let options = RouteOptions::default();
        let found = closed_roads_around(&[file.as_bytes()], far, options).unwrap();
        assert_eq!(found, []);
        let near = closed_roads_around(&[file.as_bytes()], at(0.0, 0.0), options).unwrap();
        let points: usize = near.iter().map(|road| road.points.len()).sum();
        assert_eq!(points, MAX_POINTS);
        assert!(stepped(vec![at(0.0, 0.0), far]).len() < 25_000);

        // A route is held against the same roads, and stands beside none of them.
        let route = Polyline::new(vec![far, LatLng::new(40.1, 40.0).unwrap()]).unwrap();
        let rules = closures_in_tiles(&[file.as_bytes()], &route, options).unwrap();
        assert_eq!(rules.closing_later(noon(MONDAY)), Vec::<String>::new());
        let cells = |points: &[LatLng]| Cells::of(points.iter().map(|at| cell(at.lat(), at.lng())));
        let road = [at(0.0, 0.0), LatLng::new(0.0, 90.0).unwrap()];
        assert!(!cells(&road).meets(&cells(route.points())));
        // One that passes between its two points is still looked at.
        assert!(cells(&road).meets(&cells(&[at(20_000.0, -500.0), at(20_000.0, 500.0)])));
    }

    #[test]
    fn a_road_of_many_kilometers_is_closed_at_its_far_end_too() {
        let end = 66_700.0;
        let file = format!(
            r#"{{"elements":[{{"type":"way","id":1,"tags":{{"motor_vehicle:conditional":"no @ (Su)"}},
            "geometry":[{{"lat":0,"lon":0}},{{"lat":0,"lon":{}}}]}}]}}"#,
            end / DEGREE_M
        );
        let options = RouteOptions::default();
        let around = closed_roads_around(&[file.as_bytes()], at(60_000.0, 0.0), options).unwrap();
        assert_eq!(around.len(), 2);
        let route = Polyline::new(vec![at(60_000.0, 0.0), at(61_000.0, 0.0)]).unwrap();
        let rules = closures_in_tiles(&[file.as_bytes()], &route, options).unwrap();
        assert_eq!(rules.closed_at(&route, noon(SUNDAY)).len(), 1);
    }

    #[test]
    fn boxes_meet_only_when_they_are_apart_in_no_direction() {
        let of = |cells: &[(i32, i32)]| Cells::of(cells.iter().copied());
        let middle = of(&[(0, 0), (4, 4)]);
        for apart in [(-1, 2), (5, 2), (2, -1), (2, 5)] {
            assert!(!middle.meets(&of(&[apart])), "{apart:?}");
        }
        assert!(middle.meets(&of(&[(4, 4)])) && middle.meets(&of(&[(-9, 2), (9, 2)])));
        assert!(!middle.meets(&of(&[])));
    }
}
