//! Which stretches of a route run along a road of the map, given as its points.

use dw_geo::{LatLng, Meters, Nearby, Polyline, SegmentIndex};
use serde_json::Value;

/// How close to the line a road has to run to be the one driven.
pub(crate) const ON_WAY_M: f64 = 12.0;
/// Points of a road are looked at no farther apart than this.
const STEP_M: f64 = 20.0;
/// Points of one road looked at. A longer one is read this far.
const MAX_WAY_POINTS: usize = 5_000;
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

/// The road with a point at least every [`STEP_M`].
fn stepped(way: &[LatLng]) -> Vec<LatLng> {
    Polyline::new(way.to_vec())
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
        nearby.hits.iter().map(|hit| hit.along.get()).collect()
    };
    let mut pieces: Vec<Along> = Vec::new();
    let points = stepped(way);
    let mut before: Option<(LatLng, Vec<f64>)> = None;
    for &point in &points {
        let here = hits(point);
        if let Some((last, there)) = &before {
            let step = last.distance_to(point).get();
            for &from in there {
                let nearest = here
                    .iter()
                    .copied()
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
