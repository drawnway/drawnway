use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline, Seconds, Timestamp};
use dw_nav::{
    Confidence, Cursor, Deviation, Fix, MAX_MISSED_TURNS, NavConfig, NavEngine, NavEvent,
    RouteKind, Side, Stage, Trip, WayBackAsk, WayBackNext,
};
use dw_route::{
    CarpoolStretch, ClosedRoad, FloodStretch, LineNote, Maneuver, ManeuverKind, RoadLimits,
    RoadPoints, RoadRules, Route, SignStyle, SpeedLimitSource, WeatherAhead, road_here_request,
};
use dw_voice::{
    Catalog, Cue, Locale, Priority, Prompt, SpokenPrice, Status, Units, Verbosity, VoiceError,
    Whereabouts, alert_prompt, camera_prompt, maneuver_prompt, place_prompt, status_prompt,
    stretch_prompt, toll_prompt, weather_prompt, zone_prompt,
};

use crate::alert_sound::{AlertSound, QuietAlerts};
use crate::alerts::{CameraAhead, CameraKind, HazardAhead, HazardKind};
use crate::alerts::{CameraRule, RoadAlerts};
use crate::assist::{Assist, Assists, LowEmissionAhead, RulesAhead, TollAhead, dazzles};
use crate::clock::Clock;
use crate::closed::{Closed, Notice};
use crate::effect::{Effect, EffectId, EffectIds, EffectResult};
use crate::flood::FloodWarning;
use crate::flood_around::FloodsAround;
use crate::free::{FreeDrive, Thing};
use crate::kept::{KeptAhead, KeptStretch};
use crate::notes::NotesAhead;
use crate::own_alerts::{OwnAlert, OwnAlertAhead, OwnAlerts, own_prompt};
use crate::speech::{SpeechQueue, Topic, Turn, Utterance};
use crate::surface::RoughWarning;
use crate::track::DrivenTrack;
use crate::view::{DriveView, RoadLimit, Sign, TripSummary};
use crate::way_back::{Rejoining, WayBackMode};
use crate::weather::WeatherOnWay;
use crate::zones::{ZoneAhead, Zones};

/// Closer than this, a repeated instruction names no distance: it is "now".
const REPEAT_NOW_M: f64 = 40.0;

/// With no position for this long during a trip, the driver is told the signal is gone.
const SIGNAL_LIMIT_MS: u64 = 10_000;
/// With no position for this long, where the vehicle is starts being estimated. A receiver
/// gives one a second, and one late by a moment is no break.
const COAST_AFTER_MS: u64 = 2_000;
/// How often the estimate is moved on.
const COAST_EVERY_MS: u64 = 1_000;

/// How far under the speed that starts a warning the speed must fall for it to stop. A speed
/// that sits on the edge would warn and stop warning every few seconds without it.
const SPEED_HYSTERESIS_KPH: f64 = 3.0;

/// How far over the limit the driver may be before a warning, when they chose nothing.
pub const DEFAULT_SPEED_TOLERANCE_KPH: u8 = 3;

/// The most a driver can ask to be let over the limit, in km/h.
const MAX_SPEED_TOLERANCE_KPH: u8 = 30;
/// The same as a share of the limit, in percent.
const MAX_SPEED_TOLERANCE_PERCENT: u8 = 30;

/// The time at the wheel after which a break is suggested, unless the driver chose another.
pub const DEFAULT_BREAK_AFTER_MIN: u16 = 120;
/// A shorter time would nag, and a longer one would never be reached in a day of driving.
const BREAK_AFTER_RANGE_MIN: (u16, u16) = (30, 480);
/// A pause this long is a break: the time at the wheel starts over after it.
const BREAK_PAUSE_MS: u64 = 10 * 60_000;
/// At this speed or above the driver is taken to be driving, and not waiting somewhere.
const MOVING_KPH: f64 = 5.0;
const MINUTE_MS: u64 = 60_000;

/// The low sun is spoken of no more than this often.
const GLARE_REPEAT_MS: u64 = 30 * 60_000;

/// A driver who stays over the limit is told again this often.
const SPEED_REPEAT_MS: u64 = 120_000;

/// Everything that can happen to the app.
#[derive(Debug, Clone)]
pub enum Input {
    /// Start following a route. A trip in progress is replaced.
    StartTrip {
        route: Arc<Route>,
        kind: RouteKind,
    },
    /// Goes on along a route with a trip the app was closed on. A trip in progress is replaced.
    TakeUpTrip {
        route: Arc<Route>,
        kind: RouteKind,
    },
    /// Goes on with the trip under way along another route, as when a stop is left out.
    /// What was driven so far is kept. With no trip nothing happens.
    ChangeRoute {
        route: Arc<Route>,
        kind: RouteKind,
        /// It answers a request for a new route, made because the driver left the one before.
        rerouted: bool,
    },
    /// Start a trip straight to a place no road is known to reach. A trip in progress is
    /// replaced. The trip begins where the first position finds the driver.
    StartTripTo {
        place: LatLng,
        /// The trip is one taken up again after the app was closed: the way to here was
        /// driven unseen, so what is driven from here is not a whole way to keep.
        taken_up: bool,
    },
    /// Start a drive with no route: the positions are followed and what is ahead of the
    /// vehicle among the points of [`Input::SetAroundPoints`] is told of. A trip in progress is
    /// replaced. It ends only with [`Input::StopTrip`].
    StartFreeDrive,
    StopTrip,
    /// Stop guiding for a while without ending the trip: a stop for fuel or a detour the
    /// driver chose. Nothing is said and nothing is judged until [`Input::ResumeTrip`].
    PauseTrip,
    ResumeTrip,
    /// Say the next maneuver again, with the distance to it now.
    RepeatPrompt,
    /// Say the maneuver after the next one, with the distance to it now.
    SayWhatFollows,
    Location(Fix),
    SetLocale(Locale),
    /// The language of the recorded voice the driver chose, whose clips are then named in its
    /// word order. `None` names them for the language spoken.
    SetClipLocale(Option<Locale>),
    SetVerbosity(Verbosity),
    SetUnits(Units),
    /// The speed the driver wants to be warned above, in whole km/h. `None` turns it off.
    SetSpeedLimit(Option<u16>),
    /// How far over the limit the driver may be before the warning, in whole km/h.
    SetSpeedTolerance(u8),
    /// The same as a share of the limit, in percent. The larger of the two counts.
    SetSpeedTolerancePercent(u8),
    /// The notes the driver wrote on the route of the trip under way, in the order they are
    /// driven past. They last as long as the route does.
    SetLineNotes(Vec<LineNote>),
    /// The weather along the route of the trip under way, as last forecast, in meters along it.
    /// Only the dangerous kinds are told. It replaces what was known and lasts as long as the
    /// route does. Without a trip on a route it is dropped.
    SetWeatherAhead(Vec<WeatherAhead>),
    /// The stretches of the route of the trip under way that flood, only those where it rains
    /// hard, in meters along it. It replaces what was known and lasts as long as the route does.
    SetFloodsAhead(Vec<FloodStretch>),
    /// The turns the driver missed on earlier trips, to be told of from farther away. They
    /// replace those known before.
    SetMissedTurns(Vec<LatLng>),
    /// The time at the wheel after which a break is suggested, in minutes. None turns it off.
    SetBreakReminder(Option<u16>),
    /// What the map knows beside the route of the trip under way, such as its cameras. It
    /// lasts until the trip ends. Without a trip on a route it is dropped.
    SetRoadPoints(Arc<RoadPoints>),
    /// The path back to the route, as the road service gave it. It is followed as a leg of
    /// its own beside the route, which stays as it is, and dropped unless off the route.
    SetWayBack(Vec<LatLng>),
    /// The same, given to the second ask of [`Model::way_back_ask`], the one with a place.
    SetWayBackPast(Vec<LatLng>),
    /// The road service was asked for a way back, by [`Model::way_back_due`] or by a tap.
    WayBackAsked,
    /// The road service gave no way back: no network, an error or no road.
    WayBackFailed,
    /// What is done when the driver leaves the route.
    SetWayBackMode(WayBackMode),
    /// The driver is going to a charger, or no longer. Meanwhile leaving the line is not told.
    SetChargerStop(bool),
    /// The battery of an electric car will not take the driver to the end: they are told.
    SayChargeShort,
    /// The points of the area around `at`, for a drive with no route. Sent when
    /// [`Model::points_due`] asks. Without such a drive they are dropped.
    SetAroundPoints {
        points: Arc<RoadPoints>,
        at: LatLng,
    },
    /// The roads around the vehicle that close at some hours, on a drive with no route.
    /// `at` is the place they were read for, as [`Model::closed_due`] gave it.
    SetClosedAround {
        roads: Arc<Vec<ClosedRoad>>,
        at: LatLng,
    },
    /// What floods around the vehicle on a drive with no route, none while it does not rain hard
    /// there. `at` is the place it was looked for, as [`Model::floods_due`] gave it, or none to
    /// have it looked for again at once.
    SetFloodsAround {
        floods: Arc<FloodsAround>,
        at: Option<LatLng>,
    },
    /// Whether the driver is told of speed cameras.
    SetCameraAlerts(bool),
    /// Whether the driver is told of red light cameras.
    SetRedLightAlerts(bool),
    /// Whether the driver is told of average speed zones.
    SetZoneAlerts(bool),
    /// Whether the driver is told of speed bumps, of level crossings or of rough surfaces. The
    /// two kinds of rough surface share one switch.
    SetHazardAlerts(HazardKind, bool),
    /// The speed limits along the route of the trip under way. They last until the trip
    /// ends or takes another route. Without a trip on a route they are dropped.
    /// With the route they are of, which has what its junctions ask of the driver.
    SetRoadLimits {
        route: Arc<Route>,
        limits: Arc<RoadLimits>,
    },
    /// What of the limit of the road is shown.
    /// The limit of the road the vehicle is on, on a drive with no route: the answer to the last
    /// question of [`Model::ask_road_here`]. None when it is not known.
    SetLimitHere(Option<(u16, SpeedLimitSource)>),
    SetRoadLimitShown(RoadLimitShown),
    /// Warn above the limit on the signs of the road, also with no speed chosen.
    SetSignWarning(bool),
    /// The date and time now, as milliseconds since 1970 UTC, and how far the clock of the
    /// place is from UTC, in minutes. Limits of some hours and the low sun need it. Sent at
    /// the start of a trip and when the zone or the clock changes.
    SetClock {
        unix_ms: i64,
        utc_offset_min: i16,
    },
    /// The limits of some hours and the low emission zones along the route of the trip under
    /// way. Without a trip on a route they are dropped.
    SetRoadRules(Arc<RoadRules>),
    /// The stretches of the route of the trip under way with a problem that the driver drives
    /// anyway. An empty list says nothing more.
    SetKeptStretches(Arc<[KeptStretch]>),
    /// Whether one of the helps of [`Assists`] is wanted.
    SetAssist(Assist, bool),
    /// Whether a kind of road alert is said, and not only shown.
    SetAlertSound(AlertSound, bool),
    /// The driver closed a notice: it is not shown again while it lasts.
    CloseNotice(Notice),
    /// The marks the driver made, all of them: they replace those known before.
    SetOwnAlerts(Vec<OwnAlert>),
    /// Time passed and nothing else happened. Sent when the moment in [`Output::wake_at_ms`] comes.
    Tick,
    /// The platform's answer to an effect.
    EffectResult {
        id: EffectId,
        result: EffectResult,
    },
}

/// Something that happened once, which a screen state cannot express.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Event {
    /// A step failed, and the app started over without ending the trip, see [`Model::recover`].
    Recovered,
    TripStarted,
    TripStopped,
    TripPaused,
    TripResumed,
    /// The end of the route was reached. This ends the trip: no `TripStopped` follows and
    /// there is no drive view after it.
    Arrived,
    LeftRoute,
    BackOnRoute,
    WrongWay,
    /// No position has arrived for a while. The trip goes on, blind.
    SignalLost,
    SignalBack,
    /// The driver has been at the wheel for the time they chose: a break is suggested.
    BreakSuggested,
    /// The vehicle stood long enough to be the break that was suggested: it is asked no more.
    BreakTaken,
    /// The driver went over the speed limit in force.
    Speeding,
    /// A speed camera, or a stretch where speed is checked, is coming up.
    CameraAhead,
    /// A speed bump, a level crossing or a rough surface is coming up.
    HazardAhead,
    /// An average speed zone starts here.
    ZoneEntered,
    /// The average speed zone the driver was in is behind them.
    ZoneLeft,
    /// A low emission zone is coming up, or the trip is in one.
    LowEmissionAhead,
    /// A school zone is coming up, or the trip is in one.
    SchoolZoneAhead,
    /// A toll is coming up.
    TollAhead,
    /// The low sun is ahead.
    SunGlare,
    /// A hole, bump or camera the driver marked is coming up.
    OwnAlertAhead,
    /// The speed is back under where the warning starts: the limit plus the margin the driver
    /// chose, less a little so the warning does not flicker.
    SpeedOk,
}

/// The result of one step.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
#[must_use = "an effect that is dropped is a sentence the driver never hears"]
pub struct Output {
    pub events: Vec<Event>,
    /// Work for the platform, in the order it must be started.
    pub effects: Vec<Effect>,
    /// When to send [`Input::Tick`] if nothing else is sent before, on the clock of `now`.
    /// One moment at most: a later answer replaces it.
    pub wake_at_ms: Option<u64>,
}

/// What the user chose.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each is a switch of its own that the driver turns"
)]
pub struct Settings {
    pub locale: Option<Locale>,
    pub verbosity: Verbosity,
    pub units: Units,
    /// The speed the driver chose to be warned above, in km/h. The limit of the road takes
    /// its place once the map supplies one.
    pub speed_limit_kph: Option<u16>,
    /// How far over that speed the driver may be before the warning, in km/h.
    pub speed_tolerance_kph: u8,
    /// The same as a share of the limit, in percent. The larger of the two counts.
    pub speed_tolerance_percent: u8,
    /// After this many minutes at the wheel with no stop, a break is suggested. None for never.
    /// The time runs across trips, and a stop of ten minutes starts it over. The suggestion
    /// is spoken and reported as an event, so a muted voice still leaves it on the screen.
    pub break_after_min: Option<u16>,
    /// Whether the driver is told of speed cameras, where the law allows it.
    pub camera_alerts: bool,
    /// The same for red light cameras.
    pub red_light_alerts: bool,
    /// The same for average speed zones.
    pub zone_alerts: bool,
    /// The same for speed bumps.
    pub bump_alerts: bool,
    /// The same for level crossings.
    pub crossing_alerts: bool,
    /// The same for stretches of rough surface.
    pub rough_alerts: bool,
    /// Whether to warn, on a drive with no route, of a road ahead that is closed at this hour.
    pub closed_alerts: bool,
    /// Whether to warn of a place ahead that floods, while it rains hard there.
    pub flood_alerts: bool,
    /// What of the limit of the road is shown.
    pub road_limit: RoadLimitShown,
    /// Whether going over the signs of the road is warned of with no speed chosen.
    pub sign_warning: bool,
    /// What is done when the driver leaves the route.
    pub way_back: WayBackMode,
    /// Helps with a switch each, all on unless turned off.
    pub assists: Assists,
    /// The kinds of road alert shown and not said.
    pub quiet: QuietAlerts,
}

/// What of the limit of the road the driver wants to see.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum RoadLimitShown {
    Nothing,
    /// Only limits the map has.
    Signed,
    /// Also the default of the country where the map has no limit.
    #[default]
    SignedAndEstimated,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            locale: None,
            verbosity: Verbosity::default(),
            units: Units::default(),
            speed_limit_kph: None,
            speed_tolerance_kph: DEFAULT_SPEED_TOLERANCE_KPH,
            speed_tolerance_percent: 0,
            break_after_min: Some(DEFAULT_BREAK_AFTER_MIN),
            camera_alerts: true,
            red_light_alerts: true,
            zone_alerts: true,
            bump_alerts: true,
            crossing_alerts: true,
            rough_alerts: true,
            closed_alerts: true,
            flood_alerts: true,
            road_limit: RoadLimitShown::default(),
            sign_warning: false,
            way_back: WayBackMode::default(),
            assists: Assists::default(),
            quiet: QuietAlerts::default(),
        }
    }
}

impl Settings {
    fn wants(self, kind: CameraKind) -> bool {
        match kind {
            CameraKind::Speed => self.camera_alerts,
            CameraKind::RedLight => self.red_light_alerts,
        }
    }

    fn wants_near_cameras(self) -> bool {
        self.camera_alerts && self.assists.nearby_cameras
    }

    fn warns(self, kind: HazardKind) -> bool {
        match kind {
            HazardKind::SpeedBump => self.bump_alerts,
            HazardKind::LevelCrossing => self.crossing_alerts,
            HazardKind::Unpaved | HazardKind::RoughPaving => self.rough_alerts,
            HazardKind::ClosedRoad => self.closed_alerts,
            HazardKind::Flood => self.flood_alerts,
        }
    }

    fn set_warns(&mut self, kind: HazardKind, on: bool) {
        match kind {
            HazardKind::SpeedBump => self.bump_alerts = on,
            HazardKind::LevelCrossing => self.crossing_alerts = on,
            HazardKind::Unpaved | HazardKind::RoughPaving => self.rough_alerts = on,
            HazardKind::ClosedRoad => self.closed_alerts = on,
            HazardKind::Flood => self.flood_alerts = on,
        }
    }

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
    /// The cameras, bumps and crossings along the route of the trip, once the map has told
    /// of them.
    alerts: Option<RoadAlerts>,
    /// The average speed zones along the same route.
    zones: Zones,
    /// The notices the driver closed and is not shown again while they last.
    closed: Closed,
    /// To be said once nothing else is: what waits behind another sentence may never be heard.
    when_quiet: Option<Status>,
    /// The limits of some hours, the low emission zones and the tolls along the same route.
    rules: RulesAhead,
    kept: KeptAhead,
    /// The date and time, once told.
    clock: Option<Clock>,
    /// When the low sun was last spoken of.
    glare_told_ms: Option<u64>,
    /// The signs of the country the map points are of.
    sign_style: Option<SignStyle>,
    /// The countries of the same points.
    countries: Vec<String>,
    /// The speed limits along the same route.
    road_limits: Option<Arc<RoadLimits>>,
    /// Which rough stretch the driver was told of. It outlives a new set of limits for the
    /// same route, so nothing is said twice.
    rough: RoughWarning,
    floods: FloodWarning,
    /// What the driver wrote on the same route.
    notes: NotesAhead,
    weather: WeatherOnWay,
    own: OwnAlerts,
    /// The turns missed on earlier trips.
    missed: Arc<[LatLng]>,
    /// The turn the driver missed when they last left the route, until it is asked for.
    missed_now: Option<LatLng>,
    /// The place of a trip straight to it that waits for its first position.
    heading_to: Option<LatLng>,
    /// The drive with no route under way. There is no trip then.
    free: Option<FreeDrive>,
    /// When the last position of the trip arrived, or when the trip started.
    last_position_ms: u64,
    /// Since when the driver has been at the wheel without a break, or without being told.
    driving_since_ms: u64,
    /// When the vehicle was last seen moving, to tell a break from a short stop. It outlives
    /// a trip: a new destination is not a rest.
    moved_at_ms: Option<u64>,
    /// When a break was suggested, until one is seen: a rest after it is told to the screen,
    /// which may still be asking for it.
    break_asked_ms: Option<u64>,
    signal_lost: bool,
    /// When the last position too vague to use arrived, forgotten once it is old. With the
    /// signal lost it tells a weak one from none at all.
    vague_at_ms: Option<u64>,
    /// The requests for a way back on this trip.
    rejoining: Rejoining,
    /// When the estimate of where the vehicle is has to be moved on, while one is under way.
    coast_at_ms: Option<u64>,
    /// The driver asked for silence until they resume. Positions are not followed meanwhile.
    paused: bool,
    speeding: bool,
    /// The speed camera ahead not said yet, as the driver is within its limit: whether it is
    /// one near the route.
    unsaid_camera: Option<bool>,
    /// When the driver was last told they are over the limit.
    speed_warned_ms: u64,
    /// Up to when the time over the chosen speed has been counted.
    speed_counted_ms: u64,
    /// How long this trip has been driven over the chosen speed.
    over_limit_ms: u64,
    /// What the last trip came to, until the next one starts.
    summary: Option<TripSummary>,
    /// The way driven on a trip straight to a place, until the next trip starts. A trip on a
    /// route has its line already.
    driven: DrivenTrack,
    speech: SpeechQueue,
    effect_ids: EffectIds,
    stale_results: u64,
    unrendered_prompts: u64,
    clip_locale: Option<Locale>,
    /// Reused between steps, so a position update that says nothing allocates nothing.
    nav_events: Vec<NavEvent>,
}

impl Model {
    /// The turn the driver missed when they last left the route. Given once.
    pub fn take_missed_turn(&mut self) -> Option<LatLng> {
        self.missed_now.take()
    }

    /// # Errors
    /// [`VoiceError`] when the built-in prompt files cannot be loaded.
    pub fn new(settings: Settings) -> Result<Self, VoiceError> {
        Ok(Self {
            catalog: Catalog::new()?,
            engine: NavEngine::new(NavConfig {
                place_marks_m: place_marks(settings.units),
                ..NavConfig::default()
            }),
            settings,
            trip: None,
            alerts: None,
            zones: Zones::default(),
            closed: Closed::default(),
            when_quiet: None,
            rules: RulesAhead::default(),
            kept: KeptAhead::default(),
            clock: None,
            glare_told_ms: None,
            sign_style: None,
            countries: Vec::new(),
            road_limits: None,
            rough: RoughWarning::default(),
            floods: FloodWarning::default(),
            notes: NotesAhead::default(),
            weather: WeatherOnWay::default(),
            own: OwnAlerts::default(),
            missed: Arc::from([]),
            missed_now: None,
            heading_to: None,
            free: None,
            last_position_ms: 0,
            driving_since_ms: 0,
            moved_at_ms: None,
            break_asked_ms: None,
            paused: false,
            signal_lost: false,
            vague_at_ms: None,
            rejoining: Rejoining::default(),
            coast_at_ms: None,
            speeding: false,
            unsaid_camera: None,
            speed_warned_ms: 0,
            speed_counted_ms: 0,
            over_limit_ms: 0,
            summary: None,
            speech: SpeechQueue::default(),
            effect_ids: EffectIds::default(),
            stale_results: 0,
            unrendered_prompts: 0,
            clip_locale: None,
            nav_events: Vec::new(),
            driven: DrivenTrack::default(),
        })
    }

    /// How long the trip has been driven over the chosen speed, as far as it is counted.
    fn over_limit(&self) -> Seconds {
        #[expect(
            clippy::cast_precision_loss,
            reason = "a trip lasts far less than 2^53 ms"
        )]
        let ms = self.over_limit_ms as f64;
        Seconds::new(ms / 1_000.0)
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
        let mut view = self.whole_view()?;
        self.closed.hide(&mut view);
        Some(view)
    }

    /// The mark of the driver's own coming up.
    #[must_use]
    pub fn own_alert_ahead(&self) -> Option<OwnAlertAhead> {
        self.own.ahead()
    }

    /// The view with the closed notices still in it.
    fn whole_view(&self) -> Option<DriveView> {
        if let Some(free) = &self.free {
            let mut view = free.view(self.speeding, !self.signal_lost)?;
            view.sign_style = self.sign_style;
            view.road_limit = self
                .estimates_shown()
                .and_then(|estimates| free.road_limit(estimates));
            view.sun_glare = free
                .course()
                .is_some_and(|course| self.sun_ahead(view.position, course, view.speed));
            return Some(view);
        }
        let mut view = self.trip.as_ref().and_then(DriveView::of)?;
        self.look_past_next(&mut view);
        view.confident &= !self.signal_lost;
        view.speeding = self.speeding;
        view.camera = self.camera_ahead().filter(|_| !view.off_route);
        view.hazard = self.hazard_ahead().filter(|_| !view.off_route);
        view.zone = self.zone_ahead().filter(|_| !view.off_route);
        view.road_limit = self.road_limit().filter(|_| !view.off_route);
        view.low_emission = self.low_emission_ahead().filter(|_| !view.off_route);
        view.school = self.school_ahead().filter(|_| !view.off_route);
        view.toll = self.toll_ahead().filter(|_| !view.off_route);
        view.carpool = self.carpool_here().filter(|_| !view.off_route);
        view.in_tunnel = !view.off_route && self.in_tunnel(view.remaining);
        view.sun_glare = !view.off_route
            && !view.in_tunnel
            && view.confident
            && self.sun_ahead(view.position, view.bearing, view.speed);
        view.sign_style = self.sign_style;
        view.ahead = self.trip.as_ref().and_then(|trip| self.engine.ahead(trip));
        Some(view)
    }

    /// Adds to the next maneuver the one right after it, and whether its junction is one where
    /// a wrong road is easily taken.
    fn look_past_next(&self, view: &mut DriveView) {
        let (Some(trip), Some(next)) = (self.trip.as_ref(), view.next.as_mut()) else {
            return;
        };
        let Some(cursor) = trip.cursor() else { return };
        if let Some(ahead) = trip.way_back_next() {
            // The junctions known are those of the route, so nothing is said of these.
            next.then = match ahead {
                WayBackNext::Turn { index, .. } => self
                    .engine
                    .follows_in(
                        trip.way_back_turns(),
                        index,
                        cursor.speed.meters_per_second(),
                    )
                    .and_then(|index| trip.way_back_turns().get(index))
                    .map(|turn| Sign::of(turn.kind, turn.modifier)),
                WayBackNext::Join { .. } => None,
            };
            return;
        }
        let maneuvers = trip.route().maneuvers();
        next.then = self
            .engine
            .follows(trip, cursor.next_maneuver, cursor.speed.meters_per_second())
            .and_then(|index| maneuvers.get(index))
            .map(|maneuver| Sign::of(maneuver.kind, maneuver.modifier));
        next.after = self
            .engine
            .run_after(trip, cursor.next_maneuver)
            .iter()
            .map(|maneuver| Sign::of(maneuver.kind, maneuver.modifier))
            .collect();
        next.tricky = self
            .road_limits
            .as_ref()
            .zip(maneuvers.get(cursor.next_maneuver))
            .and_then(|(limits, maneuver)| limits.is_decision(maneuver.at));
    }

    fn camera_ahead(&self) -> Option<CameraAhead> {
        let along = self.trip.as_ref()?.cursor()?.along;
        let settings = self.settings;
        self.alerts.as_ref()?.ahead(
            along,
            |kind| settings.wants(kind),
            settings.wants_near_cameras(),
        )
    }

    /// By what is left of the route, which the estimate made without a position counts down too.
    fn in_tunnel(&self, remaining: Meters) -> bool {
        let (Some(limits), Some(trip)) = (self.road_limits.as_deref(), self.trip.as_ref()) else {
            return false;
        };
        let along = trip.route().line().length().get() - remaining.get();
        limits.in_tunnel(Meters::new(along))
    }

    fn carpool_here(&self) -> Option<CarpoolStretch> {
        let trip = self.trip.as_ref()?;
        self.rules.carpool(trip.cursor()?.along)
    }

    fn low_emission_ahead(&self) -> Option<LowEmissionAhead> {
        let along = self.trip.as_ref()?.cursor()?.along;
        self.rules
            .low_emission(along)
            .filter(|_| self.settings.assists.low_emission)
    }

    fn school_ahead(&self) -> Option<Meters> {
        let along = self.trip.as_ref()?.cursor()?.along;
        self.rules
            .school(along)
            .filter(|_| self.settings.assists.schools)
    }

    fn toll_ahead(&self) -> Option<TollAhead> {
        let along = self.trip.as_ref()?.cursor()?.along;
        self.rules
            .toll(along)
            .filter(|_| self.settings.assists.tolls)
    }

    fn sun_ahead(&self, position: LatLng, heading: Bearing, speed: Kph) -> bool {
        let now = self.last_position_ms;
        self.settings.assists.sun_glare
            && self
                .clock
                .is_some_and(|clock| dazzles(position, heading, speed, clock.unix_ms(now)))
    }

    /// The limit of this hour at `along`, as of the last position.
    fn timed_limit(&self, along: Meters) -> Option<u16> {
        let (weekday, minute) = self.clock?.local(self.last_position_ms);
        self.rules
            .timed_kph(along, weekday, minute)
            .filter(|_| self.settings.assists.timed_limits)
    }

    fn hazard_ahead(&self) -> Option<HazardAhead> {
        let along = self.trip.as_ref()?.cursor()?.along;
        let settings = self.settings;
        let point = self
            .alerts
            .as_ref()
            .and_then(|alerts| alerts.hazard_ahead(along, |kind| settings.warns(kind)));
        let rough = self
            .road_limits
            .as_deref()
            .and_then(|limits| self.rough.ahead(limits, along))
            .filter(|hazard| settings.warns(hazard.kind));
        let flood = self
            .floods
            .hazard_ahead(along)
            .filter(|hazard| settings.warns(hazard.kind));
        point
            .into_iter()
            .chain(rough)
            .chain(flood)
            .min_by(|a, b| a.distance.get().total_cmp(&b.distance.get()))
    }

    /// The notes of the route under way still to be read out. None once the trip is over.
    #[must_use]
    pub fn notes_left(&self) -> &[LineNote] {
        match self.trip {
            Some(_) => self.notes.left(),
            None => &[],
        }
    }

    fn zone_ahead(&self) -> Option<ZoneAhead> {
        self.zones.current().filter(|_| self.settings.zone_alerts)
    }

    /// The limit the speed is held against: the one on the signs of the road where the map has
    /// it, else the speed the driver chose. A driver who asked for neither warning is not warned.
    fn limit_judged(&self) -> Option<f64> {
        let chosen = self.settings.speed_limit_kph.map(f64::from);
        if chosen.is_none() && !self.settings.sign_warning {
            return None;
        }
        self.signed_limit().map(f64::from).or(chosen)
    }

    /// The limit on the signs of the road here, in km/h, never an estimate.
    fn signed_limit(&self) -> Option<u16> {
        if let Some(free) = &self.free {
            return Some(free.road_limit(false)?.kph);
        }
        let along = cursor_on_route(self)?.along;
        let timed = self.timed_limit(along);
        timed.or_else(|| Some(self.road_limits.as_ref()?.at(along, false)?.kph))
    }

    /// Whether a camera is only shown for now: the driver is within its limit, or within that
    /// of the road where the map has none for the camera. With no limit known it is said.
    fn within_limit_of(&self, camera: &CameraAhead) -> bool {
        if camera.kind != CameraKind::Speed || !self.settings.assists.cameras_only_over {
            return false;
        }
        let speed = match &self.free {
            Some(free) => free.speed(),
            None => cursor_on_route(self).map(|cursor| cursor.speed),
        };
        let limit = camera.enforced_kph.or_else(|| self.signed_limit());
        speed
            .zip(limit)
            .is_some_and(|(speed, limit)| speed.get() <= f64::from(limit))
    }

    /// Whether an estimated limit is shown too. None when the driver wants no limit shown.
    const fn estimates_shown(&self) -> Option<bool> {
        match self.settings.road_limit {
            RoadLimitShown::Nothing => None,
            RoadLimitShown::Signed => Some(false),
            RoadLimitShown::SignedAndEstimated => Some(true),
        }
    }

    fn road_limit(&self) -> Option<RoadLimit> {
        let estimates = self.estimates_shown()?;
        // The signs beside the route say nothing of the road a driver off it is on.
        let along = cursor_on_route(self)?.along;
        if let Some(kph) = self.timed_limit(along) {
            return Some(RoadLimit {
                kph,
                estimated: false,
            });
        }
        let stretch = self.road_limits.as_ref()?.at(along, estimates)?;
        Some(RoadLimit {
            kph: stretch.kph,
            estimated: stretch.source == SpeedLimitSource::Default,
        })
    }

    /// Where [`Input::SetAroundPoints`] is wanted for, on a drive with no route.
    #[must_use]
    pub fn points_due(&self) -> Option<LatLng> {
        self.free.as_ref().and_then(FreeDrive::points_due)
    }

    /// Where [`Input::SetClosedAround`] is wanted for, on a drive with no route. None when the
    /// driver is not to be told of closed roads.
    #[must_use]
    pub fn closed_due(&self) -> Option<LatLng> {
        let free = self.free.as_ref().filter(|_| self.settings.closed_alerts)?;
        free.closed_due()
    }

    /// Where [`Input::SetFloodsAround`] is wanted for, on a drive with no route. None when the
    /// driver is not to be told of such places.
    #[must_use]
    pub fn floods_due(&self) -> Option<LatLng> {
        let free = self.free.as_ref().filter(|_| self.settings.flood_alerts)?;
        free.floods_due()
    }

    /// What to ask the router on the device about the road the vehicle is on, on a drive with no
    /// route. None while the last answer serves, and when no limit is shown or warned of.
    pub fn ask_road_here(&mut self) -> Option<String> {
        let wanted = self.estimates_shown().is_some()
            || self.settings.speed_limit_kph.is_some()
            || self.settings.sign_warning;
        let free = self.free.as_mut().filter(|_| wanted)?;
        free.road.ask().map(road_here_request)
    }

    /// The trip of a driver who is off the route with no way back to it.
    fn needs_way_back(&self) -> Option<&Trip> {
        self.trip.as_ref().filter(|trip| {
            !self.paused
                && trip.kind() != RouteKind::Direct
                && trip.deviation() == Deviation::OffRoute
                && !trip.has_way_back()
        })
    }

    /// What to ask the road service for a way back. The point to join at is remembered, for
    /// the answer. None while paused, on the route, and with no line to go back to.
    /// With a place, it is joined past it: see [`Trip::way_back_loops`].
    pub fn way_back_ask(&mut self, past: Option<Meters>) -> Option<WayBackAsk> {
        let paused = self.paused;
        self.trip
            .as_mut()
            .filter(|_| !paused)
            .and_then(|trip| trip.way_back_ask_past(past))
    }

    /// The driver sees that the road ahead is closed: the place, for requests to keep off it.
    /// None when there is no road ahead to speak of. See [`Trip::mark_closed`].
    pub fn mark_closed(&mut self, further: Meters) -> Option<LatLng> {
        self.trip.as_mut()?.mark_closed(further)
    }

    /// Whether the road service is to be asked now for a way back: a path to the line of a
    /// drawn route, or a new route through the stops left when [`Self::reroutes`].
    /// Answered with [`Input::WayBackAsked`].
    #[must_use]
    pub const fn way_back_due(&self) -> bool {
        self.rejoining.is_due()
    }

    /// Whether the driver is offered to ask for a way back.
    #[must_use]
    pub fn way_back_offered(&self) -> bool {
        self.needs_way_back().is_some() && self.rejoining.offers(self.settings.way_back)
    }

    /// Whether the route under way was calculated, and is so calculated again when the driver
    /// leaves it. A line that was drawn or brought in never is.
    #[must_use]
    pub fn reroutes(&self) -> bool {
        self.trip
            .as_ref()
            .is_some_and(|trip| trip.kind() == RouteKind::Calculated)
    }

    /// Whether a driver leaving the route now gets another one with no tap.
    fn recalculates_at_once(&self, now: Timestamp) -> bool {
        self.reroutes()
            && !self.signal_lost
            && self.settings.way_back == WayBackMode::Automatic
            && self.rejoining.may_ask(now.mono_ms)
    }

    /// Whether the trip is paused by the driver.
    #[must_use]
    pub fn is_paused(&self) -> bool {
        self.active() && self.paused
    }

    /// Whether a trip is under way, one that still waits for its first position included.
    const fn active(&self) -> bool {
        self.trip.is_some() || self.heading_to.is_some() || self.free.is_some()
    }

    /// What the last trip came to. Absent before the first trip ends and while one runs.
    #[must_use]
    pub fn summary(&self) -> Option<TripSummary> {
        self.summary
    }

    /// The way driven on the last trip straight to a place, as a route file to follow again.
    /// Absent while a trip runs, after a trip on a route, when the vehicle hardly moved and
    /// when a stretch of the way was not seen: a pause that moved the vehicle, or a long time
    /// with no signal.
    #[must_use]
    pub fn driven_gpx(&self) -> Option<String> {
        if self.active() {
            return None;
        }
        self.driven.to_gpx()
    }

    /// The stretches seen of a way [`Self::driven_gpx`] cannot give because part of it was not
    /// seen. Empty in every other case.
    #[must_use]
    pub fn driven_parts(&self) -> Vec<Vec<LatLng>> {
        if self.active() {
            return Vec::new();
        }
        self.driven.parts()
    }

    /// The way driven up to now, also while the trip runs, for the shell to keep in case the
    /// app is closed under it.
    #[must_use]
    pub fn driven_so_far(&self) -> Vec<Vec<LatLng>> {
        self.driven.stretches()
    }

    /// Whether [`Self::driven_gpx`] has a way to give.
    #[must_use]
    pub fn has_driven_way(&self) -> bool {
        !self.active() && self.driven.is_whole()
    }

    /// Whether the signal is lost with positions still arriving, all too vague to use: the
    /// receiver works, and a better view of the sky is what it needs.
    #[must_use]
    pub const fn signal_is_weak(&self) -> bool {
        self.signal_lost && self.vague_at_ms.is_some()
    }

    /// When [`Input::Tick`] is next due, if nothing else is sent before.
    #[must_use]
    pub fn wake_at_ms(&self) -> Option<u64> {
        if !self.active() || self.paused {
            return None;
        }
        // With the signal lost, what is left to wait for is a weak one going too.
        let since = if self.signal_lost {
            self.vague_at_ms
        } else {
            Some(self.last_position_ms)
        };
        let signal = since.map(|since| since.saturating_add(SIGNAL_LIMIT_MS));
        match (signal, self.coast_at_ms) {
            (Some(signal), Some(coast)) => Some(signal.min(coast)),
            (signal, coast) => signal.or(coast),
        }
    }

    /// How many answers arrived for effects that were no longer waiting for one. They are
    /// harmless, and a growing count points at a platform bug.
    #[must_use]
    pub fn stale_results(&self) -> u64 {
        self.stale_results
    }

    /// How many prompts were skipped because their sentence could not be built. Anything
    /// above zero is a defect in a prompt file.
    #[must_use]
    pub fn unrendered_prompts(&self) -> u64 {
        self.unrendered_prompts
    }
}

impl Model {
    /// Starts over after a step that failed half way, when nothing it was changing can be
    /// trusted. What the driver chose stays, and a trip goes on from the place it had got to. With
    /// `anew`, for when that failed too, the place is found from the next position instead. What
    /// was beside the route is to be handed over again.
    ///
    /// # Errors
    /// [`VoiceError`] when the built-in prompt files cannot be loaded.
    pub fn recover(&mut self, anew: bool, now: Timestamp) -> Result<Output, VoiceError> {
        let mut output = Output::default();
        let fresh = Self::new(self.settings)?;
        let mut broken = std::mem::replace(self, fresh);
        // The shell may still be speaking for the one before.
        broken.speech.clear(&mut output.effects);
        self.effect_ids = broken.effect_ids;
        self.stale_results = broken.stale_results;
        self.unrendered_prompts = broken.unrendered_prompts;
        self.clip_locale = broken.clip_locale;
        self.clock = broken.clock;
        self.missed = broken.missed;
        self.own = broken.own;
        if let Some(before) = broken.trip {
            let mut trip = Trip::new(Arc::clone(before.route()), before.kind()).taken_up();
            trip.carry_from(&before);
            if !anew {
                trip.go_on_from(&before);
            }
            begin(self, Some(trip), None, now, &mut output);
        } else if broken.heading_to.is_some() || broken.free.is_some() {
            begin(self, None, broken.heading_to, now, &mut output);
            self.free = broken.free.map(|_| FreeDrive::default());
        } else {
            self.summary = broken.summary;
        }
        self.driven = broken.driven;
        self.driven.break_off();
        self.driving_since_ms = broken.driving_since_ms;
        self.moved_at_ms = broken.moved_at_ms;
        self.over_limit_ms = broken.over_limit_ms;
        self.paused = broken.paused;
        output.events = vec![Event::Recovered];
        Ok(output)
    }

    /// What was timed is of other words now.
    fn forget_timed_sentence(&mut self) {
        if let Some(trip) = self.trip.as_mut() {
            trip.forget_sentence();
        }
    }
}

/// Advances the app by one input. `now` is the only source of time.
#[expect(
    clippy::too_many_lines,
    reason = "an arm for each input, so that the compiler finds one that is forgotten"
)]
pub fn step(model: &mut Model, input: Input, now: Timestamp) -> Output {
    let mut output = Output::default();
    match input {
        Input::StartTrip { route, kind } => {
            begin(model, Some(Trip::new(route, kind)), None, now, &mut output);
        }
        Input::TakeUpTrip { route, kind } => {
            let trip = Trip::new(route, kind).taken_up();
            begin(model, Some(trip), None, now, &mut output);
        }
        Input::ChangeRoute {
            route,
            kind,
            rerouted,
        } => change_route(model, (route, kind), rerouted, now, &mut output),
        Input::StartTripTo { place, taken_up } => {
            begin(model, None, Some(place), now, &mut output);
            if taken_up {
                model.driven.break_off();
            }
            // No turn will be announced on the way to such a place. Said once, so that the
            // silence that follows is not taken for a fault.
            if let Some(prompt) = status_prompt(Status::NoRoadKnown, model.settings.verbosity) {
                say(model, &prompt, now, &mut output);
            }
        }
        Input::StartFreeDrive => {
            begin(model, None, None, now, &mut output);
            model.free = Some(FreeDrive::default());
        }
        Input::StopTrip => stop(model, now, &mut output),
        Input::PauseTrip => pause(model, now, &mut output),
        Input::ResumeTrip => resume(model, now, &mut output),
        Input::RepeatPrompt => say_maneuver(model, 0, now, &mut output),
        Input::SayWhatFollows => say_maneuver(model, 1, now, &mut output),
        Input::Location(fix) => on_location(model, &fix, now, &mut output),
        Input::SetLocale(locale) => {
            model.settings.locale = Some(locale);
            model.forget_timed_sentence();
        }
        Input::SetVerbosity(verbosity) => set_verbosity(model, verbosity, &mut output),
        Input::SetClipLocale(locale) => model.clip_locale = locale,
        Input::SetUnits(units) => change_units(model, units, now, &mut output),
        // The speed now is judged again after each choice of what to be warned of about it.
        Input::SetSpeedTolerance(kph) => {
            model.settings.speed_tolerance_kph = kph.min(MAX_SPEED_TOLERANCE_KPH);
            judge_speed(model, now, &mut output);
        }
        Input::SetSpeedTolerancePercent(percent) => {
            model.settings.speed_tolerance_percent = percent.min(MAX_SPEED_TOLERANCE_PERCENT);
            judge_speed(model, now, &mut output);
        }
        Input::SetSignWarning(on) => {
            model.settings.sign_warning = on;
            judge_speed(model, now, &mut output);
        }
        Input::SetSpeedLimit(limit) => {
            model.settings.speed_limit_kph = limit;
            judge_speed(model, now, &mut output);
        }
        Input::SetMissedTurns(mut places) => {
            places.truncate(MAX_MISSED_TURNS);
            model.missed = places.into();
        }
        Input::SetLineNotes(notes) => model.notes = NotesAhead::new(notes),
        Input::SetWeatherAhead(found) => take_weather(model, &found),
        Input::SetFloodsAhead(found) => take_floods(model, &found),
        Input::SetBreakReminder(minutes) => set_break_reminder(model, minutes),
        Input::SetRoadPoints(points) => take_road_points(model, &points),
        Input::SetWayBack(path) => take_way_back(model, path, false, now, &mut output),
        Input::SetWayBackPast(path) => take_way_back(model, path, true, now, &mut output),
        Input::WayBackAsked => model.rejoining.asked(now.mono_ms),
        Input::WayBackFailed => {
            let needed = model.needs_way_back().is_some();
            model.rejoining.failed(needed);
        }
        Input::SetWayBackMode(mode) => model.settings.way_back = mode,
        Input::SetChargerStop(on) => {
            model.rejoining.set_to_charger(on);
            // It leads to where the driver was going before.
            if let Some(trip) = model.trip.as_mut() {
                trip.drop_way_back();
            }
        }
        Input::SayChargeShort => {
            model.when_quiet = Some(Status::ChargeShort);
            say_when_quiet(model, now, &mut output);
        }
        Input::SetAroundPoints { points, at } => {
            if let Some(free) = model.free.as_mut() {
                model.sign_style = SignStyle::shared(&points.countries);
                model.countries.clone_from(&points.countries);
                free.set_points(points, at);
            }
        }
        Input::SetClosedAround { roads, at } => {
            if let Some(free) = model.free.as_mut() {
                free.set_closed(roads, at);
            }
        }
        Input::SetFloodsAround { floods, at } => {
            if let Some(free) = model.free.as_mut() {
                free.set_floods(floods, at);
            }
        }
        Input::SetCameraAlerts(on) => model.settings.camera_alerts = on,
        Input::SetRedLightAlerts(on) => model.settings.red_light_alerts = on,
        Input::SetZoneAlerts(on) => model.settings.zone_alerts = on,
        Input::SetHazardAlerts(kind, on) => model.settings.set_warns(kind, on),
        Input::SetRoadLimits { route, limits } => take_road_limits(model, route, limits),
        Input::SetLimitHere(limit) => take_limit_here(model, limit),
        Input::SetRoadLimitShown(shown) => model.settings.road_limit = shown,
        Input::SetOwnAlerts(points) => model.own.set(points),
        Input::Tick => tick(model, now, &mut output),
        Input::SetClock {
            unix_ms,
            utc_offset_min,
        } => model.clock = Some(Clock::new(unix_ms, utc_offset_min, now.mono_ms)),
        Input::SetRoadRules(rules) => take_road_rules(model, rules),
        Input::SetKeptStretches(stretches) => model.kept.take(stretches),
        Input::SetAssist(assist, on) => model.settings.assists.set(assist, on),
        Input::SetAlertSound(kind, said) => model.settings.quiet.set(kind, said),
        Input::CloseNotice(notice) => {
            if let Some(view) = model.whole_view() {
                model.closed.close(notice, &view, now.mono_ms);
            }
        }
        Input::EffectResult { id, result } => effect_ended(model, id, result, now, &mut output),
    }
    watch_way_back(model, now, &mut output);
    follow_closed(model, now);
    output.wake_at_ms = model.wake_at_ms();
    output
}

/// Says what was left for a quiet moment, once.
fn say_when_quiet(model: &mut Model, now: Timestamp, output: &mut Output) {
    if !model.active() {
        model.when_quiet = None;
    }
    if model.speech.is_busy(now.mono_ms) {
        return;
    }
    if let Some(prompt) = model
        .when_quiet
        .take()
        .and_then(|status| alert_prompt(status, model.settings.verbosity))
    {
        say(model, &prompt, now, output);
    }
}

fn set_verbosity(model: &mut Model, verbosity: Verbosity, output: &mut Output) {
    model.settings.verbosity = verbosity;
    if matches!(verbosity, Verbosity::AlertsOnly | Verbosity::Mute) {
        model.speech.clear(&mut output.effects);
    }
    model.forget_timed_sentence();
}

/// Forgets the closed notices of what is now behind the driver.
fn follow_closed(model: &mut Model, now: Timestamp) {
    // With none closed the view is not put together for nothing.
    if !model.closed.is_empty()
        && let Some(view) = model.whole_view()
    {
        model.closed.follow(&view, now.mono_ms);
    }
}

fn stop(model: &mut Model, now: Timestamp, output: &mut Output) {
    // Arrival ends the trip before its final prompt has necessarily finished.
    model.speech.clear(&mut output.effects);
    model.paused = false;
    let waited = model.heading_to.take().is_some();
    count_over_limit(model, now);
    if let Some(free) = model.free.take() {
        stop_free(model, &free);
        output.events.push(Event::TripStopped);
    } else if let Some(trip) = model.trip.take() {
        model.summary = Some(TripSummary::of(&trip, None, model.over_limit()));
        output.events.push(Event::TripStopped);
    } else if waited {
        // Stopped before any position came: a trip all the same, with nothing driven.
        model.summary = Some(TripSummary::NOTHING_DRIVEN);
        output.events.push(Event::TripStopped);
    }
}

/// Time passed with nothing else happening: a signal may be gone.
fn tick(model: &mut Model, now: Timestamp, output: &mut Output) {
    let silent_ms = now.mono_ms.saturating_sub(model.last_position_ms);
    let watching = model.active() && !model.paused && !model.signal_lost;
    model.vague_at_ms = model
        .vague_at_ms
        .filter(|&at| now.mono_ms.saturating_sub(at) < SIGNAL_LIMIT_MS);
    if watching && silent_ms >= SIGNAL_LIMIT_MS {
        model.signal_lost = true;
        // Where the vehicle went meanwhile is not known to the way that is kept.
        model.driven.lose_sight();
        // The speed shown is no longer the speed driven. What was driven over the
        // chosen speed up to here is counted first, or a stop would find nothing.
        count_over_limit(model, now);
        model.speeding = false;
        model.unsaid_camera = None;
        if let Some(trip) = model.trip.as_mut() {
            trip.forget_last_fix();
        }
        if let Some(free) = model.free.as_mut() {
            free.lose_sight();
        }
        output.events.push(Event::SignalLost);
    }
    coast(model, now, silent_ms);
}

/// Places what the map knows along the route of the trip. A trip straight to a place has
/// no route to place it on.
fn take_road_points(model: &mut Model, points: &RoadPoints) {
    let route = model
        .trip
        .as_ref()
        .filter(|trip| trip.kind() != RouteKind::Direct)
        .map(Trip::route);
    model.sign_style = route.and_then(|_| SignStyle::shared(&points.countries));
    model.countries = route.map_or_else(Vec::new, |_| points.countries.clone());
    let before = model.alerts.take();
    model.alerts = route.map(|route| {
        let mut alerts = RoadAlerts::on_route(route, points);
        // A route change drops the alerts, so those still here are of this route.
        if let Some(before) = &before {
            alerts.carry_on(before);
        }
        alerts
    });
    model.zones = route.map_or_else(Zones::default, |route| {
        let mut zones = Zones::on_route(route, points);
        zones.carry_on(&model.zones);
        zones
    });
    if let Some(trip) = model
        .trip
        .as_mut()
        .filter(|t| t.kind() != RouteKind::Direct)
    {
        trip.learn_lights(&points.signals);
    }
}

/// Keeps the places that flood on the route of the trip. A trip straight to a place has none.
fn take_floods(model: &mut Model, found: &[FloodStretch]) {
    let on_route = model
        .trip
        .as_ref()
        .is_some_and(|trip| trip.kind() != RouteKind::Direct);
    if on_route {
        model.floods.take(found);
    }
}

/// Keeps the forecast for the route of the trip. A trip straight to a place has none.
fn take_weather(model: &mut Model, found: &[WeatherAhead]) {
    let on_route = model
        .trip
        .as_ref()
        .is_some_and(|trip| trip.kind() != RouteKind::Direct);
    if on_route {
        model.weather.take(found);
    }
}

fn set_break_reminder(model: &mut Model, minutes: Option<u16>) {
    let (least, most) = BREAK_AFTER_RANGE_MIN;
    model.settings.break_after_min = minutes.map(|minutes| minutes.clamp(least, most));
}

fn take_way_back(
    model: &mut Model,
    path: Vec<LatLng>,
    past: bool,
    now: Timestamp,
    output: &mut Output,
) {
    // One asked for a route that is no longer under the trip is nobody's.
    if !model.rejoining.is_waiting() {
        return;
    }
    let paused = model.paused;
    let taken = model.trip.as_mut().filter(|_| !paused).is_some_and(|trip| {
        if past {
            trip.take_way_back_past(path)
        } else {
            trip.take_way_back(path)
        }
    });
    if !taken {
        let needed = model.needs_way_back().is_some();
        model.rejoining.failed(needed);
    } else if model.rejoining.answered()
        && let Some(prompt) = leaving_prompt(Status::GuidingBack, model.settings)
    {
        model.rejoining.heard();
        say(model, &prompt, now, output);
    }
}

/// What to say of leaving the route or coming back to it, unless the driver turned that off.
fn leaving_prompt(status: Status, settings: Settings) -> Option<Prompt> {
    status_prompt(status, settings.verbosity).filter(|_| settings.assists.leaving_said)
}

/// Works out whether a way back is to be asked for, and tells a driver who waited for one
/// too long that they left the route.
fn watch_way_back(model: &mut Model, now: Timestamp, output: &mut Output) {
    let needed = model.needs_way_back().is_some();
    if !needed {
        model.rejoining.hush();
    } else if model.rejoining.tell_left(now.mono_ms)
        && let Some(prompt) = leaving_prompt(Status::OffRoute, model.settings)
    {
        model.rejoining.heard();
        say(model, &prompt, now, output);
    }
    // With no signal the place to ask from is not known.
    let known = needed && !model.signal_lost;
    let mode = model.settings.way_back;
    model.rejoining.judge(now.mono_ms, known, mode);
}

/// Takes the answer of the platform to an effect.
fn effect_ended(
    model: &mut Model,
    id: EffectId,
    result: EffectResult,
    now: Timestamp,
    output: &mut Output,
) {
    let known = match result {
        EffectResult::SpeechDone | EffectResult::SpeechFailed | EffectResult::Cancelled => {
            speech_ended(model, id, now, &mut output.effects)
        }
    };
    if !known {
        model.stale_results += 1;
    }
}

/// Keeps what holds on stretches of the route of the trip. A trip straight to a place has
/// no route.
fn take_road_rules(model: &mut Model, rules: Arc<RoadRules>) {
    let on_route = model
        .trip
        .as_ref()
        .is_some_and(|trip| trip.kind() != RouteKind::Direct);
    if on_route {
        model.rules.take(rules);
    }
}

fn take_limit_here(model: &mut Model, limit: Option<(u16, SpeedLimitSource)>) {
    if let Some(free) = model.free.as_mut() {
        free.road.take(limit);
    }
}

/// Keeps the limits for a trip along a route, and tells its junctions from here on. A trip
/// straight to a place has none.
fn take_road_limits(model: &mut Model, route: Arc<Route>, limits: Arc<RoadLimits>) {
    let engine = model.engine;
    let on_route = model
        .trip
        .as_mut()
        .filter(|trip| trip.kind() != RouteKind::Direct);
    let speech = &mut model.speech;
    model.road_limits = on_route.map(|trip| {
        // The sentence that waits is about a place in the list, and is made again when its turn
        // comes. With another junction before it, its maneuver has another place.
        let kept = speech.renumber(|index| trip.retold(index, &route));
        engine.retell(trip, route);
        if !kept {
            trip.announce_again();
        }
        trip.learn_limits(Arc::clone(&limits));
        limits
    });
}

/// Moves on the estimate of where the vehicle is, while no position comes.
fn coast(model: &mut Model, now: Timestamp, silent_ms: u64) {
    if !model.active() || model.paused || silent_ms < COAST_AFTER_MS {
        return;
    }
    let engine = model.engine;
    let moving = model
        .trip
        .as_mut()
        .is_some_and(|trip| engine.coast(trip, silent_ms));
    model.coast_at_ms = moving.then(|| now.mono_ms.saturating_add(COAST_EVERY_MS));
}

fn pause(model: &mut Model, now: Timestamp, output: &mut Output) {
    if model.active() && !model.paused {
        model.paused = true;
        model.coast_at_ms = None;
        if let Some(trip) = model.trip.as_mut() {
            trip.end_estimate();
        }
        if let Some(free) = model.free.as_mut() {
            free.lose_sight();
        }
        model.driven.lose_sight();
        // Counted before it is forgotten: the time since the last position was driven too.
        count_over_limit(model, now);
        model.speeding = false;
        model.unsaid_camera = None;
        model.speech.clear(&mut output.effects);
        output.events.push(Event::TripPaused);
    }
}

/// Takes a paused trip up again.
fn resume(model: &mut Model, now: Timestamp, output: &mut Output) {
    if model.active() && model.paused {
        model.paused = false;
        if let Some(trip) = model.trip.as_mut() {
            // The vehicle may be anywhere by now: the next position is judged on its
            // own, and the wait for it starts here.
            trip.forget_last_fix();
            // The pause dropped what was being said, so the next turn is announced again.
            trip.rearm_announcement();
        }
        if model.signal_lost {
            // The wait for a position starts over, and whoever heard the signal was
            // lost hears that too.
            model.signal_lost = false;
            output.events.push(Event::SignalBack);
        }
        model.last_position_ms = now.mono_ms;
        output.events.push(Event::TripResumed);
    }
}

/// Starts a trip, in place of the one in progress: one along a route, or one that waits for
/// the first position to know where it begins.
fn begin(
    model: &mut Model,
    trip: Option<Trip>,
    heading_to: Option<LatLng>,
    now: Timestamp,
    output: &mut Output,
) {
    model.speech.clear(&mut output.effects);
    model.closed = Closed::default();
    model.trip = trip;
    model.alerts = None;
    model.zones = Zones::default();
    model.rules = RulesAhead::default();
    model.sign_style = None;
    model.countries.clear();
    model.road_limits = None;
    model.rough = RoughWarning::default();
    model.floods = FloodWarning::default();
    model.kept = KeptAhead::default();
    model.when_quiet = None;
    model.notes = NotesAhead::default();
    model.weather = WeatherOnWay::default();
    model.heading_to = heading_to;
    model.own.restart();
    model.free = None;
    model.summary = None;
    model.driven.clear();
    model.signal_lost = false;
    model.vague_at_ms = None;
    model.rejoining = Rejoining::default();
    model.coast_at_ms = None;
    model.paused = false;
    model.speeding = false;
    model.unsaid_camera = None;
    model.break_asked_ms = None;
    model.over_limit_ms = 0;
    model.speed_counted_ms = now.mono_ms;
    model.last_position_ms = now.mono_ms;
    output.events.push(Event::TripStarted);
}

fn change_units(model: &mut Model, units: Units, now: Timestamp, output: &mut Output) {
    if model.settings.units == units {
        return;
    }
    model.settings.units = units;
    model.engine.set_place_marks(place_marks(units));
    change_spoken_units(model, now, output);
}

fn change_route(
    model: &mut Model,
    (route, kind): (Arc<Route>, RouteKind),
    rerouted: bool,
    now: Timestamp,
    output: &mut Output,
) {
    let Some(before) = model.trip.as_ref() else {
        return;
    };
    let mut trip = Trip::new(route, kind);
    trip.carry_from(before);
    let along = before.cursor().map(|cursor| cursor.along);
    let lines = (before.route().line(), trip.route().line());
    let floods = model.floods.for_next_route(lines.0, lines.1);
    // What was being said, and what was beside the road, belong to the route left behind.
    if model
        .rejoining
        .route_changed(now.mono_ms, trip.driven().get(), rerouted)
    {
        // That the driver left the route may still be being said, and is said to its end.
        model
            .speech
            .drop_maneuvers(now.mono_ms, &mut model.effect_ids, &mut output.effects);
    } else {
        model.speech.clear(&mut output.effects);
    }
    model.alerts = None;
    model.zones = Zones::default();
    model.rules = model.rules.for_next_route(along);
    model.sign_style = None;
    model.countries.clear();
    model.road_limits = None;
    model.rough = RoughWarning::default();
    model.floods = floods;
    model.kept = KeptAhead::default();
    model.notes = NotesAhead::default();
    model.weather = model.weather.for_next_route(along);
    model.coast_at_ms = None;
    model.trip = Some(trip);
}

/// The trip straight to a place, from where the driver was found. A driver found on the
/// very point is taken to be a step away, so that the trip exists and ends as any other.
fn trip_to(from: LatLng, place: LatLng) -> Option<Trip> {
    let from = if from == place {
        place.destination(Bearing::new(0.0), Meters::new(1.0))
    } else {
        from
    };
    let line = Polyline::new(vec![from, place]).ok()?;
    Some(Trip::new(Arc::new(Route::bare(line)), RouteKind::Direct))
}

/// The distances at which a trip to a place says how far the place is: round numbers in the
/// units the driver hears. In miles: a tenth, a quarter, a half, one and three.
const fn place_marks(units: Units) -> [f64; 5] {
    match units {
        Units::Metric => [200.0, 500.0, 1_000.0, 2_000.0, 5_000.0],
        Units::Imperial => [160.934, 402.336, 804.672, 1_609.344, 4_828.032],
    }
}

fn on_location(model: &mut Model, fix: &Fix, now: Timestamp, output: &mut Output) {
    // The trip begins at the first position good enough to be believed, as any other fix.
    let believed = model.engine.config().believes(fix.accuracy);
    if !believed {
        model.vague_at_ms = Some(now.mono_ms);
    }
    if model.free.is_some() {
        if believed && !model.paused {
            on_free_location(model, fix, now, output);
        }
        return;
    }
    if believed && let Some(place) = model.heading_to.take() {
        model.trip = trip_to(fix.position, place);
        if model.trip.is_none() {
            // No line could be drawn from this position. The trip waits for the next one.
            model.heading_to = Some(place);
        }
    }
    time_next_turn(model);
    let Some(trip) = model.trip.as_mut().filter(|_| !model.paused) else {
        return;
    };
    let mut nav_events = std::mem::take(&mut model.nav_events);
    nav_events.clear();
    trip.know_missed(&model.missed);
    if !model.engine.update(trip, fix, &mut nav_events) {
        // A position the engine refused says nothing about where the driver is: the wait
        // for a usable one goes on, and the speed is not judged again from the old one.
        model.nav_events = nav_events;
        return;
    }
    model.last_position_ms = now.mono_ms;
    model.coast_at_ms = Some(now.mono_ms.saturating_add(COAST_AFTER_MS));
    let direct = trip.kind() == RouteKind::Direct;
    if direct {
        // Unknown, the speed is taken for that of a moving vehicle: the step and the accuracy
        // still keep a short drift out.
        let slowest = model.engine.config().min_heading_speed_mps;
        let moving = fix
            .speed
            .is_none_or(|speed| speed.meters_per_second() >= slowest);
        model.driven.record(fix.position, fix.accuracy, moving);
    }
    if model.signal_lost {
        model.signal_lost = false;
        output.events.push(Event::SignalBack);
    }

    // What each thing means is read off the trip first, so that saying it can use the model.
    let settings = model.settings;
    let engine = model.engine;
    let reactions: Vec<_> = nav_events
        .iter()
        .map(|&event| react(&engine, trip, event, settings))
        .collect();
    tell(model, &nav_events, reactions, now, output);
    if nav_events.contains(&NavEvent::Arrived) {
        if direct {
            model.driven.finish(fix.position);
        }
        count_over_limit(model, now);
        let over = model.over_limit();
        model.summary = model
            .trip
            .take()
            .map(|trip| TripSummary::of(&trip, Some(fix.position), over));
    }
    model.nav_events = nav_events;
    judge_speed(model, now, output);
    watch_road(model, now, output);
    watch_own(model, now, output);
    watch_surface(model, now, output);
    watch_floods(model, now, output);
    watch_notes(model, now, output);
    watch_schools(model, now, output);
    watch_low_emission(model, now, output);
    watch_kept(model, now, output);
    watch_weather(model, now, output);
    say_when_quiet(model, now, output);
    watch_tolls(model, now, output);
    watch_sun(model, now, output);
    suggest_break(model, now, output);
}

/// Tells the screen and the driver what the engine reported, in the order it happened.
/// `reactions` holds what each of the `events` means.
fn tell(
    model: &mut Model,
    events: &[NavEvent],
    reactions: Vec<(Option<Prompt>, Option<Event>)>,
    now: Timestamp,
    output: &mut Output,
) {
    for (event, (mut prompt, app_event)) in events.iter().zip(reactions) {
        output.events.extend(app_event);
        // The maneuver is made. What waits may be about a later one, which the driver asked for.
        match *event {
            NavEvent::ManeuverPassed { index } => {
                model.speech.forget_maneuvers_to(Turn::Route(index));
            }
            NavEvent::WayBackTurnPassed { index } => {
                model.speech.forget_maneuvers_to(Turn::WayBack(index));
            }
            NavEvent::WayBackIgnored => {
                model.speech.forget_maneuver();
            }
            _ => {}
        }
        // Whether another route is asked for at once is known only before this leaving is counted.
        if matches!(event, NavEvent::OffRoute { .. }) && model.recalculates_at_once(now) {
            prompt = leaving_prompt(Status::Recalculating, model.settings);
        }
        if !tell_line(model, event, now) {
            continue;
        }
        // The place is reached: a turn still waiting to be said is about the way up to it.
        // One that is still ahead is made again with the next position.
        if matches!(event, NavEvent::Arrived | NavEvent::StopReached)
            && model.speech.forget_maneuver()
            && let Some(trip) = model.trip.as_mut()
        {
            trip.announce_again();
        }
        if let Some(prompt) = prompt {
            if matches!(event, NavEvent::OffRoute { .. }) {
                model.rejoining.heard();
            }
            let topic = match *event {
                NavEvent::Announce { maneuver, .. } => Topic::Maneuver(Turn::Route(maneuver)),
                NavEvent::AnnounceWayBack { maneuver, .. } => {
                    Topic::Maneuver(Turn::WayBack(maneuver))
                }
                NavEvent::Arrived | NavEvent::StopReached => Topic::Reached,
                _ => Topic::Other,
            };
            say_about(model, &prompt, topic, now, output);
        }
    }
}

/// Keeps count of leaving the line and coming back. False when nothing is to be said of it
/// now. A turn still waiting to be said is of the way the driver was on, and goes.
fn tell_line(model: &mut Model, event: &NavEvent, now: Timestamp) -> bool {
    match event {
        NavEvent::OffRoute { rejoin_at, .. } => {
            model.missed_now = model
                .trip
                .as_ref()
                .and_then(|trip| trip.turn_missed_at(*rejoin_at));
            let leads = !model.reroutes() && model.settings.way_back == WayBackMode::Automatic;
            let driven = model.trip.as_ref().map_or(0.0, |trip| trip.driven().get());
            if model.speech.forget_maneuver()
                && let Some(trip) = model.trip.as_mut()
            {
                trip.announce_again();
            }
            !model.rejoining.left(now.mono_ms, driven, leads)
        }
        NavEvent::BackOnRoute => {
            model.speech.forget_maneuver();
            let driven = model.trip.as_ref().map_or(0.0, |trip| trip.driven().get());
            model.rejoining.back(driven)
        }
        NavEvent::WayBackIgnored => {
            model.rejoining.ignored();
            true
        }
        _ => true,
    }
}

/// Where the driver is on the route. Off it nothing is said: the road ahead on the line is not
/// the one the driver is on.
fn cursor_on_route(model: &Model) -> Option<Cursor> {
    model
        .trip
        .as_ref()
        .filter(|trip| trip.deviation() != Deviation::OffRoute)
        .and_then(Trip::cursor)
        .copied()
}

fn tell_hazard(
    model: &mut Model,
    kind: HazardKind,
    spoken: bool,
    now: Timestamp,
    output: &mut Output,
) -> bool {
    let settings = model.settings;
    if !settings.warns(kind) {
        return false;
    }
    output.events.push(Event::HazardAhead);
    spoken
        && alert_prompt(kind.status(), settings.verbosity)
            .is_some_and(|prompt| say(model, &prompt, now, output))
}

/// Tells the driver of the next rough stretch once, before it starts.
fn watch_surface(model: &mut Model, now: Timestamp, output: &mut Output) {
    let Some(cursor) = cursor_on_route(model) else {
        return;
    };
    // With the switch off nothing is marked as told, so a stretch ahead is told when it goes on.
    let kind = model
        .road_limits
        .as_deref()
        .filter(|_| model.settings.rough_alerts)
        .and_then(|limits| model.rough.advance(limits, cursor.along, cursor.speed));
    let Some((kind, length)) = kind else {
        return;
    };
    output.events.push(Event::HazardAhead);
    let settings = model.settings;
    if let Some(prompt) = stretch_prompt(kind.status(), length, settings.verbosity, settings.units)
    {
        say(model, &prompt, now, output);
    }
}

/// Tells the driver of the places ahead that flood, while it rains hard there.
fn watch_floods(model: &mut Model, now: Timestamp, output: &mut Output) {
    // With the switch off nothing is marked as told, so a place ahead is told when it goes on.
    let Some(cursor) = cursor_on_route(model).filter(|_| model.settings.flood_alerts) else {
        return;
    };
    let Some((alert, length)) = model.floods.advance(cursor.along, cursor.speed) else {
        return;
    };
    output.events.push(Event::HazardAhead);
    if !alert.spoken {
        return;
    }
    let settings = model.settings;
    let status = alert.kind.status();
    let said = stretch_prompt(status, length, settings.verbosity, settings.units)
        .is_some_and(|prompt| say(model, &prompt, now, output));
    if !said {
        model.floods.unsaid();
    }
}

/// Reads out the notes written on the route as the vehicle comes near them.
fn watch_notes(model: &mut Model, now: Timestamp, output: &mut Output) {
    if model.settings.verbosity == Verbosity::Mute {
        return;
    }
    let Some(cursor) = cursor_on_route(model) else {
        return;
    };
    let busy = model.speech.is_busy(now.mono_ms);
    let Some(note) = model.notes.advance(cursor.along, cursor.speed, busy) else {
        return;
    };
    let utterance = Utterance {
        text: note.text,
        locale: model.settings.spoken_locale(),
        clips: note.clip.into_iter().collect(),
        topic: Topic::Other,
        names_units: false,
    };
    remake_waiting_turn(model);
    model.speech.say(
        utterance,
        Priority::Normal,
        now.mono_ms,
        &mut model.effect_ids,
        &mut output.effects,
    );
}

/// Tells the driver of the next stretch with a problem, once.
fn watch_kept(model: &mut Model, now: Timestamp, output: &mut Output) {
    // Muted, nothing is marked as said, so a stretch ahead is said when the voice is back. Nor
    // is it while something else is said: what waits behind it may never be heard.
    if model.settings.verbosity == Verbosity::Mute || model.speech.is_busy(now.mono_ms) {
        return;
    }
    let Some(cursor) = cursor_on_route(model) else {
        return;
    };
    if let Some(prompt) = model
        .kept
        .advance(cursor.along, cursor.speed)
        .and_then(|status| alert_prompt(status, model.settings.verbosity))
    {
        say(model, &prompt, now, output);
    }
}

/// Tells the driver of dangerous weather ahead, once, in a quiet moment.
fn watch_weather(model: &mut Model, now: Timestamp, output: &mut Output) {
    // Muted or mid sentence nothing is marked as told, so it is told when there is room. It so
    // never takes the turn of an instruction.
    let settings = model.settings;
    if settings.verbosity == Verbosity::Mute || model.speech.is_busy(now.mono_ms) {
        return;
    }
    let Some(cursor) = cursor_on_route(model) else {
        return;
    };
    let prompt = model
        .weather
        .advance(cursor.along, cursor.speed)
        .and_then(|(danger, ahead)| {
            weather_prompt(danger, ahead, settings.verbosity, settings.units)
        });
    if let Some(prompt) = prompt {
        say(model, &prompt, now, output);
    }
}

/// Tells the driver of the school zone coming up, once.
fn watch_schools(model: &mut Model, now: Timestamp, output: &mut Output) {
    // With the switch off nothing is marked as told, so a zone is told when it goes on.
    let Some(cursor) = cursor_on_route(model).filter(|_| model.settings.assists.schools) else {
        return;
    };
    if model.rules.advance_schools(cursor.along, cursor.speed) {
        output.events.push(Event::SchoolZoneAhead);
        if let Some(prompt) = alert_prompt(Status::SchoolZone, model.settings.verbosity) {
            say(model, &prompt, now, output);
        }
    }
}

/// Tells the driver of the low emission zone coming up, once.
fn watch_low_emission(model: &mut Model, now: Timestamp, output: &mut Output) {
    // With the switch off nothing is marked as told, so a zone is told when it goes on.
    let Some(cursor) = cursor_on_route(model).filter(|_| model.settings.assists.low_emission)
    else {
        return;
    };
    if model.rules.advance(cursor.along) {
        output.events.push(Event::LowEmissionAhead);
        if let Some(prompt) = alert_prompt(Status::LowEmissionZone, model.settings.verbosity) {
            say(model, &prompt, now, output);
        }
    }
}

/// Tells the driver of the toll coming up, once. The price is shown, and said to who asked for it.
fn watch_tolls(model: &mut Model, now: Timestamp, output: &mut Output) {
    // With the switch off nothing is marked as told, so a toll is told when it goes on.
    let Some(cursor) = cursor_on_route(model).filter(|_| model.settings.assists.tolls) else {
        return;
    };
    if model.rules.advance_tolls(cursor.along, cursor.speed) {
        output.events.push(Event::TollAhead);
        let price = model
            .rules
            .toll(cursor.along)
            .and_then(|toll| toll.price)
            .filter(|_| model.settings.assists.toll_prices)
            .and_then(|price| SpokenPrice::new(price.amount, &price.currency));
        if let Some(prompt) = toll_prompt(price, model.settings.verbosity) {
            say(model, &prompt, now, output);
        }
    }
}

/// Tells the driver that the low sun is ahead, now and then.
fn watch_sun(model: &mut Model, now: Timestamp, output: &mut Output) {
    let told_lately = model
        .glare_told_ms
        .is_some_and(|told| now.mono_ms.saturating_sub(told) < GLARE_REPEAT_MS);
    if told_lately {
        return;
    }
    let ahead = heading_now(model)
        .is_some_and(|(position, course, speed)| model.sun_ahead(position, course, speed));
    if ahead {
        model.glare_told_ms = Some(now.mono_ms);
        output.events.push(Event::SunGlare);
        if let Some(prompt) = alert_prompt(Status::SunGlare, model.settings.verbosity) {
            say(model, &prompt, now, output);
        }
    }
}

/// Where the vehicle is, which way it goes and how fast, when that is known well enough.
fn heading_now(model: &Model) -> Option<(LatLng, Bearing, Kph)> {
    match model.free.as_ref() {
        Some(free) => (free.position())
            .zip(free.course())
            .zip(free.speed())
            .map(|((position, course), speed)| (position, course, speed)),
        None => cursor_on_route(model)
            .filter(|cursor| cursor.confidence == Confidence::High)
            .map(|cursor| (cursor.snapped, cursor.bearing, cursor.speed)),
    }
}

/// Tells the driver of a mark of their own coming up.
fn watch_own(model: &mut Model, now: Timestamp, output: &mut Output) {
    let Some((position, course, speed)) = heading_now(model) else {
        return;
    };
    // A mark of the driver comes with no country. Until the map tells which one this is, a camera
    // of theirs is kept quiet: it may be where the law forbids the warning.
    let rule = if model.countries.is_empty() {
        CameraRule::Silent
    } else {
        CameraRule::of(&model.countries)
    };
    let next = model.own.advance(position, course, speed, rule);
    if next.is_some() {
        output.events.push(Event::OwnAlertAhead);
    }
    let Some(ahead) = next.or_else(|| model.own.owed(position, course)) else {
        return;
    };
    // Behind a turn that waits the voice takes nothing else, and a mark is told only once.
    let taken = own_prompt(ahead, model.settings.verbosity, model.settings.units)
        .filter(|prompt| !model.settings.quiet.keep_back(prompt))
        .is_none_or(|prompt| say(model, &prompt, now, output) || waits(model, &prompt));
    model.own.answered(taken);
}

#[cfg(test)]
impl Model {
    /// Keeps the voice busy with one turn and another waiting behind it.
    pub(crate) fn keep_voice_busy(&mut self, now_ms: u64) {
        for turn in 0..2 {
            let turn = Utterance {
                text: "turn".to_owned(),
                locale: Locale::En,
                clips: Vec::new(),
                topic: Topic::Maneuver(Turn::Route(turn)),
                names_units: false,
            };
            let priority = Priority::Normal;
            let ids = &mut self.effect_ids;
            self.speech
                .say(turn, priority, now_ms, ids, &mut Vec::new());
        }
    }

    /// Both are said, and the voice is free.
    pub(crate) fn free_voice(&mut self) {
        self.speech.clear(&mut Vec::new());
    }
}

/// Whether the sentence of `prompt` is the one to be said next.
fn waits(model: &mut Model, prompt: &Prompt) -> bool {
    utterance(model, prompt, Topic::Other).is_none_or(|next| model.speech.waits(&next))
}

/// Tells the driver of the next camera, bump and crossing once, when it is near enough to
/// matter, and of the average speed zones entered and left. Off the route nothing is said.
fn watch_road(model: &mut Model, now: Timestamp, output: &mut Output) {
    let Some(cursor) = cursor_on_route(model) else {
        return;
    };
    let settings = model.settings;
    let (cameras, hazards) = model
        .alerts
        .as_mut()
        .map(|alerts| {
            (
                alerts.advance(cursor.along, cursor.speed, settings.wants_near_cameras()),
                alerts.advance_hazards(cursor.along, cursor.speed, |kind| settings.warns(kind)),
            )
        })
        .unzip();
    for camera in cameras.into_iter().flatten().flatten() {
        if !settings.wants(camera.kind) {
            continue;
        }
        tell_camera(model, camera, now, output);
    }
    let ahead = model.camera_ahead();
    say_camera_kept_back(model, ahead, now, output);
    for hazard in hazards.into_iter().flatten().flatten() {
        let said = tell_hazard(model, hazard.kind, hazard.spoken, now, output);
        // A sentence not said now may never be: the next bump of the run is spoken of too.
        let unsaid = hazard.kind == HazardKind::SpeedBump && hazard.spoken && !said;
        if unsaid && let Some(alerts) = model.alerts.as_mut() {
            alerts.bump_unsaid();
        }
    }
    let step = model.zones.advance(cursor.along, now.mono_ms);
    if !settings.zone_alerts {
        return;
    }
    if step.left {
        output.events.push(Event::ZoneLeft);
        if let Some(prompt) = alert_prompt(Status::AverageZoneEnd, settings.verbosity) {
            say(model, &prompt, now, output);
        }
    }
    if let Some(entered) = step.entered {
        output.events.push(Event::ZoneEntered);
        // It may start where the one before ends, and be closed with that.
        model.closed.forget(Notice::AverageZone);
        if let Some(prompt) = zone_prompt(entered.limit_kph, settings.verbosity, settings.units) {
            say(model, &prompt, now, output);
        }
    }
}

/// A position of a drive with no route.
fn on_free_location(model: &mut Model, fix: &Fix, now: Timestamp, output: &mut Output) {
    let config = model.engine.config();
    let Some(free) = model.free.as_mut() else {
        return;
    };
    free.moved(fix, now.mono_ms, config);
    model.last_position_ms = now.mono_ms;
    let moving = fix
        .speed
        .is_some_and(|speed| speed.meters_per_second() >= config.min_heading_speed_mps);
    model.driven.record(fix.position, fix.accuracy, moving);
    if model.signal_lost {
        model.signal_lost = false;
        output.events.push(Event::SignalBack);
    }
    judge_speed(model, now, output);
    watch_around(model, now, output);
    watch_own(model, now, output);
    watch_sun(model, now, output);
    suggest_break(model, now, output);
}

/// Tells the driver of the camera and the bump or crossing that came near ahead.
fn watch_around(model: &mut Model, now: Timestamp, output: &mut Output) {
    let settings = model.settings;
    let Some(free) = model.free.as_mut() else {
        return;
    };
    let hour =
        (model.clock.zip(free.position())).map(|(clock, place)| clock.time_at(place, now.mono_ms));
    let wanted = |thing| match thing {
        Thing::Camera(kind) => settings.wants(kind),
        Thing::Hazard(kind) => settings.warns(kind),
    };
    let alerts = free.look(wanted, hour);
    for alert in alerts.into_iter().flatten() {
        match alert.thing {
            Thing::Camera(_) => {
                if let Some(camera) = model.free.as_ref().and_then(FreeDrive::camera_ahead) {
                    tell_camera(model, camera, now, output);
                }
            }
            Thing::Hazard(kind) => {
                let said = tell_hazard(model, kind, alert.spoken, now, output);
                // As on a route: the next bump of a run not spoken of is.
                if alert.spoken
                    && !said
                    && let Some(free) = model.free.as_mut()
                {
                    free.unsaid(alert.at);
                }
            }
        }
    }
    let ahead = model.free.as_ref().and_then(FreeDrive::camera_ahead);
    say_camera_kept_back(model, ahead, now, output);
}

/// Shows a camera that came near, and says it unless the driver is within its limit.
fn tell_camera(model: &mut Model, camera: CameraAhead, now: Timestamp, output: &mut Output) {
    output.events.push(Event::CameraAhead);
    if model.within_limit_of(&camera) {
        model.unsaid_camera = Some(camera.near);
        return;
    }
    if camera.kind == CameraKind::Speed && model.unsaid_camera == Some(camera.near) {
        model.unsaid_camera = None;
    }
    say_camera(model, camera, now, output);
}

/// Says the camera ahead that was only shown, once the driver goes over its limit before it.
fn say_camera_kept_back(
    model: &mut Model,
    ahead: Option<CameraAhead>,
    now: Timestamp,
    output: &mut Output,
) {
    let Some(near) = model.unsaid_camera else {
        return;
    };
    let Some(camera) = ahead else {
        model.unsaid_camera = None;
        return;
    };
    let same = camera.kind == CameraKind::Speed && camera.near == near;
    if same && !model.within_limit_of(&camera) {
        model.unsaid_camera = None;
        say_camera(model, camera, now, output);
    }
}

fn say_camera(model: &mut Model, camera: CameraAhead, now: Timestamp, output: &mut Output) {
    let settings = model.settings;
    let prompt = match camera.kind {
        // Worded as near: it may be a camera of another road, so no distance is said.
        CameraKind::Speed if camera.near => alert_prompt(Status::CameraNear, settings.verbosity),
        CameraKind::Speed => camera_prompt(camera.distance, settings.verbosity, settings.units),
        CameraKind::RedLight => alert_prompt(Status::RedLight, settings.verbosity),
    };
    if let Some(prompt) = prompt {
        say(model, &prompt, now, output);
    }
}

/// Sums up a drive with no route and closes the way driven, which ends where the vehicle is.
fn stop_free(model: &mut Model, free: &FreeDrive) {
    if let Some(position) = free.position() {
        model.driven.finish(position);
    }
    model.summary = Some(free.summary(model.over_limit()));
}

/// Suggests a break once the driver has been at the wheel for the time they chose, and again
/// each time that long has passed since. Called for each position of a trip under way.
///
/// Ten minutes with the vehicle not seen moving are a rest, whatever the reason: a pause, a
/// stop for lunch with the trip left on, a car park with no signal. The suggestion waits for
/// a quiet moment, so it neither takes the place of a turn waiting to be said nor is dropped
/// behind one.
fn suggest_break(model: &mut Model, now: Timestamp, output: &mut Output) {
    let moving = model
        .trip
        .as_ref()
        .and_then(Trip::cursor)
        .map(|cursor| cursor.speed)
        .or_else(|| model.free.as_ref().and_then(FreeDrive::speed))
        .is_some_and(|speed| speed.get() >= MOVING_KPH);
    if !moving {
        return;
    }
    let rested = model
        .moved_at_ms
        .is_none_or(|at| now.mono_ms.saturating_sub(at) >= BREAK_PAUSE_MS);
    model.moved_at_ms = Some(now.mono_ms);
    if rested {
        model.driving_since_ms = now.mono_ms;
        if model.break_asked_ms.take().is_some() {
            output.events.push(Event::BreakTaken);
        }
    }
    let Some(minutes) = model.settings.break_after_min else {
        return;
    };
    let due = model
        .driving_since_ms
        .saturating_add(u64::from(minutes) * MINUTE_MS);
    // With the voice off there is nothing to wait for: the screen says it.
    let prompt = status_prompt(Status::TakeBreak, model.settings.verbosity);
    if now.mono_ms < due || (prompt.is_some() && model.speech.is_busy(now.mono_ms)) {
        return;
    }
    model.driving_since_ms = now.mono_ms;
    model.break_asked_ms = Some(now.mono_ms);
    output.events.push(Event::BreakSuggested);
    if let Some(prompt) = prompt {
        say(model, &prompt, now, output);
    }
}

/// Adds the time since the last count to the time over the chosen speed, when the driver was
/// over it. Called before the speed is judged again and before a trip is summed up. A gap
/// with no count, as when positions were refused or the phone slept, adds no more than the
/// time a speed is believed for: what was driven in it is not known.
fn count_over_limit(model: &mut Model, now: Timestamp) {
    if model.speeding {
        let since = now
            .mono_ms
            .saturating_sub(model.speed_counted_ms)
            .min(SIGNAL_LIMIT_MS);
        model.over_limit_ms = model.over_limit_ms.saturating_add(since);
    }
    model.speed_counted_ms = now.mono_ms;
}

/// Compares the speed shown with the limit in force and reports when the answer changes.
/// Going over needs a margin, coming back does not, so the warning cannot flicker.
fn judge_speed(model: &mut Model, now: Timestamp, output: &mut Output) {
    count_over_limit(model, now);
    // Without a signal, and in a pause, the speed held is an old one: nobody is warned from it.
    let followed = !model.signal_lost && !model.paused;
    let speed = model
        .trip
        .as_ref()
        .filter(|_| followed)
        .and_then(Trip::cursor)
        // After a break the speed held waits for a position to confirm it, like the place.
        .filter(|cursor| cursor.confidence == Confidence::High)
        .map(|cursor| cursor.speed)
        .or_else(|| {
            let free = model.free.as_ref().filter(|_| followed);
            free.and_then(FreeDrive::speed)
        })
        .map(Kph::get);
    let speeding = match (speed, model.limit_judged()) {
        (Some(speed), Some(limit)) => {
            let share = limit * f64::from(model.settings.speed_tolerance_percent) / 100.0;
            let start = limit + f64::from(model.settings.speed_tolerance_kph).max(share);
            speed > start || (model.speeding && speed > start - SPEED_HYSTERESIS_KPH)
        }
        _ => false,
    };
    let again = speeding
        && model.speeding
        && now.mono_ms.saturating_sub(model.speed_warned_ms) >= SPEED_REPEAT_MS;
    if speeding && (!model.speeding || again) {
        model.speed_warned_ms = now.mono_ms;
        output.events.push(Event::Speeding);
    } else if !speeding && model.speeding && (model.trip.is_some() || model.free.is_some()) {
        // A trip that ended has nobody to tell that the speed is fine again.
        output.events.push(Event::SpeedOk);
    }
    model.speeding = speeding;
}

/// What to say of the turn at `index` of the way back from where the vehicle is. Absent once it
/// is made, and with no way back held.
fn way_back_turn_from_here(model: &Model, trip: &Trip, index: usize) -> Option<Prompt> {
    let WayBackNext::Turn {
        index: next,
        maneuver,
        distance,
    } = trip.way_back_next()?
    else {
        return None;
    };
    let settings = model.settings;
    let turns = trip.way_back_turns();
    let turn = turns.get(index).filter(|_| next <= index)?;
    let left = Meters::new(distance.get() + turn.at.get() - maneuver.at.get());
    let cue = if index == next && left.get() <= REPEAT_NOW_M {
        Cue::Now
    } else {
        Cue::Prepare(left)
    };
    let prompt = maneuver_prompt(turn, cue, settings.verbosity, settings.units)?;
    Some(with_what_follows(
        prompt,
        &model.engine,
        trip,
        turns,
        index,
        true,
    ))
}

/// Says the next maneuver again, the one of the way back when there is one. Nothing is said
/// while paused, off the route with no way back or muted, nor
/// while the place is not known (no signal, or a position not believed yet): the sentence
/// would be wrong, or unwanted.
///
/// `ahead` counts maneuvers past the next one: with 1 the driver hears what follows it, at
/// its own distance from here. With none that far ahead, as when the next one is the arrival,
/// the next one is said: a driver who asks is answered, and silence would pass for a fault.
fn say_maneuver(model: &mut Model, ahead: usize, now: Timestamp, output: &mut Output) {
    let turn = model.trip.as_ref().and_then(|trip| {
        if trip.has_way_back() {
            let Some(WayBackNext::Turn { index: next, .. }) = trip.way_back_next() else {
                return None;
            };
            let asked = next.checked_add(ahead)?;
            let is_there = asked < trip.way_back_turns().len();
            return Some(Turn::WayBack(if is_there { asked } else { next }));
        }
        let next = trip.cursor()?.next_maneuver;
        let maneuvers = trip.route().maneuvers();
        // A stop is only said once reached: asked before it, what follows it is said.
        let next_is_stop = maneuvers
            .get(next)
            .is_some_and(|maneuver| maneuver.kind == ManeuverKind::Stop);
        let ahead = if next_is_stop { ahead.max(1) } else { ahead };
        let asked = next.checked_add(ahead)?;
        Some(Turn::Route(if asked < maneuvers.len() {
            asked
        } else {
            next
        }))
    });
    if let Some(turn) = turn {
        say_turn(model, turn, now, output);
    }
}

/// Says `turn` as it is from here. False when there is nothing true to say.
fn say_turn(model: &mut Model, turn: Turn, now: Timestamp, output: &mut Output) -> bool {
    let Some(prompt) = turn_from_here(model, turn) else {
        return false;
    };
    say_about(model, &prompt, Topic::Maneuver(turn), now, output);
    true
}

/// What to say of `turn` from where the vehicle is. Absent when nothing true can be said.
fn turn_from_here(model: &Model, turn: Turn) -> Option<Prompt> {
    let trip = model
        .trip
        .as_ref()
        .filter(|_| !model.paused && !model.signal_lost)?;
    match turn {
        Turn::Route(index) => maneuver_from_here(model, trip, index),
        Turn::WayBack(index) => way_back_turn_from_here(model, trip, index),
    }
}

/// What to say of the maneuver at `index` from where the vehicle is. Absent once it is made, and
/// while the place on the route is not known.
fn maneuver_from_here(model: &Model, trip: &Trip, index: usize) -> Option<Prompt> {
    let settings = model.settings;
    let cursor = trip
        .cursor()
        .filter(|_| trip.off_route_by().is_none())
        .filter(|cursor| cursor.confidence == Confidence::High && cursor.next_maneuver <= index)?;
    let maneuvers = trip.route().maneuvers();
    let maneuver = maneuvers.get(index)?;
    let is_next = index == cursor.next_maneuver;
    let left = if is_next {
        trip.distance_to_next_maneuver()?
    } else {
        Meters::new((maneuver.at.get() - cursor.along.get()).max(0.0))
    };
    // What follows is never "now": the next maneuver is still to be made before it. Nor is the
    // arrival, which is only said as done once the trip ends: asked for a few steps short of the
    // place, it is said with the distance left.
    let now = is_next && maneuver.kind != ManeuverKind::Arrive;
    let cue = if now && left.get() <= REPEAT_NOW_M {
        Cue::Now
    } else {
        Cue::Prepare(left)
    };
    let prompt = maneuver_prompt(maneuver, cue, settings.verbosity, settings.units)?;
    Some(with_what_follows(
        prompt,
        &model.engine,
        trip,
        maneuvers,
        index,
        true,
    ))
}

/// Takes the end of a sentence. Only the end of the one being said lets the next one start, so
/// only then is the turn that waits made again. False when the answer is stale.
fn speech_ended(
    model: &mut Model,
    id: EffectId,
    now: Timestamp,
    effects: &mut Vec<Effect>,
) -> bool {
    if model.speech.is_saying(id) {
        remake_waiting_turn(model);
    }
    model
        .speech
        .finished(id, now.mono_ms, &mut model.effect_ids, effects)
}

/// Makes the sentence about a turn that waits again, before it may be said: the vehicle has moved
/// since, and the units or the junctions may have changed. One with nothing true to say of it is
/// dropped, and told with a later position if it is still ahead.
fn remake_waiting_turn(model: &mut Model) {
    let Some(turn) = model.speech.waiting_maneuver() else {
        return;
    };
    let remade = turn_from_here(model, turn)
        .and_then(|prompt| utterance(model, &prompt, Topic::Maneuver(turn)));
    if let Some(remade) = remade {
        model.speech.reword_waiting(remade);
    } else {
        model.speech.forget_maneuver();
        announce_again(model, turn);
    }
}

/// Lets the engine announce `turn` again, if it is the one it tells of now.
fn announce_again(model: &mut Model, turn: Turn) {
    let Some(trip) = model.trip.as_mut() else {
        return;
    };
    let is_next = match turn {
        Turn::Route(at) => trip.cursor().is_some_and(|next| next.next_maneuver == at),
        Turn::WayBack(at) => matches!(
            trip.way_back_next(),
            Some(WayBackNext::Turn { index, .. }) if index == at
        ),
    };
    if is_next {
        trip.announce_again();
    }
}

/// What is being said or waiting may name the units before. A turn is told again in the new ones.
fn change_spoken_units(model: &mut Model, now: Timestamp, output: &mut Output) {
    remake_waiting_turn(model);
    let cut = model.speech.forget_units(now.mono_ms, &mut output.effects);
    if let Some(turn) = cut.filter(|&turn| !model.speech.tells_of(turn))
        && !say_turn(model, turn, now, output)
    {
        announce_again(model, turn);
    }
    model
        .speech
        .go_on(now.mono_ms, &mut model.effect_ids, &mut output.effects);
}

/// Queues a prompt in the language chosen. One that cannot be built is skipped and counted:
/// silence is better than a wrong sentence, and the count says a prompt file is broken.
///
/// True when the sentence is said now. One left waiting may never be heard.
fn say(model: &mut Model, prompt: &Prompt, now: Timestamp, output: &mut Output) -> bool {
    if model.settings.quiet.keep_back(prompt) {
        return false;
    }
    say_about(model, prompt, Topic::Other, now, output)
}

/// [`say`] for a prompt about a maneuver or a place reached.
fn say_about(
    model: &mut Model,
    prompt: &Prompt,
    topic: Topic,
    now: Timestamp,
    output: &mut Output,
) -> bool {
    // The platform may have lost the sentence being said. What waits is then said first.
    if !model.speech.is_busy(now.mono_ms) {
        remake_waiting_turn(model);
    }
    let Some(utterance) = utterance(model, prompt, topic) else {
        return false;
    };
    model.speech.say(
        utterance,
        prompt.priority(),
        now.mono_ms,
        &mut model.effect_ids,
        &mut output.effects,
    )
}

/// Tells the engine how long the instruction of the coming turn takes to say, once for each
/// turn, so that it starts in time to end before the turn.
fn time_next_turn(model: &mut Model) {
    let Some(trip) = model.trip.as_ref() else {
        return;
    };
    let Some(index) = trip.cursor().map(|cursor| cursor.next_maneuver) else {
        return;
    };
    if trip.timed_maneuver() == Some(index) {
        return;
    }
    let maneuvers = trip.route().maneuvers();
    let settings = model.settings;
    let prompt = maneuvers
        .get(index)
        .and_then(|maneuver| {
            maneuver_prompt(maneuver, Cue::Now, settings.verbosity, settings.units)
        })
        .map(|prompt| with_what_follows(prompt, &model.engine, trip, maneuvers, index, true));
    let seconds = prompt
        .and_then(|prompt| utterance(model, &prompt, Topic::Other))
        .map_or(0.0, |said| said.locale.seconds_to_say(&said.text));
    if let Some(trip) = model.trip.as_mut() {
        trip.now_takes(index, seconds);
    }
}

/// The words of a prompt in the language chosen. One that cannot be built is skipped and counted:
/// silence is better than a wrong sentence, and the count says a prompt file is broken.
fn utterance(model: &mut Model, prompt: &Prompt, topic: Topic) -> Option<Utterance> {
    let locale = model.settings.spoken_locale();
    let named = if model.settings.assists.local_names {
        prompt.clone().with_local_names(locale, &model.countries)
    } else {
        prompt.clone()
    };
    let Ok(text) = model.catalog.render(&named, locale) else {
        model.unrendered_prompts += 1;
        return None;
    };
    let clips = model
        .catalog
        .clip_sequence(prompt, model.clip_locale.unwrap_or(locale))
        .unwrap_or_default();
    Some(Utterance {
        text,
        locale,
        clips,
        topic,
        names_units: prompt.names_units(),
    })
}

/// The prompt of the maneuver at `index` of `maneuvers` with the one that comes right after it, if any.
fn with_what_follows(
    prompt: Prompt,
    engine: &NavEngine,
    trip: &Trip,
    maneuvers: &[Maneuver],
    index: usize,
    joined: bool,
) -> Prompt {
    let speed_mps = trip
        .cursor()
        .map_or(0.0, |cursor| cursor.speed.meters_per_second());
    let next = engine
        .follows_in(maneuvers, index, speed_mps)
        .filter(|_| joined)
        .and_then(|next| maneuvers.get(next));
    match next {
        Some(next) => prompt.followed_by(next),
        None => prompt,
    }
}

/// What to say and what to tell the screen about one thing the engine reported.
fn react(
    engine: &NavEngine,
    trip: &Trip,
    event: NavEvent,
    settings: Settings,
) -> (Option<Prompt>, Option<Event>) {
    let verbosity = settings.verbosity;
    let status = |status, event| (status_prompt(status, verbosity), Some(event));
    match event {
        NavEvent::Announce {
            maneuver,
            stage,
            distance,
        }
        | NavEvent::AnnounceWayBack {
            maneuver,
            stage,
            distance,
        } => {
            let maneuvers = match event {
                NavEvent::AnnounceWayBack { .. } => trip.way_back_turns(),
                _ => trip.route().maneuvers(),
            };
            let cue = match stage {
                Stage::Far => Cue::Far(distance),
                Stage::Prepare => Cue::Prepare(distance),
                Stage::Now => Cue::Now,
            };
            let prompt = maneuvers
                .get(maneuver)
                .and_then(|maneuver| maneuver_prompt(maneuver, cue, verbosity, settings.units));
            // Far ahead there is time to hear of each on its own.
            let joined = stage != Stage::Far;
            (
                prompt.map(|prompt| {
                    with_what_follows(prompt, engine, trip, maneuvers, maneuver, joined)
                }),
                None,
            )
        }
        NavEvent::ManeuverPassed { .. }
        | NavEvent::WayBackTurnPassed { .. }
        | NavEvent::WayBackIgnored => (None, None),
        NavEvent::OffRoute { .. } => (
            leaving_prompt(Status::OffRoute, settings),
            Some(Event::LeftRoute),
        ),
        NavEvent::BackOnRoute => (
            leaving_prompt(Status::BackOnRoute, settings),
            Some(Event::BackOnRoute),
        ),
        NavEvent::WrongWay => status(Status::WrongWay, Event::WrongWay),
        NavEvent::Arrived => status(Status::Arrived, Event::Arrived),
        NavEvent::StopReached => (status_prompt(Status::StopReached, verbosity), None),
        NavEvent::PlaceAt { distance, side } => {
            let whereabouts = match side {
                Side::Ahead => Whereabouts::Ahead,
                Side::Right => Whereabouts::Right,
                Side::Behind => Whereabouts::Behind,
                Side::Left => Whereabouts::Left,
            };
            let prompt = place_prompt(distance, whereabouts, verbosity, settings.units);
            (prompt, None)
        }
        NavEvent::MovingAway => (status_prompt(Status::MovingAway, verbosity), None),
    }
}
