//! KML 2.2 reader, for lines drawn in map editors such as Google My Maps.

use dw_geo::LatLng;
use roxmltree::Node;

use crate::xml::{self, LocalName, elements, name_of, own_text, push_line};
use crate::{DrawnFile, NamedPoint, RouteError};

impl DrawnFile {
    /// Reads the lines and places of a KML file. Every `LineString` and `gx:Track` of a
    /// placemark becomes one line named after the placemark, wherever it sits in folders or
    /// in a `MultiGeometry`; every `Point` becomes a waypoint. Polygons are not routes and are
    /// skipped, as are lines with fewer than two distinct points.
    ///
    /// # Errors
    /// The same as [`DrawnFile::from_gpx`]. A bad point is reported with the attribute
    /// `coordinates`.
    pub fn from_kml(bytes: &[u8]) -> Result<Self, RouteError> {
        xml::with_document(bytes, |document| read(document.root_element()))
    }
}

pub(crate) fn read(root: Node<'_, '_>) -> Result<DrawnFile, RouteError> {
    let mut point_index = 0;
    let mut lines = Vec::new();
    let mut waypoints = Vec::new();
    // One walk over the document. A geometry belongs to the nearest placemark around it, so
    // placemarks nested in each other, which no editor writes, cost nothing extra to read.
    // Each entry is where a placemark ends in the text, and its name.
    let mut placemarks: Vec<(usize, Option<String>)> = Vec::new();
    for node in root.descendants().filter(Node::is_element) {
        let start = node.range().start;
        while placemarks.last().is_some_and(|(end, _)| *end <= start) {
            placemarks.pop();
        }
        if node.has_tag_name_local("Placemark") {
            placemarks.push((node.range().end, name_of(node)));
            continue;
        }
        let Some((_, name)) = placemarks.last() else {
            continue;
        };
        match node.tag_name().name() {
            "LineString" => {
                let positions = tuples(node, "coordinates", ',', &mut point_index)?;
                push_line(&mut lines, name.clone(), positions)?;
            }
            // A recorded track: one `gx:coord` per fix, separated by spaces.
            "Track" => {
                let positions = tuples(node, "coord", ' ', &mut point_index)?;
                push_line(&mut lines, name.clone(), positions)?;
            }
            "Point" => {
                let positions = tuples(node, "coordinates", ',', &mut point_index)?;
                if let Some(&position) = positions.first() {
                    waypoints.push(NamedPoint {
                        name: name.clone(),
                        position,
                    });
                }
            }
            _ => {}
        }
    }
    if lines.is_empty() {
        return Err(RouteError::NoLine);
    }
    Ok(DrawnFile { lines, waypoints })
}

/// Reads the positions under every `element` child of a geometry. With `,` between the numbers
/// the text holds many positions separated by white space; with a space it holds one.
fn tuples(
    geometry: Node<'_, '_>,
    element: &str,
    separator: char,
    point_index: &mut usize,
) -> Result<Vec<LatLng>, RouteError> {
    let mut positions = Vec::new();
    for holder in elements(geometry).filter(|child| child.has_tag_name_local(element)) {
        // In one piece first: a comment in the middle of a number must not cut it in two.
        let text = own_text(holder);
        if separator == ' ' {
            if !text.trim().is_empty() {
                *point_index += 1;
                positions.push(position(text.split_whitespace(), *point_index)?);
            }
        } else {
            for tuple in text.split_whitespace() {
                *point_index += 1;
                positions.push(position(tuple.split(separator), *point_index)?);
            }
        }
    }
    Ok(positions)
}

/// KML writes longitude first, then latitude, then an optional altitude.
fn position<'a>(
    mut numbers: impl Iterator<Item = &'a str>,
    index: usize,
) -> Result<LatLng, RouteError> {
    let bad = RouteError::BadPoint {
        index,
        attribute: "coordinates",
    };
    let mut next = |limit: f64| {
        numbers
            .next()
            .and_then(|value| value.trim().parse::<f64>().ok())
            .filter(|value| value.abs() <= limit)
    };
    let (Some(lng), Some(lat)) = (next(180.0), next(90.0)) else {
        return Err(bad);
    };
    LatLng::new(lat, lng).map_err(RouteError::Geometry)
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    /// The shape a map editor exports: a document, a folder per layer, placemarks inside.
    const LAYERS: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<kml xmlns="http://www.opengis.net/kml/2.2">
  <Document><name>Trip</name>
    <Folder><name>Layer one</name>
      <Placemark><name> Coast road </name>
        <LineString><tessellate>1</tessellate><coordinates>
          20.0,10.0,0
          20.0,10.001,0
          20.001,10.002,0
        </coordinates></LineString>
      </Placemark>
      <Placemark><name>Viewpoint</name><Point><coordinates>20.5,10.5,0</coordinates></Point></Placemark>
    </Folder>
    <Folder><name>Layer two</name>
      <Placemark><name>Both ways</name><MultiGeometry>
        <LineString><coordinates>1,1 1.01,1</coordinates></LineString>
        <LineString><coordinates>2,2 2.01,2</coordinates></LineString>
      </MultiGeometry></Placemark>
      <Placemark><name>Area</name><Polygon><outerBoundaryIs><LinearRing>
        <coordinates>0,0 0,1 1,1 0,0</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>
      <Placemark><name>Single point line</name><LineString><coordinates>3,3</coordinates></LineString></Placemark>
    </Folder>
  </Document>
</kml>"#;

    #[test]
    fn reads_lines_and_places_from_every_folder() {
        let file = DrawnFile::from_kml(LAYERS.as_bytes()).unwrap();
        let names: Vec<_> = file.lines.iter().map(|l| l.name.as_deref()).collect();
        assert_eq!(
            names,
            [Some("Coast road"), Some("Both ways"), Some("Both ways")]
        );
        let first = file.lines[0].line.points();
        assert_eq!(first.len(), 3);
        // Longitude comes first in the file.
        assert!((first[0].lat() - 10.0).abs() < 1e-9);
        assert!((first[0].lng() - 20.0).abs() < 1e-9);
        assert_eq!(file.waypoints.len(), 1);
        assert_eq!(file.waypoints[0].name.as_deref(), Some("Viewpoint"));
    }

    #[test]
    fn reads_a_recorded_track() {
        let kml = r#"<kml xmlns:gx="http://www.google.com/kml/ext/2.2"><Placemark><gx:Track>
            <when>2020-01-01T00:00:00Z</when><gx:coord>20.0 10.0 5</gx:coord>
            <when>2020-01-01T00:00:01Z</when><gx:coord>20.0 10.001 5</gx:coord>
        </gx:Track></Placemark></kml>"#;
        let file = DrawnFile::from_kml(kml.as_bytes()).unwrap();
        assert_eq!(file.lines[0].line.points().len(), 2);
    }

    #[test]
    fn reports_the_bad_point() {
        for coordinates in ["0,0 500,1", "0,0 1,91", "0,0 1", "0,0 x,y"] {
            let kml = format!(
                "<kml><Placemark><LineString><coordinates>{coordinates}</coordinates></LineString></Placemark></kml>"
            );
            assert!(
                matches!(
                    DrawnFile::from_kml(kml.as_bytes()),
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
    fn a_file_with_only_places_or_areas_has_nothing_to_follow() {
        let kml = "<kml><Placemark><Point><coordinates>1,1</coordinates></Point></Placemark></kml>";
        assert!(matches!(
            DrawnFile::from_kml(kml.as_bytes()),
            Err(RouteError::NoLine)
        ));
    }

    #[test]
    fn a_comment_between_the_coordinates_is_not_a_point() {
        let kml = "<kml><Placemark><LineString><coordinates><!-- day 1 -->0,0 <!-- 5,5 --> 1,0</coordinates></LineString></Placemark></kml>";
        let file = DrawnFile::from_kml(kml.as_bytes()).unwrap();
        assert_eq!(file.lines[0].line.points().len(), 2);
    }

    #[test]
    fn a_comment_inside_a_value_does_not_cut_it() {
        let kml = "<kml><Placemark><name><!-- draft -->Coast<!-- x --> road</name><LineString><coordinates>0,0 1,<!-- note -->5</coordinates></LineString></Placemark></kml>";
        let file = DrawnFile::from_kml(kml.as_bytes()).unwrap();
        assert_eq!(file.lines[0].name.as_deref(), Some("Coast road"));
        let last = file.lines[0].line.points()[1];
        assert!((last.lat() - 5.0).abs() < 1e-9 && (last.lng() - 1.0).abs() < 1e-9);
    }

    #[test]
    fn a_line_with_more_points_than_any_route_is_refused_and_not_skipped() {
        let mut coordinates = "0,0 ".repeat(2_000_001);
        coordinates.push_str("1,0");
        let kml = format!(
            "<kml><Placemark><LineString><coordinates>{coordinates}</coordinates></LineString></Placemark><Placemark><LineString><coordinates>0,0 2,0</coordinates></LineString></Placemark></kml>"
        );
        assert!(matches!(
            DrawnFile::from_kml(kml.as_bytes()),
            Err(RouteError::Geometry(_))
        ));
    }

    #[test]
    fn nested_placemarks_read_each_geometry_once() {
        let line = "<LineString><coordinates>0,0 1,0</coordinates></LineString>";
        let depth = 2_000;
        let kml = format!(
            "<kml>{}<name>Inner</name>{line}{}</kml>",
            "<Placemark>".repeat(depth),
            "</Placemark>".repeat(depth)
        );
        let file = DrawnFile::from_kml(kml.as_bytes()).unwrap();
        assert_eq!(file.lines.len(), 1);
        assert_eq!(file.lines[0].name.as_deref(), Some("Inner"));
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_coordinates(text in ".{0,48}") {
            let kml = format!("<kml><Placemark><LineString><coordinates>{text}</coordinates></LineString></Placemark></kml>");
            let _ = DrawnFile::from_kml(kml.as_bytes());
        }
    }
}
