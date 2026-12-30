//! The low emission zones that routes being offered enter, by their boundaries, so that a way
//! around them can be asked for.

use std::collections::HashSet;

use dw_geo::{LatLng, Meters, Polygon, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::overpass;
use crate::road_rules::{MAX_ZONES, MAX_ZONES_ASKED, samples_of, zone_stretches, zones_part};
use crate::way_match::geometry_of;

/// How far a corner taken out of a boundary may lie from it, at first and at most.
const FINEST_M: f64 = 5.0;
const ROUGHEST_M: f64 = 1_000.0;
/// Each try is this much rougher than the one before. With large steps the few that leave a boundary
/// of thousands of corners both short enough and not across itself are jumped over.
const ROUGHER: f64 = 1.25;

/// A zone that at least one of the routes enters.
#[derive(Debug, Clone, PartialEq)]
pub struct ZoneEntered {
    /// Its areas. None when the map draws it in a way that cannot be gone around.
    pub areas: Vec<Polygon>,
    /// The routes that enter it, by their place in the list asked about.
    pub routes: Vec<usize>,
    /// They enter a part of it where none of them begins or ends, so another way could stay out.
    pub avoidable: bool,
}

/// The query for the low emission zones around `routes`, which begin at one place. It holds the
/// box around them and that place, and not their lines. None for no route.
#[must_use]
pub fn zones_entered_query(routes: &[Polyline]) -> Option<String> {
    let points: Vec<LatLng> = routes
        .iter()
        .flat_map(|route| route.points().iter().copied())
        .collect();
    let part = zones_part(&points);
    (!part.is_empty()).then(|| format!("[out:json][timeout:25];{part}"))
}

/// Reads the answer to [`zones_entered_query`] for the same routes, or for others in its box.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, and the size errors of any file.
pub fn read_zones_entered(
    answer: &[u8],
    routes: &[Polyline],
) -> Result<Vec<ZoneEntered>, RouteError> {
    let elements = &overpass::elements(answer)?;
    let samples: Vec<_> = routes.iter().map(samples_of).collect();
    let mut seen = HashSet::new();
    let entered = elements
        .iter()
        .take(MAX_ZONES_ASKED * 2)
        // A zone the routes start in is listed by both halves of the query.
        .filter(|zone| {
            seen.insert((
                zone.get("type").and_then(Value::as_str),
                zone.get("id").and_then(Value::as_u64),
            ))
        })
        .filter_map(|zone| {
            let mut stretches = Vec::new();
            let mut holds_an_end = false;
            let mut entering = Vec::new();
            for (index, samples) in samples.iter().enumerate() {
                stretches.clear();
                if zone_stretches(zone, 0, None, samples, &mut stretches) {
                    entering.push(index);
                    let length = samples.last().map_or(0.0, |(along, _)| *along);
                    holds_an_end |= stretches
                        .iter()
                        .any(|stretch| stretch.from.get() <= 0.0 || stretch.to.get() >= length);
                }
            }
            if entering.is_empty() {
                return None;
            }
            let areas = areas_of(zone).unwrap_or_default();
            // With no area to look at, the zone is one part.
            let avoidable = if areas.is_empty() {
                !holds_an_end
            } else {
                areas.iter().any(|area| is_only_crossed(area, routes))
            };
            Some(ZoneEntered {
                areas,
                routes: entering,
                avoidable,
            })
        });
    Ok(entered.take(MAX_ZONES).collect())
}

/// Whether a route goes through `area` and none begins or ends in it.
fn is_only_crossed(area: &Polygon, routes: &[Polyline]) -> bool {
    let ends = |route: &Polyline| {
        let points = route.points();
        [points.first(), points.last()]
            .into_iter()
            .flatten()
            .any(|&end| area.contains(end))
    };
    !routes.iter().any(ends) && routes.iter().any(|route| !area.stretches(route).is_empty())
}

/// The areas inside the outer boundaries of a zone. A hole in it is taken as part of it. None
/// when one of them cannot be told: a zone kept off in part would be entered by the rest.
fn areas_of(zone: &Value) -> Option<Vec<Polygon>> {
    let pieces: Vec<Vec<LatLng>> = match zone.get("members").and_then(Value::as_array) {
        Some(members) => members
            .iter()
            .filter(|member| {
                let is =
                    |key: &str, value: &str| member.get(key).and_then(Value::as_str) == Some(value);
                is("type", "way") && !is("role", "inner")
            })
            .map(geometry_of)
            .collect::<Option<_>>()?,
        None => vec![geometry_of(zone)?],
    };
    rings_of(pieces)?.into_iter().map(area_of).collect()
}

/// Joins pieces of boundary end to end into closed rings. None when one is left open.
fn rings_of(mut pieces: Vec<Vec<LatLng>>) -> Option<Vec<Vec<LatLng>>> {
    let mut rings = Vec::new();
    while let Some(mut ring) = pieces.pop() {
        while ring.first() != ring.last() {
            let end = *ring.last()?;
            let next = pieces
                .iter()
                .position(|piece| piece.first() == Some(&end) || piece.last() == Some(&end))?;
            let mut piece = pieces.swap_remove(next);
            if piece.first() != Some(&end) {
                piece.reverse();
            }
            ring.extend(piece.into_iter().skip(1));
        }
        rings.push(ring);
    }
    Some(rings)
}

/// The area of a ring, with as few corners taken out as it needs to be one the engine takes.
fn area_of(ring: Vec<LatLng>) -> Option<Polygon> {
    let line = Polyline::new(ring).ok()?;
    let mut tolerance = FINEST_M;
    while tolerance <= ROUGHEST_M {
        if let Ok(area) = Polygon::zone(line.simplified(Meters::new(tolerance))) {
            return Some(area);
        }
        tolerance *= ROUGHER;
    }
    None
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn at(east: f64, north: f64) -> LatLng {
        LatLng::new(north / 111_195.0, east / 111_195.0).unwrap()
    }

    fn route(points: &[(f64, f64)]) -> Polyline {
        Polyline::new(
            points
                .iter()
                .map(|&(east, north)| at(east, north))
                .collect(),
        )
        .unwrap()
    }

    fn geometry(points: &[(f64, f64)]) -> Value {
        points
            .iter()
            .map(|&(east, north)| json!({"lat": at(east, north).lat(), "lon": at(east, north).lng()}))
            .collect()
    }

    fn zone(id: u64, members: &[(&str, &[(f64, f64)])]) -> Value {
        let members: Vec<Value> = members
            .iter()
            .map(
                |(role, points)| json!({"type": "way", "role": role, "geometry": geometry(points)}),
            )
            .collect();
        json!({"type": "relation", "id": id, "tags": {"boundary": "low_emission_zone"}, "members": members})
    }

    fn read(zones: &[Value], routes: &[Polyline]) -> Vec<ZoneEntered> {
        let answer = json!({ "elements": zones }).to_string();
        read_zones_entered(answer.as_bytes(), routes).unwrap()
    }

    const THROUGH: [(f64, f64); 2] = [(0.0, 0.0), (3_000.0, 0.0)];
    const AROUND: [(f64, f64); 4] = [
        (0.0, 0.0),
        (0.0, 2_000.0),
        (3_000.0, 2_000.0),
        (3_000.0, 0.0),
    ];
    /// Two halves of one boundary, the second written the other way round.
    const WEST: [(f64, f64); 4] = [
        (1_500.0, -300.0),
        (1_000.0, -300.0),
        (1_000.0, 300.0),
        (1_500.0, 300.0),
    ];
    const EAST: [(f64, f64); 4] = [
        (1_500.0, -300.0),
        (2_000.0, -300.0),
        (2_000.0, 300.0),
        (1_500.0, 300.0),
    ];

    #[test]
    fn a_zone_comes_with_its_area_and_the_routes_that_enter_it() {
        let whole = zone(1, &[("outer", &WEST), ("outer", &EAST)]);
        let found = read(&[whole.clone(), whole], &[route(&AROUND), route(&THROUGH)]);
        let [zone] = found.as_slice() else {
            panic!("{found:?}")
        };
        assert_eq!(zone.routes, vec![1]);
        assert!(zone.avoidable);
        let [area] = zone.areas.as_slice() else {
            panic!("{:?}", zone.areas)
        };
        assert!(area.contains(at(1_100.0, 0.0)) && area.contains(at(1_900.0, 0.0)));
        assert!(!area.contains(at(2_100.0, 0.0)));
    }

    #[test]
    fn a_zone_a_route_begins_or_ends_in_is_not_avoidable_even_with_no_area() {
        // A boundary that crosses itself is closed and yet no area.
        let crossed: [(f64, f64); 5] = [
            (1_000.0, -300.0),
            (2_000.0, 300.0),
            (2_000.0, -300.0),
            (1_000.0, 300.0),
            (1_000.0, -300.0),
        ];
        let through = read(&[zone(1, &[("outer", &crossed)])], &[route(&THROUGH)]);
        let from_it = [(1_100.0, 0.0), (1_100.0, 3_000.0)];
        let to_it = [(1_100.0, 3_000.0), (1_100.0, 0.0)];
        assert!(through[0].areas.is_empty() && through[0].avoidable);
        for ends in [from_it, to_it] {
            let found = read(&[zone(1, &[("outer", &crossed)])], &[route(&ends)]);
            assert!(found[0].areas.is_empty() && !found[0].avoidable, "{ends:?}");
        }
    }

    #[test]
    fn a_part_the_route_never_enters_does_not_make_a_zone_avoidable() {
        let square = |east: f64| {
            [
                (east, -300.0),
                (east + 500.0, -300.0),
                (east + 500.0, 300.0),
                (east, 300.0),
                (east, -300.0),
            ]
        };
        let around_the_start = square(-250.0);
        let far_away = square(9_000.0);
        let on_the_way = square(1_000.0);
        let avoidable = |parts: &[&[(f64, f64)]]| {
            let members: Vec<_> = parts.iter().map(|part| ("outer", *part)).collect();
            read(&[zone(1, &members)], &[route(&THROUGH)])[0].avoidable
        };
        assert!(!avoidable(&[&around_the_start, &far_away]));
        assert!(avoidable(&[&around_the_start, &on_the_way]));
    }

    /// As the zone around a large city: thousands of corners, and two sides so near each other that
    /// most ways of taking corners out make them cross.
    #[test]
    fn a_boundary_that_few_ways_of_making_it_simpler_suit_still_gives_its_area() {
        let wall = |far: f64, skipped: i32| {
            (skipped..=1_200).map(move |step| {
                let turn = f64::from(step) / 1_200.0 * 0.9 * std::f64::consts::TAU;
                let far = far + if step % 2 == 0 { 0.0 } else { 22.0 };
                (far * turn.cos(), far * turn.sin())
            })
        };
        let mut ring: Vec<_> = wall(9_000.0, 0).chain(wall(8_980.0, 37).rev()).collect();
        ring.push(ring[0]);
        let into_it = [(0.0, 9_000.0), (0.0, 0.0)];
        let found = read(&[zone(1, &[("outer", &ring)])], &[route(&into_it)]);
        assert_eq!(found[0].areas.len(), 1);
    }

    #[test]
    fn a_zone_no_route_enters_is_left_out() {
        let whole = zone(1, &[("outer", &WEST), ("outer", &EAST)]);
        assert_eq!(read(&[whole], &[route(&AROUND)]), []);
    }

    #[test]
    fn a_boundary_with_more_corners_than_the_engine_takes_is_made_simpler() {
        let circle: Vec<(f64, f64)> = (0..=3_000)
            .map(|step| {
                let turn = f64::from(step % 3_000) / 3_000.0 * std::f64::consts::TAU;
                (1_500.0 + 800.0 * turn.cos(), 800.0 * turn.sin())
            })
            .collect();
        let found = read(&[zone(1, &[("outer", &circle)])], &[route(&THROUGH)]);
        let area = &found[0].areas[0];
        assert!(area.contains(at(750.0, 0.0)) && !area.contains(at(650.0, 0.0)));
    }

    #[test]
    fn a_hole_is_part_of_the_zone_and_each_part_apart_is_an_area() {
        let shifted = |by: f64| -> Vec<(f64, f64)> {
            let ring = WEST.iter().chain(EAST.iter().rev()).copied();
            ring.map(|(east, north)| (east * 0.4 + by, north)).collect()
        };
        let hole = [(500.0, 50.0), (600.0, 50.0), (600.0, 90.0), (500.0, 50.0)];
        let parts = [shifted(0.0), shifted(1_500.0)];
        let whole = zone(
            1,
            &[("outer", &parts[0]), ("outer", &parts[1]), ("inner", &hole)],
        );
        let found = read(&[whole], &[route(&THROUGH)]);
        assert_eq!(found[0].areas.len(), 2);
        assert!(
            found[0]
                .areas
                .iter()
                .any(|area| area.contains(at(580.0, 60.0)))
        );
    }

    #[test]
    fn the_query_holds_the_box_and_the_start_and_not_the_line() {
        let query = zones_entered_query(&[route(&THROUGH), route(&AROUND)]).unwrap();
        assert!(query.contains("is_in(0.00000,0.00000)"), "{query}");
        assert!(
            query.contains("(0.00000,0.00000,0.01799,0.02698)"),
            "{query}"
        );
        assert!(!query.contains("around") && !query.contains("maxspeed"));
        assert_eq!(zones_entered_query(&[]), None);
    }

    #[test]
    fn what_is_not_a_whole_answer_is_refused() {
        let read = |bytes: &[u8]| read_zones_entered(bytes, &[route(&THROUGH)]);
        assert!(matches!(read(b"{"), Err(RouteError::Json(_))));
        assert!(matches!(read(b"{}"), Err(RouteError::UnknownFormat)));
        let cut = br#"{"elements":[],"remark":"runtime error: Query timed out"}"#;
        assert!(matches!(read(cut), Err(RouteError::UnknownFormat)));
    }
}
