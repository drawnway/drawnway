//! How wide and how straight the roads of a route are. The map seldom tells the meters of a
//! road, but it tells its lanes, so the width is that of the lanes in the way it is driven.

use dw_geo::{Meters, Polyline};
use serde_json::Value;

use crate::check::{MAX_EDGES, samples};
use crate::crossings::{Joined, MAX_UNKNOWN_SHARE, is_on_road, join, share_off_road};
use crate::decisions::{Road, road, road_ends};
use crate::xml::check_size;

/// More lanes than this do not make a road any easier to drive.
const MAX_LANES: f64 = 4.0;
/// The line is looked at in steps of this length, however finely it is drawn.
const STEP_M: f64 = 25.0;
const MAX_STEPS: u32 = 20_000;
/// The changes of direction taken together, and how much they may add up to on a straight road.
const TURNS_TOGETHER: usize = 5;
const STRAIGHT_DEG: f64 = 15.0;

/// The mean lanes in the way driven of each line, from the answer to
/// [`crossing_count_request`](crate::crossing_count_request) for the same lines. `None` where
/// they cannot be told.
#[must_use]
pub fn mean_lanes(answer: &[u8], lines: &[Polyline]) -> Vec<Option<f64>> {
    join(lines)
        .and_then(|joined| found(answer, &joined))
        .unwrap_or_else(|| vec![None; lines.len()])
}

fn found(answer: &[u8], joined: &Joined) -> Option<Vec<Option<f64>>> {
    check_size(answer).ok()?;
    let answer: Value = serde_json::from_slice(answer).ok()?;
    let edges = answer.get("edges")?.as_array()?;
    let matched = answer.get("matched_points")?.as_array()?;
    let along = samples(&joined.line);
    if edges.len() > MAX_EDGES || matched.len() != along.len() {
        return None;
    }
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    let on_road: Vec<(f64, &Value)> = along
        .iter()
        .copied()
        .zip(matched)
        .filter(|(_, point)| is_on_road(point))
        .collect();
    let mut ends = road_ends(&roads, &on_road);
    ends.push(Some(joined.line.length().get()));
    let mut from = 0.0_f64;
    let stretches: Vec<(f64, f64, Option<f64>)> = roads
        .iter()
        .zip(ends)
        .map(|(road, end)| {
            let start = from;
            from = end.map_or(start, |end| end.max(start));
            let lanes = road.raw.get("lane_count").and_then(Value::as_f64);
            (start, from, lanes.map(|lanes| lanes.clamp(1.0, MAX_LANES)))
        })
        .collect();
    Some(
        joined
            .spans
            .iter()
            .map(|&span| {
                if share_off_road(span, &along, matched) > MAX_UNKNOWN_SHARE {
                    return None;
                }
                let (mut told, mut lane_meters) = (0.0, 0.0);
                for &(start, end, lanes) in &stretches {
                    let inside = (end.min(span.to) - start.max(span.from)).max(0.0);
                    if let Some(lanes) = lanes {
                        told += inside;
                        lane_meters += inside * lanes;
                    }
                }
                let enough =
                    told > 0.0 && told >= (span.to - span.from) * (1.0 - MAX_UNKNOWN_SHARE);
                enough.then(|| lane_meters / told)
            })
            .collect(),
    )
}

/// How much of the line runs straight on, from 0 to 1. `None` for one too short to tell.
#[must_use]
pub fn straight_share(line: &Polyline) -> Option<f64> {
    let length = line.length().get();
    let step = STEP_M.max(length / f64::from(MAX_STEPS));
    let points: Vec<_> = (0..=MAX_STEPS)
        .map(|at| f64::from(at) * step)
        .take_while(|&at| at <= length)
        .map(|at| line.point_at(Meters::new(at)))
        .collect();
    let headings: Vec<_> = points
        .windows(2)
        .filter_map(|pair| {
            let &[a, b] = pair else { return None };
            Some(a.bearing_to(b))
        })
        .collect();
    let turns: Vec<f64> = headings
        .windows(2)
        .filter_map(|pair| {
            let &[a, b] = pair else { return None };
            Some(a.difference(b).abs())
        })
        .collect();
    let (mut all, mut straight) = (0_u32, 0_u32);
    for together in turns.windows(TURNS_TOGETHER) {
        all += 1;
        straight += u32::from(together.iter().sum::<f64>() < STRAIGHT_DEG);
    }
    (all > 0).then(|| f64::from(straight) / f64::from(all))
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;
    use serde_json::json;

    use super::*;

    const M_PER_DEG: f64 = 111_195.0;

    fn line(points: &[(f64, f64)]) -> Polyline {
        let at =
            |&(north, east): &(f64, f64)| LatLng::new(north / M_PER_DEG, east / M_PER_DEG).unwrap();
        Polyline::new(points.iter().map(at).collect()).unwrap()
    }

    /// Two ways of 1200 m, asked about end to end, so the second is matched backwards.
    fn two_ways() -> [Polyline; 2] {
        [
            line(&[(0.0, 0.0), (1_200.0, 0.0)]),
            line(&[(0.0, 5.0), (1_200.0, 5.0)]),
        ]
    }

    /// The joined ways matched to roads of these meters and lanes.
    fn answer(roads: &[(f64, Option<u32>)], off_road_until: f64) -> Vec<u8> {
        let edges: Vec<Value> = roads
            .iter()
            .map(|&(meters, lanes)| match lanes {
                Some(lanes) => json!({"length": meters / 1_000.0, "lane_count": lanes}),
                None => json!({"length": meters / 1_000.0}),
            })
            .collect();
        let points: Vec<Value> = samples(&join(&two_ways()).unwrap().line)
            .into_iter()
            .map(|along| {
                if along < off_road_until {
                    return json!({"type": "unmatched"});
                }
                let (mut index, mut from) = (0, 0.0);
                while index + 1 < roads.len() && along >= from + roads[index].0 {
                    from += roads[index].0;
                    index += 1;
                }
                let share = ((along - from) / roads[index].0).clamp(0.0, 1.0);
                json!({"type": "matched", "edge_index": index,
                    "distance_from_trace_point": 1.0, "distance_along_edge": share})
            })
            .collect();
        serde_json::to_vec(&json!({"edges": edges, "matched_points": points})).unwrap()
    }

    fn read(roads: &[(f64, Option<u32>)], off_road_until: f64) -> Vec<Option<f64>> {
        mean_lanes(&answer(roads, off_road_until), &two_ways())
    }

    #[test]
    fn the_lanes_are_weighed_by_the_length_of_each_road() {
        let lanes = read(
            &[(900.0, Some(3)), (305.0, Some(1)), (1_200.0, Some(6))],
            0.0,
        );
        assert!((lanes[0].unwrap() - 2.5).abs() < 0.03, "{lanes:?}");
        // Six lanes are no better than four.
        assert!((lanes[1].unwrap() - 4.0).abs() < 0.03, "{lanes:?}");
    }

    #[test]
    fn lanes_that_are_not_told_are_unknown_for_that_way_only() {
        let lanes = read(&[(1_205.0, None), (1_200.0, Some(2))], 0.0);
        assert_eq!(lanes[0], None);
        assert!(lanes[1].is_some());
        let lanes = read(&[(1_205.0, Some(2)), (1_200.0, Some(2))], 300.0);
        assert_eq!(lanes[0], None);
        assert!(lanes[1].is_some());
        assert_eq!(mean_lanes(b"{}", &two_ways()), [None, None]);
    }

    #[test]
    fn an_avenue_is_straighter_than_a_zigzag() {
        let avenue = line(&[(0.0, 0.0), (2_000.0, 0.0)]);
        assert_eq!(straight_share(&avenue), Some(1.0));
        let zigzag: Vec<(f64, f64)> = (0..20_u32)
            .map(|at| (f64::from(at) * 80.0, f64::from(at % 2) * 80.0))
            .collect();
        assert!(straight_share(&line(&zigzag)).unwrap() < 0.1);
        let corner = line(&[(0.0, 0.0), (1_000.0, 0.0), (1_000.0, 1_000.0)]);
        assert!(straight_share(&corner).unwrap() > 0.9);
        assert_eq!(straight_share(&line(&[(0.0, 0.0), (60.0, 0.0)])), None);
    }
}
