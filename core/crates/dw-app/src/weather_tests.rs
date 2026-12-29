use std::sync::Arc;

use dw_geo::{LatLng, Meters, Polyline, Timestamp};
use dw_nav::{Fix, RouteKind};
use dw_route::{Route, WeatherAhead, WeatherKind};
use dw_voice::{Locale, Units, Verbosity};

use crate::{Effect, EffectResult, Input, Model, Output, Settings, step};

const DEGREE_M: f64 = 111_195.0;

fn at(east_m: f64, north_m: f64) -> LatLng {
    LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
}

/// 30 km due east along the equator.
fn route() -> Arc<Route> {
    let line = Polyline::new(vec![at(0.0, 0.0), at(30_000.0, 0.0)]).unwrap();
    Arc::new(Route::new(line, Vec::new()).unwrap())
}

fn forecast(stretches: &[(WeatherKind, f64, f64)]) -> Input {
    let ahead = |&(kind, from, to)| WeatherAhead {
        kind,
        from: Meters::new(from),
        to: Meters::new(to),
        at_unix: 0,
    };
    Input::SetWeatherAhead(stretches.iter().map(ahead).collect())
}

struct Drive {
    model: Model,
    now_ms: u64,
    east_m: f64,
    /// What was said, and how far along the route it was said.
    spoken: Vec<(f64, String)>,
}

impl Drive {
    fn new() -> Self {
        let settings = Settings {
            locale: Some(Locale::En),
            verbosity: Verbosity::AlertsOnly,
            units: Units::Metric,
            break_after_min: None,
            ..Settings::default()
        };
        let mut drive = Self {
            model: Model::new(settings).unwrap(),
            now_ms: 0,
            east_m: 0.0,
            spoken: Vec::new(),
        };
        drive.send(Input::StartTrip {
            route: route(),
            kind: RouteKind::Drawn,
        });
        drive
    }

    fn send(&mut self, input: Input) {
        let Output { effects, .. } = step(&mut self.model, input, Timestamp::new(self.now_ms));
        for effect in effects {
            if let Effect::Speak { id, text, .. } = effect {
                self.spoken.push((self.east_m, text));
                let result = EffectResult::SpeechDone;
                self.send(Input::EffectResult { id, result });
            }
        }
    }

    /// Positions every second at 20 m/s from `from_m` up to `to_m` east, `north_m` of the line.
    fn beside(&mut self, from_m: f64, to_m: f64, north_m: f64) {
        self.east_m = from_m;
        while self.east_m <= to_m {
            self.now_ms += 1_000;
            self.send(Input::Location(Fix {
                position: at(self.east_m, north_m),
                accuracy: Meters::new(5.0),
                speed: Some(dw_geo::Kph::from_meters_per_second(20.0)),
                bearing: Some(dw_geo::Bearing::new(90.0)),
                time_ms: self.now_ms,
            }));
            self.east_m += 20.0;
        }
    }

    fn to(&mut self, from_m: f64, to_m: f64) {
        self.beside(from_m, to_m, 0.0);
    }

    /// What was said of the weather.
    fn weather(&self) -> Vec<&str> {
        self.spoken
            .iter()
            .map(|(_, text)| text.as_str())
            .filter(|text| text.contains("rain") || text.contains("storm"))
            .collect()
    }
}

#[test]
fn heavy_rain_is_told_once_five_minutes_before_it() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::HeavyRain, 15_000.0, 20_000.0)]));
    drive.to(0.0, 22_000.0);

    assert_eq!(
        drive.weather(),
        ["Heavy rain in about 6 kilometers. Slow down"]
    );
    // 20 m/s for 300 s.
    let told_at = drive.spoken[0].0;
    assert!((8_900.0..9_100.0).contains(&told_at), "{told_at}");
}

#[test]
fn a_new_forecast_of_the_same_weather_is_not_told_again_and_a_worse_one_is() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::Storm, 8_000.0, 14_000.0)]));
    drive.to(0.0, 3_000.0);
    drive.send(forecast(&[(WeatherKind::HeavyRain, 9_000.0, 18_000.0)]));
    drive.to(3_020.0, 6_000.0);
    drive.send(forecast(&[(WeatherKind::Storm, 17_000.0, 22_000.0)]));
    drive.to(6_020.0, 12_000.0);
    assert_eq!(drive.weather().len(), 1);

    drive.send(forecast(&[(WeatherKind::Ice, 15_000.0, 22_000.0)]));
    drive.to(12_020.0, 13_000.0);
    assert_eq!(drive.weather().len(), 2);
    assert!(drive.weather()[1].starts_with("Freezing rain in about 3"));
}

#[test]
fn weather_around_the_driver_is_told_at_once() {
    let mut drive = Drive::new();
    drive.to(0.0, 5_000.0);
    drive.send(forecast(&[(WeatherKind::Storm, 2_000.0, 9_000.0)]));
    drive.to(5_020.0, 5_100.0);

    assert_eq!(drive.weather(), ["Thunderstorm here. Slow down"]);
}

#[test]
fn neighbouring_dangers_are_one_of_the_worst_kind_and_plain_rain_is_not_told() {
    let mut drive = Drive::new();
    drive.send(forecast(&[
        (WeatherKind::Rain, 1_000.0, 30_000.0),
        (WeatherKind::Fog, 1_000.0, 30_000.0),
        (WeatherKind::Ice, 14_000.0, 16_000.0),
        (WeatherKind::HeavyRain, 10_000.0, 13_000.0),
    ]));
    drive.to(0.0, 20_000.0);

    assert_eq!(
        drive.weather(),
        ["Freezing rain in about 6 kilometers. The road may be icy, slow down"]
    );
}

#[test]
fn nothing_is_told_while_paused() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::HeavyRain, 3_000.0, 9_000.0)]));
    drive.send(Input::PauseTrip);
    drive.to(0.0, 1_000.0);
    assert_eq!(drive.weather(), [] as [&str; 0]);

    drive.send(Input::ResumeTrip);
    drive.to(1_020.0, 1_100.0);
    assert_eq!(drive.weather().len(), 1);
}

#[test]
fn nothing_is_told_off_the_route_and_it_is_told_on_the_way_back() {
    let mut drive = Drive::new();
    drive.to(0.0, 1_000.0);
    drive.beside(1_020.0, 2_000.0, 500.0);
    drive.send(forecast(&[(WeatherKind::HeavyRain, 5_000.0, 9_000.0)]));
    drive.beside(2_020.0, 3_000.0, 500.0);
    assert_eq!(drive.weather(), [] as [&str; 0]);

    drive.to(3_020.0, 4_000.0);
    assert_eq!(drive.weather().len(), 1);
}

#[test]
fn a_new_route_drops_the_weather_of_the_one_before() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::HeavyRain, 9_000.0, 12_000.0)]));
    drive.send(Input::ChangeRoute {
        route: route(),
        kind: RouteKind::Drawn,
        rerouted: false,
    });
    drive.to(0.0, 12_000.0);

    assert_eq!(drive.weather(), [] as [&str; 0]);
}
