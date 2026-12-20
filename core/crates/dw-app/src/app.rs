use std::sync::Arc;

use dw_geo::Timestamp;
use dw_nav::{Fix, NavConfig, NavEngine, NavEvent, RouteKind, Stage, Trip};
use dw_route::Route;
use dw_voice::{
    Catalog, Cue, Locale, Prompt, Status, Verbosity, VoiceError, maneuver_prompt, status_prompt,
};

use crate::effect::{Effect, EffectId, EffectIds, EffectResult};
use crate::speech::SpeechQueue;
use crate::view::DriveView;

/// Everything that can happen to the app.
#[derive(Debug, Clone)]
pub enum Input {
    /// Start following a route. A trip in progress is replaced.
    StartTrip {
        route: Arc<Route>,
        kind: RouteKind,
    },
    StopTrip,
    Location(Fix),
    SetLocale(Locale),
    SetVerbosity(Verbosity),
    /// The platform's answer to an effect.
    EffectResult {
        id: EffectId,
        result: EffectResult,
    },
}

/// Something that happened once, which a screen state cannot express.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Event {
    TripStarted,
    TripStopped,
    Arrived,
    LeftRoute,
    BackOnRoute,
    WrongWay,
}

/// The result of one step.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Output {
    pub events: Vec<Event>,
    /// Work for the platform, in the order it must be started.
    pub effects: Vec<Effect>,
}

/// What the user chose.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Settings {
    pub locale: Option<Locale>,
    pub verbosity: Verbosity,
}

impl Settings {
    fn spoken_locale(self) -> Locale {
        self.locale.unwrap_or(Locale::En)
    }
}

/// The whole state of the app core.
#[derive(Debug)]
pub struct Model {
    catalog: Catalog,
    engine: NavEngine,
    settings: Settings,
    trip: Option<Trip>,
    speech: SpeechQueue,
    effect_ids: EffectIds,
    stale_results: u64,
    /// Reused between steps so that a position update allocates nothing here.
    nav_events: Vec<NavEvent>,
}

impl Model {
    /// # Errors
    /// [`VoiceError`] when the built-in prompt files cannot be loaded.
    pub fn new(settings: Settings) -> Result<Self, VoiceError> {
        Ok(Self {
            catalog: Catalog::new()?,
            engine: NavEngine::new(NavConfig::default()),
            settings,
            trip: None,
            speech: SpeechQueue::default(),
            effect_ids: EffectIds::default(),
            stale_results: 0,
            nav_events: Vec::new(),
        })
    }

    #[must_use]
    pub fn settings(&self) -> Settings {
        self.settings
    }

    /// The trip in progress, if any.
    #[must_use]
    pub fn trip(&self) -> Option<&Trip> {
        self.trip.as_ref()
    }

    /// What the driving screen shows, while a trip has a position.
    #[must_use]
    pub fn drive_view(&self) -> Option<DriveView> {
        self.trip.as_ref().and_then(DriveView::of)
    }

    /// How many answers arrived for effects that were no longer waiting for one. They are
    /// harmless, and a growing count points at a platform bug.
    #[must_use]
    pub fn stale_results(&self) -> u64 {
        self.stale_results
    }
}

/// Advances the app by one input. `now` is the only source of time.
pub fn step(model: &mut Model, input: Input, now: Timestamp) -> Output {
    let mut output = Output::default();
    match input {
        Input::StartTrip { route, kind } => {
            model.speech.clear(&mut output.effects);
            model.trip = Some(Trip::new(route, kind));
            output.events.push(Event::TripStarted);
        }
        Input::StopTrip => {
            if model.trip.take().is_some() {
                model.speech.clear(&mut output.effects);
                output.events.push(Event::TripStopped);
            }
        }
        Input::Location(fix) => on_location(model, &fix, now, &mut output),
        Input::SetLocale(locale) => model.settings.locale = Some(locale),
        Input::SetVerbosity(verbosity) => {
            model.settings.verbosity = verbosity;
            if matches!(verbosity, Verbosity::AlertsOnly | Verbosity::Mute) {
                model.speech.clear(&mut output.effects);
            }
        }
        Input::EffectResult { id, result } => {
            let known = match result {
                EffectResult::SpeechDone | EffectResult::SpeechFailed | EffectResult::Cancelled => {
                    model.speech.finished(
                        id,
                        now.mono_ms,
                        &mut model.effect_ids,
                        &mut output.effects,
                    )
                }
            };
            if !known {
                model.stale_results += 1;
            }
        }
    }
    output
}

fn on_location(model: &mut Model, fix: &Fix, now: Timestamp, output: &mut Output) {
    let Some(trip) = model.trip.as_mut() else {
        return;
    };
    let mut nav_events = std::mem::take(&mut model.nav_events);
    nav_events.clear();
    model.engine.update(trip, fix, &mut nav_events);

    let verbosity = model.settings.verbosity;
    let mut arrived = false;
    for event in &nav_events {
        let (prompt, app_event) = match *event {
            NavEvent::Announce {
                maneuver,
                stage,
                distance,
            } => {
                let cue = match stage {
                    Stage::Far => Cue::Far(distance),
                    Stage::Prepare => Cue::Prepare(distance),
                    Stage::Now => Cue::Now,
                };
                let prompt = trip
                    .route()
                    .maneuvers()
                    .get(maneuver)
                    .and_then(|maneuver| maneuver_prompt(maneuver, cue, verbosity));
                (prompt, None)
            }
            NavEvent::ManeuverPassed { .. } => (None, None),
            NavEvent::OffRoute { .. } => (
                status_prompt(Status::OffRoute, verbosity),
                Some(Event::LeftRoute),
            ),
            NavEvent::BackOnRoute => (
                status_prompt(Status::BackOnRoute, verbosity),
                Some(Event::BackOnRoute),
            ),
            NavEvent::WrongWay => (
                status_prompt(Status::WrongWay, verbosity),
                Some(Event::WrongWay),
            ),
            NavEvent::Arrived => {
                arrived = true;
                (
                    status_prompt(Status::Arrived, verbosity),
                    Some(Event::Arrived),
                )
            }
        };
        output.events.extend(app_event);
        if let Some(prompt) = prompt {
            speak(
                &model.catalog,
                &mut model.speech,
                &mut model.effect_ids,
                model.settings,
                &prompt,
                now,
                output,
            );
        }
    }
    model.nav_events = nav_events;
    if arrived {
        model.trip = None;
    }
}

fn speak(
    catalog: &Catalog,
    speech: &mut SpeechQueue,
    ids: &mut EffectIds,
    settings: Settings,
    prompt: &Prompt,
    now: Timestamp,
    output: &mut Output,
) {
    let locale = settings.spoken_locale();
    // A prompt that cannot be rendered is skipped: silence is better than a wrong sentence.
    if let Ok(text) = catalog.render(prompt, locale) {
        speech.say(
            text,
            locale,
            prompt.priority(),
            now.mono_ms,
            ids,
            &mut output.effects,
        );
    }
}
