//! TCX reader (Garmin Training Center): courses and recorded activities.

use dw_geo::LatLng;
use roxmltree::Node;

use crate::xml::{LocalName, elements, own_text, push_line, text_of};
use crate::{DrawnFile, NamedPoint, RouteError};

/// Reads every course and every activity as one line, joining its laps and tracks in order.
/// Trackpoints without a position, which a paused recording writes, are skipped. Course points
/// become waypoints.
pub(crate) fn read(root: Node<'_, '_>) -> Result<DrawnFile, RouteError> {
    let mut point_index = 0;
    let mut lines = Vec::new();
    let mut waypoints = Vec::new();
    // One walk over the document. A point belongs to the nearest course or activity around
    // it, so holders nested in each other, which no device writes, cost nothing extra to read.
    let mut holders: Vec<Holder> = Vec::new();
    for node in root.descendants().filter(Node::is_element) {
        let start = node.range().start;
        while holders.last().is_some_and(|holder| holder.end <= start) {
            if let Some(done) = holders.pop() {
                push_line(&mut lines, done.name, done.positions)?;
            }
        }
        if node.has_tag_name_local("Course") || node.has_tag_name_local("Activity") {
            holders.push(Holder {
                end: node.range().end,
                // A course has a name. An activity only has the time it started.
                name: text_of(node, "Name"),
                positions: Vec::new(),
            });
            continue;
        }
        let course_point = node.has_tag_name_local("CoursePoint");
        if !course_point && !node.has_tag_name_local("Trackpoint") {
            continue;
        }
        let Some(holder) = holders.last_mut() else {
            continue;
        };
        let Some(place) = elements(node).find(|child| child.has_tag_name_local("Position")) else {
            continue;
        };
        point_index += 1;
        let position = position(place, point_index)?;
        if course_point {
            waypoints.push(NamedPoint {
                name: text_of(node, "Name"),
                position,
            });
        } else {
            holder.positions.push(position);
        }
    }
    while let Some(done) = holders.pop() {
        push_line(&mut lines, done.name, done.positions)?;
    }
    if lines.is_empty() {
        return Err(RouteError::NoLine);
    }
    Ok(DrawnFile { lines, waypoints })
}

/// A course or an activity being read.
struct Holder {
    /// Where it ends in the text.
    end: usize,
    name: Option<String>,
    positions: Vec<LatLng>,
}

fn position(place: Node<'_, '_>, index: usize) -> Result<LatLng, RouteError> {
    let degrees = |element: &'static str, limit: f64| {
        elements(place)
            .find(|child| child.has_tag_name_local(element))
            .and_then(|child| own_text(child).trim().parse::<f64>().ok())
            .filter(|value| value.abs() <= limit)
            .ok_or(RouteError::BadPoint {
                index,
                attribute: element,
            })
    };
    let lat = degrees("LatitudeDegrees", 90.0)?;
    let lng = degrees("LongitudeDegrees", 180.0)?;
    LatLng::new(lat, lng).map_err(RouteError::Geometry)
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use crate::{DrawnFile, RouteError};

    fn point(lat: &str, lng: &str) -> String {
        format!(
            "<Trackpoint><Time>t</Time><Position><LatitudeDegrees>{lat}</LatitudeDegrees>\
             <LongitudeDegrees>{lng}</LongitudeDegrees></Position></Trackpoint>"
        )
    }

    fn document(body: &str) -> String {
        format!(
            r#"<TrainingCenterDatabase xmlns="http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2">{body}</TrainingCenterDatabase>"#
        )
    }

    #[test]
    fn reads_a_course_with_its_points_and_an_activity_across_laps() {
        let course = format!(
            "<Courses><Course><Name> Hill loop </Name><Track>{}{}<Trackpoint><Time>paused</Time></Trackpoint>{}</Track>\
             <CoursePoint><Name>Summit</Name><Position><LatitudeDegrees>10.5</LatitudeDegrees>\
             <LongitudeDegrees>20.5</LongitudeDegrees></Position></CoursePoint></Course></Courses>",
            point("10.0", "20.0"),
            point("10.001", "20.0"),
            point("10.002", "20.001"),
        );
        let activity = format!(
            "<Activities><Activity Sport=\"Biking\"><Id>2020-01-01T00:00:00Z</Id>\
             <Lap><Track>{}</Track></Lap><Lap><Track>{}</Track></Lap></Activity></Activities>",
            point("1", "1"),
            point("1", "1.01"),
        );
        let file =
            DrawnFile::from_bytes(document(&format!("{course}{activity}")).as_bytes()).unwrap();
        assert_eq!(file.lines.len(), 2);
        assert_eq!(file.lines[0].name.as_deref(), Some("Hill loop"));
        assert_eq!(file.lines[0].line.points().len(), 3);
        assert_eq!(file.lines[1].name, None);
        assert_eq!(file.lines[1].line.points().len(), 2);
        assert_eq!(file.waypoints[0].name.as_deref(), Some("Summit"));
    }

    #[test]
    fn reports_the_bad_point_by_its_element() {
        let body = format!(
            "<Courses><Course><Track>{}{}</Track></Course></Courses>",
            point("0", "0"),
            point("1", "500")
        );
        assert!(matches!(
            DrawnFile::from_bytes(document(&body).as_bytes()),
            Err(RouteError::BadPoint {
                index: 2,
                attribute: "LongitudeDegrees"
            })
        ));
    }

    #[test]
    fn a_file_with_no_positions_has_nothing_to_follow() {
        let body =
            "<Activities><Activity><Lap><Track><Trackpoint/></Track></Lap></Activity></Activities>";
        assert!(matches!(
            DrawnFile::from_bytes(document(body).as_bytes()),
            Err(RouteError::NoLine)
        ));
    }

    #[test]
    fn nested_courses_read_each_point_once() {
        let depth = 2_000;
        let body = format!(
            "<Courses>{}<Track>{}{}</Track>{}</Courses>",
            "<Course>".repeat(depth),
            point("0", "0"),
            point("0", "1"),
            "</Course>".repeat(depth)
        );
        let file = DrawnFile::from_bytes(document(&body).as_bytes()).unwrap();
        assert_eq!(file.lines.len(), 1);
        assert_eq!(file.lines[0].line.points().len(), 2);
    }

    #[test]
    fn a_comment_inside_a_coordinate_does_not_cut_it() {
        let tcx = "<TrainingCenterDatabase><Courses><Course><Track>\
            <Trackpoint><Position><LatitudeDegrees>1<!-- n -->0</LatitudeDegrees><LongitudeDegrees><!-- n -->2</LongitudeDegrees></Position></Trackpoint>\
            <Trackpoint><Position><LatitudeDegrees>11</LatitudeDegrees><LongitudeDegrees>2</LongitudeDegrees></Position></Trackpoint>\
            </Track></Course></Courses></TrainingCenterDatabase>";
        let file = DrawnFile::from_bytes(tcx.as_bytes()).unwrap();
        let first = file.lines[0].line.points()[0];
        assert!((first.lat() - 10.0).abs() < 1e-9 && (first.lng() - 2.0).abs() < 1e-9);
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_positions(lat in "[^<&]{0,12}", lng in "[^<&]{0,12}") {
            let course = format!(
                "<Courses><Course><Track>{}{}</Track></Course></Courses>",
                point(&lat, &lng),
                point("10.0", "20.0"),
            );
            let _ = DrawnFile::from_bytes(document(&course).as_bytes());
        }

        #[test]
        fn never_panics_on_a_damaged_document(index in 0usize..400, byte in any::<u8>()) {
            let course = format!(
                "<Courses><Course><Name>Loop</Name><Track>{}{}</Track></Course></Courses>",
                point("10.0", "20.0"),
                point("10.1", "20.1"),
            );
            let mut bytes = document(&course).into_bytes();
            if let Some(slot) = bytes.get_mut(index) {
                *slot = byte;
            }
            let _ = DrawnFile::from_bytes(&bytes);
        }
    }
}
