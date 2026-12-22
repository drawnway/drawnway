//! Answers of the services a route or a place is asked from, read into this crate's own
//! types. What a service calls things stays in here.

use dw_geo::LatLng;
use serde_json::Value;

use crate::xml::{check_size, clean_name, push_line};
use crate::{DrawnFile, RouteError};

/// A road route is a few thousand positions. More than this is not one.
const MAX_SHAPE_POINTS: usize = 500_000;
/// Places are a short list to pick from.
const MAX_PLACES: usize = 20;
/// The shape of a route keeps six decimals of a degree.
const SHAPE_SCALE: f64 = 1e6;
const CHUNK_BITS: u32 = 5;
const CHUNK_MASK: u8 = 0x1f;
const MORE_CHUNKS: u8 = 0x20;
const FIRST_CHAR: u8 = 63;
/// A coordinate fits in seven chunks of five bits. More is not a coordinate.
const MAX_CHUNKS: u32 = 7;

/// A place a search found.
#[derive(Debug, Clone, PartialEq)]
pub struct FoundPlace {
    /// What the place is called, or its street and number.
    pub name: String,
    /// Where it is, from the street outwards. Empty when the service says nothing.
    pub detail: String,
    pub position: LatLng,
}

impl DrawnFile {
    /// Reads the answer of a Valhalla route request as one line to follow, its legs joined.
    ///
    /// # Errors
    /// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a
    /// route answer, [`RouteError::BadPoint`] for a shape that cannot be read,
    /// [`RouteError::NoLine`] when the route has no length, and the size errors of any file.
    pub fn from_road_route(bytes: &[u8], name: Option<&str>) -> Result<Self, RouteError> {
        check_size(bytes)?;
        let answer: Value =
            serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
        let legs = answer
            .pointer("/trip/legs")
            .and_then(Value::as_array)
            .ok_or(RouteError::UnknownFormat)?;
        let mut positions: Vec<LatLng> = Vec::new();
        for leg in legs {
            let shape = leg
                .get("shape")
                .and_then(Value::as_str)
                .ok_or(RouteError::UnknownFormat)?;
            decode_shape(shape, &mut positions)?;
        }
        let mut lines = Vec::new();
        push_line(&mut lines, name.and_then(clean_name), positions)?;
        if lines.is_empty() {
            return Err(RouteError::NoLine);
        }
        Ok(Self {
            lines,
            waypoints: Vec::new(),
        })
    }
}

/// Appends the positions of an encoded shape. Each is the one before plus a small step, the
/// steps written five bits to a character.
fn decode_shape(shape: &str, positions: &mut Vec<LatLng>) -> Result<(), RouteError> {
    let mut bytes = shape.bytes();
    let (mut lat, mut lng) = (0_i64, 0_i64);
    loop {
        let index = positions.len();
        let Some(lat_step) = next_step(&mut bytes, index, "lat")? else {
            return Ok(());
        };
        let lng_step = next_step(&mut bytes, index, "lon")?.ok_or(RouteError::BadPoint {
            index,
            attribute: "lon",
        })?;
        lat = lat.saturating_add(lat_step);
        lng = lng.saturating_add(lng_step);
        if index >= MAX_SHAPE_POINTS {
            return Err(RouteError::TooComplex {
                limit: MAX_SHAPE_POINTS,
            });
        }
        #[expect(
            clippy::cast_precision_loss,
            reason = "a coordinate in millionths of a degree is far below 2^52"
        )]
        let position =
            LatLng::new(lat as f64 / SHAPE_SCALE, lng as f64 / SHAPE_SCALE).map_err(|_| {
                RouteError::BadPoint {
                    index,
                    attribute: "lat",
                }
            })?;
        positions.push(position);
    }
}

/// The next step of a shape, or none at its end.
fn next_step(
    bytes: &mut impl Iterator<Item = u8>,
    index: usize,
    attribute: &'static str,
) -> Result<Option<i64>, RouteError> {
    let bad = RouteError::BadPoint { index, attribute };
    let mut value = 0_i64;
    let mut chunks = 0_u32;
    loop {
        let Some(byte) = bytes.next() else {
            return if chunks == 0 { Ok(None) } else { Err(bad) };
        };
        let Some(chunk) = byte.checked_sub(FIRST_CHAR).filter(|chunk| *chunk < 64) else {
            return Err(bad);
        };
        if chunks >= MAX_CHUNKS {
            return Err(bad);
        }
        value |= i64::from(chunk & CHUNK_MASK) << (CHUNK_BITS * chunks);
        chunks += 1;
        if chunk & MORE_CHUNKS == 0 {
            // The lowest bit is the sign.
            let step = if value & 1 == 1 {
                !(value >> 1)
            } else {
                value >> 1
            };
            return Ok(Some(step));
        }
    }
}

/// Reads the answer of a Photon place search: the places in the order the service ranked
/// them, at most a short list. One it gives no position or no name for is left out.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a list
/// of places, and the size errors of any file.
pub fn found_places(bytes: &[u8]) -> Result<Vec<FoundPlace>, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let features = answer
        .get("features")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    Ok(features
        .iter()
        .filter_map(found_place)
        .take(MAX_PLACES)
        .collect())
}

fn found_place(feature: &Value) -> Option<FoundPlace> {
    let coordinates = feature.pointer("/geometry/coordinates")?.as_array()?;
    let lng = coordinates.first()?.as_f64()?;
    let lat = coordinates.get(1)?.as_f64()?;
    let position = LatLng::new(lat, lng).ok()?;
    let properties = feature.get("properties")?;
    let text = |key: &str| {
        properties
            .get(key)
            .and_then(Value::as_str)
            .and_then(clean_name)
    };
    let street = match (text("street"), text("housenumber")) {
        (Some(street), Some(number)) => Some(format!("{street}, {number}")),
        (street, _) => street,
    };
    let name = text("name").or_else(|| street.clone())?;
    // Each part once, from the street outwards, without what the name already says.
    let mut parts: Vec<String> = Vec::new();
    let places = ["district", "city", "county", "state", "country"];
    for part in street
        .into_iter()
        .chain(places.iter().filter_map(|key| text(key)))
    {
        if part != name && !parts.contains(&part) {
            parts.push(part);
        }
    }
    Some(FoundPlace {
        name,
        detail: parts.join(", "),
        position,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// The example of the polyline format, at six decimals.
    fn encode(points: &[(f64, f64)]) -> String {
        let mut out = String::new();
        let (mut last_lat, mut last_lng) = (0_i64, 0_i64);
        for &(lat, lng) in points {
            #[expect(
                clippy::cast_possible_truncation,
                reason = "test coordinates are small"
            )]
            let (lat, lng) = (
                (lat * SHAPE_SCALE).round() as i64,
                (lng * SHAPE_SCALE).round() as i64,
            );
            for step in [lat - last_lat, lng - last_lng] {
                let mut value = if step < 0 { !(step << 1) } else { step << 1 };
                while value >= 0x20 {
                    out.push(char::from(
                        u8::try_from((value & 0x1f) | 0x20).unwrap() + FIRST_CHAR,
                    ));
                    value >>= 5;
                }
                out.push(char::from(u8::try_from(value).unwrap() + FIRST_CHAR));
            }
            (last_lat, last_lng) = (lat, lng);
        }
        out
    }

    #[test]
    fn a_road_route_is_read_as_one_line_with_its_legs_joined() {
        let first = encode(&[(48.858_370, 2.294_481), (48.860_000, 2.300_000)]);
        let second = encode(&[(48.860_000, 2.300_000), (48.853_000, 2.349_900)]);
        let answer = format!(
            r#"{{"trip":{{"legs":[{{"shape":"{first}"}},{{"shape":"{second}"}}],"status":0}}}}"#
        );
        let file = DrawnFile::from_road_route(answer.as_bytes(), Some(" Notre-Dame ")).unwrap();
        assert_eq!(file.lines.len(), 1);
        let line = &file.lines[0];
        assert_eq!(line.name.as_deref(), Some("Notre-Dame"));
        // The point where the legs meet is there once.
        assert_eq!(line.line.points().len(), 3);
        let end = line.line.points()[2];
        assert!((end.lat() - 48.853).abs() < 1e-6 && (end.lng() - 2.3499).abs() < 1e-6);
    }

    #[test]
    fn an_answer_that_is_no_route_is_refused_with_its_reason() {
        let no_route = br#"{"error_code":442,"error":"No path could be found for input"}"#;
        assert!(matches!(
            DrawnFile::from_road_route(no_route, None),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            DrawnFile::from_road_route(b"{", None),
            Err(RouteError::Json(_))
        ));
        let cut = r#"{"trip":{"legs":[{"shape":"_p~iF~ps|U_"}]}}"#;
        assert!(matches!(
            DrawnFile::from_road_route(cut.as_bytes(), None),
            Err(RouteError::BadPoint { .. })
        ));
        let nowhere = r#"{"trip":{"legs":[{"shape":"!!!!"}]}}"#;
        assert!(matches!(
            DrawnFile::from_road_route(nowhere.as_bytes(), None),
            Err(RouteError::BadPoint { .. })
        ));
        let one = format!(
            r#"{{"trip":{{"legs":[{{"shape":"{}"}}]}}}}"#,
            encode(&[(1.0, 1.0)])
        );
        assert!(matches!(
            DrawnFile::from_road_route(one.as_bytes(), None),
            Err(RouteError::NoLine)
        ));
    }

    #[test]
    fn places_are_read_with_a_name_and_where_they_are() {
        let answer = br#"{"type":"FeatureCollection","features":[
            {"geometry":{"coordinates":[2.2945,48.8584],"type":"Point"},"type":"Feature",
             "properties":{"name":"Tour Eiffel","street":"Avenue Gustave Eiffel","city":"Paris","state":"Paris","country":"France"}},
            {"geometry":{"coordinates":[2.3499,48.853],"type":"Point"},"type":"Feature",
             "properties":{"street":"Parvis Notre-Dame","housenumber":"6","city":"Paris","country":"France"}},
            {"geometry":{"coordinates":[999,48.853],"type":"Point"},"properties":{"name":"Nowhere"}},
            {"geometry":{"coordinates":[2.0,48.0],"type":"Point"},"properties":{"country":"France"}}
        ]}"#;
        let places = found_places(answer).unwrap();
        assert_eq!(places.len(), 2);
        assert_eq!(places[0].name, "Tour Eiffel");
        assert_eq!(places[0].detail, "Avenue Gustave Eiffel, Paris, France");
        assert_eq!(places[1].name, "Parvis Notre-Dame, 6");
        assert_eq!(places[1].detail, "Paris, France");
        assert!((places[1].position.lng() - 2.3499).abs() < 1e-9);
    }

    #[test]
    fn a_long_answer_gives_a_short_list_and_a_wrong_one_is_refused() {
        let one = r#"{"geometry":{"coordinates":[1.0,1.0]},"properties":{"name":"A"}}"#;
        let many = format!(r#"{{"features":[{}]}}"#, vec![one; 60].join(","));
        assert_eq!(found_places(many.as_bytes()).unwrap().len(), MAX_PLACES);
        assert!(matches!(
            found_places(b"{}"),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(found_places(b"nope"), Err(RouteError::Json(_))));
    }
}
