use dw_geo::Meters;

/// The units distances are shown and spoken in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum Units {
    #[default]
    Metric,
    /// Feet and miles.
    Imperial,
}

/// A distance rounded the way a person would say it. Nobody says "in 287 meters". The screen
/// shows the same value the voice says.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SpokenDistance {
    Meters(u32),
    /// Kilometers in tenths: 15 is 1.5 km.
    KilometerTenths(u32),
    Feet(u32),
    /// Miles in tenths: 15 is 1.5 mi.
    MileTenths(u32),
}

const FEET_PER_METER: f64 = 3.280_84;
const METERS_PER_MILE: f64 = 1_609.344;
/// From this many tenths of the large unit on, tenths are noise: 100 km, 100 mi.
const WHOLE_FROM_TENTHS: u32 = 1_000;
/// The longest distance written as it is: the longest route a file may hold. The screen shows
/// route lengths with this rounding, so a shorter cap would misstate a long route.
const LONGEST_M: f64 = 100_000_000.0;

impl SpokenDistance {
    /// Rounds to 10 under 100 and to 50 under 1000 of the small unit (meters or feet), then to
    /// a tenth of the large one (kilometers or miles), and to a whole one from 100 on.
    #[must_use]
    pub fn round(distance: Meters, units: Units) -> Self {
        let meters = distance.get();
        // A distance that is not a number reads as nothing left; one past any road is capped.
        let meters = if meters.is_nan() {
            0.0
        } else {
            meters.clamp(0.0, LONGEST_M)
        };
        let (small, per_large) = match units {
            Units::Metric => (meters, 1_000.0),
            Units::Imperial => (meters * FEET_PER_METER, METERS_PER_MILE),
        };
        let step = if small < 95.0 { 10.0 } else { 50.0 };
        if small < 975.0 {
            let rounded = whole((small / step).round() * step).max(10);
            return match units {
                Units::Metric => Self::Meters(rounded),
                Units::Imperial => Self::Feet(rounded),
            };
        }
        let large = meters / per_large;
        let tenths = whole((large * 10.0).round());
        let tenths = if tenths >= WHOLE_FROM_TENTHS {
            // Rounded from the distance itself: rounding the tenths again would round twice.
            whole(large.round()) * 10
        } else {
            // The large unit starts at 975 m and 975 ft, so the least it reads is 1 km or 0.2 mi.
            tenths
        };
        match units {
            Units::Metric => Self::KilometerTenths(tenths),
            Units::Imperial => Self::MileTenths(tenths),
        }
    }

    /// The number of decimal places the value is written with: none from 100 km or 100 mi on.
    #[must_use]
    pub fn decimals(self) -> u8 {
        match self {
            Self::Meters(_) | Self::Feet(_) => 0,
            Self::KilometerTenths(tenths) | Self::MileTenths(tenths) => {
                u8::from(tenths < WHOLE_FROM_TENTHS)
            }
        }
    }
}

#[expect(
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    reason = "every caller passes a value clamped to 0..=33_000_000"
)]
fn whole(value: f64) -> u32 {
    value as u32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_longest_route_a_file_may_hold_is_not_cut_short() {
        assert_eq!(
            SpokenDistance::round(Meters::new(12_000_000.0), Units::Metric),
            SpokenDistance::KilometerTenths(120_000)
        );
        assert_eq!(
            SpokenDistance::round(Meters::new(100_000_000.0), Units::Metric),
            SpokenDistance::KilometerTenths(1_000_000)
        );
        // Past it, and for a distance that is no number, the value stays bounded.
        assert_eq!(
            SpokenDistance::round(Meters::new(f64::INFINITY), Units::Metric),
            SpokenDistance::KilometerTenths(1_000_000)
        );
    }

    #[test]
    fn rounds_like_a_person_speaks() {
        let cases = [
            (0.0, SpokenDistance::Meters(10)),
            (37.0, SpokenDistance::Meters(40)),
            (94.0, SpokenDistance::Meters(90)),
            (96.0, SpokenDistance::Meters(100)),
            (289.0, SpokenDistance::Meters(300)),
            (474.0, SpokenDistance::Meters(450)),
            (730.0, SpokenDistance::Meters(750)),
            (974.0, SpokenDistance::Meters(950)),
            (975.0, SpokenDistance::KilometerTenths(10)),
            (1_540.0, SpokenDistance::KilometerTenths(15)),
            (12_000.0, SpokenDistance::KilometerTenths(120)),
            (95.0, SpokenDistance::Meters(100)),
            (99_940.0, SpokenDistance::KilometerTenths(999)),
            (99_950.0, SpokenDistance::KilometerTenths(1_000)),
            (123_456.0, SpokenDistance::KilometerTenths(1_230)),
            (f64::NAN, SpokenDistance::Meters(10)),
            (-5.0, SpokenDistance::Meters(10)),
            (f64::INFINITY, SpokenDistance::KilometerTenths(1_000_000)),
        ];
        for (meters, expected) in cases {
            assert_eq!(
                SpokenDistance::round(Meters::new(meters), Units::Metric),
                expected,
                "{meters}"
            );
        }
    }

    #[test]
    fn rounds_in_feet_and_miles() {
        let cases = [
            (0.0, SpokenDistance::Feet(10)),
            (f64::NAN, SpokenDistance::Feet(10)),
            (-5.0, SpokenDistance::Feet(10)),
            (f64::INFINITY, SpokenDistance::MileTenths(621_370)),
            // 95 ft and 975 ft, each from just under to just over.
            (28.9, SpokenDistance::Feet(90)),
            (29.0, SpokenDistance::Feet(100)),
            (297.0, SpokenDistance::Feet(950)),
            (297.3, SpokenDistance::MileTenths(2)),
            // Whole miles from 100 on.
            (160_700.0, SpokenDistance::MileTenths(999)),
            (160_900.0, SpokenDistance::MileTenths(1_000)),
            (20.0, SpokenDistance::Feet(70)),
            (100.0, SpokenDistance::Feet(350)),
            (290.0, SpokenDistance::Feet(950)),
            (300.0, SpokenDistance::MileTenths(2)),
            (805.0, SpokenDistance::MileTenths(5)),
            (1_609.344, SpokenDistance::MileTenths(10)),
            (16_093.44, SpokenDistance::MileTenths(100)),
            (200_000.0, SpokenDistance::MileTenths(1_240)),
        ];
        for (meters, expected) in cases {
            assert_eq!(
                SpokenDistance::round(Meters::new(meters), Units::Imperial),
                expected,
                "{meters}"
            );
        }
    }

    #[test]
    fn large_distances_drop_the_tenths() {
        assert_eq!(SpokenDistance::Meters(300).decimals(), 0);
        assert_eq!(SpokenDistance::KilometerTenths(15).decimals(), 1);
        assert_eq!(SpokenDistance::KilometerTenths(1_230).decimals(), 0);
        assert_eq!(SpokenDistance::MileTenths(999).decimals(), 1);
    }
}
