//! Spoken prompts.
//!
//! Two steps, kept apart on purpose. First a typed fact becomes a [`Prompt`]: what to say, with
//! no words in it. Then a [`Catalog`] renders the prompt in a language. All grammar lives in
//! the Fluent files under `locales/`, so a translation needs no code change.

mod catalog;
mod clips;
mod distance;
mod error;
mod local_names;
mod locale;
mod money;
mod prompt;

pub use catalog::Catalog;
pub use clips::Clip;
pub use distance::{SpokenDistance, Units};
pub use error::VoiceError;
pub use locale::Locale;
pub use money::SpokenPrice;
pub use prompt::{
    Action, Cue, Priority, Prompt, Status, Verbosity, WeatherDanger, Whereabouts, alert_prompt,
    camera_prompt, maneuver_prompt, place_prompt, status_prompt, stretch_prompt, toll_prompt,
    weather_prompt, zone_prompt,
};
