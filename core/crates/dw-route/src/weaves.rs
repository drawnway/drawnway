//! Short weaves: a fast road joined by a ramp and left by a ramp a few hundred metres on,
//! with the lane changes that takes.
//!
//! Read from the answer about the crossings, so nothing more is asked. Whether a lane to
//! speed up is there is not in that answer, and is not guessed.

use dw_geo::Polyline;
use serde_json::Value;

use crate::check::{MAX_EDGES, samples};
use crate::crossings::{Joined, MAX_UNKNOWN_SHARE, is_on_road, join, share_off_road};
use crate::decisions::{Road, road, road_ends};
use crate::xml::check_size;

/// A fast road left this soon after it was joined is a weave.
const WEAVE_M: f64 = 400.0;

/// The short weaves of each line, from the answer to
/// [`crossing_count_request`](crate::crossing_count_request) for the same lines. None where
/// they cannot be told, which is not zero.
#[must_use]
pub fn short_weaves(answer: &[u8], lines: &[Polyline]) -> Vec<Option<u32>> {
    join(lines)
        .and_then(|joined| found(answer, &joined))
        .unwrap_or_else(|| vec![None; lines.len()])
}

fn found(answer: &[u8], joined: &Joined) -> Option<Vec<Option<u32>>> {
    check_size(answer).ok()?;
    let answer: Value = serde_json::from_slice(answer).ok()?;
    let edges = answer.get("edges")?.as_array()?;
    let matched = answer.get("matched_points")?.as_array()?;
    let along = samples(&joined.line);
    if edges.len() > MAX_EDGES || matched.len() != along.len() {
        return None;
    }
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    // A ramp or a fast road not told as one would be taken for neither.
    if roads
        .iter()
        .any(|road| road.kind.class.is_none() || road.kind.used_as.is_none() || !tells_length(road))
    {
        return None;
    }
    let on_road: Vec<(f64, &Value)> = along
        .iter()
        .copied()
        .zip(matched)
        .filter(|(_, point)| is_on_road(point))
        .collect();
    let weaves = weaves(&roads, &road_ends(&roads, &on_road))?;
    Some(
        joined
            .spans
            .iter()
            .map(|span| {
                let off_road = share_off_road(*span, &along, matched);
                let inside = weaves
                    .iter()
                    .filter(|&&(from, to)| from >= span.from && to <= span.to)
                    .count();
                // As with the crossings, a zero takes every sample to make it.
                let unsure = off_road > MAX_UNKNOWN_SHARE || (inside == 0 && off_road > 0.0);
                u32::try_from(inside).ok().filter(|_| !unsure)
            })
            .collect(),
    )
}

/// A length left out is read as none, which would make a stretch shorter than it is.
fn tells_length(road: &Road<'_>) -> bool {
    let length = road.raw.get("length").and_then(Value::as_f64);
    length.is_some_and(|length| length.is_finite() && length >= 0.0)
}

fn is_ramp(road: &Road<'_>) -> bool {
    road.kind.used_as == Some("ramp")
}

/// The carriageway of a fast road, not a ramp to or from it.
fn is_fast(road: &Road<'_>) -> bool {
    matches!(road.kind.class, Some("motorway" | "trunk")) && road.kind.used_as == Some("road")
}

/// Where along the joined line each weave begins and ends. Both ends must be ramps: a road
/// whose class changes for a stretch is not one joined and left. None where it is not known
/// at which point a fast road was joined or left.
fn weaves(roads: &[Road<'_>], ends: &[Option<f64>]) -> Option<Vec<(f64, f64)>> {
    let mut found = Vec::new();
    let mut joined: Option<f64> = None;
    for (pair, &end) in roads.windows(2).zip(ends) {
        let [before, after] = pair else { continue };
        if is_fast(before) == is_fast(after) {
            continue;
        }
        let end = end?;
        if is_fast(after) {
            joined = is_ramp(before).then_some(end);
        } else if let Some(from) = joined.take()
            && is_ramp(after)
            && end - from <= WEAVE_M
        {
            found.push((from, end));
        }
    }
    Some(found)
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;
    use serde_json::json;

    use super::*;

    const M_PER_DEG: f64 = 111_195.0;

    fn straight() -> Polyline {
        let at = |north_m: f64| LatLng::new(10.0 + north_m / M_PER_DEG, 20.0).unwrap();
        Polyline::new(vec![at(0.0), at(1_200.0)]).unwrap()
    }

    fn edge(meters: f64, class: &str, used_as: &str) -> Value {
        json!({"road_class": class, "use": used_as, "length": meters / 1_000.0})
    }

    fn through(meters: f64, leaving_by: &str) -> Vec<Value> {
        vec![
            edge(200.0, "residential", "road"),
            edge(100.0, "motorway", "ramp"),
            edge(meters, "motorway", "road"),
            edge(100.0, "motorway", leaving_by),
            edge(800.0 - meters, "residential", "road"),
        ]
    }

    /// The line matched to `edges`, with no road between the meters of `off`.
    fn matched(edges: &[Value], off: (f64, f64)) -> Vec<Value> {
        samples(&join(&[straight()]).unwrap().line)
            .into_iter()
            .map(|along| {
                if along > off.0 && along < off.1 {
                    return json!({"type": "unmatched"});
                }
                let (mut index, mut from, mut length) = (0, 0.0, 0.0);
                for (at, edge) in edges.iter().enumerate() {
                    from += length;
                    index = at;
                    length = edge["length"].as_f64().unwrap() * 1_000.0;
                    if along < from + length {
                        break;
                    }
                }
                let share = ((along - from) / length).clamp(0.0, 1.0);
                json!({"type": "matched", "edge_index": index,
                    "distance_from_trace_point": 1.0, "distance_along_edge": share})
            })
            .collect()
    }

    fn read(edges: &[Value], points: &[Value]) -> Option<u32> {
        let answer = json!({"edges": edges, "matched_points": points});
        short_weaves(&serde_json::to_vec(&answer).unwrap(), &[straight()])[0]
    }

    fn counted(edges: &[Value], off: (f64, f64)) -> Option<u32> {
        read(edges, &matched(edges, off))
    }

    const NOWHERE: (f64, f64) = (0.0, 0.0);

    #[test]
    fn a_fast_road_joined_and_soon_left_is_a_weave() {
        assert_eq!(counted(&through(200.0, "ramp"), NOWHERE), Some(1));
        assert_eq!(counted(&through(500.0, "ramp"), NOWHERE), Some(0));
    }

    #[test]
    fn a_change_of_class_without_a_ramp_is_no_weave() {
        assert_eq!(counted(&through(200.0, "road"), NOWHERE), Some(0));
    }

    #[test]
    fn roads_not_told_or_off_the_map_are_unknown() {
        let mut edges = through(200.0, "ramp");
        edges[0] = json!({"length": 0.2});
        assert_eq!(counted(&edges, NOWHERE), None);
        assert_eq!(counted(&through(200.0, "ramp"), (700.0, 1_000.0)), None);
        assert_eq!(short_weaves(b"{}", &[straight()]), [None]);
    }

    #[test]
    fn a_length_not_told_makes_no_weave() {
        let mut edges = through(410.0, "ramp");
        assert_eq!(counted(&edges, NOWHERE), Some(0));
        let told = matched(&edges, NOWHERE);
        edges[2].as_object_mut().unwrap().remove("length");
        assert_eq!(read(&edges, &told), None);
    }

    #[test]
    fn a_ramp_that_ends_nobody_knows_where_is_unknown() {
        let edges = through(200.0, "ramp");
        let mut told = matched(&edges, NOWHERE);
        for point in &mut told {
            if point["edge_index"].as_u64() <= Some(1) {
                point.as_object_mut().unwrap().remove("distance_along_edge");
            }
        }
        assert_eq!(read(&edges, &told), None);
    }
}
