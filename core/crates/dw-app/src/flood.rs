//! The warning before a place that floods. Such stretches come only for the parts of the route
//! where it rains hard, and a city has many: each is shown, and one is said for a run of them.

use dw_geo::{Kph, Meters, Polyline, SegmentIndex};
use dw_route::FloodStretch;

use crate::alerts::{HazardAhead, HazardAlert, HazardKind};

/// One this close after the last one said is part of the same run.
const RUN_M: f64 = 2_000.0;

/// The same place is measured a little apart along another route or in another reading.
const SAME_M: f64 = 50.0;

/// A place told of is looked for on the next route by so many of its points, ends included.
const SAMPLES: u8 = 21;
const LAST_SAMPLE: f64 = 20.0;
const SAME_ROAD_M: f64 = 25.0;
/// Both routes go about the same way along the same road.
const SAME_ROAD_DEG: f64 = 30.0;

/// The parts of some stretches of `old` that `new` goes along too, in meters along `new`: either
/// way, and each time it passes. In order, with those that touch made one.
fn shared(parts: &[(f64, f64)], old: &Polyline, new: &Polyline) -> Vec<(f64, f64)> {
    if parts.is_empty() {
        return Vec::new();
    }
    let index = SegmentIndex::build(new);
    let near = Meters::new(SAME_ROAD_M);
    let on_new = |at: f64| -> Vec<f64> {
        let at = Meters::new(at);
        let goes = old.bearing_around(at, near);
        let mut found = index.within(new, old.point_at(at), near);
        // A street that only crosses it is as near, and goes another way.
        found.retain(|hit| {
            let turned = goes.difference(new.bearing_around(hit.along, near));
            turned.min(180.0 - turned) <= SAME_ROAD_DEG
        });
        // One for each time it passes, the nearest: the ends of the segments beside it are near too.
        found.dedup_by(|next, last| {
            let same_pass = next.along.get() - last.along.get() <= 2.0 * SAME_ROAD_M;
            if same_pass && next.lateral.get() < last.lateral.get() {
                *last = *next;
            }
            same_pass
        });
        found.into_iter().map(|hit| hit.along.get()).collect()
    };
    let mut found: Vec<(f64, f64)> = Vec::new();
    for &(from, to) in parts {
        let step = (to - from) / LAST_SAMPLE;
        let mut before: Vec<f64> = Vec::new();
        for sample in 0..SAMPLES {
            let here = on_new(from + step * f64::from(sample));
            for &a in &before {
                // With a way around between them two points of it are not one stretch.
                let together = here
                    .iter()
                    .filter(|&&b| (b - a).abs() <= step * 1.5 + SAME_M);
                found.extend(together.map(|&b| (a.min(b), a.max(b))));
            }
            before = here;
        }
    }
    found.sort_by(|a, b| a.0.total_cmp(&b.0));
    found.dedup_by(|next, last| {
        let touches = next.0 <= last.1 + 1.0;
        if touches {
            last.1 = last.1.max(next.1);
        }
        touches
    });
    found
}

#[derive(Debug, Clone, Default)]
pub(crate) struct FloodWarning {
    /// In the order they are met.
    ahead: Vec<FloodStretch>,
    /// Those told of, by where they begin and end.
    told: Vec<(f64, f64)>,
    /// Those of them that were said.
    said: Vec<(f64, f64)>,
}

impl FloodWarning {
    /// Takes what is known now in place of what was. What was told of stays told.
    pub(crate) fn take(&mut self, found: &[FloodStretch]) {
        self.ahead = found
            .iter()
            .copied()
            .filter(|part| {
                let (from, to) = (part.from.get(), part.to.get());
                from.is_finite() && to.is_finite() && from < to
            })
            .collect();
        self.ahead
            .sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    }

    /// What was told of, for a route along `new` that takes the place of the one along `old`: the
    /// same place is not told of again, and another as far along it is. Nothing is known of what
    /// floods on the new one yet.
    pub(crate) fn for_next_route(&self, old: &Polyline, new: &Polyline) -> Self {
        Self {
            ahead: Vec::new(),
            told: shared(&self.told, old, new),
            said: shared(&self.said, old, new),
        }
    }

    fn was_told(&self, part: &FloodStretch) -> bool {
        let (from, to) = (part.from.get(), part.to.get());
        self.told
            .iter()
            .any(|told| from < told.1 + SAME_M && told.0 - SAME_M < to)
    }

    fn next(&self, along: Meters) -> Option<FloodStretch> {
        let ahead = self.ahead.iter();
        ahead.copied().find(|part| part.from.get() >= along.get())
    }

    /// The stretch to tell the driver of now, once for each, with how long it goes on.
    pub(crate) fn advance(&mut self, along: Meters, speed: Kph) -> Option<(HazardAlert, Meters)> {
        let kind = HazardKind::Flood;
        // One the driver is in already is told of too, unless it was.
        let next = self.ahead.iter().copied().find(|part| {
            let entered = part.from.get() < along.get();
            part.to.get() > along.get() && !(entered && self.was_told(part))
        })?;
        let (from, to) = (next.from.get(), next.to.get());
        if self.was_told(&next) || from - along.get() > kind.warn_distance(speed) {
            return None;
        }
        self.told.push((from, to));
        // One said further on, after a way around, is not of its run.
        let mut said = self.said.iter();
        let spoken = !said.any(|said| from >= said.0 && from - said.1 <= RUN_M);
        if spoken {
            self.said.push((from, to));
        }
        let left = to - from.max(along.get());
        Some((HazardAlert { kind, spoken }, Meters::new(left)))
    }

    /// The sentence was not taken: the next one of its run is said in its place.
    pub(crate) fn unsaid(&mut self) {
        self.said.pop();
    }

    /// The stretch the driver was told of and has not reached yet.
    pub(crate) fn hazard_ahead(&self, along: Meters) -> Option<HazardAhead> {
        let next = self.next(along)?;
        self.was_told(&next).then(|| HazardAhead {
            kind: HazardKind::Flood,
            distance: Meters::new(next.from.get() - along.get()),
            length: Some(Meters::new(next.to.get() - next.from.get())),
        })
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

    const DEGREE_M: f64 = 111_195.0;

    fn part(from: f64, to: f64) -> FloodStretch {
        FloodStretch {
            from: Meters::new(from),
            to: Meters::new(to),
        }
    }

    /// Where each is told of on the way at a steady speed, and whether it is said.
    fn told(warning: &mut FloodWarning, from: u32, to: u32) -> Vec<(f64, bool)> {
        (from..to)
            .step_by(10)
            .filter_map(|along| {
                let along = f64::from(along);
                let (alert, _) = warning.advance(Meters::new(along), Kph::new(60.0))?;
                Some((along, alert.spoken))
            })
            .collect()
    }

    #[test]
    fn each_is_told_once_and_a_run_of_them_is_said_once() {
        let mut warning = FloodWarning::default();
        warning.take(&[
            part(6_000.0, 6_100.0),
            part(1_000.0, 1_500.0),
            part(2_000.0, 2_100.0),
        ]);
        let all = told(&mut warning, 0, 7_000);
        let said: Vec<bool> = all.iter().map(|one| one.1).collect();
        assert_eq!(said, [true, false, true], "{all:?}");
        assert!(all[0].0 < 700.0, "{all:?}");
    }

    #[test]
    fn a_new_reading_does_not_tell_the_same_place_again() {
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_500.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        warning.take(&[part(1_000.0, 1_500.0), part(9_000.0, 9_100.0)]);
        assert_eq!(told(&mut warning, 900, 1_500), []);
        let ahead = warning.hazard_ahead(Meters::new(950.0)).unwrap();
        assert_eq!(ahead.distance, Meters::new(50.0));
        assert_eq!(ahead.length, Some(Meters::new(500.0)));
        assert_eq!(warning.hazard_ahead(Meters::new(1_600.0)), None);
    }

    #[test]
    fn a_sentence_not_taken_is_said_for_the_next_of_the_run() {
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_100.0), part(2_000.0, 2_100.0)]);
        assert_eq!(told(&mut warning, 0, 1_050).len(), 1);
        warning.unsaid();
        assert!(told(&mut warning, 1_050, 2_000)[0].1);
    }

    #[test]
    fn a_new_route_through_the_same_place_does_not_tell_it_again() {
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_500.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        // The new route begins 900 m into the old one, on the same road, and then turns off it.
        let at = |east: f64, north: f64| LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0, 0.0), at(10_000.0, 0.0)]).unwrap();
        let same = Polyline::new(vec![at(900.0, 0.0), at(5_000.0, 0.0)]).unwrap();
        let mut next = warning.for_next_route(&old, &same);
        next.take(&[part(110.0, 610.0), part(3_500.0, 3_600.0)]);
        assert_eq!(told(&mut next, 0, 100), []);
        assert_eq!(told(&mut next, 700, 3_490).len(), 1);
        // Another street as far ahead was never told of.
        let other = Polyline::new(vec![at(900.0, 0.0), at(900.0, 5_000.0)]).unwrap();
        let mut next = warning.for_next_route(&old, &other);
        next.take(&[part(110.0, 610.0)]);
        assert_eq!(told(&mut next, 0, 100).len(), 1);
    }

    #[test]
    fn a_place_found_later_before_one_told_of_is_told_too() {
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_500.0)]);
        assert_eq!(told(&mut warning, 0, 700).len(), 1);
        warning.take(&[part(800.0, 900.0), part(1_000.0, 1_500.0)]);
        assert_eq!(told(&mut warning, 700, 790).len(), 1);
    }

    #[test]
    fn one_found_with_the_driver_in_it_is_told_with_what_is_left_of_it() {
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 3_000.0)]);
        let (_, left) = warning
            .advance(Meters::new(1_200.0), Kph::new(60.0))
            .unwrap();
        assert_eq!(left, Meters::new(1_800.0));
        assert_eq!(told(&mut warning, 1_210, 3_100), []);
    }

    #[test]
    fn a_way_around_between_two_shared_parts_is_told_of_and_said() {
        let at = |east: f64, north: f64| LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0, 0.0), at(10_000.0, 0.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 2_000.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        // Off the road at 1,250 m, 3 km north, and back on it at 1,750 m.
        let new = Polyline::new(vec![
            at(900.0, 0.0),
            at(1_250.0, 0.0),
            at(1_250.0, 3_000.0),
            at(1_750.0, 3_000.0),
            at(1_750.0, 0.0),
            at(5_000.0, 0.0),
        ])
        .unwrap();
        let mut next = warning.for_next_route(&old, &new);
        next.take(&[
            part(110.0, 350.0),
            part(3_000.0, 3_300.0),
            part(6_860.0, 7_100.0),
        ]);
        let all = told(&mut next, 0, 7_000);
        assert!(all.len() == 1 && all[0].1, "{all:?}");
    }

    #[test]
    fn a_route_that_begins_near_the_end_of_one_told_of_does_not_tell_it_again() {
        let at = |east: f64| LatLng::new(0.0, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0), at(5_000.0)]).unwrap();
        let new = Polyline::new(vec![at(1_965.0), at(5_000.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 2_000.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        let mut next = warning.for_next_route(&old, &new);
        next.take(&[part(0.0, 35.0)]);
        assert_eq!(told(&mut next, 0, 100), []);
    }

    #[test]
    fn a_street_that_only_crosses_one_told_of_is_another_place() {
        let at = |east: f64, north: f64| LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0, 0.0), at(5_000.0, 0.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_400.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        // Straight across, and slanting off from where the new route begins.
        for (new, ahead) in [
            ([at(1_200.0, -900.0), at(1_200.0, 900.0)], (800.0, 1_000.0)),
            ([at(1_200.0, -10.0), at(2_200.0, 990.0)], (20.0, 200.0)),
        ] {
            let new = Polyline::new(new.to_vec()).unwrap();
            let mut next = warning.for_next_route(&old, &new);
            next.take(&[part(ahead.0, ahead.1)]);
            assert_eq!(told(&mut next, 0, 790).len(), 1, "{ahead:?}");
        }
    }

    #[test]
    fn what_was_said_of_a_street_left_behind_silences_nothing() {
        let at = |east: f64, north: f64| LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0, 0.0), at(30_000.0, 0.0)]).unwrap();
        let new = Polyline::new(vec![at(900.0, 0.0), at(900.0, 9_000.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 20_000.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        let mut next = warning.for_next_route(&old, &new);
        next.take(&[part(6_000.0, 6_500.0)]);
        let all = told(&mut next, 0, 5_990);
        assert!(all[0].1, "{all:?}");
    }

    #[test]
    fn a_very_short_stretch_is_not_told_again_on_the_next_route() {
        let at = |east: f64| LatLng::new(0.0, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0), at(5_000.0)]).unwrap();
        let new = Polyline::new(vec![at(900.0), at(5_000.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_010.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        let mut next = warning.for_next_route(&old, &new);
        next.take(&[part(100.0, 110.0)]);
        assert_eq!(told(&mut next, 0, 200), []);
    }

    #[test]
    fn a_place_passed_twice_by_the_next_route_is_not_told_again_either_time() {
        let at = |east: f64| LatLng::new(0.0, east / DEGREE_M).unwrap();
        let old = Polyline::new(vec![at(0.0), at(10_000.0)]).unwrap();
        // There, a turn at 5 km, and the same road back.
        let new = Polyline::new(vec![at(900.0), at(5_000.0), at(0.0)]).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 2_000.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        let mut next = warning.for_next_route(&old, &new);
        next.take(&[part(100.0, 1_100.0), part(7_100.0, 8_100.0)]);
        assert_eq!(told(&mut next, 0, 9_000), []);
        // Nor does what is carried grow with every new route.
        let again = next.for_next_route(&new, &new).for_next_route(&new, &new);
        assert_eq!(again.told.len(), 2, "{:?}", again.told);
    }

    #[test]
    fn what_was_told_does_not_grow_with_each_new_route() {
        let at = |step: u32| LatLng::new(0.0, f64::from(step) * 10.0 / DEGREE_M).unwrap();
        let line = Polyline::new((0..=500).map(at).collect()).unwrap();
        let mut warning = FloodWarning::default();
        warning.take(&[part(1_000.0, 1_010.0)]);
        assert_eq!(told(&mut warning, 0, 900).len(), 1);
        for _ in 0..5 {
            warning = warning.for_next_route(&line, &line);
        }
        let [(from, to)] = warning.told.as_slice() else {
            panic!("{:?}", warning.told)
        };
        assert!((from - 1_000.0).abs() < 0.1, "{from}");
        assert!((to - 1_010.0).abs() < 0.1, "{to}");
    }
}
