//! The weather a driver meets along a route, each place at the hour they reach it.
//!
//! The forecast covers squares of about 11 km, so the places asked about are rounded to that:
//! the service learns the area a route goes through, and neither its streets nor its ends.

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::xml::check_size;

/// Places this close have the same weather.
pub(crate) const LEAST_STEP_M: f64 = 15_000.0;
/// The most places asked about. The service counts each as a request.
const MOST_SPOTS: u32 = 12;
/// One day, so that a time of day says which hour is meant.
const HOURS_AHEAD: u32 = 24;
/// How fast a route is driven when nothing tells how long it takes.
const USUAL_M_PER_S: f64 = 15.0;
const HOUR_S: i64 = 3_600;
/// Gusts from here on push a car aside: force 8, a gale.
const STRONG_GUST_KPH: f64 = 62.0;
/// Below this drivers must slow down and light up.
const FOG_M: f64 = 1_000.0;

/// What there is to know about before driving into it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum WeatherKind {
    Rain,
    HeavyRain,
    /// Rain that freezes on the road.
    Ice,
    Snow,
    Storm,
    Fog,
    StrongWind,
}

/// Weather that holds from one place of the route to another.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct WeatherAhead {
    pub kind: WeatherKind,
    /// The last place without it.
    pub from: Meters,
    /// The first place known to have it. It begins somewhere between the two.
    pub certain: Meters,
    pub to: Meters,
    /// When the driver gets to `from`, in seconds since 1970.
    pub at_unix: i64,
}

/// The forecast for one trip.
#[derive(Debug, Clone, PartialEq)]
pub struct Forecast {
    pub ahead: Vec<WeatherAhead>,
    /// How far along the forecast goes, when it does not go to the end.
    pub known_to: Option<Meters>,
}

/// The places asked about, evenly along `line`, its ends with them.
pub(crate) fn spots(line: &Polyline) -> Vec<f64> {
    let length = line.length().get();
    let steps = (1..MOST_SPOTS)
        .find(|&steps| length <= LEAST_STEP_M * f64::from(steps))
        .unwrap_or(MOST_SPOTS - 1);
    (0..=steps)
        .map(|step| length * f64::from(step) / f64::from(steps))
        .collect()
}

/// When a driver who leaves at `leaves_unix` and takes `seconds`, when that is known, gets how far.
pub(crate) fn reached(
    line: &Polyline,
    leaves_unix: i64,
    seconds: Option<f64>,
) -> impl Fn(f64) -> i64 + use<> {
    let length = line.length().get();
    let whole = seconds
        .filter(|seconds| seconds.is_finite() && *seconds > 0.0)
        .unwrap_or(length / USUAL_M_PER_S);
    move |along| {
        #[expect(
            clippy::cast_possible_truncation,
            reason = "a trip lasts far fewer seconds than fit, and a cast stops at the limits"
        )]
        let after = (whole * along / length) as i64;
        leaves_unix.saturating_add(after)
    }
}

/// A latitude or a longitude as the forecast service is told it: to about 11 km.
fn rounded(degrees: f64) -> String {
    format!("{degrees:.1}")
}

/// Whether the forecast service is told the same place for both.
#[must_use]
pub fn same_weather_place(one: LatLng, other: LatLng) -> bool {
    rounded(one.lat()) == rounded(other.lat()) && rounded(one.lng()) == rounded(other.lng())
}

/// The form to post to the forecast service. [`read_weather`] reads the answer.
#[must_use]
pub fn weather_request(line: &Polyline) -> String {
    let places: Vec<_> = spots(line)
        .into_iter()
        .map(|along| line.point_at(Meters::new(along)))
        .collect();
    let list = |degrees: fn(LatLng) -> f64| {
        let told: Vec<String> = places.iter().map(|at| rounded(degrees(*at))).collect();
        told.join(",")
    };
    format!(
        "latitude={}&longitude={}&hourly=weather_code,wind_gusts_10m,visibility&timeformat=unixtime&forecast_hours={HOURS_AHEAD}",
        list(LatLng::lat),
        list(LatLng::lng),
    )
}

/// Reads the forecast for a driver who leaves at `leaves_unix` and takes `seconds`, when that is
/// known. A place reached after the last hour of the forecast tells nothing, and
/// [`Forecast::known_to`] says so.
///
/// # Errors
/// [`RouteError::TooLarge`] and [`RouteError::Json`] for an answer that cannot be read,
/// [`RouteError::UnknownFormat`] for one that is not about the places of `line`.
pub fn read_weather(
    answer: &[u8],
    line: &Polyline,
    leaves_unix: i64,
    seconds: Option<f64>,
) -> Result<Forecast, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    // One place alone is answered with no list around it.
    let places = answer
        .as_array()
        .map_or_else(|| std::slice::from_ref(&answer), Vec::as_slice);
    let spots = spots(line);
    if places.len() != spots.len() || places.iter().any(|place| place.get("hourly").is_none()) {
        return Err(RouteError::UnknownFormat);
    }
    let when = reached(line, leaves_unix, seconds);
    let mut found: Vec<WeatherAhead> = Vec::new();
    let mut before: Vec<WeatherKind> = Vec::new();
    let mut known_to = None;
    let mut last = (0.0, leaves_unix);
    for (&along, place) in spots.iter().zip(places) {
        let at_unix = when(along);
        let here = weather_at(place, at_unix).unwrap_or_else(|| {
            known_to.get_or_insert_with(|| Meters::new(last.0));
            Vec::new()
        });
        // It begins and ends somewhere between two places: told from the one before to the one
        // after, a little early and never late.
        for &kind in &before {
            if let Some(ahead) = found.iter_mut().rev().find(|ahead| ahead.kind == kind) {
                ahead.to = Meters::new(along);
            }
        }
        let (from, at_unix_from) = last;
        for &kind in here.iter().filter(|kind| !before.contains(kind)) {
            found.push(WeatherAhead {
                kind,
                from: Meters::new(from),
                certain: Meters::new(along),
                to: Meters::new(along),
                at_unix: at_unix_from,
            });
        }
        before = here;
        last = (along, at_unix);
    }
    Ok(Forecast {
        ahead: found,
        known_to,
    })
}

/// All there is to tell of a place in the hour of `at_unix`. None when the forecast has no such hour.
fn weather_at(place: &Value, at_unix: i64) -> Option<Vec<WeatherKind>> {
    let hourly = |name: &str| place.get("hourly")?.get(name)?.as_array();
    let hour = hourly("time").and_then(|times| {
        times.iter().position(|time| {
            time.as_i64()
                .and_then(|from| at_unix.checked_sub(from))
                .is_some_and(|since| (0..HOUR_S).contains(&since))
        })
    })?;
    let value = |name| hourly(name)?.get(hour)?.as_f64();
    let sky = hourly("weather_code")
        .and_then(|codes| codes.get(hour)?.as_u64())
        .and_then(kind_of);
    let foggy = value("visibility").is_some_and(|seen| (0.0..FOG_M).contains(&seen));
    let windy = value("wind_gusts_10m").is_some_and(|gust| gust >= STRONG_GUST_KPH);
    let fog = (foggy && sky.is_none()).then_some(WeatherKind::Fog);
    let wind = windy.then_some(WeatherKind::StrongWind);
    Some([sky, fog, wind].into_iter().flatten().collect())
}

/// The code of the World Meteorological Organization. Drizzle and lighter are not worth a word.
const fn kind_of(code: u64) -> Option<WeatherKind> {
    match code {
        45 | 48 => Some(WeatherKind::Fog),
        56 | 57 | 66 | 67 => Some(WeatherKind::Ice),
        61 | 63 | 80 | 81 => Some(WeatherKind::Rain),
        65 | 82 => Some(WeatherKind::HeavyRain),
        71 | 73 | 75 | 77 | 85 | 86 => Some(WeatherKind::Snow),
        95 | 96 | 99 => Some(WeatherKind::Storm),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// About 111 km a degree along the equator.
    fn line(degrees: f64) -> Polyline {
        let at = |lng| LatLng::new(0.0, lng).unwrap();
        Polyline::new(vec![at(10.0), at(10.0 + degrees)]).unwrap()
    }

    /// The forecast of each place: a code for the first hour and one for the second.
    fn answer(places: &[(u32, u32)]) -> Vec<u8> {
        let places: Vec<String> = places
            .iter()
            .map(|(first, second)| {
                format!(
                    r#"{{"hourly":{{"time":[0,3600],"weather_code":[{first},{second}],"wind_gusts_10m":[10,70],"visibility":[24000,24000]}}}}"#
                )
            })
            .collect();
        format!("[{}]", places.join(",")).into_bytes()
    }

    #[test]
    fn a_storm_is_told_from_the_last_calm_place_and_the_hour_the_driver_gets_there() {
        // 44.5 km: four places, one each 14.8 km and 1000 s.
        let line = line(0.4);
        let calm = (0, 0);
        let found = read_weather(
            &answer(&[calm, calm, (95, 0), (95, 0)]),
            &line,
            0,
            Some(3_000.0),
        )
        .unwrap();
        assert_eq!(found.known_to, None);
        let found = found.ahead;
        let [storm] = found.as_slice() else {
            panic!("{found:?}")
        };
        assert_eq!(storm.kind, WeatherKind::Storm);
        assert_eq!(storm.at_unix, 1_000);
        assert!((storm.from.get() - 14_830.0).abs() < 100.0, "{storm:?}");
        assert!((storm.to.get() - line.length().get()).abs() < 1.0);
    }

    #[test]
    fn the_hour_is_the_one_of_each_place_and_none_is_told_past_the_forecast() {
        let line = line(0.4);
        let clears = [(65, 0); 4];
        let slow = read_weather(&answer(&clears), &line, 0, Some(12_000.0)).unwrap();
        let known_to = slow.known_to.unwrap().get();
        assert!((known_to - 14_830.0).abs() < 100.0, "{known_to}");
        let slow = slow.ahead;
        // The rain is over in the second hour, when the wind rises. Nothing is known of the third.
        let kinds: Vec<_> = slow.iter().map(|ahead| ahead.kind).collect();
        assert_eq!(kinds, [WeatherKind::HeavyRain, WeatherKind::StrongWind]);
        assert!(slow.iter().all(|ahead| ahead.to.get() < 31_000.0));
    }

    #[test]
    fn weather_only_where_the_trip_starts_reaches_to_the_next_place() {
        let line = line(0.4);
        let found = read_weather(
            &answer(&[(63, 0), (0, 0), (0, 0), (0, 0)]),
            &line,
            50,
            Some(900.0),
        )
        .unwrap()
        .ahead;
        let [rain] = found.as_slice() else {
            panic!("{found:?}")
        };
        assert_eq!((rain.from.get(), rain.at_unix), (0.0, 50));
        assert!((rain.to.get() - 14_830.0).abs() < 100.0, "{rain:?}");
    }

    #[test]
    fn weather_that_stops_and_comes_back_is_told_twice() {
        let line = line(0.4);
        let found = read_weather(
            &answer(&[(63, 0), (0, 0), (63, 0), (0, 0)]),
            &line,
            0,
            Some(900.0),
        );
        assert_eq!(found.unwrap().ahead.len(), 2);
    }

    #[test]
    fn the_places_sent_are_few_and_too_round_to_tell_a_street() {
        let near = Polyline::new(vec![
            LatLng::new(-23.561_414, -46.655_881).unwrap(),
            LatLng::new(-23.570_111, -46.646_222).unwrap(),
        ]);
        let request = weather_request(&near.unwrap());
        assert!(
            request.starts_with("latitude=-23.6,-23.6&longitude=-46.7,-46.6&"),
            "{request}"
        );
        let far = weather_request(&line(30.0));
        assert_eq!(far.matches(',').count(), 2 * 11 + 2, "{far}");
    }

    #[test]
    fn an_answer_about_other_places_is_refused() {
        let line = line(0.4);
        for wrong in [
            answer(&[(0, 0)]),
            b"{\"error\":true,\"reason\":\"x\"}".to_vec(),
            b"[]".to_vec(),
        ] {
            assert!(matches!(
                read_weather(&wrong, &line, 0, None),
                Err(RouteError::UnknownFormat)
            ));
        }
    }
}
