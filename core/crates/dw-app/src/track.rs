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

/// The widest the tolerance may get, over all the times a track fills up: wider than this
/// is wider than a street, and the line would no longer say which one was taken.
const WIDEST_TOLERANCE_M: f64 = 32.0;

/// Between two positions this far apart nobody knows the way taken: the signal was gone for
/// blocks, and a straight line through them is not a road.
const GAP_M: f64 = 300.0;

/// A vehicle found this far from where it was last seen, after a pause or with the signal
/// gone, was driven meanwhile, unseen.
const MOVED_WHILE_PAUSED_M: f64 = 50.0;

/// A way shorter than this is a parked vehicle and its drifting receiver, not a route.
const SHORTEST_WAY_M: f64 = 100.0;

/// Past this many stretches seen apart the signal came and went all the way: it is no drive to
/// offer, and only the longest of them are kept.
const MAX_PARTS: usize = 40;

/// How many positions all the stretches before the one under way may have. As a route file they
/// are still of a size that is read again.
const MAX_EARLIER: usize = 200_000;

/// How much of the way was seen.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Seen {
    Whole,
    /// Stretches of it, with others between them that nobody saw.
    InParts,
    /// Too little to tell the way: its beginning is missing, or most of it.
    Hardly,
}

/// The positions of a trip, far enough apart to be worth keeping and never more than
/// [`MAX_POINTS`] of them. A route made of them is followed line by line later, so a track
/// with a stretch nobody saw is no route at all: see [`Self::to_gpx`].
#[derive(Debug)]
pub struct DrivenTrack {
    /// The way since it was last lost sight of, or all of it.
    points: Vec<LatLng>,
    /// The stretches seen before that one.
    earlier: Vec<Vec<LatLng>>,
    tolerance_m: f64,
    /// The vehicle was not followed since the last position kept: the trip was paused or the
    /// signal was gone.
    unseen: bool,
    seen: Seen,
    /// The next position kept begins a stretch of its own.
    apart: bool,
}

impl Default for DrivenTrack {
    fn default() -> Self {
        Self {
            points: Vec::new(),
            earlier: Vec::new(),
            tolerance_m: FIRST_TOLERANCE_M,
            unseen: false,
            seen: Seen::Whole,
            apart: false,
        }
    }
}

impl DrivenTrack {
    pub fn clear(&mut self) {
        *self = Self::default();
    }

    /// The trip was paused or the signal went: the vehicle is not followed until positions
    /// come again, and where it is found then says whether it was driven meanwhile.
    pub const fn lose_sight(&mut self) {
        self.unseen = true;
    }

    /// Part of the way was driven before this track began, as on a trip taken up again after
    /// the app was closed: what follows is not the whole way, however well it is seen.
    pub const fn break_off(&mut self) {
        self.seen = Seen::Hardly;
    }

    /// Keeps the position of a moving vehicle that is a step away from the last one kept,
    /// and farther than the receiver may be wrong by. A receiver standing still drifts, and
    /// its drift is no way driven.
    pub fn record(&mut self, position: LatLng, accuracy: Meters, moving: bool) {
        let Some(&last) = self.points.last() else {
            self.unseen = false;
            self.points.push(position);
            return;
        };
        let moved = last.distance_to(position).get();
        // Judged on a vehicle standing still too: one that arrives slowly after a pause it
        // was driven in has moved all the same.
        self.judge_unseen(moved);
        if !moving {
            return;
        }
        self.unseen = false;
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
            let moved = last.distance_to(position).get();
            self.judge_unseen(moved);
            self.push(position, moved);
        }
    }

    /// A vehicle found away from where it was last followed was driven there unseen.
    const fn judge_unseen(&mut self, moved: f64) {
        if self.unseen && moved > MOVED_WHILE_PAUSED_M {
            self.part();
        }
    }

    /// What is kept from here on is a stretch of its own.
    const fn part(&mut self) {
        self.apart = true;
        if matches!(self.seen, Seen::Whole) {
            self.seen = Seen::InParts;
        }
    }

    fn push(&mut self, position: LatLng, moved: f64) {
        if moved > GAP_M {
            self.part();
        }
        if self.apart {
            self.apart = false;
            let seen = std::mem::take(&mut self.points);
            self.keep_earlier(seen);
        }
        if self.points.len() >= MAX_POINTS {
            self.reduce();
        }
        self.points.push(position);
    }

    /// Puts a stretch with those before the one under way.
    fn keep_earlier(&mut self, seen: Vec<LatLng>) {
        // A position alone is no stretch.
        if seen.len() >= 2 {
            self.earlier.push(seen);
        }
        while self.earlier.len() >= MAX_PARTS
            || (self.earlier.len() > 1
                && self.earlier.iter().map(Vec::len).sum::<usize>() > MAX_EARLIER)
        {
            self.seen = Seen::Hardly;
            self.leave_shortest_out();
        }
    }

    /// Leaves out the shortest of the stretches before this one. The first stays, since the trip
    /// began there. A road is looked for between those on either side, as where nobody saw.
    fn leave_shortest_out(&mut self) {
        let lengths = self.earlier.iter().map(|part| length_of(part));
        let shortest = lengths
            .enumerate()
            .skip(1)
            .min_by(|(_, one), (_, other)| one.total_cmp(other));
        if let Some((index, _)) = shortest {
            self.earlier.remove(index);
        }
    }

    /// Makes room in a full track by taking out the positions that add nothing to its shape,
    /// so the bends stay where they were driven. Each time it fills again more is allowed to
    /// go, up to [`WIDEST_TOLERANCE_M`] over the whole trip. A way that is still full then is no
    /// route to offer. What was seen of it stays as a stretch, and another goes on from its end.
    fn reduce(&mut self) {
        while self.tolerance_m <= WIDEST_TOLERANCE_M {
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
        let last = self.points.last().copied();
        let full = std::mem::replace(&mut self.points, last.into_iter().collect());
        self.keep_earlier(full);
        self.seen = Seen::Hardly;
    }

    /// Whether the positions kept make a way that can be followed again: all of it seen, and
    /// long enough to be one.
    pub fn is_whole(&self) -> bool {
        self.seen == Seen::Whole && self.length_m() >= SHORTEST_WAY_M
    }

    fn length_m(&self) -> f64 {
        length_of(&self.points)
    }

    /// The stretches that were seen, in order, of a way that was not seen whole: roads can be
    /// looked for between them. Empty for a way that is whole or tells too little.
    pub fn parts(&self) -> Vec<Vec<LatLng>> {
        if self.seen != Seen::InParts {
            return Vec::new();
        }
        let parts = self.stretches();
        let seen: f64 = parts.iter().map(|part| length_of(part)).sum();
        if seen < SHORTEST_WAY_M {
            return Vec::new();
        }
        parts
    }

    /// Every stretch seen up to now, whole or not, in order.
    pub fn stretches(&self) -> Vec<Vec<LatLng>> {
        self.earlier
            .iter()
            .chain([&self.points])
            .filter(|part| part.len() >= 2)
            .cloned()
            .collect()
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

fn length_of(line: &[LatLng]) -> f64 {
    line.iter()
        .zip(line.iter().skip(1))
        .map(|(from, to)| from.distance_to(*to).get())
        .sum()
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
        detour.lose_sight();
        detour.record(east_of(north_of(start(), 400.0), 200.0), GOOD, true);
        assert_eq!(detour.to_gpx(), None);

        // A pause that moved nothing, as at a fuel pump, leaves the way whole.
        let mut pump = driven_north(400, 10);
        pump.lose_sight();
        pump.record(north_of(start(), 410.0), GOOD, true);
        pump.record(north_of(start(), 500.0), GOOD, true);
        assert!(pump.to_gpx().is_some());

        // The signal went, and came back a block on: too near to be a gap, and still a
        // stretch nobody saw.
        let mut tunnel = driven_north(400, 10);
        tunnel.lose_sight();
        tunnel.record(north_of(start(), 500.0), GOOD, true);
        tunnel.record(north_of(start(), 600.0), GOOD, true);
        assert_eq!(tunnel.to_gpx(), None);

        // Driven on while paused, then a slow arrival: the last position alone tells.
        let mut crawl = driven_north(400, 10);
        crawl.lose_sight();
        crawl.record(north_of(start(), 600.0), GOOD, false);
        crawl.finish(north_of(start(), 600.0));
        assert_eq!(crawl.to_gpx(), None);
        let mut ended = driven_north(400, 10);
        ended.lose_sight();
        ended.finish(north_of(start(), 600.0));
        assert_eq!(ended.to_gpx(), None);

        // A receiver that drifts while the vehicle waits does not use up the question: the
        // vehicle found far away afterwards was still driven unseen.
        let mut drift = driven_north(400, 10);
        drift.lose_sight();
        drift.record(north_of(start(), 405.0), GOOD, false);
        drift.record(north_of(start(), 600.0), GOOD, true);
        assert_eq!(drift.to_gpx(), None);

        // And the next trip starts with nothing held against it.
        detour.clear();
        assert!(detour.seen == Seen::Whole && !detour.unseen);
    }

    #[test]
    fn a_track_that_filled_too_often_is_given_up_rather_than_flattened() {
        // A long way of bends a street wide and more, that no tolerance may take out.
        let bends = |track: &mut DrivenTrack, from: usize, count: usize| {
            for index in from..from + count {
                let side = if index % 2 == 0 { 0.0 } else { 100.0 };
                let step = f64::from(u32::try_from(index).unwrap()) * 12.0;
                track.record(east_of(north_of(start(), step), side), GOOD, true);
            }
        };
        let mut track = DrivenTrack::default();
        bends(&mut track, 0, MAX_POINTS + 1);
        // Every tolerance up to the widest was tried and the bends are still there: wider
        // would take streets out of the way, so there is no way to give.
        assert!(
            track.tolerance_m > WIDEST_TOLERANCE_M,
            "{}",
            track.tolerance_m
        );
        assert_eq!(track.seen, Seen::Hardly);
        assert_eq!(track.to_gpx(), None);
        // All that was driven is still there, in two stretches that meet.
        let seen = track.stretches();
        let [full, rest] = seen.as_slice() else {
            panic!("{}", seen.len());
        };
        assert_eq!(full.len(), MAX_POINTS);
        assert_eq!(full.last(), rest.first());
        assert_eq!(rest.len(), 2);

        // The widest is for the whole trip: a track that used it up is not reduced again.
        let mut straight = driven_north(1_000, 10);
        straight.tolerance_m = WIDEST_TOLERANCE_M * 2.0;
        straight.points = vec![start(); MAX_POINTS];
        straight.record(north_of(start(), 200.0), GOOD, true);
        assert_eq!(straight.seen, Seen::Hardly);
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

    #[test]
    fn a_way_seen_in_two_stretches_gives_both_and_no_line_between_them() {
        let mut track = driven_north(500, 20);
        assert_eq!(track.parts(), Vec::<Vec<LatLng>>::new(), "whole so far");
        let out = north_of(start(), 1_500.0);
        track.lose_sight();
        track.record(out, GOOD, true);
        track.record(north_of(out, 200.0), GOOD, true);

        let parts = track.parts();
        assert_eq!(parts.len(), 2);
        assert_eq!(parts[0].first(), Some(&north_of(start(), 0.0)));
        assert_eq!(parts[1], [out, north_of(out, 200.0)]);
        assert!(track.to_gpx().is_none());
        track.clear();
        assert_eq!(track.parts(), Vec::<Vec<LatLng>>::new());
    }

    #[test]
    fn of_a_way_in_very_many_stretches_the_shortest_are_left_out() {
        let mut track = DrivenTrack::default();
        // Each is 100 m, but every third, which is 50 m. The first is one of those.
        let ends: Vec<(LatLng, LatLng)> = (0..60)
            .map(|index| {
                let from = north_of(start(), f64::from(index) * 1_000.0);
                let length = if index % 3 == 0 { 50.0 } else { 100.0 };
                (from, north_of(from, length))
            })
            .collect();
        for &(from, to) in &ends {
            track.record(from, GOOD, true);
            track.record(to, GOOD, true);
        }
        let seen = track.stretches();
        assert_eq!(seen.len(), MAX_PARTS);
        // The start and the end of the drive, and no long one missing while a short one is there.
        assert_eq!(seen[0], [ends[0].0, ends[0].1]);
        assert_eq!(seen[MAX_PARTS - 1], [ends[59].0, ends[59].1]);
        let short = seen[1..].iter().filter(|part| length_of(part) < 60.0);
        assert_eq!(short.count(), 0);
    }

    #[test]
    fn stretches_with_too_many_positions_in_all_are_left_out_too() {
        let mut track = DrivenTrack::default();
        let many = MAX_EARLIER / MAX_POINTS + 2;
        for _ in 0..many {
            track.keep_earlier(vec![start(); MAX_POINTS]);
        }
        let kept: usize = track.earlier.iter().map(Vec::len).sum();
        assert!(
            kept <= MAX_EARLIER && kept > MAX_EARLIER - MAX_POINTS,
            "{kept}"
        );
    }

    #[test]
    fn what_was_seen_after_a_trip_is_taken_up_again_is_kept() {
        let mut track = DrivenTrack::default();
        track.break_off();
        for from in [0.0, 1_000.0, 2_000.0] {
            track.record(north_of(start(), from), GOOD, true);
            track.record(north_of(start(), from + 100.0), GOOD, true);
        }
        assert_eq!(track.stretches().len(), 3);
        assert_eq!(track.parts(), Vec::<Vec<LatLng>>::new());
    }

    #[test]
    fn stretches_that_tell_too_little_are_not_given() {
        let mut late = driven_north(500, 20);
        late.break_off();
        assert!(late.parts().is_empty(), "its beginning was not seen");

        let mut lost = DrivenTrack::default();
        for index in 0..100 {
            let from = north_of(start(), f64::from(index) * 1_000.0);
            lost.record(from, GOOD, true);
            lost.record(north_of(from, 100.0), GOOD, true);
        }
        assert!(
            lost.parts().is_empty(),
            "the signal came and went all the way"
        );
    }
}
