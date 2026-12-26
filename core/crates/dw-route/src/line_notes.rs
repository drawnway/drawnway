//! Notes a driver writes at points of a route, spoken when the vehicle comes near. They are
//! kept inside the route file, so whoever is given the file hears them too.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Nearby, Polyline, SegmentIndex};
use roxmltree::Node;

use crate::gpx::write_name;
use crate::link::{decode_base64, encode_base64};
use crate::road::{STOP_TYPE, stop_marks};
use crate::xml::{self, clean_name, elements};
use crate::{DrawnFile, RouteError};

/// Marks a waypoint of a route file as a note to be spoken.
const NOTE_TYPE: &str = "dw-note";
/// Holds what the driver said, beside the text of a note.
const VOICE_ELEMENT: &str = "voice";
const VOICE_NAMESPACE: &str = "https://github.com/drawnway/drawnway";
/// Holds how far along the line the note was left. A line that goes and comes back by one street
/// passes the same place twice, and the place alone does not say which time was meant.
const ALONG_ELEMENT: &str = "along";
/// How near the place of a note the line is at that distance, for the distance to still hold.
const SAME_PASS_M: f64 = 5.0;
/// Where the four letters that open an MPEG-4 file are, the one format a voice is kept in.
const AUDIO_MARK: (usize, &[u8]) = (4, b"ftyp");
/// Notes closer than this that say the same are one.
const SAME_NOTE_M: f64 = 1.0;

/// The most notes one route has.
pub const MAX_LINE_NOTES: usize = 50;
/// The longest a note may be. It is heard at the wheel, in one breath.
pub const MAX_LINE_NOTE_CHARS: usize = 120;

/// The most bytes of sound one note has: ten seconds of speech, with room to spare.
pub const MAX_NOTE_VOICE_BYTES: usize = 96 * 1024;

/// How far from the line a note may be and still be told on it.
const NOTE_ON_LINE_M: f64 = 60.0;

/// A note on a route.
#[derive(Debug, Clone, PartialEq)]
pub struct LineNote {
    pub at: Meters,
    pub text: String,
    pub position: LatLng,
    /// The name of the sound that says it in the voice of who wrote it.
    pub clip: Option<String>,
}

/// A note as a route file has it.
#[derive(Debug, Clone, PartialEq)]
pub struct WrittenNote {
    pub text: String,
    pub position: LatLng,
    pub along: Option<Meters>,
    pub voice: Option<NoteVoice>,
}

/// What a driver said for a note: an MPEG-4 sound of at most [`MAX_NOTE_VOICE_BYTES`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NoteVoice(Vec<u8>);

impl NoteVoice {
    /// `None` for bytes that are no such sound.
    #[must_use]
    pub fn new(audio: Vec<u8>) -> Option<Self> {
        let (start, mark) = AUDIO_MARK;
        let opens = audio
            .get(start..)
            .is_some_and(|rest| rest.starts_with(mark));
        (opens && audio.len() <= MAX_NOTE_VOICE_BYTES).then_some(Self(audio))
    }

    #[must_use]
    pub fn audio(&self) -> &[u8] {
        &self.0
    }

    /// A name made from the sound itself (FNV-1a), so it is the same wherever the file is opened.
    #[must_use]
    pub fn clip(&self) -> String {
        let hash = self.0.iter().fold(0xcbf2_9ce4_8422_2325_u64, |hash, byte| {
            (hash ^ u64::from(*byte)).wrapping_mul(0x0100_0000_01b3)
        });
        format!("note-{hash:016x}")
    }
}

/// The notes written in a route file, in its order. A file in another format has none.
#[must_use]
pub fn line_notes(bytes: &[u8]) -> Vec<WrittenNote> {
    if !mentions(bytes, NOTE_TYPE) {
        return Vec::new();
    }
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt" && is_note(*node))
            .filter_map(note_of)
            .take(MAX_LINE_NOTES)
            .collect())
    })
    .unwrap_or_default()
}

/// What a waypoint marked as a note says, and where.
fn note_of(node: Node<'_, '_>) -> Option<WrittenNote> {
    let lat = node.attribute("lat")?.trim().parse().ok()?;
    let lng = node.attribute("lon")?.trim().parse().ok()?;
    let name = elements(node).find(|child| child.tag_name().name() == "name")?;
    Some(WrittenNote {
        text: clipped(name.text()?)?,
        position: LatLng::new(lat, lng).ok()?,
        along: along_of(node),
        voice: voice_of(node),
    })
}

/// What this app keeps with a note, by the name of its element.
fn kept<'a>(node: Node<'a, '_>, element: &str) -> Option<&'a str> {
    let extensions = elements(node).find(|child| child.tag_name().name() == "extensions")?;
    let kept = elements(extensions).find(|child| child.has_tag_name((VOICE_NAMESPACE, element)))?;
    Some(kept.text()?.trim())
}

fn along_of(node: Node<'_, '_>) -> Option<Meters> {
    let along: f64 = kept(node, ALONG_ELEMENT)?.parse().ok()?;
    (along.is_finite() && along >= 0.0).then(|| Meters::new(along))
}

/// The sound kept with a note. One that cannot be played is left out, and the text is read instead.
fn voice_of(node: Node<'_, '_>) -> Option<NoteVoice> {
    let written = kept(node, VOICE_ELEMENT)?;
    // Four letters hold three bytes: a longer text is refused before it is read.
    if written.len() / 4 * 3 > MAX_NOTE_VOICE_BYTES {
        return None;
    }
    NoteVoice::new(decode_base64(written)?)
}

fn is_note(node: Node<'_, '_>) -> bool {
    elements(node).any(|child| child.tag_name().name() == "type" && child.text() == Some(NOTE_TYPE))
}

/// The text of a note as it is spoken: one line, no longer than [`MAX_LINE_NOTE_CHARS`].
fn clipped(text: &str) -> Option<String> {
    // A new line is a control character, which cleaning would drop and glue two words.
    let words: Vec<&str> = text.split_whitespace().collect();
    let cut: String = clean_name(&words.join(" "))?
        .chars()
        .take(MAX_LINE_NOTE_CHARS)
        .collect();
    let cut = cut.trim();
    (!cut.is_empty()).then(|| cut.to_owned())
}

/// The `notes` placed on the `line`, in the order they are driven past. One too far from the
/// line is left out.
#[must_use]
pub fn notes_along(line: &Polyline, notes: &[WrittenNote]) -> Vec<LineNote> {
    let notes = notes.iter().map(|note| {
        let placed = LineNote {
            at: Meters::new(0.0),
            text: note.text.clone(),
            position: note.position,
            clip: note.voice.as_ref().map(NoteVoice::clip),
        };
        (placed, note.along)
    });
    placed_on(line, notes)
}

/// The `notes` of a route placed on another `line`, as [`notes_along`] places them.
#[must_use]
pub fn notes_moved_to(line: &Polyline, notes: &[LineNote]) -> Vec<LineNote> {
    placed_on(line, notes.iter().map(|note| (note.clone(), Some(note.at))))
}

/// Each note where it was left, as long as the line still passes its place at that distance, and
/// otherwise where the line is nearest to it.
fn placed_on(
    line: &Polyline,
    notes: impl Iterator<Item = (LineNote, Option<Meters>)>,
) -> Vec<LineNote> {
    let index = SegmentIndex::build(line);
    let mut nearby = Nearby::default();
    let mut placed: Vec<LineNote> = notes
        .take(MAX_LINE_NOTES)
        .filter_map(|(note, left_at)| {
            let left_at = left_at.filter(|at| {
                at.get() <= line.length().get()
                    && line.point_at(*at).distance_to(note.position).get() < SAME_PASS_M
            });
            if let Some(at) = left_at {
                return Some(LineNote { at, ..note });
            }
            let reach = Meters::new(NOTE_ON_LINE_M);
            let on_line = index.nearest(line, note.position, reach, &mut nearby)?;
            Some(LineNote {
                at: on_line.along,
                ..note
            })
        })
        .collect();
    placed.sort_by(|a, b| a.at.get().total_cmp(&b.at.get()));
    placed
}

/// What a waypoint of a route file is.
#[derive(Debug, Clone, PartialEq)]
pub(crate) enum Mark {
    Place,
    Stop,
    Note {
        voice: Option<NoteVoice>,
        along: Option<Meters>,
    },
}

impl Mark {
    /// Writes what tells it from a place, which has nothing. It goes after the name.
    pub(crate) fn write(&self, out: &mut String) {
        let (kind, voice, along) = match self {
            Self::Place => return,
            Self::Stop => (STOP_TYPE, None, None),
            Self::Note { voice, along } => (NOTE_TYPE, voice.as_ref(), *along),
        };
        // Writing to a `String` cannot fail, so the results carry nothing.
        let _ = write!(out, "<type>{kind}</type>");
        if voice.is_none() && along.is_none() {
            return;
        }
        out.push_str("<extensions>");
        if let Some(along) = along {
            let _ = write!(
                out,
                r#"<dw:{ALONG_ELEMENT} xmlns:dw="{VOICE_NAMESPACE}">{}</dw:{ALONG_ELEMENT}>"#,
                along.get()
            );
        }
        if let Some(voice) = voice {
            let _ = write!(out, r#"<dw:{VOICE_ELEMENT} xmlns:dw="{VOICE_NAMESPACE}">"#);
            encode_base64(voice.audio(), out);
            let _ = write!(out, "</dw:{VOICE_ELEMENT}>");
        }
        out.push_str("</extensions>");
    }
}

/// What each waypoint of a route file is, in its order. Empty when none is marked.
pub(crate) fn waypoint_marks(bytes: &[u8]) -> Vec<Mark> {
    let stops = stop_marks(bytes);
    if !mentions(bytes, NOTE_TYPE) {
        return stops
            .into_iter()
            .map(|stop| if stop { Mark::Stop } else { Mark::Place })
            .collect();
    }
    let mut stops = stops.into_iter();
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt")
            .map(|node| {
                let stop = stops.next().unwrap_or(false);
                match (is_note(node), stop) {
                    (true, _) => Mark::Note {
                        voice: voice_of(node),
                        along: along_of(node),
                    },
                    (false, true) => Mark::Stop,
                    (false, false) => Mark::Place,
                }
            })
            .collect())
    })
    .unwrap_or_default()
}

/// Takes the notes out of the waypoints of the `file` read from `bytes`: a note is neither a
/// place to show nor a stop.
pub fn without_notes(file: &mut DrawnFile, bytes: &[u8]) {
    let mut marks = waypoint_marks(bytes).into_iter();
    file.waypoints.retain(|_| {
        marks
            .next()
            .is_none_or(|mark| !matches!(mark, Mark::Note { .. }))
    });
}

/// The route in `file`, read from `bytes` and changed since, written as GPX with its stops and
/// notes still marked. The waypoints must be those of `bytes`, in the same order.
///
/// # Errors
/// [`RouteError::TooLarge`] when it could not be opened again.
pub fn marked_gpx(file: &DrawnFile, bytes: &[u8]) -> Result<String, RouteError> {
    openable(file.to_gpx_marked(&waypoint_marks(bytes)))
}

/// A file written by this app, as long as this app can open it.
pub(crate) fn openable(gpx: String) -> Result<String, RouteError> {
    xml::check_size(gpx.as_bytes())?;
    Ok(gpx)
}

/// The route file with one more note, and the `voice` it is said in. `along` is how far along the
/// line it was left, when that is known. The line keeps every point: a file of this app is added
/// to as it is, any other is first written again as GPX.
///
/// `None` for a text with nothing to say, or when the file has all the notes it may have.
///
/// # Errors
/// As [`DrawnFile::from_bytes`], and [`RouteError::TooLarge`] when there is no room for it.
pub fn with_line_note(
    bytes: &[u8],
    position: LatLng,
    text: &str,
    along: Option<Meters>,
    voice: Option<NoteVoice>,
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
    Mark::Note { voice, along }.write(&mut note);
    note.push_str("</wpt>\n");
    let track = xml::with_document(gpx.as_bytes(), |document| {
        Ok(elements(document.root_element())
            .find(|node| node.tag_name().name() == "trk")
            .map(|node| node.range().start))
    })?;
    let mut gpx = gpx;
    gpx.insert_str(track.ok_or(RouteError::NoLine)?, &note);
    openable(gpx).map(Some)
}

/// The route file without the note that says `text` at `position`, of two that do the one left
/// nearest to `along`. `None` when it has none.
///
/// # Errors
/// As [`DrawnFile::from_bytes`].
pub fn without_line_note(
    bytes: &[u8],
    position: LatLng,
    text: &str,
    along: Option<Meters>,
) -> Result<Option<String>, RouteError> {
    if !mentions(bytes, NOTE_TYPE) {
        return Ok(None);
    }
    let file = DrawnFile::from_bytes(bytes)?;
    let line = file.lines.first().map(|drawn| &drawn.line);
    let mut gpx = own_gpx(bytes)?;
    let found = xml::with_document(gpx.as_bytes(), |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "wpt" && is_note(*node))
            .filter_map(|node| Some((note_of(node)?, node.range())))
            .filter(|(note, _)| {
                note.text == text && note.position.distance_to(position).get() < SAME_NOTE_M
            })
            .map(|(note, range)| {
                // One written before distances were kept has none, and is where it shows.
                let shown = || Some(notes_along(line?, std::slice::from_ref(&note)).first()?.at);
                let at = note.along.or_else(shown);
                let off = at.zip(along);
                let off = off.map_or(f64::INFINITY, |(at, along)| (at.get() - along.get()).abs());
                (off, range)
            })
            .min_by(|(a, _), (b, _)| a.total_cmp(b))
            .map(|(_, range)| range))
    })?;
    Ok(found.map(|range| {
        gpx.replace_range(range, "");
        gpx
    }))
}

/// The file as GPX in the very form this app writes, which notes can be put into.
fn own_gpx(bytes: &[u8]) -> Result<String, RouteError> {
    if let Ok(text) = std::str::from_utf8(bytes)
        && text.contains(r#"creator="Drawnway"#)
        && text.contains("<trk>")
    {
        return Ok(text.to_owned());
    }
    marked_gpx(&DrawnFile::from_bytes(bytes)?, bytes)
}

/// Whether the file may hold the `mark`, told without reading it as XML. A letter can also be
/// written as a character reference, so a file with any of those may.
fn mentions(bytes: &[u8], mark: &str) -> bool {
    let holds = |part: &[u8]| bytes.windows(part.len()).any(|window| window == part);
    holds(mark.as_bytes()) || holds(b"&#")
}

#[cfg(test)]
mod tests {
    use super::*;

    const DRAWN: &[u8] = br#"<gpx version="1.1" creator="Other"><wpt lat="0" lon="0.005"><name>Cafe</name></wpt><trk><name>Way</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0.01" lon="0.01"/></trkseg></trk></gpx>"#;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn noted() -> String {
        let one = with_line_note(DRAWN, at(0.005, 0.01), "Gate opens at 7 <ask>", None, None)
            .unwrap()
            .unwrap();
        with_line_note(
            one.as_bytes(),
            at(0.0, 0.002),
            " Slow, \n children ",
            None,
            None,
        )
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

    fn sound(bytes: usize) -> Vec<u8> {
        let mut audio = b"\0\0\0\x18ftypM4A ".to_vec();
        audio.resize(bytes, 0xA5);
        audio
    }

    #[test]
    fn a_voice_travels_with_its_note_and_through_a_file_written_again() {
        let voice = NoteVoice::new(sound(1_001)).unwrap();
        let file = with_line_note(DRAWN, at(0.0, 0.002), "Gate", None, Some(voice.clone()))
            .unwrap()
            .unwrap();
        let written = DrawnFile::from_bytes(file.as_bytes()).unwrap();
        let again = marked_gpx(&written, file.as_bytes()).unwrap();
        for gpx in [&file, &again] {
            let notes = line_notes(gpx.as_bytes());
            assert_eq!(notes.len(), 1);
            assert_eq!(notes[0].voice.as_ref(), Some(&voice));
            let placed = notes_along(&written.lines[0].line, &notes);
            assert_eq!(placed[0].clip, Some(voice.clip()));
        }
        let left = without_line_note(again.as_bytes(), at(0.0, 0.002), "Gate", None).unwrap();
        assert!(!left.unwrap().contains(VOICE_ELEMENT));
    }

    #[test]
    fn a_voice_that_is_no_sound_or_too_long_leaves_the_text_to_be_read() {
        assert_eq!(NoteVoice::new(b"RIFF....WAVE".to_vec()), None);
        assert_eq!(NoteVoice::new(sound(MAX_NOTE_VOICE_BYTES + 1)), None);
        assert_eq!(NoteVoice::new(Vec::new()), None);

        let voice = NoteVoice::new(sound(300)).unwrap();
        let file = with_line_note(DRAWN, at(0.0, 0.002), "Gate", None, Some(voice))
            .unwrap()
            .unwrap();
        let start = file.find("<dw:voice").unwrap();
        let start = start + file[start..].find('>').unwrap() + 1;
        let end = file.find("</dw:voice>").unwrap();
        let long = "A".repeat(MAX_NOTE_VOICE_BYTES * 2);
        for damaged in ["", "not base64!", "AAAA", long.as_str()] {
            let file = format!("{}{damaged}{}", &file[..start], &file[end..]);
            let notes = line_notes(file.as_bytes());
            assert_eq!(notes[0].text, "Gate");
            assert_eq!(notes[0].voice, None);
        }
    }

    #[test]
    fn the_voice_element_of_another_app_does_not_hide_the_sound() {
        let voice = NoteVoice::new(sound(300)).unwrap();
        let file = with_line_note(DRAWN, at(0.0, 0.002), "Gate", None, Some(voice.clone()))
            .unwrap()
            .unwrap()
            .replace(
                "<extensions>",
                r#"<extensions><o:voice xmlns:o="urn:other">loud</o:voice>"#,
            );
        assert_eq!(line_notes(file.as_bytes())[0].voice, Some(voice));
    }

    #[test]
    fn a_note_goes_before_the_track_and_not_into_a_comment() {
        let own = marked_gpx(&DrawnFile::from_bytes(DRAWN).unwrap(), DRAWN).unwrap();
        let commented = own.replacen("<trk>", "<!-- <trk> --><trk>", 1);
        let noted = with_line_note(commented.as_bytes(), at(0.0, 0.002), "Gate", None, None)
            .unwrap()
            .unwrap();
        assert_eq!(line_notes(noted.as_bytes()).len(), 1);
        assert!(noted.contains("<!-- <trk> -->"));
    }

    #[test]
    fn a_note_whose_type_is_written_with_a_character_reference_is_a_note() {
        let file = noted().replace("dw-note", "dw&#45;note");
        assert_eq!(line_notes(file.as_bytes()).len(), 2);
        assert!(waypoint_marks(file.as_bytes()).contains(&Mark::Note {
            voice: None,
            along: None
        }));
        let left = without_line_note(file.as_bytes(), at(0.0, 0.002), "Slow, children", None);
        assert_eq!(line_notes(left.unwrap().unwrap().as_bytes()).len(), 1);
    }

    #[test]
    fn one_note_is_taken_out_and_the_others_stay() {
        let file = noted();
        let left = without_line_note(file.as_bytes(), at(0.0, 0.002), "Slow, children", None)
            .unwrap()
            .unwrap();
        let notes = line_notes(left.as_bytes());
        assert_eq!(notes.len(), 1);
        assert_eq!(notes[0].text, "Gate opens at 7 <ask>");
        assert_eq!(
            without_line_note(left.as_bytes(), at(0.0, 0.002), "Slow, children", None).unwrap(),
            None
        );
    }

    #[test]
    fn a_note_is_taken_out_of_a_file_laid_out_by_another_hand() {
        let laid_out = noted()
            .replace("<name>", "\r\n    <name>")
            .replace("<type>", "\r\n    <type>")
            .replace("</wpt>", "\r\n  </wpt>");
        let left = without_line_note(laid_out.as_bytes(), at(0.0, 0.002), "Slow, children", None)
            .unwrap()
            .unwrap();
        assert_eq!(line_notes(left.as_bytes()).len(), 1);
        let file = DrawnFile::from_bytes(left.as_bytes()).unwrap();
        // The place and the note that stays.
        assert_eq!(file.waypoints.len(), 2);
    }

    #[test]
    fn a_new_line_in_a_note_parts_its_words() {
        assert_eq!(clipped("Gate\nopens").as_deref(), Some("Gate opens"));
    }

    #[test]
    fn notes_and_stops_stay_marked_when_the_file_is_written_again() {
        let noted = noted().replace(
            "<name>Cafe</name>",
            &format!("<name>Cafe</name><type>{STOP_TYPE}</type>"),
        );
        let mut file = DrawnFile::from_bytes(noted.as_bytes()).unwrap();
        let again = marked_gpx(&file, noted.as_bytes()).unwrap();
        assert_eq!(line_notes(again.as_bytes()), line_notes(noted.as_bytes()));
        assert_eq!(stop_marks(again.as_bytes()), stop_marks(noted.as_bytes()));

        without_notes(&mut file, noted.as_bytes());
        assert_eq!(file.waypoints.len(), 1);
        assert_eq!(file.waypoints[0].name.as_deref(), Some("Cafe"));
    }

    #[test]
    fn a_file_with_no_room_for_a_note_is_refused() {
        let filler = " ".repeat(xml::MAX_BYTES);
        assert!(matches!(
            openable(filler + "."),
            Err(RouteError::TooLarge { .. })
        ));
    }

    #[test]
    fn an_empty_note_a_long_one_and_one_too_many_are_bounded() {
        assert_eq!(
            with_line_note(DRAWN, at(0.0, 0.0), " \n", None, None).unwrap(),
            None
        );
        let mut file = with_line_note(DRAWN, at(0.0, 0.0), &"a".repeat(500), None, None)
            .unwrap()
            .unwrap();
        let text = line_notes(file.as_bytes())[0].text.clone();
        assert_eq!(text.chars().count(), MAX_LINE_NOTE_CHARS);
        for number in 1..MAX_LINE_NOTES {
            file = with_line_note(
                file.as_bytes(),
                at(0.0, 0.001),
                &format!("n{number}"),
                None,
                None,
            )
            .unwrap()
            .unwrap();
        }
        assert_eq!(
            with_line_note(file.as_bytes(), at(0.0, 0.0), "more", None, None).unwrap(),
            None
        );
    }

    #[test]
    fn a_note_stays_on_the_pass_it_was_left_on() {
        let there = [at(0.0, 0.0), at(0.0, 0.01), at(0.0, 0.02)];
        let back = there.iter().rev().skip(1);
        let line = Polyline::new(there.iter().chain(back).copied().collect()).unwrap();
        let place = at(0.0, 0.005);
        let out = 0.125 * line.length().get();
        let coming = 0.875 * line.length().get();
        let left = |along: Option<f64>| {
            let file = with_line_note(DRAWN, place, "Gate", along.map(Meters::new), None)
                .unwrap()
                .unwrap();
            // Kept through a file written again, too.
            let written = DrawnFile::from_bytes(file.as_bytes()).unwrap();
            let file = marked_gpx(&written, file.as_bytes()).unwrap();
            notes_along(&line, &line_notes(file.as_bytes()))
        };
        let near = |notes: &[LineNote], along: f64| (notes[0].at.get() - along).abs() < 1.0;
        assert!(near(&left(Some(coming)), coming));
        assert!(near(&left(Some(out)), out));
        assert!(near(&notes_moved_to(&line, &left(Some(coming))), coming));
        // A distance that is not at the place says nothing: the line may have been changed.
        for stale in [None, Some(0.5 * line.length().get()), Some(1e9)] {
            assert!(near(&left(stale), out) || near(&left(stale), coming));
        }
    }

    #[test]
    fn a_note_at_the_end_of_a_way_there_and_back_stays_at_the_end() {
        let start = at(0.0, 0.0);
        let line = Polyline::new(vec![start, at(0.0, 0.005), start]).unwrap();
        let file = with_line_note(DRAWN, start, "Gate", Some(line.length()), None)
            .unwrap()
            .unwrap();
        let placed = notes_along(&line, &line_notes(file.as_bytes()));
        assert!((placed[0].at.get() - line.length().get()).abs() < 0.01);
    }

    #[test]
    fn of_two_notes_that_say_the_same_at_one_place_the_chosen_one_goes() {
        let place = at(0.0, 0.002);
        let noted = [200.0, 900.0].iter().fold(DRAWN.to_vec(), |file, along| {
            with_line_note(&file, place, "Gate", Some(Meters::new(*along)), None)
                .unwrap()
                .unwrap()
                .into_bytes()
        });
        for (gone, stays) in [(200.0, 900.0), (900.0, 200.0)] {
            let left = without_line_note(&noted, place, "Gate", Some(Meters::new(gone)));
            let left = line_notes(left.unwrap().unwrap().as_bytes());
            assert_eq!(left.len(), 1);
            assert_eq!(left[0].along, Some(Meters::new(stays)));
        }
    }

    #[test]
    fn a_note_with_no_distance_kept_is_told_from_one_alike_by_where_it_shows() {
        const THERE_AND_BACK: &[u8] = br#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0" lon="0"/></trkseg></trk></gpx>"#;
        let place = at(0.0, 0.002);
        let there = place.distance_to(at(0.0, 0.0));
        let back = Meters::new(at(0.0, 0.01).distance_to(at(0.0, 0.0)).get() * 2.0 - there.get());
        let old = with_line_note(THERE_AND_BACK, place, "Gate", None, None);
        let old = old.unwrap().unwrap();
        let both = with_line_note(old.as_bytes(), place, "Gate", Some(back), None);
        let both = both.unwrap().unwrap();
        let left = without_line_note(both.as_bytes(), place, "Gate", Some(there));
        let left = line_notes(left.unwrap().unwrap().as_bytes());
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].along, Some(back));
    }

    #[test]
    fn a_note_far_from_the_line_is_not_told() {
        let line = DrawnFile::from_bytes(DRAWN).unwrap().lines[0].line.clone();
        let far = WrittenNote {
            text: "Far".to_owned(),
            position: at(1.0, 1.0),
            along: None,
            voice: None,
        };
        assert_eq!(notes_along(&line, &[far]), []);
    }
}
