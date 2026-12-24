//! Which stretches of a route run along a road of the map, given as its points.

use dw_geo::{LatLng, Meters, Nearby, Polyline, SegmentIndex};
use serde_json::Value;

/// How close to the line a road has to run to be the one driven.
pub(crate) const ON_WAY_M: f64 = 12.0;
/// Points of a road are looked at no farther apart than this.
const STEP_M: f64 = 20.0;
/// Points of one road looked at. A longer one is read this far.
const MAX_WAY_POINTS: usize = 5_000;
/// Places of the route near one point of a road, and stretches found along one road, before
/// it is left: a line that goes over one spot for hours is near it that many times.
const MAX_HITS: usize = 2_000;
const MAX_PIECES: usize = 50_000;
/// Stretches of one road this close are one.
const JOINED_M: f64 = 30.0;

/// A stretch of the route along a road.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Along {
    pub(crate) from: f64,
    pub(crate) to: f64,
    /// The route runs the way the points of the road are listed.
    pub(crate) forward: bool,
}

/// The positions of a `geometry` list of the map service. None when one cannot be read.
pub(crate) fn geometry_of(element: &Value) -> Option<Vec<LatLng>> {
    element
        .get("geometry")?
        .as_array()?
        .iter()
        .take(MAX_WAY_POINTS)
        .map(|point| {
            let lat = point.get("lat")?.as_f64()?;
            let lng = point.get("lon")?.as_f64()?;
            LatLng::new(lat, lng).ok()
        })
        .collect()
}

/// The road with a point at least every [`STEP_M`], as far as it is read.
fn stepped(way: &[LatLng]) -> Vec<LatLng> {
    Polyline::new(way.to_vec())
        .and_then(|line| {
            // Cut first: a road between two far points would fill the memory with those between.
            #[expect(clippy::cast_precision_loss, reason = "a few thousand points")]
            let read = MAX_WAY_POINTS as f64 * STEP_M;
            if line.length().get() > read {
                line.slice(Meters::ZERO, Meters::new(read))
            } else {
                Ok(line)
            }
        })
        .and_then(|line| line.densified(Meters::new(STEP_M)))
        .map_or_else(
            |_| way.to_vec(),
            |dense| {
                dense
                    .points()
                    .iter()
                    .copied()
                    .take(MAX_WAY_POINTS)
                    .collect()
            },
        )
}

/// Where the line passes a place, once for each time it does. Every piece of the line near the
/// place gives a hit of its own, most of them at an end of the piece: of those that follow one
/// another, the nearest to the place is where the line passes it. Takes the distance along the
/// line and the one to it, in the order of the line.
fn once_each(hits: &[(f64, f64)]) -> Vec<f64> {
    let mut passes: Vec<(f64, f64)> = Vec::new();
    let mut before = f64::NEG_INFINITY;
    for &(along, away) in hits {
        match passes.last_mut() {
            Some(pass) if along - before <= ON_WAY_M => {
                if away < pass.1 {
                    *pass = (along, away);
                }
            }
            _ => passes.push((along, away)),
        }
        before = along;
    }
    passes.into_iter().map(|(along, _)| along).collect()
}

/// The stretches of `line` that run along `way`, at least `shortest` meters long. A road that
/// only crosses the route does not: the route has to go as far as the road does between two of
/// its points.
pub(crate) fn along_way(
    line: &Polyline,
    index: &SegmentIndex,
    way: &[LatLng],
    shortest: f64,
) -> Vec<Along> {
    let mut nearby = Nearby::default();
    let mut hits = |at: LatLng| -> Vec<f64> {
        index.find(line, at, Meters::new(ON_WAY_M), &mut nearby);
        let hits = nearby.hits.iter().take(MAX_HITS);
        let mut hits: Vec<(f64, f64)> = hits
            .map(|hit| (hit.along.get(), hit.lateral.get()))
            .collect();
        hits.sort_by(|a, b| a.0.total_cmp(&b.0));
        once_each(&hits)
    };
    let mut pieces: Vec<Along> = Vec::new();
    let points = stepped(way);
    let mut before: Option<(LatLng, Vec<f64>)> = None;
    for &point in &points {
        if pieces.len() >= MAX_PIECES {
            break;
        }
        let here = hits(point);
        if let Some((last, there)) = &before {
            let step = last.distance_to(point).get();
            for &from in there {
                let after = here.partition_point(|at| *at < from);
                let nearest = [after.checked_sub(1), Some(after)]
                    .into_iter()
                    .flatten()
                    .filter_map(|place| here.get(place).copied())
                    .min_by(|a, b| (a - from).abs().total_cmp(&(b - from).abs()));
                let Some(to) = nearest else { break };
                let driven = (to - from).abs();
                if driven >= 0.7 * step && driven <= 1.3 * step + 1.0 && driven > 0.0 {
                    pieces.push(Along {
                        from: from.min(to),
                        to: from.max(to),
                        forward: to > from,
                    });
                }
            }
        }
        before = Some((point, here));
    }
    pieces.sort_by(|a, b| a.from.total_cmp(&b.from));
    let mut joined: Vec<Along> = Vec::new();
    for piece in pieces {
        match joined.last_mut() {
            Some(last) if last.forward == piece.forward && piece.from - last.to <= JOINED_M => {
                last.to = last.to.max(piece.to);
            }
            _ => joined.push(piece),
        }
    }
    joined.retain(|piece| piece.to - piece.from >= shortest);
    joined
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEGREE_M: f64 = 111_195.0;

    fn at(east_m: f64) -> LatLng {
        LatLng::new(0.0, east_m / DEGREE_M).unwrap()
    }

    #[test]
    fn a_line_back_and_forth_over_one_spot_is_read_and_ends() {
        let points = (0..200_000).map(|n| at(if n % 2 == 0 { 0.0 } else { 20.0 }));
        let line = Polyline::new(points.collect()).unwrap();
        let index = SegmentIndex::build(&line);
        let way: Vec<LatLng> = (0..20).map(|n| at(f64::from(n % 2) * 20.0)).collect();
        // What it finds matters less than that it comes back, in time and in memory.
        assert!(along_way(&line, &index, &way, 10.0).len() <= MAX_PIECES);
    }

    #[test]
    fn a_road_with_fewer_points_than_the_route_is_matched_whole() {
        let line = Polyline::new((0..5).map(|n| at(f64::from(n) * 9.0)).collect()).unwrap();
        let index = SegmentIndex::build(&line);
        let found = along_way(&line, &index, &[at(0.0), at(36.0)], 30.0);
        assert_eq!(found.len(), 1, "{found:?}");
        assert!(found[0].from < 1.0 && found[0].to > 35.0 && found[0].forward);
    }

    #[test]
    fn a_road_driven_there_and_back_is_found_both_ways() {
        let there = (0..=20).map(|n| at(f64::from(n) * 9.0));
        let back = (0..20).rev().map(|n| at(f64::from(n) * 9.0));
        let line = Polyline::new(there.chain(back).collect()).unwrap();
        let index = SegmentIndex::build(&line);
        let found = along_way(&line, &index, &[at(0.0), at(100.0)], 30.0);
        let ways: Vec<bool> = found.iter().map(|piece| piece.forward).collect();
        assert_eq!(ways, [true, false], "{found:?}");
    }

    #[test]
    fn a_road_between_two_far_points_is_cut_before_it_is_stepped() {
        assert!(stepped(&[at(0.0), at(15_000_000.0)]).len() <= MAX_WAY_POINTS);
    }
}
