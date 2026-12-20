use dw_geo::Meters;

/// A distance rounded the way a person would say it. Nobody says "in 287 meters".
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SpokenDistance {
    Meters(u32),
    /// Kilometers in tenths: 15 is 1.5 km.
    KilometerTenths(u32),
}

impl SpokenDistance {
    /// Rounds to 10 m under 100 m, 50 m under 500 m, 100 m under 1 km and 0.1 km above.
    #[must_use]
    pub fn round(distance: Meters) -> Self {
        let meters = distance.get();
        let meters = if meters.is_finite() {
            meters.clamp(0.0, 9_999_000.0)
        } else {
            0.0
        };
        let step = match meters {
            m if m < 95.0 => 10.0,
            m if m < 475.0 => 50.0,
            _ => 100.0,
        };
        #[expect(
            clippy::cast_possible_truncation,
            clippy::cast_sign_loss,
            reason = "clamped to 0..=9_999_000 above"
        )]
        let rounded = ((meters / step).round() * step) as u32;
        if rounded >= 1_000 {
            Self::KilometerTenths(rounded / 100)
        } else {
            Self::Meters(rounded.max(10))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rounds_like_a_person_speaks() {
        let cases = [
            (0.0, SpokenDistance::Meters(10)),
            (37.0, SpokenDistance::Meters(40)),
            (94.0, SpokenDistance::Meters(90)),
            (96.0, SpokenDistance::Meters(100)),
            (289.0, SpokenDistance::Meters(300)),
            (474.0, SpokenDistance::Meters(450)),
            (480.0, SpokenDistance::Meters(500)),
            (949.0, SpokenDistance::Meters(900)),
            (960.0, SpokenDistance::KilometerTenths(10)),
            (1_540.0, SpokenDistance::KilometerTenths(15)),
            (12_000.0, SpokenDistance::KilometerTenths(120)),
            (f64::NAN, SpokenDistance::Meters(10)),
            (-5.0, SpokenDistance::Meters(10)),
            (f64::INFINITY, SpokenDistance::Meters(10)),
        ];
        for (meters, expected) in cases {
            assert_eq!(
                SpokenDistance::round(Meters::new(meters)),
                expected,
                "{meters}"
            );
        }
    }
}
