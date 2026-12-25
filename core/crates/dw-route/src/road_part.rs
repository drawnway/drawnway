//! A part of a road between two points the driver put on the map, with no street name asked for:
//! the way by road from one to the other is the part. It needs no list of streets, so it is
//! there when the map service is not, and on the phone's own map.

use dw_geo::{LatLng, Meters, Polyline};

use crate::refused::RefusedStreet;
use crate::street_part::{
    MAX_OTHER_SIDE, OTHER_SIDE_M, OTHER_SIDE_STEP_M, SAME_LINE_M, short_enough,
};
use crate::{LegWay, RouteError, road_leg_ways};

/// A way this much longer than the straight line between the points goes round blocks: it is
/// no part of one road. A road in the hills can still wind.
const MOST_WINDING: f64 = 2.5;
/// Two points close together may be on the two sides of a junction.
const WINDING_FREE_M: f64 = 150.0;
/// The way there is left for the way back only when it is this much longer: the two carriageways
/// of one road differ by little.
const ROUND_THE_BLOCK: f64 = 1.3;
/// A point further than this from the road found is not on it.
const ON_ROAD_M: f64 = 150.0;
/// How far before and after a point the way is looked at to tell where it heads.
const HEADING_REACH_M: f64 = 5.0;
/// How much of what is driven on the other carriageway is driven against the stretch: half
/// allows for one that leaves at an angle, and not for a side street.
const AGAINST: f64 = 0.5;
/// Shorter than this there is nothing to stay away from.
const LEAST_M: f64 = 5.0;

/// The part of a road from `from` to `to`, to be refused, out of the answers for the way
/// `there` and for the way `back`. On a street of one direction only one of the two follows it.
/// With `one_way` the part is refused only when driven from `from` to `to`, and `back` is not
/// looked at. Absent when no answer goes from one to the other without going round.
#[must_use]
pub fn road_part(
    there: Option<&[u8]>,
    back: Option<&[u8]>,
    from: LatLng,
    to: LatLng,
    one_way: bool,
) -> Option<RefusedStreet> {
    let there = there.and_then(|answer| direct(road_leg_ways(answer), from, to));
    let back = back
        .filter(|_| !one_way)
        .and_then(|answer| direct(road_leg_ways(answer), to, from));
    let (line, other) = match (there, back) {
        (Some(there), Some(back))
            if back.length().get() * ROUND_THE_BLOCK < there.length().get() =>
        {
            (back, Some(there))
        }
        (Some(there), back) => (there, back),
        (None, back) => (back?, None),
    };
    let stretch = short_enough(&line)?;
    let points = other.map_or_else(Vec::new, |other| other_side(&stretch, &other));
    Some(RefusedStreet {
        points,
        stretch: Some(stretch),
        one_way,
    })
}

/// The shortest of the ways, when it is one a driver would call the road between the points.
fn direct(ways: Result<Vec<LegWay>, RouteError>, from: LatLng, to: LatLng) -> Option<Polyline> {
    let most = from.distance_to(to).get() * MOST_WINDING + WINDING_FREE_M;
    ways.ok()?
        .into_iter()
        .filter_map(|way| Polyline::new(way.line).ok())
        .filter(|line| (LEAST_M..=most).contains(&line.length().get()))
        .filter(|line| {
            [from, to]
                .iter()
                .all(|&end| line.project(end).lateral.get().abs() <= ON_ROAD_M)
        })
        .min_by(|a, b| a.length().get().total_cmp(&b.length().get()))
}

/// Points of the way in the other direction where it runs beside the part, on the other
/// carriageway. Where both are the same road there are none.
fn other_side(stretch: &Polyline, other: &Polyline) -> Vec<LatLng> {
    let length = other.length().get();
    let step = OTHER_SIDE_STEP_M.max(length / 20.0);
    (0..MAX_OTHER_SIDE)
        .scan(step.min(length) / 2.0, |next, _| {
            let at = *next;
            *next += step;
            (at < length).then(|| other.point_at(Meters::new(at)))
        })
        .filter(|&point| {
            (SAME_LINE_M..=OTHER_SIDE_M).contains(&stretch.project(point).lateral.get().abs())
                && runs_against(stretch, other, point)
        })
        .collect()
}

/// Whether `other` goes against `stretch` where it passes `point`. A way back round the block
/// starts and ends on side streets, near the stretch but across it.
fn runs_against(stretch: &Polyline, other: &Polyline, point: LatLng) -> bool {
    let at = other.project(point).along.get();
    let near = (at - HEADING_REACH_M).max(0.0);
    let far = (at + HEADING_REACH_M).min(other.length().get());
    let along = |meters: f64| {
        stretch
            .project(other.point_at(Meters::new(meters)))
            .along
            .get()
    };
    along(near) - along(far) >= (far - near) * AGAINST
}

#[cfg(test)]
mod tests {
    use super::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn answer(line: &[(f64, f64)]) -> Vec<u8> {
        let points: Vec<LatLng> = line.iter().map(|&(lat, lng)| p(lat, lng)).collect();
        let shape = dw_geo::encode(&points, 6).unwrap();
        serde_json::json!({"trip": {"status": 0, "units": "kilometers",
            "summary": {"time": 60.0, "length": 1.0},
            "legs": [{"shape": shape, "summary": {"time": 60.0, "length": 1.0}, "maneuvers": [
                {"type": 1, "begin_shape_index": 0, "end_shape_index": points.len() - 1, "length": 1.0, "time": 60.0, "instruction": ""},
                {"type": 4, "begin_shape_index": points.len() - 1, "end_shape_index": points.len() - 1, "length": 0.0, "time": 0.0, "instruction": ""}
            ]}]}})
        .to_string()
        .into_bytes()
    }

    const EAST: [(f64, f64); 2] = [(0.0, 0.0), (0.0, 0.01)];

    fn length(part: &RefusedStreet) -> f64 {
        part.stretch.as_ref().unwrap().length().get()
    }

    #[test]
    fn two_points_on_a_road_give_the_road_between_them() {
        let there = answer(&EAST);
        let part = road_part(Some(&there), None, p(0.0001, 0.0), p(0.0, 0.01), false).unwrap();
        assert!((length(&part) - 1_113.0).abs() < 2.0);
        assert_eq!(part.points, []);
    }

    #[test]
    fn against_a_street_of_one_direction_the_part_is_the_way_back() {
        // There goes round four blocks, back is the street itself.
        let round = answer(&[(0.0, 0.0), (0.03, 0.0), (0.03, 0.01), (0.0, 0.01)]);
        let back = answer(&[(0.0, 0.01), (0.0, 0.0)]);
        let (from, to) = (p(0.0, 0.0), p(0.0, 0.01));
        let part = road_part(Some(&round), Some(&back), from, to, false).unwrap();
        assert!((length(&part) - 1_113.0).abs() < 2.0);
        // In that direction alone there is no such street.
        assert_eq!(road_part(Some(&round), Some(&back), from, to, true), None);
    }

    #[test]
    fn the_other_carriageway_is_refused_too() {
        let there = answer(&EAST);
        let back = answer(&[(0.0002, 0.01), (0.0002, 0.0)]);
        let part = road_part(Some(&there), Some(&back), p(0.0, 0.0), p(0.0, 0.01), false).unwrap();
        assert!(part.points.len() > 5);
        assert!(
            part.points
                .iter()
                .all(|point| (point.lat() - 0.0002).abs() < 1e-6)
        );
    }

    #[test]
    fn the_side_streets_of_a_way_back_round_the_block_stay_open() {
        let there = answer(&[(0.0, 0.0), (0.0, 0.002)]);
        let back = answer(&[(0.0, 0.002), (0.001, 0.002), (0.001, 0.0), (0.0, 0.0)]);
        let part = road_part(Some(&there), Some(&back), p(0.0, 0.0), p(0.0, 0.002), false);
        assert_eq!(part.unwrap().points, []);
    }

    #[test]
    fn points_with_no_road_near_them_and_no_answer_give_nothing() {
        let there = answer(&EAST);
        assert_eq!(
            road_part(Some(&there), None, p(0.01, 0.0), p(0.01, 0.01), false),
            None
        );
        assert_eq!(
            road_part(None, None, p(0.0, 0.0), p(0.0, 0.01), false),
            None
        );
        assert_eq!(
            road_part(Some(b"no"), None, p(0.0, 0.0), p(0.0, 0.01), false),
            None
        );
    }
}
