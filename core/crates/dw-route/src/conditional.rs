//! Speed limits that hold at some hours or days, as the map writes them in
//! `maxspeed:conditional`, such as `30 @ (Mo-Fr 07:00-17:00); 60 @ (Sa,Su)`.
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

/// One limit and when it holds.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TimedRule {
    pub kph: u16,
    /// A bit a day, Monday the lowest.
    days: u8,
    /// Minutes of the day, from and up to. One whose end is not after its start runs past
    /// midnight into the next day.
    hours: Vec<(u16, u16)>,
}

impl TimedRule {
    /// Whether it holds on `weekday`, Monday being 0, at `minute` of the local day.
    #[must_use]
    pub fn holds(&self, weekday: u8, minute: u16) -> bool {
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
    if value.len() > MAX_CHARS {
        return None;
    }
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
    rules.into_iter().map(rule_of).collect()
}

fn rule_of(rule: &str) -> Option<TimedRule> {
    let (limit, when) = rule.split_once('@')?;
    let kph = limit_kph(limit)?;
    let when = when.trim();
    let when = match when.strip_prefix('(') {
        Some(inside) => inside.strip_suffix(')')?.trim(),
        None => when,
    };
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
    Some(TimedRule { kph, days, hours })
}

fn day_of(name: &str) -> Option<usize> {
    DAYS.iter().position(|day| *day == name)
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
