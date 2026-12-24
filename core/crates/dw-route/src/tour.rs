//! What a plan can offer with no map and no network: a shorter order for its stops, and the
//! points of a round trip.

use dw_geo::{Bearing, LatLng, Meters};
use std::f64::consts::TAU;

/// The most places put in order at once.
pub const MAX_TOUR: usize = 100;
/// How much longer than a circle the roads around it run, about.
const ROADS_OVER_CIRCLE: f64 = 1.3;
/// Swaps that gain less than this are not worth another look at every pair.
const GAIN_M: f64 = 1.0;

/// Where a tour ends.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TourEnd {
    /// At the last place given.
    Last,
    /// At whichever place is best.
    Any,
    /// Back at the first.
    Start,
}

/// The order to visit `places` in for a short way, as their positions in the list. The first
/// always stays first. Told by the distance over the ground: the roads can make another order
/// better, so this is an offer. With too many places they stay as they are.
#[must_use]
pub fn tour_order(places: &[LatLng], end: TourEnd) -> Vec<usize> {
    let mut order: Vec<usize> = (0..places.len()).collect();
    if places.len() > MAX_TOUR {
        return order;
    }
    let far = |from: usize, to: usize| match (places.get(from), places.get(to)) {
        (Some(from), Some(to)) => from.distance_to(*to).get(),
        _ => 0.0,
    };
    // The places that may move: never the first, and not the last when the tour ends there.
    let movable = places.len() - usize::from(end == TourEnd::Last && places.len() > 1);
    nearest_first(&mut order, movable, far);
    // Every pass that goes on makes the tour shorter, and the count bounds it all the same.
    for _ in 0..places.len() {
        if !shorten(&mut order, movable, end, far) {
            break;
        }
    }
    let as_given: Vec<usize> = (0..places.len()).collect();
    let better = length(&order, end, far) + GAIN_M < length(&as_given, end, far);
    if better { order } else { as_given }
}

fn length(order: &[usize], end: TourEnd, far: impl Fn(usize, usize) -> f64) -> f64 {
    let way: f64 = order
        .windows(2)
        .filter_map(|pair| Some(far(*pair.first()?, *pair.last()?)))
        .sum();
    let home = match (end, order.first(), order.last()) {
        (TourEnd::Start, Some(first), Some(last)) => far(*last, *first),
        _ => 0.0,
    };
    way + home
}

/// Goes each time to the nearest place left.
fn nearest_first(order: &mut [usize], movable: usize, far: impl Fn(usize, usize) -> f64) {
    for next in 1..movable {
        let Some((visited, left)) = order
            .get_mut(..movable)
            .and_then(|it| it.split_at_mut_checked(next))
        else {
            return;
        };
        let Some(here) = visited.last().copied() else {
            return;
        };
        let nearest = (0..left.len()).min_by(|a, b| {
            let away = |index: &usize| left.get(*index).map_or(f64::MAX, |place| far(here, *place));
            away(a).total_cmp(&away(b))
        });
        if let Some(nearest) = nearest {
            left.swap(0, nearest);
        }
    }
}

/// One look at every stretch that would be shorter driven the other way round. Whether one was.
fn shorten(
    order: &mut [usize],
    movable: usize,
    end: TourEnd,
    far: impl Fn(usize, usize) -> f64,
) -> bool {
    let mut shorter = false;
    for from in 1..movable {
        for to in from + 1..movable {
            let ends = (order.get(from - 1), order.get(from), order.get(to));
            let (Some(&before), Some(&first), Some(&last)) = ends else {
                continue;
            };
            let after = match end {
                TourEnd::Start => order.get(to + 1).or_else(|| order.first()),
                TourEnd::Last | TourEnd::Any => order.get(to + 1),
            }
            .copied();
            let leaving = |place| after.map_or(0.0, |after| far(place, after));
            let gain = far(before, first) + leaving(last) - far(before, last) - leaving(first);
            if gain > GAIN_M
                && let Some(stretch) = order.get_mut(from..=to)
            {
                stretch.reverse();
                shorter = true;
            }
        }
    }
    shorter
}

/// The points to pass through for a drive of about `length` that leaves `start` toward
/// `bearing` and comes back to it. The roads decide how long it is in the end.
#[must_use]
pub fn round_trip(start: LatLng, length: Meters, bearing: Bearing) -> [LatLng; 3] {
    let radius = Meters::new(length.get().max(0.0) / ROADS_OVER_CIRCLE / TAU);
    let center = start.destination(bearing, radius);
    [90.0, 0.0, -90.0]
        .map(|turn| center.destination(Bearing::new(bearing.degrees() - turn), radius))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn along(spots: &[f64]) -> Vec<LatLng> {
        spots
            .iter()
            .map(|lng| LatLng::new(0.0, *lng).unwrap())
            .collect()
    }

    #[test]
    fn places_on_a_road_are_visited_as_they_come() {
        let places = along(&[0.0, 0.3, 0.1, 0.2, 0.4]);
        assert_eq!(tour_order(&places, TourEnd::Last), [0, 2, 3, 1, 4]);
        assert_eq!(tour_order(&places, TourEnd::Any), [0, 2, 3, 1, 4]);
    }

    #[test]
    fn the_end_asked_for_is_the_one_kept() {
        let places = along(&[0.0, 0.3, 0.2, 0.1]);
        assert_eq!(tour_order(&places, TourEnd::Last).last(), Some(&3));
        assert_eq!(tour_order(&places, TourEnd::Any), [0, 3, 2, 1]);
    }

    #[test]
    fn a_way_back_home_goes_round_and_never_crosses_itself() {
        let square = [(0.0, 0.0), (0.1, 0.1), (0.0, 0.1), (0.1, 0.0)]
            .map(|(lat, lng)| LatLng::new(lat, lng).unwrap());
        let order = tour_order(&square, TourEnd::Start);
        assert_eq!(order[0], 0);
        assert_eq!(
            order[2], 1,
            "the far corner comes between the near ones: {order:?}"
        );
    }

    #[test]
    fn an_order_that_gains_nothing_is_left_alone() {
        let same = along(&[0.0, 0.1, 0.2, 0.3]);
        assert_eq!(tour_order(&same, TourEnd::Last), [0, 1, 2, 3]);
        assert_eq!(tour_order(&[], TourEnd::Any), Vec::<usize>::new());
        assert_eq!(tour_order(&along(&[0.0]), TourEnd::Last), [0]);
        let many: Vec<f64> = (0..=MAX_TOUR)
            .map(|it| f64::from(u32::try_from(it % 7).unwrap()))
            .collect();
        let kept: Vec<usize> = (0..=MAX_TOUR).collect();
        assert_eq!(tour_order(&along(&many), TourEnd::Any), kept);
    }

    #[test]
    fn a_round_trip_is_about_as_long_as_asked_and_leaves_that_way() {
        let start = LatLng::new(-23.5614, -46.6559).unwrap();
        for toward in [0.0, 120.0, 240.0] {
            let points = round_trip(start, Meters::new(50_000.0), Bearing::new(toward));
            let far = points[1];
            assert!(start.bearing_to(far).difference(Bearing::new(toward)).abs() < 1.0);
            let across = start.distance_to(far).get();
            assert!(
                (across - 50_000.0 / 1.3 / std::f64::consts::PI).abs() < 50.0,
                "{across}"
            );
        }
    }
}
