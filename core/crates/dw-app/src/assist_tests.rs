use std::sync::Arc;

use dw_geo::{LatLng, Meters, Polyline, Timestamp};
use dw_nav::{Fix, RouteKind};
use dw_route::{Camera, RoadPoints, RoadRules, Route, SignStyle, read_road_rules};
use dw_voice::{Locale, Units, Verbosity};

use crate::{
    AlertSound, Assist, Effect, EffectResult, Event, Input, Model, Notice, Output, OwnAlert,
    OwnAlertKind, Settings, step,
};

const DEGREE_M: f64 = 111_195.0;
/// Thursday, 2026-12-24 12:00 UTC.
const NOON: i64 = 1_798_113_600_000;

fn at(east_m: f64, north_m: f64) -> LatLng {
    LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
}

/// 3 km due east along the equator.
fn road() -> Polyline {
    Polyline::new(vec![at(0.0, 0.0), at(3_000.0, 0.0)]).unwrap()
}

struct Drive {
    model: Model,
    now_ms: u64,
    spoken: Vec<String>,
    events: Vec<Event>,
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
            spoken: Vec::new(),
            events: Vec::new(),
        };
        let route = Arc::new(Route::new(road(), Vec::new()).unwrap());
        drive.send(Input::StartTrip {
            route,
            kind: RouteKind::Drawn,
        });
        drive
    }

    fn send(&mut self, input: Input) {
        let Output {
            events, effects, ..
        } = step(&mut self.model, input, Timestamp::new(self.now_ms));
        self.events.extend(events);
        for effect in effects {
            if let Effect::Speak { id, text, .. } = effect {
                self.spoken.push(text);
                let result = EffectResult::SpeechDone;
                self.send(Input::EffectResult { id, result });
            }
        }
    }

    /// Positions every second at 10 m/s from `from_m` up to `to_m` east.
    fn to(&mut self, from_m: f64, to_m: f64) {
        let mut east = from_m;
        while east <= to_m {
            self.now_ms += 1_000;
            self.send(Input::Location(Fix {
                position: at(east, 0.0),
                accuracy: Meters::new(5.0),
                speed: Some(dw_geo::Kph::from_meters_per_second(10.0)),
                bearing: Some(dw_geo::Bearing::new(90.0)),
                time_ms: self.now_ms,
            }));
            east += 10.0;
        }
    }

    fn count(&self, wanted: Event) -> usize {
        self.events.iter().filter(|&&event| event == wanted).count()
    }
}

fn camera(north_m: f64, countries: &[&str]) -> Input {
    Input::SetRoadPoints(Arc::new(RoadPoints {
        cameras: vec![Camera {
            position: at(1_000.0, north_m),
            limit_kph: Some(40),
        }],
        countries: countries.iter().map(|&code| code.to_owned()).collect(),
        ..RoadPoints::default()
    }))
}

#[test]
fn a_camera_near_the_route_is_told_as_near_with_no_limit() {
    let mut drive = Drive::new();
    drive.send(camera(80.0, &["BR"]));
    drive.to(0.0, 800.0);

    let ahead = drive.model.drive_view().unwrap().camera.unwrap();
    assert!(ahead.near);
    assert_eq!(ahead.limit_kph, None);
    assert_eq!(drive.spoken, ["Speed camera near the route"]);
    drive.to(810.0, 1_200.0);
    assert_eq!(drive.count(Event::CameraAhead), 1);
    assert!(drive.model.drive_view().unwrap().camera.is_none());
}

#[test]
fn no_camera_near_is_told_too_far_off_with_a_switch_off_or_where_only_a_zone_may_be() {
    let quiet: [(f64, &str, Option<Input>); 4] = [
        (130.0, "BR", None),
        (80.0, "FR", None),
        (
            80.0,
            "BR",
            Some(Input::SetAssist(Assist::NearbyCameras, false)),
        ),
        (80.0, "BR", Some(Input::SetCameraAlerts(false))),
    ];
    for (north, country, switch) in quiet {
        let mut drive = Drive::new();
        if let Some(switch) = switch {
            drive.send(switch);
        }
        drive.send(camera(north, &[country]));
        drive.to(0.0, 1_200.0);
        assert_eq!(drive.count(Event::CameraAhead), 0, "{north} {country}");
    }
}

/// A school limit of 30 between 1 000 and 2 000 m, from 07:00 to 17:00 on week days, and a
/// low emission zone from 1 500 to 2 500 m.
fn rules() -> Arc<RoadRules> {
    let geometry = |points: &[(f64, f64)]| {
        let points: Vec<String> = points
            .iter()
            .map(|&(east, north)| {
                let point = at(east, north);
                format!(r#"{{"lat":{},"lon":{}}}"#, point.lat(), point.lng())
            })
            .collect();
        points.join(",")
    };
    let school = geometry(&[(1_000.0, 0.0), (2_000.0, 0.0)]);
    let zone = geometry(&[
        (1_500.0, -100.0),
        (2_500.0, -100.0),
        (2_500.0, 100.0),
        (1_500.0, 100.0),
        (1_500.0, -100.0),
    ]);
    let answer = format!(
        r#"{{"elements":[
        {{"type":"way","id":1,"tags":{{"maxspeed:conditional":"30 @ (Mo-Fr 07:00-17:00)"}},"geometry":[{school}]}},
        {{"type":"way","id":2,"tags":{{"boundary":"low_emission_zone"}},"geometry":[{zone}]}}]}}"#
    );
    Arc::new(read_road_rules(answer.as_bytes(), &road()).unwrap())
}

fn clock(hour: i64) -> Input {
    Input::SetClock {
        unix_ms: NOON + (hour - 12) * 3_600_000,
        utc_offset_min: 0,
    }
}

fn limit_at_1500(clock_input: Option<Input>, switch: Option<Input>) -> Option<u16> {
    let mut drive = Drive::new();
    drive.send(Input::SetRoadRules(rules()));
    for input in [clock_input, switch].into_iter().flatten() {
        drive.send(input);
    }
    drive.to(1_200.0, 1_500.0);
    let view = drive.model.drive_view().unwrap();
    view.road_limit.map(|limit| limit.kph)
}

#[test]
fn a_limit_of_some_hours_holds_at_its_time_only() {
    assert_eq!(limit_at_1500(Some(clock(9)), None), Some(30));
    assert_eq!(limit_at_1500(Some(clock(18)), None), None);
    // With no time told, nothing is guessed.
    assert_eq!(limit_at_1500(None, None), None);
    let off = Input::SetAssist(Assist::TimedLimits, false);
    assert_eq!(limit_at_1500(Some(clock(9)), Some(off)), None);
}

#[test]
fn a_limit_of_some_hours_is_what_the_speed_is_judged_against() {
    let mut drive = Drive::new();
    drive.send(Input::SetRoadRules(rules()));
    drive.send(clock(9));
    drive.send(Input::SetSpeedLimit(Some(100)));
    drive.to(0.0, 900.0);
    assert_eq!(drive.count(Event::Speeding), 0);
    // 36 km/h in the school zone, over its 30.
    drive.to(910.0, 1_300.0);
    assert_eq!(drive.count(Event::Speeding), 1);
}

#[test]
fn a_low_emission_zone_is_warned_of_once_before_it_and_shown_until_left() {
    let mut drive = Drive::new();
    drive.send(Input::SetRoadRules(rules()));
    drive.to(0.0, 900.0);
    assert_eq!(drive.count(Event::LowEmissionAhead), 0);
    drive.to(910.0, 1_200.0);
    assert_eq!(drive.spoken, ["Low emission zone ahead"]);
    let ahead = drive.model.drive_view().unwrap().low_emission.unwrap();
    assert!((ahead.distance.get() - 300.0).abs() < 60.0, "{ahead:?}");
    drive.to(1_210.0, 2_000.0);
    // The same rules again tell nothing twice.
    drive.send(Input::SetRoadRules(rules()));
    drive.to(2_010.0, 2_200.0);
    let inside = drive.model.drive_view().unwrap().low_emission.unwrap();
    assert_eq!(inside.distance, Meters::ZERO);
    drive.to(2_210.0, 2_700.0);
    assert!(drive.model.drive_view().unwrap().low_emission.is_none());
    assert_eq!(drive.count(Event::LowEmissionAhead), 1);
}

/// A toll two kilometers along the road, with its price.
fn a_toll() -> Input {
    let booth = format!(
        r#"{{"elements":[{{"type":"node","id":1,"lat":0.0,"lon":{},"timestamp":"2026-03-14T10:00:00Z",
        "tags":{{"barrier":"toll_booth","charge":"14.50 BRL"}}}}]}}"#,
        at(2_000.0, 0.0).lng()
    );
    let rules = read_road_rules(booth.as_bytes(), &road()).unwrap();
    Input::SetRoadRules(Arc::new(rules))
}

#[test]
fn an_alert_kept_quiet_is_shown_and_not_said() {
    let mut drive = Drive::new();
    drive.send(Input::SetAlertSound(AlertSound::Tolls, false));
    drive.send(Input::SetAlertSound(AlertSound::Cameras, true));
    drive.send(a_toll());
    drive.to(0.0, 1_800.0);
    assert_eq!(drive.spoken, Vec::<String>::new());
    assert_eq!(drive.count(Event::TollAhead), 1);
    assert!(drive.model.drive_view().unwrap().toll.is_some());
}

#[test]
fn the_price_of_a_toll_is_said_once_to_who_asked_for_it() {
    let mut drive = Drive::new();
    drive.send(Input::SetAssist(Assist::TollPrices, true));
    drive.send(a_toll());
    drive.to(0.0, 2_100.0);
    assert_eq!(drive.spoken, ["Toll ahead, 14.50 reais"]);
}

#[test]
fn a_toll_is_told_of_once_and_shown_with_its_price_and_date_until_passed() {
    let mut drive = Drive::new();
    drive.send(a_toll());
    drive.to(0.0, 1_500.0);
    assert_eq!(drive.count(Event::TollAhead), 0);
    assert!(drive.model.drive_view().unwrap().toll.is_none());
    drive.to(1_510.0, 1_700.0);
    assert_eq!(drive.spoken, ["Toll ahead"]);
    let toll = drive.model.drive_view().unwrap().toll.unwrap();
    assert!((toll.distance.get() - 300.0).abs() < 60.0, "{toll:?}");
    assert!((toll.along.get() - 2_000.0).abs() < 1.0, "{toll:?}");
    assert_eq!(toll.price.unwrap().currency, "BRL");
    assert_eq!(toll.as_of.as_deref(), Some("2026-03"));
    // The same answer again tells nothing twice.
    drive.send(a_toll());
    drive.to(1_710.0, 2_100.0);
    assert!(drive.model.drive_view().unwrap().toll.is_none());
    assert_eq!(drive.count(Event::TollAhead), 1);

    let mut quiet = Drive::new();
    quiet.send(Input::SetAssist(Assist::Tolls, false));
    quiet.send(a_toll());
    quiet.to(0.0, 1_800.0);
    assert_eq!(quiet.count(Event::TollAhead), 0);
    assert!(quiet.model.drive_view().unwrap().toll.is_none());
}

#[test]
fn a_zone_is_not_warned_of_while_its_switch_is_off() {
    let mut drive = Drive::new();
    drive.send(Input::SetAssist(Assist::LowEmissionZones, false));
    drive.send(Input::SetRoadRules(rules()));
    drive.to(0.0, 1_800.0);
    assert_eq!(drive.count(Event::LowEmissionAhead), 0);
    drive.send(Input::SetAssist(Assist::LowEmissionZones, true));
    drive.to(1_810.0, 1_850.0);
    assert_eq!(drive.count(Event::LowEmissionAhead), 1);
}

/// Midnight UTC of the equinox, Friday 2026-03-20. On the equator at the meridian of Greenwich
/// the sun then rises due east at about 06:00.
const EQUINOX: i64 = 1_773_964_800_000;

fn equinox(hour: i64) -> Input {
    Input::SetClock {
        unix_ms: EQUINOX + hour * 3_600_000,
        utc_offset_min: 0,
    }
}

#[test]
fn the_low_sun_ahead_is_shown_and_told_once_in_a_while() {
    let mut drive = Drive::new();
    drive.send(equinox(7));
    drive.to(0.0, 100.0);
    assert!(drive.model.drive_view().unwrap().sun_glare);
    drive.to(110.0, 200.0);
    assert_eq!(drive.count(Event::SunGlare), 1);
    assert_eq!(drive.spoken, ["Low sun ahead, it may dazzle you"]);
    drive.now_ms += 31 * 60_000;
    // The clock is told again: half an hour on, the sun would stand too high.
    drive.send(equinox(7));
    drive.to(210.0, 300.0);
    assert_eq!(drive.count(Event::SunGlare), 2);
}

#[test]
fn a_high_or_set_or_hidden_sun_and_a_switch_off_tell_nothing() {
    let off = Input::SetAssist(Assist::SunGlare, false);
    let quiet = [
        vec![equinox(12)],
        vec![equinox(0)],
        // Setting in the west, behind a vehicle that drives east.
        vec![equinox(17)],
        vec![equinox(7), off],
        vec![],
    ];
    for inputs in quiet {
        let mut drive = Drive::new();
        for input in inputs {
            drive.send(input);
        }
        drive.to(0.0, 100.0);
        assert!(!drive.model.drive_view().unwrap().sun_glare);
        assert_eq!(drive.count(Event::SunGlare), 0);
    }
}

#[test]
fn the_signs_are_those_of_the_country_of_the_route() {
    let mut drive = Drive::new();
    drive.send(camera(500.0, &["US"]));
    drive.to(0.0, 50.0);
    let style = drive.model.drive_view().unwrap().sign_style;
    assert_eq!(style, Some(SignStyle::Mutcd));
}

fn own(id: u64, kind: OwnAlertKind, east_m: f64) -> OwnAlert {
    OwnAlert {
        id,
        kind,
        position: at(east_m, 0.0),
        course: dw_geo::Bearing::new(90.0),
    }
}

#[test]
fn a_hole_the_driver_marked_is_told_on_a_route() {
    let mut drive = Drive::new();
    drive.send(Input::SetOwnAlerts(vec![own(
        1,
        OwnAlertKind::Hole,
        1_000.0,
    )]));
    drive.to(0.0, 1_100.0);

    assert_eq!(drive.count(Event::OwnAlertAhead), 1);
    assert_eq!(drive.spoken, ["Hole ahead"]);
}

#[test]
fn a_hole_the_voice_had_no_room_for_is_said_once_when_it_has() {
    let mut drive = Drive::new();
    let hole = own(1, OwnAlertKind::Hole, 1_000.0);
    drive.send(Input::SetOwnAlerts(vec![hole]));
    let mut east = 0.0;
    while drive.count(Event::OwnAlertAhead) == 0 {
        assert!(east < 1_000.0);
        drive.model.free_voice();
        drive.model.keep_voice_busy(drive.now_ms);
        drive.to(east, east);
        east += 10.0;
    }
    assert_eq!(drive.spoken, [""; 0]);

    drive.model.free_voice();
    drive.to(east, 1_100.0);

    assert_eq!(drive.count(Event::OwnAlertAhead), 1);
    assert_eq!(drive.spoken, ["Hole ahead"]);
}

#[test]
fn a_camera_the_driver_marked_waits_for_the_country_and_its_law() {
    let told = |countries: Option<&[&str]>| {
        let mut drive = Drive::new();
        drive.send(Input::SetOwnAlerts(vec![own(
            1,
            OwnAlertKind::Camera,
            1_000.0,
        )]));
        if let Some(countries) = countries {
            drive.send(Input::SetRoadPoints(Arc::new(RoadPoints {
                countries: countries.iter().map(|&code| code.to_owned()).collect(),
                ..RoadPoints::default()
            })));
        }
        drive.to(0.0, 1_100.0);
        drive.count(Event::OwnAlertAhead)
    };

    assert_eq!(told(Some(&["BR"])), 1);
    assert_eq!(told(Some(&["DE"])), 0);
    assert_eq!(told(None), 0);
}

#[test]
fn a_carpool_lane_is_told_where_it_starts_and_not_all_along_it() {
    let lane = |id: u32, from: f64, to: f64, tags: &str| {
        let (a, b) = (at(from, 0.0), at(to, 0.0));
        format!(
            r#"{{"type":"way","id":{id},"tags":{{{tags}}},"geometry":[{{"lat":{},"lon":{}}},{{"lat":{},"lon":{}}}]}}"#,
            a.lat(),
            a.lng(),
            b.lat(),
            b.lng()
        )
    };
    let two = r#""oneway":"yes","hov:lanes":"designated|no|no","hov:minimum":"2""#;
    let answer = format!(
        r#"{{"elements":[{},{},{}]}}"#,
        lane(1, 1_000.0, 1_600.0, two),
        lane(2, 1_600.0, 2_600.0, two),
        lane(3, 0.0, 800.0, r#""hov":"no""#),
    );
    let rules = read_road_rules(answer.as_bytes(), &road()).unwrap();
    assert_eq!(rules.carpool.len(), 1, "two pieces of one lane are one");
    let mut drive = Drive::new();
    drive.send(Input::SetRoadRules(Arc::new(rules)));
    let mut told = |from: f64, to: f64| {
        drive.to(from, to);
        let lane = drive.model.drive_view().unwrap().carpool;
        lane.map(|lane| (lane.whole, lane.people))
    };
    assert_eq!(told(0.0, 900.0), None);
    assert_eq!(told(910.0, 1_700.0), Some((false, Some(2))));
    assert_eq!(told(1_710.0, 2_000.0), None);

    drive.to(0.0, 1_100.0);
    assert!(drive.model.drive_view().unwrap().carpool.is_some());
    drive.send(Input::CloseNotice(Notice::Carpool));
    drive.to(1_110.0, 1_300.0);
    assert_eq!(drive.model.drive_view().unwrap().carpool, None);
}

/// A school zone in two pieces, from 1 000 to 1 800 m.
fn school_zone() -> Input {
    let piece = |id: u32, from: f64, to: f64| {
        let (a, b) = (at(from, 0.0), at(to, 0.0));
        format!(
            r#"{{"type":"way","id":{id},"tags":{{"hazard":"school_zone"}},"geometry":[{{"lat":{},"lon":{}}},{{"lat":{},"lon":{}}}]}}"#,
            a.lat(),
            a.lng(),
            b.lat(),
            b.lng()
        )
    };
    let answer = format!(
        r#"{{"elements":[{},{}]}}"#,
        piece(1, 1_000.0, 1_400.0),
        piece(2, 1_400.0, 1_800.0)
    );
    let rules = read_road_rules(answer.as_bytes(), &road()).unwrap();
    assert_eq!(rules.schools.len(), 1);
    Input::SetRoadRules(Arc::new(rules))
}

#[test]
fn a_school_zone_is_told_once_before_it_and_shown_until_left() {
    let mut drive = Drive::new();
    drive.send(school_zone());
    drive.to(0.0, 800.0);
    assert_eq!(drive.count(Event::SchoolZoneAhead), 0);
    drive.to(810.0, 900.0);
    assert_eq!(drive.count(Event::SchoolZoneAhead), 1);
    let ahead = drive.model.drive_view().unwrap().school.unwrap();
    assert!((ahead.get() - 100.0).abs() < 5.0, "{ahead:?}");
    drive.to(910.0, 1_700.0);
    assert_eq!(drive.count(Event::SchoolZoneAhead), 1);
    assert_eq!(
        drive.model.drive_view().unwrap().school,
        Some(Meters::new(0.0))
    );
    drive.to(1_710.0, 1_900.0);
    assert_eq!(drive.model.drive_view().unwrap().school, None);
}

#[test]
fn a_school_zone_is_neither_told_nor_shown_with_its_switch_off() {
    let mut drive = Drive::new();
    drive.send(school_zone());
    drive.send(Input::SetAssist(Assist::SchoolZones, false));
    drive.to(0.0, 1_200.0);
    assert_eq!(drive.count(Event::SchoolZoneAhead), 0);
    assert_eq!(drive.model.drive_view().unwrap().school, None);
}
