//! A map problem for OpenStreetMap, as the app asks for it.

use dw_geo::LatLng;
use dw_route::{NoteError, NoteKind};

use crate::Point;

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum MapNoteKind {
    RoadMissing,
    WrongDirection,
    WrongLimit,
    Closed,
    Other,
}

impl From<MapNoteKind> for NoteKind {
    fn from(kind: MapNoteKind) -> Self {
        match kind {
            MapNoteKind::RoadMissing => Self::RoadMissing,
            MapNoteKind::WrongDirection => Self::WrongDirection,
            MapNoteKind::WrongLimit => Self::WrongLimit,
            MapNoteKind::Closed => Self::Closed,
            MapNoteKind::Other => Self::Other,
        }
    }
}

/// The one POST that creates the note, with a form encoded body.
#[derive(Debug, Clone, uniffi::Record)]
pub struct MapNoteRequest {
    pub url: String,
    pub body: String,
}

/// What became of a note the server answered about.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum MapNoteOutcome {
    Sent,
    TooMany,
    Refused,
    Unreadable,
}

/// The most characters the text of a note may have.
#[uniffi::export]
#[must_use]
pub fn map_note_max_chars() -> u32 {
    u32::try_from(dw_route::MAX_NOTE_CHARS).unwrap_or(u32::MAX)
}

/// The request for a note at `place`, or nothing for a place or a text that cannot be sent.
#[uniffi::export]
#[must_use]
pub fn map_note_request(kind: MapNoteKind, text: &str, place: Point) -> Option<MapNoteRequest> {
    let place = LatLng::new(place.lat, place.lng).ok()?;
    let request = dw_route::note_request(kind.into(), text, place).ok()?;
    Some(MapNoteRequest {
        url: request.url.to_owned(),
        body: request.body,
    })
}

#[uniffi::export]
#[must_use]
pub fn map_note_outcome(status: u16, answer: &[u8]) -> MapNoteOutcome {
    match dw_route::read_note_answer(status, answer) {
        Ok(_) => MapNoteOutcome::Sent,
        Err(NoteError::TooMany) => MapNoteOutcome::TooMany,
        Err(NoteError::Refused(_)) => MapNoteOutcome::Refused,
        // The last two are about the text, which an answer never is.
        Err(NoteError::Unreadable | NoteError::Empty | NoteError::TooLong) => {
            MapNoteOutcome::Unreadable
        }
    }
}
