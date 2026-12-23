use std::collections::HashMap;

use crate::polyline::closest;
use crate::{LatLng, Meters, Polyline, Projection};

/// Grid cell size in degrees, about 220 m of latitude.
const CELL_DEGREES: f64 = 0.002;
/// Meters per degree of latitude.
const METERS_PER_DEGREE: f64 = 111_195.0;
/// Above this many cells a query scans the whole line instead of the grid.
const MAX_QUERY_CELLS: i64 = 4_096;
/// Cap on samples per segment while building, for a segment that spans half the globe.
const MAX_SAMPLES: usize = 400_000;
/// Cap on the entries of the whole grid, about 16 MiB of segment ids. A real road line of a
/// million points stays far below it; a line drawn to exhaust memory does not.
const MAX_ENTRIES: usize = 4_000_000;

/// A grid over the segments of one line, to find the segments near a position without scanning
/// the whole line. A line too sprawling for the grid is scanned instead, so the memory used is
/// bounded whatever the file holds.
#[derive(Debug, Clone, Default)]
pub struct SegmentIndex {
    cells: HashMap<(i32, i32), Vec<u32>>,
    /// The grid was given up while building: every query scans the line.
    scan_only: bool,
}

impl SegmentIndex {
    /// An index with no grid: every query scans the line. For a line of a few segments, where
    /// a grid over its whole length would cost more to build than it ever saves.
    #[must_use]
    pub fn scanning() -> Self {
        Self {
            cells: HashMap::new(),
            scan_only: true,
        }
    }

    /// Indexes every segment of `line`.
    #[must_use]
    pub fn build(line: &Polyline) -> Self {
        let mut cells: HashMap<(i32, i32), Vec<u32>> = HashMap::new();
        let mut entries = 0_usize;
        for segment in line.segments() {
            // Samples half a cell apart: every cell the segment crosses is sampled or touches a
            // sampled cell, and queries look one cell beyond their radius.
            let span = (segment.b.lat() - segment.a.lat())
                .abs()
                .max(segment.a.lng_to(segment.b).abs());
            let samples = sample_count(span);
            for step in 0..=samples {
                let point = segment.a.lerp(segment.b, fraction(step, samples));
                let ids = cells.entry(cell_of(point.lat(), point.lng())).or_default();
                if ids.last() != Some(&segment.index) {
                    ids.push(segment.index);
                    entries += 1;
                }
            }
            if entries > MAX_ENTRIES {
                return Self {
                    cells: HashMap::new(),
                    scan_only: true,
                };
            }
        }
        Self {
            cells,
            scan_only: false,
        }
    }

    /// Projections of `position` on every segment of `line` within `radius`, ordered along the
    /// line. `line` must be the line this index was built from.
    #[must_use]
    pub fn within(&self, line: &Polyline, position: LatLng, radius: Meters) -> Vec<Projection> {
        let mut nearby = Nearby::default();
        self.find(line, position, radius, &mut nearby);
        nearby.hits
    }

    /// What [`Polyline::project`] answers, when that is within `radius`, without the look at
    /// every segment of a long line. `line` must be the line this index was built from.
    #[must_use]
    pub fn nearest(
        &self,
        line: &Polyline,
        position: LatLng,
        radius: Meters,
        nearby: &mut Nearby,
    ) -> Option<Projection> {
        self.find(line, position, radius, nearby);
        // Chosen among them as `project` chooses, so that ties end the same way.
        let near = nearby
            .hits
            .iter()
            .filter_map(|hit| line.segment(hit.segment));
        closest(near, position).filter(|projection| projection.lateral.get() <= radius.get())
    }

    /// The same search as [`Self::within`], with the answer left in `nearby.hits`. A caller
    /// that keeps `nearby` between calls, as navigation does for every position, allocates
    /// nothing once the buffers have grown.
    pub fn find(&self, line: &Polyline, position: LatLng, radius: Meters, nearby: &mut Nearby) {
        let Nearby { ids, hits } = nearby;
        hits.clear();
        let radius_m = radius.get();
        if !radius_m.is_finite() || radius_m < 0.0 {
            return;
        }
        let keep = |projection: &Projection| projection.lateral.get() <= radius_m;
        let scan = |hits: &mut Vec<Projection>| {
            hits.extend(line.segments().map(|s| s.project(position)).filter(keep));
        };
        let d_lat = radius_m / METERS_PER_DEGREE;
        let d_lng = d_lat / position.lat().to_radians().cos().max(0.01);
        // The grid does not wrap: a query that reaches the antimeridian scans the line.
        let reaches_edge = position.lng() - d_lng < -180.0 || position.lng() + d_lng > 180.0;
        if self.scan_only || reaches_edge {
            return scan(hits);
        }
        let (lat_min, lng_min) = cell_of(position.lat() - d_lat, position.lng() - d_lng);
        let (lat_max, lng_max) = cell_of(position.lat() + d_lat, position.lng() + d_lng);
        let (lat_min, lat_max) = (lat_min.saturating_sub(1), lat_max.saturating_add(1));
        let (lng_min, lng_max) = (lng_min.saturating_sub(1), lng_max.saturating_add(1));

        let cell_count = (i64::from(lat_max) - i64::from(lat_min) + 1)
            * (i64::from(lng_max) - i64::from(lng_min) + 1);
        if cell_count > MAX_QUERY_CELLS {
            return scan(hits);
        }

        ids.clear();
        ids.extend(
            (lat_min..=lat_max)
                .flat_map(|lat| (lng_min..=lng_max).map(move |lng| (lat, lng)))
                .filter_map(|key| self.cells.get(&key))
                .flatten()
                .copied(),
        );
        ids.sort_unstable();
        ids.dedup();
        hits.extend(
            ids.iter()
                .filter_map(|&id| line.project_on_segment(id, position))
                .filter(keep),
        );
    }
}

/// Buffers for [`SegmentIndex::find`], owned by the caller so they are reused.
#[derive(Debug, Clone, Default)]
pub struct Nearby {
    ids: Vec<u32>,
    /// What the last search found, in route order.
    pub hits: Vec<Projection>,
}

fn cell_of(lat: f64, lng: f64) -> (i32, i32) {
    (cell_coordinate(lat), cell_coordinate(lng))
}

fn cell_coordinate(degrees: f64) -> i32 {
    let cell = (degrees / CELL_DEGREES)
        .floor()
        .clamp(-200_000.0, 200_000.0);
    #[expect(
        clippy::cast_possible_truncation,
        reason = "clamped to a range that fits an i32"
    )]
    let cell = cell as i32;
    cell
}

fn sample_count(span_degrees: f64) -> usize {
    let wanted = (span_degrees / (CELL_DEGREES / 2.0))
        .ceil()
        .clamp(1.0, 400_000.0);
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "clamped to 1..=400000"
    )]
    let wanted = wanted as usize;
    wanted.min(MAX_SAMPLES)
}

fn fraction(step: usize, samples: usize) -> f64 {
    #[expect(clippy::cast_precision_loss, reason = "both values are at most 400000")]
    let t = step as f64 / samples as f64;
    t
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn brute_force(line: &Polyline, position: LatLng, radius: Meters) -> Vec<Projection> {
        line.segments()
            .map(|s| s.project(position))
            .filter(|projection| projection.lateral.get() <= radius.get())
            .collect()
    }

    #[test]
    fn finds_both_passes_of_a_line_that_returns() {
        // Out along one street and back along a parallel one 30 m away.
        let line = Polyline::new(vec![
            p(0.0, 0.0),
            p(0.0, 0.02),
            p(0.00027, 0.02),
            p(0.00027, 0.0),
        ])
        .unwrap();
        let index = SegmentIndex::build(&line);
        let hits = index.within(&line, p(0.0001, 0.01), Meters::new(40.0));
        let segments: Vec<u32> = hits.iter().map(|h| h.segment).collect();
        assert_eq!(segments, vec![0, 2]);
    }

    #[test]
    fn a_long_segment_is_found_far_from_its_ends() {
        let line = Polyline::new(vec![p(10.0, 10.0), p(10.0, 11.0)]).unwrap();
        let index = SegmentIndex::build(&line);
        assert_eq!(
            index
                .within(&line, p(10.0001, 10.5), Meters::new(50.0))
                .len(),
            1
        );
        assert_eq!(
            index.within(&line, p(10.01, 10.5), Meters::new(50.0)),
            vec![]
        );
    }

    #[test]
    fn rejects_a_bad_radius_and_handles_a_huge_one() {
        let line = Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.01)]).unwrap();
        let index = SegmentIndex::build(&line);
        assert_eq!(index.within(&line, p(0.0, 0.0), Meters::new(-1.0)), vec![]);
        assert_eq!(
            index.within(&line, p(0.0, 0.0), Meters::new(f64::NAN)),
            vec![]
        );
        assert_eq!(
            index
                .within(&line, p(5.0, 5.0), Meters::new(5_000_000.0))
                .len(),
            1
        );
    }

    #[test]
    fn a_line_across_the_antimeridian_is_matched_on_both_sides() {
        let line = Polyline::new(vec![p(0.0, 179.99), p(0.0, -179.99)]).unwrap();
        let index = SegmentIndex::build(&line);
        // 20 km of line, not a trip around the globe.
        assert!(line.length().get() < 3_000.0, "{:?}", line.length());
        for lng in [179.995, -179.995, 180.0] {
            let hits = index.within(&line, p(0.0001, lng), Meters::new(50.0));
            assert_eq!(hits.len(), 1, "at {lng}");
        }
    }

    #[test]
    fn a_line_made_to_exhaust_memory_is_scanned_instead_of_indexed() {
        // A zigzag between two far corners: each segment crosses tens of thousands of cells.
        let points: Vec<LatLng> = (0..400)
            .map(|i| {
                let offset = f64::from(i) * 0.0001;
                if i % 2 == 0 {
                    p(-60.0 + offset, -120.0)
                } else {
                    p(60.0 - offset, 59.0)
                }
            })
            .collect();
        let line = Polyline::new(points).unwrap();
        let index = SegmentIndex::build(&line);
        assert!(index.scan_only);
        assert!(index.cells.is_empty());
        let position = p(-60.0, -120.0);
        assert_eq!(
            index.within(&line, position, Meters::new(100.0)),
            brute_force(&line, position, Meters::new(100.0))
        );
    }

    proptest! {
        #[test]
        fn the_nearest_is_that_of_the_whole_line(
            start in (-60.0..60.0f64, -170.0..170.0f64),
            steps in prop::collection::vec((-0.004..0.004f64, -0.004..0.004f64), 2..60),
            offset in (-0.004..0.004f64, -0.004..0.004f64),
            radius in 1.0..400.0f64,
        ) {
            let (mut lat, mut lng) = start;
            let mut points = vec![p(lat, lng)];
            for (d_lat, d_lng) in steps {
                lat += d_lat;
                lng += d_lng;
                points.push(p(lat, lng));
            }
            // And back the same way, so that two passes tie.
            let back: Vec<LatLng> = points.iter().rev().skip(1).copied().collect();
            points.extend(back);
            let Ok(line) = Polyline::new(points) else { return Ok(()); };
            let index = SegmentIndex::build(&line);
            let mut nearby = Nearby::default();
            for position in [p(start.0 + offset.0, start.1 + offset.1), line.points()[1]] {
                let whole = line.project(position);
                let expected = (whole.lateral.get() <= radius).then_some(whole);
                let found = index.nearest(&line, position, Meters::new(radius), &mut nearby);
                prop_assert_eq!(found, expected);
            }
        }

        #[test]
        fn matches_a_full_scan(
            start in (-60.0..60.0f64, -170.0..170.0f64),
            steps in prop::collection::vec((-0.004..0.004f64, -0.004..0.004f64), 2..60),
            offset in (-0.01..0.01f64, -0.01..0.01f64),
            radius in 1.0..800.0f64,
        ) {
            let (mut lat, mut lng) = start;
            let mut points = vec![p(lat, lng)];
            for (d_lat, d_lng) in steps {
                lat += d_lat;
                lng += d_lng;
                points.push(p(lat, lng));
            }
            let Ok(line) = Polyline::new(points) else { return Ok(()); };
            let index = SegmentIndex::build(&line);
            let position = p(start.0 + offset.0, start.1 + offset.1);
            let radius = Meters::new(radius);
            prop_assert_eq!(index.within(&line, position, radius), brute_force(&line, position, radius));
        }
    }
}
