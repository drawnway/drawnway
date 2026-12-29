//! The weather along a route, for the platform that asks the forecast service.

use dw_geo::Meters;

use crate::electric::whole;
use crate::{CoreError, Point};

/// What there is to know about before driving into it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WeatherKind {
    Rain,
    HeavyRain,
    Ice,
    Snow,
    Storm,
    Fog,
    StrongWind,
}

impl From<dw_route::WeatherKind> for WeatherKind {
    fn from(kind: dw_route::WeatherKind) -> Self {
        match kind {
            dw_route::WeatherKind::Rain => Self::Rain,
            dw_route::WeatherKind::HeavyRain => Self::HeavyRain,
            dw_route::WeatherKind::Ice => Self::Ice,
            dw_route::WeatherKind::Snow => Self::Snow,
            dw_route::WeatherKind::Storm => Self::Storm,
            dw_route::WeatherKind::Fog => Self::Fog,
            dw_route::WeatherKind::StrongWind => Self::StrongWind,
        }
    }
}

/// More stretches than a forecast of a dozen places can hold.
pub(crate) const MOST_AHEAD: usize = 100;

impl From<WeatherKind> for dw_route::WeatherKind {
    fn from(kind: WeatherKind) -> Self {
        match kind {
            WeatherKind::Rain => Self::Rain,
            WeatherKind::HeavyRain => Self::HeavyRain,
            WeatherKind::Ice => Self::Ice,
            WeatherKind::Snow => Self::Snow,
            WeatherKind::Storm => Self::Storm,
            WeatherKind::Fog => Self::Fog,
            WeatherKind::StrongWind => Self::StrongWind,
        }
    }
}

/// Weather that holds from one place of the route to another, in meters along it.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct WeatherAhead {
    pub kind: WeatherKind,
    pub from_m: f64,
    /// The first place known to have it. It begins somewhere between `from_m` and here.
    pub certain_m: f64,
    pub to_m: f64,
    /// When the driver gets there, in seconds since 1970.
    pub at_unix: i64,
}

impl From<WeatherAhead> for dw_route::WeatherAhead {
    fn from(ahead: WeatherAhead) -> Self {
        Self {
            kind: ahead.kind.into(),
            from: Meters::new(ahead.from_m),
            certain: Meters::new(ahead.certain_m),
            to: Meters::new(ahead.to_m),
            at_unix: ahead.at_unix,
        }
    }
}

/// The forecast for one trip.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Forecast {
    pub ahead: Vec<WeatherAhead>,
    /// How far along the forecast goes, in meters, when it does not go to the end.
    pub known_to_m: Option<f64>,
}

/// The form to post to the forecast service: places along the line, rounded to about 11 km.
///
/// # Errors
/// [`CoreError::BadPlace`] or a route error for points that make no line.
#[uniffi::export]
pub fn weather_request(line: Vec<Point>) -> Result<String, CoreError> {
    Ok(dw_route::weather_request(&whole(line)?))
}

/// The weather in the answer, for a driver who leaves at `leaves_unix` and takes `seconds`.
///
/// # Errors
/// A route error for an answer that is not a forecast for `line`.
#[uniffi::export]
pub fn weather_along(
    answer: &[u8],
    line: Vec<Point>,
    leaves_unix: i64,
    seconds: Option<f64>,
) -> Result<Forecast, CoreError> {
    let found = dw_route::read_weather(answer, &whole(line)?, leaves_unix, seconds)?;
    let ahead = found
        .ahead
        .into_iter()
        .map(|ahead| WeatherAhead {
            kind: ahead.kind.into(),
            from_m: ahead.from.get(),
            certain_m: ahead.certain.get(),
            to_m: ahead.to.get(),
            at_unix: ahead.at_unix,
        })
        .collect();
    Ok(Forecast {
        ahead,
        known_to_m: found.known_to.map(Meters::get),
    })
}
