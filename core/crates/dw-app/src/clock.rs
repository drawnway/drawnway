//! The date and time, told once and moved on with the clock of the steps.

use dw_geo::LatLng;
use dw_route::LocalTime;

const MS_PER_MINUTE: i64 = 60_000;
const MINUTES_PER_DAY: i64 = 1_440;
/// No place is farther from UTC than this.
const MAX_OFFSET_MIN: i16 = 18 * 60;
/// 1970-01-01 was a Thursday, three days after a Monday.
const EPOCH_WEEKDAY: i64 = 3;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Clock {
    unix_ms: i64,
    offset_min: i16,
    at_mono_ms: u64,
}

impl Clock {
    pub(crate) fn new(unix_ms: i64, offset_min: i16, at_mono_ms: u64) -> Self {
        Self {
            unix_ms,
            offset_min: offset_min.clamp(-MAX_OFFSET_MIN, MAX_OFFSET_MIN),
            at_mono_ms,
        }
    }

    /// Milliseconds since 1970 UTC at `mono_ms` on the clock of the steps.
    pub(crate) fn unix_ms(self, mono_ms: u64) -> i64 {
        let passed = mono_ms.saturating_sub(self.at_mono_ms);
        self.unix_ms
            .saturating_add(i64::try_from(passed).unwrap_or(i64::MAX))
    }

    pub(crate) fn time_at(self, place: LatLng, mono_ms: u64) -> LocalTime {
        LocalTime::at(place, self.unix_ms(mono_ms), self.offset_min)
    }

    /// The day of the week, Monday being 0, and the minute of the day where the driver is.
    pub(crate) fn local(self, mono_ms: u64) -> (u8, u16) {
        let minutes = self.unix_ms(mono_ms).div_euclid(MS_PER_MINUTE);
        let local = minutes.saturating_add(i64::from(self.offset_min));
        let days = local.div_euclid(MINUTES_PER_DAY);
        let weekday = days.saturating_add(EPOCH_WEEKDAY).rem_euclid(7);
        (
            u8::try_from(weekday).unwrap_or_default(),
            u16::try_from(local.rem_euclid(MINUTES_PER_DAY)).unwrap_or_default(),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Thursday, 2026-12-24 12:00 UTC.
    const NOON: i64 = 1_798_113_600_000;

    #[test]
    fn the_local_day_and_minute_move_with_the_steps_and_the_offset() {
        let clock = Clock::new(NOON, -180, 1_000);
        assert_eq!(clock.local(1_000), (3, 9 * 60));
        assert_eq!(clock.local(1_000 + 60_000), (3, 9 * 60 + 1));
        // Past midnight it is the next day, and east of Greenwich it already is.
        assert_eq!(clock.local(1_000 + 15 * 3_600_000), (4, 0));
        assert_eq!(Clock::new(NOON, 14 * 60, 0).local(0), (4, 2 * 60));
        // An offset no place has is cut to the farthest there is.
        assert_eq!(Clock::new(NOON, i16::MAX, 0).local(0), (4, 6 * 60));
    }
}
