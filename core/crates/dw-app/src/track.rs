//! The way a trip was driven, kept so that it can become a route to follow again.

use dw_geo::{LatLng, Polyline};
use dw_route::{DrawnFile, DrawnLine};

/// How far apart two kept positions are at first: close enough to draw every bend of a street.
const FIRST_STEP_M: f64 = 10.0;

/// How many positions are kept. A longer drive is thinned, never cut short or left to grow.
const MAX_POINTS: usize = 8_192;

/// The positions of a trip, far enough apart to be worth keeping and never more than
/// [`MAX_POINTS`] of them: when it fills, every other one is dropped and the spacing doubles.
#[derive(Debug)]
pub struct DrivenTrack {
    points: Vec<LatLng>,
    step_m: f64,
}

impl Default for DrivenTrack {
    fn default() -> Self {
        Self {
            points: Vec::new(),
            step_m: FIRST_STEP_M,
        }
    }
}

impl DrivenTrack {
    pub fn clear(&mut self) {
        self.points.clear();
        self.step_m = FIRST_STEP_M;
    }

    /// Keeps a position that is a step away from the last one kept.
    pub fn record(&mut self, position: LatLng) {
        let near = self
            .points
            .last()
            .is_some_and(|last| last.distance_to(position).get() < self.step_m);
        if !near {
            self.push(position);
        }
    }

    /// Keeps where the trip ended, however close to the last position kept, so that the line
    /// reaches the place.
    pub fn finish(&mut self, position: LatLng) {
        if self.points.last() != Some(&position) {
            self.push(position);
        }
    }

    fn push(&mut self, position: LatLng) {
        if self.points.len() >= MAX_POINTS {
            let mut keep = false;
            self.points.retain(|_| {
                keep = !keep;
                keep
            });
            self.step_m *= 2.0;
        }
        self.points.push(position);
    }

    /// The track as a route file. Absent when the vehicle never left the spot: there is no
    /// line to follow.
    pub fn to_gpx(&self) -> Option<String> {
        let line = Polyline::new(self.points.clone()).ok()?;
        let lines = vec![DrawnLine { name: None, line }];
        let file = DrawnFile {
            lines,
            waypoints: Vec::new(),
        };
        Some(file.to_gpx())
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::{Bearing, Meters};

    use super::*;

    fn north_of(start: LatLng, meters: f64) -> LatLng {
        start.destination(Bearing::new(0.0), Meters::new(meters))
    }

    fn start() -> LatLng {
        LatLng::new(48.0, 2.0).unwrap()
    }

    #[test]
    fn positions_closer_than_a_step_are_not_kept() {
        let mut track = DrivenTrack::default();
        for index in 0..=25 {
            track.record(north_of(start(), f64::from(index) * 4.0));
        }
        // Of one position each 4 m, those at 0, 12, 24 and so on up to 96 m.
        assert_eq!(track.points.len(), 9);
    }

    #[test]
    fn a_vehicle_that_never_moved_drew_no_route() {
        let mut track = DrivenTrack::default();
        assert_eq!(track.to_gpx(), None);
        track.record(start());
        track.finish(start());
        assert_eq!(track.to_gpx(), None);
    }

    #[test]
    fn a_long_drive_is_thinned_and_still_runs_from_its_start_to_its_end() {
        let mut track = DrivenTrack::default();
        let positions = u32::try_from(MAX_POINTS * 3).unwrap();
        for index in 0..positions {
            track.record(north_of(start(), f64::from(index) * FIRST_STEP_M));
        }
        let end = north_of(start(), f64::from(positions) * FIRST_STEP_M + 3.0);
        track.finish(end);
        assert!(track.points.len() <= MAX_POINTS, "{}", track.points.len());
        assert!(track.points.len() > MAX_POINTS / 2);

        let file = DrawnFile::from_gpx(track.to_gpx().unwrap().as_bytes()).unwrap();
        let line = &file.lines.first().unwrap().line;
        assert!(line.points().first().unwrap().distance_to(start()).get() < 0.1);
        assert!(line.points().last().unwrap().distance_to(end).get() < 0.1);
        // Thinning cuts no corner on a straight road: the length is the one driven.
        let driven = start().distance_to(end).get();
        assert!(
            (line.length().get() - driven).abs() < 1.0,
            "{}",
            line.length().get()
        );
    }
}
