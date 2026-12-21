//! GPX 1.0 and 1.1 reader.

use dw_geo::LatLng;
use roxmltree::Node;

use crate::xml::{self, LocalName, elements, name_of, push_line};
use crate::{DrawnFile, NamedPoint, RouteError};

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
        xml::with_document(bytes, |document| read(document.root_element()))
    }
}

pub(crate) fn read(root: Node<'_, '_>) -> Result<DrawnFile, RouteError> {
    let mut point_index = 0;
    let mut lines = Vec::new();
    let mut waypoints = Vec::new();
    for node in elements(root) {
        match node.tag_name().name() {
            "trk" => {
                let points = elements(node)
                    .filter(|child| child.has_tag_name_local("trkseg"))
                    .flat_map(elements)
                    .filter(|child| child.has_tag_name_local("trkpt"));
                let positions = positions(points, &mut point_index)?;
                push_line(&mut lines, name_of(node), positions)?;
            }
            "rte" => {
                let points = elements(node).filter(|child| child.has_tag_name_local("rtept"));
                let positions = positions(points, &mut point_index)?;
                push_line(&mut lines, name_of(node), positions)?;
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
    Ok(DrawnFile { lines, waypoints })
}

fn positions<'a, 'input: 'a>(
    points: impl Iterator<Item = Node<'a, 'input>>,
    point_index: &mut usize,
) -> Result<Vec<LatLng>, RouteError> {
    points
        .map(|point| {
            *point_index += 1;
            position(point, *point_index)
        })
        .collect()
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::xml::MAX_NAME_CHARS;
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
