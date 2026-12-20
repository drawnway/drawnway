//! GPX 1.0 and 1.1 reader. Files are untrusted: size, node count and every number are checked,
//! and document type definitions are refused, so entities cannot be expanded.

use dw_geo::{LatLng, Polyline};
use roxmltree::{Document, Node, ParsingOptions};

use crate::{DrawnFile, DrawnLine, NamedPoint, RouteError};

/// Longest line accepted, two and a half times around the Earth.
const MAX_LINE_KM: u32 = 100_000;
/// Largest file accepted. Reading takes about six times the file size in memory at its peak
/// (245 MB measured for 32 MiB), which a phone may not give. 16 MiB still holds some 270,000
/// points with elevation: days of driving recorded once a second.
const MAX_BYTES: usize = 16 * 1024 * 1024;
/// Largest number of XML nodes accepted.
const MAX_NODES: u32 = 4_000_000;
/// Names longer than this are cut. They are shown in lists, not stored as documents.
const MAX_NAME_CHARS: usize = 120;

impl DrawnFile {
    /// Reads the tracks, routes and waypoints of a GPX file. Each track and each route becomes
    /// one line; the segments of a track are joined in order. Lines with fewer than two
    /// distinct points are skipped.
    ///
    /// # Errors
    /// [`RouteError::TooLarge`], [`RouteError::NotText`] and [`RouteError::Xml`] for input that
    /// cannot be read, [`RouteError::BadPoint`] for a point without valid coordinates, and
    /// [`RouteError::NoLine`] when nothing navigable is left.
    pub fn from_gpx(bytes: &[u8]) -> Result<Self, RouteError> {
        if bytes.len() > MAX_BYTES {
            return Err(RouteError::TooLarge {
                size: bytes.len(),
                limit: MAX_BYTES,
            });
        }
        let text = std::str::from_utf8(bytes).map_err(RouteError::NotText)?;
        let options = ParsingOptions {
            allow_dtd: false,
            nodes_limit: MAX_NODES,
            ..ParsingOptions::default()
        };
        let document = Document::parse_with_options(text, options)
            .map_err(|error| RouteError::Xml(Box::new(error)))?;

        let mut point_index = 0;
        let mut lines = Vec::new();
        let mut waypoints = Vec::new();
        for node in elements(document.root_element()) {
            match node.tag_name().name() {
                "trk" => {
                    let points = elements(node)
                        .filter(|child| child.has_tag_name_local("trkseg"))
                        .flat_map(elements)
                        .filter(|child| child.has_tag_name_local("trkpt"));
                    push_line(&mut lines, node, points, &mut point_index)?;
                }
                "rte" => {
                    let points = elements(node).filter(|child| child.has_tag_name_local("rtept"));
                    push_line(&mut lines, node, points, &mut point_index)?;
                }
                "wpt" => {
                    point_index += 1;
                    waypoints.push(NamedPoint {
                        name: name_of(node),
                        position: position(node, point_index)?,
                    });
                }
                _ => {}
            }
        }
        if lines.is_empty() {
            return Err(RouteError::NoLine);
        }
        Ok(Self { lines, waypoints })
    }
}

fn push_line<'a, 'input: 'a>(
    lines: &mut Vec<DrawnLine>,
    parent: Node<'a, 'input>,
    points: impl Iterator<Item = Node<'a, 'input>>,
    point_index: &mut usize,
) -> Result<(), RouteError> {
    let positions = points
        .map(|point| {
            *point_index += 1;
            position(point, *point_index)
        })
        .collect::<Result<Vec<LatLng>, RouteError>>()?;
    // A line with a single place is not an error in the file, only nothing to follow.
    if let Ok(line) = Polyline::new(positions) {
        check_length(&line)?;
        lines.push(DrawnLine {
            name: name_of(parent),
            line,
        });
    }
    Ok(())
}

/// Refuses a line no vehicle could drive. Everything done with a line afterwards costs time in
/// proportion to its length, so an absurd one must not get that far.
pub(crate) fn check_length(line: &Polyline) -> Result<(), RouteError> {
    if line.length().get() > f64::from(MAX_LINE_KM) * 1_000.0 {
        return Err(RouteError::TooLong {
            limit_km: MAX_LINE_KM,
        });
    }
    Ok(())
}

fn elements<'a, 'input: 'a>(node: Node<'a, 'input>) -> impl Iterator<Item = Node<'a, 'input>> {
    node.children().filter(Node::is_element)
}

trait LocalName {
    fn has_tag_name_local(&self, name: &str) -> bool;
}

impl LocalName for Node<'_, '_> {
    /// GPX 1.0 and 1.1 use different namespaces, and some writers use none.
    fn has_tag_name_local(&self, name: &str) -> bool {
        self.tag_name().name() == name
    }
}

fn position(node: Node<'_, '_>, index: usize) -> Result<LatLng, RouteError> {
    let lat = coordinate(node, "lat", index, 90.0)?;
    let lng = coordinate(node, "lon", index, 180.0)?;
    // Both were checked against their ranges, so this cannot fail; the error keeps its cause.
    LatLng::new(lat, lng).map_err(RouteError::Geometry)
}

fn coordinate(
    node: Node<'_, '_>,
    attribute: &'static str,
    index: usize,
    limit: f64,
) -> Result<f64, RouteError> {
    node.attribute(attribute)
        .and_then(|value| value.trim().parse::<f64>().ok())
        .filter(|value| value.abs() <= limit)
        .ok_or(RouteError::BadPoint { index, attribute })
}

fn name_of(node: Node<'_, '_>) -> Option<String> {
    let text = elements(node)
        .find(|child| child.has_tag_name_local("name"))?
        .text()?
        .trim();
    if text.is_empty() {
        return None;
    }
    Some(
        text.chars()
            .filter(|c| !c.is_control())
            .take(MAX_NAME_CHARS)
            .collect(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    const TRACK: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="test" xmlns="http://www.topografix.com/GPX/1/1">
  <wpt lat="10.5" lon="20.5"><name>Viewpoint</name></wpt>
  <trk><name> Coast road </name>
    <trkseg><trkpt lat="10.0" lon="20.0"/><trkpt lat="10.001" lon="20.0"><ele>5</ele></trkpt></trkseg>
    <trkseg><trkpt lat="10.002" lon="20.001"/></trkseg>
  </trk>
  <rte><rtept lat="1" lon="1"/><rtept lat="1" lon="1.01"/></rte>
  <trk><name>Single point</name><trkseg><trkpt lat="3" lon="3"/></trkseg></trk>
</gpx>"#;

    #[test]
    fn reads_tracks_routes_and_waypoints() {
        let file = DrawnFile::from_gpx(TRACK.as_bytes()).unwrap();
        assert_eq!(file.lines.len(), 2);
        assert_eq!(file.lines[0].name.as_deref(), Some("Coast road"));
        assert_eq!(file.lines[0].line.points().len(), 3);
        assert_eq!(file.lines[1].name, None);
        assert_eq!(file.waypoints.len(), 1);
        assert_eq!(file.waypoints[0].name.as_deref(), Some("Viewpoint"));
    }

    #[test]
    fn reads_a_file_without_a_namespace() {
        let gpx = r#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="1"/></trkseg></trk></gpx>"#;
        assert_eq!(DrawnFile::from_gpx(gpx.as_bytes()).unwrap().lines.len(), 1);
    }

    #[test]
    fn a_bad_longitude_is_reported_as_the_longitude() {
        let gpx = r#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="1" lon="500"/></trkseg></trk></gpx>"#;
        assert!(matches!(
            DrawnFile::from_gpx(gpx.as_bytes()),
            Err(RouteError::BadPoint {
                index: 2,
                attribute: "lon"
            })
        ));
    }

    #[test]
    fn a_line_longer_than_any_drive_is_refused() {
        use std::fmt::Write as _;
        let mut gpx = String::from("<gpx><trk><trkseg>");
        for i in 0..40 {
            let lon = if i % 2 == 0 { -90 } else { 90 };
            write!(
                gpx,
                r#"<trkpt lat="{}" lon="{lon}"/>"#,
                f64::from(i) * 0.001
            )
            .unwrap();
        }
        gpx.push_str("</trkseg></trk></gpx>");
        assert!(matches!(
            DrawnFile::from_gpx(gpx.as_bytes()),
            Err(RouteError::TooLong { .. })
        ));
    }

    #[test]
    fn reports_the_bad_point() {
        let gpx = r#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="91" lon="0"/></trkseg></trk></gpx>"#;
        assert!(matches!(
            DrawnFile::from_gpx(gpx.as_bytes()),
            Err(RouteError::BadPoint {
                index: 2,
                attribute: "lat"
            })
        ));
        let gpx = r#"<gpx><rte><rtept lat="0"/></rte></gpx>"#;
        assert!(matches!(
            DrawnFile::from_gpx(gpx.as_bytes()),
            Err(RouteError::BadPoint {
                index: 1,
                attribute: "lon"
            })
        ));
        let gpx = r#"<gpx><rte><rtept lat="NaN" lon="0"/><rtept lat="1" lon="0"/></rte></gpx>"#;
        assert!(matches!(
            DrawnFile::from_gpx(gpx.as_bytes()),
            Err(RouteError::BadPoint { .. })
        ));
    }

    #[test]
    fn refuses_files_with_nothing_to_follow() {
        assert!(matches!(
            DrawnFile::from_gpx(b"<gpx/>"),
            Err(RouteError::NoLine)
        ));
        assert!(matches!(
            DrawnFile::from_gpx(b"not xml"),
            Err(RouteError::Xml(_))
        ));
        assert!(matches!(
            DrawnFile::from_gpx(&[0xff, 0xfe]),
            Err(RouteError::NotText(_))
        ));
    }

    #[test]
    fn refuses_entity_definitions() {
        let bomb = r#"<?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;">]>
<gpx><trk><name>&b;</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="1"/></trkseg></trk></gpx>"#;
        assert!(matches!(
            DrawnFile::from_gpx(bomb.as_bytes()),
            Err(RouteError::Xml(_))
        ));
    }

    #[test]
    fn cuts_long_names_and_drops_control_characters() {
        let name = format!("a\t{}", "b".repeat(500));
        let gpx = format!(
            r#"<gpx><trk><name>{name}</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="1"/></trkseg></trk></gpx>"#
        );
        let file = DrawnFile::from_gpx(gpx.as_bytes()).unwrap();
        let read = file.lines[0].name.clone().unwrap();
        assert_eq!(read.chars().count(), MAX_NAME_CHARS);
        assert!(read.starts_with("ab"));
    }

    #[test]
    #[ignore = "set DW_GPX_DIR to a folder of GPX files"]
    #[expect(
        clippy::disallowed_methods,
        reason = "a local test, never part of the core: it reads real routes from disk and times them"
    )]
    fn reads_every_file_in_a_local_folder() {
        let folder = std::env::var("DW_GPX_DIR").unwrap();
        let mut seen = 0;
        for entry in std::fs::read_dir(folder).unwrap() {
            let path = entry.unwrap().path();
            if path.extension().is_some_and(|extension| extension == "gpx") {
                let file = DrawnFile::from_gpx(&std::fs::read(&path).unwrap()).unwrap();
                let points: usize = file.lines.iter().map(|l| l.line.points().len()).sum();
                let meters: f64 = file.lines.iter().map(|l| l.line.length().get()).sum();
                let turns: usize = file
                    .lines
                    .iter()
                    .map(|l| crate::infer_maneuvers(&l.line).len() - 2)
                    .sum();
                println!(
                    "file {seen}: {} lines, {points} points, {meters:.0} m, {turns} inferred turns",
                    file.lines.len()
                );
                seen += 1;
            }
        }
        assert!(seen > 0);
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_bytes(bytes in prop::collection::vec(any::<u8>(), 0..512)) {
            let _ = DrawnFile::from_gpx(&bytes);
        }

        #[test]
        fn never_panics_on_arbitrary_attributes(lat in ".{0,12}", lon in ".{0,12}") {
            let gpx = format!(r#"<gpx><rte><rtept lat="{lat}" lon="{lon}"/><rtept lat="1" lon="1"/></rte></gpx>"#);
            let _ = DrawnFile::from_gpx(gpx.as_bytes());
        }
    }
}
