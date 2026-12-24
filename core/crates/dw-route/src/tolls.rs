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
const BESIDE_M: f64 = 10.0;
/// The booths of one plaza are this close along the line.
const ONE_PLAZA_M: f64 = 500.0;
/// More than this in one place is a mistake in the map, whatever the currency.
const MAX_PRICE: f64 = 1_000_000.0;
/// Where a car needs a pass, on paper or for its plate, to use the motorways.
const PASS_COUNTRIES: [&str; 9] = ["AT", "BG", "CH", "CZ", "HU", "MD", "RO", "SI", "SK"];

/// What the toll points of one currency add up to.
#[derive(Debug, Clone, PartialEq)]
pub struct TollSum {
    pub amount: f64,
    /// The three letters of the currency.
    pub currency: String,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct Tolls {
    /// How many toll points the route goes through.
    pub points: u32,
    /// How many of them the map has one clear price for.
    pub priced: u32,
    pub sums: Vec<TollSum>,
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
        "[out:json][timeout:25];node(around:{:.0}{around})\
         [~\"^(barrier|highway)$\"~\"^(toll_booth|toll_gantry)$\"];out body {MAX_ELEMENTS};",
        BESIDE_M + tolerance
    );
    query_countries(&mut query, line);
    query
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
    let index = SegmentIndex::build(line);
    let mut passes = BTreeSet::new();
    let mut booths: Vec<(f64, Option<Price>)> = Vec::new();
    for element in elements {
        let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
        if let Some(code) = tag("ISO3166-1").filter(|code| PASS_COUNTRIES.contains(code)) {
            passes.insert(code.to_owned());
        }
        if tag("barrier") != Some("toll_booth") && tag("highway") != Some("toll_gantry") {
            continue;
        }
        let Some(at) = place_of(element) else {
            continue;
        };
        let price = tag("charge:motorcar")
            .or_else(|| tag("charge"))
            .and_then(price);
        // A route that comes back pays again.
        let mut last = f64::NEG_INFINITY;
        for hit in index.within(line, at, Meters::new(BESIDE_M)) {
            let along = hit.along.get();
            if along - last > ONE_PLAZA_M {
                booths.push((along, price.clone()));
            }
            last = along;
        }
    }
    booths.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut tolls = Tolls {
        passes: passes.into_iter().collect(),
        ..Tolls::default()
    };
    for plaza in booths.chunk_by(|a, b| b.0 - a.0 <= ONE_PLAZA_M) {
        tolls.points += 1;
        // Booths that name different prices are for different vehicles or times: none is told.
        let mut known = plaza.iter().filter_map(|(_, price)| price.as_ref());
        if let Some(first) = known
            .next()
            .filter(|first| known.all(|other| other == *first))
        {
            tolls.priced += 1;
            tolls.add(first);
        }
    }
    Ok(tolls)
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
        assert!(query.contains("is_in("));
        assert!(tolls_along(br#"{"elements":[],"remark":"timed out"}"#, &road()).is_err());
        assert!(tolls_along(b"no", &road()).is_err());
    }
}
