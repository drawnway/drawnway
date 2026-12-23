//! Notes a driver writes at points of a route, spoken when the vehicle comes near. They are
//! kept inside the route file, so whoever is given the file hears them too.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Nearby, Polyline, SegmentIndex};
use roxmltree::Node;

use crate::gpx::write_name;
use crate::road::stop_marks;
use crate::xml::{self, clean_name, elements};
use crate::{DrawnFile, NamedPoint, RouteError};

/// Marks a waypoint of a route file as a note to be spoken.
const NOTE_TYPE: &str = "dw-note";
const NOTE_END: &str = "<type>dw-note</type></wpt>\n";

/// The most notes one route has.
pub const MAX_LINE_NOTES: usize = 50;
/// The longest a note may be. It is heard at the wheel, in one breath.
pub const MAX_LINE_NOTE_CHARS: usize = 120;

/// How far from the line a note may be and still be told on it.
const NOTE_ON_LINE_M: f64 = 60.0;

/// A note on a route.
#[derive(Debug, Clone, PartialEq)]
pub struct LineNote {
    pub at: Meters,
    pub text: String,
    pub position: LatLng,
}

/// The notes written in a route file, in its order. A file in another format has none.
#[must_use]
pub fn line_notes(bytes: &[u8]) -> Vec<NamedPoint> {
    if !mentions(bytes, NOTE_TYPE) {
        return Vec::new();
    }
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt" && is_note(*node))
            .filter_map(|node| {
                let lat = node.attribute("lat")?.trim().parse().ok()?;
                let lng = node.attribute("lon")?.trim().parse().ok()?;
                let name = elements(node).find(|child| child.tag_name().name() == "name")?;
                Some(NamedPoint {
                    name: Some(clipped(name.text()?)?),
                    position: LatLng::new(lat, lng).ok()?,
                })
            })
            .take(MAX_LINE_NOTES)
            .collect())
    })
    .unwrap_or_default()
}

fn is_note(node: Node<'_, '_>) -> bool {
    elements(node).any(|child| child.tag_name().name() == "type" && child.text() == Some(NOTE_TYPE))
}

/// The text of a note as it is spoken: one line, no longer than [`MAX_LINE_NOTE_CHARS`].
fn clipped(text: &str) -> Option<String> {
    let clean = clean_name(text)?;
    let words: Vec<&str> = clean.split_whitespace().collect();
    let cut: String = words.join(" ").chars().take(MAX_LINE_NOTE_CHARS).collect();
    let cut = cut.trim();
    (!cut.is_empty()).then(|| cut.to_owned())
}

/// The `notes` placed on the `line`, in the order they are driven past. One too far from the
/// line is left out.
#[must_use]
pub fn notes_along(line: &Polyline, notes: &[NamedPoint]) -> Vec<LineNote> {
    let index = SegmentIndex::build(line);
    let mut nearby = Nearby::default();
    let mut placed: Vec<LineNote> = notes
        .iter()
        .take(MAX_LINE_NOTES)
        .filter_map(|note| {
            let reach = Meters::new(NOTE_ON_LINE_M);
            let on_line = index.nearest(line, note.position, reach, &mut nearby)?;
            Some(LineNote {
                at: on_line.along,
                text: note.name.clone()?,
                position: note.position,
            })
        })
        .collect();
    placed.sort_by(|a, b| a.at.get().total_cmp(&b.at.get()));
    placed
}

/// The route file with one more note. The line keeps every point: a file of this app is added
/// to as it is, any other is first written again as GPX.
///
/// `None` for a text with nothing to say, or when the file has all the notes it may have.
///
/// # Errors
/// As [`DrawnFile::from_bytes`].
pub fn with_line_note(
    bytes: &[u8],
    position: LatLng,
    text: &str,
) -> Result<Option<String>, RouteError> {
    let Some(text) = clipped(text) else {
        return Ok(None);
    };
    if line_notes(bytes).len() >= MAX_LINE_NOTES {
        return Ok(None);
    }
    let gpx = own_gpx(bytes)?;
    let mut note = String::new();
    // Writing to a `String` cannot fail, so the results carry nothing.
    let _ = write!(
        note,
        r#"<wpt lat="{:.7}" lon="{:.7}">"#,
        position.lat(),
        position.lng()
    );
    write_name(&mut note, Some(&text));
    let _ = write!(note, "{NOTE_END}<trk>");
    // Names are escaped, so the first of these is the start of the track.
    Ok(Some(gpx.replacen("<trk>", &note, 1)))
}

/// The route file without the note that says `text` at `position`. `None` when it has none.
///
/// # Errors
/// As [`DrawnFile::from_bytes`].
pub fn without_line_note(
    bytes: &[u8],
    position: LatLng,
    text: &str,
) -> Result<Option<String>, RouteError> {
    let is_it = |note: &NamedPoint| {
        note.name.as_deref() == Some(text) && note.position.distance_to(position).get() < 1.0
    };
    let notes = line_notes(bytes);
    if !notes.iter().any(is_it) {
        return Ok(None);
    }
    // Written again, with no note at all, and then the ones that stay.
    let mut gpx = own_gpx(bytes)?;
    while let Some(end) = gpx.find(NOTE_END) {
        let Some(start) = gpx.get(..end).and_then(|before| before.rfind("<wpt ")) else {
            break;
        };
        gpx.replace_range(start..end + NOTE_END.len(), "");
    }
    let mut dropped = false;
    for note in notes {
        if !dropped && is_it(&note) {
            dropped = true;
            continue;
        }
        let text = note.name.unwrap_or_default();
        if let Some(more) = with_line_note(gpx.as_bytes(), note.position, &text)? {
            gpx = more;
        }
    }
    Ok(Some(gpx))
}

/// The file as GPX in the very form this app writes, which notes can be put into.
fn own_gpx(bytes: &[u8]) -> Result<String, RouteError> {
    if let Ok(text) = std::str::from_utf8(bytes)
        && text.contains(r#"creator="Drawnway"#)
        && text.contains("<trk>")
    {
        return Ok(text.to_owned());
    }
    let notes = line_notes(bytes);
    let mut file = DrawnFile::from_bytes(bytes)?;
    let mut marks = stop_marks(bytes);
    // The notes are waypoints too, and are written back as notes.
    let mut kept = file.waypoints.iter().map(|place| !notes.contains(place));
    marks.retain(|_| kept.next().unwrap_or(true));
    file.waypoints.retain(|place| !notes.contains(place));
    let mut gpx = file.to_gpx_with_stops(&marks);
    for note in notes {
        let text = note.name.unwrap_or_default();
        if let Some(more) = with_line_note(gpx.as_bytes(), note.position, &text)? {
            gpx = more;
        }
    }
    Ok(gpx)
}

fn mentions(bytes: &[u8], mark: &str) -> bool {
    bytes
        .windows(mark.len())
        .any(|window| window == mark.as_bytes())
}

#[cfg(test)]
mod tests {
    use super::*;

    const DRAWN: &[u8] = br#"<gpx version="1.1" creator="Other"><wpt lat="0" lon="0.005"><name>Cafe</name></wpt><trk><name>Way</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0.01" lon="0.01"/></trkseg></trk></gpx>"#;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn noted() -> String {
        let one = with_line_note(DRAWN, at(0.005, 0.01), "Gate opens at 7 <ask>")
            .unwrap()
            .unwrap();
        with_line_note(one.as_bytes(), at(0.0, 0.002), " Slow, \n children ")
            .unwrap()
            .unwrap()
    }

    #[test]
    fn notes_travel_in_the_file_and_leave_the_line_and_the_places_alone() {
        let file = noted();
        let before = DrawnFile::from_bytes(DRAWN).unwrap();
        let after = DrawnFile::from_bytes(file.as_bytes()).unwrap();
        assert_eq!(after.lines, before.lines);
        assert!(after.waypoints.contains(&before.waypoints[0]));

        let placed = notes_along(&after.lines[0].line, &line_notes(file.as_bytes()));
        let said: Vec<_> = placed.iter().map(|note| note.text.as_str()).collect();
        assert_eq!(said, ["Slow, children", "Gate opens at 7 <ask>"]);
        assert!(placed[0].at.get() < placed[1].at.get());
    }

    #[test]
    fn one_note_is_taken_out_and_the_others_stay() {
        let file = noted();
        let left = without_line_note(file.as_bytes(), at(0.0, 0.002), "Slow, children")
            .unwrap()
            .unwrap();
        let notes = line_notes(left.as_bytes());
        assert_eq!(notes.len(), 1);
        assert_eq!(notes[0].name.as_deref(), Some("Gate opens at 7 <ask>"));
        assert_eq!(
            without_line_note(left.as_bytes(), at(0.0, 0.002), "Slow, children").unwrap(),
            None
        );
    }

    #[test]
    fn an_empty_note_a_long_one_and_one_too_many_are_bounded() {
        assert_eq!(with_line_note(DRAWN, at(0.0, 0.0), " \n").unwrap(), None);
        let mut file = with_line_note(DRAWN, at(0.0, 0.0), &"a".repeat(500))
            .unwrap()
            .unwrap();
        let text = line_notes(file.as_bytes())[0].name.clone().unwrap();
        assert_eq!(text.chars().count(), MAX_LINE_NOTE_CHARS);
        for number in 1..MAX_LINE_NOTES {
            file = with_line_note(file.as_bytes(), at(0.0, 0.001), &format!("n{number}"))
                .unwrap()
                .unwrap();
        }
        assert_eq!(
            with_line_note(file.as_bytes(), at(0.0, 0.0), "more").unwrap(),
            None
        );
    }

    #[test]
    fn a_note_far_from_the_line_is_not_told() {
        let line = DrawnFile::from_bytes(DRAWN).unwrap().lines[0].line.clone();
        let far = NamedPoint {
            name: Some("Far".to_owned()),
            position: at(1.0, 1.0),
        };
        assert_eq!(notes_along(&line, &[far]), []);
    }
}
