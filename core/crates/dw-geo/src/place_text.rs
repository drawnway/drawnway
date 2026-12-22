//! A place typed or pasted as text: coordinates in the ways people write them.
//!
//! This is for places with no street address. Nothing is looked up: the text either says
//! where the place is, or it is refused. A text that can be read in two ways is refused too.

use thiserror::Error;

use crate::LatLng;
use crate::plus_code;

/// Longer texts are not read. A pair of coordinates written out in full is well under this.
const MAX_CHARS: usize = 128;
const GEO_SCHEME: &str = "geo:";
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
/// # Errors
/// A [`PlaceError`] that says why the text is not one place.
pub fn parse_place(text: &str, near: Option<LatLng>) -> Result<LatLng, PlaceError> {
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
    if let Some(at) = text.find("https://").or_else(|| text.find("http://")) {
        let link = text.get(at..).unwrap_or_default();
        return linked(link.split_whitespace().next().unwrap_or_default());
    }
    if plus_code::looks_like(text) {
        return plus_code::decode(text, near);
    }
    written(text)
}

/// The names map sites give the place in the query of a link.
const PLACE_KEYS: [&str; 6] = ["q", "query", "ll", "destination", "daddr", "center"];

/// A link shared by a map app or site, when the place is written in it. Nothing is fetched,
/// so a shortened link, which only its site can open, is refused.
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
    let named = PLACE_KEYS
        .iter()
        .filter_map(|key| value(key))
        .find_map(|value| written(&unescaped(value)).ok());
    // OpenStreetMap: a marker in the query, or the middle of the map after `#map=zoom/`.
    let marker = value("mlat").zip(value("mlon"));
    let middle = fragment.strip_prefix("map=").and_then(|map| {
        let mut parts = map.split('/').skip(1);
        parts.next().zip(parts.next())
    });
    // Google Maps: `/@lat,lng,zoom` in the path.
    let at = path.split_once("/@").and_then(|(_, at)| {
        let mut parts = at.split(['/', ',']);
        parts.next().zip(parts.next())
    });
    let plain = marker.or(middle).or(at).map(|(lat, lng)| {
        let degrees = |text: &str| text.parse::<f64>().map_err(|_| PlaceError::NotCoordinates);
        LatLng::new(degrees(lat)?, degrees(lng)?).map_err(|_| PlaceError::OutOfRange)
    });
    named.map_or_else(|| plain.unwrap_or(Err(PlaceError::NotCoordinates)), Ok)
}

/// A value from a link with its comma and its spaces written out.
fn unescaped(value: &str) -> String {
    value
        .replace("%2C", ",")
        .replace("%2c", ",")
        .replace("%20", " ")
        .replace('+', " ")
}

/// `geo:lat,lng`, with an optional height, parameters and query. Map apps also write
/// `geo:0,0?q=lat,lng(name)` for a place they want shown with a name.
fn geo_address(rest: &str) -> Result<LatLng, PlaceError> {
    let (path, query) = rest.split_once('?').unwrap_or((rest, ""));
    let mut numbers = path.split(';').next().unwrap_or_default().split(',');
    let mut next = || {
        numbers
            .next()
            .and_then(|number| number.trim().parse::<f64>().ok())
            .ok_or(PlaceError::NotCoordinates)
    };
    let (lat, lng) = (next()?, next()?);
    // Exactly zero and zero, as such an address is written. Not a place close to it.
    let nowhere = [lat, lng]
        .iter()
        .all(|degrees| degrees.abs() < f64::MIN_POSITIVE);
    let asked = query
        .split('&')
        .find_map(|pair| pair.strip_prefix("q="))
        .map(|value| value.split('(').next().unwrap_or_default());
    match asked {
        Some(value) if nowhere && !value.is_empty() => written(&unescaped(value)),
        _ => LatLng::new(lat, lng).map_err(|_| PlaceError::OutOfRange),
    }
}

/// How the commas that stand between two digits are read.
#[derive(Clone, Copy)]
enum Commas {
    /// Each one parts two numbers: `23,46`.
    Part,
    /// Each one is a decimal mark: `23,5 46,7`.
    Decimal,
    /// Of three, the middle one parts the numbers: `23,5,46,7`.
    DecimalAroundOne,
}

/// Coordinates written out. A comma between digits can be a decimal mark or part two numbers,
/// so each reading is tried, and the text is a place only when exactly one of them is.
fn written(text: &str) -> Result<LatLng, PlaceError> {
    let chars: Vec<char> = text.chars().collect();
    let tight = tight_commas(&chars);
    let readings: &[Commas] = match tight.len() {
        0 => &[Commas::Part],
        3 => &[Commas::Part, Commas::Decimal, Commas::DecimalAroundOne],
        _ => &[Commas::Part, Commas::Decimal],
    };
    let mut found: Option<LatLng> = None;
    let mut out_of_range = false;
    for &reading in readings {
        match read(&with_commas(&chars, &tight, reading)) {
            Ok(place) if found.is_some_and(|other| other != place) => {
                return Err(PlaceError::Ambiguous);
            }
            Ok(place) => found = Some(place),
            Err(PlaceError::OutOfRange) => out_of_range = true,
            Err(_) => {}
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

/// The text with each comma between digits written as what a reading takes it for.
fn with_commas(chars: &[char], tight: &[usize], reading: Commas) -> Vec<char> {
    let mut chars = chars.to_vec();
    for (nth, &at) in tight.iter().enumerate() {
        let decimal = match reading {
            Commas::Part => false,
            Commas::Decimal => true,
            Commas::DecimalAroundOne => nth != 1,
        };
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
    /// The letters of the four languages the app speaks, and the usual ones of their neighbours.
    const fn of(letter: char) -> Option<Self> {
        match letter {
            'N' | 'n' | '北' => Some(Self::North),
            'S' | 's' | '南' => Some(Self::South),
            'E' | 'e' | 'L' | 'l' | '东' | '東' => Some(Self::East),
            'W' | 'w' | 'O' | 'o' | '西' => Some(Self::West),
            _ => None,
        }
    }

    const fn is_latitude(self) -> bool {
        matches!(self, Self::North | Self::South)
    }
}

#[derive(Clone, Copy)]
struct Number {
    value: f64,
    /// Whether it was written with a sign, and which.
    negative: Option<bool>,
    whole: bool,
}

#[derive(Clone, Copy)]
enum Token {
    Number(Number),
    Side(Side),
}

/// Marks of degrees, minutes and seconds, and what parts one number from the next. They add
/// nothing the order of the numbers does not say.
const fn is_filler(c: char) -> bool {
    matches!(
        c,
        ' ' | '\t'
            | ','
            | '，'
            | ';'
            | '/'
            | '°'
            | 'º'
            | '˚'
            | '\''
            | '′'
            | '’'
            | '"'
            | '″'
            | '”'
            | '度'
            | '分'
            | '秒'
            | '纬'
            | '緯'
            | '经'
            | '經'
    )
}

const fn is_sign(c: char) -> bool {
    matches!(c, '-' | '+' | '−')
}

fn tokens(chars: &[char]) -> Result<Vec<Token>, PlaceError> {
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
        found.push(Token::Number(Number {
            value: value.ok_or(PlaceError::NotCoordinates)?,
            negative,
            whole,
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

fn read(chars: &[char]) -> Result<LatLng, PlaceError> {
    let tokens = tokens(chars)?;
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
/// letter, a sign on minutes, sixty minutes or more, or a fraction anywhere but at the end.
fn degrees(written: &Written) -> Option<f64> {
    let (last, before) = written.parts.split_last()?;
    let (first, smaller) = written.parts.split_first()?;
    let well_formed = before.iter().all(|number| number.whole)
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
    use super::*;

    fn close(text: &str, lat: f64, lng: f64) {
        let found = parse_place(text, None).unwrap_or_else(|error| panic!("{text}: {error}"));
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
        close("41.3 N 2.1 O", 41.3, -2.1);
        close("8.05 S 34.9 O", -8.05, -34.9);
        close("8.05 S 34.9 L", -8.05, 34.9);
        close("北纬39.9042 东经116.4074", 39.9042, 116.4074);
        close("南纬33.8688，东经151.2093", -33.8688, 151.2093);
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
    fn a_geo_address_is_read_with_its_extras_left_out() {
        close("geo:-17.7134,178.065", -17.7134, 178.065);
        close("GEO:-17.7134,178.065,120;u=35", -17.7134, 178.065);
        close("geo:-17.7134,178.065?z=14", -17.7134, 178.065);
        close("geo:0,0?q=-17.7134,178.065(Lookout)", -17.7134, 178.065);
        close("geo:0,0?q=-17.7134%2C178.065", -17.7134, 178.065);
        close("geo:0,0", 0.0, 0.0);
        // A name to look up is not a place this can read.
        assert_eq!(
            parse_place("geo:0,0?q=Main+Street+12", None),
            Err(PlaceError::NotCoordinates)
        );
        assert_eq!(
            parse_place("geo:north,178", None),
            Err(PlaceError::NotCoordinates)
        );
        assert_eq!(parse_place("geo:95,178", None), Err(PlaceError::OutOfRange));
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
                parse_place(text, None),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        assert_eq!(
            parse_place("https://www.openstreetmap.org/?mlat=95&mlon=178", None),
            Err(PlaceError::OutOfRange)
        );
    }

    #[test]
    fn a_plus_code_is_read_and_a_short_one_needs_a_place_nearby() {
        close("8FVC9G8F+6X", 47.365_562_5, 8.524_937_5);
        let near = LatLng::new(47.4, 8.6).unwrap();
        let found = parse_place("9G8F+6X", Some(near)).unwrap();
        assert!((found.lat() - 47.365_562_5).abs() < 1e-9, "{found:?}");
        assert_eq!(
            parse_place("9G8F+6X", None),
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
            assert_eq!(parse_place(text, None), Err(why), "{text:?}");
        }
        assert_eq!(
            parse_place(&"1".repeat(MAX_CHARS + 1), None),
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
                    let _ = parse_place(&format!("{a}{b}{c}"), None);
                    let _ = parse_place(&format!("{a}1{b}2{c}3"), LatLng::new(1.0, 1.0).ok());
                }
            }
        }
    }
}
