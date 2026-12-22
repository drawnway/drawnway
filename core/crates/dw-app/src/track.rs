//! The way a trip was driven, kept so that it can become a route to follow again.

use dw_geo::{LatLng, Meters, Polyline};
use dw_route::{DrawnFile, DrawnLine};

/// How far apart two kept positions are: close enough to draw every bend of a street.
const STEP_M: f64 = 10.0;

/// How many positions are kept. A longer drive is reduced, never cut short or left to grow.
const MAX_POINTS: usize = 8_192;

/// How far from the line a position taken out of a full track may lie, the first time.
const FIRST_TOLERANCE_M: f64 = 2.0;

/// A full track is reduced a stretch of this many positions at a time. Each is small enough
/// for the line to be simplified in full, whatever its shape.
const STRETCH: usize = 128;

/// How many times the tolerance may double before a full track is given up: by then it is
/// wider than a street, and the line would no longer say which one was taken.
const MAX_ROUNDS: u32 = 4;

/// Between two positions this far apart nobody knows the way taken: the signal was gone for
/// blocks, and a straight line through them is not a road.
const GAP_M: f64 = 300.0;

/// A vehicle found this far from where it was paused was driven meanwhile, unseen.
const MOVED_WHILE_PAUSED_M: f64 = 50.0;

/// A way shorter than this is a parked vehicle and its drifting receiver, not a route.
const SHORTEST_WAY_M: f64 = 100.0;

/// The positions of a trip, far enough apart to be worth keeping and never more than
/// [`MAX_POINTS`] of them. A route made of them is followed line by line later, so a track
/// with a stretch nobody saw is no route at all: see [`Self::to_gpx`].
#[derive(Debug)]
pub struct DrivenTrack {
    points: Vec<LatLng>,
    tolerance_m: f64,
    /// The trip was paused since the last position kept.
    paused: bool,
    /// A stretch of the way was not seen.
    broken: bool,
}

impl Default for DrivenTrack {
    fn default() -> Self {
        Self {
            points: Vec::new(),
            tolerance_m: FIRST_TOLERANCE_M,
            paused: false,
            broken: false,
        }
    }
}

impl DrivenTrack {
    pub fn clear(&mut self) {
        self.points.clear();
        self.tolerance_m = FIRST_TOLERANCE_M;
        self.paused = false;
        self.broken = false;
    }

    /// The trip was paused: positions are not followed until it goes on.
    pub const fn pause(&mut self) {
        self.paused = true;
    }

    /// Keeps the position of a moving vehicle that is a step away from the last one kept,
    /// and farther than the receiver may be wrong by. A receiver standing still drifts, and
    /// its drift is no way driven.
    pub fn record(&mut self, position: LatLng, accuracy: Meters, moving: bool) {
        let Some(&last) = self.points.last() else {
            self.paused = false;
            self.points.push(position);
            return;
        };
        if !moving {
            return;
        }
        let moved = last.distance_to(position).get();
        if std::mem::take(&mut self.paused) && moved > MOVED_WHILE_PAUSED_M {
            self.broken = true;
        }
        if moved >= STEP_M.max(accuracy.get()) {
            self.push(position, moved);
        }
    }

    /// Keeps where the trip ended, however close to the last position kept, so that the line
    /// reaches the place.
    pub fn finish(&mut self, position: LatLng) {
        if let Some(&last) = self.points.last()
            && last != position
        {
            self.push(position, last.distance_to(position).get());
        }
    }

    fn push(&mut self, position: LatLng, moved: f64) {
        if moved > GAP_M {
            self.broken = true;
        }
        if self.points.len() >= MAX_POINTS {
            self.reduce();
        }
        self.points.push(position);
    }

    /// Makes room in a full track by taking out the positions that add nothing to its shape,
    /// so the bends stay where they were driven. Each time it fills again more is allowed to
    /// go. A way with so many bends that even a wide tolerance leaves it full is given up:
    /// what would be left of it is not the way driven.
    fn reduce(&mut self) {
        for _ in 0..MAX_ROUNDS {
            let tolerance = Meters::new(self.tolerance_m);
            self.tolerance_m *= 2.0;
            let reduced: Vec<LatLng> = self
                .points
                .chunks(STRETCH)
                .flat_map(|stretch| {
                    Polyline::new(stretch.to_vec()).map_or_else(
                        // A lone last position is no line to simplify. It stays.
                        |_| stretch.to_vec(),
                        |line| line.simplified(tolerance),
                    )
                })
                .collect();
            self.points = reduced;
            if self.points.len() <= MAX_POINTS / 2 {
                return;
            }
        }
        self.broken = true;
        self.points.truncate(MAX_POINTS / 2);
    }

    /// Whether the positions kept make a way that can be followed again: all of it seen, and
    /// long enough to be one.
    pub fn is_whole(&self) -> bool {
        !self.broken && self.length_m() >= SHORTEST_WAY_M
    }

    fn length_m(&self) -> f64 {
        self.points
            .iter()
            .zip(self.points.iter().skip(1))
            .map(|(from, to)| from.distance_to(*to).get())
            .sum()
    }

    /// The track as a route file. Absent when it is not [whole](Self::is_whole): a line drawn
    /// across a stretch nobody saw would guide the next drive through whatever stands there.
    pub fn to_gpx(&self) -> Option<String> {
        if !self.is_whole() {
            return None;
        }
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
    use dw_geo::Bearing;

    use super::*;

    const GOOD: Meters = Meters::new(5.0);

    fn start() -> LatLng {
        LatLng::new(48.0, 2.0).unwrap()
    }

    fn north_of(from: LatLng, meters: f64) -> LatLng {
        from.destination(Bearing::new(0.0), Meters::new(meters))
    }

    fn east_of(from: LatLng, meters: f64) -> LatLng {
        from.destination(Bearing::new(90.0), Meters::new(meters))
    }

    /// A track driven north from the start, one position each `step` meters.
    fn driven_north(meters: u32, step: u32) -> DrivenTrack {
        let mut track = DrivenTrack::default();
        for at in (0..=meters).step_by(step as usize) {
            track.record(north_of(start(), f64::from(at)), GOOD, true);
        }
        track
    }

    fn read(track: &DrivenTrack) -> Polyline {
        let file = DrawnFile::from_gpx(track.to_gpx().unwrap().as_bytes()).unwrap();
        file.lines.into_iter().next().unwrap().line
    }

    #[test]
    fn positions_closer_than_a_step_are_not_kept() {
        let track = driven_north(100, 4);
        // Of one position each 4 m, those at 0, 12, 24 and so on up to 96 m.
        assert_eq!(track.points.len(), 9);
    }

    #[test]
    fn a_parked_vehicle_whose_receiver_drifts_drew_no_route() {
        let mut track = DrivenTrack::default();
        assert_eq!(track.to_gpx(), None);
        // Standing still, the receiver says it is 15 to 30 m away, on every side in turn: two
        // such positions are farther apart than it claims to be wrong by.
        for round in 0..40 {
            let drift = 15.0 + f64::from(round % 4) * 5.0;
            let bearing = Bearing::new(f64::from(round) * 97.0 % 360.0);
            let position = start().destination(bearing, Meters::new(drift));
            track.record(position, Meters::new(20.0), false);
        }
        track.finish(start());
        assert_eq!(track.to_gpx(), None, "{:?}", track.points.len());
    }

    #[test]
    fn a_way_with_a_stretch_nobody_saw_is_not_a_route() {
        // The signal came back half a kilometer on.
        let mut lost = driven_north(400, 10);
        lost.record(north_of(start(), 900.0), GOOD, true);
        lost.record(north_of(start(), 1_000.0), GOOD, true);
        assert_eq!(lost.to_gpx(), None);

        // Paused, and found two blocks to the side when the trip went on.
        let mut detour = driven_north(400, 10);
        detour.pause();
        detour.record(east_of(north_of(start(), 400.0), 200.0), GOOD, true);
        assert_eq!(detour.to_gpx(), None);

        // A pause that moved nothing, as at a fuel pump, leaves the way whole.
        let mut pump = driven_north(400, 10);
        pump.pause();
        pump.record(north_of(start(), 410.0), GOOD, true);
        pump.record(north_of(start(), 500.0), GOOD, true);
        assert!(pump.to_gpx().is_some());

        // And the next trip starts with nothing held against it.
        detour.clear();
        assert!(!detour.broken && !detour.paused);
    }

    #[test]
    fn a_long_drive_is_reduced_and_still_runs_from_its_start_to_its_end() {
        let positions = u32::try_from(MAX_POINTS * 3).unwrap();
        let mut track = driven_north(positions * 10, 10);
        let end = north_of(start(), f64::from(positions) * 10.0 + 13.0);
        track.finish(end);
        assert!(track.points.len() <= MAX_POINTS, "{}", track.points.len());

        let line = read(&track);
        assert!(line.points().first().unwrap().distance_to(start()).get() < 0.1);
        assert!(line.points().last().unwrap().distance_to(end).get() < 0.1);
        let driven = start().distance_to(end).get();
        assert!(
            (line.length().get() - driven).abs() < 1.0,
            "{}",
            line.length().get()
        );
    }

    #[test]
    fn a_full_track_keeps_its_corners() {
        // City blocks: 240 m north, 240 m east, again and again, for longer than fits.
        let mut track = DrivenTrack::default();
        let mut corners = vec![start()];
        let mut at = start();
        track.record(at, GOOD, true);
        let blocks = MAX_POINTS / 20 * 3;
        for block in 0..blocks {
            for _ in 0..20 {
                at = if block % 2 == 0 {
                    north_of(at, 12.0)
                } else {
                    east_of(at, 12.0)
                };
                track.record(at, GOOD, true);
            }
            corners.push(at);
        }
        track.finish(at);
        assert!(track.points.len() <= MAX_POINTS, "{}", track.points.len());

        // Every corner driven is still on the line, within the width of a lane.
        let line = read(&track);
        let farthest = corners
            .iter()
            .map(|&corner| line.project(corner).lateral.get())
            .fold(0.0, f64::max);
        assert!(farthest < 3.0, "{farthest}");
    }
}
