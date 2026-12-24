//! How much of a route has street lights, by what the map says, to tell apart the routes
//! offered at night. The route service takes no wish for lit streets from a car, so the
//! routes it offers are measured here.

use std::fmt::Write as _;

use dw_geo::{Polyline, SegmentIndex};
use serde_json::Value;

use crate::RouteError;
use crate::provider::query_points;
use crate::way_match::{ON_WAY_M, along_way, geometry_of};
use crate::xml::check_size;

/// A route longer than this is not asked about: the answer is too much for a public server.
pub const MAX_LIT_ROUTE_M: f64 = 50_000.0;
/// The line is judged in pieces of this length.
const PIECE_M: f64 = 20.0;
/// A run along a road shorter than this is where the route only meets it.
const SHORTEST_M: f64 = 10.0;
/// Roads read from one answer.
const MAX_WAYS: usize = 5_000;
/// Below this share of the line with lights told either way, routes are not compared.
const TOLD_ENOUGH: f64 = 0.6;
/// A route has to be lit on this much more of its length to be worth a word.
const WORTH: f64 = 0.1;

/// The share of a route the map says is lit, and the share it says either way.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LitShare {
    pub lit: f64,
    pub told: f64,
}

/// The query for the roads along `line` that say whether they are lit. None for a route too
/// long to ask about.
#[must_use]
pub fn lit_query(line: &Polyline) -> Option<String> {
    if line.length().get() > MAX_LIT_ROUTE_M {
        return None;
    }
    let (points, tolerance) = query_points(line);
    let reach = ON_WAY_M + tolerance;
    let mut around = String::new();
    for point in &points {
        // Writing to a `String` cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    Some(format!(
        "[out:json][timeout:25];way(around:{reach:.0}{around})[highway][lit];out geom;"
    ))
}

/// Reads the answer to [`lit_query`] for the same line.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, [`RouteError::TooComplex`] for a route too long to have
/// been asked about, and the size errors of any file.
pub fn read_lit(answer: &[u8], line: &Polyline) -> Result<LitShare, RouteError> {
    check_size(answer)?;
    let length = line.length().get();
    if length > MAX_LIT_ROUTE_M {
        return Err(RouteError::TooComplex {
            limit: line.points().len(),
        });
    }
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
    // One entry a piece of the line: lit, unlit or not told.
    let mut pieces: Vec<Option<bool>> = Vec::new();
    let mut along = 0.0;
    while along < length {
        pieces.push(None);
        along += PIECE_M;
    }
    for way in elements.iter().take(MAX_WAYS) {
        let lit = match way.pointer("/tags/lit").and_then(Value::as_str) {
            Some("yes" | "24/7" | "automatic" | "sunset-sunrise") => true,
            Some("no") => false,
            _ => continue,
        };
        let Some(points) = geometry_of(way) else {
            continue;
        };
        for run in along_way(line, &index, &points, SHORTEST_M) {
            let mut middle = PIECE_M / 2.0;
            for piece in &mut pieces {
                if (run.from..=run.to).contains(&middle) {
                    *piece = Some(lit);
                }
                middle += PIECE_M;
            }
        }
    }
    let share = |wanted: fn(&Option<bool>) -> bool| {
        let count = pieces.iter().filter(|piece| wanted(piece)).count();
        #[expect(clippy::cast_precision_loss, reason = "a few thousand pieces")]
        let share = count as f64 / pieces.len().max(1) as f64;
        share
    };
    Ok(LitShare {
        lit: share(|piece| *piece == Some(true)),
        told: share(Option::is_some),
    })
}

/// Which of the routes offered to suggest for its street lights, by its place in the list. The
/// first is the one preferred: none is suggested unless another is clearly better lit than it,
/// and unless the map tells enough of every one of them to compare.
#[must_use]
pub fn better_lit(shares: &[LitShare]) -> Option<usize> {
    let first = shares.first()?;
    if shares.iter().any(|share| share.told < TOLD_ENOUGH) {
        return None;
    }
    shares
        .iter()
        .enumerate()
        .max_by(|a, b| a.1.lit.total_cmp(&b.1.lit))
        .filter(|(_, best)| best.lit >= first.lit + WORTH)
        .map(|(index, _)| index)
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;
    use serde_json::json;

    use super::*;

    const DEGREE_M: f64 = 111_195.0;

    fn at(east_m: f64) -> LatLng {
        LatLng::new(0.0, east_m / DEGREE_M).unwrap()
    }

    fn road(length_m: f64) -> Polyline {
        Polyline::new(vec![at(0.0), at(length_m)]).unwrap()
    }

    fn way(from: f64, to: f64, lit: &str) -> Value {
        let points: Vec<Value> = [from, to]
            .map(|east| json!({"lat": 0.0, "lon": at(east).lng()}))
            .into();
        json!({"type": "way", "tags": {"highway": "residential", "lit": lit}, "geometry": points})
    }

    fn read(ways: &[Value]) -> LitShare {
        let answer = json!({ "elements": ways }).to_string();
        read_lit(answer.as_bytes(), &road(1_000.0)).unwrap()
    }

    #[test]
    fn the_shares_are_of_the_length_of_the_line() {
        let share = read(&[
            way(0.0, 500.0, "yes"),
            way(500.0, 700.0, "no"),
            way(700.0, 1_000.0, "limited"),
        ]);
        assert!((share.lit - 0.5).abs() < 0.05, "{share:?}");
        assert!((share.told - 0.7).abs() < 0.05, "{share:?}");
    }

    #[test]
    fn a_better_lit_route_is_suggested_only_where_the_map_tells_enough() {
        let share = |lit, told| LitShare { lit, told };
        let dark = share(0.3, 0.9);
        assert_eq!(better_lit(&[dark, share(0.8, 0.9)]), Some(1));
        assert_eq!(better_lit(&[dark, share(0.35, 0.9)]), None);
        assert_eq!(better_lit(&[dark, share(0.5, 0.5)]), None);
        assert_eq!(better_lit(&[share(0.8, 0.9), dark]), None);
        assert_eq!(better_lit(&[]), None);
    }

    #[test]
    fn a_long_route_is_not_asked_about_and_a_wrong_answer_is_refused() {
        assert!(lit_query(&road(1_000.0)).unwrap().contains("[lit]"));
        assert_eq!(lit_query(&road(60_000.0)), None);
        assert!(matches!(
            read_lit(b"{}", &road(1_000.0)),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            read_lit(b"{}", &road(60_000.0)),
            Err(RouteError::TooComplex { .. })
        ));
    }
}
