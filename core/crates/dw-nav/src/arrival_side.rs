//! The side of the road a destination stands on, as seen arriving.

use dw_geo::LatLng;

use crate::event::Side;

/// Nearer the line than this, a place is on the road as far as a phone can tell.
const ON_ROAD_M: f64 = 4.0;
/// Farther than this from the end of the route, a place is not what the route arrives at.
const OFF_END_M: f64 = 80.0;
/// The last piece of the line this long says which way the vehicle arrives.
const HEADING_M: f64 = 10.0;

/// The side `destination` stands on at the end of `line`. None when it cannot be told: too
/// near the road, too far from the end, straight ahead, or a line too short.
#[must_use]
pub fn arrival_side(line: &[LatLng], destination: LatLng) -> Option<Side> {
    let end = *line.last()?;
    let from = line
        .iter()
        .rev()
        .find(|point| point.distance_to(end).get() >= HEADING_M)?;
    let away = end.distance_to(destination).get();
    if away > OFF_END_M {
        return None;
    }
    let turned = (end.bearing_to(destination).degrees() - from.bearing_to(end).degrees())
        .to_radians()
        .sin();
    let across = away * turned;
    (across.abs() >= ON_ROAD_M).then_some(if across > 0.0 {
        Side::Right
    } else {
        Side::Left
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    /// A short synthetic street eastward along the equator, about 111 m.
    fn east() -> Vec<LatLng> {
        vec![at(0.0, 0.0), at(0.0, 0.001)]
    }

    #[test]
    fn the_side_is_told_as_seen_arriving() {
        assert_eq!(arrival_side(&east(), at(0.000_1, 0.001)), Some(Side::Left));
        assert_eq!(
            arrival_side(&east(), at(-0.000_1, 0.001)),
            Some(Side::Right)
        );
        let west: Vec<LatLng> = east().into_iter().rev().collect();
        assert_eq!(arrival_side(&west, at(0.000_1, 0.0)), Some(Side::Right));
    }

    #[test]
    fn nothing_is_said_when_it_cannot_be_told() {
        // On the road, straight ahead, too far off, and lines with no heading.
        assert_eq!(arrival_side(&east(), at(0.000_01, 0.001)), None);
        assert_eq!(arrival_side(&east(), at(0.0, 0.001_2)), None);
        assert_eq!(arrival_side(&east(), at(0.002, 0.001)), None);
        assert_eq!(arrival_side(&[], at(0.000_1, 0.001)), None);
        assert_eq!(arrival_side(&[at(0.0, 0.001)], at(0.000_1, 0.001)), None);
    }
}
