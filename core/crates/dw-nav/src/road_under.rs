//! The name of the road the vehicle is on, out of the roads the map has around it.

use dw_geo::{Bearing, LatLng, nearest_on};

/// The vehicle is on a road this near and at most this far from its direction.
const ON_ROAD_M: f64 = 15.0;
const SAME_WAY_DEG: f64 = 35.0;

/// Of a road with two carriageways the map may name one only, and the vehicle is on the other.
const OTHER_CARRIAGEWAY_M: f64 = 30.0;

/// How much nearer another road has to be to take over from the one shown.
const KEEP_M: f64 = 6.0;

/// A road of the map with a name.
#[derive(Debug, Clone, PartialEq)]
pub struct NamedRoad {
    pub name: String,
    pub lines: Vec<Vec<LatLng>>,
}

impl NamedRoad {
    /// How far the road is, counting only where it runs the way the vehicle does, either way.
    fn away_from(&self, at: LatLng, heading: Bearing) -> f64 {
        self.lines
            .iter()
            .flat_map(|line| line.windows(2))
            .filter_map(|ends| {
                let [from, to] = ends else { return None };
                let apart = from.bearing_to(*to).difference(heading);
                let same_way = apart.min(180.0 - apart) <= SAME_WAY_DEG;
                same_way.then(|| nearest_on(ends, at)).flatten()
            })
            .map(|(_, away)| away.get())
            .fold(f64::INFINITY, f64::min)
    }
}

/// The name of the road under `at` for a vehicle heading `heading`, either way along it. The
/// name `shown` now is kept while its road is about as near as the best one, so that two roads
/// side by side do not take turns. A name a little farther is taken when it is the only one
/// there, as of the other carriageway. None on a road with no name, and between roads.
#[must_use]
pub fn road_under<'a>(
    roads: &'a [NamedRoad],
    at: LatLng,
    heading: Bearing,
    shown: Option<&str>,
) -> Option<&'a str> {
    let mut under: Option<(&str, f64)> = None;
    let mut beside: Option<&str> = None;
    let mut names_differ = false;
    for road in roads {
        let name = road.name.as_str();
        let away = road.away_from(at, heading);
        if away > OTHER_CARRIAGEWAY_M {
            continue;
        }
        names_differ |= beside.is_some_and(|other| other != name);
        beside = Some(name);
        let counted = if shown == Some(name) {
            away - KEEP_M
        } else {
            away
        };
        if away <= ON_ROAD_M && under.is_none_or(|(_, best)| counted < best) {
            under = Some((name, counted));
        }
    }
    match under {
        Some((name, _)) => Some(name),
        None => beside.filter(|_| !names_differ),
    }
}

#[cfg(test)]
mod tests {
    use std::slice::from_ref;

    use dw_geo::Meters;

    use super::*;

    fn at(east: f64, north: f64) -> LatLng {
        LatLng::new(0.0, 0.0)
            .unwrap()
            .destination(Bearing::new(90.0), Meters::new(east))
            .destination(Bearing::new(0.0), Meters::new(north))
    }

    fn northward(name: &str, east: f64) -> NamedRoad {
        NamedRoad {
            name: name.to_owned(),
            lines: vec![vec![at(east, -500.0), at(east, 500.0)]],
        }
    }

    fn under<'a>(
        roads: &'a [NamedRoad],
        east: f64,
        heading: f64,
        shown: Option<&str>,
    ) -> Option<&'a str> {
        road_under(roads, at(east, 100.0), Bearing::new(heading), shown)
    }

    #[test]
    fn a_road_counts_only_where_it_runs_the_way_of_the_vehicle() {
        let roads = [northward("Main Street", 0.0)];
        for heading in [0.0, 34.0, 146.0, 181.0, 326.0, 359.0] {
            assert_eq!(
                under(&roads, 2.0, heading, None),
                Some("Main Street"),
                "{heading}"
            );
        }
        for heading in [36.0, 90.0, 144.0, 216.0, 324.0] {
            assert_eq!(under(&roads, 2.0, heading, None), None, "{heading}");
        }
    }

    #[test]
    fn a_road_a_little_farther_is_named_only_when_no_other_is_there() {
        let main = northward("Main Street", 0.0);
        let side = northward("Side Road", 45.0);
        let other_half = northward("Main Street", 45.0);
        assert_eq!(under(from_ref(&main), 29.0, 0.0, None), Some("Main Street"));
        assert_eq!(under(from_ref(&main), 31.0, 0.0, None), None);
        assert_eq!(under(&[main.clone(), side], 24.0, 0.0, None), None);
        assert_eq!(
            under(&[main, other_half], 24.0, 0.0, None),
            Some("Main Street")
        );
    }

    #[test]
    fn the_name_shown_stays_until_another_road_is_clearly_nearer() {
        let roads = [northward("Main Street", 0.0), northward("Side Road", 12.0)];
        let shown = Some("Main Street");
        assert_eq!(under(&roads, 7.0, 0.0, None), Some("Side Road"));
        assert_eq!(under(&roads, 7.0, 0.0, shown), Some("Main Street"));
        assert_eq!(under(&roads, 11.0, 0.0, shown), Some("Side Road"));
        assert_eq!(under(&[], 0.0, 0.0, shown), None);
    }
}
