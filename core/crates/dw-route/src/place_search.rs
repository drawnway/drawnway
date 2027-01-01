//! Puts what a place search found in the order a driver wants it: what the text names first,
//! and of those the nearest.

use std::collections::{BTreeMap, HashSet};

use dw_geo::{LatLng, Meters};
use serde_json::Value;

use crate::error::RouteError;
use crate::house_number::{is_house, typed_address};
use crate::provider::{FoundPlace, MAX_PLACES, found_place, places_in};

/// Two parts of one street or park this near to each other are the same to a driver.
const SAME_PLACE_M: f64 = 5_000.0;
/// A station is drawn with a point for each platform and entrance, all with its name.
const SAME_STATION_M: f64 = 500.0;
/// Two answers give one place at the very same spot.
const SAME_SPOT_M: f64 = 1.0;
/// Shorter words, as "de", say nothing about how a name is spelled.
const LEAST_SPELLED: usize = 4;
/// Shorter words of an address are short forms and joining words, as "dr", "sp" and "de".
const LEAST_ADDRESSED: usize = 3;
/// A word this long is still known with one letter wrong.
const LEAST_FORGIVEN: usize = 5;
/// A word on the map is itself a slip when another one letter away is used this much more.
const MORE_USED: u32 = 20;

/// A place whose name begins with another word counts as this much further away.
const BEGINS_OTHERWISE_M: f64 = 5_000.0;
/// So does one for each word typed that only says where it is, as the city in "hospital campinas".
const UNNAMED_M: f64 = 5_000.0;

/// Surnames written with an s in Portuguese and a z in Spanish. Listed, as most words that end
/// like them are plurals.
const TWO_SPELLINGS: [&str; 16] = [
    "alvares",
    "chaves",
    "fernandes",
    "gimenes",
    "gomes",
    "gonzales",
    "hernandes",
    "lopes",
    "marques",
    "martines",
    "mendes",
    "nunes",
    "peres",
    "ramires",
    "rodrigues",
    "sanches",
];

/// As long as the postcodes of most countries, and longer than the numbers of houses.
const POSTCODE_DIGITS: usize = 5;

/// Short words second in an address that are not the name of the street.
const SHORT_FORMS: [&str; 18] = [
    "al", "da", "de", "di", "do", "dr", "du", "el", "fr", "la", "le", "mr", "pe", "sn", "sr", "st",
    "sa", "ma",
];

/// The days of a month in Portuguese and Spanish, the languages that name streets after dates, as
/// [`words`] leaves them.
const DAYS: [&[&str]; 30] = [
    &["primeiro", "primero", "um", "uno"],
    &["dois", "dos"],
    &["tres"],
    &["quatro", "cuatro"],
    &["cinco"],
    &["seis"],
    &["sete", "siete"],
    &["oito", "ocho"],
    &["nove", "nueve"],
    &["des", "dies"],
    &["onse", "once"],
    &["dose", "doce"],
    &["trese", "trece"],
    &["quatorse", "catorse", "catorce"],
    &["quinse", "quince"],
    &["desesseis", "dieciseis"],
    &["desessete", "diecisiete"],
    &["desoito", "dieciocho"],
    &["desenove", "diecinueve"],
    &["vinte", "veinte"],
    &["veintiuno"],
    &["veintidos"],
    &["veintitres"],
    &["veinticuatro"],
    &["veinticinco"],
    &["veintiseis"],
    &["veintisiete"],
    &["veintiocho"],
    &["veintinueve"],
    &["trinta", "treinta"],
];

/// A place found, with what decides where in the list it goes.
struct Candidate {
    place: FoundPlace,
    city: Option<String>,
    /// A town the text is the name of. Who types "Campinas" does not mean the street called so nearby.
    is_named_town: bool,
    /// A stop, or the shelter of one. Two that look the same on the screen are one.
    is_by_a_stop: bool,
    /// What it is, when it is of a kind drawn in several parts, each with the name of the whole.
    part_of: Option<String>,
    kind: Kind,
    /// How many of the words typed are neither in its name nor in where it is.
    missed: usize,
    /// How many are not in its name.
    unnamed: usize,
    away: Option<Meters>,
    /// Its name begins with another word than the text: the lake of the park and not the park.
    begins_otherwise: bool,
}

/// What a place is, as far as the order and the numbers of houses go.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Kind {
    /// Where a bus or a taxi waits, which carries the name of what is beside it.
    Stop,
    /// A street that has the words typed.
    Street,
    Other,
}

impl Candidate {
    /// How far it counts as, when places are put in order.
    fn reach(&self) -> f64 {
        let further = if self.begins_otherwise {
            BEGINS_OTHERWISE_M
        } else {
            0.0
        };
        // The count is that of the words typed, far below what a float holds exactly.
        #[expect(clippy::cast_precision_loss, reason = "a handful of words")]
        let elsewhere = self.unnamed as f64 * UNNAMED_M;
        self.away
            .map_or(0.0, |away| away.get() + further + elsewhere)
    }
}

/// A place found, as it is shown in the list.
#[derive(Debug, Clone, PartialEq)]
pub struct RankedPlace {
    pub place: FoundPlace,
    pub away: Option<Meters>,
    /// It is a street that has every word typed, but for the house number.
    pub is_street: bool,
}

/// The places a search found, in the order a driver wants them.
#[derive(Debug, Clone, PartialEq)]
pub struct Ranking {
    pub places: Vec<RankedPlace>,
    /// Whether any of them has every word typed. When not, one of the words may be a slip, or
    /// the map does not have the house of that number.
    pub all_said: bool,
}

/// The places in the `answers` of a Photon search for `text`, at most a short list, each with how
/// far it is from `around`. Those with every word typed come first, and of these the nearest.
/// With no place to measure from they stay in the order of the service.
///
/// # Errors
/// As [`found_places`](crate::found_places).
pub fn ranked_places<T: AsRef<[u8]>>(
    answers: &[T],
    text: &str,
    around: Option<LatLng>,
) -> Result<Ranking, RouteError> {
    let wanted = Wanted::of(text);
    let mut found = Vec::new();
    for answer in answers {
        let features = places_in(answer.as_ref())?;
        found.extend(
            features
                .iter()
                .filter_map(|feature| candidate(feature, &wanted, around)),
        );
    }
    // Stable, so two that are equal in everything stay as the service ranked them.
    found.sort_by(|a, b| {
        let order = |it: &Candidate| (it.missed, !it.is_named_town, it.kind == Kind::Stop);
        order(a)
            .cmp(&order(b))
            .then(a.reach().total_cmp(&b.reach()))
            .then(a.unnamed.cmp(&b.unnamed))
    });
    // The same number on another street is no answer once the address itself is there.
    if wanted.address.number.is_some() && found.first().is_some_and(|it| it.missed == 0) {
        found.retain(|it| it.missed == 0);
    }
    let mut kept: Vec<Candidate> = Vec::new();
    for next in found {
        if kept.len() == MAX_PLACES {
            break;
        }
        if !kept.iter().any(|before| same_place(before, &next)) {
            kept.push(next);
        }
    }
    Ok(Ranking {
        // As it is sorted, the first has the fewest words missing.
        all_said: kept.first().is_some_and(|it| it.missed == 0),
        places: kept
            .into_iter()
            .map(|it| RankedPlace {
                place: it.place,
                away: it.away,
                is_street: it.kind == Kind::Street,
            })
            .collect(),
    })
}

/// The text with the last letter of its names written the other way, as Luis and Luiz or Perez
/// and Peres. The service finds only the spelling it is given. `None` when no word has another.
#[must_use]
pub fn other_spelling(text: &str) -> Option<String> {
    let mut changed = false;
    let spelled: Vec<String> = text
        .split_whitespace()
        .map(|word| {
            let other = respelled(word);
            changed |= other.is_some();
            other.unwrap_or_else(|| word.to_owned())
        })
        .collect();
    changed.then(|| spelled.join(" "))
}

fn respelled(word: &str) -> Option<String> {
    if word.chars().count() < LEAST_SPELLED {
        return None;
    }
    let plain = folded(word, false);
    let other = if ["iz", "ez", "oz"].iter().any(|end| plain.ends_with(end)) {
        's'
    } else if plain.ends_with("is") || TWO_SPELLINGS.contains(&plain.as_str()) {
        'z'
    } else {
        return None;
    };
    let mut letters = word.chars();
    letters.next_back();
    Some(letters.chain([other]).collect())
}

/// What was typed.
struct Wanted {
    words: Vec<String>,
    address: Address,
}

/// The same text as an address, to compare with those of the map.
struct Address {
    street: Vec<String>,
    /// As typed, with its letter.
    number: Option<String>,
}

impl Wanted {
    fn of(text: &str) -> Self {
        let typed = typed_address(text);
        let street = typed.as_ref().map_or(text, |it| it.street.as_str());
        Self {
            words: words(text),
            address: Address {
                street: address_words(street),
                number: typed.map(|it| it.number),
            },
        }
    }
}

/// The words of an address that a street has to have. The map writes "Doutor" for "Dr", so short
/// forms are left out, and a postcode is of no street. "Rua A" and "Rua 3" have no more of a name.
fn address_words(street: &str) -> Vec<String> {
    let is_postcode = |it: &str| {
        it.bytes().filter(u8::is_ascii_digit).count() >= POSTCODE_DIGITS
            && it.bytes().all(|sign| sign.is_ascii_digit() || sign == b'-')
    };
    let named: Vec<&str> = street
        .split([' ', ','])
        .filter(|word| !is_postcode(word))
        .collect();
    words(&named.join(" "))
        .into_iter()
        .enumerate()
        .filter(|(at, word)| {
            let is_name = *at == 1 && !SHORT_FORMS.contains(&word.as_str());
            !is_short(word) || is_name || word.bytes().all(|digit| digit.is_ascii_digit())
        })
        .map(|(_, word)| word)
        .collect()
}

fn is_short(word: &str) -> bool {
    word.is_ascii() && word.len() < LEAST_ADDRESSED
}

impl Address {
    /// How many words of the street are not said by the name and the street of the place, nor by
    /// the quarter, city or country it is in. One of those counts only when all of it was typed:
    /// "Avenida Paulista" does not mean another avenue in the quarter "Planalto Paulista".
    fn missed(&self, name: &[String], areas: &[Vec<String>]) -> usize {
        // "Rua A" is not the beginning of "Rua Augusta".
        let says = |word: &str, typed: &str| {
            if is_short(typed) {
                word == typed
            } else {
                says(word, typed)
            }
        };
        let typed = |area: &&Vec<String>| {
            area.iter()
                .all(|word| self.street.iter().any(|it| says(word, it)))
        };
        let whole: Vec<_> = areas.iter().filter(typed).collect();
        let said = |typed: &&String| {
            name.iter()
                .chain(whole.iter().copied().flatten())
                .any(|word| says(word, typed))
        };
        self.street.iter().filter(|word| !said(word)).count()
    }
}

/// Whether a number is in the name of a place, or is the one of its house.
fn has_number(name: &[String], house: &str, number: &str) -> bool {
    name.iter()
        .map(String::as_str)
        .chain([house])
        .any(|word| is_house(word, number))
}

fn candidate(feature: &Value, wanted: &Wanted, around: Option<LatLng>) -> Option<Candidate> {
    let Wanted {
        words: wanted,
        address,
    } = wanted;
    let place = found_place(feature)?;
    let of = |key: &str| feature.get("properties")?.get(key)?.as_str();
    let (kind, value) = (
        of("osm_key").unwrap_or_default(),
        of("osm_value").unwrap_or_default(),
    );
    let is_stop = matches!(value, "bus_stop" | "platform" | "taxi");
    let name = name_words(&place.name);
    let detail = words(&place.detail);
    let has = |all: &[String], word: &str| all.iter().any(|it| says(it, word));
    let unnamed = wanted.iter().filter(|word| !has(&name, word)).count();
    let mut missed = wanted
        .iter()
        .filter(|word| !has(&name, word) && !has(&detail, word))
        .count();
    let areas: Vec<_> = ["district", "city", "county", "state", "country"]
        .iter()
        .filter_map(|key| of(key).map(words))
        .collect();
    let mut title = name.clone();
    title.extend(of("street").map(name_words).unwrap_or_default());
    let astray = address.missed(&title, &areas);
    let is_street =
        kind == "highway" && astray == 0 && address.street.iter().any(|word| has(&title, word));
    if let Some(number) = &address.number {
        // In "Rua 25 de Março, 25" the name of the street says nothing about the house.
        let is_twice = address.street.iter().any(|word| is_house(word, number));
        if let Some(house) = of("housenumber") {
            let names = if is_twice { &[] } else { title.as_slice() };
            missed = astray + usize::from(!has_number(names, house, number));
        } else if is_twice {
            missed = missed.max(1);
        }
    }
    let is_town = matches!(value, "city" | "town" | "village" | "municipality");
    let begins_otherwise =
        !matches!((name.first(), wanted.first()), (Some(name), Some(typed)) if begins(name, typed));
    Some(Candidate {
        begins_otherwise,
        kind: if is_stop {
            Kind::Stop
        } else if is_street {
            Kind::Street
        } else {
            Kind::Other
        },
        is_named_town: kind == "place" && is_town && words(&place.name) == *wanted,
        is_by_a_stop: is_stop || value == "shelter",
        part_of: ((!is_stop || kind == "railway")
            && matches!(
                kind,
                "highway" | "leisure" | "landuse" | "natural" | "waterway" | "place" | "railway"
            ))
        .then(|| kind.to_owned())
        .or_else(|| (value == "train_station").then(|| "railway".to_owned())),
        city: of("city").map(str::to_owned),
        away: around.map(|around| around.distance_to(place.position)),
        place,
        missed,
        unnamed,
    })
}

/// Whether a word of a name is the one typed, or begins with it, as "Avenida" with "av". Names
/// written with no spaces between the words have it anywhere. A long word may have a slip.
fn says(word: &str, typed: &str) -> bool {
    begins(word, typed) || (!typed.is_ascii() && word.contains(typed))
}

/// Whether a word begins with the one typed, slip or not.
fn begins(word: &str, typed: &str) -> bool {
    word.starts_with(typed) || (typed.chars().count() >= LEAST_FORGIVEN && one_slip(word, typed))
}

/// Whether one letter wrong, missing, too many or changed with the next makes `a` into `b`.
fn one_slip(a: &str, b: &str) -> bool {
    let (left, right): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
    let same = left
        .iter()
        .zip(&right)
        .take_while(|(one, other)| one == other)
        .count();
    match (
        left.get(same..).unwrap_or(&[]),
        right.get(same..).unwrap_or(&[]),
    ) {
        ([], rest) | (rest, []) => rest.len() <= 1,
        (left @ [first, left_rest @ ..], right @ [second, right_rest @ ..]) => {
            let turned = matches!(
                (left_rest, right_rest),
                ([next, left_end @ ..], [after, right_end @ ..])
                    if first == after && second == next && left_end == right_end
            );
            turned || left_rest == right_rest || left_rest == right || left == right_rest
        }
    }
}

/// The word of `known`, each with how many places have it, that `typed` was meant to be: one
/// slip away, and far more used than the word as typed. `None` when it stands as it is.
#[must_use]
pub fn meant_word(typed: &str, uses: u32, known: &[(String, u32)]) -> Option<String> {
    if typed.chars().count() < LEAST_FORGIVEN {
        return None;
    }
    // A word is in the list once for each region that has it.
    let mut together: BTreeMap<&str, u32> = BTreeMap::new();
    for (word, many) in known {
        let sum = together.entry(word).or_default();
        *sum = sum.saturating_add(*many);
    }
    together
        .into_iter()
        .filter(|&(word, many)| {
            many > uses.saturating_mul(MORE_USED) && word != typed && one_slip(word, typed)
        })
        .max_by_key(|&(_, many)| many)
        .map(|(word, _)| word.to_owned())
}

/// Two parts of one street, park or station, or one place that both answers have.
fn same_place(a: &Candidate, b: &Candidate) -> bool {
    let apart = a.place.position.distance_to(b.place.position).get();
    let near = match &a.part_of {
        // The stops of a street, one on each side: nothing on the screen tells them apart.
        _ if a.is_by_a_stop && b.is_by_a_stop && a.place.detail == b.place.detail => SAME_STATION_M,
        Some(kind) if a.part_of == b.part_of && kind == "railway" => SAME_STATION_M,
        Some(_) if a.part_of == b.part_of => SAME_PLACE_M,
        _ => SAME_SPOT_M,
    };
    a.place.name == b.place.name
        && (a.city == b.city || a.city.is_none() || b.city.is_none())
        && apart <= near
}

/// The words of a text, as they are compared: small letters with no accents, and "z" as "s".
pub(crate) fn words(text: &str) -> Vec<String> {
    let folded = folded(text, true);
    let words: Vec<&str> = split(&folded).collect();
    let mut read = Vec::with_capacity(words.len());
    let mut rest = words.as_slice();
    while let Some((&word, after)) = rest.split_first() {
        let (word, after) = day_in_words(rest).map_or_else(
            || (word.to_owned(), after),
            |(day, after)| (day.to_string(), after),
        );
        read.push(word);
        rest = after;
    }
    read
}

fn split(folded: &str) -> impl Iterator<Item = &str> {
    folded
        .split(|letter: char| !letter.is_alphanumeric())
        .filter(|word| !word.is_empty())
}

/// The [`words`] of a name, and those of a day written in it: who has typed only "Rua Sete" may
/// still mean "Rua Sete de Setembro".
fn name_words(name: &str) -> Vec<String> {
    let mut all = words(name);
    // A set, as the length of a name in an answer is not bounded.
    let mut known: HashSet<String> = all.iter().cloned().collect();
    for word in split(&folded(name, true)) {
        if known.insert(word.to_owned()) {
            all.push(word.to_owned());
        }
    }
    all
}

/// The day of a date that begins the words, and the words after it. Streets are often named after
/// one, in digits on one map and in words on another: "25 de Março" and "Vinte e Cinco de Março".
fn day_in_words<'a, 'b>(words: &'a [&'b str]) -> Option<(usize, &'a [&'b str])> {
    let small = |word: &str| {
        DAYS.iter()
            .position(|names| names.contains(&word))
            .map(|at| at + 1)
    };
    match words {
        [tens, "e" | "y", ones, rest @ ..] if rest.first() == Some(&"de") => {
            let tens = small(tens).filter(|it| matches!(it, 20 | 30))?;
            Some((tens + small(ones).filter(|&it| it < 10)?, rest))
        }
        [day, rest @ ..] if rest.first() == Some(&"de") => Some((small(day)?, rest)),
        _ => None,
    }
}

fn folded(text: &str, one_s: bool) -> String {
    text.chars()
        // The accents of a letter written as two signs.
        .filter(|letter| !('\u{300}'..='\u{36f}').contains(letter))
        .flat_map(char::to_lowercase)
        .map(|letter| match letter {
            'à'..='å' | 'ā' | 'ă' | 'ą' => 'a',
            'ç' | 'ć' | 'č' => 'c',
            'è'..='ë' | 'ē' | 'ę' | 'ě' => 'e',
            'ì'..='ï' | 'ī' => 'i',
            'ñ' | 'ń' | 'ň' => 'n',
            'ò'..='ö' | 'ø' | 'ō' | 'ő' => 'o',
            'ù'..='ü' | 'ū' | 'ů' | 'ű' => 'u',
            'ý' | 'ÿ' => 'y',
            'ś' | 'š' | 'ş' => 's',
            'z' | 'ź' | 'ż' | 'ž' => {
                if one_s {
                    's'
                } else {
                    'z'
                }
            }
            other => other,
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Museu de Arte de São Paulo.
    fn here() -> Option<LatLng> {
        LatLng::new(-23.5614, -46.6559).ok()
    }

    fn feature(name: &str, city: &str, kind: (&str, &str), (lat, lng): (f64, f64)) -> String {
        format!(
            r#"{{"geometry":{{"coordinates":[{lng},{lat}]}},"properties":{{"name":"{name}","city":"{city}","osm_key":"{}","osm_value":"{}"}}}}"#,
            kind.0, kind.1
        )
    }

    fn names(features: &[String], text: &str, around: Option<LatLng>) -> Vec<String> {
        let answer = format!(r#"{{"features":[{}]}}"#, features.join(","));
        ranked_places(&[answer], text, around)
            .unwrap()
            .places
            .into_iter()
            .map(|it| it.place.name)
            .collect()
    }

    const PARK: (&str, &str) = ("leisure", "park");
    const HOSPITAL: (&str, &str) = ("amenity", "hospital");

    #[test]
    fn the_nearest_of_that_name_comes_first_and_a_place_in_parts_once() {
        let found = [
            feature("Parque Linear Norte", "A", PARK, (-23.50, -46.55)),
            feature("Parque Linear Norte", "A", PARK, (-23.51, -46.55)),
            feature("Parque Linear Sul", "A", PARK, (-23.58, -46.66)),
            feature("Parque Augusta", "A", PARK, (-23.56, -46.65)),
        ];
        assert_eq!(
            names(&found, "parque linear", here()),
            ["Parque Linear Sul", "Parque Linear Norte", "Parque Augusta"]
        );
    }

    #[test]
    fn the_park_comes_before_the_lake_in_it_and_not_before_what_is_near() {
        let found = [
            feature(
                "Lagoa Parque Ibirapuera",
                "A",
                ("natural", "water"),
                (-23.582, -46.661),
            ),
            feature("Parque Ibirapuera", "A", PARK, (-23.588, -46.658)),
            feature("Parque Ibirapuera", "Far", PARK, (-22.90, -47.06)),
        ];
        let answer = format!(r#"{{"features":[{}]}}"#, found.join(","));
        let ranked = ranked_places(&[answer], "parque ibirapuera", here()).unwrap();
        let shown: Vec<_> = ranked
            .places
            .iter()
            .map(|it| {
                (
                    it.place.name.as_str(),
                    it.away.is_some_and(|away| away.get() < 5_000.0),
                )
            })
            .collect();
        assert_eq!(
            shown,
            [
                ("Parque Ibirapuera", true),
                ("Lagoa Parque Ibirapuera", true),
                ("Parque Ibirapuera", false)
            ]
        );
    }

    #[test]
    fn a_park_named_with_no_spaces_comes_before_the_lake_named_after_it() {
        let found = [
            feature("湖滨奥林匹克公园", "A", PARK, (-23.562, -46.656)),
            feature("奥林匹克公园", "A", PARK, (-23.570, -46.656)),
        ];
        assert_eq!(
            names(&found, "奥林匹克公园", here()),
            ["奥林匹克公园", "湖滨奥林匹克公园"]
        );
    }

    #[test]
    fn a_name_is_found_in_either_spelling_and_before_the_stop_beside_it() {
        let found = [
            feature(
                "Ponto Hospital São Luís",
                "A",
                ("amenity", "taxi"),
                (-23.562, -46.656),
            ),
            feature("Hospital Samaritano", "A", HOSPITAL, (-23.561, -46.655)),
            feature("Hospital São Luiz", "Far", HOSPITAL, (-16.07, -57.68)),
            feature(
                "Hospital e Maternidade São Luiz",
                "B",
                HOSPITAL,
                (-23.62, -46.57),
            ),
        ];
        assert_eq!(
            names(&found, "hospital sao luis", here()),
            [
                "Hospital e Maternidade São Luiz",
                "Hospital São Luiz",
                "Ponto Hospital São Luís",
                "Hospital Samaritano"
            ]
        );
    }

    #[test]
    fn a_word_with_one_slip_is_still_known() {
        for typed in ["ospital", "hosptal", "hospitall", "hopsital", "hospitel"] {
            assert!(says("hospital", typed), "{typed}");
        }
        assert!(!says("hospital", "hostel"));
        assert!(!says("rosa", "rose"), "short words are taken as typed");
        assert!(!says("sao", "sul"));
    }

    #[test]
    fn a_word_nobody_uses_is_read_as_the_one_a_slip_away() {
        let known: Vec<(String, u32)> = [("paulista", 14_544), ("pualista", 1), ("pulista", 1)]
            .map(|(word, many)| (word.to_owned(), many))
            .into();
        assert_eq!(
            meant_word("pualista", 1, &known).as_deref(),
            Some("paulista")
        );
        assert_eq!(
            meant_word("paulistas", 0, &known).as_deref(),
            Some("paulista")
        );
        assert_eq!(meant_word("paulista", 14_544, &known), None);
        assert_eq!(meant_word("santista", 0, &known), None);
        // Two names a letter apart that are both in use are two names.
        let both = [("kennedy".to_owned(), 145)];
        assert_eq!(meant_word("kenedy", 40, &both), None);
        // Each of two regions has the slip once and the word 30 times.
        let regions = [
            ("paulita", 1),
            ("paulista", 30),
            ("paulita", 1),
            ("paulista", 30),
        ]
        .map(|(word, many)| (word.to_owned(), many));
        assert_eq!(
            meant_word("paulita", 2, &regions).as_deref(),
            Some("paulista")
        );
    }

    #[test]
    fn a_place_in_both_answers_is_shown_once_and_a_river_is_not_its_town() {
        let hospital = feature("Hospital São Luiz", "A", HOSPITAL, (-23.62, -46.57));
        let answer = format!(r#"{{"features":[{hospital}]}}"#);
        let twice = ranked_places(&[&answer, &answer], "sao luiz", here()).unwrap();
        assert_eq!(twice.places.len(), 1);
        let found = [
            feature("Rio Claro", "A", ("place", "town"), (-22.41, -47.56)),
            feature("Rio Claro", "A", ("waterway", "river"), (-22.42, -47.57)),
        ];
        assert_eq!(names(&found, "rio claro", here()).len(), 2);
    }

    #[test]
    fn a_word_that_says_the_city_does_not_send_the_driver_to_another_one() {
        let found = [
            feature("Hospital Campinas", "Far", HOSPITAL, (-16.07, -57.68)),
            feature("Hospital Vera Cruz", "Campinas", HOSPITAL, (-22.9, -47.06)),
        ];
        assert_eq!(
            names(&found, "hospital campinas", here()),
            ["Hospital Vera Cruz", "Hospital Campinas"]
        );
    }

    #[test]
    fn a_town_comes_before_the_street_named_after_it() {
        let found = [
            feature(
                "Alameda Campinas",
                "A",
                ("highway", "residential"),
                (-23.565, -46.655),
            ),
            feature("Campinas", "Campinas", ("place", "city"), (-22.9, -47.06)),
        ];
        assert_eq!(
            names(&found, "campinas", here()),
            ["Campinas", "Alameda Campinas"]
        );
    }

    /// The map has a station, and a point where the trains of each way stop.
    #[test]
    fn a_station_and_its_platforms_are_one_place_and_two_stations_of_a_name_are_not() {
        let station = ("railway", "station");
        let found = [
            feature("Museum", "A", station, (-23.5620, -46.6560)),
            feature("Museum", "A", ("railway", "platform"), (-23.5621, -46.6563)),
            feature("Museum", "A", ("railway", "stop"), (-23.5619, -46.6557)),
            feature("Museum", "A", station, (-23.5820, -46.6560)),
        ];
        assert_eq!(names(&found, "museum", here()).len(), 2);
    }

    #[test]
    fn the_building_of_a_station_and_the_stops_on_both_sides_of_a_street_are_not_told_twice() {
        let stop = ("highway", "bus_stop");
        let found = [
            feature("Museum", "A", ("railway", "station"), (-23.5620, -46.6560)),
            feature(
                "Museum",
                "A",
                ("building", "train_station"),
                (-23.5625, -46.6570),
            ),
            feature("Museum Square", "A", stop, (-23.5630, -46.6560)),
            feature(
                "Museum Square",
                "A",
                ("amenity", "shelter"),
                (-23.5645, -46.6560),
            ),
            feature("Museum Square", "A", stop, (-23.5745, -46.6560)),
        ];
        assert_eq!(
            names(&found, "museum", here()),
            ["Museum", "Museum Square", "Museum Square"]
        );
    }

    #[test]
    fn branches_of_one_name_all_stay_and_so_does_the_order_with_nowhere_to_measure_from() {
        let shop = ("shop", "supermarket");
        let found = [
            feature("Mercado", "A", shop, (-23.58, -46.66)),
            feature("Mercado", "A", shop, (-23.57, -46.66)),
        ];
        assert_eq!(names(&found, "mercado", here()).len(), 2);
        let answer = format!(r#"{{"features":[{}]}}"#, found.join(","));
        let unmeasured = ranked_places(&[answer], "mercado", None).unwrap().places;
        assert!((unmeasured[0].place.position.lat() + 23.58).abs() < 1e-9);
        assert!(unmeasured[0].away.is_none());
    }

    #[test]
    fn only_a_name_that_is_written_two_ways_has_another_spelling() {
        assert_eq!(
            other_spelling("Hospital São Luís").as_deref(),
            Some("Hospital São Luíz")
        );
        assert_eq!(
            other_spelling("rua Perez, 10 Luiz").as_deref(),
            Some("rua Perez, 10 Luis")
        );
        assert_eq!(other_spelling("rua Peres").as_deref(), Some("rua Perez"));
        assert_eq!(other_spelling("parque linear das flores"), None);
        assert_eq!(other_spelling(""), None);
    }

    /// A house, as the service gives one: the street and the number, and no name.
    fn house(street: &str, number: &str, district: &str, (lat, lng): (f64, f64)) -> String {
        format!(
            r#"{{"geometry":{{"coordinates":[{lng},{lat}]}},"properties":{{"street":"{street}","housenumber":"{number}","district":"{district}","city":"São Paulo","osm_key":"building","osm_value":"yes"}}}}"#
        )
    }

    fn ranked(features: &[String], text: &str) -> Ranking {
        let answer = format!(r#"{{"features":[{}]}}"#, features.join(","));
        ranked_places(&[answer], text, here()).unwrap()
    }

    const ROAD: (&str, &str) = ("highway", "primary");

    #[test]
    fn the_same_number_on_another_street_is_not_the_address() {
        let found = [
            house(
                "Avenida Piassanguaba",
                "1234",
                "Planalto Paulista",
                (-23.61, -46.65),
            ),
            feature("Avenida Paulista", "São Paulo", ROAD, (-23.56, -46.65)),
        ];
        assert!(!ranked(&found, "Avenida Paulista 1234").all_said);
        // Nor is another house of the street, even one whose number begins the same.
        let other = [house(
            "Avenida Paulista",
            "12345",
            "Bela Vista",
            (-23.56, -46.65),
        )];
        assert!(!ranked(&other, "Avenida Paulista 1234").all_said);
    }

    #[test]
    fn the_house_typed_is_found_with_its_quarter_its_city_and_short_forms() {
        let found = [
            house(
                "Avenida Doutor Paulista",
                "1234",
                "Planalto",
                (-23.61, -46.65),
            ),
            house("Avenida Paulista", "1234", "Bela Vista", (-23.70, -46.65)),
        ];
        for text in [
            "avenida paulista 1234",
            "Av. Paulista, nº 1234 - Bela Vista, São Paulo - SP",
            "1234 Avenida Paulista",
        ] {
            let ranking = ranked(&found[1..], text);
            assert!(ranking.all_said, "{text}");
            assert_eq!(ranking.places[0].place.name, "Avenida Paulista, 1234");
        }
        assert!(ranked(&found[..1], "Av Dr Paulista 1234").all_said);
    }

    #[test]
    fn a_number_that_is_part_of_the_name_is_no_house() {
        let street = feature("Rua 25 de Março", "São Paulo", ROAD, (-23.54, -46.63));
        assert!(ranked(std::slice::from_ref(&street), "rua 25 de março").all_said);
        let hospital = feature(
            "Hospital 9 de Julho",
            "São Paulo",
            HOSPITAL,
            (-23.55, -46.65),
        );
        assert!(ranked(&[hospital], "hospital 9 de julho").all_said);
        let ranking = ranked(&[street], "rua 25 de março 100");
        assert!(!ranking.all_said && ranking.places[0].is_street);
    }

    #[test]
    fn a_date_in_a_name_is_the_same_in_digits_and_in_words() {
        for (typed, name) in [
            ("rua 25 de março", "Rua Vinte e Cinco de Março"),
            ("Rua Quinze de Novembro", "Rua 15 de Novembro"),
            ("avenida 9 de julho", "Avenida Nove de Julho"),
            ("calle 25 de mayo", "Calle Veinticinco de Mayo"),
            ("calle 31 de enero", "Calle Treinta y Uno de Enero"),
        ] {
            let street = feature(name, "São Paulo", ROAD, (-23.54, -46.63));
            assert!(ranked(&[street], typed).all_said, "{typed}");
        }
        let other = feature("Rua 31 de Março", "São Paulo", ROAD, (-23.54, -46.63));
        assert!(!ranked(&[other], "Rua 25 de Março 700").places[0].is_street);
    }

    #[test]
    fn a_street_named_after_a_date_is_found_before_all_of_it_is_typed() {
        for (typed, name) in [
            ("rua sete", "Rua Sete de Setembro"),
            ("calle dos", "Calle Dos de Mayo"),
        ] {
            let street = feature(name, "São Paulo", ROAD, (-23.54, -46.63));
            assert!(ranked(&[street], typed).all_said, "{typed}");
        }
    }

    #[test]
    fn a_postcode_does_not_hide_the_house_or_the_street() {
        let exact = house("Avenida Paulista", "1578", "Bela Vista", (-23.56, -46.65));
        let street = feature("Avenida Paulista", "São Paulo", ROAD, (-23.56, -46.65));
        for text in [
            "Avenida Paulista, 1578, 01310-200",
            "Avenida Paulista 1578, 80331 São Paulo",
        ] {
            assert!(
                ranked(std::slice::from_ref(&exact), text).all_said,
                "{text}"
            );
            assert!(
                ranked(std::slice::from_ref(&street), text).places[0].is_street,
                "{text}"
            );
        }
    }

    #[test]
    fn the_house_with_another_letter_is_not_the_one_asked_for() {
        let mapped = house("Rua Augusta", "12A", "Centro", (-23.55, -46.65));
        assert!(ranked(std::slice::from_ref(&mapped), "Rua Augusta 12A").all_said);
        assert!(!ranked(&[mapped], "Rua Augusta 12B").all_said);
    }

    #[test]
    fn a_number_that_the_street_has_in_its_name_is_still_the_one_of_a_house() {
        let street = feature("Rua 25 de Março", "São Paulo", ROAD, (-23.54, -46.63));
        assert!(!ranked(std::slice::from_ref(&street), "Rua 25 de Março, 25").all_said);
        assert!(ranked(&[street], "Rua 25 de Março").all_said);
        let other = house("Rua 25 de Março", "700", "Centro", (-23.54, -46.63));
        assert!(!ranked(&[other], "Rua 25 de Março, 25").all_said);
        let exact = house("Rua 25 de Março", "25", "Centro", (-23.54, -46.63));
        assert!(ranked(&[exact], "Rua 25 de Março, 25").all_said);
    }

    #[test]
    fn a_street_named_with_one_letter_is_not_any_other() {
        for other in ["Rua B", "Rua Augusta"] {
            let house = house(other, "100", "Centro", (-23.56, -46.65));
            assert!(!ranked(&[house], "Rua A 100").all_said, "{other}");
            let street = feature(other, "São Paulo", ROAD, (-23.56, -46.65));
            assert!(
                !ranked(&[street], "Rua A 100").places[0].is_street,
                "{other}"
            );
        }
        let street = feature("Rua A", "São Paulo", ROAD, (-23.56, -46.65));
        assert!(ranked(&[street], "Rua A 100").places[0].is_street);
    }

    #[test]
    fn with_the_address_found_the_same_number_elsewhere_is_left_out() {
        let found = [
            house(
                "Avenida Piassanguaba",
                "1578",
                "Planalto Paulista",
                (-23.561, -46.656),
            ),
            house("Avenida Paulista", "1578", "Bela Vista", (-23.57, -46.65)),
        ];
        let names: Vec<_> = ranked(&found, "Avenida Paulista 1578")
            .places
            .into_iter()
            .map(|it| it.place.name)
            .collect();
        assert_eq!(names, ["Avenida Paulista, 1578"]);
    }

    #[test]
    fn only_a_street_with_every_word_can_take_the_number() {
        let found = [
            feature("Avenida Paulista", "São Paulo", ROAD, (-23.56, -46.65)),
            feature("Rua Paulista", "São Paulo", ROAD, (-23.57, -46.65)),
            feature(
                "Avenida Paulista",
                "São Paulo",
                ("highway", "bus_stop"),
                (-23.56, -46.65),
            ),
            feature(
                "Shopping Avenida Paulista",
                "São Paulo",
                ("shop", "mall"),
                (-23.56, -46.65),
            ),
        ];
        let streets: Vec<_> = ranked(&found, "avenida paulista")
            .places
            .into_iter()
            .filter(|it| it.is_street)
            .map(|it| it.place.name)
            .collect();
        assert_eq!(streets, ["Avenida Paulista"]);
        let doctor = feature(
            "Avenida Doutor Arnaldo",
            "São Paulo",
            ROAD,
            (-23.55, -46.66),
        );
        assert!(ranked(&[doctor], "Av. Dr. Arnaldo").places[0].is_street);
    }
}
