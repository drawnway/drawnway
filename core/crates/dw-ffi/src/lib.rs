//! The one surface other languages see.
//!
//! This crate adapts: it turns foreign values into core types, calls the core, and turns the
//! answer back. No decision about navigation is made here. Every type is a plain record or
//! enum, so the Kotlin and Swift sides stay free of logic too.

use std::sync::{Arc, Mutex, PoisonError};

use dw_app::{Effect, EffectId, EffectResult, Event, Input, Model, Settings, step};
use dw_geo::{Bearing, Kph, LatLng, Meters, Timestamp};
use dw_nav::RouteKind;
use dw_route::{DrawnFile, ManeuverKind, Modifier, Route, SegmentTable, infer_maneuvers};
use dw_voice::{Locale, Verbosity};

uniffi::setup_scaffolding!();

/// Why a call failed. The message is for logs; the kind is for the screen to choose its text.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum CoreError {
    #[error("the route file could not be read: {reason}")]
    BadRouteFile { reason: String },
    #[error("no route is loaded")]
    NoRoute,
    #[error("the core could not start: {reason}")]
    Startup { reason: String },
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Point {
    pub lat: f64,
    pub lng: f64,
}

/// A route that was loaded and is ready to follow.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteInfo {
    pub name: Option<String>,
    pub length_m: f64,
    pub maneuver_count: u32,
    /// The line to draw on the map. It crosses the interface once per route.
    pub geometry: Vec<Point>,
}

/// One reading from the device's location provider.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct LocationFix {
    pub lat: f64,
    pub lng: f64,
    pub accuracy_m: f64,
    pub speed_mps: Option<f64>,
    pub bearing_deg: Option<f64>,
    /// Milliseconds on the device's monotonic clock when the reading was taken.
    pub time_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Language {
    English,
    PortugueseBrazil,
    Spanish,
    ChineseSimplified,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Talk {
    Full,
    Less,
    AlertsOnly,
    Mute,
}

/// The picture for the turn banner.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Sign {
    Depart,
    Straight,
    UTurn,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    KeepLeft,
    KeepRight,
    Merge,
    Ramp,
    Exit,
    Roundabout,
    Arrive,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NextTurn {
    pub sign: Sign,
    /// The roundabout exit to take, counted from the entry, when the sign is a roundabout.
    pub roundabout_exit: Option<u8>,
    pub street: Option<String>,
    pub distance_m: f64,
}

/// What the driving screen shows.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct DriveState {
    pub position: Point,
    pub bearing_deg: f64,
    pub speed_kph: f64,
    pub remaining_m: f64,
    pub next: Option<NextTurn>,
    pub off_route: bool,
    pub confident: bool,
}

/// Something that happened once.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum CoreEvent {
    TripStarted,
    TripStopped,
    Arrived,
    LeftRoute,
    BackOnRoute,
    WrongWay,
}

/// Work the platform must do.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum CoreEffect {
    /// Say `text` with a voice for `language_tag`, then call `speech_finished` with this id.
    Speak {
        id: u64,
        text: String,
        language_tag: String,
    },
    /// Stop the utterance with this id, if it is still playing.
    StopSpeaking { id: u64 },
}

/// The answer to every call that can change something.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Update {
    pub events: Vec<CoreEvent>,
    /// To be started in this order.
    pub effects: Vec<CoreEffect>,
    /// Absent when no trip is running or its first position is not known yet.
    pub drive: Option<DriveState>,
}

struct State {
    model: Model,
    route: Option<Arc<Route>>,
}

/// The app core. One per process; every method is safe to call from any thread.
#[derive(uniffi::Object)]
pub struct Core {
    state: Mutex<State>,
}

impl std::fmt::Debug for Core {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Core").finish_non_exhaustive()
    }
}

#[uniffi::export]
impl Core {
    /// `language_tag` is what the device reports, such as `pt-BR`. The closest supported
    /// language is used.
    ///
    /// # Errors
    /// [`CoreError::Startup`] when the built-in prompt files cannot be loaded.
    #[uniffi::constructor]
    pub fn new(language_tag: &str) -> Result<Arc<Self>, CoreError> {
        let settings = Settings {
            locale: Some(Locale::negotiate(language_tag)),
            verbosity: Verbosity::Full,
        };
        let model = Model::new(settings).map_err(|error| CoreError::Startup {
            reason: error.to_string(),
        })?;
        Ok(Arc::new(Self {
            state: Mutex::new(State { model, route: None }),
        }))
    }

    /// Reads a GPX file and keeps its first line as the route to follow. Parsing is the slow
    /// part and runs before the core is locked, so position updates are never held up by it.
    /// Call it from a background thread.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when the file cannot be read or holds no line to follow.
    pub fn load_gpx(&self, bytes: &[u8]) -> Result<RouteInfo, CoreError> {
        let bad = |reason: String| CoreError::BadRouteFile { reason };
        let file = DrawnFile::from_gpx(bytes).map_err(|error| bad(error.to_string()))?;
        let drawn = file.lines.into_iter().next().ok_or(CoreError::NoRoute)?;
        let maneuvers = infer_maneuvers(&drawn.line);
        let route = Route::new(drawn.line, maneuvers, SegmentTable::default())
            .map_err(|error| bad(error.to_string()))?;
        let info = RouteInfo {
            name: drawn.name,
            length_m: route.line().length().get(),
            maneuver_count: u32::try_from(route.maneuvers().len()).unwrap_or(u32::MAX),
            geometry: route
                .line()
                .points()
                .iter()
                .map(|&point| point.into())
                .collect(),
        };
        // The previous route can be large: it is freed after the lock is released.
        let previous = self.lock().route.replace(Arc::new(route));
        drop(previous);
        Ok(info)
    }

    /// Starts following the loaded route.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] when no route was loaded.
    pub fn start_trip(&self, now_ms: u64) -> Result<Update, CoreError> {
        let mut state = self.lock();
        let route = state.route.clone().ok_or(CoreError::NoRoute)?;
        Ok(advance(
            &mut state,
            Input::StartTrip {
                route,
                kind: RouteKind::Drawn,
            },
            now_ms,
        ))
    }

    pub fn stop_trip(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::StopTrip, now_ms)
    }

    /// Feeds one position. A reading with impossible coordinates is ignored.
    pub fn location(&self, fix: LocationFix, now_ms: u64) -> Update {
        let mut state = self.lock();
        match LatLng::new(fix.lat, fix.lng) {
            Ok(position) => {
                let fix = dw_nav::Fix {
                    position,
                    accuracy: Meters::new(fix.accuracy_m),
                    speed: fix.speed_mps.map(Kph::from_meters_per_second),
                    bearing: fix
                        .bearing_deg
                        .filter(|degrees| degrees.is_finite())
                        .map(Bearing::new),
                    time_ms: fix.time_ms,
                };
                advance(&mut state, Input::Location(fix), now_ms)
            }
            Err(_) => update(&state.model, Vec::new(), Vec::new()),
        }
    }

    /// Reports the end of an utterance started by a `Speak` effect.
    pub fn speech_finished(&self, id: u64, succeeded: bool, now_ms: u64) -> Update {
        let result = if succeeded {
            EffectResult::SpeechDone
        } else {
            EffectResult::SpeechFailed
        };
        let input = Input::EffectResult {
            id: EffectId::from_raw(id),
            result,
        };
        advance(&mut self.lock(), input, now_ms)
    }

    pub fn set_language(&self, language: Language, now_ms: u64) -> Update {
        let locale = match language {
            Language::English => Locale::En,
            Language::PortugueseBrazil => Locale::PtBr,
            Language::Spanish => Locale::Es,
            Language::ChineseSimplified => Locale::ZhCn,
        };
        advance(&mut self.lock(), Input::SetLocale(locale), now_ms)
    }

    pub fn set_talk(&self, talk: Talk, now_ms: u64) -> Update {
        let verbosity = match talk {
            Talk::Full => Verbosity::Full,
            Talk::Less => Verbosity::Less,
            Talk::AlertsOnly => Verbosity::AlertsOnly,
            Talk::Mute => Verbosity::Mute,
        };
        advance(&mut self.lock(), Input::SetVerbosity(verbosity), now_ms)
    }
}

impl Core {
    /// A panic in another call must not take guidance down with it: the state is still the
    /// last consistent one the core wrote, so keep using it.
    fn lock(&self) -> std::sync::MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

fn advance(state: &mut State, input: Input, now_ms: u64) -> Update {
    let output = step(&mut state.model, input, Timestamp::new(now_ms, 0));
    let events = output.events.into_iter().map(CoreEvent::from).collect();
    let effects = output.effects.into_iter().map(CoreEffect::from).collect();
    update(&state.model, events, effects)
}

fn update(model: &Model, events: Vec<CoreEvent>, effects: Vec<CoreEffect>) -> Update {
    let drive = model.drive_view().map(|view| DriveState {
        position: view.position.into(),
        bearing_deg: view.bearing.degrees(),
        speed_kph: view.speed.get(),
        remaining_m: view.remaining.get(),
        next: view.next.map(|next| NextTurn {
            sign: sign_for(next.kind, next.modifier),
            roundabout_exit: match next.kind {
                ManeuverKind::Roundabout { exit } if exit > 0 => Some(exit),
                _ => None,
            },
            street: next.street,
            distance_m: next.distance.get(),
        }),
        off_route: view.off_route,
        confident: view.confident,
    });
    Update {
        events,
        effects,
        drive,
    }
}

fn sign_for(kind: ManeuverKind, modifier: Option<Modifier>) -> Sign {
    match kind {
        ManeuverKind::Depart => Sign::Depart,
        ManeuverKind::Continue => Sign::Straight,
        ManeuverKind::Turn => match modifier {
            Some(Modifier::UTurn) => Sign::UTurn,
            Some(Modifier::SharpLeft) => Sign::SharpLeft,
            Some(Modifier::Left) => Sign::Left,
            Some(Modifier::SlightLeft) => Sign::SlightLeft,
            Some(Modifier::SlightRight) => Sign::SlightRight,
            Some(Modifier::Right) => Sign::Right,
            Some(Modifier::SharpRight) => Sign::SharpRight,
            Some(Modifier::Straight) | None => Sign::Straight,
        },
        ManeuverKind::Fork => match modifier {
            Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => Sign::KeepLeft,
            Some(Modifier::SharpRight | Modifier::Right | Modifier::SlightRight) => Sign::KeepRight,
            Some(Modifier::UTurn | Modifier::Straight) | None => Sign::Straight,
        },
        ManeuverKind::Merge => Sign::Merge,
        ManeuverKind::OnRamp => Sign::Ramp,
        ManeuverKind::OffRamp => Sign::Exit,
        ManeuverKind::Roundabout { .. } => Sign::Roundabout,
        ManeuverKind::Arrive => Sign::Arrive,
    }
}

impl From<LatLng> for Point {
    fn from(point: LatLng) -> Self {
        Self {
            lat: point.lat(),
            lng: point.lng(),
        }
    }
}

impl From<Event> for CoreEvent {
    fn from(event: Event) -> Self {
        match event {
            Event::TripStarted => Self::TripStarted,
            Event::TripStopped => Self::TripStopped,
            Event::Arrived => Self::Arrived,
            Event::LeftRoute => Self::LeftRoute,
            Event::BackOnRoute => Self::BackOnRoute,
            Event::WrongWay => Self::WrongWay,
        }
    }
}

impl From<Effect> for CoreEffect {
    fn from(effect: Effect) -> Self {
        match effect {
            Effect::Speak { id, text, locale } => Self::Speak {
                id: id.get(),
                text,
                language_tag: locale.tag().to_owned(),
            },
            Effect::Cancel(id) => Self::StopSpeaking { id: id.get() },
        }
    }
}

#[cfg(test)]
mod tests {
    use std::fmt::Write as _;

    use super::*;

    /// A straight kilometer east, then a left turn and 300 m north, one point every 10 m.
    fn gpx() -> Vec<u8> {
        let degree = 111_195.0;
        let east = (0..=100).map(|step| (f64::from(step) * 10.0, 0.0));
        let north = (1..=30).map(|step| (1_000.0, f64::from(step) * 10.0));
        let mut points = String::new();
        for (east, north) in east.chain(north) {
            write!(
                points,
                r#"<trkpt lat="{}" lon="{}"/>"#,
                north / degree,
                east / degree
            )
            .unwrap();
        }
        format!("<gpx><trk><name>Test drive</name><trkseg>{points}</trkseg></trk></gpx>")
            .into_bytes()
    }

    #[test]
    fn a_route_is_loaded_driven_and_spoken_through_the_interface() {
        let core = Core::new("pt_BR").unwrap();
        assert!(matches!(core.start_trip(0), Err(CoreError::NoRoute)));

        let info = core.load_gpx(&gpx()).unwrap();
        assert_eq!(info.name.as_deref(), Some("Test drive"));
        assert!((info.length_m - 1_300.0).abs() < 1.0);
        assert_eq!(info.maneuver_count, 3);
        assert_eq!(info.geometry.len(), 131);

        let started = core.start_trip(0).unwrap();
        assert_eq!(started.events, vec![CoreEvent::TripStarted]);
        assert_eq!(started.drive, None);

        let degree = 111_195.0;
        let mut spoken = Vec::new();
        let mut events = Vec::new();
        let mut last_drive = None;
        for second in 0..=130_u32 {
            let meters = f64::from(second) * 10.0;
            let (east, north, bearing) = if meters <= 1_000.0 {
                (meters, 0.0, 90.0)
            } else {
                (1_000.0, meters - 1_000.0, 0.0)
            };
            let fix = LocationFix {
                lat: north / degree,
                lng: east / degree,
                accuracy_m: 5.0,
                speed_mps: Some(10.0),
                bearing_deg: Some(bearing),
                time_ms: u64::from(second) * 1_000,
            };
            let now_ms = u64::from(second) * 1_000;
            let mut pending = vec![core.location(fix, now_ms)];
            while let Some(update) = pending.pop() {
                events.extend(update.events);
                last_drive = update.drive.or(last_drive);
                for effect in update.effects {
                    if let CoreEffect::Speak {
                        id,
                        text,
                        language_tag,
                    } = effect
                    {
                        assert_eq!(language_tag, "pt-BR");
                        spoken.push(text);
                        // A platform that finishes every utterance at once.
                        pending.push(core.speech_finished(id, true, now_ms));
                    }
                }
            }
        }
        assert_eq!(
            spoken,
            vec![
                "Em 1 quilômetro, vire à esquerda",
                "Em 300 metros, vire à esquerda",
                "Vire à esquerda",
                "Em 300 metros, você chegará ao seu destino",
                "Você chegou ao seu destino",
            ]
        );
        assert_eq!(events, vec![CoreEvent::Arrived]);
        assert!(last_drive.is_some());
    }

    #[test]
    fn bad_input_is_an_error_or_is_ignored_and_never_a_panic() {
        let core = Core::new("xx").unwrap();
        assert!(matches!(
            core.load_gpx(b"not a route"),
            Err(CoreError::BadRouteFile { .. })
        ));
        assert!(matches!(
            core.load_gpx(b"<gpx/>"),
            Err(CoreError::BadRouteFile { .. })
        ));
        let nonsense = LocationFix {
            lat: f64::NAN,
            lng: 500.0,
            accuracy_m: f64::INFINITY,
            speed_mps: Some(f64::NAN),
            bearing_deg: Some(f64::NAN),
            time_ms: 0,
        };
        let update = core.location(nonsense, 0);
        assert_eq!(
            update,
            Update {
                events: vec![],
                effects: vec![],
                drive: None
            }
        );
        assert_eq!(core.speech_finished(42, true, 0).effects, vec![]);
        assert_eq!(core.stop_trip(0).events, vec![]);
    }
}
