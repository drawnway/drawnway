//! GPX 1.0 and 1.1 reader, and a GPX 1.1 writer.

use std::fmt::Write as _;

use dw_geo::LatLng;
use roxmltree::Node;

use crate::line_notes::Mark;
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

    /// Writes the lines as tracks and the named places as waypoints of a GPX 1.1 file, the
    /// format every other navigation app reads. Positions keep seven decimals, about a
    /// centimeter.
    #[must_use]
    pub fn to_gpx(&self) -> String {
        self.to_gpx_marked(&[])
    }

    /// [`Self::to_gpx`] with waypoints marked as stops of the route or notes on it: `marks` says
    /// for each, in order, which it is. One it says nothing of is a place.
    pub(crate) fn to_gpx_marked(&self, marks: &[Mark]) -> String {
        let mut out = String::from(concat!(
            r#"<?xml version="1.0" encoding="UTF-8"?>"#,
            "\n",
            r#"<gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1">"#,
            "\n"
        ));
        // Writing to a `String` cannot fail, so the results carry nothing.
        for (index, place) in self.waypoints.iter().enumerate() {
            let (lat, lng) = (place.position.lat(), place.position.lng());
            let _ = write!(out, r#"<wpt lat="{lat:.7}" lon="{lng:.7}">"#);
            write_name(&mut out, place.name.as_deref());
            if let Some(kind) = marks.get(index).and_then(|mark| mark.written()) {
                let _ = write!(out, "<type>{kind}</type>");
            }
            out.push_str("</wpt>\n");
        }
        for line in &self.lines {
            out.push_str("<trk>");
            write_name(&mut out, line.name.as_deref());
            out.push_str("<trkseg>\n");
            for point in line.line.points() {
                let _ = writeln!(
                    out,
                    r#"<trkpt lat="{:.7}" lon="{:.7}"/>"#,
                    point.lat(),
                    point.lng()
                );
            }
            out.push_str("</trkseg></trk>\n");
        }
        out.push_str("</gpx>\n");
        out
    }
}

pub(crate) fn write_name(out: &mut String, name: Option<&str>) {
    let Some(name) = name else {
        return;
    };
    out.push_str("<name>");
    for character in name.chars() {
        match character {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            // XML 1.0 has no way to write these two, not even escaped.
            '\u{FFFE}' | '\u{FFFF}' => {}
            other => out.push(other),
        }
    }
    out.push_str("</name>");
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
    fn a_name_is_written_without_what_xml_cannot_hold() {
        let mut out = String::new();
        write_name(&mut out, Some("A<b> & c\u{FFFE}\u{FFFF}]]>"));
        assert_eq!(out, "<name>A&lt;b&gt; &amp; c]]&gt;</name>");
    }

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
    #[test]
    fn a_written_file_reads_back_as_the_same_route() {
        let kml = "<kml><Placemark><name>Lunch &amp; <fuel></name><Point><coordinates>-46.65,-23.56</coordinates></Point></Placemark>\
            <Placemark><name>A &lt;b&gt; road</name><LineString><coordinates>-46.6559123,-23.5614456 -46.66,-23.57 -46.67,-23.58</coordinates></LineString></Placemark></kml>"
            .replace("<fuel>", "&lt;fuel&gt;");
        let original = DrawnFile::from_kml(kml.as_bytes()).unwrap();
        let written = original.to_gpx();
        let back = DrawnFile::from_gpx(written.as_bytes()).unwrap();
        assert_eq!(back.lines.len(), 1);
        assert_eq!(back.lines[0].name.as_deref(), Some("A <b> road"));
        assert_eq!(back.waypoints[0].name.as_deref(), Some("Lunch & <fuel>"));
        for (a, b) in original.lines[0]
            .line
            .points()
            .iter()
            .zip(back.lines[0].line.points())
        {
            assert!(a.distance_to(*b).get() < 0.05, "{a:?} {b:?}");
        }
    }
}
