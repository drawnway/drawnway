//! Where the sun stands, to tell day from night at a place. The map and the screen go dark
//! when it sets, as the road does.

use crate::LatLng;

/// The sun counts as down below this height: the angle at which its upper edge meets the
/// horizon, with the bending of light in the air.
const SUNSET_DEG: f64 = -0.833;

const MS_PER_DAY: f64 = 86_400_000.0;
/// Days from 1970-01-01 00:00 UTC to 2000-01-01 12:00 UTC, the start the formulas count from.
const UNIX_TO_J2000_DAYS: f64 = 10_957.5;

/// The height of the sun over the horizon at `place`, in degrees, at `unix_ms` milliseconds
/// since 1970 UTC. Negative when it is below. Good to a few hundredths of a degree for this
/// century, which is seconds of error in the time of a sunset.
#[must_use]
pub fn sun_elevation_deg(place: LatLng, unix_ms: i64) -> f64 {
    sun_position(place, unix_ms).0
}

/// The height of the sun over the horizon, as [`sun_elevation_deg`], and the direction it
/// stands in, in degrees clockwise from north.
#[must_use]
pub fn sun_position(place: LatLng, unix_ms: i64) -> (f64, f64) {
    #[expect(
        clippy::cast_precision_loss,
        reason = "milliseconds of any date in use fit the 53 bits a f64 holds exactly"
    )]
    let days = unix_ms as f64 / MS_PER_DAY - UNIX_TO_J2000_DAYS;

    // The low precision formulas of the Astronomical Almanac.
    let mean_anomaly = (357.529 + 0.985_600_28 * days).to_radians();
    let mean_longitude = 280.459 + 0.985_647_36 * days;
    let ecliptic_longitude =
        (mean_longitude + 1.915 * mean_anomaly.sin() + 0.020 * (2.0 * mean_anomaly).sin())
            .to_radians();
    let tilt = (23.439 - 0.000_000_36 * days).to_radians();

    let right_ascension = (tilt.cos() * ecliptic_longitude.sin()).atan2(ecliptic_longitude.cos());
    let declination = (tilt.sin() * ecliptic_longitude.sin()).asin();

    // How far the Earth has turned: sidereal time at Greenwich, in degrees.
    let greenwich = 15.0 * (18.697_374_558 + 24.065_709_824_419_08 * days);
    let hour_angle = (greenwich + place.lng()).to_radians() - right_ascension;

    let lat = place.lat().to_radians();
    // Rounding can carry the sine a hair past one when the sun is straight overhead.
    let elevation = (lat.sin() * declination.sin()
        + lat.cos() * declination.cos() * hour_angle.cos())
    .clamp(-1.0, 1.0)
    .asin()
    .to_degrees();
    let east = -declination.cos() * hour_angle.sin();
    let north = lat.cos() * declination.sin() - lat.sin() * declination.cos() * hour_angle.cos();
    (elevation, east.atan2(north).to_degrees().rem_euclid(360.0))
}

/// Whether it is night at `place` at `unix_ms` milliseconds since 1970 UTC.
#[must_use]
pub fn is_night(place: LatLng, unix_ms: i64) -> bool {
    sun_elevation_deg(place, unix_ms) < SUNSET_DEG
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Milliseconds since 1970 UTC of a time on a day of 2026, from the day of the year.
    fn in_2026(day_of_year: i64, hour: i64, minute: i64) -> i64 {
        const START_OF_2026_S: i64 = 1_767_225_600;
        (START_OF_2026_S + (day_of_year - 1) * 86_400 + hour * 3_600 + minute * 60) * 1_000
    }

    const MARCH_20: i64 = 79;
    const JUNE_21: i64 = 172;
    const DECEMBER_21: i64 = 355;

    #[test]
    fn at_noon_on_the_equinox_the_sun_stands_as_high_as_the_latitude_leaves_it() {
        let greenwich = LatLng::new(51.4779, 0.0).unwrap();
        let noon = sun_elevation_deg(greenwich, in_2026(MARCH_20, 12, 7));
        assert!((noon - 38.5).abs() < 0.5, "{noon}");

        let equator = LatLng::new(0.0, 0.0).unwrap();
        let overhead = sun_elevation_deg(equator, in_2026(MARCH_20, 12, 7));
        assert!(overhead > 89.0, "{overhead}");
    }

    #[test]
    fn the_sun_rises_in_the_east_sets_in_the_west_and_stands_north_of_the_tropic_at_noon() {
        let masp = LatLng::new(-23.5614, -46.6559).unwrap();
        // 07:00, 12:00 and 17:00 of the local time, three hours behind UTC.
        let towards = |hour: i64| sun_position(masp, in_2026(MARCH_20, hour + 3, 0)).1;
        assert!((towards(7) - 87.0).abs() < 8.0, "{}", towards(7));
        assert!((towards(17) - 273.0).abs() < 8.0, "{}", towards(17));
        let noon = towards(12);
        assert!(!(20.0..340.0).contains(&noon), "{noon}");
    }

    #[test]
    fn night_falls_at_the_sunset_of_the_place_and_ends_at_its_sunrise() {
        // London on the longest day: the sun rises at 03:43 and sets at 20:21 UTC.
        let london = LatLng::new(51.5074, -0.1278).unwrap();
        assert!(is_night(london, in_2026(JUNE_21, 3, 39)));
        assert!(!is_night(london, in_2026(JUNE_21, 3, 47)));
        assert!(!is_night(london, in_2026(JUNE_21, 20, 17)));
        assert!(is_night(london, in_2026(JUNE_21, 20, 25)));
    }

    #[test]
    fn the_same_moment_is_day_on_one_side_of_the_earth_and_night_on_the_other() {
        let tokyo = LatLng::new(35.6762, 139.6503).unwrap();
        let new_york = LatLng::new(40.7128, -74.0060).unwrap();
        let moment = in_2026(DECEMBER_21, 3, 0);
        assert!(!is_night(tokyo, moment));
        assert!(is_night(new_york, moment));
    }

    #[test]
    fn beyond_the_polar_circle_the_summer_has_no_night_and_the_winter_no_day() {
        let tromso = LatLng::new(69.6492, 18.9553).unwrap();
        for hour in 0..24 {
            assert!(!is_night(tromso, in_2026(JUNE_21, hour, 0)), "{hour}");
            assert!(is_night(tromso, in_2026(DECEMBER_21, hour, 0)), "{hour}");
        }
    }
}
