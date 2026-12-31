//! The places that flood around a vehicle on a drive with no route, while it rains hard there. With
//! no line to lay them on, one is ahead when the way the vehicle heads leads into it.

use dw_geo::{Bearing, LatLng, Meters, Polygon, Polyline};
use dw_route::FloodShape;

use crate::free::{BEHIND_M, Offset, in_box};

/// Two stretches this close are one to the driver, as along a route.
pub(crate) const SAME_FLOOD_M: f64 = 300.0;
/// One this close to the last one said is part of the same run.
pub(crate) const FLOOD_RUN_M: f64 = 2_000.0;
/// The points of a road, and those where the way ahead is in an area, are no farther apart than this.
const STEP_M: f64 = 25.0;
/// A road that goes on this near to the way driven, either way along it, is driven on.
const ONWARDS_DEG: f64 = 30.0;
/// A road no farther to the side of the way ahead than this is the one driven. The next one, such as
/// the other side of an avenue, may flood on its own.
const ROAD_SIDE_M: f64 = 12.0;
/// How far inside an area the first point of it told of is.
const INSIDE_M: f64 = 1.0;
/// More points than the roads that flood of the densest city have within reach of a drive.
const MOST_POINTS: usize = 40_000;
/// The longest road that is kept, as many points as all of them together.
const MOST_ROAD_M: f64 = 1_000_000.0;

#[derive(Debug)]
enum Shape {
    /// Its points, each with the way the road goes there.
    Road(Vec<(LatLng, Bearing)>),
    Area(Polygon),
}

#[derive(Debug)]
struct Place {
    shape: Shape,
    /// A point of it, and how far the rest reaches from there.
    middle: LatLng,
    reach_m: f64,
}

impl Place {
    fn of(shape: FloodShape) -> Option<Self> {
        let (shape, points) = match shape {
            FloodShape::Road(points) => {
                let line = Polyline::new(points).ok()?;
                // Looked at before its points are made, for one alone could be far too many.
                if line.length().get() > MOST_ROAD_M {
                    return None;
                }
                let line = line.densified(Meters::new(STEP_M)).ok()?;
                let nexts = line.points().iter().skip(1);
                let ways = line.points().iter().zip(nexts);
                let mut road: Vec<_> = ways.map(|(at, next)| (*at, at.bearing_to(*next))).collect();
                let last = (*line.points().last()?, road.last()?.1);
                road.push(last);
                (Shape::Road(road), line.points().to_vec())
            }
            FloodShape::Area(corners) => {
                let area = Polygon::zone(corners).ok()?;
                let corners = area.corners().to_vec();
                (Shape::Area(area), corners)
            }
        };
        let middle = *points.get(points.len() / 2)?;
        let far = points.iter().map(|point| middle.distance_to(*point).get());
        Some(Self {
            shape,
            middle,
            reach_m: far.fold(0.0, f64::max),
        })
    }

    /// Whether `at` is in the area or by one of the points of the road.
    fn has(&self, at: LatLng) -> bool {
        match &self.shape {
            Shape::Road(points) => points
                .iter()
                .any(|(point, _)| point.distance_to(at).get() <= STEP_M),
            Shape::Area(area) => area.contains(at),
        }
    }

    fn weight(&self) -> usize {
        match &self.shape {
            Shape::Road(points) => points.len(),
            Shape::Area(area) => area.corners().len(),
        }
    }
}

/// Those around where they were read for.
#[derive(Debug, Default)]
pub struct FloodsAround {
    places: Vec<Place>,
}

impl FloodsAround {
    /// Those of `shapes` nearest to `at`, as many as can be looked through at each position. A shape
    /// that makes no place is left out.
    #[must_use]
    pub fn new(shapes: Vec<FloodShape>, at: LatLng) -> Self {
        let mut places: Vec<Place> = shapes.into_iter().filter_map(Place::of).collect();
        let away = |place: &Place| (place.middle.distance_to(at).get() - place.reach_m).max(0.0);
        places.sort_by(|one, other| away(one).total_cmp(&away(other)));
        let mut left = MOST_POINTS;
        places.retain(|place| {
            let fits = place.weight() <= left;
            if fits {
                left -= place.weight();
            }
            fits
        });
        Self { places }
    }

    /// Whether `at`, told of before, is still a place that floods.
    pub(crate) fn has(&self, at: LatLng) -> bool {
        self.places.iter().any(|place| place.has(at))
    }

    pub(crate) fn is_empty(&self) -> bool {
        self.places.is_empty()
    }

    /// Where the way ahead goes into them within `reach_m`, by how far off, nearest first. Places
    /// close to one another come together. The way ahead is straight: past a bend it is known only
    /// once the vehicle has turned.
    pub(crate) fn ahead(
        &self,
        from: LatLng,
        heading: Bearing,
        reach_m: f64,
    ) -> Vec<Vec<(LatLng, f64)>> {
        let mut met: Vec<(LatLng, f64)> = Vec::new();
        let end = from.destination(heading, Meters::new(reach_m));
        let way = Polyline::new(vec![from, end]).ok();
        for place in &self.places {
            if !in_box(from, place.middle, reach_m + place.reach_m) {
                continue;
            }
            match &place.shape {
                Shape::Road(points) => {
                    let near = points.iter().filter(|(at, _)| in_box(from, *at, reach_m));
                    met.extend(near.filter_map(|&(at, goes)| {
                        let turned = goes.difference(heading);
                        let onwards = turned.min(180.0 - turned) <= ONWARDS_DEG;
                        if !onwards {
                            return None;
                        }
                        let offset = Offset::of(from, heading, at);
                        let ahead = offset.along > BEHIND_M && offset.distance <= reach_m;
                        (ahead && offset.side <= ROAD_SIDE_M).then_some((at, offset.distance))
                    }));
                }
                Shape::Area(area) => {
                    for (enters, leaves) in way.iter().flat_map(|way| area.stretches(way)) {
                        let (enters, leaves) = (enters.get(), leaves.get());
                        let mut away = (enters + INSIDE_M).min(f64::midpoint(enters, leaves));
                        while away < leaves {
                            met.push((from.destination(heading, Meters::new(away)), away));
                            away += STEP_M;
                        }
                    }
                }
            }
        }
        met.sort_by(|one, other| one.1.total_cmp(&other.1));
        let mut runs: Vec<Vec<(LatLng, f64)>> = Vec::new();
        for point in met {
            match runs.last_mut() {
                Some(run)
                    if run
                        .last()
                        .is_some_and(|last| point.1 - last.1 <= SAME_FLOOD_M) =>
                {
                    run.push(point);
                }
                _ => runs.push(vec![point]),
            }
        }
        runs
    }
}
