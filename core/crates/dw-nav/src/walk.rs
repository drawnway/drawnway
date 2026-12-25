//! The last piece of a trip, made on foot: from where the vehicle stops to the place itself.

use dw_geo::LatLng;

/// Nearer than this one is there.
const THERE_M: f64 = 40.0;
/// Farther than this nobody is told to walk.
const TOO_FAR_M: f64 = 5_000.0;
/// Streets make a walk longer than the straight line by about this much.
const DETOUR: f64 = 1.3;
/// An unhurried walk, 4.5 km/h.
const WALK_MPS: f64 = 1.25;
/// The compass is told in eight directions.
const DIRECTIONS: f64 = 8.0;

/// An estimate of a walk: no path was looked up.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Walk {
    /// In a straight line.
    pub distance_m: f64,
    pub seconds: f64,
    /// Which way it is, in eighths of a turn from north: 2 is east.
    pub eighth: u8,
}

/// The walk from `from` to `to`. None for one already there, or too far to walk.
#[must_use]
pub fn walk(from: LatLng, to: LatLng) -> Option<Walk> {
    let distance_m = from.distance_to(to).get();
    if !(THERE_M..=TOO_FAR_M).contains(&distance_m) {
        return None;
    }
    let turn = from.bearing_to(to).degrees() * DIRECTIONS / 360.0;
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "rem_euclid of a rounded number keeps it in 0..8"
    )]
    let eighth = turn.round().rem_euclid(DIRECTIONS) as u8;
    Some(Walk {
        distance_m,
        seconds: distance_m * DETOUR / WALK_MPS,
        eighth,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn a_walk_tells_the_way_and_takes_longer_than_the_straight_line() {
        let east = walk(at(0.0, 0.0), at(0.0, 0.003)).unwrap();

        assert_eq!(east.eighth, 2);
        assert!((east.distance_m - 333.6).abs() < 1.0);
        assert!((east.seconds - 347.0).abs() < 2.0);
    }

    #[test]
    fn a_little_west_of_north_is_north() {
        assert_eq!(walk(at(0.0, 0.0), at(0.003, -0.000_1)).unwrap().eighth, 0);
    }

    #[test]
    fn a_place_reached_or_far_away_is_no_walk() {
        assert_eq!(walk(at(0.0, 0.0), at(0.0, 0.000_2)), None);
        assert_eq!(walk(at(0.0, 0.0), at(0.0, 0.1)), None);
    }
}
