//! An area with straight sides, and where a line runs inside it.

use thiserror::Error;

use crate::{LatLng, Meters, Polyline};

/// The fewest and the most corners of a [`Polygon`].
const MIN_CORNERS: usize = 3;
const MAX_CORNERS: usize = 50;
/// A zone of a rules file follows real streets, which a person drawing an area does not.
const MAX_ZONE_CORNERS: usize = 500;
/// The widest and tallest a polygon may be, in degrees. Below it the short way round the globe
/// is never in doubt, and a plane is close enough to the ground.
const MAX_SPAN_DEG: f64 = 10.0;

/// Why corners make no [`Polygon`].
#[derive(Debug, Error, Clone, Copy, PartialEq, Eq)]
pub enum PolygonError {
    #[error("an area needs at least {min} corners that are not on one line, got {got}")]
    TooFewCorners { got: usize, min: usize },
    #[error("an area can have at most {max} corners, got {got}")]
    TooManyCorners { got: usize, max: usize },
    #[error("the sides of the area cross each other")]
    CrossesItself,
    #[error("the area is too large")]
    TooLarge,
}

/// A position on the plane of one polygon: degrees east of its first corner, and latitude. The
/// first is counted the short way round, so an area over the antimeridian is like any other.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Flat {
    x: f64,
    y: f64,
}

impl Flat {
    fn of(origin: LatLng, point: LatLng) -> Self {
        Self {
            x: origin.lng_to(point),
            y: point.lat(),
        }
    }
}

/// Twice the area of a triangle, positive when `c` is to the left of the way from `a` to `b`.
fn turn(a: Flat, b: Flat, c: Flat) -> f64 {
    (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
}

/// Whether `point`, known to be on the line through `a` and `b`, is between them.
fn between(a: Flat, b: Flat, point: Flat) -> bool {
    point.x >= a.x.min(b.x)
        && point.x <= a.x.max(b.x)
        && point.y >= a.y.min(b.y)
        && point.y <= a.y.max(b.y)
}

/// Whether two sides share any point, a touch included.
fn meet((a, b): (Flat, Flat), (c, d): (Flat, Flat)) -> bool {
    let (c_side, d_side) = (turn(a, b, c), turn(a, b, d));
    let (a_side, b_side) = (turn(c, d, a), turn(c, d, b));
    let apart = |one: f64, other: f64| (one > 0.0 && other < 0.0) || (one < 0.0 && other > 0.0);
    (apart(c_side, d_side) && apart(a_side, b_side))
        || (c_side == 0.0 && between(a, b, c))
        || (d_side == 0.0 && between(a, b, d))
        || (a_side == 0.0 && between(c, d, a))
        || (b_side == 0.0 && between(c, d, b))
}

/// The box around a polygon, on its plane.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Bounds {
    min: Flat,
    max: Flat,
}

/// An area with straight sides that do not cross.
#[derive(Debug, Clone, PartialEq)]
pub struct Polygon {
    corners: Vec<LatLng>,
    origin: LatLng,
    sides: Vec<(Flat, Flat)>,
    bounds: Bounds,
}

impl Polygon {
    /// An area with these corners, in order. The last side goes back to the first corner,
    /// which may be given again at the end.
    ///
    /// # Errors
    /// [`PolygonError`] for too few or too many corners, sides that cross or touch, or an area
    /// larger than any city.
    pub fn new(corners: Vec<LatLng>) -> Result<Self, PolygonError> {
        Self::with_most(corners, MAX_CORNERS)
    }

    /// A zone out of published rules, which may have many more corners than one drawn by hand.
    ///
    /// # Errors
    /// As [`Polygon::new`].
    pub fn zone(corners: Vec<LatLng>) -> Result<Self, PolygonError> {
        Self::with_most(corners, MAX_ZONE_CORNERS)
    }

    fn with_most(mut corners: Vec<LatLng>, most: usize) -> Result<Self, PolygonError> {
        // A point given twice in a row, and the first one again at the end, are no corners.
        corners.dedup();
        while corners.len() > 1 && corners.first() == corners.last() {
            corners.pop();
        }
        let too_few = PolygonError::TooFewCorners {
            got: corners.len(),
            min: MIN_CORNERS,
        };
        if corners.len() > most {
            return Err(PolygonError::TooManyCorners {
                got: corners.len(),
                max: most,
            });
        }
        let Some(&origin) = corners.first().filter(|_| corners.len() >= MIN_CORNERS) else {
            return Err(too_few);
        };
        let flat: Vec<Flat> = corners
            .iter()
            .map(|&corner| Flat::of(origin, corner))
            .collect();
        let first = Flat::of(origin, origin);
        let bounds = flat.iter().fold(
            Bounds {
                min: first,
                max: first,
            },
            |bounds, corner| Bounds {
                min: Flat {
                    x: bounds.min.x.min(corner.x),
                    y: bounds.min.y.min(corner.y),
                },
                max: Flat {
                    x: bounds.max.x.max(corner.x),
                    y: bounds.max.y.max(corner.y),
                },
            },
        );
        if bounds.max.x - bounds.min.x > MAX_SPAN_DEG || bounds.max.y - bounds.min.y > MAX_SPAN_DEG
        {
            return Err(PolygonError::TooLarge);
        }
        let next = flat.iter().skip(1).chain(flat.first());
        let sides: Vec<(Flat, Flat)> = flat.iter().copied().zip(next.copied()).collect();
        let on_one_line = sides
            .iter()
            .all(|&(a, b)| flat.iter().all(|&corner| turn(a, b, corner) == 0.0));
        if on_one_line {
            return Err(too_few);
        }
        if crosses_itself(&sides) {
            return Err(PolygonError::CrossesItself);
        }
        Ok(Self {
            corners,
            origin,
            sides,
            bounds,
        })
    }

    /// The corners in order, each once.
    #[must_use]
    pub fn corners(&self) -> &[LatLng] {
        &self.corners
    }

    /// The length of all sides together.
    #[must_use]
    pub fn perimeter(&self) -> Meters {
        let next = self.corners.iter().skip(1).chain(self.corners.first());
        let sides = self.corners.iter().zip(next);
        Meters::new(sides.map(|(a, b)| a.distance_to(*b).get()).sum())
    }

    /// Whether the area goes over the 180th meridian.
    #[must_use]
    pub fn crosses_antimeridian(&self) -> bool {
        let next = self.corners.iter().skip(1).chain(self.corners.first());
        self.corners
            .iter()
            .zip(next)
            .any(|(a, b)| (b.lng() - a.lng()).abs() > 180.0)
    }

    /// Whether `point` is inside.
    #[must_use]
    pub fn contains(&self, point: LatLng) -> bool {
        self.holds(Flat::of(self.origin, point))
    }

    /// Where `line` runs inside, as distances along it, in order and apart from one another.
    #[must_use]
    pub fn stretches(&self, line: &Polyline) -> Vec<(Meters, Meters)> {
        let mut inside: Vec<(f64, f64)> = Vec::new();
        let mut cuts: Vec<f64> = Vec::new();
        for segment in line.segments() {
            // Nearly every segment of a long line ends here, on its latitude alone.
            let (south, north) = (self.bounds.min.y, self.bounds.max.y);
            let (from, to) = (segment.a.lat(), segment.b.lat());
            if (from < south && to < south) || (from > north && to > north) {
                continue;
            }
            let a = Flat::of(self.origin, segment.a);
            // Counted from `a`: the origin can be nearer the other way round the globe.
            let b = Flat {
                x: a.x + segment.a.lng_to(segment.b),
                y: segment.b.lat(),
            };
            let (west, east) = (self.bounds.min.x, self.bounds.max.x);
            if (a.x < west && b.x < west) || (a.x > east && b.x > east) {
                continue;
            }
            cuts.clear();
            cuts.push(0.0);
            cuts.extend(self.sides.iter().filter_map(|&side| cut(a, b, side)));
            cuts.push(1.0);
            cuts.sort_by(f64::total_cmp);
            let length = segment.end - segment.start;
            for (&from, &to) in cuts.iter().zip(cuts.iter().skip(1)) {
                let middle = f64::midpoint(from, to);
                let point = Flat {
                    x: a.x + (b.x - a.x) * middle,
                    y: a.y + (b.y - a.y) * middle,
                };
                if to <= from || !self.holds(point) {
                    continue;
                }
                let (from, to) = (segment.start + length * from, segment.start + length * to);
                match inside.last_mut() {
                    Some(last) if from <= last.1 + TOUCHING_M => last.1 = to,
                    _ => inside.push((from, to)),
                }
            }
        }
        inside
            .into_iter()
            .map(|(from, to)| (Meters::new(from), Meters::new(to)))
            .collect()
    }

    /// The even and odd rule: a ray to the east leaves the area as often as it enters it only
    /// from outside.
    fn holds(&self, point: Flat) -> bool {
        let Bounds { min, max } = self.bounds;
        if point.x < min.x || point.x > max.x || point.y < min.y || point.y > max.y {
            return false;
        }
        let crossed = self.sides.iter().filter(|(a, b)| {
            (a.y > point.y) != (b.y > point.y)
                && point.x < a.x + (b.x - a.x) * (point.y - a.y) / (b.y - a.y)
        });
        crossed.count() % 2 == 1
    }
}

/// Two stretches closer than this are one: a line that turns on the edge of the area.
const TOUCHING_M: f64 = 0.01;

/// Where the way from `a` to `b` crosses a side, as a share of that way.
fn cut(a: Flat, b: Flat, (c, d): (Flat, Flat)) -> Option<f64> {
    let (from, to) = (turn(c, d, a), turn(c, d, b));
    let steep = from - to;
    if steep == 0.0 {
        return None;
    }
    let share = from / steep;
    // One outside the side cuts nothing off and costs only one more look.
    (share > 0.0 && share < 1.0).then_some(share)
}

/// Whether two sides cross or touch. Neighbours share their corner, and may share no more.
fn crosses_itself(sides: &[(Flat, Flat)]) -> bool {
    let last = sides.len().saturating_sub(1);
    sides.iter().enumerate().any(|(index, &one)| {
        sides
            .iter()
            .enumerate()
            .skip(index + 1)
            .any(|(other_index, &other)| {
                if other_index == index + 1 {
                    folds_back(one, other)
                } else if index == 0 && other_index == last {
                    folds_back(other, one)
                } else {
                    meet(one, other)
                }
            })
    })
}

/// Whether the second side goes back over the first, from the corner they share.
fn folds_back((a, corner): (Flat, Flat), (_, b): (Flat, Flat)) -> bool {
    turn(a, corner, b) == 0.0
        && (a.x - corner.x) * (b.x - corner.x) + (a.y - corner.y) * (b.y - corner.y) > 0.0
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn square(south: f64, west: f64, side: f64) -> Polygon {
        let (north, east) = (south + side, west + side);
        Polygon::new(vec![
            p(south, west),
            p(south, east),
            p(north, east),
            p(north, west),
        ])
        .unwrap()
    }

    fn whole(stretches: &[(Meters, Meters)]) -> Vec<(f64, f64)> {
        stretches
            .iter()
            .map(|(from, to)| (from.get().round(), to.get().round()))
            .collect()
    }

    #[test]
    fn a_line_through_the_area_is_inside_between_its_sides() {
        let area = square(-0.001, 0.002, 0.002);
        let line = Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.01)]).unwrap();
        assert_eq!(whole(&area.stretches(&line)), [(222.0, 445.0)]);

        let there_and_back = Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.01), p(0.0, 0.0)]).unwrap();
        assert_eq!(area.stretches(&there_and_back).len(), 2);

        let beside = Polyline::new(vec![p(0.002, 0.0), p(0.002, 0.01)]).unwrap();
        assert_eq!(area.stretches(&beside), []);
    }

    #[test]
    fn a_line_with_corners_inside_is_one_stretch_and_can_start_there() {
        let area = square(0.0, 0.0, 0.01);
        let points = vec![p(0.005, 0.005), p(0.006, 0.005), p(0.006, 0.02)];
        let line = Polyline::new(points).unwrap();
        let inside = area.stretches(&line);
        assert_eq!(inside.len(), 1);
        assert!(inside[0].0.get().abs() < f64::EPSILON);
        assert!((inside[0].1.get() - 667.0).abs() < 1.0);
    }

    #[test]
    fn a_hollow_side_lets_the_line_out_and_in_again() {
        // An open U: the line passes over the gap between its arms.
        let area = Polygon::new(vec![
            p(0.0, 0.0),
            p(0.0, 0.03),
            p(0.02, 0.03),
            p(0.02, 0.02),
            p(0.01, 0.02),
            p(0.01, 0.01),
            p(0.02, 0.01),
            p(0.02, 0.0),
        ])
        .unwrap();
        let line = Polyline::new(vec![p(0.015, -0.01), p(0.015, 0.04)]).unwrap();
        assert_eq!(area.stretches(&line).len(), 2);
        assert!(area.contains(p(0.005, 0.015)));
        assert!(!area.contains(p(0.015, 0.015)));
    }

    #[test]
    fn an_area_over_the_antimeridian_is_like_any_other() {
        let area = Polygon::new(vec![
            p(0.0, 179.99),
            p(0.0, -179.99),
            p(0.01, -179.99),
            p(0.01, 179.99),
        ])
        .unwrap();
        assert!(area.crosses_antimeridian());
        assert!(area.contains(p(0.005, 180.0)) && area.contains(p(0.005, -179.995)));
        assert!(!area.contains(p(0.005, 0.0)));
        let line = Polyline::new(vec![p(0.005, 179.98), p(0.005, -179.98)]).unwrap();
        assert_eq!(area.stretches(&line).len(), 1);
        assert!(!square(0.0, 0.0, 0.01).crosses_antimeridian());
    }

    #[test]
    fn corners_that_make_no_area_are_refused() {
        let few = Polygon::new(vec![p(0.0, 0.0), p(0.0, 1.0), p(0.0, 0.0)]);
        assert!(matches!(few, Err(PolygonError::TooFewCorners { .. })));
        let flat = Polygon::new(vec![p(0.0, 0.0), p(0.0, 1.0), p(0.0, 2.0)]);
        assert!(matches!(flat, Err(PolygonError::TooFewCorners { .. })));
        let many = (0..51)
            .map(|step| {
                let angle = f64::from(step) * 0.1;
                p(angle.sin(), angle.cos())
            })
            .collect();
        assert!(matches!(
            Polygon::new(many),
            Err(PolygonError::TooManyCorners { got: 51, max: 50 })
        ));
        let bow = Polygon::new(vec![p(0.0, 0.0), p(1.0, 1.0), p(1.0, 0.0), p(0.0, 1.0)]);
        assert_eq!(bow, Err(PolygonError::CrossesItself));
        let touching = Polygon::new(vec![
            p(0.0, 0.0),
            p(0.0, 2.0),
            p(1.0, 2.0),
            p(0.0, 1.0),
            p(1.0, 0.0),
        ]);
        assert_eq!(touching, Err(PolygonError::CrossesItself));
        let spike = Polygon::new(vec![p(0.0, 0.0), p(0.0, 2.0), p(0.0, 1.0), p(1.0, 1.0)]);
        assert_eq!(spike, Err(PolygonError::CrossesItself));
        let huge = Polygon::new(vec![p(0.0, 0.0), p(0.0, 20.0), p(20.0, 0.0)]);
        assert_eq!(huge, Err(PolygonError::TooLarge));
    }

    #[test]
    fn a_closed_ring_and_the_same_corners_open_are_one_area() {
        let corners = vec![p(0.0, 0.0), p(0.0, 0.01), p(0.01, 0.01)];
        let mut closed = corners.clone();
        closed.push(corners[0]);
        let area = Polygon::new(closed).unwrap();
        assert_eq!(area.corners(), corners);
        assert!((area.perimeter().get() - 3_796.5).abs() < 2.0);
    }

    proptest! {
        #[test]
        fn what_is_inside_is_never_longer_than_the_line(
            points in proptest::collection::vec((-0.02_f64..0.02, -0.02_f64..0.02), 2..40),
        ) {
            let points = points.into_iter().map(|(lat, lng)| p(lat, lng)).collect();
            if let Ok(line) = Polyline::new(points) {
                let area = square(-0.01, -0.01, 0.02);
                let mut end = 0.0;
                for (from, to) in area.stretches(&line) {
                    prop_assert!(from.get() >= end && to >= from);
                    prop_assert!(to.get() <= line.length().get() + 0.01);
                    end = to.get();
                }
            }
        }
    }
}
