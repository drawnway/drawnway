//! What a route file holds besides its first line: other lines, and the notes of the driver.

use dw_app::{Input, step};
use dw_geo::{LatLng, Meters, Timestamp};
use dw_route::{DrawnFile, NoteVoice};

use crate::{Core, CoreError, Point, Sign, State};

/// One line of a file that holds several, to choose among.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Track {
    pub name: Option<String>,
    pub length_m: f64,
}

/// The lines of a route file when it holds more than one. Empty for a file with one line, which
/// opens with no question.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read.
#[uniffi::export]
pub fn route_tracks(bytes: &[u8]) -> Result<Vec<Track>, CoreError> {
    let file = DrawnFile::from_bytes(bytes)?;
    Ok(dw_route::tracks(&file)
        .into_iter()
        .map(|track| Track {
            name: track.name,
            length_m: track.length.get(),
        })
        .collect())
}

/// A route file with one line made of a file with several: the one at `index`, or with none all
/// of them joined in the order of the file.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read or has no such line.
#[uniffi::export]
pub fn route_of_tracks(bytes: &[u8], index: Option<u32>) -> Result<Vec<u8>, CoreError> {
    let file = DrawnFile::from_bytes(bytes)?;
    let file = match index {
        Some(index) => dw_route::one_track(file, usize::try_from(index).unwrap_or(usize::MAX))?,
        None => dw_route::joined_tracks(file)?,
    };
    Ok(dw_route::marked_gpx(&file, bytes)?.into_bytes())
}

/// A note the driver wrote on the route.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteNote {
    pub text: String,
    pub point: Point,
    /// How far along the route it is read out for, in meters.
    pub at_m: f64,
    /// The sound among [`route_note_sounds`] that says it in the voice of who wrote it.
    pub clip: Option<String>,
}

/// What a driver said for a note, as an MPEG-4 sound.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NoteSound {
    /// The name `CoreEffect::Speak` gives it among its clips.
    pub clip: String,
    pub audio: Vec<u8>,
}

/// The most bytes of sound one note may have.
#[uniffi::export]
#[must_use]
pub fn route_note_max_sound_bytes() -> u32 {
    u32::try_from(dw_route::MAX_NOTE_VOICE_BYTES).unwrap_or(u32::MAX)
}

/// The sounds of the notes in a route file. Empty for a file that cannot be read.
#[uniffi::export]
#[must_use]
pub fn route_note_sounds(bytes: &[u8]) -> Vec<NoteSound> {
    dw_route::line_notes(bytes)
        .into_iter()
        .filter_map(|note| note.voice)
        .map(|voice| NoteSound {
            clip: voice.clip(),
            audio: voice.audio().to_vec(),
        })
        .collect()
}

/// The longest a note may be, in characters.
#[uniffi::export]
#[must_use]
pub fn route_note_max_chars() -> u32 {
    u32::try_from(dw_route::MAX_LINE_NOTE_CHARS).unwrap_or(u32::MAX)
}

/// The route file with one more note, left on the pass `along` when that is known, heard as `sound` when there is one and read otherwise.
/// Absent for an empty text, a sound that is not one, or when it has all the notes it may have. The line keeps every point.
///
/// # Errors
/// [`CoreError::BadPlace`] when `at` is not on Earth, [`CoreError::BadRouteFile`] when the file
/// cannot be read.
#[uniffi::export]
pub fn with_route_note(
    bytes: &[u8],
    at: Point,
    text: &str,
    along: Option<NotePass>,
    sound: Option<Vec<u8>>,
) -> Result<Option<Vec<u8>>, CoreError> {
    let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
    let voice = match sound {
        Some(audio) => match NoteVoice::new(audio) {
            Some(voice) => Some(voice),
            None => return Ok(None),
        },
        None => None,
    };
    let along = along_in_file(bytes, along)?;
    Ok(dw_route::with_line_note(bytes, at, text, along, voice)?.map(String::into_bytes))
}

/// How far along the route as it is shown a note is. A route shown `backwards` runs against its
/// file, which counts from the other end.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct NotePass {
    pub at_m: f64,
    pub backwards: bool,
}

/// The pass as the file itself counts it.
fn along_in_file(bytes: &[u8], pass: Option<NotePass>) -> Result<Option<Meters>, CoreError> {
    let Some(pass) = pass.filter(|pass| pass.at_m.is_finite()) else {
        return Ok(None);
    };
    let at_m = if pass.backwards {
        let file = DrawnFile::from_bytes(bytes)?;
        let line = file.lines.first().ok_or(dw_route::RouteError::NoLine)?;
        // The two ways add up to the same length but for the rounding.
        (line.line.length().get() - pass.at_m).max(0.0)
    } else {
        pass.at_m
    };
    Ok((at_m >= 0.0).then(|| Meters::new(at_m)))
}

/// The route file without a note it has, of two alike the one on the pass `along`. Absent when it has no such note.
///
/// # Errors
/// As [`with_route_note`].
#[uniffi::export]
pub fn without_route_note(
    bytes: &[u8],
    at: Point,
    text: &str,
    along: Option<NotePass>,
) -> Result<Option<Vec<u8>>, CoreError> {
    let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
    let along = along_in_file(bytes, along)?;
    Ok(dw_route::without_line_note(bytes, at, text, along)?.map(String::into_bytes))
}

/// A junction to look at before leaving.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RehearsalStop {
    pub point: Point,
    /// The way the vehicle comes in, in degrees from north.
    pub heading_deg: f64,
    pub sign: Sign,
    /// How far along the route it is, in meters.
    pub at_m: f64,
    pub street: Option<String>,
}

/// How much of the road before a junction tells the way the vehicle comes in.
const APPROACH_M: f64 = 40.0;

impl State {
    /// Hands the notes of the loaded route to the trip that starts on it.
    pub(crate) fn follow_notes(&mut self, now_ms: u64) {
        // Nothing is said or shown from this alone.
        step(
            &mut self.model,
            Input::SetLineNotes(self.notes.clone()),
            Timestamp::new(now_ms),
        );
    }
}

#[uniffi::export]
impl Core {
    /// The junctions of the route of a `load` easiest to get wrong, a few at most, in the order
    /// they are driven. Needs no map and no network.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since.
    pub fn rehearsal(&self, load: u64) -> Result<Vec<RehearsalStop>, CoreError> {
        let route = self.route_of(load)?;
        let maneuvers = route.maneuvers();
        Ok(dw_route::rehearsal(maneuvers)
            .into_iter()
            .filter_map(|index| {
                let previous = index.checked_sub(1).and_then(|index| maneuvers.get(index));
                Some((
                    previous.map_or(0.0, |it| it.at.get()),
                    maneuvers.get(index)?,
                ))
            })
            .map(|(previous, maneuver)| {
                // Between two turns close together, the road that joins them is the way in.
                let between = f64::midpoint(previous, maneuver.at.get());
                let before = Meters::new((maneuver.at.get() - APPROACH_M).max(between));
                RehearsalStop {
                    point: route.line().point_at(maneuver.at).into(),
                    heading_deg: route.line().bearing_at(before).degrees(),
                    sign: dw_app::Sign::of(maneuver.kind, maneuver.modifier).into(),
                    at_m: maneuver.at.get(),
                    street: maneuver
                        .street
                        .as_ref()
                        .and_then(|street| street.name.clone()),
                }
            })
            .collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn core() -> std::sync::Arc<Core> {
        Core::new("en").unwrap()
    }

    const TWO: &[u8] = br#"<gpx version="1.1"><trk><name>A</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0.0005" lon="0.01"/><trkpt lat="0.0005" lon="0.02"/></trkseg></trk><trk><trkseg><trkpt lat="1" lon="0"/><trkpt lat="1" lon="0.01"/></trkseg></trk></gpx>"#;

    #[test]
    fn a_file_with_two_lines_opens_as_the_one_chosen() {
        assert_eq!(route_tracks(TWO).unwrap().len(), 2);
        let second = route_of_tracks(TWO, Some(1)).unwrap();
        assert_eq!(route_tracks(&second).unwrap(), []);
        assert!(route_of_tracks(TWO, Some(2)).is_err());
        assert!(route_of_tracks(TWO, None).is_ok());
    }

    #[test]
    fn the_sound_of_a_note_is_named_as_it_is_asked_for() {
        let at = Point { lat: 0.0, lng: 0.0 };
        let audio = b"\0\0\0\x18ftypM4A ".to_vec();
        let noted = with_route_note(TWO, at, "Gate", None, Some(audio.clone()));
        let noted = noted.unwrap().unwrap();
        let sounds = route_note_sounds(&noted);
        assert_eq!(sounds.len(), 1);
        assert_eq!(sounds[0].audio, audio);
        assert!(sounds[0].clip.starts_with("note-"));
        let loaded = core().load_route(&noted, false).unwrap();
        assert_eq!(loaded.notes[0].clip.as_ref(), Some(&sounds[0].clip));

        let no_sound = with_route_note(TWO, at, "Gate", None, Some(b"text".to_vec()));
        assert_eq!(no_sound.unwrap(), None);
        assert_eq!(route_note_sounds(b"nothing"), []);
    }

    /// A note the driver has yet to reach goes on when a stop or a way back changes the route.
    #[test]
    fn a_note_ahead_outlives_a_route_calculated_again() {
        const WAY: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.02"/></trkseg></trk></gpx>"#;
        let core = core();
        let at = Point {
            lat: 0.0,
            lng: 0.015,
        };
        let noted = with_route_note(WAY, at, "Gate", None, None)
            .unwrap()
            .unwrap();
        core.load_route(&noted, false).unwrap();
        core.start_trip(0).unwrap();
        core.load_route(WAY, false).unwrap();
        assert_eq!(core.lock().notes, []);
        core.follow_loaded_route(1_000, true).unwrap();
        let state = core.lock();
        assert_eq!(state.model.notes_left().len(), 1);
        assert_eq!(state.model.notes_left()[0].text, "Gate");
    }

    #[test]
    fn the_notes_stay_notes_when_the_file_is_written_as_gpx() {
        const WAY: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.02"/></trkseg></trk><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0.02" lon="0"/></trkseg></trk></gpx>"#;
        let at = Point {
            lat: 0.0,
            lng: 0.01,
        };
        let noted = with_route_note(WAY, at, "Gate", None, None)
            .unwrap()
            .unwrap();
        for file in [
            route_of_tracks(&noted, Some(0)).unwrap(),
            crate::route_as_gpx(&noted).unwrap(),
        ] {
            assert_eq!(dw_route::line_notes(&file).len(), 1);
        }
    }

    #[test]
    fn a_note_is_told_of_the_route_and_is_no_stop_on_it() {
        let core = core();
        let at = Point {
            lat: 0.0,
            lng: 0.005,
        };
        let noted = with_route_note(TWO, at, "Ask at the gate", None, None)
            .unwrap()
            .unwrap();
        let info = core.load_route(&noted, false).unwrap();
        assert_eq!(info.notes.len(), 1);
        assert!((info.notes[0].at_m - 556.0).abs() < 2.0);
        assert_eq!(info.stops, []);
        assert_eq!(info.places, []);
        let plain = without_route_note(&noted, at, "Ask at the gate", None)
            .unwrap()
            .unwrap();
        assert_eq!(core.load_route(&plain, false).unwrap().notes, []);
    }

    #[test]
    fn a_note_left_while_driving_backwards_stays_on_its_pass_both_ways() {
        const THERE_AND_BACK: &[u8] = br#"<gpx><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0" lon="0.02"/><trkpt lat="0" lon="0.01"/><trkpt lat="0" lon="0"/></trkseg></trk></gpx>"#;
        let core = core();
        let place = Point {
            lat: 0.0,
            lng: 0.005,
        };
        let length = 4_447.8;
        let pass = Some(NotePass {
            at_m: length / 8.0,
            backwards: true,
        });
        let noted = with_route_note(THERE_AND_BACK, place, "Gate", pass, None);
        let noted = noted.unwrap().unwrap();
        let at = |backwards| core.load_route(&noted, backwards).unwrap().notes[0].at_m;
        assert!((at(true) - length / 8.0).abs() < 1.0);
        assert!((at(false) - length * 7.0 / 8.0).abs() < 1.0);
    }

    #[test]
    fn two_turns_in_a_row_are_rehearsed() {
        let core = core();
        let load = core.load_route(TWO, false).unwrap().load;
        let stops = core.rehearsal(load).unwrap();
        assert_eq!(stops.len(), 1);
        assert_eq!(stops[0].sign, Sign::Right);
        // In from the south, over the 55 m between the two turns.
        assert!(stops[0].heading_deg < 1.0 || stops[0].heading_deg > 359.0);
    }

    #[test]
    fn the_way_into_a_turn_right_after_another_is_the_road_between_them() {
        const STEP: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/><trkpt lat="0.00018" lon="0.01"/><trkpt lat="0.00018" lon="0.02"/></trkseg></trk></gpx>"#;
        let core = core();
        let load = core.load_route(STEP, false).unwrap().load;
        let stops = core.rehearsal(load).unwrap();
        let turn = stops.last().unwrap();
        assert_eq!(turn.sign, Sign::Right);
        assert!(turn.heading_deg < 1.0 || turn.heading_deg > 359.0);
    }

    #[test]
    fn a_rehearsal_is_only_of_the_route_loaded() {
        let core = core();
        let load = core.load_route(TWO, false).unwrap().load;
        assert!(core.rehearsal(load + 1).is_err());
    }
}
