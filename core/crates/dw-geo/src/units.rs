use std::ops::{Add, Sub};

macro_rules! scalar_unit {
    ($(#[$doc:meta])* $name:ident) => {
        $(#[$doc])*
        #[derive(Debug, Clone, Copy, PartialEq, PartialOrd, Default)]
        pub struct $name(f64);

        impl $name {
            pub const ZERO: Self = Self(0.0);

            #[must_use]
            pub const fn new(value: f64) -> Self {
                Self(value)
            }

            #[must_use]
            pub const fn get(self) -> f64 {
                self.0
            }
        }

        impl Add for $name {
            type Output = Self;
            fn add(self, rhs: Self) -> Self {
                Self(self.0 + rhs.0)
            }
        }

        impl Sub for $name {
            type Output = Self;
            fn sub(self, rhs: Self) -> Self {
                Self(self.0 - rhs.0)
            }
        }
    };
}

scalar_unit!(
    /// A distance in meters.
    Meters
);
scalar_unit!(
    /// A duration in seconds.
    Seconds
);
scalar_unit!(
    /// A speed in kilometers per hour.
    Kph
);

impl Kph {
    #[must_use]
    pub fn from_meters_per_second(mps: f64) -> Self {
        Self::new(mps * 3.6)
    }

    #[must_use]
    pub fn meters_per_second(self) -> f64 {
        self.get() / 3.6
    }
}

/// A compass direction in degrees, always in `0.0..360.0`, clockwise from north.
#[derive(Debug, Clone, Copy, PartialEq, PartialOrd, Default)]
pub struct Bearing(f64);

impl Bearing {
    /// Builds a bearing from any angle in degrees. A value that is not finite becomes north.
    #[must_use]
    pub fn new(degrees: f64) -> Self {
        if degrees.is_finite() {
            // rem_euclid can return 360.0 for a tiny negative input because of rounding.
            let wrapped = degrees.rem_euclid(360.0);
            Self(if wrapped >= 360.0 { 0.0 } else { wrapped })
        } else {
            Self(0.0)
        }
    }

    #[must_use]
    pub const fn degrees(self) -> f64 {
        self.0
    }

    /// The smallest angle between two bearings, in `0.0..=180.0`.
    #[must_use]
    pub fn difference(self, other: Self) -> f64 {
        let diff = (self.0 - other.0).abs();
        if diff > 180.0 { 360.0 - diff } else { diff }
    }

    /// The opposite direction.
    #[must_use]
    pub fn reversed(self) -> Self {
        Self::new(self.0 + 180.0)
    }
}

/// A point in time, always supplied by the caller. The core never reads a clock.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub struct Timestamp {
    /// Milliseconds on a monotonic clock that keeps counting while the device sleeps.
    pub mono_ms: u64,
    /// Milliseconds since the Unix epoch, for display only.
    pub wall_ms: i64,
}

impl Timestamp {
    #[must_use]
    pub const fn new(mono_ms: u64, wall_ms: i64) -> Self {
        Self { mono_ms, wall_ms }
    }

    /// Time elapsed since `earlier` on the monotonic clock. Zero if `earlier` is later.
    #[must_use]
    pub fn since(self, earlier: Self) -> Seconds {
        let millis = self.mono_ms.saturating_sub(earlier.mono_ms);
        // Lossless up to 2^53 ms, which is about 285,000 years.
        #[expect(
            clippy::cast_precision_loss,
            reason = "durations stay far below 2^53 ms"
        )]
        let seconds = millis as f64 / 1000.0;
        Seconds::new(seconds)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bearing_wraps_into_range() {
        assert_eq!(Bearing::new(370.0).degrees(), 10.0);
        assert_eq!(Bearing::new(-90.0).degrees(), 270.0);
        assert_eq!(Bearing::new(360.0).degrees(), 0.0);
        assert_eq!(Bearing::new(f64::NAN).degrees(), 0.0);
        assert!(Bearing::new(-1e-300).degrees() < 360.0);
    }

    #[test]
    fn bearing_difference_takes_the_short_way() {
        assert_eq!(Bearing::new(350.0).difference(Bearing::new(10.0)), 20.0);
        assert_eq!(Bearing::new(0.0).difference(Bearing::new(180.0)), 180.0);
        assert_eq!(Bearing::new(90.0).reversed().degrees(), 270.0);
    }

    #[test]
    fn timestamp_since_never_goes_negative() {
        let a = Timestamp::new(1_000, 0);
        let b = Timestamp::new(3_500, 0);
        assert_eq!(b.since(a), Seconds::new(2.5));
        assert_eq!(a.since(b), Seconds::ZERO);
    }

    #[test]
    fn speed_converts_both_ways() {
        let speed = Kph::from_meters_per_second(10.0);
        assert_eq!(speed, Kph::new(36.0));
        assert_eq!(speed.meters_per_second(), 10.0);
    }
}
