//! `GeoJSON` reader (RFC 7946): lines and points, alone or inside features and collections.

use dw_geo::LatLng;
use serde_json::Value;

use crate::xml::{clean_name, push_line};
use crate::{DrawnFile, DrawnLine, NamedPoint, RouteError};

/// A route is a few objects and many positions. Every object and array of the file is kept in
/// memory while it is read, and an object costs far more there than in the file, so their
/// numbers are bounded as well as the bytes.
const MAX_OBJECTS: usize = 100_000;
const MAX_ARRAYS: usize = 2_000_000;

#[derive(Default)]
struct Reader {
    point_index: usize,
    lines: Vec<DrawnLine>,
    waypoints: Vec<NamedPoint>,
}

/// Reads every `LineString` and `MultiLineString` as lines and every `Point` as a waypoint,
/// named after the `name` property of the feature they belong to. Areas are skipped.
pub(crate) fn read(bytes: &[u8]) -> Result<DrawnFile, RouteError> {
    // Counted on the bytes, so a bracket inside a name counts too: the bound only has to hold.
    for (open, limit) in [(b'{', MAX_OBJECTS), (b'[', MAX_ARRAYS)] {
        if memchr::memchr_iter(open, bytes).count() > limit {
            return Err(RouteError::TooComplex { limit });
        }
    }
    // The parser refuses nesting deeper than 128 levels, which also bounds the walk below.
    let document: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    if !document.get("type").is_some_and(Value::is_string) {
        return Err(RouteError::UnknownFormat);
    }
    let mut reader = Reader::default();
    let known = reader.object(&document, None)?;
    if !known {
        return Err(RouteError::UnknownFormat);
    }
    if reader.lines.is_empty() {
        return Err(RouteError::NoLine);
    }
    Ok(DrawnFile {
        lines: reader.lines,
        waypoints: reader.waypoints,
    })
}

impl Reader {
    /// Returns whether the object was a kind of `GeoJSON` object at all. `name` is already clean.
    fn object(&mut self, object: &Value, name: Option<&str>) -> Result<bool, RouteError> {
        let list = |key: &str| object.get(key).and_then(Value::as_array);
        match object.get("type").and_then(Value::as_str) {
            Some("FeatureCollection") => {
                for feature in list("features").into_iter().flatten() {
                    self.object(feature, None)?;
                }
            }
            Some("Feature") => {
                // Cleaned here, once, and not again for each geometry of the feature.
                let name = object
                    .get("properties")
                    .and_then(|properties| properties.get("name"))
                    .and_then(Value::as_str)
                    .and_then(clean_name);
                if let Some(geometry) = object.get("geometry") {
                    self.object(geometry, name.as_deref())?;
                }
            }
            Some("GeometryCollection") => {
                for geometry in list("geometries").into_iter().flatten() {
                    self.object(geometry, name)?;
                }
            }
            Some("LineString") => {
                if let Some(coordinates) = list("coordinates") {
                    self.line(coordinates, name)?;
                }
            }
            Some("MultiLineString") => {
                let lines = list("coordinates").into_iter().flatten();
                for coordinates in lines.filter_map(Value::as_array) {
                    self.line(coordinates, name)?;
                }
            }
            Some("Point") => {
                if let Some(coordinates) = object.get("coordinates") {
                    let position = self.position(coordinates)?;
                    self.waypoints.push(NamedPoint {
                        name: name.map(str::to_owned),
                        position,
                    });
                }
            }
            Some("MultiPoint" | "Polygon" | "MultiPolygon") => {}
            _ => return Ok(false),
        }
        Ok(true)
    }

    fn line(&mut self, coordinates: &[Value], name: Option<&str>) -> Result<(), RouteError> {
        let positions = coordinates
            .iter()
            .map(|pair| self.position(pair))
            .collect::<Result<Vec<LatLng>, RouteError>>()?;
        push_line(&mut self.lines, name.map(str::to_owned), positions)
    }

    /// A position is longitude, latitude and an optional altitude.
    fn position(&mut self, pair: &Value) -> Result<LatLng, RouteError> {
        self.point_index += 1;
        let number = |at: usize, limit: f64| {
            pair.get(at)
                .and_then(Value::as_f64)
                .filter(|value| value.abs() <= limit)
        };
        let (Some(lng), Some(lat)) = (number(0, 180.0), number(1, 90.0)) else {
            return Err(RouteError::BadPoint {
                index: self.point_index,
                attribute: "coordinates",
            });
        };
        LatLng::new(lat, lng).map_err(RouteError::Geometry)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    const COLLECTION: &str = r#"{"type":"FeatureCollection","features":[
      {"type":"Feature","properties":{"name":" Coast road "},
       "geometry":{"type":"LineString","coordinates":[[20.0,10.0,5],[20.0,10.001],[20.001,10.002]]}},
      {"type":"Feature","properties":{"name":"Viewpoint"},"geometry":{"type":"Point","coordinates":[20.5,10.5]}},
      {"type":"Feature","properties":null,
       "geometry":{"type":"MultiLineString","coordinates":[[[1,1],[1.01,1]],[[2,2],[2.01,2]]]}},
      {"type":"Feature","properties":{},"geometry":{"type":"GeometryCollection","geometries":[
        {"type":"Polygon","coordinates":[[[0,0],[0,1],[1,1],[0,0]]]},
        {"type":"LineString","coordinates":[[3,3]]}]}},
      {"type":"Feature","properties":{},"geometry":null}
    ]}"#;

    #[test]
    fn reads_lines_and_points_from_features() {
        let file = read(COLLECTION.as_bytes()).unwrap();
        let names: Vec<_> = file.lines.iter().map(|l| l.name.as_deref()).collect();
        assert_eq!(names, [Some("Coast road"), None, None]);
        let first = file.lines[0].line.points();
        assert_eq!(first.len(), 3);
        assert!((first[0].lat() - 10.0).abs() < 1e-9);
        assert!((first[0].lng() - 20.0).abs() < 1e-9);
        assert_eq!(file.waypoints[0].name.as_deref(), Some("Viewpoint"));
    }

    #[test]
    fn reports_the_bad_point() {
        for coordinates in [
            "[[0,0],[500,1]]",
            "[[0,0],[1,91]]",
            "[[0,0],[1]]",
            r#"[[0,0],["x","y"]]"#,
        ] {
            let json = format!(r#"{{"type":"LineString","coordinates":{coordinates}}}"#);
            assert!(
                matches!(
                    read(json.as_bytes()),
                    Err(RouteError::BadPoint {
                        index: 2,
                        attribute: "coordinates"
                    })
                ),
                "{coordinates}"
            );
        }
    }

    #[test]
    fn json_that_is_not_a_route_is_told_apart_from_one_with_no_line() {
        assert!(matches!(
            read(br#"{"name":"settings"}"#),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            read(br#"{"type":"Point","coordinates":[1,1]}"#),
            Err(RouteError::NoLine)
        ));
    }

    #[test]
    fn a_file_made_of_tiny_objects_is_refused_before_it_is_built_in_memory() {
        let filler = r#"{"":0},"#.repeat(MAX_OBJECTS + 1);
        let json = format!(r#"{{"type":"FeatureCollection","features":[{filler}{{}}]}}"#);
        assert!(matches!(
            read(json.as_bytes()),
            Err(RouteError::TooComplex { limit: MAX_OBJECTS })
        ));
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_coordinates(text in ".{0,48}") {
            let json = format!(r#"{{"type":"LineString","coordinates":{text}}}"#);
            let _ = read(json.as_bytes());
        }
    }
}
