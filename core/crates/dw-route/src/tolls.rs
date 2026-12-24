//! The tolls of a route, with the prices the map has, and the countries that sell a motorway pass.

use std::collections::BTreeSet;
use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::RouteError;
use crate::nearby::MAX_ELEMENTS;
use crate::provider::{query_countries, query_points};
use crate::xml::check_size;

/// How far from the line a toll point may stand. It is a point of the road itself, and the one of
/// the other direction is often less than 30 meters away.
const BESIDE_M: f64 = 15.0;
/// The booths of one plaza are this close along the line.
const ONE_PLAZA_M: f64 = 500.0;
/// More than this in one place is a mistake in the map, whatever the currency.
const MAX_PRICE: f64 = 1_000_000.0;
/// A country crossed in less than this may be missed on a long route. A short one has the fewest
/// samples, closer together.
const COUNTRY_STEP_M: f64 = 30_000.0;
const COUNTRY_SAMPLES: std::ops::RangeInclusive<f64> = 8.0..=30.0;
/// Where a car needs a pass, on paper or for its plate, to use the motorways.
const PASS_COUNTRIES: [&str; 9] = ["AT", "BG", "CH", "CZ", "HU", "MD", "RO", "SI", "SK"];

/// What the toll points of one currency add up to.
#[derive(Debug, Clone, PartialEq)]
pub struct TollSum {
    pub amount: f64,
    /// The three letters of the currency.
    pub currency: String,
}

/// A toll plaza on a route.
#[derive(Debug, Clone, PartialEq)]
pub struct TollPlaza {
    pub along: Meters,
    /// The price for a car, when the map has one clear price.
    pub price: Option<TollSum>,
    /// The year and month of that price in the map, as `2026-03`: the day it was checked where
    /// the map tells it, or else when the toll point was last changed there.
    pub as_of: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Tolls {
    /// How many toll points the route goes through.
    pub points: u32,
    /// How many of them the map has one clear price for.
    pub priced: u32,
    pub sums: Vec<TollSum>,
    /// The oldest [`TollPlaza::as_of`] of the prices in the sums.
    pub as_of: Option<String>,
    /// The countries on the way that sell a motorway pass, as two-letter codes.
    pub passes: Vec<String>,
}

/// The query for the toll points on `line` and the countries it is in.
#[must_use]
pub fn tolls_query(line: &Polyline) -> String {
    let (points, tolerance) = query_points(line);
    let mut around = String::new();
    for point in points {
        // Writing to a String cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    let mut query = format!(
        "[out:json][timeout:25];{}",
        toll_points_query(&around, tolerance)
    );
    let samples = (line.length().get() / COUNTRY_STEP_M).ceil() + 1.0;
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "clamped to a few just before"
    )]
    let samples = samples.clamp(*COUNTRY_SAMPLES.start(), *COUNTRY_SAMPLES.end()) as u32;
    query_countries(&mut query, line, samples);
    query
}

/// The part of a query for the toll points beside the points of `around`, with the day each was
/// last changed in the map.
pub(crate) fn toll_points_query(around: &str, tolerance: f64) -> String {
    format!(
        "node(around:{:.0}{around})\
         [~\"^(barrier|highway)$\"~\"^(toll_booth|toll_gantry)$\"];out meta {MAX_ELEMENTS};",
        BESIDE_M + tolerance
    )
}

/// Reads the answer to [`tolls_query`].
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a whole
/// answer of the map service, and the size errors of any file.
pub fn tolls_along(answer: &[u8], line: &Polyline) -> Result<Tolls, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    let elements = answer
        .get("elements")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let mut passes = BTreeSet::new();
    for element in elements {
        let code = element
            .get("tags")
            .and_then(|tags| tags.get("ISO3166-1")?.as_str());
        if let Some(code) = code.filter(|code| PASS_COUNTRIES.contains(code)) {
            passes.insert(code.to_owned());
        }
    }
    let mut tolls = Tolls {
        passes: passes.into_iter().collect(),
        ..Tolls::default()
    };
    for plaza in plazas_along(elements, line, &SegmentIndex::build(line)) {
        tolls.points += 1;
        if let Some(price) = &plaza.price {
            tolls.priced += 1;
            tolls.add(price);
            tolls.as_of = match (tolls.as_of.take(), plaza.as_of) {
                (Some(oldest), Some(this)) => Some(oldest.min(this)),
                (oldest, this) => oldest.or(this),
            };
        }
    }
    Ok(tolls)
}

/// The toll plazas among `elements` that the route goes through, in route order.
pub(crate) fn plazas_along(
    elements: &[Value],
    line: &Polyline,
    index: &SegmentIndex,
) -> Vec<TollPlaza> {
    let mut booths: Vec<TollPlaza> = Vec::new();
    for element in elements {
        let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
        if tag("barrier") != Some("toll_booth") && tag("highway") != Some("toll_gantry") {
            continue;
        }
        let Some(at) = place_of(element) else {
            continue;
        };
        let price = tag("charge:motorcar")
            .or_else(|| tag("charge"))
            .and_then(price);
        let as_of = tag("check_date:charge")
            .or_else(|| tag("check_date"))
            .and_then(month_of)
            .or_else(|| month_of(element.get("timestamp")?.as_str()?));
        // A route that comes back pays again.
        let mut last = f64::NEG_INFINITY;
        for hit in index.within(line, at, Meters::new(BESIDE_M)) {
            let along = hit.along.get();
            if along - last > ONE_PLAZA_M {
                booths.push(TollPlaza {
                    along: hit.along,
                    price: price.clone(),
                    as_of: as_of.clone(),
                });
            }
            last = along;
        }
    }
    booths.sort_by(|a, b| a.along.get().total_cmp(&b.along.get()));
    booths
        .chunk_by(|a, b| b.along.get() - a.along.get() <= ONE_PLAZA_M)
        .filter_map(plaza_of)
        .collect()
}

/// The booths of one place as one plaza, at the first of them.
fn plaza_of(booths: &[TollPlaza]) -> Option<TollPlaza> {
    let along = booths.first()?.along;
    // Booths that name different prices are for different vehicles or times: none is told.
    let mut known = booths.iter().filter_map(|booth| booth.price.as_ref());
    let price = known
        .next()
        .filter(|first| known.all(|other| other == *first))
        .cloned();
    let as_of = price.as_ref().and_then(|_| {
        let priced = booths.iter().filter(|booth| booth.price.is_some());
        priced.filter_map(|booth| booth.as_of.clone()).max()
    });
    Some(TollPlaza {
        along,
        price,
        as_of,
    })
}

/// The year and month a date starts with, as in `2026-03-14` and `2026-03-14T10:00:00Z`.
fn month_of(date: &str) -> Option<String> {
    let month = date.get(..7)?;
    let (year, number) = month.split_once('-')?;
    let digits = |text: &str| text.bytes().all(|byte| byte.is_ascii_digit());
    let real = year.len() == 4 && digits(year) && digits(number);
    let ends = matches!(date.as_bytes().get(7), None | Some(b'-'));
    (real && ends && (1..=12).contains(&number.parse::<u8>().ok()?)).then(|| month.to_owned())
}

impl Tolls {
    fn add(&mut self, price: &Price) {
        match self
            .sums
            .iter_mut()
            .find(|sum| sum.currency == price.currency)
        {
            Some(sum) => sum.amount += price.amount,
            None => self.sums.push(price.clone()),
        }
    }
}

type Price = TollSum;

fn place_of(element: &Value) -> Option<LatLng> {
    LatLng::new(element.get("lat")?.as_f64()?, element.get("lon")?.as_f64()?).ok()
}

/// The price for a car: the part of the list that names it, as in `14.50BRL/motorcar;0BRL/motorcycle`,
/// or the only one there is when it names no vehicle, as in `12.50 BRL`.
fn price(text: &str) -> Option<Price> {
    let mut parts = text.split(';').map(str::trim);
    if let Some(car) = parts
        .clone()
        .find_map(|part| part.strip_suffix("/motorcar"))
    {
        return amount(car);
    }
    let only = parts.next()?;
    if parts.next().is_some() {
        return None;
    }
    amount(only)
}

/// One amount and the three letters of its currency, with a space between them or none.
fn amount(text: &str) -> Option<Price> {
    let (number, currency) = text.split_at_checked(text.len().checked_sub(3)?)?;
    let number = number.trim_end();
    if !currency.bytes().all(|byte| byte.is_ascii_uppercase())
        || !number
            .bytes()
            .all(|byte| byte.is_ascii_digit() || byte == b'.')
    {
        return None;
    }
    let amount = number.parse::<f64>().ok()?;
    (0.0..=MAX_PRICE).contains(&amount).then(|| Price {
        amount,
        currency: currency.to_owned(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 10 km east along the equator.
    fn road() -> Polyline {
        let end = LatLng::new(0.0, 10_000.0 / 111_195.0).unwrap();
        Polyline::new(vec![LatLng::new(0.0, 0.0).unwrap(), end]).unwrap()
    }

    fn booth(meters: f64, tags: &str) -> String {
        let lng = meters / 111_195.0;
        format!(
            r#"{{"type":"node","lat":0.00005,"lon":{lng},"tags":{{"barrier":"toll_booth"{tags}}}}}"#
        )
    }

    fn read(elements: &[String]) -> Tolls {
        let answer = format!(r#"{{"elements":[{}]}}"#, elements.join(","));
        tolls_along(answer.as_bytes(), &road()).unwrap()
    }

    #[test]
    fn a_plaza_is_paid_once_however_many_booths_it_has() {
        let tolls = read(&[
            booth(2_000.0, r#","charge":"12.50 BRL""#),
            booth(2_010.0, r#","charge":"12.50 BRL""#),
            booth(2_020.0, ""),
            booth(6_000.0, r#","charge:motorcar":"4.20 BRL","charge":"9 BRL""#),
            booth(9_000.0, ""),
        ]);
        assert_eq!((tolls.points, tolls.priced), (3, 2));
        assert_eq!(tolls.sums.len(), 1);
        assert_eq!(tolls.sums[0].currency, "BRL");
        assert!((tolls.sums[0].amount - 16.7).abs() < 1e-9);
    }

    #[test]
    fn a_price_that_is_not_clear_is_not_told() {
        let tolls = read(&[
            booth(2_000.0, r#","charge":"3 EUR""#),
            booth(2_010.0, r#","charge":"7 EUR""#),
            booth(6_000.0, r#","charge":"2.50 EUR/axle""#),
        ]);
        assert_eq!((tolls.points, tolls.priced), (2, 0));
        for text in [
            "5",
            "EUR 5",
            "5 eur",
            "2 EUR; 3 EUR",
            "-1 EUR",
            "yes",
            "EUR",
            "",
            "é",
        ] {
            assert_eq!(price(text), None, "{text}");
        }
    }

    #[test]
    fn the_price_of_a_car_is_picked_from_a_list_by_vehicle() {
        let list = "14.50BRL/motorcar;0.00BRL/motorcycle;14.50BRL/hgv/axle";
        assert_eq!(price(list).map(|price| price.amount), Some(14.5));
        assert_eq!(price("0.00BRL/motorcycle;14.50BRL/hgv/axle"), None);
        assert_eq!(price("0 EUR").map(|price| price.amount), Some(0.0));
    }

    #[test]
    fn a_price_comes_with_the_month_it_was_checked_or_last_changed_in_the_map() {
        let changed = |booth: String, day: &str| {
            booth.replacen('{', &format!(r#"{{"timestamp":"{day}T10:00:00Z","#), 1)
        };
        let elements = [
            changed(booth(2_000.0, r#","charge":"3 EUR""#), "2024-11-02"),
            changed(booth(2_010.0, r#","charge":"3 EUR""#), "2025-02-02"),
            changed(
                booth(6_000.0, r#","charge":"4 EUR","check_date":"2026-03-14""#),
                "2023-01-01",
            ),
            changed(booth(9_000.0, ""), "2020-01-01"),
        ];
        assert_eq!(read(&elements).as_of.as_deref(), Some("2025-02"));

        let elements: Vec<Value> = elements
            .iter()
            .map(|text| serde_json::from_str(text).unwrap())
            .collect();
        let plazas = plazas_along(&elements, &road(), &SegmentIndex::build(&road()));
        let months: Vec<_> = plazas.iter().map(|plaza| plaza.as_of.as_deref()).collect();
        assert_eq!(months, [Some("2025-02"), Some("2026-03"), None]);
        assert!((plazas[0].along.get() - 2_000.0).abs() < 1.0);

        for text in ["2026", "2026-13-01", "2026-3-1", "03/2026", "2026-031", "é"] {
            assert_eq!(month_of(text), None, "{text}");
        }
    }

    #[test]
    fn a_toll_of_the_other_direction_is_not_counted() {
        let across = booth(2_000.0, "").replace("0.00005", "0.00025");
        assert_eq!(read(&[across]).points, 0);
    }

    #[test]
    fn a_country_that_sells_a_motorway_pass_is_named_once() {
        let area = |code| format!(r#"{{"type":"area","tags":{{"ISO3166-1":"{code}"}}}}"#);
        let tolls = read(&[area("DE"), area("AT"), area("AT"), area("SI")]);
        assert_eq!(tolls.passes, ["AT", "SI"]);
        assert_eq!(tolls.points, 0);
    }

    #[test]
    fn the_query_asks_for_toll_points_and_countries_and_half_an_answer_is_refused() {
        let query = tolls_query(&road());
        assert!(query.contains("toll_booth|toll_gantry"));
        // Not only its two ends: a country may lie between them.
        assert_eq!(query.matches("is_in(").count(), 8);
        // A country of 40 km on a drive of 600 km is not passed over.
        let far = LatLng::new(0.0, 599_000.0 / 111_195.0).unwrap();
        let long = Polyline::new(vec![LatLng::new(0.0, 0.0).unwrap(), far]).unwrap();
        assert_eq!(tolls_query(&long).matches("is_in(").count(), 21);
        assert!(tolls_along(br#"{"elements":[],"remark":"timed out"}"#, &road()).is_err());
        assert!(tolls_along(b"no", &road()).is_err());
    }
}
