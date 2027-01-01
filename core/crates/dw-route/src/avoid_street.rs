//! A street avoided by its name: where its stretches are, and whether a calculated route
//! still runs along it.
//!
//! The route service stays off points, not names. A street is many stretches of road, so the
//! points of its stretches are asked for first, and the names in the answer then tell whether
//! a stretch was missed. Crossing the street stays allowed: only running along it counts.

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;
use unicode_normalization::UnicodeNormalization;

use crate::provider::{FoundPlace, places_of};
use crate::xml::{check_size, clean_name};
use crate::{RouteError, request::MAX_EXCLUDED};

/// The most streets one route stays off.
pub const MAX_AVOIDED_STREETS: usize = 10;
/// Those of one route together with those kept for every route.
const MAX_STREETS_ASKED: usize = 2 * MAX_AVOIDED_STREETS;

/// The most streets a search shows.
const MAX_STREETS_SHOWN: usize = 8;
/// The most rows of an answer looked at. A search asks for no more than 50.
const MAX_ROWS: usize = 100;

/// A street of the same name further than this from every known stretch is another street.
pub(crate) const SAME_STREET_M: f64 = 15_000.0;

/// A stretch this near an end or a stop is let through: closed, the place on it could not be
/// reached.
pub(crate) const END_CLEAR_M: f64 = 100.0;

/// A street to stay off, and a point on each stretch of it that is known.
#[derive(Debug, Clone, PartialEq)]
pub struct AvoidedStreet {
    pub name: String,
    pub points: Vec<LatLng>,
    /// Points an earlier answer still ran through. They go before any other.
    pub missed: Vec<LatLng>,
}

/// A part of a calculated route that runs along one road.
#[derive(Debug, Clone, PartialEq)]
pub struct NamedStretch {
    /// A road can carry several names at once.
    pub names: Vec<String>,
    /// A point of the route on that road, away from its corners.
    pub at: LatLng,
    /// The part of the route on that road, to mark it on a map.
    pub line: Vec<LatLng>,
    /// The leg ends on it: a stop or the destination is there.
    pub ends: bool,
    /// How far along the route it begins and ends.
    pub(crate) from: f64,
    pub(crate) to: f64,
}

/// The streets in the answer of the place search for `text`, one row for each, however many
/// stretches of it the search found. The ones called just that go first, then the ones with it
/// in their name, and the nearest to `near` before the others of its kind. Only then is the
/// list cut: a common name is a street in more towns than the list has rows.
///
/// # Errors
/// As [`found_places`](crate::found_places).
pub fn found_streets(
    bytes: &[u8],
    text: &str,
    near: Option<LatLng>,
) -> Result<Vec<FoundPlace>, RouteError> {
    let wanted = search_key(text);
    let mut ranked: Vec<(u8, f64, FoundPlace)> = places_of(bytes, MAX_ROWS)?
        .into_iter()
        .map(|found| {
            let name = search_key(&found.name);
            let rank = if name == wanted {
                0
            } else if name.contains(&wanted) {
                1
            } else {
                2
            };
            let away = near.map_or(0.0, |near| near.distance_to(found.position).get());
            (rank, away, found)
        })
        .collect();
    // Stable: where both are the same the order of the service stands.
    ranked.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.total_cmp(&b.1)));
    let mut streets: Vec<FoundPlace> = Vec::new();
    for (_, _, found) in ranked {
        let known = streets.iter().any(|street| {
            same_name(&street.name, &found.name)
                && street.position.distance_to(found.position).get() <= SAME_STREET_M
        });
        if !known && streets.len() < MAX_STREETS_SHOWN {
            streets.push(found);
        }
    }
    Ok(streets)
}

/// A point on each stretch of the street called `name` near `near`, from an answer of the
/// place search.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a list
/// of places, and the size errors of any file.
pub fn street_points(bytes: &[u8], name: &str, near: LatLng) -> Result<Vec<LatLng>, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let features = answer
        .get("features")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    Ok(features
        .iter()
        .filter(|feature| {
            feature
                .pointer("/properties/name")
                .and_then(Value::as_str)
                .is_some_and(|found| same_name(found, name))
        })
        .filter_map(|feature| {
            let at = feature.pointer("/geometry/coordinates")?.as_array()?;
            LatLng::new(at.get(1)?.as_f64()?, at.first()?.as_f64()?).ok()
        })
        .filter(|point| point.distance_to(near).get() <= SAME_STREET_M)
        .take(MAX_EXCLUDED)
        .collect())
}

/// A name as it is typed in a hurry: small letters, without the accents of the Latin ones.
#[must_use]
pub fn search_key(text: &str) -> String {
    // Letters that are no others with a sign on them.
    let plain = |letter: char| match letter {
        'ı' => 'i',
        'ø' => 'o',
        'ł' => 'l',
        'đ' => 'd',
        other => other,
    };
    let signless: String = text
        .trim()
        .chars()
        .flat_map(char::to_lowercase)
        .nfd()
        .filter(|letter| !matches!(letter, '\u{300}'..='\u{36f}'))
        .map(plain)
        .collect();
    // Written again as one sign what only falls apart in this form, as the syllables of Korean.
    signless.nfc().collect()
}

/// Whether two texts name the same street, whatever the case of their letters.
pub(crate) fn same_name(one: &str, other: &str) -> bool {
    let (one, other) = (one.trim(), other.trim());
    one == other || one.to_lowercase() == other.to_lowercase()
}

/// The points of the streets to send with a request, at most `room`: the ones nearest the
/// `way`, the straight line from the start through the stops to the destination, after the ones
/// an earlier request missed.
pub(crate) fn points_to_avoid(
    streets: &[AvoidedStreet],
    way: &[LatLng],
    room: usize,
) -> Vec<LatLng> {
    let straight = Polyline::new(way.to_vec()).ok();
    let mut points: Vec<(f64, LatLng)> = streets
        .iter()
        .take(MAX_STREETS_ASKED)
        .flat_map(|street| {
            let missed = street.missed.iter().map(|point| (true, *point));
            missed.chain(street.points.iter().map(|point| (false, *point)))
        })
        .filter(|(_, point)| {
            way.iter()
                .all(|end| end.distance_to(*point).get() > END_CLEAR_M)
        })
        .map(|(missed, point)| {
            let away = straight.as_ref().filter(|_| !missed);
            let away = away.map_or(-1.0, |line| line.project(point).lateral.get().abs());
            (away, point)
        })
        .collect();
    points.sort_by(|one, other| one.0.total_cmp(&other.0));
    points.truncate(room);
    points.into_iter().map(|(_, point)| point).collect()
}

/// The roads one leg of an answer runs along. Empty when the answer does not name them.
/// `shape` are the positions of that leg.
pub(crate) fn stretches_of_leg(leg: &Value, shape: &[LatLng]) -> Vec<NamedStretch> {
    let maneuvers = leg.get("maneuvers").and_then(Value::as_array);
    let mut stretches = Vec::new();
    // The parts follow one another. One that goes back is read for nothing, and could be made
    // to read the whole shape again for every row.
    let mut reached = 0;
    // Where the last road with a name ends. A leg can go on from there on one without.
    let mut named_until = 0;
    let along = distances(shape);
    for maneuver in maneuvers.into_iter().flatten() {
        let index = |key: &str| {
            let index = maneuver.get(key).and_then(Value::as_u64)?;
            usize::try_from(index).ok()
        };
        let span = index("begin_shape_index").zip(index("end_shape_index"));
        let Some((begin, end)) = span.filter(|(begin, _)| *begin >= reached) else {
            continue;
        };
        let Some(part) = shape.get(begin..=end) else {
            continue;
        };
        reached = end;
        // The road can have another name where it is entered than it has further on.
        let first = part.get(..2).unwrap_or_default();
        let distance = |index: usize| along.get(index).copied().unwrap_or_default();
        for (key, part) in [("begin_street_names", first), ("street_names", part)] {
            let names = names(maneuver, key);
            if names.is_empty() {
                continue;
            }
            named_until = end;
            stretches.extend(middle(part.to_vec()).map(|at| NamedStretch {
                names,
                at,
                line: part.to_vec(),
                ends: false,
                from: distance(begin),
                // A name it is entered by can hold further on. How far is not told.
                to: distance(end),
            }));
        }
    }
    if let Some(last) = stretches.last_mut()
        && named_until + 1 == shape.len()
    {
        last.ends = true;
    }
    stretches
}

/// How far each position is from the first, along them.
pub(crate) fn distances(shape: &[LatLng]) -> Vec<f64> {
    let before = shape.first().into_iter().chain(shape);
    before
        .zip(shape)
        .scan(0.0, |total, (before, position)| {
            *total += before.distance_to(*position).get();
            Some(*total)
        })
        .collect()
}

fn names(maneuver: &Value, key: &str) -> Vec<String> {
    let names = maneuver.get(key).and_then(Value::as_array);
    names
        .into_iter()
        .flatten()
        .filter_map(|name| clean_name(name.as_str()?))
        .collect()
}

fn middle(points: Vec<LatLng>) -> Option<LatLng> {
    let line = Polyline::new(points).ok()?;
    Some(line.point_at(Meters::new(line.length().get() / 2.0)))
}

/// Where `stretches` run along one of the `streets`: the street, by its place in the list,
/// and the stretch on it.
#[must_use]
pub fn still_along<'a>(
    stretches: &'a [NamedStretch],
    streets: &[AvoidedStreet],
) -> Vec<(usize, &'a NamedStretch)> {
    stretches
        .iter()
        .filter_map(|stretch| {
            let street = streets.iter().position(|street| {
                stretch
                    .names
                    .iter()
                    .any(|name| same_name(name, &street.name))
                    && street
                        .points
                        .iter()
                        .chain(&street.missed)
                        .any(|point| point.distance_to(stretch.at).get() <= SAME_STREET_M)
            })?;
            Some((street, stretch))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn found(name: &str, lat: f64, lng: f64) -> Value {
        json!({"geometry": {"type": "Point", "coordinates": [lng, lat]},
               "properties": {"name": name, "city": "Town"}})
    }

    fn street(name: &str, points: &[LatLng]) -> AvoidedStreet {
        AvoidedStreet {
            name: name.to_owned(),
            points: points.to_vec(),
            missed: Vec::new(),
        }
    }

    #[test]
    fn a_name_is_found_however_its_letters_are_marked() {
        for (name, typed) in [
            ("Hà Nội", "ha noi"),
            ("Dvořákova", "dvorakova"),
            ("Dag\u{306} Yolu", "dag yolu"),
            ("Đường Łódzka Ørsted Işık", "duong lodzka orsted isik"),
            ("강남대로", "강남대로"),
        ] {
            assert_eq!(search_key(name), typed);
        }
        assert_eq!(search_key("Йорк"), search_key("йорк"));
    }

    #[test]
    fn a_street_in_many_stretches_is_one_row() {
        let answer = json!({"features": [
            found("High Street", 10.0, 20.0),
            found("high street", 10.001, 20.0),
            found("High Street", 11.0, 20.0),
            found("High Street West", 10.0, 20.0),
        ]});
        let answer = answer.to_string();
        let streets = found_streets(answer.as_bytes(), "High Street", None).unwrap();
        let names: Vec<_> = streets.iter().map(|street| street.name.as_str()).collect();
        // The third is 111 km away: another street with the same name.
        assert_eq!(names, ["High Street", "High Street", "High Street West"]);
    }

    #[test]
    fn a_street_with_the_name_of_a_country_is_found_first_near_the_driver() {
        // The same name in ten far towns, ranked by the service before the one close by.
        let mut rows: Vec<Value> = (0..10)
            .map(|town| found("Avenida Brasil", -10.0 - f64::from(town), -50.0))
            .collect();
        rows.insert(0, found("Rua Avenida Brasil Nova", -23.55, -46.63));
        rows.push(found("Rua do Brasil", -23.55, -46.63));
        rows.push(found("Avenida Brasil", -23.57, -46.67));
        rows.push(found("Avenida São Paulo", -23.56, -46.66));
        let answer = json!({ "features": rows }).to_string();
        let near = at(-23.56, -46.65);

        for (text, name) in [
            ("avenida brasil", "Avenida Brasil"),
            ("avenida sao paulo ", "Avenida São Paulo"),
        ] {
            let streets = found_streets(answer.as_bytes(), text, Some(near)).unwrap();
            assert_eq!(streets.len(), MAX_STREETS_SHOWN);
            assert_eq!(streets[0].name, name);
            assert!(streets[0].position.distance_to(near).get() < 5_000.0);
        }
    }

    #[test]
    fn only_the_street_asked_for_gives_points() {
        let answer = json!({"features": [
            found("High Street", 10.0, 20.0),
            found("HIGH STREET", 10.001, 20.0),
            found("High Street West", 10.002, 20.0),
            found("High Street", 11.0, 20.0),
            {"properties": {"name": "High Street"}},
        ]});
        let points =
            street_points(answer.to_string().as_bytes(), "High Street", at(10.0, 20.0)).unwrap();
        assert_eq!(points, [at(10.0, 20.0), at(10.001, 20.0)]);
        assert!(matches!(
            street_points(b"{}", "High Street", at(10.0, 20.0)),
            Err(RouteError::UnknownFormat)
        ));
    }

    #[test]
    fn the_stretches_nearest_the_way_go_first_and_the_ends_stay_reachable() {
        let way = [at(0.0, 0.0), at(0.0, 0.1)];
        let far = at(0.03, 0.05);
        let near = at(0.001, 0.05);
        let beside_the_end = at(0.0005, 0.1);
        let streets = [street("A", &[far, beside_the_end]), street("B", &[near])];
        assert_eq!(points_to_avoid(&streets, &way, 50), [near, far]);
        assert_eq!(points_to_avoid(&streets, &way, 1), [near]);
        assert_eq!(points_to_avoid(&streets, &way, 0), []);

        let mut streets = streets;
        streets[0].missed.push(at(0.04, 0.05));
        assert_eq!(points_to_avoid(&streets, &way, 1), [at(0.04, 0.05)]);
    }

    #[test]
    fn running_along_the_street_is_told_from_the_names() {
        let shape = [at(0.0, 0.0), at(0.0, 0.01), at(0.0, 0.03), at(0.01, 0.03)];
        let leg = json!({"maneuvers": [
            {"street_names": ["First"], "begin_shape_index": 0, "end_shape_index": 1},
            {"street_names": ["Ring", "High Street"], "begin_shape_index": 1, "end_shape_index": 2},
            {"begin_street_names": ["Bridge"], "street_names": ["Last"],
             "begin_shape_index": 2, "end_shape_index": 3},
            {"begin_shape_index": 3, "end_shape_index": 3},
            {"street_names": ["Broken"], "begin_shape_index": 9, "end_shape_index": 4},
        ]});
        let stretches = stretches_of_leg(&leg, &shape);
        assert_eq!(stretches.len(), 4);

        let known = [at(0.0, 0.02)];
        let along = still_along(&stretches, &[street("high street", &known)]);
        assert_eq!(along.len(), 1);
        assert_eq!(along[0].0, 0);
        assert!(along[0].1.at.distance_to(at(0.0, 0.02)).get() < 1.0);
        assert_eq!(along[0].1.line, shape[1..=2]);

        // The leg ends on its last road and on no other.
        assert!(!along[0].1.ends);
        let last = still_along(&stretches, &[street("Last", &known)]);
        assert!(last[0].1.ends);

        let bridge = [street("Other", &known), street("Bridge", &known)];
        assert_eq!(still_along(&stretches, &bridge)[0].0, 1);
        // The same name in another town is another street.
        let other_town = [street("High Street", &[at(1.0, 1.0)])];
        assert_eq!(still_along(&stretches, &other_town), []);
        // The last road has no name: the leg ends on none that is known.
        let unnamed = json!({"maneuvers": [
            {"begin_shape_index": 0, "end_shape_index": 1, "street_names": ["First"]},
            {"begin_shape_index": 1, "end_shape_index": shape.len() - 1},
        ]});
        assert!(!stretches_of_leg(&unnamed, &shape)[0].ends);

        assert_eq!(stretches_of_leg(&json!({}), &shape), []);

        // Rows that go over the same part again are not read.
        let row = json!({"street_names": ["Ring"], "begin_shape_index": 0, "end_shape_index": 3});
        let again = json!({"maneuvers": [row, row, row]});
        assert_eq!(stretches_of_leg(&again, &shape).len(), 1);
    }
}
