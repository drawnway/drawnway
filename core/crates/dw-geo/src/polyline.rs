use std::f64::consts::FRAC_PI_4;

use crate::latlng::EARTH_RADIUS_M;
use crate::tiles::MAX_LATITUDE;
use crate::{Bearing, GeoError, LatLng, Meters};

/// Upper bound on points in one line. Route files are untrusted input.
const MAX_POINTS: usize = 2_000_000;
/// The same bound as a float, for estimates made before allocating.
const MAX_ADDED_POINTS: f64 = 2_000_000.0;

/// A line of at least two distinct points, with the distance from the start cached per point.
#[derive(Debug, Clone, PartialEq)]
pub struct Polyline {
    points: Vec<LatLng>,
    /// `cumulative[i]` is the distance in meters from the first point to `points[i]`.
    cumulative: Vec<f64>,
    last: LatLng,
    length: f64,
}

/// One stretch of a line between two consecutive points.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Segment {
    pub index: u32,
    pub a: LatLng,
    pub b: LatLng,
    pub start: f64,
    pub end: f64,
}

/// The closest point of a line to some position.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Projection {
    /// Distance from the start of the line to the projected point.
    pub along: Meters,
    /// The projected point, on the line.
    pub point: LatLng,
    /// Distance from the position to the projected point.
    pub lateral: Meters,
    /// Index of the segment the point falls on.
    pub segment: u32,
}

impl Polyline {
    /// Builds a line. Consecutive duplicate points are dropped.
    ///
    /// # Errors
    /// [`GeoError::TooFewPoints`] when fewer than two distinct points remain, and
    /// [`GeoError::TooManyPoints`] above two million points.
    pub fn new(mut points: Vec<LatLng>) -> Result<Self, GeoError> {
        if points.len() > MAX_POINTS {
            return Err(GeoError::TooManyPoints {
                got: points.len(),
                max: MAX_POINTS,
            });
        }
        points.dedup();
        let (Some(&first), Some(&last)) = (points.first(), points.last()) else {
            return Err(GeoError::TooFewPoints(points.len()));
        };
        if points.len() < 2 {
            return Err(GeoError::TooFewPoints(points.len()));
        }
        let mut total = 0.0;
        let mut previous = first;
        let cumulative: Vec<f64> = points
            .iter()
            .map(|&point| {
                total += previous.distance_to(point).get();
                previous = point;
                total
            })
            .collect();
        Ok(Self {
            points,
            cumulative,
            last,
            length: total,
        })
    }

    #[must_use]
    pub fn points(&self) -> &[LatLng] {
        &self.points
    }

    #[must_use]
    pub fn length(&self) -> Meters {
        Meters::new(self.length)
    }

    #[must_use]
    pub fn segment_count(&self) -> usize {
        self.points.len().saturating_sub(1)
    }

    pub(crate) fn segments(&self) -> impl Iterator<Item = Segment> + '_ {
        self.points
            .windows(2)
            .zip(self.cumulative.windows(2))
            .enumerate()
            .filter_map(|(index, (points, distances))| {
                let (&[a, b], &[start, end]) = (points, distances) else {
                    return None;
                };
                Some(Segment {
                    index: u32::try_from(index).ok()?,
                    a,
                    b,
                    start,
                    end,
                })
            })
    }

    pub(crate) fn segment(&self, index: u32) -> Option<Segment> {
        let i = usize::try_from(index).ok()?;
        let &[a, b] = self.points.get(i..i.checked_add(2)?)? else {
            return None;
        };
        let &[start, end] = self.cumulative.get(i..i.checked_add(2)?)? else {
            return None;
        };
        Some(Segment {
            index,
            a,
            b,
            start,
            end,
        })
    }

    /// The closest point of the whole line to `position`. On a tie the earliest one wins.
    #[must_use]
    pub fn project(&self, position: LatLng) -> Projection {
        // A line always has a segment, so the fallback is never used.
        closest(self.segments(), position).unwrap_or_else(|| Projection {
            along: self.length(),
            point: self.last,
            lateral: position.distance_to(self.last),
            segment: 0,
        })
    }

    /// The points worth drawing: every point whose distance along the line, placed between the
    /// points kept around it, would land more than `tolerance` away from it. That keeps more
    /// points than closeness to the drawn line alone, where the pace along the line changes.
    /// The first and last points are always kept.
    ///
    /// The work is bounded, so a line shaped to make this slow comes back less reduced and
    /// never late.
    #[must_use]
    pub fn simplified(&self, tolerance: Meters) -> Vec<LatLng> {
        self.simplified_measured(tolerance)
            .into_iter()
            .map(|(point, _)| point)
            .collect()
    }

    /// [`Self::simplified`] with the distance from the start of this line to each point kept,
    /// measured along every point of the line and not along the points kept.
    ///
    /// A drawing of the simplified line needs it to place a distance along this line: taking
    /// points out shortens some stretches more than others. So a point is taken out only when
    /// its own distance, placed between the points kept around it, lands within `tolerance`
    /// of it. Being close to the line between them is not enough.
    #[must_use]
    pub fn simplified_measured(&self, tolerance: Meters) -> Vec<(LatLng, Meters)> {
        let points = self.points();
        let mut keep = vec![false; points.len()];
        if let Some(first) = keep.first_mut() {
            *first = true;
        }
        if let Some(last) = keep.last_mut() {
            *last = true;
        }
        let mut budget = points.len().saturating_mul(SIMPLIFY_WORK_PER_POINT);
        let mut spans = vec![(0, points.len().saturating_sub(1))];
        while let Some((start, end)) = spans.pop() {
            let inner = points.get(start + 1..end).unwrap_or_default();
            let (Some(&a), Some(&b)) = (points.get(start), points.get(end)) else {
                continue;
            };
            if inner.len() > budget {
                // Out of budget: keep this stretch as it is.
                for flag in keep.get_mut(start..=end).into_iter().flatten() {
                    *flag = true;
                }
                continue;
            }
            budget -= inner.len();
            let from = self.cumulative.get(start).copied().unwrap_or_default();
            let span = self.cumulative.get(end).copied().unwrap_or_default() - from;
            let farthest = inner
                .iter()
                .zip(self.cumulative.get(start + 1..end).unwrap_or_default())
                .enumerate()
                .map(|(offset, (&point, &along))| {
                    let share = if span > 0.0 {
                        (along - from) / span
                    } else {
                        0.0
                    };
                    (
                        start + 1 + offset,
                        meters_from_its_place(a, b, point, share),
                    )
                })
                .max_by(|x, y| x.1.total_cmp(&y.1));
            if let Some((index, distance)) = farthest
                && distance > tolerance.get()
            {
                if let Some(flag) = keep.get_mut(index) {
                    *flag = true;
                }
                spans.push((start, index));
                spans.push((index, end));
            }
        }
        points
            .iter()
            .zip(&self.cumulative)
            .zip(keep)
            .filter_map(|((&point, &along), kept)| kept.then_some((point, Meters::new(along))))
            .collect()
    }

    /// The closest point of one segment to `position`, or `None` for an unknown segment.
    #[must_use]
    pub fn project_on_segment(&self, segment: u32, position: LatLng) -> Option<Projection> {
        self.segment(segment).map(|s| s.project(position))
    }

    /// The point at a distance from the start. The distance is clamped to the line.
    #[must_use]
    pub fn point_at(&self, along: Meters) -> LatLng {
        self.locate(along)
            .map_or(self.last, |(segment, t)| segment.a.lerp(segment.b, t))
    }

    /// The direction of travel at a distance from the start.
    #[must_use]
    pub fn bearing_at(&self, along: Meters) -> Bearing {
        self.locate(along)
            .map_or_else(Bearing::default, |(segment, _)| {
                segment.a.bearing_to(segment.b)
            })
    }

    /// The direction of travel around a distance from the start, taken across `half` to each
    /// side of it. A line recorded from a receiver is jagged in steps of a few meters, and
    /// the direction of one such step is not the way the road goes.
    #[must_use]
    pub fn bearing_around(&self, along: Meters, half: Meters) -> Bearing {
        let from = self.point_at(Meters::new(along.get() - half.get()));
        let to = self.point_at(Meters::new(along.get() + half.get()));
        if from == to {
            self.bearing_at(along)
        } else {
            from.bearing_to(to)
        }
    }

    /// The part of the line between two distances from the start, both clamped to the line.
    ///
    /// # Errors
    /// [`GeoError::EmptySlice`] when the clamped range has no length.
    pub fn slice(&self, from: Meters, to: Meters) -> Result<Self, GeoError> {
        let start = self.clamp(from.get());
        let end = self.clamp(to.get());
        if start >= end {
            return Err(GeoError::EmptySlice {
                from: from.get(),
                to: to.get(),
            });
        }
        let inner = self
            .points
            .iter()
            .zip(&self.cumulative)
            .filter(|&(_, &distance)| distance > start && distance < end)
            .map(|(&point, _)| point);
        let points: Vec<LatLng> = std::iter::once(self.point_at(Meters::new(start)))
            .chain(inner)
            .chain(std::iter::once(self.point_at(Meters::new(end))))
            .collect();
        Self::new(points).map_err(|_| GeoError::EmptySlice {
            from: from.get(),
            to: to.get(),
        })
    }

    /// The same line with extra points, so that no two neighbours are farther apart than
    /// `max_gap`. A line clicked on a map has long straight stretches; matching it against roads
    /// needs points all along them. A `max_gap` that is not positive returns the line unchanged.
    ///
    /// # Errors
    /// [`GeoError::TooManyPoints`] when the result would exceed the point limit.
    pub fn densified(&self, max_gap: Meters) -> Result<Self, GeoError> {
        let gap = max_gap.get();
        if !gap.is_finite() || gap <= 0.0 {
            return Ok(self.clone());
        }
        // The added points alone are checked here; `new` checks the exact total.
        if self.length / gap > MAX_ADDED_POINTS {
            return Err(GeoError::TooManyPoints {
                got: usize::MAX,
                max: MAX_POINTS,
            });
        }
        let mut points = Vec::with_capacity(self.points.len());
        for segment in self.segments() {
            points.push(segment.a);
            let pieces = ((segment.end - segment.start) / gap).ceil();
            let mut piece = 1.0;
            while piece < pieces {
                points.push(segment.a.lerp(segment.b, piece / pieces));
                piece += 1.0;
            }
        }
        points.push(self.last);
        Self::new(points)
    }

    fn clamp(&self, along: f64) -> f64 {
        if along.is_finite() {
            along.clamp(0.0, self.length)
        } else {
            0.0
        }
    }

    /// The segment holding a distance from the start, and the fraction along that segment.
    fn locate(&self, along: Meters) -> Option<(Segment, f64)> {
        let along = self.clamp(along.get());
        let after = self
            .cumulative
            .partition_point(|&distance| distance <= along);
        let last_segment = self.points.len().checked_sub(2)?;
        let index = after.saturating_sub(1).min(last_segment);
        let segment = self.segment(u32::try_from(index).ok()?)?;
        let span = segment.end - segment.start;
        let t = if span > 0.0 {
            (along - segment.start) / span
        } else {
            0.0
        };
        Some((segment, t))
    }
}

impl Segment {
    /// Projects on a flat plane local to the segment: one degree of longitude is scaled by the
    /// cosine of the latitude. The error is negligible at the length of a road segment.
    pub(crate) fn project(&self, position: LatLng) -> Projection {
        let (t, _) = self.nearest(position, 1.0);
        self.at(t, position)
    }

    /// How far along the segment its closest point to `position` is (`0.0..=1.0`), and the
    /// squared distance to it in degrees, with longitude shrunk by `lng_scale`. The squared
    /// distance only orders candidates measured with the same scale; it is not a length.
    pub(crate) fn nearest(&self, position: LatLng, lng_scale: f64) -> (f64, f64) {
        let scale = self.a.lat().to_radians().cos();
        let bx = self.a.lng_to(self.b) * scale;
        let by = self.b.lat() - self.a.lat();
        let px = self.a.lng_to(position) * scale;
        let py = position.lat() - self.a.lat();
        let length_squared = bx * bx + by * by;
        let t = if length_squared > 0.0 {
            ((px * bx + py * by) / length_squared).clamp(0.0, 1.0)
        } else {
            0.0
        };
        // The closest point is found on the segment's own plane; the distance to it is
        // measured on the caller's.
        let d_lng = (self.a.lng_to(position) - self.a.lng_to(self.b) * t) * lng_scale;
        let d_lat = py - by * t;
        (t, d_lng * d_lng + d_lat * d_lat)
    }

    /// The projection for a known fraction along the segment.
    fn at(&self, t: f64, position: LatLng) -> Projection {
        let point = self.a.lerp(self.b, t);
        Projection {
            along: Meters::new(self.start + (self.end - self.start) * t),
            point,
            lateral: position.distance_to(point),
            segment: self.index,
        }
    }
}

/// How many point checks [`Polyline::simplified`] may spend per point of the line. A road
/// needs about the logarithm of its point count.
const SIMPLIFY_WORK_PER_POINT: usize = 64;

/// Distance in meters from `point` to the place `share` of the way from `a` to `b`, on the
/// straight stretch a map draws between them.
///
/// Maps use the Web Mercator projection and join two points with a straight stroke there, so
/// the gap is measured there and turned into meters on the ground at `point`. Measuring on a
/// plane around one end would be wrong for a long stretch far from the equator.
fn meters_from_its_place(a: LatLng, b: LatLng, point: LatLng, share: f64) -> f64 {
    let (bx, by) = (a.lng_to(b).to_radians(), mercator_y(b) - mercator_y(a));
    let (px, py) = (
        a.lng_to(point).to_radians(),
        mercator_y(point) - mercator_y(a),
    );
    let on_map = (px - bx * share).hypot(py - by * share);
    // The same latitude the projection used: past its end the map draws nothing closer.
    on_map * mercator_lat(point).to_radians().cos() * EARTH_RADIUS_M
}

/// The vertical map coordinate of a point, in radians. The projection ends near 85 degrees.
fn mercator_y(point: LatLng) -> f64 {
    (FRAC_PI_4 + mercator_lat(point).to_radians() / 2.0)
        .tan()
        .ln()
}

fn mercator_lat(point: LatLng) -> f64 {
    point.lat().clamp(-MAX_LATITUDE, MAX_LATITUDE)
}

/// The place on the line through `points` nearest to `position`, and how far it is. One point
/// is a line of no length. None with no points.
///
/// Measured on the flat plane around `position`, so that a leg of hundreds of kilometers is
/// right where the position is and not where the leg starts.
#[must_use]
pub fn nearest_on(points: &[LatLng], position: LatLng) -> Option<(LatLng, Meters)> {
    let scale = position.lat().to_radians().cos();
    let next = points.iter().skip(1).chain(points.last());
    let mut best: Option<(LatLng, LatLng, f64, f64)> = None;
    for (&a, &b) in points.iter().zip(next) {
        let (bx, by) = (a.lng_to(b) * scale, b.lat() - a.lat());
        let (px, py) = (a.lng_to(position) * scale, position.lat() - a.lat());
        let length_squared = bx * bx + by * by;
        let t = if length_squared > 0.0 {
            ((px * bx + py * by) / length_squared).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let (dx, dy) = (px - bx * t, py - by * t);
        let distance_squared = dx * dx + dy * dy;
        if best.is_none_or(|(.., closest)| distance_squared < closest) {
            best = Some((a, b, t, distance_squared));
        }
    }
    best.map(|(a, b, t, _)| {
        let place = a.lerp(b, t);
        (place, position.distance_to(place))
    })
}

/// The closest of `segments` to `position`, the first of those as close. None with none.
pub(crate) fn closest(
    segments: impl Iterator<Item = Segment>,
    position: LatLng,
) -> Option<Projection> {
    // Compared on one flat plane, the one around `position`, so that segments at other
    // latitudes are measured with the same ruler. The great-circle distance is worked out
    // once, for the winner, and not for every segment of a long line.
    let scale = position.lat().to_radians().cos();
    let mut best: Option<(Segment, f64, f64)> = None;
    for segment in segments {
        let (t, distance_squared) = segment.nearest(position, scale);
        if best.is_none_or(|(_, _, closest)| distance_squared < closest) {
            best = Some((segment, t, distance_squared));
        }
    }
    best.map(|(segment, t, _)| segment.at(t, position))
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    #[test]
    fn the_nearest_place_is_on_a_side_at_an_end_or_the_only_point() {
        let line = [p(0.0, 0.0), p(0.0, 0.01), p(0.01, 0.01)];
        let (place, away) = nearest_on(&line, p(0.001, 0.005)).unwrap();
        assert!(place.distance_to(p(0.0, 0.005)).get() < 0.1, "{place:?}");
        assert!((away.get() - 111.2).abs() < 0.5, "{away:?}");
        let (end, _) = nearest_on(&line, p(0.02, 0.01)).unwrap();
        assert_eq!(end, p(0.01, 0.01));
        assert_eq!(nearest_on(&line[..1], p(0.0, 0.01)).unwrap().0, p(0.0, 0.0));
        assert_eq!(nearest_on(&[], p(0.0, 0.0)), None);
    }

    #[test]
    fn a_long_straight_line_far_north_is_measured_around_the_position() {
        // A degree of longitude is much shorter at the end of this line than at its start.
        let mut line = [p(65.0, 0.0), p(75.0, 25.0)];
        for way in ["there", "back"] {
            let (_, away) = nearest_on(&line, p(73.5, 19.4)).unwrap();
            assert!((away.get() - 47_600.0).abs() < 500.0, "{way}: {away:?}");
            line.reverse();
        }
    }

    #[test]
    fn the_nearest_place_is_found_across_the_date_line() {
        let line = [p(0.0, 179.999), p(0.0, -179.999)];
        let (_, away) = nearest_on(&line, p(0.0001, -179.9995)).unwrap();
        assert!(away.get() < 12.0, "{away:?}");
    }

    #[test]
    fn a_point_kept_knows_how_far_along_the_full_line_it_is() {
        // Half a kilometer of small zigzags going east, then a straight stretch going north.
        let mut points: Vec<LatLng> = (0..=500)
            .map(|step| {
                let side = if step % 2 == 0 { 0.0 } else { 0.000_004 };
                p(side, f64::from(step) * 0.000_009)
            })
            .collect();
        points.push(p(0.009, 0.0045));
        let line = Polyline::new(points).unwrap();
        let drawn = line.simplified_measured(Meters::new(1.0));
        assert_eq!(drawn.len(), 3);
        let (corner, along) = drawn[1];
        assert_eq!(corner, p(0.0, 500.0 * 0.000_009));
        // The zigzags are gone from the drawing and still count in the distance.
        let straight = p(0.0, 0.0).distance_to(corner).get();
        assert!(along.get() > straight * 1.05, "{} {straight}", along.get());
        assert_eq!(drawn[2].1, line.length());
        assert_eq!(drawn[0].1, Meters::new(0.0));
    }

    #[test]
    fn a_distance_lands_on_the_drawing_where_it_lands_on_the_line() {
        // Half a kilometer of small zigzags going east, then straight on the same way. No point
        // is far from the line between the ends, and the pace along it changes in the middle.
        let mut points: Vec<LatLng> = (0..=500)
            .map(|step| {
                let side = if step % 2 == 0 { 0.0 } else { 0.000_004 };
                p(side, f64::from(step) * 0.000_009)
            })
            .collect();
        points.push(p(0.0, 0.0135));
        let line = Polyline::new(points.clone()).unwrap();
        let drawn = line.simplified_measured(Meters::new(1.0));
        assert!(drawn.len() < 10, "{}", drawn.len());
        for (index, &point) in points.iter().enumerate() {
            let along = line.cumulative[index];
            let after = drawn.partition_point(|(_, kept)| kept.get() < along).max(1);
            let ((a, from), (b, to)) = (drawn[after - 1], drawn[after]);
            let share = (along - from.get()) / (to.get() - from.get());
            let placed = p(
                a.lat() + (b.lat() - a.lat()) * share,
                a.lng() + (b.lng() - a.lng()) * share,
            );
            let off = placed.distance_to(point).get();
            assert!(off <= 1.5, "point {index} is drawn {off} m away");
        }
    }

    #[test]
    fn the_nearest_segment_is_judged_on_one_plane() {
        // A long segment from far north ends where a short one starts on the equator.
        let line = Polyline::new(vec![p(80.0, 0.0), p(0.0, 0.0), p(0.0, 0.005)]).unwrap();
        let found = line.project(p(0.0, 0.01));
        assert_eq!(found.segment, 1);
        assert!((found.lateral.get() - 556.0).abs() < 2.0, "{found:?}");
    }

    #[test]
    fn a_point_is_kept_when_the_map_would_draw_the_line_away_from_it() {
        // On the map, the straight stroke from the first to the last point misses the
        // middle one by hundreds of meters at this latitude.
        let far_north = Polyline::new(vec![p(60.0, 0.0), p(60.5, 0.5), p(61.0, 1.0)]).unwrap();
        assert_eq!(far_north.simplified(Meters::new(1.0)).len(), 3);
        // A point 4 m off a meridian that spans most of a hemisphere.
        let long = Polyline::new(vec![p(80.0, 0.0), p(0.0, 0.00004), p(0.0, 0.0)]).unwrap();
        assert_eq!(long.simplified(Meters::new(1.0)).len(), 3);
        // A corner at the pole, where a plain cosine would shrink any gap to nothing.
        let pole = Polyline::new(vec![p(84.0, 0.0), p(90.0, 1.0), p(84.0, 2.0)]).unwrap();
        assert_eq!(pole.simplified(Meters::new(1.0)).len(), 3);
    }

    #[test]
    fn a_line_is_drawn_with_its_corners_and_without_the_points_between() {
        let degree = 111_195.0;
        let east = (0..=100).map(|i| LatLng::new(0.0, f64::from(i) * 10.0 / degree).unwrap());
        let north = (1..=30).map(|i| LatLng::new(f64::from(i) * 10.0 / degree, 1_000.0 / degree));
        let line = Polyline::new(east.chain(north.map(Result::unwrap)).collect()).unwrap();
        let drawn = line.simplified(Meters::new(1.0));
        assert_eq!(drawn.len(), 3);
        assert_eq!(drawn.first(), line.points().first());
        assert_eq!(drawn.last(), line.points().last());
        // A curve keeps what a straight line through its ends would miss.
        let curve: Vec<LatLng> = (0..=90)
            .map(|i| {
                let angle = f64::from(i).to_radians();
                LatLng::new(angle.sin() * 0.01, angle.cos() * 0.01).unwrap()
            })
            .collect();
        let curve = Polyline::new(curve).unwrap();
        let drawn = curve.simplified(Meters::new(1.0));
        assert!(drawn.len() > 10 && drawn.len() < 91, "{}", drawn.len());
        for &point in curve.points() {
            let simple = Polyline::new(drawn.clone()).unwrap();
            assert!(simple.project(point).lateral.get() <= 1.5);
        }
    }

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    /// An L shape: 0.01 degrees east along the equator, then 0.01 degrees north.
    fn corner() -> Polyline {
        Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.01), p(0.01, 0.01)]).unwrap()
    }

    #[test]
    fn needs_two_distinct_points() {
        assert_eq!(Polyline::new(vec![]), Err(GeoError::TooFewPoints(0)));
        assert_eq!(
            Polyline::new(vec![p(1.0, 1.0), p(1.0, 1.0)]),
            Err(GeoError::TooFewPoints(1))
        );
    }

    #[test]
    fn drops_consecutive_duplicates() {
        let line = Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.0), p(0.0, 0.01)]).unwrap();
        assert_eq!(line.segment_count(), 1);
    }

    #[test]
    fn length_adds_the_segments() {
        let line = corner();
        let leg = p(0.0, 0.0).distance_to(p(0.0, 0.01)).get();
        assert!((line.length().get() - 2.0 * leg).abs() < 0.5);
    }

    #[test]
    fn projects_onto_the_nearest_segment() {
        let line = corner();
        let beside_first_leg = line.project(p(0.0005, 0.005));
        assert_eq!(beside_first_leg.segment, 0);
        assert!((beside_first_leg.lateral.get() - 55.6).abs() < 0.5);
        assert!((beside_first_leg.along.get() - line.length().get() / 4.0).abs() < 1.0);

        let beside_second_leg = line.project(p(0.005, 0.0105));
        assert_eq!(beside_second_leg.segment, 1);
    }

    #[test]
    fn projection_clamps_to_the_ends() {
        let line = corner();
        assert_eq!(line.project(p(0.0, -0.5)).along, Meters::ZERO);
        let past_end = line.project(p(0.5, 0.01));
        assert!((past_end.along.get() - line.length().get()).abs() < 1e-6);
    }

    #[test]
    fn point_at_walks_the_line_and_clamps() {
        let line = corner();
        assert_eq!(line.point_at(Meters::new(-5.0)), p(0.0, 0.0));
        assert_eq!(line.point_at(Meters::new(f64::NAN)), p(0.0, 0.0));
        assert_eq!(line.point_at(Meters::new(1e9)), p(0.01, 0.01));
        let middle = line.point_at(Meters::new(line.length().get() / 2.0));
        assert!(middle.distance_to(p(0.0, 0.01)).get() < 0.5);
    }

    #[test]
    fn bearing_follows_each_leg() {
        let line = corner();
        assert!((line.bearing_at(Meters::new(10.0)).degrees() - 90.0).abs() < 0.01);
        let near_end = Meters::new(line.length().get() - 10.0);
        assert!(line.bearing_at(near_end).degrees().abs() < 0.01);
    }

    #[test]
    fn slice_keeps_the_corner() {
        let line = corner();
        let part = line
            .slice(Meters::new(500.0), Meters::new(1_500.0))
            .unwrap();
        assert_eq!(part.points().len(), 3);
        assert!((part.length().get() - 1_000.0).abs() < 0.5);
        assert!(line.slice(Meters::new(800.0), Meters::new(800.0)).is_err());
        assert!(line.slice(Meters::new(900.0), Meters::new(100.0)).is_err());
    }

    #[test]
    fn densified_fills_long_stretches_and_keeps_the_shape() {
        let line = corner();
        let dense = line.densified(Meters::new(10.0)).unwrap();
        assert!((dense.length().get() - line.length().get()).abs() < 0.01);
        assert!(
            dense.points().contains(&p(0.0, 0.01)),
            "the corner must survive"
        );
        for pair in dense.points().windows(2) {
            assert!(pair[0].distance_to(pair[1]).get() <= 10.01);
        }
        assert_eq!(line.densified(Meters::new(0.0)).unwrap(), line);
        assert_eq!(line.densified(Meters::new(f64::NAN)).unwrap(), line);
        assert!(matches!(
            line.densified(Meters::new(1e-6)),
            Err(GeoError::TooManyPoints { .. })
        ));
    }

    fn arbitrary_line() -> impl Strategy<Value = Polyline> {
        // A random walk near a mid latitude, with steps of up to about 500 m.
        (
            -60.0..60.0f64,
            -170.0..170.0f64,
            prop::collection::vec((-0.005..0.005f64, -0.005..0.005f64), 2..40),
        )
            .prop_filter_map("degenerate line", |(lat, lng, steps)| {
                let mut points = vec![p(lat, lng)];
                let (mut lat, mut lng) = (lat, lng);
                for (d_lat, d_lng) in steps {
                    lat += d_lat;
                    lng += d_lng;
                    points.push(p(lat, lng));
                }
                Polyline::new(points).ok()
            })
    }

    proptest! {
        #[test]
        fn projection_is_on_the_line_and_never_beaten_by_a_vertex(
            line in arbitrary_line(),
            d_lat in -0.02..0.02f64,
            d_lng in -0.02..0.02f64,
        ) {
            let origin = line.points()[0];
            let position = p(origin.lat() + d_lat, origin.lng() + d_lng);
            let projection = line.project(position);
            prop_assert!(projection.along.get() >= 0.0);
            prop_assert!(projection.along.get() <= line.length().get() + 1e-6);
            for vertex in line.points() {
                // Half a meter of slack for the flat approximation.
                prop_assert!(projection.lateral.get() <= position.distance_to(*vertex).get() + 0.5);
            }
            let back = line.point_at(projection.along);
            prop_assert!(back.distance_to(projection.point).get() < 0.01);
        }

        #[test]
        fn two_slices_add_up_to_the_line(line in arbitrary_line(), cut in 0.05..0.95f64) {
            let total = line.length().get();
            let middle = Meters::new(total * cut);
            let head = line.slice(Meters::ZERO, middle).unwrap();
            let tail = line.slice(middle, Meters::new(total)).unwrap();
            prop_assert!((head.length().get() + tail.length().get() - total).abs() < 0.01);
        }
    }
}
