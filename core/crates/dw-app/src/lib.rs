//! The application core.
//!
//! Everything the app does goes through [`step`]: it takes the model, one input and the current
//! time, and returns what happened and what the platform must do. It performs no I/O and reads
//! no clock, so a drive can be recorded and replayed with the same result on any machine.

mod alert_sound;
mod alerts;
mod app;
mod assist;
#[cfg(test)]
mod assist_tests;
#[cfg(test)]
mod budget_tests;
mod clock;
mod closed;
mod effect;
mod flood;
mod flood_around;
mod free;
#[cfg(test)]
mod free_tests;
mod kept;
mod notes;
mod own_alerts;
mod road_here;
mod speech;
mod surface;
#[cfg(test)]
mod tests;
mod track;
mod view;
mod way_back;
#[cfg(test)]
mod way_back_tests;
mod weather;
#[cfg(test)]
mod weather_tests;
mod zones;

pub use alert_sound::{AlertSound, QuietAlerts};
pub use alerts::{
    CameraAhead, CameraKind, CameraPlace, FirstAhead, HazardAhead, HazardKind, first_ahead,
    shown_cameras, shown_red_lights, shown_zone_gates,
};
pub use app::{
    DEFAULT_BREAK_AFTER_MIN, DEFAULT_SPEED_TOLERANCE_KPH, Event, Input, Model, Output,
    RoadLimitShown, Settings, step,
};
pub use assist::{Assist, Assists, LowEmissionAhead, TollAhead};
pub use closed::Notice;
pub use effect::{Effect, EffectId, EffectResult};
pub use flood_around::FloodsAround;
pub use kept::{KeptProblem, KeptStretch};
pub use own_alerts::{OwnAlert, OwnAlertAhead, OwnAlertKind};
pub use view::{DriveView, NextManeuver, RoadLimit, Sign, TripSummary};
pub use way_back::WayBackMode;
pub use zones::ZoneAhead;
