//! A place typed or pasted as text: coordinates in the ways people write them.
//!
//! This is for places with no street address. Nothing is looked up: the text either says
//! where the place is, or it is refused. A text that can be read in two ways is refused too.

use thiserror::Error;

use crate::LatLng;
use crate::plus_code;

/// Longer texts are not read. A shared message with a name and a map link is under this.
const MAX_CHARS: usize = 512;
const GEO_SCHEME: &str = "geo:";
/// What another app sends to ask for guidance to a place: `google.navigation:q=lat,lng`.
const NAVIGATION_SCHEME: &str = "google.navigation:";
const MINUTES_PER_DEGREE: f64 = 60.0;
const SECONDS_PER_DEGREE: f64 = 3_600.0;

/// Why a text is not a place.
#[derive(Debug, Error, Clone, Copy, PartialEq, Eq)]
pub enum PlaceError {
    #[error("no text to read")]
    Empty,
    #[error("the text is too long to be coordinates")]
    TooLong,
    #[error("the text is not coordinates")]
    NotCoordinates,
    #[error("the text can be read as more than one place")]
    Ambiguous,
    #[error("the coordinates are not on Earth")]
    OutOfRange,
    #[error("a short plus code needs a known place nearby")]
    NeedsPlaceNearby,
}

/// The place a text names.
///
/// Read: decimal degrees with a dot or a comma (`-23.5613, -46.6565`), degrees and minutes,
/// degrees, minutes and seconds, each with signs or with the letters of north, south, east and
/// west, a `geo:` address, a link from a map site that has the place written in it, and plus
/// codes. Latitude comes first unless the letters say otherwise. `near` is where a short plus
/// code is taken to be.
///
/// The letter O is west in Portuguese, Spanish, French and Italian and east in German and
/// Dutch. `west_o` says the writer's language is one of the first: without it a text with
/// that letter has two readings and is refused.
///
/// # Errors
/// A [`PlaceError`] that says why the text is not one place.
pub fn parse_place(text: &str, near: Option<LatLng>, west_o: bool) -> Result<LatLng, PlaceError> {
    let text = text.trim();
    if text.is_empty() {
        return Err(PlaceError::Empty);
    }
    if text.chars().count() > MAX_CHARS {
        return Err(PlaceError::TooLong);
    }
    if let Some(scheme) = text.get(..GEO_SCHEME.len())
        && scheme.eq_ignore_ascii_case(GEO_SCHEME)
    {
        return geo_address(text.get(GEO_SCHEME.len()..).unwrap_or_default());
    }
    if let Some(scheme) = text.get(..NAVIGATION_SCHEME.len())
        && scheme.eq_ignore_ascii_case(NAVIGATION_SCHEME)
    {
        // An address in words is not coordinates, and nothing here can look one up.
        let asked = asked_place(text.get(NAVIGATION_SCHEME.len()..).unwrap_or_default());
        return written(&asked.ok_or(PlaceError::NotCoordinates)?, false);
    }
    if text.contains("https://") || text.contains("http://") {
        return linked_in(text);
    }
    if plus_code::looks_like(text) {
        return plus_code::decode(text, near);
    }
    // A plus code followed by the name of a town. A full code needs no town. A short one is
    // near that town, which nothing here can look up, and not near where the reader is.
    if let Some((code, _)) = text.split_once(char::is_whitespace)
        && plus_code::looks_like(code)
    {
        return plus_code::decode(code, None);
    }
    written(text, west_o)
}

/// The name an address from another app gives its place: `geo:0,0?q=lat,lng(name)`. Only such an
/// address has one, and not a text that merely has something in brackets.
#[must_use]
pub fn place_name(text: &str) -> Option<String> {
    let text = text.trim();
    if text.chars().count() > MAX_CHARS {
        return None;
    }
    let (scheme, rest) = text.split_at_checked(text.find(':')? + 1)?;
    let query = if scheme.eq_ignore_ascii_case(GEO_SCHEME) {
        rest.split_once('?')?.1
    } else if scheme.eq_ignore_ascii_case(NAVIGATION_SCHEME) {
        rest
    } else {
        return None;
    };
    let asked = unescaped(query.split('&').find_map(|pair| pair.strip_prefix("q="))?);
    let (place, name) = asked.split_once('(')?;
    // Brackets after words are part of a search, and not the name of the place.
    written(place, false).ok()?;
    let name = name.trim_end();
    let name = name.strip_suffix(')').unwrap_or(name).trim();
    (!name.is_empty()).then(|| name.to_owned())
}

/// The names map sites give a place in the query of a link, the destination first. The
/// middle of the view (`center`) is not one of them: it is where the map was, not a place.
const PLACE_KEYS: [&str; 5] = ["destination", "daddr", "q", "query", "ll"];

/// Of [`PLACE_KEYS`], the ones that name where to go. A link that names it in words is not
/// read as some other point it also carries.
const DESTINATION_KEYS: usize = 2;

/// A link shared by a map app or site, when the place is written in it. Nothing is fetched,
/// so a shortened link, which only its site can open, is refused.
/// The place the links of a message name. A link that names none, as one to some other page
/// in the name of a place, is passed over. Two links to two places are no answer, and neither
/// is a link that names a place badly: nothing says which of them the sender meant.
fn linked_in(text: &str) -> Result<LatLng, PlaceError> {
    let links = text.split_whitespace().filter_map(|word| {
        let at = word.find("https://").or_else(|| word.find("http://"))?;
        word.get(at..)
    });
    let mut found: Option<LatLng> = None;
    for link in links {
        match linked(link) {
            Ok(place) if found.is_some_and(|other| other != place) => {
                return Err(PlaceError::Ambiguous);
            }
            Ok(place) => found = Some(place),
            Err(PlaceError::NotCoordinates) => {}
            Err(error) => return Err(error),
        }
    }
    found.ok_or(PlaceError::NotCoordinates)
}

fn linked(link: &str) -> Result<LatLng, PlaceError> {
    let (rest, fragment) = link.split_once('#').unwrap_or((link, ""));
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    let value = |key: &str| {
        query
            .split('&')
            .filter_map(|pair| pair.split_once('='))
            .find(|(name, _)| *name == key)
            .map(|(_, value)| value)
    };
    for (nth, key) in PLACE_KEYS.iter().enumerate() {
        let Some(value) = value(key) else {
            continue;
        };
        match written(&unescaped(value), false) {
            Err(PlaceError::NotCoordinates) if nth >= DESTINATION_KEYS => {}
            answer => return answer,
        }
    }
    // OpenStreetMap: a marker in the query, or the middle of the map after `#map=zoom/`.
    let marker = value("mlat").zip(value("mlon"));
    let middle = fragment.strip_prefix("map=").and_then(|map| {
        let mut parts = map.split('/').skip(1);
        parts.next().zip(parts.next())
    });
    let plain = marker
        .or_else(|| pinned(path))
        .or(middle)
        .or_else(|| viewed(path));
    let (lat, lng) = plain.ok_or(PlaceError::NotCoordinates)?;
    let degrees = |text: &str| text.parse::<f64>().map_err(|_| PlaceError::NotCoordinates);
    LatLng::new(degrees(lat)?, degrees(lng)?).map_err(|_| PlaceError::OutOfRange)
}

/// Google Maps: the pin of a place, written `!3d<lat>!4d<lng>` in the path.
fn pinned(path: &str) -> Option<(&str, &str)> {
    let number = |mark: &str| {
        let (_, after) = path.split_once(mark)?;
        after.split(['!', '/', '?']).next()
    };
    number("!3d").zip(number("!4d"))
}

/// Google Maps: `/@lat,lng,zoom` in the path, the middle of the view. It stands for the place
/// only when the link shows nothing else: on a search or on directions it is just where the
/// map happened to be.
fn viewed(path: &str) -> Option<(&str, &str)> {
    if ["/dir/", "/search/"].iter().any(|kind| path.contains(kind)) {
        return None;
    }
    let (_, at) = path.split_once("/@")?;
    let mut parts = at.split(['/', ',']);
    parts.next().zip(parts.next())
}

/// A value from the query of a link as it read before it was put there: each `%` with two
/// hex digits is the byte they name, and a `+` is a space. A `%` with anything else after it
/// stays as it is, and bytes that are no text become the replacement character, which no
/// place is written with.
fn unescaped(value: &str) -> String {
    let bytes = value.as_bytes();
    let mut plain = Vec::with_capacity(bytes.len());
    let mut at = 0;
    while let Some(&byte) = bytes.get(at) {
        let named = bytes
            .get(at + 1..at + 3)
            .filter(|pair| byte == b'%' && pair.iter().all(u8::is_ascii_hexdigit))
            .and_then(|pair| std::str::from_utf8(pair).ok())
            .and_then(|pair| u8::from_str_radix(pair, 16).ok());
        if let Some(named) = named {
            plain.push(named);
            at += 3;
        } else {
            plain.push(if byte == b'+' { b' ' } else { byte });
            at += 1;
        }
    }
    String::from_utf8_lossy(&plain).into_owned()
}

/// The place a query asks for in `q=`, without the name some apps add in brackets. The
/// query is split before anything is unescaped, and the brackets are looked for after, so
/// a name sent escaped is taken off like one sent as it is.
fn asked_place(query: &str) -> Option<String> {
    query
        .split('&')
        .find_map(|pair| pair.strip_prefix("q="))
        .map(unescaped)
        .map(|value| {
            value
                .split('(')
                .next()
                .unwrap_or_default()
                .trim()
                .to_owned()
        })
        .filter(|value| !value.is_empty())
}

/// `geo:lat,lng`, with an optional height, parameters and query. Map apps also write
/// `geo:0,0?q=lat,lng(name)` for a place they want shown with a name: the query is then the
/// place, and the numbers before it only where the map should look.
fn geo_address(rest: &str) -> Result<LatLng, PlaceError> {
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    let numbers: Vec<f64> = path
        .split(';')
        .next()
        .unwrap_or_default()
        .split(',')
        .map(|number| number.trim().parse::<f64>())
        .collect::<Result<_, _>>()
        .map_err(|_| PlaceError::NotCoordinates)?;
    // Latitude, longitude and maybe a height. More is something else, as decimal commas are.
    let (&[lat, lng] | &[lat, lng, _]) = numbers.as_slice() else {
        return Err(PlaceError::NotCoordinates);
    };
    // Exactly zero and zero, as such an address is written. Not a place close to it.
    let nowhere = [lat, lng]
        .iter()
        .all(|degrees| degrees.abs() < f64::MIN_POSITIVE);
    let asked = asked_place(query);
    match asked.as_deref().map(|value| written(value, false)) {
        Some(Ok(place)) => Ok(place),
        // A name in the query leaves the numbers before it, unless they are the zeros that
        // stand for no place at all.
        Some(Err(PlaceError::NotCoordinates)) | None if !nowhere || asked.is_none() => {
            LatLng::new(lat, lng).map_err(|_| PlaceError::OutOfRange)
        }
        Some(Err(error)) => Err(error),
        None => Err(PlaceError::NotCoordinates),
    }
}

/// A text with more commas between digits than this is not a pair of coordinates however
/// they are read: degrees, minutes and seconds with decimals, twice, have seven.
const MAX_TIGHT_COMMAS: usize = 7;

/// Coordinates written out. A comma between digits can be a decimal mark or part two numbers,
/// each one by itself, so every reading is tried, and the text is a place only when all the
/// readings that give a place give the same one.
fn written(text: &str, west_o: bool) -> Result<LatLng, PlaceError> {
    let chars: Vec<char> = text.chars().collect();
    let tight = tight_commas(&chars);
    if tight.len() > MAX_TIGHT_COMMAS {
        return Err(PlaceError::NotCoordinates);
    }
    // One bit for each comma: set, it is a decimal mark.
    let readings = 0..1_u32 << tight.len();
    let mut found: Option<LatLng> = None;
    let mut out_of_range = false;
    // The letter O is read as each side it can stand for, like the commas: a text that is
    // a place either way, and not the same place, is refused.
    let sides_of_o: &[Side] = if west_o {
        &[Side::West]
    } else {
        &[Side::West, Side::East]
    };
    for reading in readings {
        let chars = with_commas(&chars, &tight, reading);
        for &side_of_o in sides_of_o {
            match read(&chars, side_of_o) {
                Ok(place) if found.is_some_and(|other| other != place) => {
                    return Err(PlaceError::Ambiguous);
                }
                Ok(place) => found = Some(place),
                Err(PlaceError::OutOfRange) => out_of_range = true,
                Err(_) => {}
            }
        }
    }
    found.ok_or(if out_of_range {
        PlaceError::OutOfRange
    } else {
        PlaceError::NotCoordinates
    })
}

/// Where the commas with a digit right before and right after are.
fn tight_commas(chars: &[char]) -> Vec<usize> {
    let digit = |at: usize| chars.get(at).is_some_and(char::is_ascii_digit);
    chars
        .iter()
        .enumerate()
        .filter(|&(at, &c)| c == ',' && at > 0 && digit(at - 1) && digit(at + 1))
        .map(|(at, _)| at)
        .collect()
}

/// The text with each comma between digits written as what a reading takes it for: a decimal
/// mark where its bit is set, and a gap between two numbers where it is not.
fn with_commas(chars: &[char], tight: &[usize], reading: u32) -> Vec<char> {
    let mut chars = chars.to_vec();
    for (nth, &at) in tight.iter().enumerate() {
        let decimal = reading >> nth & 1 == 1;
        if let Some(c) = chars.get_mut(at) {
            *c = if decimal { '.' } else { ' ' };
        }
    }
    chars
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Side {
    North,
    South,
    East,
    West,
}

impl Side {
    /// The letters of the four languages the app speaks, and the usual ones of their
    /// neighbours. The letter O is not here: it is west in some languages and east in others.
    const fn of(letter: char) -> Option<Self> {
        match letter {
            'N' | 'n' | '北' => Some(Self::North),
            'S' | 's' | '南' => Some(Self::South),
            'E' | 'e' | 'L' | 'l' | '东' | '東' => Some(Self::East),
            'W' | 'w' | '西' => Some(Self::West),
            _ => None,
        }
    }

    const fn is_latitude(self) -> bool {
        matches!(self, Self::North | Self::South)
    }
}

/// What a number counts, when a mark right after it says so.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Unit {
    Degrees,
    Minutes,
    Seconds,
}

impl Unit {
    const fn of(mark: char) -> Option<Self> {
        match mark {
            '°' | 'º' | '˚' | '度' => Some(Self::Degrees),
            '\'' | '′' | '’' | '分' => Some(Self::Minutes),
            '"' | '″' | '”' | '秒' => Some(Self::Seconds),
            _ => None,
        }
    }
}

#[derive(Clone, Copy)]
struct Number {
    value: f64,
    /// Whether it was written with a sign, and which.
    negative: Option<bool>,
    whole: bool,
    /// The mark written right after it, if any.
    unit: Option<Unit>,
}

#[derive(Clone, Copy)]
enum Token {
    Number(Number),
    Side(Side),
}

/// What parts one number from the next, and the words for latitude and longitude. A mark of
/// degrees, minutes or seconds that stands alone, away from a number, is passed over too.
fn is_filler(c: char) -> bool {
    c.is_whitespace()
        || matches!(c, ',' | '，' | ';' | '纬' | '緯' | '经' | '經')
        || Unit::of(c).is_some()
}

const fn is_sign(c: char) -> bool {
    matches!(c, '-' | '+' | '−')
}

fn tokens(chars: &[char], side_of_o: Side) -> Result<Vec<Token>, PlaceError> {
    let mut found = Vec::new();
    let mut rest = chars.iter().copied().peekable();
    while let Some(c) = rest.next() {
        if is_filler(c) {
            continue;
        }
        if let Some(side) = Side::of(c) {
            found.push(Token::Side(side));
            continue;
        }
        if matches!(c, 'O' | 'o') {
            found.push(Token::Side(side_of_o));
            continue;
        }
        let negative = is_sign(c).then_some(c != '+');
        let mut digits = String::new();
        if negative.is_none() {
            digits.push(c);
        }
        let mut whole = true;
        while let Some(&next) = rest.peek() {
            if next == '.' && whole {
                whole = false;
            } else if !next.is_ascii_digit() {
                break;
            }
            digits.push(next);
            rest.next();
        }
        // Anything else in the text, a word or a second dot, means it is not coordinates.
        let complete = digits.starts_with(|first: char| first.is_ascii_digit())
            && digits.ends_with(|last: char| last.is_ascii_digit())
            && rest.peek() != Some(&'.');
        let value = digits.parse::<f64>().ok().filter(|_| complete);
        let unit = rest.peek().copied().and_then(Unit::of);
        if unit.is_some() {
            rest.next();
        }
        found.push(Token::Number(Number {
            value: value.ok_or(PlaceError::NotCoordinates)?,
            negative,
            whole,
            unit,
        }));
    }
    Ok(found)
}

/// One of the two coordinates: its numbers, and the side of the world written with them.
struct Written {
    side: Option<Side>,
    parts: Vec<Number>,
}

/// Takes one coordinate off the front of the tokens: `count` numbers, with the letter of its
/// side before or after them when `lettered`.
fn coordinate(
    tokens: &mut impl Iterator<Item = Token>,
    count: usize,
    lettered: Option<bool>,
) -> Option<Written> {
    let mut side = None;
    if lettered == Some(true) {
        let Token::Side(before) = tokens.next()? else {
            return None;
        };
        side = Some(before);
    }
    let mut parts = Vec::with_capacity(count);
    for _ in 0..count {
        let Token::Number(number) = tokens.next()? else {
            return None;
        };
        parts.push(number);
    }
    if lettered == Some(false) {
        let Token::Side(after) = tokens.next()? else {
            return None;
        };
        side = Some(after);
    }
    Some(Written { side, parts })
}

fn read(chars: &[char], side_of_o: Side) -> Result<LatLng, PlaceError> {
    let tokens = tokens(chars, side_of_o)?;
    let numbers = tokens
        .iter()
        .filter(|token| matches!(token, Token::Number(_)))
        .count();
    let sides = tokens.len() - numbers;
    // Two, four or six numbers: degrees, with minutes, with seconds. No letters, or one each.
    if !matches!(numbers, 2 | 4 | 6) || !matches!(sides, 0 | 2) {
        return Err(PlaceError::NotCoordinates);
    }
    let lettered = (sides == 2).then(|| matches!(tokens.first(), Some(Token::Side(_))));
    let mut rest = tokens.into_iter();
    let mut next =
        || coordinate(&mut rest, numbers / 2, lettered).ok_or(PlaceError::NotCoordinates);
    let (first, second) = (next()?, next()?);
    let (lat, lng) = match (first.side, second.side) {
        (None, None) => (first, second),
        (Some(one), Some(other)) if one.is_latitude() && !other.is_latitude() => (first, second),
        (Some(one), Some(other)) if !one.is_latitude() && other.is_latitude() => (second, first),
        _ => return Err(PlaceError::NotCoordinates),
    };
    let (lat, lng) = (degrees(&lat), degrees(&lng));
    let (lat, lng) = (
        lat.ok_or(PlaceError::NotCoordinates)?,
        lng.ok_or(PlaceError::NotCoordinates)?,
    );
    LatLng::new(lat, lng).map_err(|_| PlaceError::OutOfRange)
}

/// A coordinate in degrees, or `None` when it is not written the way one is: a sign next to a
/// letter, a sign on minutes, sixty minutes or more, a fraction anywhere but at the end, or a
/// mark that is not the one of its place, as seconds right after degrees.
fn degrees(written: &Written) -> Option<f64> {
    let (last, before) = written.parts.split_last()?;
    let (first, smaller) = written.parts.split_first()?;
    let units = [Unit::Degrees, Unit::Minutes, Unit::Seconds];
    let marked_in_order = written
        .parts
        .iter()
        .zip(units)
        .all(|(number, unit)| number.unit.is_none_or(|mark| mark == unit));
    let well_formed = marked_in_order
        && before.iter().all(|number| number.whole)
        && smaller
            .iter()
            .all(|number| number.negative.is_none() && number.value < MINUTES_PER_DEGREE)
        && (written.side.is_none() || first.negative.is_none())
        && last.value.is_finite();
    if !well_formed {
        return None;
    }
    let scales = [1.0, MINUTES_PER_DEGREE, SECONDS_PER_DEGREE];
    let size: f64 = written
        .parts
        .iter()
        .zip(scales)
        .map(|(number, scale)| number.value / scale)
        .sum();
    let negative =
        first.negative == Some(true) || matches!(written.side, Some(Side::South | Side::West));
    Some(if negative { -size } else { size })
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    fn close(text: &str, lat: f64, lng: f64) {
        let found =
            parse_place(text, None, false).unwrap_or_else(|error| panic!("{text}: {error}"));
        assert!(
            (found.lat() - lat).abs() < 1e-6 && (found.lng() - lng).abs() < 1e-6,
            "{text} read as {found:?}, not {lat}, {lng}"
        );
    }

    #[test]
    fn decimal_degrees_are_read_with_dots_commas_signs_or_letters() {
        for text in [
            "-17.7134, 178.065",
            "-17.7134 178.065",
            "-17.7134,178.065",
            "-17,7134 178,065",
            "-17,7134, 178,065",
            "-17,7134; 178,065",
            "17.7134 S 178.065 E",
            "S 17.7134, E 178.065",
            "s17.7134 e178.065",
            "17.7134°S, 178.065°E",
            "E 178.065 S 17.7134",
            "−17.7134 +178.065",
            "  -17.7134,   178.065  ",
        ] {
            close(text, -17.7134, 178.065);
        }
        close("23,46", 23.0, 46.0);
        close("17,7134,178,065", 17.7134, 178.065);
        close("8.05 S 34.9 L", -8.05, 34.9);
        close("-17.7134\n178.065", -17.7134, 178.065);
        close("-17.7134\u{a0}178.065", -17.7134, 178.065);
        close("北纬39.9042 东经116.4074", 39.9042, 116.4074);
        close("南纬33.8688，东经151.2093", -33.8688, 151.2093);
    }

    #[test]
    fn the_letter_o_is_west_only_when_the_language_of_the_writer_says_so() {
        let west = |text| parse_place(text, None, true);
        assert_eq!(
            west("41.3 N 2.1 O"),
            LatLng::new(41.3, -2.1).map_err(|_| PlaceError::OutOfRange)
        );
        assert_eq!(
            west("8.05 S 34.9 O"),
            LatLng::new(-8.05, -34.9).map_err(|_| PlaceError::OutOfRange)
        );
        // In German and Dutch the same letter is east: two places, so none.
        for text in ["52.52 N 13.405 O", "O 13.405 N 52.52", "52,52 N 13,405 o"] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::Ambiguous),
                "{text}"
            );
        }
    }

    #[test]
    fn a_mark_that_is_not_the_one_of_its_place_is_refused() {
        for text in [
            // Seconds right after degrees: the minutes are missing, not zero by guess.
            "17°48.24\"S 178°54\"E",
            "30' 15'",
            "17'42°S 178'3°E",
            "17°42°S 178°3°E",
            "22/12",
        ] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        for text in [
            "17°60'S 178°3'E",
            "17°42'60\"S 178°3'54\"E",
            "17 42 75 S 178 3 54 E",
        ] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
    }

    #[test]
    fn a_link_names_the_place_and_not_where_the_map_happened_to_be() {
        close(
            "https://www.google.com/maps/place/X/@48.8584,2.2919,17z/data=!3m1!4b1!4m6!3m5!8m2!3d48.8584!4d2.2945",
            48.8584,
            2.2945,
        );
        close(
            "https://maps.apple.com/?daddr=48.1,2.1&ll=48.9,2.9",
            48.1,
            2.1,
        );
        close("https://maps.apple.com/?q=Lookout&ll=48.9,2.9", 48.9, 2.9);
        for text in [
            "https://www.google.com/maps/dir/A/B/@-17.55,178.63,12z",
            "https://www.google.com/maps/search/pizza/@-17.55,178.63,12z",
            "https://maps.apple.com/?daddr=Main+Street+12&ll=48.9,2.9",
            "https://example.com/?q=pizza&center=-17.5,178.6",
        ] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        assert_eq!(
            parse_place(
                "https://www.openstreetmap.org/?q=1,2,3,4#map=15/50/10",
                None,
                false
            ),
            Err(PlaceError::Ambiguous)
        );
        assert_eq!(
            parse_place("https://maps.google.com/?q=95,10", None, false),
            Err(PlaceError::OutOfRange)
        );
    }

    #[test]
    fn a_shared_place_with_a_long_name_is_read_back() {
        let name = "n".repeat(80);
        let link = "https://www.openstreetmap.org/?mlat=-17.71340&mlon=178.06500#map=16/-17.71340/178.06500";
        close(
            &format!("{name}\n-17.71340, 178.06500\n{link}"),
            -17.7134,
            178.065,
        );
        assert_eq!(
            parse_place(&"1".repeat(513), None, false),
            Err(PlaceError::TooLong)
        );
    }

    #[test]
    fn a_plus_code_with_the_name_of_a_town_is_read_when_it_is_whole() {
        let whole = parse_place("8FVC9G8F+6X", None, false);
        assert!(whole.is_ok());
        assert_eq!(
            parse_place("8FVC9G8F+6X Zürich, Schweiz", None, false),
            whole
        );
        // The town is where a short code is near. Where the reader is says nothing about it.
        let reader = LatLng::new(-17.7, 178.0).ok();
        assert_eq!(
            parse_place("9G8F+6X Zürich", reader, false),
            Err(PlaceError::NeedsPlaceNearby)
        );
    }

    #[test]
    fn minutes_and_seconds_are_read_with_or_without_their_marks() {
        let (lat, lng) = (
            -(17.0 + 42.0 / 60.0 + 48.24 / 3600.0),
            178.0 + 3.0 / 60.0 + 54.0 / 3600.0,
        );
        for text in [
            "17°42'48.24\"S 178°3'54\"E",
            "17° 42′ 48.24″ S, 178° 3′ 54″ E",
            "S 17 42 48.24 E 178 3 54",
            "-17 42 48.24 178 3 54",
            "17度42分48.24秒 S 178度3分54秒 E",
        ] {
            close(text, lat, lng);
        }
        close("17°42.804'S 178°3.9'E", -(17.0 + 42.804 / 60.0), 178.065);
        close("-0°30' 0°30'", -0.5, 0.5);
    }

    #[test]
    fn a_request_for_guidance_from_another_app_names_its_place() {
        let tower = LatLng::new(48.85837, 2.29448).unwrap();
        for text in [
            "google.navigation:q=48.85837,2.29448",
            "google.navigation:q=48.85837,2.29448&mode=d",
            "google.navigation:q=48.85837%2C2.29448%28Tower%29",
            "google.navigation:q=48%2E85837%2c2%2e29448%28Tower%29",
            "google.navigation:q=48.85837%2C2.29448%20%28Tour%20Eiffel%20%C3%A0%20Paris%29",
            "google.navigation:q=48.85837,2.29448(Tower)",
            "GOOGLE.NAVIGATION:q=48.85837%2C2.29448(Tower)",
            "google.navigation:mode=w&q=48.85837,+2.29448",
        ] {
            assert_eq!(parse_place(text, None, false), Ok(tower), "{text}");
        }
        // An address in words would need a search, which there is none of here.
        for text in [
            "google.navigation:q=Champ+de+Mars,+Paris",
            // A percent sign with no byte after it, and bytes that are no text, name no place.
            "google.navigation:q=48.85837%2C2.29448%",
            "google.navigation:q=48.85837%ZZ2.29448",
            "google.navigation:q=%FF%FE48.85837,2.29448",
            "google.navigation:",
            "google.navigation:mode=d",
        ] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        assert_eq!(
            parse_place("google.navigation:q=98.0,2.0", None, false),
            Err(PlaceError::OutOfRange)
        );
    }

    #[test]
    fn a_message_with_links_to_two_places_names_neither() {
        let one = "https://maps.google.com/?q=1,2";
        let other = "https://maps.google.com/?q=3,4";
        assert_eq!(
            parse_place(&format!("{one} {other}"), None, false),
            Err(PlaceError::Ambiguous)
        );
        // The same place twice is one place, and a link to some other page names none.
        let place = LatLng::new(1.0, 2.0).unwrap();
        assert_eq!(
            parse_place(&format!("{one}\n{one}"), None, false),
            Ok(place)
        );
        assert_eq!(
            parse_place(
                &format!("See https://example.org/about then {one}"),
                None,
                false
            ),
            Ok(place)
        );
        // A link that names a place badly is not passed over for the next one.
        assert_eq!(
            parse_place(
                &format!("{one} https://maps.google.com/?q=98,2"),
                None,
                false
            ),
            Err(PlaceError::OutOfRange)
        );
        assert_eq!(
            parse_place("https://example.org/a https://example.org/b", None, false),
            Err(PlaceError::NotCoordinates)
        );
    }

    #[test]
    fn commas_that_can_be_read_two_ways_each_are_tried_every_way() {
        // Degrees, minutes and seconds, or degrees and decimal minutes: two places.
        assert_eq!(
            parse_place("1,2,3,4,5,6", None, false),
            Err(PlaceError::Ambiguous)
        );
        assert_eq!(
            parse_place("1 2,3 4 5,6", None, false),
            Err(PlaceError::Ambiguous)
        );
        // With marks there is one reading left.
        assert_eq!(
            parse_place("1°2,3' 4°5,6'", None, false),
            parse_place("1°2.3' 4°5.6'", None, false)
        );
        // More commas than any pair of coordinates has is not one, whatever the reading.
        assert_eq!(
            parse_place("1,2,3,4,5,6,7,8,9", None, false),
            Err(PlaceError::NotCoordinates)
        );
        let many = vec!["1"; 200].join(",");
        assert_eq!(
            parse_place(&many, None, false),
            Err(PlaceError::NotCoordinates)
        );
    }

    #[test]
    fn the_name_an_address_gives_its_place_is_kept() {
        let name = |text: &str| place_name(text);
        assert_eq!(
            name("geo:0,0?q=-17.7134,178.065(Lookout)").as_deref(),
            Some("Lookout")
        );
        assert_eq!(
            name("GEO:1,2?z=9&q=1,2(Caf%C3%A9+do+Porto%20(centro))&a=b").as_deref(),
            Some("Café do Porto (centro)")
        );
        assert_eq!(
            name("google.navigation:q=1,2(Harbour").as_deref(),
            Some("Harbour")
        );
        for none in [
            "",
            "geo:1,2",
            "geo:1,2(Lookout)",
            "geo:0,0?q=1,2()",
            "geo:0,0?q=1,2( )",
            "geo:48,2?q=Museum+(North)",
            "1,2 (Lookout)",
            "https://example.org/?q=1,2(Lookout)",
        ] {
            assert_eq!(name(none), None, "{none}");
        }
        assert_eq!(
            name(&format!("geo:0,0?q=1,2({})", "a".repeat(MAX_CHARS))),
            None
        );
    }

    #[test]
    fn a_geo_address_is_read_with_its_extras_left_out() {
        close("geo:-17.7134,178.065", -17.7134, 178.065);
        close("GEO:-17.7134,178.065,120;u=35", -17.7134, 178.065);
        close("geo:-17.7134,178.065?z=14", -17.7134, 178.065);
        close("geo:0,0?q=-17.7134,178.065(Lookout)", -17.7134, 178.065);
        close("geo:0,0?q=-17.7134%2C178.065", -17.7134, 178.065);
        close("geo:0,0", 0.0, 0.0);
        // A name to look up is not a place this can read.
        assert_eq!(
            parse_place("geo:0,0?q=Main+Street+12", None, false),
            Err(PlaceError::NotCoordinates)
        );
        assert_eq!(
            parse_place("geo:north,178", None, false),
            Err(PlaceError::NotCoordinates)
        );
        assert_eq!(
            parse_place("geo:95,178", None, false),
            Err(PlaceError::OutOfRange)
        );
    }

    #[test]
    fn a_link_from_a_map_site_is_read_when_the_place_is_written_in_it() {
        for text in [
            "https://maps.google.com/?q=-17.7134,178.065",
            "https://maps.google.com/?q=-17.7134%2C178.065&z=15",
            "https://www.google.com/maps/@-17.7134,178.065,15z",
            "https://www.google.com/maps/dir/?api=1&destination=-17.7134,178.065",
            "https://www.openstreetmap.org/?mlat=-17.7134&mlon=178.065#map=15/-17.5/178.2",
            "https://www.openstreetmap.org/#map=15/-17.7134/178.065",
            "http://maps.apple.com/?ll=-17.7134,178.065",
            "Lookout\nhttps://maps.google.com/?q=-17.7134,178.065 see you there",
        ] {
            close(text, -17.7134, 178.065);
        }
        for text in [
            "https://maps.app.goo.gl/AbCdEf123",
            "https://example.com/?q=pizza",
            "https://example.com/23.5,46.1",
            "https://www.openstreetmap.org/#map=15/north/178",
            "https://",
        ] {
            assert_eq!(
                parse_place(text, None, false),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        assert_eq!(
            parse_place(
                "https://www.openstreetmap.org/?mlat=95&mlon=178",
                None,
                false
            ),
            Err(PlaceError::OutOfRange)
        );
    }

    #[test]
    fn a_plus_code_is_read_and_a_short_one_needs_a_place_nearby() {
        close("8FVC9G8F+6X", 47.365_562_5, 8.524_937_5);
        let near = LatLng::new(47.4, 8.6).unwrap();
        let found = parse_place("9G8F+6X", Some(near), false).unwrap();
        assert!((found.lat() - 47.365_562_5).abs() < 1e-9, "{found:?}");
        assert_eq!(
            parse_place("9G8F+6X", None, false),
            Err(PlaceError::NeedsPlaceNearby)
        );
    }

    #[test]
    fn what_is_not_coordinates_is_refused_and_never_guessed() {
        let refused = [
            ("", PlaceError::Empty),
            ("   ", PlaceError::Empty),
            ("Main Street 23, 45", PlaceError::NotCoordinates),
            ("23.5", PlaceError::NotCoordinates),
            ("23.5 46.1 12.0", PlaceError::NotCoordinates),
            ("1.2.3, 4", PlaceError::NotCoordinates),
            ("23., 46", PlaceError::NotCoordinates),
            (".5, 46", PlaceError::NotCoordinates),
            ("- 23, 46", PlaceError::NotCoordinates),
            ("N 23 N 46", PlaceError::NotCoordinates),
            ("N 23 46", PlaceError::NotCoordinates),
            ("23 N E 46", PlaceError::NotCoordinates),
            ("-23 S 46 W", PlaceError::NotCoordinates),
            ("23 61 S 46 10 W", PlaceError::NotCoordinates),
            ("23.5 30 S 46 10 W", PlaceError::NotCoordinates),
            ("23 -30 46 10", PlaceError::NotCoordinates),
            ("1e3, 4", PlaceError::NotCoordinates),
            ("NaN, 4", PlaceError::NotCoordinates),
            ("91, 10", PlaceError::OutOfRange),
            ("10, 181", PlaceError::OutOfRange),
            ("178.065, -17.7134", PlaceError::OutOfRange),
            ("90 0 1 N 10 0 0 E", PlaceError::OutOfRange),
            // Degrees and minutes of two coordinates, or two decimal ones: nobody can tell.
            ("1,2,3,4", PlaceError::Ambiguous),
        ];
        for (text, why) in refused {
            assert_eq!(parse_place(text, None, false), Err(why), "{text:?}");
        }
        assert_eq!(
            parse_place(&"1".repeat(MAX_CHARS + 1), None, false),
            Err(PlaceError::TooLong)
        );
    }

    #[test]
    fn no_text_makes_it_panic() {
        // Every pair of the characters that matter, in every order, with and without digits.
        let pieces = [
            "1", "9", ".", ",", "-", "+", " ", "N", "W", "°", "'", "\"", "geo:", "?q=", "0", "X",
            "é", "度", "https://", "/@", "#map=", "&mlat=", "/",
        ];
        for a in pieces {
            for b in pieces {
                for c in pieces {
                    let _ = parse_place(&format!("{a}{b}{c}"), None, false);
                    for west_o in [false, true] {
                        let _ = parse_place(
                            &format!("{a}1{b}2{c}3"),
                            LatLng::new(1.0, 1.0).ok(),
                            west_o,
                        );
                    }
                }
            }
        }
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_text(text in ".{0,64}", west_o in any::<bool>()) {
            let _ = parse_place(&text, None, west_o);
            let _ = parse_place(&text, LatLng::new(48.85, 2.29).ok(), west_o);
        }

        #[test]
        fn never_panics_on_what_looks_like_a_place(text in "[-+0-9.,;:°'\" NSEWO/@?=&a-z%]{0,48}") {
            let _ = parse_place(&text, LatLng::new(-17.7, 178.0).ok(), false);
        }

        #[test]
        fn what_is_found_is_a_place_on_earth(text in "[-+0-9., NSEW°]{0,32}") {
            if let Ok(place) = parse_place(&text, None, false) {
                prop_assert!((-90.0..=90.0).contains(&place.lat()));
                prop_assert!((-180.0..=180.0).contains(&place.lng()));
            }
        }
    }
}
