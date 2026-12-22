//! A map problem told to OpenStreetMap as a note. The request is built and the answer read
//! here, the caller sends it. A note is public and stays, so nothing about the person or the
//! device goes in it: only the place they pressed, what they wrote and the name of the app.

use std::fmt::Write as _;

use dw_geo::LatLng;
use serde_json::Value;
use thiserror::Error;

/// Where a note is posted, with no account.
const NOTE_URL: &str = "https://api.openstreetmap.org/api/0.6/notes.json";
/// The most a person may write, in characters. The server takes more, mappers read less.
pub const MAX_NOTE_CHARS: usize = 1000;
/// Tells mappers where the note came from, and nothing else.
const MARK: &str = "Sent with Drawnway";
const MAX_ANSWER_BYTES: usize = 64 * 1024;

/// What is wrong with the map.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum NoteKind {
    RoadMissing,
    WrongDirection,
    WrongLimit,
    Closed,
    Other,
}

impl NoteKind {
    /// In English whatever the app speaks: it is what mappers everywhere read.
    const fn label(self) -> &'static str {
        match self {
            Self::RoadMissing => "Road missing",
            Self::WrongDirection => "Wrong direction",
            Self::WrongLimit => "Wrong speed limit",
            Self::Closed => "Road closed",
            Self::Other => "Map problem",
        }
    }
}

/// The one POST that creates a note.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NoteRequest {
    pub url: &'static str,
    /// `application/x-www-form-urlencoded`.
    pub body: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Error)]
pub enum NoteError {
    #[error("the note has no text")]
    Empty,
    #[error("the note is longer than {max} characters", max = MAX_NOTE_CHARS)]
    TooLong,
    #[error("the server takes no more notes for now")]
    TooMany,
    #[error("the server refused the note (status {0})")]
    Refused(u16),
    #[error("the answer to the note could not be read")]
    Unreadable,
}

/// The request for a note at `place`, which is the spot the person pointed at.
///
/// # Errors
/// [`NoteError::Empty`] with nothing written, [`NoteError::TooLong`] past [`MAX_NOTE_CHARS`].
pub fn note_request(kind: NoteKind, text: &str, place: LatLng) -> Result<NoteRequest, NoteError> {
    let written = text
        .chars()
        .filter(|c| *c == '\n' || !c.is_control())
        .collect::<String>();
    let written = written.trim();
    if written.is_empty() {
        return Err(NoteError::Empty);
    }
    if written.chars().count() > MAX_NOTE_CHARS {
        return Err(NoteError::TooLong);
    }
    let note = format!("{}: {written}\n\n{MARK}", kind.label());
    // Seven decimals is what OpenStreetMap keeps.
    let mut body = format!("lat={:.7}&lon={:.7}&text=", place.lat(), place.lng());
    encode_into(&mut body, &note);
    Ok(NoteRequest {
        url: NOTE_URL,
        body,
    })
}

/// Percent encoding of a form value: all but the unreserved characters.
fn encode_into(out: &mut String, value: &str) {
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'.' | b'_' | b'~') {
            out.push(char::from(byte));
        } else {
            // Writing to a String cannot fail.
            let _ = write!(out, "%{byte:02X}");
        }
    }
}

/// The number of the note the server says it created.
///
/// # Errors
/// [`NoteError::TooMany`] for status 429, [`NoteError::Refused`] for any other status that is
/// not a success, [`NoteError::Unreadable`] when a success does not name a note or the server
/// failed, since the note may have been created.
pub fn read_note_answer(status: u16, answer: &[u8]) -> Result<u64, NoteError> {
    match status {
        200..=299 => {}
        429 => return Err(NoteError::TooMany),
        // Something between here and the server gave up: the note may be there.
        500..=599 => return Err(NoteError::Unreadable),
        _ => return Err(NoteError::Refused(status)),
    }
    if answer.len() > MAX_ANSWER_BYTES {
        return Err(NoteError::Unreadable);
    }
    serde_json::from_slice::<Value>(answer)
        .ok()
        .and_then(|note| note.pointer("/properties/id").and_then(Value::as_u64))
        .ok_or(NoteError::Unreadable)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn place() -> LatLng {
        LatLng::new(48.858_37, 2.294_481).unwrap()
    }

    #[test]
    fn the_request_names_the_pressed_place_the_kind_the_text_and_the_app() {
        let request = note_request(NoteKind::Closed, "  gate  ", place()).unwrap();
        assert_eq!(
            request.url,
            "https://api.openstreetmap.org/api/0.6/notes.json"
        );
        assert_eq!(
            request.body,
            "lat=48.8583700&lon=2.2944810&text=Road%20closed%3A%20gate%0A%0ASent%20with%20Drawnway"
        );
    }

    #[test]
    fn text_cannot_add_fields_and_is_encoded_as_utf8() {
        let request = note_request(NoteKind::Other, "a&lat=0+é\u{0}\r", place()).unwrap();
        assert!(request.body.contains("a%26lat%3D0%2B%C3%A9%0A%0ASent"));
        assert_eq!(request.body.matches('&').count(), 2);
    }

    #[test]
    fn an_empty_or_long_text_makes_no_request() {
        let ask = |text: &str| note_request(NoteKind::Other, text, place());
        assert_eq!(ask(" \n\u{7} "), Err(NoteError::Empty));
        assert!(ask(&"é".repeat(MAX_NOTE_CHARS)).is_ok());
        assert_eq!(
            ask(&"é".repeat(MAX_NOTE_CHARS + 1)),
            Err(NoteError::TooLong)
        );
    }

    #[test]
    fn the_answer_gives_the_note_or_says_why_not() {
        let created = br#"{"type":"Feature","properties":{"id":12,"status":"open"}}"#;
        assert_eq!(read_note_answer(200, created), Ok(12));
        assert_eq!(read_note_answer(429, created), Err(NoteError::TooMany));
        assert_eq!(read_note_answer(403, b""), Err(NoteError::Refused(403)));
        assert_eq!(read_note_answer(504, b""), Err(NoteError::Unreadable));
        assert_eq!(read_note_answer(200, b"<html>"), Err(NoteError::Unreadable));
        assert_eq!(read_note_answer(200, b"{}"), Err(NoteError::Unreadable));
        let huge = vec![b' '; MAX_ANSWER_BYTES + 1];
        assert_eq!(read_note_answer(200, &huge), Err(NoteError::Unreadable));
    }
}
