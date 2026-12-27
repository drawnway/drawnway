//! How much of a road bends, for the driver who takes a drive for its curves.

use dw_geo::{Meters, Polyline};

use crate::road::RoadChoice;

/// The way the road runs is compared this far apart.
const STEP_M: f64 = 25.0;
/// A road that turns less than this in one step, a radius of over 700 m, drives as a straight one.
const LEAST_BEND_DEG: f64 = 2.0;
/// More than this in one step is a corner between two streets, not a bend of the road.
const MOST_BEND_DEG: f64 = 40.0;
/// More than this in two steps is one too: a bend that tight has a radius of 40 m.
const CORNER_DEG: f64 = 70.0;

/// How much longer a drive may take for its curves.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum Curves {
    Few,
    #[default]
    Many,
    /// As many as there are, up to twice the time.
    Most,
}

impl Curves {
    /// What the time of the quickest route is multiplied by, for the longest drive accepted.
    const fn time_factor(self) -> f64 {
        match self {
            Self::Few => 1.25,
            Self::Many => 1.5,
            Self::Most => 2.0,
        }
    }

    /// How willingly the service takes a highway, from 0 to 1. It has no measure of bends of
    /// its own, and a highway has the fewest.
    pub(crate) const fn use_highways(self) -> f64 {
        match self {
            Self::Few => 0.3,
            Self::Many => 0.1,
            Self::Most => 0.0,
        }
    }
}

/// How much of the `line` runs along bends.
#[must_use]
pub fn bends(line: &Polyline) -> Meters {
    let half = Meters::new(STEP_M / 2.0);
    let mut before = line.bearing_around(half, half);
    let mut turns: Vec<f64> = Vec::new();
    let mut along = STEP_M;
    while along + STEP_M <= line.length().get() {
        let now = line.bearing_around(Meters::new(along + STEP_M / 2.0), half);
        turns.push(now.difference(before));
        before = now;
        along += STEP_M;
    }
    // A corner inside a step is shared between it and the one beside.
    let is_corner = |one: f64, beside: Option<&f64>| {
        beside.is_some_and(|beside| (one + beside).abs() > CORNER_DEG)
    };
    let mut total = 0.0;
    for (at, turn) in turns.iter().enumerate() {
        let previous = at.checked_sub(1).and_then(|at| turns.get(at));
        if (LEAST_BEND_DEG..=MOST_BEND_DEG).contains(&turn.abs())
            && !is_corner(*turn, previous)
            && !is_corner(*turn, turns.get(at + 1))
        {
            total += STEP_M;
        }
    }
    Meters::new(total)
}

/// Puts the route with the most bends first, among those that take no longer than the driver
/// accepts. The others follow in the order the service gave them.
pub(crate) fn curviest_first(choices: &mut [RoadChoice], curves: Curves) {
    for choice in choices.iter_mut() {
        choice.bends = Some(bends(&choice.line));
    }
    let quickest = choices
        .iter()
        .map(|choice| choice.time.get())
        .fold(f64::INFINITY, f64::min);
    let longest = quickest * curves.time_factor();
    let bends_of = |choice: &RoadChoice| choice.bends.map_or(0.0, Meters::get);
    let curviest = choices
        .iter()
        .enumerate()
        .filter(|(_, choice)| choice.time.get() <= longest)
        .max_by(|(at, a), (other, b)| {
            // Of two alike, the one the service prefers.
            bends_of(a).total_cmp(&bends_of(b)).then(other.cmp(at))
        })
        .map(|(at, _)| at);
    if let Some(ahead) = curviest.and_then(|at| choices.get_mut(..=at)) {
        ahead.rotate_right(1);
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::{LatLng, Seconds};

    use super::*;

    /// About a meter, near the equator.
    const M: f64 = 1.0 / 111_195.0;

    fn line(points: impl Iterator<Item = (f64, f64)>) -> Polyline {
        let points = points.map(|(north, east)| LatLng::new(north * M, east * M).unwrap());
        Polyline::new(points.collect()).unwrap()
    }

    /// A road that swings from side to side every 500 m.
    fn winding(km: u32) -> Polyline {
        let points = (0..=km * 50).map(|step| {
            let east = f64::from(step) * 20.0;
            ((east / 80.0).sin() * 60.0, east)
        });
        line(points)
    }

    /// Streets of a town: a corner every `block` meters.
    fn stairs(block: f64) -> Polyline {
        line((0..20).map(|corner| {
            (
                f64::from(corner / 2) * block,
                f64::from((corner + 1) / 2) * block,
            )
        }))
    }

    fn route(line: Polyline, minutes: f64) -> RoadChoice {
        RoadChoice {
            gpx: String::new(),
            line,
            time: Seconds::new(minutes * 60.0),
            has_toll: false,
            has_highway: false,
            has_ferry: false,
            turns: 0,
            via: None,
            roads: Vec::new(),
            bends: None,
            main_roads: Vec::new(),
            straight: None,
        }
    }

    #[test]
    fn a_winding_road_bends_and_the_corners_of_a_town_do_not() {
        let road = winding(5);
        assert!(bends(&road).get() > road.length().get() * 0.6);
        // Wherever in a step the corners fall.
        for block in [200.0, 207.0, 211.0, 218.0] {
            let town = stairs(block);
            assert!(bends(&town).get() < town.length().get() * 0.05, "{block}");
        }
        assert!(bends(&line([(0.0, 0.0), (0.0, 9_000.0)].into_iter())).get() < 1.0);
        assert!(bends(&line([(0.0, 0.0), (0.0, 5.0)].into_iter())).get() < 1.0);
    }

    #[test]
    fn the_curviest_route_comes_first_only_within_the_time_accepted() {
        let straight = || line([(0.0, 0.0), (0.0, 9_000.0)].into_iter());
        let routes = || {
            vec![
                route(straight(), 10.0),
                route(winding(3), 12.0),
                route(winding(9), 18.0),
            ]
        };
        let first = |curves| {
            let mut choices = routes();
            curviest_first(&mut choices, curves);
            assert_eq!(choices.len(), 3);
            choices[0].time.get() / 60.0
        };
        assert!((first(Curves::Few) - 12.0).abs() < 1e-9);
        assert!((first(Curves::Many) - 12.0).abs() < 1e-9);
        assert!((first(Curves::Most) - 18.0).abs() < 1e-9);
    }

    #[test]
    fn routes_alike_stay_as_the_service_gave_them() {
        let mut choices = vec![route(winding(3), 10.0), route(winding(3), 11.0)];
        curviest_first(&mut choices, Curves::Most);
        assert!((choices[0].time.get() - 600.0).abs() < 1e-9);
        curviest_first(&mut [], Curves::Most);
    }
}
