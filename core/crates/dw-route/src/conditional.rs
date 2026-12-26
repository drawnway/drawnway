//! What holds at some hours or days, as the map writes it: speed limits in
//! `maxspeed:conditional`, such as `30 @ (Mo-Fr 07:00-17:00); 60 @ (Sa,Su)`, and roads closed in
//! `motor_vehicle:conditional`, such as `no @ (Su 09:00-17:00)`.
//!
//! Of a limit only days of the week and hours are read, and of a closure the days of the year
//! too. A value with anything else, such as a school holiday or the weather, is left out whole:
//! half of it could say a limit holds when the other half says it does not.

use dw_geo::{LatLng, is_night};

use crate::provider::limit_kph;

/// A value longer than this is not one a sign says.
const MAX_CHARS: usize = 255;
/// Rules in one value, and spans of hours in one rule.
const MAX_PARTS: usize = 8;
const MINUTES_PER_DAY: u16 = 1_440;
const NOON: u16 = MINUTES_PER_DAY / 2;
const EVERY_DAY: u8 = 0b111_1111;
const DAYS: [&str; 7] = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];
/// Not how the map writes them, and found in it all the same.
const MONTHS: [&str; 12] = [
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
];
/// What a closure is about when it is not about every car. A road closed to those is open.
const OF_OTHERS: [&str; 18] = [
    "permit",
    "learner",
    "hazmat",
    "seats",
    "weight",
    "length",
    "width",
    "height",
    "axle",
    "emission",
    "fuel",
    "trailer",
    "hov",
    "occupants",
    "disabled",
    "resident",
    "speed",
    "stay",
];
const LONG_DAYS: [&str; 7] = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

/// A moment where the driver is, by the day of the year and of the week and the minute.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LocalTime {
    /// Days since 1970-01-01.
    day: i32,
    minute: u16,
    /// Between sunset and sunrise there.
    dark: bool,
}

impl LocalTime {
    /// `unix_ms` counts from 1970 UTC, and `offset_min` is what the local clock is ahead of UTC.
    #[must_use]
    pub fn at(place: LatLng, unix_ms: i64, offset_min: i16) -> Self {
        let minutes = unix_ms.div_euclid(MS_PER_MINUTE);
        let local = minutes.saturating_add(i64::from(offset_min));
        let (day, minute) = (local.div_euclid(1_440), local.rem_euclid(1_440));
        Self {
            day: i32::try_from(day).unwrap_or(i32::MAX),
            minute: u16::try_from(minute).unwrap_or_default(),
            dark: is_night(place, unix_ms),
        }
    }

    /// Monday is 0. The first of 1970 was a Thursday.
    fn weekday(self) -> u8 {
        u8::try_from((i64::from(self.day) + 3).rem_euclid(7)).unwrap_or_default()
    }

    /// The month and the day of it, as one number that grows through the year.
    fn date(self) -> u16 {
        // Days counted from a first of March, so that a leap day is the last of its year.
        let days = i64::from(self.day) + 719_468;
        let of_era = days.rem_euclid(146_097);
        let year = (of_era - of_era / 1_460 + of_era / 36_524 - of_era / 146_096) / 365;
        let of_year = of_era - (365 * year + year / 4 - year / 100);
        let from_march = (5 * of_year + 2) / 153;
        let day = of_year - (153 * from_march + 2) / 5 + 1;
        let month = (from_march + 2) % 12;
        u16::try_from(month * DATES_PER_MONTH + day).unwrap_or_default()
    }

    const fn day_before(self) -> Self {
        Self {
            day: self.day.saturating_sub(1),
            ..self
        }
    }
}

const DATES_PER_MONTH: i64 = 32;
const MS_PER_MINUTE: i64 = 60_000;
/// The hours of a road that is closed at night.
const NIGHT: &str = "sunset-sunrise";

/// Hours of days of the week, in a part of the year.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Season {
    /// Dates from and to, both in it. One that ends before it starts runs over the new year.
    /// None is the whole year.
    dates: Vec<(u16, u16)>,
    hours: Hours,
    /// Only while it is dark.
    at_night: bool,
}

impl Season {
    fn is_all_day(&self) -> bool {
        !self.at_night && self.hours.days == EVERY_DAY && self.hours.hours == [(0, MINUTES_PER_DAY)]
    }

    fn holds(&self, at: LocalTime) -> bool {
        let on = |date: u16| {
            self.dates.is_empty()
                || (self.dates.iter()).any(|&(from, to)| {
                    if from <= to {
                        (from..=to).contains(&date)
                    } else {
                        date >= from || date <= to
                    }
                })
        };
        if self.at_night {
            // A night belongs to the day it starts on, its hours after midnight too.
            let start = if at.minute < NOON {
                at.day_before()
            } else {
                at
            };
            return at.dark
                && (self.hours).holds_on(start.weekday(), start.minute, on(start.date()), false);
        }
        self.hours.holds_on(
            at.weekday(),
            at.minute,
            on(at.date()),
            on(at.day_before().date()),
        )
    }
}

/// Days of the week and hours of them.
#[derive(Debug, Clone, PartialEq, Eq)]
struct Hours {
    /// A bit a day, Monday the lowest.
    days: u8,
    /// Minutes of the day, from and up to. One whose end is not after its start runs past
    /// midnight into the next day.
    hours: Vec<(u16, u16)>,
}

/// One limit and when it holds.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TimedRule {
    pub kph: u16,
    hours: Hours,
}

impl TimedRule {
    /// Whether it holds on `weekday`, Monday being 0, at `minute` of the local day.
    #[must_use]
    pub fn holds(&self, weekday: u8, minute: u16) -> bool {
        self.hours.holds(weekday, minute)
    }
}

/// When a road is closed, and when it is open in spite of that.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct TimedAccess {
    /// Whether it is closed at those hours. Of two that hold together the last written counts.
    rules: Vec<(bool, Vec<Season>)>,
}

impl TimedAccess {
    pub(crate) fn is_closed(&self, at: LocalTime) -> bool {
        self.rules
            .iter()
            .rev()
            .find(|(_, hours)| hours.iter().any(|season| season.holds(at)))
            .is_some_and(|(closed, _)| *closed)
    }

    /// The hours of a value, or none when any part of it cannot be read or it closes nothing.
    pub(crate) fn read(value: &str) -> Option<Self> {
        // It is kept as one field of a line of text.
        if value.contains(char::is_control) {
            return None;
        }
        let value = tidy(value)?;
        let rules: Vec<(bool, Vec<Season>)> = parts_of(&value)?
            .into_iter()
            .filter(|rule| !is_of_others(rule))
            .map(|rule| {
                let (access, when) = rule.split_once('@')?;
                let closed = match access.trim() {
                    "no" => true,
                    "yes" | "designated" | "permissive" => false,
                    _ => return None,
                };
                let hours = without_brackets(when)?.split(';').map(str::trim);
                let seasons = hours.map(season_of).collect::<Option<Vec<_>>>()?;
                // `Sep-Dec; 20:00-06:00` may mean both at once or one or the other.
                let dates_only = |season: &Season| !season.dates.is_empty() && season.is_all_day();
                let is_unclear = seasons.iter().any(dates_only)
                    && seasons.iter().any(|season| season.dates.is_empty());
                (!is_unclear).then_some((closed, seasons))
            })
            .collect::<Option<_>>()?;
        rules
            .iter()
            .any(|(closed, _)| *closed)
            .then_some(Self { rules })
    }

    /// Whether a value [`Self::read`] gives nothing for still closes the road to cars, at times
    /// such as `wet` or `winter`.
    pub(crate) fn is_unread(value: &str) -> bool {
        let closes = |rule: &str| {
            let access = rule.split_once('@').map(|(access, _)| access.trim());
            access == Some("no") && !is_of_others(rule)
        };
        Self::read(value).is_none()
            && tidy(value).is_some_and(|value| rules_in(&value).into_iter().any(closes))
    }
}

/// Whether a rule says nothing to the driver of a car: what the holder of a permit may do, and
/// what is closed to other vehicles only.
fn is_of_others(rule: &str) -> bool {
    rule.contains("permit")
        || (rule.starts_with("no") && OF_OTHERS.iter().any(|other| rule.contains(other)))
}

/// A part of the year, days and hours, each only where it is not all of them.
fn season_of(when: &str) -> Option<Season> {
    let mut rest = when;
    let mut dates = String::new();
    // The words of a date have no hour in them and are not days: `Mar 15-Jun 15 Mo-Fr 07:00-09:00`.
    while let Some(word) = rest.split(' ').next().filter(|word| is_of_date(word)) {
        if dates.is_empty() && !word.starts_with(char::is_alphabetic) {
            break;
        }
        dates.push_str(word);
        dates.push(' ');
        rest = rest.get(word.len()..)?.trim_start();
    }
    let dates = match dates.trim_end() {
        "" => Vec::new(),
        text => text.split(',').map(dates_of).collect::<Option<_>>()?,
    };
    let (rest, at_night) = match rest.strip_suffix(NIGHT) {
        Some(days) => (days.trim_end(), true),
        None => (rest, false),
    };
    let hours = match rest {
        "" if at_night => hours_of("00:00-24:00"),
        "" if !dates.is_empty() => hours_of("00:00-24:00"),
        _ => week_hours_of(rest),
    };
    Some(Season {
        dates,
        hours: hours?,
        at_night,
    })
}

fn is_of_date(word: &str) -> bool {
    !word.is_empty()
        && word
            .split([',', '-'])
            .all(|part| month_of(part).is_some() || day_of_month(part).is_some())
}

fn month_of(name: &str) -> Option<u16> {
    let at = MONTHS
        .iter()
        .position(|month| month.eq_ignore_ascii_case(name))?;
    u16::try_from(at).ok()
}

fn day_of_month(text: &str) -> Option<u16> {
    let short = (1..=2).contains(&text.len()) && text.bytes().all(|byte| byte.is_ascii_digit());
    let day = short.then(|| text.parse().ok())??;
    (1..=31).contains(&day).then_some(day)
}

/// `Nov-Apr`, `Mar 15-Jun 15`, `Mar 13-19`, `Jan 1` or one month.
fn dates_of(text: &str) -> Option<(u16, u16)> {
    let read = |text: &str| -> Option<(Option<u16>, Option<u16>)> {
        let mut words = text.split(' ');
        let first = words.next()?;
        let read = match month_of(first) {
            Some(month) => (
                Some(month),
                words
                    .next()
                    .map(day_of_month)
                    .map(|day| day.ok_or(()))
                    .transpose()
                    .ok()?,
            ),
            None => (None, Some(day_of_month(first)?)),
        };
        words.next().is_none().then_some(read)
    };
    let date = |month: u16, day: u16| month * 32 + day;
    let (from, to) = match text.split_once('-') {
        Some((from, to)) => (read(from)?, read(to)?),
        None => (read(text)?, read(text)?),
    };
    let month = from.0?;
    // Only a day may follow a day of the same month.
    let last = to.0.or_else(|| from.1.map(|_| month))?;
    Some((
        date(month, from.1.unwrap_or(1)),
        date(last, to.1.unwrap_or(31)),
    ))
}

/// Hours as [`hours_of`] reads them, of days that may name public holidays beside those of the
/// week. No holiday is known here, so on one the road is taken for what its day of the week is.
fn week_hours_of(when: &str) -> Option<Hours> {
    // Days with no hours after them are closed whole.
    let (days, hours) = when.split_once(' ').unwrap_or((when, ""));
    if !days.split(',').any(|day| day == "PH") {
        return hours_of(when);
    }
    let week: Vec<&str> = days.split(',').filter(|day| *day != "PH").collect();
    if week.is_empty() {
        return None;
    }
    hours_of(format!("{} {hours}", week.join(",")).trim_end())
}

impl Hours {
    fn holds(&self, weekday: u8, minute: u16) -> bool {
        self.holds_on(weekday, minute, true, true)
    }

    /// `today` and `the_day_before` are whether those days are in the part of the year meant: a
    /// night belongs to the day it starts on.
    fn holds_on(&self, weekday: u8, minute: u16, today: bool, the_day_before: bool) -> bool {
        let on = |day: u8| self.days & (1 << (day % 7)) != 0;
        let is_today = today && on(weekday);
        let was_yesterday = the_day_before && on(weekday % 7 + 6);
        self.hours.iter().any(|&(from, to)| {
            if from < to {
                is_today && (from..to).contains(&minute)
            } else {
                (is_today && minute >= from) || (was_yesterday && minute < to)
            }
        })
    }
}

/// The rules of a value, or none when any part of it cannot be read.
pub(crate) fn timed_rules(value: &str) -> Option<Vec<TimedRule>> {
    parts_of(&tidy(value)?)?.into_iter().map(rule_of).collect()
}

/// The value with one space at most between words and none after a comma, or none when it is too long.
fn tidy(value: &str) -> Option<String> {
    if value.len() > MAX_CHARS {
        return None;
    }
    let words: Vec<&str> = value.split_whitespace().collect();
    Some(words.join(" ").replace(", ", ",").replace(" - ", "-"))
}

/// The rules a value is made of, each with its condition, or none when they are too many.
fn parts_of(value: &str) -> Option<Vec<&str>> {
    let rules = rules_in(value);
    (1..=MAX_PARTS).contains(&rules.len()).then_some(rules)
}

fn rules_in(value: &str) -> Vec<&str> {
    // A `;` inside brackets parts the conditions of one rule, which is more than is read.
    let mut depth = 0_i32;
    value
        .split(|c| {
            depth += i32::from(c == '(') - i32::from(c == ')');
            c == ';' && depth == 0
        })
        .map(str::trim)
        .filter(|rule| !rule.is_empty())
        .collect()
}

fn rule_of(rule: &str) -> Option<TimedRule> {
    let (limit, when) = rule.split_once('@')?;
    Some(TimedRule {
        kph: limit_kph(limit)?,
        hours: hours_of(without_brackets(when)?)?,
    })
}

fn without_brackets(when: &str) -> Option<&str> {
    let when = when.trim();
    match when.strip_prefix('(') {
        Some(inside) => Some(inside.strip_suffix(')')?.trim()),
        None => Some(when),
    }
}

/// Days and hours, or only one of the two.
fn hours_of(when: &str) -> Option<Hours> {
    let (days, hours) = match when.split_once(' ') {
        Some((days, hours)) if days.starts_with(char::is_alphabetic) => (days_of(days)?, hours),
        _ if when.starts_with(char::is_alphabetic) => (days_of(when)?, "00:00-24:00"),
        _ => (EVERY_DAY, when),
    };
    let spans: Vec<&str> = hours.split(',').map(str::trim).collect();
    if spans.len() > MAX_PARTS {
        return None;
    }
    let hours = spans.into_iter().map(span_of).collect::<Option<_>>()?;
    Some(Hours { days, hours })
}

fn day_of(name: &str) -> Option<usize> {
    let is = |day: &&str| day.eq_ignore_ascii_case(name);
    DAYS.iter()
        .position(is)
        .or_else(|| LONG_DAYS.iter().position(is))
}

/// `Mo-Fr`, `Sa,Su` or one day.
fn days_of(text: &str) -> Option<u8> {
    let mut days = 0_u8;
    for part in text.split(',') {
        let (first, last) = part.split_once('-').unwrap_or((part, part));
        let (first, last) = (day_of(first)?, day_of(last)?);
        let count = (last + 7 - first) % 7 + 1;
        for day in (first..).take(count) {
            days |= 1 << (day % 7);
        }
    }
    Some(days)
}

fn minute_of(text: &str) -> Option<u16> {
    let (hour, minute) = text.split_once(':')?;
    if hour.len() > 2 || minute.len() != 2 {
        return None;
    }
    let (hour, minute): (u16, u16) = (hour.parse().ok()?, minute.parse().ok()?);
    let of_day = hour.checked_mul(60)?.checked_add(minute)?;
    (minute < 60 && of_day <= MINUTES_PER_DAY).then_some(of_day)
}

fn span_of(text: &str) -> Option<(u16, u16)> {
    let (from, to) = text.split_once('-')?;
    let (from, to) = (minute_of(from.trim())?, minute_of(to.trim())?);
    (from < MINUTES_PER_DAY && from != to).then_some((from, to))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Monday, 2026-12-28.
    const A_MONDAY: i32 = 20_815;

    fn on_day(day: i32, minute: u16) -> LocalTime {
        LocalTime {
            day,
            minute,
            dark: false,
        }
    }

    impl TimedAccess {
        fn closed(&self, weekday: u8, minute: u16) -> bool {
            self.is_closed(on_day(A_MONDAY + i32::from(weekday), minute))
        }
    }

    /// Days since 1970 of the first of each month of 2027, and of days in it.
    fn day(month: usize, day: i32) -> i32 {
        const FIRST: [i32; 12] = [0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334];
        20_819 + FIRST[month - 1] + day - 1
    }

    #[test]
    fn a_road_closed_for_a_part_of_the_year_is_open_in_the_rest() {
        let closed = |value: &str, month, of, minute| {
            let access = TimedAccess::read(value).unwrap_or_else(|| panic!("{value}"));
            access.is_closed(on_day(day(month, of), minute))
        };
        // Over the new year, by whole months.
        for value in ["no @ (Nov-May)", "no @ nov-may", "no @ (Nov 01-May 31)"] {
            for (month, of) in [(11, 1), (12, 31), (1, 1), (5, 31)] {
                assert!(closed(value, month, of, 600), "{value} {month} {of}");
            }
            assert!(
                !closed(value, 6, 1, 600) && !closed(value, 10, 31, 600),
                "{value}"
            );
        }
        let spring = "no @ (Mar 15 - Jun 15)";
        assert!(closed(spring, 3, 15, 0) && closed(spring, 6, 15, 1_439));
        assert!(!closed(spring, 3, 14, 600) && !closed(spring, 6, 16, 600));
        assert!(closed("no @ (Mar 13-19)", 3, 19, 0) && !closed("no @ (Mar 13-19)", 3, 20, 0));
        assert!(
            closed("no @ (Jan 1,Dec 25)", 12, 25, 0) && !closed("no @ (Jan 1,Dec 25)", 12, 26, 0)
        );
        // 2027-05-01 is a Saturday.
        let days = "no @ (Apr 25-Oct 11 Sa,Su 09:00-22:00)";
        assert!(closed(days, 5, 1, 600) && !closed(days, 5, 3, 600) && !closed(days, 5, 1, 480));
        assert!(!closed(days, 11, 6, 600));
        // The night of the last day runs into the day after it, and no other does.
        let nights = "no @ (May-Sep 23:30-06:30)";
        assert!(closed(nights, 10, 1, 60) && !closed(nights, 5, 1, 60));
        assert!(!closed(nights, 10, 1, 1_430));
    }

    #[test]
    fn the_day_of_the_year_is_right_over_leap_years() {
        let date = |day| on_day(day, 0).date();
        assert_eq!(date(0), 1);
        // 2024-02-29, the day after it, and 1969-12-31.
        assert_eq!((date(19_782), date(19_783)), (32 + 29, 64 + 1));
        assert_eq!(date(-1), 11 * 32 + 31);
        assert_eq!(on_day(A_MONDAY, 0).weekday(), MONDAY);
    }

    #[test]
    fn a_road_closed_at_night_is_closed_from_sunset_to_sunrise() {
        let paulista = LatLng::new(-23.561, -46.656).unwrap();
        // 2026-12-27, when the sun sets there at 18:55.
        let at = |hour: i64| {
            let midnight = i64::from(A_MONDAY - 1) * 86_400_000;
            LocalTime::at(paulista, midnight + (hour + 3) * 3_600_000, -180)
        };
        let every = TimedAccess::read("no @ (sunset-sunrise)").unwrap();
        for (hour, closed) in [(3, true), (12, false), (18, false), (20, true)] {
            assert_eq!(every.is_closed(at(hour)), closed, "{hour}");
        }
        let monday = TimedAccess::read("no @ (Mo sunset-sunrise)").unwrap();
        assert!(!monday.is_closed(at(20)) && monday.is_closed(at(44)));
        // The night of Monday ends on Tuesday morning, and that of Sunday on Monday morning.
        assert!(!monday.is_closed(at(27)) && monday.is_closed(at(51)));
        assert_eq!((at(12).weekday(), at(12).minute), (SUNDAY, 720));
    }

    #[test]
    fn a_closure_to_others_does_not_hide_the_one_to_cars() {
        let access = TimedAccess::read("no @ (Su 08:00-14:00); no @ (weight>3.5)").unwrap();
        assert!(access.closed(SUNDAY, 600) && !access.closed(MONDAY, 600));
    }

    #[test]
    fn a_closure_to_cars_that_cannot_be_read_is_told_from_one_to_others() {
        for value in [
            "no @ (dusk-dawn)",
            "no @ (Sep 15-Dec 24; sunset-sunrise)",
            "no @ winter",
            "no @ (PH)",
            "no @ (20:00+)",
        ] {
            assert!(TimedAccess::is_unread(value), "{value}");
        }
        for value in [
            "no @ (learner)",
            "no @ (hazmat:HK:1; hazmat:HK:2)",
            "yes @ (sunset-sunrise)",
            "no @ (Su)",
            "",
        ] {
            assert!(!TimedAccess::is_unread(value), "{value}");
        }
        // More rules than are read still close it.
        assert!(TimedAccess::is_unread(&"no @ (Mo);".repeat(9)));
    }

    const MONDAY: u8 = 0;
    const FRIDAY: u8 = 4;
    const SATURDAY: u8 = 5;
    const SUNDAY: u8 = 6;

    fn kph_at(value: &str, weekday: u8, minute: u16) -> Option<u16> {
        let rules = timed_rules(value).unwrap();
        let holding = rules.iter().rev().find(|rule| rule.holds(weekday, minute));
        holding.map(|rule| rule.kph)
    }

    #[test]
    fn school_hours_hold_on_their_days_from_the_first_minute_to_before_the_last() {
        let value = "30 @ (Mo-Fr 07:00-09:00,15:00-17:00)";
        assert_eq!(kph_at(value, MONDAY, 7 * 60), Some(30));
        assert_eq!(kph_at(value, FRIDAY, 16 * 60), Some(30));
        assert_eq!(kph_at(value, MONDAY, 9 * 60), None);
        assert_eq!(kph_at(value, MONDAY, 12 * 60), None);
        assert_eq!(kph_at(value, SATURDAY, 8 * 60), None);
    }

    #[test]
    fn a_night_that_runs_past_midnight_belongs_to_the_day_it_starts_on() {
        let value = "80 @ (Fr 22:00-06:00)";
        assert_eq!(kph_at(value, FRIDAY, 23 * 60), Some(80));
        assert_eq!(kph_at(value, SATURDAY, 5 * 60), Some(80));
        assert_eq!(kph_at(value, FRIDAY, 5 * 60), None);
        assert_eq!(kph_at("80 @ 22:00-06:00", SUNDAY, 0), Some(80));
    }

    #[test]
    fn several_rules_are_read_with_whole_days_and_miles() {
        let value = "20 mph @ (08:00-16:00); 100 @ (Sa,Su)";
        assert_eq!(kph_at(value, MONDAY, 9 * 60), Some(32));
        assert_eq!(kph_at(value, SUNDAY, 9 * 60), Some(100));
        // A range of days that wraps the week.
        assert_eq!(kph_at("40 @ (Sa-Mo)", MONDAY, 1), Some(40));
    }

    #[test]
    fn a_road_is_closed_at_its_hours_and_open_at_others() {
        let sunday = TimedAccess::read("no@(Su 09:00-17:00)").unwrap();
        assert!(sunday.closed(SUNDAY, 9 * 60));
        assert!(!sunday.closed(SUNDAY, 17 * 60));
        assert!(!sunday.closed(SATURDAY, 12 * 60));

        // Days alone, holidays among them, are closed whole.
        let days = TimedAccess::read("no @ (Su,PH)").unwrap();
        assert!(days.closed(SUNDAY, 23 * 60));
        assert!(!days.closed(MONDAY, 12 * 60));

        let nights =
            "no @ (Mo-Fr 00:00-07:00, 20:00-24:00; Sa,Su,PH 00:00-24:00); yes @ permit_holder";
        let nights = TimedAccess::read(nights).unwrap();
        assert!(nights.closed(MONDAY, 21 * 60));
        assert!(!nights.closed(MONDAY, 12 * 60));
        assert!(nights.closed(SATURDAY, 12 * 60));

        let tunnel = TimedAccess::read("no @ (Mo-Fr); yes @ (Mo-Fr 06:15-10:00)").unwrap();
        assert!(!tunnel.closed(MONDAY, 7 * 60));
        assert!(tunnel.closed(MONDAY, 11 * 60));
    }

    #[test]
    fn the_ways_people_write_days_are_read() {
        for value in [
            "no @ (su 08:00-18:00)",
            "no @ (Sun 08:00-18:00)",
            "no@ (Sa, Su, PH 08:00-18:00)",
            "no @ (  Su  08:00 - 18:00 )",
        ] {
            let access = TimedAccess::read(value).unwrap_or_else(|| panic!("{value}"));
            assert!(access.closed(SUNDAY, 12 * 60), "{value}");
            assert!(!access.closed(SUNDAY, 19 * 60), "{value}");
            assert!(!access.closed(MONDAY, 12 * 60), "{value}");
        }
        for value in ["no @ (Sund)", "no @ (S)", "no @ (Su Mo 08:00-18:00)"] {
            assert_eq!(TimedAccess::read(value), None, "{value}");
        }
    }

    #[test]
    fn a_closure_with_a_part_that_cannot_be_read_is_no_closure() {
        for value in [
            "no @ (Sep 15-Dec 24; sunset-sunrise)",
            "no @ (May Su[-1] 09:30-18:00)",
            "no @ (2026 Dec 24)",
            "no @ (Mo-Fr 07:30-08:30; Sa,Su,PH off)",
            "no @ (PH 08:00-12:00)",
            "no @ (PH)",
            "no @ (learner)",
            "delivery @ (05:00-10:00)",
            "yes @ (05:00-10:00)",
            "yes @ permit",
            "no @\t(Su)",
            "",
        ] {
            assert_eq!(TimedAccess::read(value), None, "{value}");
        }
    }

    #[test]
    fn what_is_more_than_days_and_hours_is_not_read_at_all() {
        for value in [
            "30 @ (Mo-Fr 07:00-17:00; SH off)",
            "30 @ (SH 07:00-17:00)",
            "30 @ (Sep-Jun 07:00-17:00)",
            "60 @ wet",
            "60 @ (weight>3.5)",
            "walk @ (07:00-17:00)",
            "30 @ (07:00-25:00)",
            "30 @ (07:00-07:00)",
            "30 @ (07:00-09:00); 50 @ snow",
            "",
            "30",
        ] {
            assert_eq!(timed_rules(value), None, "{value}");
        }
        assert_eq!(timed_rules(&"30 @ (Mo);".repeat(40)), None);
    }
}
