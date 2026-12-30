//! Which of the places the driver refuses matter for a line, or for a route not calculated yet.

use dw_geo::{LatLng, Meters, nearest_on};

use crate::avoid_street::END_CLEAR_M;
use crate::refused::{RefusedEntry, RefusedPlace};
use crate::request::MAX_AVOIDED;

/// Nearer the line than this, a refused place can change what a route is asked about.
const MATTERS_M: f64 = 1_000.0;

/// What is written down of a list reaches further than what is compared: the corrected line and
/// the one as drawn are not the same, and a place near one of them must be known to the other.
const WRITTEN_M: f64 = 5_000.0;

/// How far from the straight way a place still counts for a route: a share of its length, bounded.
const MIN_CORRIDOR_M: f64 = 5_000.0;
const MAX_CORRIDOR_M: f64 = 50_000.0;
const CORRIDOR_SHARE: f64 = 4.0;

/// Two spots this close are the same one.
const SAME_SPOT_M: f64 = 40.0;

/// A place this close to the part of a street that is refused is on it.
const ON_PART_M: f64 = 25.0;

/// The stretches of a street are told by a point each, so a place on it can be this far from the
/// nearest.
const NEAR_STREET_M: f64 = 1_000.0;

/// A road of the same name this close is the same street, which can be kept as a single point.
const SAME_TOWN_M: f64 = 20_000.0;

/// What the places near a line are looked for.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NearFor {
    /// To tell whether a change of the list changes anything for the line.
    Comparing,
    /// To write down which list the line was made for.
    Writing,
}

impl NearFor {
    const fn reach_m(self) -> f64 {
        match self {
            Self::Comparing => MATTERS_M,
            Self::Writing => WRITTEN_M,
        }
    }
}

fn is_within(points: &[LatLng], place: LatLng, reach_m: f64) -> bool {
    nearest_on(points, place).is_some_and(|(_, away)| away.get() <= reach_m)
}

impl RefusedPlace {
    /// Whether it is near `line`, or an area the line runs in.
    #[must_use]
    pub fn is_near(&self, line: &[LatLng], what_for: NearFor) -> bool {
        let reach_m = what_for.reach_m();
        let beside = |side: &[LatLng]| {
            side.iter().any(|&place| is_within(line, place, reach_m))
                || line.iter().any(|&place| is_within(side, place, reach_m))
        };
        match self {
            Self::Spot(at) => is_within(line, *at, reach_m),
            Self::Street(street) => beside(
                street
                    .stretch
                    .as_ref()
                    .map_or(street.points.as_slice(), |part| part.points()),
            ),
            Self::Area(area) => {
                // The side of an area can pass by with both its corners far.
                let mut side = area.corners().to_vec();
                side.extend(area.corners().first());
                beside(&side) || line.iter().any(|&place| area.contains(place))
            }
        }
    }
}

/// How far to the side of the straight `way` a road can still be on the route.
fn corridor_m(way: &[LatLng]) -> f64 {
    let length: f64 = way
        .iter()
        .zip(way.iter().skip(1))
        .map(|(from, to)| from.distance_to(*to).get())
        .sum();
    (length / CORRIDOR_SHARE).clamp(MIN_CORRIDOR_M, MAX_CORRIDOR_M)
}

/// How far the nearest of `points` is from the `way`, which is the straight line from the start
/// through the stops to the destination. None when a route there does not come by any of them.
#[must_use]
pub fn away_from_way(points: &[LatLng], way: &[LatLng]) -> Option<Meters> {
    let reach_m = corridor_m(way);
    points
        .iter()
        .filter_map(|&point| nearest_on(way, point))
        .map(|(_, away)| away)
        .filter(|away| away.get() <= reach_m)
        .min_by(|one, other| one.get().total_cmp(&other.get()))
}

/// The spots one route request avoids: the `own` ones of the plan first, then the `kept` ones
/// near the `way`, the nearest first. A spot far from it is not sent at all, nor one at an end or
/// a stop: avoided, its own street could not be reached.
#[must_use]
pub fn spots_to_avoid(own: &[LatLng], kept: &[LatLng], way: &[LatLng]) -> Vec<LatLng> {
    let is_near = |places: &[LatLng], spot: LatLng, reach_m: f64| {
        places
            .iter()
            .any(|place| place.distance_to(spot).get() <= reach_m)
    };
    let mut near: Vec<(LatLng, f64)> = kept
        .iter()
        .filter(|&&spot| !is_near(own, spot, SAME_SPOT_M) && !is_near(way, spot, END_CLEAR_M))
        .filter_map(|&spot| Some((spot, away_from_way(&[spot], way)?.get())))
        .collect();
    near.sort_by(|(_, one), (_, other)| one.total_cmp(other));
    own.iter()
        .copied()
        .chain(near.into_iter().map(|(spot, _)| spot))
        .take(MAX_AVOIDED)
        .collect()
}

impl RefusedEntry {
    /// Whether one of `places` can be on this street, all of which is refused.
    #[must_use]
    pub fn can_hold(&self, places: &[LatLng]) -> bool {
        self.passes_within(places, NEAR_STREET_M)
    }

    fn passes_within(&self, places: &[LatLng], reach_m: f64) -> bool {
        let RefusedPlace::Street(street) = &self.place else {
            return false;
        };
        self.enabled
            && street.stretch.is_none()
            && street.points.iter().any(|point| {
                places
                    .iter()
                    .any(|place| point.distance_to(*place).get() <= reach_m)
            })
    }

    /// Whether this is a refused street where a stop or the destination is: one a route still
    /// ends on after being asked to stay off it, by the `names` of its roads there, or a part
    /// that one of `places` is right on.
    #[must_use]
    pub fn is_at_an_end(&self, names: &[&str], places: &[LatLng]) -> bool {
        let RefusedPlace::Street(street) = &self.place else {
            return false;
        };
        match &street.stretch {
            // Another town can have a street of that name.
            None => {
                self.name
                    .as_deref()
                    .is_some_and(|name| names.contains(&name))
                    && self.passes_within(places, SAME_TOWN_M)
            }
            Some(part) => {
                self.enabled
                    && places
                        .iter()
                        .any(|&place| is_within(part.points(), place, ON_PART_M))
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::{Bearing, Polygon, Polyline};

    use super::*;
    use crate::refused::RefusedStreet;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    /// Ten kilometers east along the equator.
    fn way() -> [LatLng; 2] {
        let start = p(0.0, 0.0);
        [
            start,
            start.destination(Bearing::new(90.0), Meters::new(10_000.0)),
        ]
    }

    /// `north` meters beside the middle of the way.
    fn beside(north: f64) -> LatLng {
        p(0.0, 0.045).destination(Bearing::new(0.0), Meters::new(north))
    }

    fn street(points: Vec<LatLng>, stretch: Option<Vec<LatLng>>) -> RefusedEntry {
        RefusedEntry {
            id: 1,
            name: Some("Long Street".to_owned()),
            enabled: true,
            place: RefusedPlace::Street(RefusedStreet {
                points,
                stretch: stretch.map(|part| Polyline::new(part).unwrap()),
                one_way: false,
            }),
            hours: None,
        }
    }

    #[test]
    fn a_place_matters_near_the_line_and_is_written_down_from_further() {
        for (north, compared, written) in [
            (990.0, true, true),
            (1_010.0, false, true),
            (5_010.0, false, false),
        ] {
            let spot = RefusedPlace::Spot(beside(north));
            assert_eq!(
                spot.is_near(&way(), NearFor::Comparing),
                compared,
                "{north}"
            );
            assert_eq!(spot.is_near(&way(), NearFor::Writing), written, "{north}");
        }
    }

    #[test]
    fn an_area_is_near_by_its_side_and_when_the_line_is_inside() {
        let square = |south: f64, north: f64| {
            let corners = vec![p(south, -1.0), p(south, 1.0), p(north, 1.0), p(north, -1.0)];
            RefusedPlace::Area(Polygon::new(corners).unwrap())
        };
        assert!(square(0.005, 0.5).is_near(&way(), NearFor::Comparing));
        assert!(square(-0.5, 0.5).is_near(&way(), NearFor::Comparing));
        assert!(!square(0.02, 0.5).is_near(&way(), NearFor::Comparing));
    }

    #[test]
    fn a_line_of_one_point_or_none_has_places_near_it_or_not() {
        let spot = RefusedPlace::Spot(p(0.0, 0.001));
        assert!(spot.is_near(&way()[..1], NearFor::Comparing));
        assert!(!spot.is_near(&[], NearFor::Comparing));
    }

    #[test]
    fn the_corridor_is_a_share_of_the_way_and_never_too_thin_or_wide() {
        let far = |km: f64| {
            let start = p(0.0, 0.0);
            [
                start,
                start.destination(Bearing::new(90.0), Meters::new(km * 1_000.0)),
            ]
        };
        for (km, reach) in [(10.0, 5_000.0), (100.0, 25_000.0), (400.0, 50_000.0)] {
            let near = |meters: f64| {
                let side = p(0.0, 0.01).destination(Bearing::new(0.0), Meters::new(meters));
                away_from_way(&[side], &far(km)).is_some()
            };
            assert!(near(reach - 20.0), "{km}");
            assert!(!near(reach + 20.0), "{km}");
        }
        assert_eq!(away_from_way(&[], &way()), None);
        let nearest = away_from_way(&[beside(900.0), beside(300.0)], &way()).unwrap();
        assert!((nearest.get() - 300.0).abs() < 1.0, "{nearest:?}");
    }

    #[test]
    fn the_spots_of_the_plan_go_first_then_the_nearest_kept_ones_with_room() {
        let own = beside(-500.0);
        let kept = [
            beside(800.0),
            beside(200.0),
            beside(-530.0),
            beside(6_000.0),
            way()[1],
        ];
        // One as good as its own, one too far and one at the destination are left out.
        assert_eq!(
            spots_to_avoid(&[own], &kept, &way()),
            [own, beside(200.0), beside(800.0)]
        );
        let many: Vec<LatLng> = (1..=12)
            .map(|step| beside(f64::from(step) * 100.0))
            .collect();
        let sent = spots_to_avoid(&[], &many, &way());
        assert_eq!(sent, many[..MAX_AVOIDED]);
    }

    #[test]
    fn a_whole_street_is_at_an_end_by_its_name_in_the_same_town() {
        let here = beside(0.0);
        let whole = street(vec![beside(15_000.0)], None);
        assert!(whole.is_at_an_end(&["Long Street"], &[here]));
        assert!(!whole.is_at_an_end(&["Other Street"], &[here]));
        assert!(!street(vec![beside(20_500.0)], None).is_at_an_end(&["Long Street"], &[here]));
        assert!(!whole.can_hold(&[here]));
        assert!(street(vec![beside(990.0)], None).can_hold(&[here]));
    }

    #[test]
    fn a_part_of_a_street_is_at_an_end_when_the_place_is_on_it_whatever_the_name() {
        let part = street(vec![], Some(way().to_vec()));
        assert!(part.is_at_an_end(&[], &[beside(20.0)]));
        assert!(!part.is_at_an_end(&["Long Street"], &[beside(30.0)]));
        assert!(!part.can_hold(&[beside(0.0)]));
    }

    #[test]
    fn what_is_switched_off_or_is_no_street_is_at_no_end() {
        let here = [beside(0.0)];
        let mut off = street(here.to_vec(), None);
        off.enabled = false;
        assert!(!off.is_at_an_end(&["Long Street"], &here));
        assert!(!off.can_hold(&here));
        let mut part = street(vec![], Some(way().to_vec()));
        part.enabled = false;
        assert!(!part.is_at_an_end(&[], &here));
        part.enabled = true;
        part.place = RefusedPlace::Spot(here[0]);
        assert!(!part.is_at_an_end(&["Long Street"], &here));
        assert!(!part.can_hold(&here));
    }
}
