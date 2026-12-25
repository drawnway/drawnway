//! What holds at some hours or days, as the map writes it: speed limits in
//! `maxspeed:conditional`, such as `30 @ (Mo-Fr 07:00-17:00); 60 @ (Sa,Su)`, and roads closed in
//! `motor_vehicle:conditional`, such as `no @ (Su 09:00-17:00)`.
//!
//! Only days of the week and hours are read. A value with anything else, such as a month, a
//! public or school holiday, or the weather, is left out whole: half of it could say a limit
//! holds when the other half says it does not.

use crate::provider::limit_kph;

/// A value longer than this is not one a sign says.
const MAX_CHARS: usize = 255;
/// Rules in one value, and spans of hours in one rule.
const MAX_PARTS: usize = 8;
const MINUTES_PER_DAY: u16 = 1_440;
const EVERY_DAY: u8 = 0b111_1111;
const DAYS: [&str; 7] = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];
/// Not how the map writes them, and found in it all the same.
const LONG_DAYS: [&str; 7] = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];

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
    rules: Vec<(bool, Vec<Hours>)>,
}

impl TimedAccess {
    /// Whether it is closed on `weekday`, Monday being 0, at `minute` of the local day.
    pub(crate) fn is_closed(&self, weekday: u8, minute: u16) -> bool {
        self.rules
            .iter()
            .rev()
            .find(|(_, hours)| hours.iter().any(|hours| hours.holds(weekday, minute)))
            .is_some_and(|(closed, _)| *closed)
    }

    /// The hours of a value, or none when any part of it cannot be read or it closes nothing.
    pub(crate) fn read(value: &str) -> Option<Self> {
        // It is kept as one field of a line of text.
        if value.contains(char::is_control) {
            return None;
        }
        let value = tidy(value)?;
        let rules: Vec<(bool, Vec<Hours>)> = parts_of(&value)?
            .into_iter()
            // What the holder of a permit may do does not hold for others.
            .filter(|rule| !rule.contains("permit"))
            .map(|rule| {
                let (access, when) = rule.split_once('@')?;
                let closed = match access.trim() {
                    "no" => true,
                    "yes" | "designated" | "permissive" => false,
                    _ => return None,
                };
                let hours = without_brackets(when)?.split(';').map(str::trim);
                Some((
                    closed,
                    hours.map(week_hours_of).collect::<Option<Vec<_>>>()?,
                ))
            })
            .collect::<Option<_>>()?;
        rules
            .iter()
            .any(|(closed, _)| *closed)
            .then_some(Self { rules })
    }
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
        let on = |day: u8| self.days & (1 << (day % 7)) != 0;
        let yesterday = weekday % 7 + 6;
        self.hours.iter().any(|&(from, to)| {
            if from < to {
                on(weekday) && (from..to).contains(&minute)
            } else {
                (on(weekday) && minute >= from) || (on(yesterday) && minute < to)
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

/// The rules a value is made of, each with its condition.
fn parts_of(value: &str) -> Option<Vec<&str>> {
    // A `;` inside brackets parts the conditions of one rule, which is more than is read.
    let mut depth = 0_i32;
    let rules: Vec<&str> = value
        .split(|c| {
            depth += i32::from(c == '(') - i32::from(c == ')');
            c == ';' && depth == 0
        })
        .map(str::trim)
        .filter(|rule| !rule.is_empty())
        .collect();
    if rules.is_empty() || rules.len() > MAX_PARTS {
        return None;
    }
    Some(rules)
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
        assert!(sunday.is_closed(SUNDAY, 9 * 60));
        assert!(!sunday.is_closed(SUNDAY, 17 * 60));
        assert!(!sunday.is_closed(SATURDAY, 12 * 60));

        // Days alone, holidays among them, are closed whole.
        let days = TimedAccess::read("no @ (Su,PH)").unwrap();
        assert!(days.is_closed(SUNDAY, 23 * 60));
        assert!(!days.is_closed(MONDAY, 12 * 60));

        let nights =
            "no @ (Mo-Fr 00:00-07:00, 20:00-24:00; Sa,Su,PH 00:00-24:00); yes @ permit_holder";
        let nights = TimedAccess::read(nights).unwrap();
        assert!(nights.is_closed(MONDAY, 21 * 60));
        assert!(!nights.is_closed(MONDAY, 12 * 60));
        assert!(nights.is_closed(SATURDAY, 12 * 60));

        let tunnel = TimedAccess::read("no @ (Mo-Fr); yes @ (Mo-Fr 06:15-10:00)").unwrap();
        assert!(!tunnel.is_closed(MONDAY, 7 * 60));
        assert!(tunnel.is_closed(MONDAY, 11 * 60));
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
            assert!(access.is_closed(SUNDAY, 12 * 60), "{value}");
            assert!(!access.is_closed(SUNDAY, 19 * 60), "{value}");
            assert!(!access.is_closed(MONDAY, 12 * 60), "{value}");
        }
        for value in ["no @ (Sund)", "no @ (S)", "no @ (Su Mo 08:00-18:00)"] {
            assert_eq!(TimedAccess::read(value), None, "{value}");
        }
    }

    #[test]
    fn a_closure_with_a_part_that_cannot_be_read_is_no_closure() {
        for value in [
            "no @ (sunset-sunrise)",
            "no @ (Nov-May)",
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
