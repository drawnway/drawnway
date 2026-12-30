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
        certain: Meters::new(from),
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
fn each_danger_is_told_where_it_begins_and_plain_rain_is_not() {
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
        [
            "Heavy rain in about 6 kilometers. Slow down",
            "Freezing rain in about 6 kilometers. The road may be icy, slow down"
        ]
    );
}

#[test]
fn of_two_that_begin_together_the_worse_is_told() {
    let mut drive = Drive::new();
    drive.send(forecast(&[
        (WeatherKind::HeavyRain, 9_000.0, 12_000.0),
        (WeatherKind::Ice, 10_000.0, 12_000.0),
    ]));
    drive.to(0.0, 20_000.0);

    assert_eq!(drive.weather().len(), 1);
    assert!(drive.weather()[0].starts_with("Freezing rain in about 7"));
}

#[test]
fn a_calm_place_behind_the_driver_does_not_make_it_here() {
    let mut drive = Drive::new();
    drive.send(Input::SetWeatherAhead(vec![WeatherAhead {
        kind: WeatherKind::Storm,
        from: Meters::new(0.0),
        certain: Meters::new(10_000.0),
        to: Meters::new(20_000.0),
        at_unix: 0,
    }]));
    drive.to(0.0, 12_000.0);

    // It begins somewhere between the two places asked about.
    assert_eq!(
        drive.weather(),
        ["Thunderstorm in about 5 kilometers. Slow down"]
    );
}

#[test]
fn a_new_route_does_not_tell_the_same_weather_again() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::Storm, 9_000.0, 12_000.0)]));
    drive.to(0.0, 5_000.0);
    assert_eq!(drive.weather().len(), 1);
    drive.send(Input::ChangeRoute {
        route: route(),
        kind: RouteKind::Drawn,
        rerouted: true,
    });
    // 5 km of it are driven, so the storm is 4 km ahead.
    drive.send(forecast(&[(WeatherKind::Storm, 4_000.0, 7_000.0)]));
    drive.to(0.0, 7_000.0);
    assert_eq!(drive.weather().len(), 1);
}

#[test]
fn rain_beside_an_ice_told_of_does_not_hide_the_ice_that_comes_later() {
    let mut drive = Drive::new();
    drive.send(forecast(&[(WeatherKind::Ice, 1_000.0, 2_000.0)]));
    drive.to(0.0, 200.0);
    drive.send(forecast(&[
        (WeatherKind::HeavyRain, 3_000.0, 29_000.0),
        (WeatherKind::Ice, 20_000.0, 29_000.0),
    ]));
    drive.to(220.0, 16_000.0);
    let ice = |text: &&&str| text.starts_with("Freezing");
    assert_eq!(drive.weather().iter().filter(ice).count(), 2);
}

#[test]
fn a_storm_after_a_calm_place_is_told_too_and_a_new_forecast_does_not_mix_the_two() {
    let two = |by: f64| {
        forecast(&[
            (WeatherKind::Storm, 5_000.0 + by, 7_000.0 + by),
            (WeatherKind::Storm, 14_000.0 + by, 17_000.0 + by),
        ])
    };
    let mut drive = Drive::new();
    drive.send(two(0.0));
    drive.to(0.0, 1_000.0);
    assert_eq!(drive.weather().len(), 1);

    // Both moved, the first one to where it touched nothing told.
    drive.send(two(2_500.0));
    drive.to(1_020.0, 9_000.0);
    assert_eq!(drive.weather().len(), 1);
    drive.to(9_020.0, 19_000.0);
    assert_eq!(drive.weather().len(), 2);
}

#[test]
fn a_storm_not_told_yet_is_told_when_the_one_before_it_is_gone() {
    let mut drive = Drive::new();
    drive.send(forecast(&[
        (WeatherKind::Storm, 5_000.0, 7_000.0),
        (WeatherKind::Storm, 14_000.0, 17_000.0),
    ]));
    drive.to(0.0, 1_000.0);
    drive.send(forecast(&[(WeatherKind::Storm, 14_500.0, 17_000.0)]));
    drive.to(1_020.0, 16_000.0);
    assert_eq!(drive.weather().len(), 2);
}

#[test]
fn a_storm_not_told_yet_is_told_after_a_calm_forecast() {
    let mut drive = Drive::new();
    drive.send(forecast(&[
        (WeatherKind::Storm, 5_000.0, 7_000.0),
        (WeatherKind::Storm, 14_000.0, 17_000.0),
    ]));
    drive.to(0.0, 1_000.0);
    drive.send(forecast(&[]));
    drive.send(forecast(&[(WeatherKind::Storm, 14_500.0, 17_000.0)]));
    drive.to(1_020.0, 16_000.0);
    assert_eq!(drive.weather().len(), 2);
}

#[test]
fn a_storm_not_told_yet_is_told_after_a_new_route() {
    let mut drive = Drive::new();
    drive.send(forecast(&[
        (WeatherKind::Storm, 5_000.0, 7_000.0),
        (WeatherKind::Storm, 14_000.0, 17_000.0),
    ]));
    drive.to(0.0, 1_000.0);
    drive.send(Input::ChangeRoute {
        route: route(),
        kind: RouteKind::Drawn,
        rerouted: true,
    });
    // 1 km of it is driven.
    drive.send(forecast(&[(WeatherKind::Storm, 13_500.0, 16_000.0)]));
    drive.to(0.0, 15_000.0);
    assert_eq!(drive.weather().len(), 2);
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

#[test]
fn a_storm_that_begins_far_into_an_ice_told_of_is_told_on_its_own() {
    let both = || {
        forecast(&[
            (WeatherKind::Ice, 0.0, 15_000.0),
            (WeatherKind::Storm, 7_500.0, 30_000.0),
        ])
    };
    let storms = |drive: &Drive| {
        let storm = |text: &&&str| text.starts_with("Thunderstorm");
        drive.weather().iter().filter(storm).count()
    };
    let mut drive = Drive::new();
    drive.send(both());
    drive.to(0.0, 200.0);
    assert!(drive.weather()[0].starts_with("Freezing rain"));
    assert_eq!(storms(&drive), 0);

    // The same forecast asked for again does not make the storm a part of the ice either.
    drive.send(both());
    drive.to(220.0, 9_000.0);
    assert_eq!(storms(&drive), 1);
    assert_eq!(drive.weather().len(), 2);
}

#[test]
fn a_storm_not_told_yet_is_not_forgotten_by_a_forecast_with_only_what_was_told() {
    let ice = (WeatherKind::Ice, 0.0, 15_000.0);
    let storm = (WeatherKind::Storm, 7_500.0, 30_000.0);
    let mut drive = Drive::new();
    drive.send(forecast(&[ice, storm]));
    drive.to(0.0, 200.0);
    drive.send(forecast(&[ice]));
    drive.to(220.0, 400.0);
    drive.send(forecast(&[ice, storm]));
    drive.to(420.0, 9_000.0);
    assert_eq!(drive.weather().len(), 2, "{:?}", drive.weather());
}

#[test]
fn rain_told_as_part_of_an_ice_is_not_told_after_a_forecast_without_it() {
    let ice = (WeatherKind::Ice, 1_000.0, 15_000.0);
    let rain = (WeatherKind::HeavyRain, 1_500.0, 15_000.0);
    let mut drive = Drive::new();
    drive.send(forecast(&[ice, rain]));
    drive.send(forecast(&[ice, rain]));
    drive.to(0.0, 200.0);
    drive.send(forecast(&[ice]));
    drive.to(220.0, 400.0);
    drive.send(forecast(&[ice, rain]));
    drive.to(420.0, 9_000.0);
    assert_eq!(drive.weather().len(), 1, "{:?}", drive.weather());
}
