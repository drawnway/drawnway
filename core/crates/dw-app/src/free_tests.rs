//! Drives with no route: what is told of, and what is not.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Timestamp};
use dw_nav::Fix;
use dw_route::{Camera, RoadPoints, SpeedLimitSource, WatchedWay};
use dw_voice::{Locale, Units, Verbosity};

use crate::{
    CameraKind, Event, FloodsAround, HazardKind, Input, Model, OwnAlert, OwnAlertKind,
    RoadLimitShown, Settings, step,
};

const SPEED_MPS: f64 = 10.0;
const EAST: f64 = 90.0;

fn start() -> LatLng {
    LatLng::new(48.0, 2.0).unwrap()
}

/// A position `east` meters along the way driven and `north` meters to the side of it.
fn at(east: f64, north: f64) -> LatLng {
    start()
        .destination(Bearing::new(EAST), Meters::new(east))
        .destination(Bearing::new(0.0), Meters::new(north))
}

fn cameras(positions: &[LatLng]) -> Arc<RoadPoints> {
    Arc::new(RoadPoints {
        cameras: positions
            .iter()
            .map(|&position| Camera {
                position,
                limit_kph: Some(60),
            })
            .collect(),
        ..RoadPoints::default()
    })
}

fn model() -> Model {
    Model::new(Settings {
        locale: Some(Locale::En),
        verbosity: Verbosity::Full,
        units: Units::Metric,
        speed_limit_kph: None,
        speed_tolerance_kph: crate::DEFAULT_SPEED_TOLERANCE_KPH,
        speed_tolerance_percent: 0,
        break_after_min: None,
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
        way_back: crate::WayBackMode::default(),
        assists: crate::Assists::default(),
        quiet: crate::QuietAlerts::default(),
    })
    .unwrap()
}

struct Drive {
    model: Model,
    events: Vec<Event>,
    second: u64,
}

impl Drive {
    fn new(points: Arc<RoadPoints>) -> Self {
        let mut drive = Self {
            model: model(),
            events: Vec::new(),
            second: 0,
        };
        drive.send(Input::StartFreeDrive);
        drive.read(points);
        drive
    }

    fn read(&mut self, points: Arc<RoadPoints>) {
        self.send(Input::SetAroundPoints {
            points,
            at: start(),
        });
    }

    fn send(&mut self, input: Input) {
        let output = step(&mut self.model, input, Timestamp::new(self.second * 1_000));
        self.events.extend(output.events);
    }

    fn fix(&mut self, position: LatLng, speed_mps: f64, heading: Option<f64>) {
        self.second += 1;
        self.send(Input::Location(Fix {
            position,
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(speed_mps)),
            bearing: heading.map(Bearing::new),
            time_ms: self.second * 1_000,
        }));
    }

    /// Drives east from `from` to `to` meters, one position a second.
    fn east(&mut self, from: f64, to: f64) {
        let mut east = from;
        while east <= to {
            self.fix(at(east, 0.0), SPEED_MPS, Some(EAST));
            east += SPEED_MPS;
        }
    }

    fn told(&self, event: Event) -> usize {
        self.events.iter().filter(|&&one| one == event).count()
    }
}

#[test]
fn a_camera_that_looks_the_other_way_is_not_told_of() {
    let spot = at(600.0, 5.0);
    let watched = |degrees| {
        let mut points = Arc::unwrap_or_clone(cameras(&[spot]));
        points.watched = vec![WatchedWay {
            position: spot,
            heading: Bearing::new(degrees),
        }];
        Arc::new(points)
    };
    let told = |degrees| {
        let mut drive = Drive::new(watched(degrees));
        drive.east(0.0, 400.0);
        drive.told(Event::CameraAhead)
    };

    assert_eq!(told(EAST + 180.0), 0);
    assert_eq!(told(EAST), 1);
}

#[test]
fn a_camera_ahead_is_told_of_once_and_leaves_the_screen_when_passed() {
    let mut drive = Drive::new(cameras(&[at(600.0, 5.0)]));

    drive.east(0.0, 400.0);

    assert_eq!(drive.told(Event::CameraAhead), 1);
    let camera = drive.model.drive_view().unwrap().camera.unwrap();
    assert_eq!(camera.kind, CameraKind::Speed);
    assert_eq!(camera.limit_kph, Some(60));
    let distance = camera.distance.unwrap().get();
    assert!((distance - 200.0).abs() < 5.0, "{distance}");

    drive.east(410.0, 700.0);

    assert_eq!(drive.told(Event::CameraAhead), 1);
    assert_eq!(drive.model.drive_view().unwrap().camera, None);
}

#[test]
fn a_camera_on_the_screen_goes_where_the_law_forbids_the_warning() {
    let mut drive = Drive::new(cameras(&[at(600.0, 5.0)]));
    drive.east(0.0, 400.0);
    assert!(drive.model.drive_view().unwrap().camera.is_some());

    let mut points = cameras(&[at(600.0, 5.0)]);
    Arc::make_mut(&mut points).countries = vec!["DE".to_owned()];
    drive.read(points);

    assert_eq!(drive.model.drive_view().unwrap().camera, None);
}

#[test]
fn a_camera_behind_beside_or_across_the_way_is_not_told_of() {
    // Behind the start, on a street 60 m to the side, and far off the way ahead.
    let points = cameras(&[at(-100.0, 0.0), at(300.0, 60.0), at(100.0, -200.0)]);
    let mut drive = Drive::new(points);

    drive.east(0.0, 600.0);

    assert_eq!(drive.told(Event::CameraAhead), 0);
    assert_eq!(drive.model.drive_view().unwrap().camera, None);
}

#[test]
fn a_receiver_that_always_says_north_does_not_hide_which_way_the_vehicle_goes() {
    // One camera ahead of a drive east, and one north of its start.
    let north = LatLng::destination(start(), Bearing::new(0.0), Meters::new(120.0));
    let mut drive = Drive::new(cameras(&[at(600.0, 0.0), north]));

    let mut east = 0.0;
    while east <= 400.0 {
        drive.fix(at(east, 0.0), SPEED_MPS, Some(0.0));
        east += SPEED_MPS;
    }

    assert_eq!(drive.told(Event::CameraAhead), 1);
    let view = drive.model.drive_view().unwrap();
    let distance = view.camera.unwrap().distance.unwrap().get();
    assert!((distance - 200.0).abs() < 5.0, "{distance}");
    assert!((view.bearing.degrees() - EAST).abs() < 1.0);
}

#[test]
fn a_vehicle_heading_the_other_way_is_not_told_of_the_camera() {
    let mut drive = Drive::new(cameras(&[at(300.0, 0.0)]));

    for step in 0..20 {
        let east = 100.0 - f64::from(step) * SPEED_MPS;
        drive.fix(at(east, 0.0), SPEED_MPS, Some(270.0));
    }

    assert_eq!(drive.told(Event::CameraAhead), 0);
}

#[test]
fn standing_still_or_with_no_heading_nothing_new_is_told() {
    let mut drive = Drive::new(cameras(&[at(200.0, 0.0)]));

    for _ in 0..5 {
        drive.fix(at(0.0, 0.0), 0.0, Some(EAST));
    }
    for _ in 0..5 {
        drive.fix(at(0.0, 0.0), SPEED_MPS, None);
    }

    assert_eq!(drive.told(Event::CameraAhead), 0);
}

#[test]
fn one_position_toward_a_camera_is_not_enough() {
    let mut drive = Drive::new(cameras(&[at(200.0, 0.0)]));

    drive.fix(at(0.0, 0.0), SPEED_MPS, Some(EAST));

    assert_eq!(drive.told(Event::CameraAhead), 0);
}

#[test]
fn points_read_mid_drive_are_told_of_and_those_told_before_are_not_again() {
    let first = at(400.0, 0.0);
    let mut drive = Drive::new(cameras(&[first]));
    drive.east(0.0, 200.0);
    assert_eq!(drive.told(Event::CameraAhead), 1);

    drive.read(cameras(&[first, at(900.0, 0.0)]));
    drive.east(210.0, 300.0);
    assert_eq!(drive.told(Event::CameraAhead), 1);
    drive.east(310.0, 800.0);

    assert_eq!(drive.told(Event::CameraAhead), 2);
}

#[test]
fn a_camera_far_behind_is_told_of_again_on_the_way_back_to_it() {
    let mut drive = Drive::new(cameras(&[at(300.0, 0.0)]));
    drive.east(0.0, 700.0);

    for step in 0..60 {
        let east = 700.0 - f64::from(step) * SPEED_MPS;
        drive.fix(at(east, 0.0), SPEED_MPS, Some(270.0));
    }

    assert_eq!(drive.told(Event::CameraAhead), 2);
}

#[test]
fn bumps_and_crossings_ahead_are_told_of() {
    let points = Arc::new(RoadPoints {
        bumps: vec![at(300.0, 0.0), at(300.0, 40.0)],
        crossings: vec![at(600.0, 0.0)],
        ..RoadPoints::default()
    });
    let mut drive = Drive::new(points);

    drive.east(0.0, 280.0);
    let hazard = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(hazard.kind, HazardKind::SpeedBump);
    drive.east(290.0, 590.0);

    assert_eq!(drive.told(Event::HazardAhead), 2);
}

#[test]
fn a_switch_turned_off_leaves_the_point_to_be_told_of_when_it_goes_on() {
    let mut drive = Drive::new(cameras(&[at(400.0, 0.0)]));
    drive.send(Input::SetCameraAlerts(false));
    drive.east(0.0, 200.0);
    assert_eq!(drive.told(Event::CameraAhead), 0);

    drive.send(Input::SetCameraAlerts(true));
    drive.east(210.0, 250.0);

    assert_eq!(drive.told(Event::CameraAhead), 1);
}

#[test]
fn nothing_is_said_of_a_camera_where_the_law_forbids_it() {
    let mut points = Arc::unwrap_or_clone(cameras(&[at(300.0, 0.0)]));
    points.countries = vec!["DE".to_owned()];
    let mut drive = Drive::new(Arc::new(points));

    drive.east(0.0, 250.0);

    assert_eq!(drive.told(Event::CameraAhead), 0);
}

#[test]
fn a_drive_with_no_route_has_no_turn_arrival_or_line_to_leave() {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));

    drive.east(0.0, 300.0);

    let view = drive.model.drive_view().unwrap();
    assert!(view.next.is_none() && view.time_left.is_none() && !view.off_route);
    assert_eq!(view.road_limit, None);
    assert_eq!(drive.events, vec![Event::TripStarted]);
}

#[test]
fn stopping_sums_the_drive_up_and_keeps_the_way_driven() {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    drive.east(0.0, 500.0);

    drive.send(Input::StopTrip);

    let summary = drive.model.summary().unwrap();
    assert!((summary.distance.get() - 500.0).abs() < 2.0);
    assert!((summary.duration.get() - 50.0).abs() < 0.5);
    assert!(!summary.arrived);
    assert!(drive.model.has_driven_way());
    assert!(drive.model.driven_gpx().is_some());
    assert_eq!(drive.told(Event::TripStopped), 1);
    assert_eq!(drive.model.drive_view(), None);
}

#[test]
fn a_paused_drive_follows_nothing_and_picks_up_again() {
    let mut drive = Drive::new(cameras(&[at(400.0, 0.0)]));
    drive.send(Input::PauseTrip);
    drive.east(0.0, 200.0);
    assert_eq!(drive.told(Event::CameraAhead), 0);

    drive.send(Input::ResumeTrip);
    drive.east(210.0, 250.0);

    assert_eq!(drive.told(Event::CameraAhead), 1);
}

#[test]
fn the_way_moved_during_a_pause_is_not_driven() {
    let mut drive = Drive::new(cameras(&[]));
    drive.east(0.0, 100.0);
    drive.send(Input::PauseTrip);
    // Half an hour on a ferry: a vehicle could have driven that far in the time.
    drive.second += 1_800;
    drive.send(Input::ResumeTrip);
    drive.east(10_000.0, 10_100.0);
    drive.send(Input::StopTrip);

    let driven = drive.model.summary().unwrap().distance.get();
    assert!((driven - 200.0).abs() < 1.0, "{driven}");
}

#[test]
fn the_limit_of_the_road_is_asked_for_shown_and_warned_of() {
    let mut drive = Drive::new(cameras(&[]));
    drive.send(Input::SetRoadLimitShown(RoadLimitShown::Signed));
    drive.send(Input::SetSpeedLimit(Some(110)));
    let limit = |drive: &Drive| {
        drive
            .model
            .drive_view()
            .unwrap()
            .road_limit
            .map(|it| it.kph)
    };
    drive.fix(at(0.0, 0.0), SPEED_MPS, Some(EAST));
    assert_eq!(drive.model.ask_road_here(), None, "one position is no road");

    drive.east(10.0, 60.0);
    assert!(drive.model.ask_road_here().is_some());
    assert_eq!(drive.model.ask_road_here(), None, "asked once");
    drive.send(Input::SetLimitHere(Some((30, SpeedLimitSource::Signed))));
    assert_eq!(limit(&drive), Some(30));
    // 36 km/h is far under what the driver chose, and over the sign of this road by a margin.
    drive.east(70.0, 100.0);
    assert_eq!(drive.told(Event::Speeding), 1);

    drive.east(110.0, 170.0);
    assert!(
        drive.model.ask_road_here().is_some(),
        "the vehicle moved on"
    );
    drive.send(Input::SetLimitHere(Some((50, SpeedLimitSource::Default))));
    assert_eq!(
        limit(&drive),
        None,
        "an estimate, and only signs are wanted"
    );
    drive.send(Input::SetRoadLimitShown(RoadLimitShown::SignedAndEstimated));
    assert_eq!(limit(&drive), Some(50));

    drive.east(180.0, 700.0);
    assert_eq!(limit(&drive), None, "too far back to hold here");
}

#[test]
fn a_turn_asks_for_the_limit_again_and_a_pause_forgets_it() {
    let mut drive = Drive::new(cameras(&[]));
    drive.send(Input::SetRoadLimitShown(RoadLimitShown::Signed));
    drive.east(0.0, 60.0);
    assert!(drive.model.ask_road_here().is_some());
    drive.send(Input::SetLimitHere(Some((60, SpeedLimitSource::Signed))));
    for north in 1..=4 {
        drive.fix(at(60.0, f64::from(north) * 10.0), SPEED_MPS, Some(0.0));
    }
    assert!(drive.model.ask_road_here().is_some());

    drive.send(Input::PauseTrip);
    drive.send(Input::ResumeTrip);
    drive.fix(at(60.0, 50.0), SPEED_MPS, Some(0.0));
    assert_eq!(drive.model.drive_view().unwrap().road_limit, None);
}

#[test]
fn the_sign_is_warned_of_with_no_speed_of_ones_own_and_an_estimate_is_not() {
    let mut drive = Drive::new(cameras(&[]));
    drive.send(Input::SetRoadLimitShown(RoadLimitShown::SignedAndEstimated));
    drive.send(Input::SetSignWarning(true));
    drive.east(0.0, 60.0);
    assert!(drive.model.ask_road_here().is_some());
    drive.send(Input::SetLimitHere(Some((30, SpeedLimitSource::Default))));
    drive.east(70.0, 100.0);
    assert_eq!(
        drive.told(Event::Speeding),
        0,
        "an estimate warns of nothing"
    );

    drive.east(110.0, 170.0);
    assert!(drive.model.ask_road_here().is_some());
    drive.send(Input::SetLimitHere(Some((30, SpeedLimitSource::Signed))));
    drive.east(180.0, 200.0);
    assert_eq!(drive.told(Event::Speeding), 1);

    drive.send(Input::SetSignWarning(false));
    assert!(!drive.model.drive_view().unwrap().speeding, "turned off");
}

#[test]
fn the_speed_the_driver_chose_is_warned_of() {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    drive.send(Input::SetSpeedLimit(Some(20)));

    drive.east(0.0, 50.0);

    assert_eq!(drive.told(Event::Speeding), 1);
    assert!(drive.model.drive_view().unwrap().speeding);
}

#[test]
fn the_points_are_asked_for_again_as_the_vehicle_moves_on() {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    assert_eq!(drive.model.points_due(), None, "no position yet");

    drive.east(0.0, 900.0);
    assert_eq!(drive.model.points_due(), None);
    drive.east(910.0, 1_100.0);

    assert_eq!(drive.model.points_due(), Some(at(1_100.0, 0.0)));
    drive.send(Input::StopTrip);
    assert_eq!(drive.model.points_due(), None);
}

#[test]
fn a_hole_the_driver_marked_is_told_with_no_route() {
    let mut drive = Drive::new(cameras(&[]));
    drive.send(Input::SetOwnAlerts(vec![OwnAlert {
        id: 1,
        kind: OwnAlertKind::Hole,
        position: at(600.0, 0.0),
        course: Bearing::new(EAST),
    }]));
    drive.east(0.0, 700.0);

    assert_eq!(drive.told(Event::OwnAlertAhead), 1);
}

const DEGREES_EAST: f64 = 90.0;

/// A road from `from` on for 400 m, `towards` that way, closed on Sundays from 7 to 17.
fn closed_road(name: &str, from: LatLng, towards: f64) -> String {
    let to = from.destination(Bearing::new(towards), Meters::new(400.0));
    let point = |at: LatLng| format!(r#"{{"lat":{},"lon":{}}}"#, at.lat(), at.lng());
    format!(
        r#"{{"type":"way","id":{},"tags":{{"name":"{name}","oneway":"yes",
        "motor_vehicle:conditional":"no @ (Su 07:00-17:00)"}},"geometry":[{},{}]}}"#,
        (from.lng() * 1e6).round(),
        point(from),
        point(to)
    )
}

/// A drive at 11 of a Sunday, or of the Monday after it, with these roads around.
fn drive_among(roads: &[String], monday: bool) -> Drive {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    // Sunday, 2026-12-27 11:00 UTC.
    let sunday = 1_798_369_200_000;
    drive.send(Input::SetClock {
        unix_ms: sunday + if monday { 86_400_000 } else { 0 },
        utc_offset_min: 0,
    });
    let file = format!(r#"{{"elements":[{}]}}"#, roads.join(","));
    let options = dw_route::RouteOptions::default();
    let read = dw_route::closed_roads_around(&[file.as_bytes()], start(), options);
    drive.send(Input::SetClosedAround {
        roads: Arc::new(read.unwrap()),
        at: start(),
    });
    drive
}

fn told_closed(drive: &Drive) -> usize {
    let closed = |event: &&Event| matches!(event, Event::HazardAhead);
    drive.events.iter().filter(closed).count()
}

#[test]
fn a_road_ahead_closed_at_this_hour_is_told_once_and_before_it() {
    // A street is two roads of the map, one after the other.
    let street = [
        closed_road("Main Street", at(600.0, 0.0), DEGREES_EAST),
        closed_road("Main Street", at(1_000.0, 0.0), DEGREES_EAST),
    ];
    let mut drive = drive_among(&street, false);
    drive.east(0.0, 300.0);
    assert_eq!(told_closed(&drive), 0, "too far off yet");
    drive.east(310.0, 500.0);
    assert_eq!(told_closed(&drive), 1);
    let ahead = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(ahead.kind, HazardKind::ClosedRoad);
    drive.east(510.0, 1_300.0);
    assert_eq!(told_closed(&drive), 1, "told again of the same street");

    let mut monday = drive_among(&street, true);
    monday.east(0.0, 1_300.0);
    assert_eq!(told_closed(&monday), 0, "it is open on Mondays");
}

#[test]
fn a_closed_road_that_is_crossed_or_runs_the_other_way_is_not_told_of() {
    let across = closed_road("Across", at(500.0, -200.0), 0.0);
    let against = closed_road("Against", at(900.0, 0.0), 270.0);
    let mut drive = drive_among(&[across, against], false);
    drive.east(0.0, 1_200.0);
    assert_eq!(told_closed(&drive), 0);
}

#[test]
fn turning_into_a_closed_road_is_told_of_at_once() {
    let mut drive = drive_among(
        &[closed_road("Main Street", at(0.0, 0.0), DEGREES_EAST)],
        false,
    );
    // It comes from the south and turns east into the road at its start.
    for north in (0..20).rev() {
        drive.fix(at(0.0, -10.0 * f64::from(north)), SPEED_MPS, Some(0.0));
    }
    assert_eq!(told_closed(&drive), 0);
    drive.east(10.0, 120.0);
    assert_eq!(told_closed(&drive), 1);
}

#[test]
fn a_closed_road_is_not_told_of_with_its_switch_off() {
    let road = closed_road("Main Street", at(500.0, 0.0), DEGREES_EAST);
    let mut drive = drive_among(&[road], false);
    drive.send(Input::SetHazardAlerts(HazardKind::ClosedRoad, false));
    drive.east(0.0, 800.0);
    assert_eq!(told_closed(&drive), 0);
}

/// The seconds since 1970 of an hour of that Sunday, in UTC.
fn sunday_at(hour: i64) -> Input {
    Input::SetClock {
        unix_ms: 1_798_369_200_000 + (hour - 11) * 3_600_000,
        utc_offset_min: 0,
    }
}

fn shows_a_hazard(drive: &Drive) -> bool {
    drive.model.drive_view().unwrap().hazard.is_some()
}

#[test]
fn a_closed_road_shown_goes_with_its_switch_and_while_standing_still() {
    let road = closed_road("Main Street", at(500.0, 0.0), DEGREES_EAST);
    let mut drive = drive_among(std::slice::from_ref(&road), false);
    drive.east(0.0, 400.0);
    assert!(shows_a_hazard(&drive));
    drive.send(Input::SetHazardAlerts(HazardKind::ClosedRoad, false));
    drive.east(410.0, 420.0);
    assert!(!shows_a_hazard(&drive));

    let mut waiting = drive_among(&[road], false);
    waiting.east(0.0, 400.0);
    waiting.send(sunday_at(17));
    for _ in 0..3 {
        waiting.fix(at(400.0, 0.0), 0.0, None);
    }
    assert!(!shows_a_hazard(&waiting), "it opened while waiting");
}

#[test]
fn a_road_open_the_way_it_is_driven_is_not_shown_as_closed_for_the_other_way() {
    let road = closed_road("Main Street", at(500.0, 0.0), DEGREES_EAST).replace(
        r#""oneway":"yes",
        "motor_vehicle:conditional":"no @ (Su 07:00-17:00)""#,
        r#""motor_vehicle:forward:conditional":"no @ (Su 07:00-12:00)",
        "motor_vehicle:backward:conditional":"no @ (Su 07:00-17:00)""#,
    );
    let mut drive = drive_among(&[road], false);
    drive.east(0.0, 400.0);
    assert!(shows_a_hazard(&drive));
    drive.send(sunday_at(13));
    drive.east(410.0, 420.0);
    assert!(!shows_a_hazard(&drive));
}

#[test]
fn a_short_road_that_closes_again_is_told_of_again() {
    let start = at(500.0, 0.0);
    let end = at(520.0, 0.0);
    let road = format!(
        r#"{{"type":"way","id":7,"tags":{{"oneway":"yes",
        "motor_vehicle:conditional":"no @ (Su 07:00-17:00)"}},"geometry":[
        {{"lat":{},"lon":{}}},{{"lat":{},"lon":{}}}]}}"#,
        start.lat(),
        start.lng(),
        end.lat(),
        end.lng()
    );
    let mut drive = drive_among(&[road], false);
    drive.east(0.0, 400.0);
    drive.send(sunday_at(17));
    drive.east(410.0, 430.0);
    drive.send(sunday_at(11));
    drive.east(440.0, 470.0);
    assert_eq!(told_closed(&drive), 2);
}

#[test]
fn the_closed_roads_are_wanted_again_farther_on_and_only_while_told_of() {
    let mut drive = drive_among(&[], false);
    drive.east(0.0, 900.0);
    assert_eq!(drive.model.closed_due(), None);
    drive.east(910.0, 1_100.0);
    assert!(drive.model.closed_due().is_some());
    drive.send(Input::SetHazardAlerts(HazardKind::ClosedRoad, false));
    assert_eq!(drive.model.closed_due(), None);
}

#[test]
fn a_second_closed_road_with_no_name_is_told_of_too() {
    let nameless =
        |from: f64| closed_road("", at(from, 0.0), DEGREES_EAST).replace(r#""name":"","#, "");
    let mut drive = drive_among(&[nameless(500.0), nameless(1_200.0)], false);
    drive.east(0.0, 1_300.0);
    assert_eq!(told_closed(&drive), 2);
}

#[test]
fn a_road_that_opens_is_no_longer_shown_as_closed() {
    let mut drive = drive_among(
        &[closed_road("Main Street", at(500.0, 0.0), DEGREES_EAST)],
        false,
    );
    drive.east(0.0, 400.0);
    assert!(drive.model.drive_view().unwrap().hazard.is_some());
    // 17:00 of the same Sunday.
    drive.send(Input::SetClock {
        unix_ms: 1_798_369_200_000 + 6 * 3_600_000,
        utc_offset_min: 0,
    });
    drive.east(410.0, 430.0);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    // Closed again, and still ahead: that is news.
    drive.send(Input::SetClock {
        unix_ms: 1_798_369_200_000,
        utc_offset_min: 0,
    });
    drive.east(440.0, 470.0);
    assert_eq!(told_closed(&drive), 2);
}

/// A road that floods, from `from` on along the way driven, `north` meters beside it.
fn flooded_road(from: f64, to: f64, north: f64) -> dw_route::FloodShape {
    dw_route::FloodShape::Road(vec![at(from, north), at(to, north)])
}

/// A drive where it rains hard, with these places that flood around.
fn drive_in_the_rain(places: Vec<dw_route::FloodShape>) -> Drive {
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    drive.send(floods(places));
    drive
}

fn floods(places: Vec<dw_route::FloodShape>) -> Input {
    Input::SetFloodsAround {
        floods: Arc::new(FloodsAround::new(places, start())),
        at: Some(start()),
    }
}

fn shown(drive: &Drive) -> Option<crate::HazardAhead> {
    drive.model.drive_view()?.hazard
}

#[test]
fn a_road_ahead_that_floods_is_told_once_before_it_with_no_route() {
    // Drawn from its far end: water does not mind the way it is drawn.
    let mut drive = drive_in_the_rain(vec![flooded_road(1_500.0, 600.0, 0.0)]);
    drive.east(0.0, 250.0);
    assert_eq!(drive.told(Event::HazardAhead), 0, "too far off yet");
    drive.east(260.0, 400.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
    let ahead = shown(&drive).unwrap();
    assert_eq!(ahead.kind, HazardKind::Flood);
    assert!((ahead.distance.get() - 200.0).abs() < 5.0, "{ahead:?}");
    drive.east(410.0, 1_600.0);
    assert_eq!(
        drive.told(Event::HazardAhead),
        1,
        "the rest of it is no news"
    );
    assert_eq!(shown(&drive), None);
}

#[test]
fn an_area_that_floods_is_told_before_the_way_enters_it() {
    let corners = [
        (500.0, -100.0),
        (900.0, -100.0),
        (900.0, 100.0),
        (500.0, 100.0),
    ];
    let area = dw_route::FloodShape::Area(corners.map(|(east, north)| at(east, north)).to_vec());
    let mut drive = drive_in_the_rain(vec![area]);
    drive.east(0.0, 480.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
    drive.east(490.0, 1_000.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
}

#[test]
fn a_road_that_floods_beside_or_across_the_way_is_not_told_of() {
    let across = dw_route::FloodShape::Road(vec![at(500.0, -300.0), at(500.0, 300.0)]);
    let mut drive = drive_in_the_rain(vec![across, flooded_road(300.0, 900.0, 60.0)]);
    drive.east(0.0, 1_000.0);
    assert_eq!(drive.told(Event::HazardAhead), 0);
}

#[test]
fn floods_close_to_one_another_are_shown_each_and_said_once() {
    let places = || {
        vec![
            flooded_road(600.0, 700.0, 0.0),
            flooded_road(1_300.0, 1_400.0, 0.0),
            flooded_road(4_000.0, 4_100.0, 0.0),
        ]
    };
    let mut drive = Drive::new(Arc::new(RoadPoints::default()));
    drive.send(floods(places()));
    let mut said = 0;
    for step in 0..410 {
        drive.second += 1;
        let position = at(f64::from(step) * SPEED_MPS, 0.0);
        let fix = Input::Location(Fix {
            position,
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
            bearing: Some(Bearing::new(EAST)),
            time_ms: drive.second * 1_000,
        });
        let output = step_of(&mut drive, fix);
        said += output;
        if step == 200 {
            // Looked for again farther on, the same places are no news.
            drive.send(floods(places()));
        }
    }
    assert_eq!(drive.told(Event::HazardAhead), 3);
    assert_eq!(said, 2);
}

/// How many sentences come of `input`. Each is spoken to its end.
fn step_of(drive: &mut Drive, input: Input) -> usize {
    let now = Timestamp::new(drive.second * 1_000);
    let output = step(&mut drive.model, input, now);
    drive.events.extend(output.events);
    let mut said = 0;
    for effect in output.effects {
        if let crate::Effect::Speak { id, .. } = effect {
            said += 1;
            drive.send(Input::EffectResult {
                id,
                result: crate::EffectResult::SpeechDone,
            });
        }
    }
    said
}

#[test]
fn when_the_rain_is_over_the_flood_leaves_the_screen_and_no_other_is_told() {
    let places = vec![
        flooded_road(600.0, 900.0, 0.0),
        flooded_road(4_000.0, 4_100.0, 0.0),
    ];
    let mut drive = drive_in_the_rain(places);
    drive.east(0.0, 400.0);
    assert!(shown(&drive).is_some());
    drive.send(floods(Vec::new()));
    drive.east(410.0, 4_200.0);
    assert_eq!(shown(&drive), None);
    assert_eq!(drive.told(Event::HazardAhead), 1);
}

#[test]
fn floods_are_looked_for_again_farther_on_and_only_while_told_of() {
    let mut drive = drive_in_the_rain(Vec::new());
    drive.east(0.0, 900.0);
    assert_eq!(drive.model.floods_due(), None);
    drive.east(910.0, 1_100.0);
    assert!(drive.model.floods_due().is_some());
    drive.send(floods(Vec::new()));
    drive.send(Input::SetFloodsAround {
        floods: Arc::default(),
        at: None,
    });
    assert!(
        drive.model.floods_due().is_some(),
        "forgotten, they are looked for again where the vehicle is"
    );
    drive.send(Input::SetHazardAlerts(HazardKind::Flood, false));
    assert_eq!(drive.model.floods_due(), None);
}

#[test]
fn a_flood_is_not_told_of_with_its_switch_off() {
    let mut drive = drive_in_the_rain(vec![flooded_road(600.0, 900.0, 0.0)]);
    drive.send(Input::SetHazardAlerts(HazardKind::Flood, false));
    drive.east(0.0, 400.0);
    assert_eq!(drive.told(Event::HazardAhead), 0);
    drive.send(Input::SetHazardAlerts(HazardKind::Flood, true));
    drive.east(410.0, 450.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
}

/// An area that floods across the way, from `from` to `to` meters along it.
fn flooded_area(from: f64, to: f64) -> dw_route::FloodShape {
    let corners = [(from, -100.0), (to, -100.0), (to, 100.0), (from, 100.0)];
    dw_route::FloodShape::Area(corners.map(|(east, north)| at(east, north)).to_vec())
}

#[test]
fn a_flood_on_the_road_right_beside_is_not_told_of() {
    let mut drive = drive_in_the_rain(vec![flooded_road(300.0, 900.0, 20.0)]);
    drive.east(0.0, 1_000.0);
    assert_eq!(drive.told(Event::HazardAhead), 0);
}

#[test]
fn an_area_only_a_few_meters_deep_is_told_before_it() {
    let mut drive = drive_in_the_rain(vec![flooded_area(603.0, 611.0)]);
    drive.east(0.0, 590.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
}

#[test]
fn a_flood_far_from_the_last_one_said_is_said_after_a_pause() {
    let mut drive = drive_in_the_rain(vec![
        flooded_road(600.0, 700.0, 0.0),
        flooded_road(5_000.0, 5_100.0, 0.0),
    ]);
    let mut said = 0;
    for east in (0..80).chain(460..500) {
        // What is driven while paused is not counted.
        if east == 460 {
            drive.send(Input::PauseTrip);
            drive.second += 300;
            drive.send(Input::ResumeTrip);
        }
        drive.second += 1;
        let fix = Input::Location(Fix {
            position: at(f64::from(east) * SPEED_MPS, 0.0),
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
            bearing: Some(Bearing::new(EAST)),
            time_ms: drive.second * 1_000,
        });
        said += step_of(&mut drive, fix);
    }
    assert_eq!(said, 2);
}

#[test]
fn a_flood_that_is_no_longer_among_those_around_leaves_the_screen() {
    let mut drive = drive_in_the_rain(vec![flooded_road(600.0, 900.0, 0.0)]);
    drive.east(0.0, 400.0);
    assert!(shown(&drive).is_some());
    drive.send(floods(vec![flooded_road(9_000.0, 9_100.0, 0.0)]));
    drive.east(410.0, 420.0);
    assert_eq!(shown(&drive), None);
}

#[test]
fn the_nearest_floods_are_kept_when_there_are_too_many() {
    // Each of them alone is nearly all that is kept, and the one ahead comes last.
    let far = |north: f64| flooded_road(0.0, 900_000.0, north);
    let mut drive = drive_in_the_rain(vec![
        far(20_000.0),
        far(21_000.0),
        flooded_road(600.0, 700.0, 0.0),
    ]);
    drive.east(0.0, 500.0);
    assert_eq!(drive.told(Event::HazardAhead), 1);
}
