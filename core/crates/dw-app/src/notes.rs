//! The notes a driver wrote on the route: which one is next, and when it is read out.

use dw_geo::{Kph, Meters};
use dw_route::LineNote;

/// How long before its place a note is read out, in seconds at the speed driven.
const LEAD_S: f64 = 10.0;
/// The least and the most room left between hearing a note and its place, in meters.
const LEAD_M: (f64, f64) = (60.0, 400.0);

/// The notes of the route under way, in the order they are driven past.
#[derive(Debug, Clone, Default)]
pub(crate) struct NotesAhead {
    notes: Vec<LineNote>,
    /// The first one neither read out nor passed.
    next: usize,
}

impl NotesAhead {
    pub(crate) fn new(notes: Vec<LineNote>) -> Self {
        Self { notes, next: 0 }
    }

    /// The notes still to be read out.
    pub(crate) fn left(&self) -> &[LineNote] {
        self.notes.get(self.next..).unwrap_or_default()
    }

    /// The note to read out at this place, if any. Each note is given once. One passed unheard,
    /// as when the trip starts after it, is skipped. While `busy` saying something else the note
    /// is kept for as long as its place is ahead.
    pub(crate) fn advance(&mut self, along: Meters, speed: Kph, busy: bool) -> Option<LineNote> {
        let (least, most) = LEAD_M;
        let lead = (speed.meters_per_second() * LEAD_S).clamp(least, most);
        while let Some(note) = self.notes.get(self.next) {
            let ahead = note.at.get() - along.get();
            if ahead > lead {
                return None;
            }
            if ahead >= 0.0 && busy {
                return None;
            }
            self.next += 1;
            if ahead >= 0.0 {
                return Some(note.clone());
            }
        }
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use dw_geo::LatLng;

    fn note(at: f64, text: &str) -> LineNote {
        LineNote {
            at: Meters::new(at),
            text: text.to_owned(),
            position: LatLng::new(0.0, 0.0).unwrap(),
            clip: None,
        }
    }

    #[test]
    fn a_note_is_read_once_when_near_and_never_after_its_place() {
        let mut notes = NotesAhead::new(vec![note(50.0, "passed"), note(500.0, "gate")]);
        let speed = Kph::new(36.0);
        assert_eq!(notes.advance(Meters::new(100.0), speed, false), None);
        // 10 m/s: a hundred meters before it.
        assert_eq!(notes.advance(Meters::new(399.0), speed, false), None);
        assert_eq!(
            notes
                .advance(Meters::new(401.0), speed, false)
                .map(|note| note.text),
            Some("gate".to_owned())
        );
        assert_eq!(notes.advance(Meters::new(402.0), speed, false), None);
    }

    #[test]
    fn a_standing_vehicle_still_hears_the_note_just_ahead() {
        let mut notes = NotesAhead::new(vec![note(50.0, "here")]);
        assert!(
            notes
                .advance(Meters::new(0.0), Kph::new(0.0), false)
                .is_some()
        );
    }

    #[test]
    fn a_note_waits_for_what_is_being_said() {
        let mut notes = NotesAhead::new(vec![note(50.0, "gate")]);
        let slow = Kph::new(10.0);
        assert_eq!(notes.advance(Meters::new(0.0), slow, true), None);
        assert_eq!(notes.left().len(), 1);
        assert!(notes.advance(Meters::new(20.0), slow, false).is_some());
        assert_eq!(notes.left(), []);
    }
}
