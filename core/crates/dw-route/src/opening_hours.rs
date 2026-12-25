//! What the places beside a route say about themselves beyond their position: whether they are
//! open, read from the `opening_hours` text of the map, and where to take a break.
//!
//! Only a small part of the syntax is read. Anything else is [`OpenState::Unknown`]: a wrong
//! "open" would send a driver to a closed door.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::xml::{check_size, clean_name};
use crate::{NearbyKind, RouteError, along_query};

/// A tag value of the map is at most this long.
const MAX_TEXT: usize = 255;
const MINUTES_PER_DAY: u16 = 24 * 60;
const MINUTES_PER_WEEK: u16 = 7 * MINUTES_PER_DAY;
const DAYS: [&str; 7] = ["Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"];
/// The most elements of an answer that are read.
const MAX_ELEMENTS: usize = 1_000;
/// A list to pick from, not all there is.
const MAX_STOPS_LISTED: usize = 20;
/// How far ahead rest stops are looked for, as for the other lists beside a route.
const AHEAD_M: f64 = 50_000.0;
/// A rest area is wide, and its middle stands well off the carriageway.
const REST_REACH_M: f64 = 250.0;

/// Whether a place is open at one moment of the week.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OpenState {
    Open,
    Closed,
    /// The text is absent, or says something this reader does not know.
    Unknown,
}

/// A moment of the week where the place is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct WeekTime {
    /// Zero is Monday.
    pub weekday: u8,
    /// Minutes after midnight.
    pub minute: u16,
}

/// Open from a minute to another. An end past midnight runs into the next day.
#[derive(Debug, Clone, Copy)]
struct Span {
    start: u16,
    end: u16,
}

#[derive(Debug, Default)]
struct Week {
    days: [Vec<Span>; 7],
    /// Closed on public holidays, which this reader has no calendar of.
    closed_on_holidays: bool,
}

/// Whether a place with this `opening_hours` text is open at `at`.
///
/// Read are `24/7`, rules separated by `;` of days (`Mo`, `Mo-Fr`, `Mo,We`) and times
/// (`08:00-12:00,13:00-18:00`, past midnight too), `off` or `closed`, and `PH off`.
#[must_use]
pub fn open_state(text: &str, at: WeekTime) -> OpenState {
    opening_at(text, at).state
}

/// Whether a place is open at a moment, and for how long that holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Opening {
    pub state: OpenState,
    /// Minutes until it opens or closes. Absent when it never does, or the hours are not known.
    pub changes_in: Option<u16>,
}

/// As [`open_state`], with when that changes.
#[must_use]
pub fn opening_at(text: &str, at: WeekTime) -> Opening {
    let unknown = Opening {
        state: OpenState::Unknown,
        changes_in: None,
    };
    if at.weekday > 6 || at.minute >= MINUTES_PER_DAY {
        return unknown;
    }
    let Some(week) = parse(text) else {
        return unknown;
    };
    let now = u16::from(at.weekday) * MINUTES_PER_DAY + at.minute;
    let open = week.is_open(now);
    let state = match (open, week.closed_on_holidays) {
        // Today may be a holiday.
        (true, true) => OpenState::Unknown,
        (true, false) => OpenState::Open,
        (false, _) => OpenState::Closed,
    };
    let changes_in = (1..MINUTES_PER_WEEK)
        .find(|ahead| week.is_open((now + ahead) % MINUTES_PER_WEEK) != open)
        .filter(|_| state != OpenState::Unknown);
    Opening { state, changes_in }
}

impl Week {
    /// At a minute of the week, from Monday at midnight.
    fn is_open(&self, minute: u16) -> bool {
        let today = usize::from(minute / MINUTES_PER_DAY);
        let minute = minute % MINUTES_PER_DAY;
        let spans = |day: usize| self.days.get(day % 7).map_or(&[][..], Vec::as_slice);
        spans(today)
            .iter()
            .any(|span| (span.start..span.end).contains(&minute))
            || spans(today + 6)
                .iter()
                .any(|span| span.end > MINUTES_PER_DAY && minute < span.end - MINUTES_PER_DAY)
    }
}

/// How far from where a search puts a place its own mark in the map may be. A large one is
/// found by its door or by its middle.
const SAME_PLACE_M: f64 = 150.0;

/// The query for the hours of the places around `at`, and for the buildings there that have a
/// door on the map, which [`crate::place_entrances`] reads.
#[must_use]
pub fn place_hours_query(at: LatLng) -> String {
    format!(
        "[out:json][timeout:10];nwr(around:{SAME_PLACE_M:.0},{:.5},{:.5})[opening_hours][name];out tags center 50;\
         node(around:{SAME_PLACE_M:.0},{:.5},{:.5})[entrance]->.doors;\
         way(bn.doors)[building];out tags geom 100;.doors out 200;",
        at.lat(),
        at.lng(),
        at.lat(),
        at.lng()
    )
}

/// The hours of the place called `name` at `at`, as the map writes them, from the answer to
/// [`place_hours_query`]. Absent when no place there has that name: the hours of the shop next
/// door would be a wrong answer.
///
/// # Errors
/// As [`places_open`].
pub fn place_hours(answer: &[u8], at: LatLng, name: &str) -> Result<Option<String>, RouteError> {
    let wanted = name.trim().to_lowercase();
    Ok(elements(answer)?
        .iter()
        .filter(|element| {
            tag(element, "name").is_some_and(|name| name.trim().to_lowercase() == wanted)
        })
        .filter_map(|element| {
            let hours = tag(element, "opening_hours").filter(|text| text.len() <= MAX_TEXT)?;
            let away = position(element)?.distance_to(at).get();
            (away <= 2.0 * SAME_PLACE_M).then_some((away, hours))
        })
        .min_by(|a, b| a.0.total_cmp(&b.0))
        .map(|(_, hours)| hours.to_owned()))
}

fn parse(text: &str) -> Option<Week> {
    if text.len() > MAX_TEXT || !text.is_ascii() {
        return None;
    }
    let mut week = Week::default();
    let mut told = [false; 7];
    let mut rules = 0;
    for rule in text
        .split(';')
        .map(str::trim)
        .filter(|rule| !rule.is_empty())
    {
        let named = read_rule(rule, &mut week)?;
        for (told, named) in told.iter_mut().zip(named) {
            *told |= named;
        }
        rules += 1;
    }
    // `Su off` alone says when it is closed, and nothing of the other days.
    let some_hours = week.days.iter().any(|day| !day.is_empty());
    (rules > 0 && (some_hours || told == [true; 7])).then_some(week)
}

/// One rule, which takes the place of what earlier ones said of the days it names. Those
/// days are given.
fn read_rule(rule: &str, week: &mut Week) -> Option<[bool; 7]> {
    if rule == "24/7" {
        let all_day = Span {
            start: 0,
            end: MINUTES_PER_DAY,
        };
        week.days = std::array::from_fn(|_| vec![all_day]);
        return Some([true; 7]);
    }
    let starts_with_days = rule.starts_with(|first: char| first.is_ascii_alphabetic())
        && !matches!(rule, "off" | "closed");
    let (days, rest) = if starts_with_days {
        rule.split_once(' ')?
    } else {
        ("Mo-Su", rule)
    };
    let (named, holidays) = read_days(days)?;
    // Blanks after a comma between two times are common. Anything else does not survive this.
    let times: String = rest.split_ascii_whitespace().collect();
    let spans = if matches!(times.as_str(), "off" | "closed") {
        Vec::new()
    } else {
        times.split(',').map(read_span).collect::<Option<_>>()?
    };
    if holidays {
        // Other hours on holidays cannot be told from the usual ones.
        if !spans.is_empty() {
            return None;
        }
        week.closed_on_holidays = true;
    }
    for (day, named) in week.days.iter_mut().zip(named) {
        if named {
            day.clone_from(&spans);
        }
    }
    Some(named)
}

/// The days a selector names, and whether it names public holidays.
fn read_days(selector: &str) -> Option<([bool; 7], bool)> {
    let day = |name: &str| DAYS.iter().position(|known| *known == name);
    let mut named = [false; 7];
    let mut holidays = false;
    for part in selector.split(',') {
        if part == "PH" {
            holidays = true;
            continue;
        }
        let (first, last) = part.split_once('-').unwrap_or((part, part));
        let (first, last) = (day(first)?, day(last)?);
        // `Sa-Mo` goes over the end of the week.
        let length = (last + 7 - first) % 7 + 1;
        for offset in 0..length {
            if let Some(flag) = named.get_mut((first + offset) % 7) {
                *flag = true;
            }
        }
    }
    Some((named, holidays))
}

fn read_span(text: &str) -> Option<Span> {
    let (start, end) = text.split_once('-')?;
    let start = read_clock(start).filter(|minute| *minute < MINUTES_PER_DAY)?;
    let end = read_clock(end)?;
    let end = if end > start {
        end
    } else {
        end + MINUTES_PER_DAY
    };
    Some(Span { start, end })
}

/// `HH:MM`, up to `24:00`.
fn read_clock(text: &str) -> Option<u16> {
    let (hours, minutes) = text.split_once(':')?;
    let number = |part: &str| {
        let digits = part.len() == 2 && part.bytes().all(|byte| byte.is_ascii_digit());
        digits.then(|| part.parse::<u16>().ok()).flatten()
    };
    let (hours, minutes) = (number(hours)?, number(minutes)?);
    let total = hours * 60 + minutes;
    (minutes < 60 && total <= MINUTES_PER_DAY).then_some(total)
}

/// Where each place of a map answer stands and whether it is open at `at`. Places whose hours
/// are absent or not understood are left out.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not an answer
/// of the map service, and the size errors of any file.
pub fn places_open(answer: &[u8], at: WeekTime) -> Result<Vec<(LatLng, bool)>, RouteError> {
    Ok(elements(answer)?
        .iter()
        .filter_map(|element| {
            let open = match open_state(tag(element, "opening_hours")?, at) {
                OpenState::Open => true,
                OpenState::Closed => false,
                OpenState::Unknown => return None,
            };
            Some((position(element)?, open))
        })
        .collect())
}

/// What a place to take a break at is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestKind {
    /// A rest area or a service area of a road.
    RestArea,
    Toilets,
}

/// A place to take a break at, ahead along the route.
#[derive(Debug, Clone, PartialEq)]
pub struct RestStop {
    pub name: Option<String>,
    pub kind: RestKind,
    pub position: LatLng,
    /// How far ahead along the route it is.
    pub distance: Meters,
    pub open: OpenState,
}

/// The query for the rest areas and toilets beside the next stretch of `line`, from `from`
/// along it. Absent when nothing of the route is left.
#[must_use]
pub fn rest_query(line: &Polyline, from: Meters) -> Option<String> {
    // The corridor along the line is written as for the other places beside a route.
    let fuel = along_query(line, NearbyKind::Fuel, from)?;
    let (head, tail) = fuel.split_once("nwr")?;
    let (around, _) = tail.split_once("[amenity=fuel]")?;
    let mut query = String::new();
    // Writing to a String cannot fail.
    let _ = write!(
        query,
        r#"{head}(nwr{around}[highway~"^(rest_area|services)$"];nwr{around}[amenity=toilets][access!~"^(private|no)$"];);out center {MAX_ELEMENTS};"#
    );
    Some(query)
}

/// Reads the answer to [`rest_query`]: the places still ahead of `from`, the next one first.
///
/// # Errors
/// As [`places_open`].
pub fn rest_stops(
    answer: &[u8],
    line: &Polyline,
    from: Meters,
    at: WeekTime,
) -> Result<Vec<RestStop>, RouteError> {
    let elements = elements(answer)?;
    let start = if from.get().is_finite() {
        from.get().max(0.0)
    } else {
        0.0
    };
    let Ok(ahead) = line.slice(Meters::new(start), Meters::new(start + AHEAD_M)) else {
        return Ok(Vec::new());
    };
    let index = SegmentIndex::build(&ahead);
    let mut found: Vec<RestStop> = elements
        .iter()
        .filter_map(|element| {
            let kind = rest_kind(element)?;
            let position = position(element)?;
            // The first time the route passes it. Under way, what projects on the very start
            // of the stretch is behind the driver.
            let hit = index
                .within(&ahead, position, Meters::new(REST_REACH_M))
                .into_iter()
                .find(|hit| start <= 0.0 || hit.along.get() > 0.0)?;
            Some(RestStop {
                name: tag(element, "name").and_then(clean_name),
                kind,
                position,
                distance: hit.along,
                open: tag(element, "opening_hours")
                    .map_or(OpenState::Unknown, |text| open_state(text, at)),
            })
        })
        .collect();
    found.sort_by(|a, b| a.distance.get().total_cmp(&b.distance.get()));
    found.truncate(MAX_STOPS_LISTED);
    Ok(found)
}

fn rest_kind(element: &Value) -> Option<RestKind> {
    if matches!(tag(element, "highway"), Some("rest_area" | "services")) {
        return Some(RestKind::RestArea);
    }
    let public = !matches!(tag(element, "access"), Some("private" | "no"));
    (tag(element, "amenity") == Some("toilets") && public).then_some(RestKind::Toilets)
}

/// The elements of a whole answer of the map service.
pub(crate) fn elements(answer: &[u8]) -> Result<Vec<Value>, RouteError> {
    check_size(answer)?;
    let mut answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    // The service says in a remark that it gave up part way.
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    match answer.get_mut("elements").map(Value::take) {
        Some(Value::Array(mut elements)) => {
            elements.truncate(MAX_ELEMENTS);
            Ok(elements)
        }
        _ => Err(RouteError::UnknownFormat),
    }
}

pub(crate) fn tag<'a>(element: &'a Value, key: &str) -> Option<&'a str> {
    element.get("tags")?.get(key)?.as_str()
}

/// A node has its position, a way or a relation has the middle of its outline.
pub(crate) fn position(element: &Value) -> Option<LatLng> {
    let at = element.get("center").unwrap_or(element);
    LatLng::new(at.get("lat")?.as_f64()?, at.get("lon")?.as_f64()?).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    const MON: u8 = 0;
    const TUE: u8 = 1;
    const FRI: u8 = 4;
    const SAT: u8 = 5;
    const SUN: u8 = 6;

    fn state(text: &str, weekday: u8, hour: u16, minute: u16) -> OpenState {
        open_state(
            text,
            WeekTime {
                weekday,
                minute: hour * 60 + minute,
            },
        )
    }

    fn opening(text: &str, weekday: u8, hour: u16, minute: u16) -> Opening {
        let minute = hour * 60 + minute;
        opening_at(text, WeekTime { weekday, minute })
    }

    #[test]
    fn when_a_place_opens_or_closes_next_is_told() {
        let shop = "Mo-Fr 08:00-12:00, 13:00-18:00; Sa 09:00-13:00";
        let told = |state, changes_in| Opening { state, changes_in };
        assert_eq!(opening(shop, MON, 11, 0), told(OpenState::Open, Some(60)));
        assert_eq!(
            opening(shop, MON, 12, 30),
            told(OpenState::Closed, Some(30))
        );
        // From Saturday afternoon to Monday morning, over the end of the week.
        assert_eq!(
            opening(shop, SAT, 13, 0),
            told(OpenState::Closed, Some(43 * 60))
        );
        // Past midnight.
        let bar = "Mo-Su 18:00-02:00";
        assert_eq!(opening(bar, SUN, 23, 0), told(OpenState::Open, Some(180)));
        assert_eq!(opening("24/7", SUN, 3, 0), told(OpenState::Open, None));
        // Open today unless it is a holiday: nothing is promised.
        let office = "Mo-Fr 09:00-17:00; PH off";
        assert_eq!(opening(office, MON, 10, 0), told(OpenState::Unknown, None));
        assert_eq!(
            opening(office, MON, 17, 0),
            told(OpenState::Closed, Some(16 * 60))
        );
        assert_eq!(
            opening("by appointment", MON, 10, 0),
            told(OpenState::Unknown, None)
        );
    }

    #[test]
    fn the_hours_are_those_of_the_place_of_that_name() {
        let answer = br#"{"elements":[
            {"lat":0.0,"lon":0.0001,"tags":{"name":"Bakery","opening_hours":"24/7"}},
            {"lat":0.0,"lon":0.001,"tags":{"name":"Museum","opening_hours":"Tu-Su 10:00-18:00"}},
            {"center":{"lat":0.0,"lon":0.0005},"tags":{"name":"museum ","opening_hours":"Tu 10:00-18:00"}},
            {"lat":1.0,"lon":0.0,"tags":{"name":"Library","opening_hours":"24/7"}}
        ]}"#;
        let at = LatLng::new(0.0, 0.0).unwrap();
        let hours = |name| place_hours(answer, at, name).unwrap();
        // The nearest of two with the name.
        assert_eq!(hours("Museum").as_deref(), Some("Tu 10:00-18:00"));
        assert_eq!(hours("Theatre"), None);
        assert_eq!(hours("Library"), None);
        assert!(
            place_hours_query(at).contains("(around:150,0.00000,0.00000)[opening_hours][name]")
        );
    }

    #[test]
    fn days_and_times_are_read() {
        let shop = "Mo-Fr 08:00-12:00, 13:00-18:00; Sa 09:00-13:00";
        assert_eq!(state(shop, MON, 8, 0), OpenState::Open);
        assert_eq!(state(shop, MON, 12, 30), OpenState::Closed);
        assert_eq!(state(shop, FRI, 17, 59), OpenState::Open);
        assert_eq!(state(shop, FRI, 18, 0), OpenState::Closed);
        assert_eq!(state(shop, SAT, 10, 0), OpenState::Open);
        assert_eq!(state(shop, SUN, 10, 0), OpenState::Closed);
        assert_eq!(state("24/7", SUN, 3, 0), OpenState::Open);
        assert_eq!(state("06:00-22:00", SUN, 7, 0), OpenState::Open);
        assert_eq!(state("Sa-Mo 10:00-11:00", SUN, 10, 30), OpenState::Open);
        assert_eq!(state("Sa-Mo 10:00-11:00", TUE, 10, 30), OpenState::Closed);
        assert_eq!(state("24/7; Su off", SUN, 10, 0), OpenState::Closed);
    }

    #[test]
    fn hours_past_midnight_run_into_the_next_day() {
        let bar = "Fr 20:00-02:00";
        assert_eq!(state(bar, FRI, 23, 0), OpenState::Open);
        assert_eq!(state(bar, SAT, 1, 59), OpenState::Open);
        assert_eq!(state(bar, SAT, 2, 0), OpenState::Closed);
        assert_eq!(state(bar, FRI, 1, 0), OpenState::Closed);
    }

    #[test]
    fn a_public_holiday_is_never_guessed_open() {
        let office = "Mo-Fr 09:00-17:00; PH off";
        assert_eq!(state(office, MON, 10, 0), OpenState::Unknown);
        assert_eq!(state(office, MON, 20, 0), OpenState::Closed);
        assert_eq!(
            state("Mo-Su 09:00-17:00; PH 10:00-12:00", MON, 10, 0),
            OpenState::Unknown
        );
    }

    #[test]
    fn a_rule_that_only_says_when_it_is_closed_says_nothing_of_the_other_days() {
        assert_eq!(state("PH off", MON, 10, 0), OpenState::Unknown);
        assert_eq!(state("Su off", MON, 10, 0), OpenState::Unknown);
        assert_eq!(state("off", MON, 10, 0), OpenState::Closed);
    }

    #[test]
    fn what_is_not_understood_is_unknown() {
        let long = "Mo 09:00-10:00;".repeat(40);
        for text in [
            "",
            ";",
            "sunrise-sunset",
            "Mo-Fr 09:00+",
            "Apr-Oct 09:00-17:00",
            "Mo-Fr 09:00-17:00 \"by appointment\"",
            "Mo-Fr 09:00-12:00, Sa 10:00-12:00",
            "Mo 9:00-17:00",
            "Mo 09:00-25:00",
            "Mo 24:00-25:00",
            "Mo[1] 09:00-17:00",
            "Xx 09:00-17:00",
            "Mo",
            "Lu–Vi 09:00-17:00",
            long.as_str(),
        ] {
            assert_eq!(state(text, MON, 10, 0), OpenState::Unknown, "{text}");
        }
        assert_eq!(state("24/7", 7, 0, 0), OpenState::Unknown);
        assert_eq!(state("24/7", MON, 24, 0), OpenState::Unknown);
    }

    /// 2 km east along the equator.
    fn road() -> Polyline {
        Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 0.018).unwrap(),
        ])
        .unwrap()
    }

    const NOON: WeekTime = WeekTime {
        weekday: MON,
        minute: 720,
    };

    #[test]
    fn only_places_with_hours_understood_say_whether_they_are_open() {
        let answer = br#"{"elements":[
            {"lat":0.0,"lon":0.001,"tags":{"opening_hours":"24/7"}},
            {"center":{"lat":0.0,"lon":0.002},"tags":{"opening_hours":"Su 10:00-11:00"}},
            {"lat":0.0,"lon":0.003,"tags":{"opening_hours":"sometimes"}},
            {"lat":0.0,"lon":0.004,"tags":{}},
            {"lat":95.0,"lon":0.004,"tags":{"opening_hours":"24/7"}}
        ]}"#;
        let open: Vec<_> = places_open(answer, NOON)
            .unwrap()
            .into_iter()
            .map(|(_, open)| open)
            .collect();
        assert_eq!(open, [true, false]);
        assert!(places_open(b"{", NOON).is_err());
        assert!(places_open(br#"{"remark":"timeout","elements":[]}"#, NOON).is_err());
        assert!(places_open(b"{}", NOON).is_err());
    }

    #[test]
    fn rest_areas_and_toilets_ahead_are_listed_in_the_order_they_come() {
        let query = rest_query(&road(), Meters::ZERO).unwrap();
        assert_eq!(
            query,
            "[out:json][timeout:25];(nwr(around:160,0.00000,0.00000,0.00000,0.01800)\
             [highway~\"^(rest_area|services)$\"];nwr(around:160,0.00000,0.00000,0.00000,0.01800)\
             [amenity=toilets][access!~\"^(private|no)$\"];);out center 1000;"
        );
        assert_eq!(rest_query(&road(), Meters::new(9_000.0)), None);

        let answer = br#"{"elements":[
            {"lat":0.0005,"lon":0.012,"tags":{"amenity":"toilets","opening_hours":"24/7"}},
            {"center":{"lat":0.001,"lon":0.004},"tags":{"highway":"services","name":"Halfway"}},
            {"lat":0.0,"lon":0.006,"tags":{"amenity":"toilets","access":"private"}},
            {"lat":0.01,"lon":0.006,"tags":{"highway":"rest_area"}}
        ]}"#;
        let all = rest_stops(answer, &road(), Meters::ZERO, NOON).unwrap();
        let seen: Vec<_> = all.iter().map(|stop| (stop.kind, stop.open)).collect();
        assert_eq!(
            seen,
            [
                (RestKind::RestArea, OpenState::Unknown),
                (RestKind::Toilets, OpenState::Open)
            ]
        );
        assert_eq!(all[0].name.as_deref(), Some("Halfway"));
        let later = rest_stops(answer, &road(), Meters::new(1_000.0), NOON).unwrap();
        assert_eq!(later.len(), 1);
        let passed = rest_stops(answer, &road(), Meters::new(9_000.0), NOON).unwrap();
        assert_eq!(passed, []);
    }
}
