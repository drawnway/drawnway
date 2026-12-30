//! Leaving the line: what is asked for, what is said, and that the line stays as it was.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline, Timestamp};
use dw_nav::{Fix, RouteKind};
use dw_route::{Route, infer_maneuvers};
use dw_voice::{Locale, Units};

use crate::{
    Effect, EffectId, EffectResult, Event, Input, Model, Settings, Sign, WayBackMode, step,
};

const DEGREE_M: f64 = 111_195.0;
const LEFT: &str = "you have left the route";
const GUIDING: &str = "you have left the route, guiding you back";
const RECALCULATING: &str = "you have left the route, recalculating";
const BACK: &str = "you are back on the route";

fn at(east_m: f64, north_m: f64) -> LatLng {
    LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
}

fn route(points: &[(f64, f64)]) -> Arc<Route> {
    let line = Polyline::new(points.iter().map(|&(e, n)| at(e, n)).collect()).unwrap();
    let maneuvers = infer_maneuvers(&line);
    Arc::new(Route::new(line, maneuvers).unwrap())
}

/// East for a kilometer, then north for one.
fn corner() -> Arc<Route> {
    route(&[(0.0, 0.0), (1_000.0, 0.0), (1_000.0, 1_000.0)])
}

/// What the platform does with a request, given where the driver is.
type Answer = Option<fn((f64, f64)) -> Input>;

struct Drive {
    model: Model,
    answer: Answer,
    clock_s: u64,
    place: (f64, f64),
    /// How long an utterance lasts, in seconds.
    speech_s: u64,
    playing: Option<(EffectId, u64)>,
    spoken: Vec<String>,
    events: Vec<Event>,
    /// The seconds at which the road service was asked.
    asked: Vec<u64>,
}

impl Drive {
    fn new(route: &Arc<Route>, kind: RouteKind, mode: WayBackMode, answer: Answer) -> Self {
        let model = Model::new(Settings {
            locale: Some(Locale::En),
            way_back: mode,
            ..Settings::default()
        })
        .unwrap();
        let mut drive = Self {
            model,
            answer,
            clock_s: 0,
            place: (0.0, 0.0),
            speech_s: 1,
            playing: None,
            spoken: Vec::new(),
            events: Vec::new(),
            asked: Vec::new(),
        };
        drive.send(Input::StartTrip {
            route: Arc::clone(route),
            kind,
        });
        drive
    }

    fn send(&mut self, input: Input) {
        let output = step(&mut self.model, input, Timestamp::new(self.clock_s * 1_000));
        self.events.extend(output.events);
        for effect in output.effects {
            match effect {
                Effect::Speak { id, text, .. } => {
                    self.spoken.push(text.to_lowercase());
                    self.playing = Some((id, self.clock_s + self.speech_s));
                }
                Effect::Cancel(id) => {
                    if self.playing.is_some_and(|playing| playing.0 == id) {
                        self.playing = None;
                    }
                }
            }
        }
    }

    /// Drives straight to a place at so many meters a second, asking whenever it is due.
    fn go(&mut self, to: (f64, f64), speed_mps: f64) {
        let from = self.place;
        let bearing: Bearing = at(from.0, from.1).bearing_to(at(to.0, to.1));
        let length = (to.0 - from.0).hypot(to.1 - from.1);
        let mut gone = 0.0;
        while gone < length {
            gone = (gone + speed_mps).min(length);
            self.clock_s += 1;
            let part = gone / length;
            self.place = (
                from.0 + (to.0 - from.0) * part,
                from.1 + (to.1 - from.1) * part,
            );
            if let Some((id, _)) = self.playing.take_if(|playing| playing.1 <= self.clock_s) {
                self.send(Input::EffectResult {
                    id,
                    result: EffectResult::SpeechDone,
                });
            }
            self.send(Input::Location(Fix {
                position: at(self.place.0, self.place.1),
                accuracy: Meters::new(5.0),
                speed: Some(Kph::from_meters_per_second(speed_mps)),
                bearing: Some(bearing),
                time_ms: self.clock_s * 1_000,
            }));
            if self.model.way_back_due() {
                self.asked.push(self.clock_s);
                self.send(Input::WayBackAsked);
                if let Some(answer) = self.answer {
                    self.send(answer(self.place));
                }
            }
        }
    }

    fn said(&self, text: &str) -> usize {
        self.spoken.iter().filter(|said| *said == text).count()
    }
}

/// On to the next street, up it and back to the line of [`corner`].
fn around_the_block(from: (f64, f64)) -> Input {
    Input::SetWayBack(vec![
        at(from.0, from.1),
        at(1_200.0, 0.0),
        at(1_200.0, 300.0),
        at(1_000.0, 300.0),
    ])
}

/// A path the driver of these tests never takes.
fn elsewhere(from: (f64, f64)) -> Input {
    Input::SetWayBack(vec![at(from.0, from.1), at(from.0 + 900.0, from.1)])
}

fn error(_: (f64, f64)) -> Input {
    Input::WayBackFailed
}

#[test]
fn a_missed_turn_gives_a_way_back_with_its_turns_and_leaves_the_line_as_it_is() {
    let route = corner();
    let before = route.line().points().to_vec();
    let mut drive = Drive::new(
        &route,
        RouteKind::Drawn,
        WayBackMode::Automatic,
        Some(around_the_block),
    );
    drive.go((1_000.0, 0.0), 10.0);
    let missed_at = drive.clock_s;
    drive.spoken.clear();

    drive.go((1_140.0, 0.0), 10.0);

    assert_eq!(drive.asked.len(), 1);
    assert!(drive.asked[0] - missed_at <= 10, "{:?}", drive.asked);
    assert_eq!(drive.said(GUIDING), 1, "{:?}", drive.spoken);
    assert_eq!(drive.said(LEFT), 0);
    let turn = |said: &String| said.contains("turn left");
    let guiding = drive
        .spoken
        .iter()
        .position(|said| said == GUIDING)
        .unwrap();
    assert!(
        drive.spoken[guiding..].iter().any(turn),
        "{:?}",
        drive.spoken
    );
    let next = drive.model.drive_view().unwrap().next.unwrap();
    assert_eq!(next.sign, Sign::Left);
    assert!((50.0..70.0).contains(&next.distance.get()), "{next:?}");

    drive.go((1_200.0, 0.0), 10.0);
    drive.go((1_200.0, 300.0), 10.0);
    drive.go((1_000.0, 300.0), 10.0);
    drive.go((1_000.0, 500.0), 10.0);

    assert!(drive.events.contains(&Event::BackOnRoute));
    assert_eq!(drive.asked.len(), 1);
    assert!(!drive.model.drive_view().unwrap().off_route);
    let trip = drive.model.trip().unwrap();
    assert!(Arc::ptr_eq(trip.route(), &route));
    assert_eq!(trip.route().line().points(), before);
}

#[test]
fn a_turn_of_the_way_back_cut_by_new_units_is_said_again_in_them() {
    let mut drive = Drive::new(
        &corner(),
        RouteKind::Drawn,
        WayBackMode::Automatic,
        Some(around_the_block),
    );
    drive.go((1_140.0, 0.0), 10.0);
    drive.go((1_145.0, 0.0), 1.0);
    drive.speech_s = 5;
    drive.send(Input::RepeatPrompt);
    let before = drive.spoken.len();

    drive.send(Input::SetUnits(Units::Imperial));
    drive.go((1_150.0, 0.0), 1.0);

    let said = &drive.spoken[before..];
    assert!(
        matches!(said, [text] if text.contains("turn left") && !text.contains("meter")),
        "{:?}",
        drive.spoken
    );
}

#[test]
fn a_turn_of_the_way_back_is_not_said_after_joining_the_line() {
    let route = route(&[(0.0, 0.0), (3_000.0, 0.0)]);
    let to_the_line = |from: (f64, f64)| {
        Input::SetWayBack(vec![
            at(from.0, from.1),
            at(from.0 + 60.0, from.1),
            at(from.0 + 60.0, 0.0),
        ])
    };
    let mut drive = Drive::new(
        &route,
        RouteKind::Drawn,
        WayBackMode::Automatic,
        Some(to_the_line),
    );
    drive.go((300.0, 0.0), 20.0);
    // The voice is held up with what it says first, so the turns wait behind it.
    drive.speech_s = 12;
    drive.go((300.0, 100.0), 20.0);
    assert_eq!(drive.said(GUIDING), 1, "{:?}", drive.spoken);
    drive.go((360.0, 100.0), 20.0);
    drive.go((360.0, 0.0), 20.0);
    drive.go((900.0, 0.0), 20.0);

    assert!(drive.events.contains(&Event::BackOnRoute));
    let turns = drive.spoken.iter().filter(|said| said.contains("turn"));
    assert_eq!(turns.count(), 0, "{:?}", drive.spoken);
    assert_eq!(drive.said("you are back on the route"), 1);
}

#[test]
fn leaving_on_purpose_makes_three_requests_and_then_offers_the_button() {
    let mut drive = Drive::new(
        &corner(),
        RouteKind::Drawn,
        WayBackMode::Automatic,
        Some(elsewhere),
    );
    drive.go((500.0, 0.0), 10.0);
    drive.go((500.0, -3_000.0), 10.0);

    assert_eq!(drive.asked.len(), 3, "{:?}", drive.asked);
    let gaps = drive.asked.windows(2).map(|pair| pair[1] - pair[0]);
    assert!(gaps.min().unwrap() >= 10, "{:?}", drive.asked);
    assert!(drive.model.way_back_offered());
    assert_eq!(drive.said(GUIDING), 1);
}

#[test]
fn errors_space_the_requests_out_and_the_line_is_still_pointed_at() {
    let mut drive = Drive::new(
        &corner(),
        RouteKind::Drawn,
        WayBackMode::Automatic,
        Some(error),
    );
    drive.go((500.0, 0.0), 10.0);
    drive.go((500.0, -1_800.0), 10.0);

    let first = drive.asked[0];
    let after: Vec<u64> = drive.asked.iter().map(|second| second - first).collect();
    assert_eq!(after, [0, 20, 60, 120]);
    assert_eq!((drive.said(LEFT), drive.said(GUIDING)), (1, 0));
    let view = drive.model.drive_view().unwrap();
    assert!(view.off_route_by.is_some() && view.turn_toward.is_some());
    assert!(drive.model.way_back_offered());
}

#[test]
fn a_driver_who_gets_no_answer_hears_that_they_left_the_line_all_the_same() {
    let mut drive = Drive::new(&corner(), RouteKind::Drawn, WayBackMode::Automatic, None);
    drive.go((500.0, 0.0), 10.0);
    drive.go((500.0, -100.0), 10.0);
    let left = drive.asked[0];
    drive.go((500.0, -400.0), 10.0);

    assert_eq!(drive.asked, [left]);
    assert_eq!(drive.said(LEFT), 1, "{:?}", drive.spoken);
}

#[test]
fn ask_and_never_send_nothing_on_their_own() {
    for (mode, offered) in [(WayBackMode::Ask, true), (WayBackMode::Never, false)] {
        for kind in [RouteKind::Drawn, RouteKind::Calculated] {
            let mut drive = Drive::new(&corner(), kind, mode, Some(elsewhere));
            drive.go((500.0, 0.0), 10.0);
            drive.go((500.0, -900.0), 10.0);

            assert!(drive.asked.is_empty(), "{mode:?} {kind:?}");
            assert_eq!(drive.said(LEFT), 1, "{mode:?} {kind:?}");
            assert_eq!(drive.model.way_back_offered(), offered);
        }
    }
}

#[test]
fn the_way_to_a_charger_is_asked_for_whatever_was_chosen_for_leaving_the_line() {
    for mode in [WayBackMode::Ask, WayBackMode::Never] {
        let mut drive = Drive::new(&corner(), RouteKind::Drawn, mode, Some(elsewhere));
        drive.go((500.0, 0.0), 10.0);
        drive.send(Input::SetChargerStop(true));
        drive.go((500.0, -400.0), 10.0);
        assert!(!drive.asked.is_empty(), "{mode:?}");

        let asked = drive.asked.len();
        drive.send(Input::SetChargerStop(false));
        drive.go((500.0, -900.0), 10.0);
        assert_eq!(drive.asked.len(), asked, "{mode:?}");
    }
}

#[test]
fn a_way_to_one_place_is_not_followed_once_the_driver_goes_to_another() {
    for to_charger in [true, false] {
        let mut drive = Drive::new(
            &corner(),
            RouteKind::Drawn,
            WayBackMode::Automatic,
            Some(around_the_block),
        );
        drive.go((1_000.0, 0.0), 10.0);
        while !drive.model.trip().unwrap().has_way_back() {
            let east = drive.place.0 + 10.0;
            assert!(east < 1_200.0, "no way was held");
            drive.go((east, 0.0), 10.0);
        }

        drive.send(Input::SetChargerStop(to_charger));

        assert!(!drive.model.trip().unwrap().has_way_back(), "{to_charger}");
    }
}

#[test]
fn a_calculated_route_is_calculated_again_once_within_ten_seconds() {
    let another = |from: (f64, f64)| Input::ChangeRoute {
        route: route(&[from, (1_200.0, 0.0), (1_200.0, 1_000.0), (1_000.0, 1_000.0)]),
        kind: RouteKind::Calculated,
        rerouted: true,
    };
    let before = corner();
    let mut drive = Drive::new(
        &before,
        RouteKind::Calculated,
        WayBackMode::Automatic,
        Some(another),
    );
    assert!(drive.model.reroutes());
    drive.go((1_000.0, 0.0), 10.0);
    let missed_at = drive.clock_s;
    drive.go((1_200.0, 0.0), 10.0);
    drive.go((1_200.0, 600.0), 10.0);

    assert_eq!(drive.asked.len(), 1, "{:?}", drive.asked);
    assert!(drive.asked[0] - missed_at <= 10, "{:?}", drive.asked);
    assert_eq!(drive.said(RECALCULATING), 1, "{:?}", drive.spoken);
    assert_eq!(drive.said(LEFT), 0, "{:?}", drive.spoken);
    assert!(!drive.model.drive_view().unwrap().off_route);
    assert!(!Arc::ptr_eq(drive.model.trip().unwrap().route(), &before));
}

#[test]
fn new_routes_left_one_after_the_other_stop_being_asked_for() {
    let eastward = |from: (f64, f64)| Input::ChangeRoute {
        route: route(&[from, (from.0 + 900.0, from.1)]),
        kind: RouteKind::Calculated,
        rerouted: true,
    };
    let mut drive = Drive::new(
        &corner(),
        RouteKind::Calculated,
        WayBackMode::Automatic,
        Some(eastward),
    );
    drive.go((500.0, 0.0), 10.0);
    drive.go((500.0, -3_000.0), 10.0);

    assert_eq!(drive.asked.len(), 3, "{:?}", drive.asked);
    assert_eq!(drive.said(RECALCULATING), 1, "{:?}", drive.spoken);
    assert!(drive.model.way_back_offered());
}

#[test]
fn a_way_back_asked_for_a_route_that_was_changed_is_not_taken() {
    let mut drive = Drive::new(&corner(), RouteKind::Drawn, WayBackMode::Automatic, None);
    drive.go((500.0, 0.0), 10.0);
    drive.go((500.0, -100.0), 10.0);
    assert_eq!(drive.asked.len(), 1);
    // Picked long after, so it is no answer to the request.
    drive.clock_s += 120;
    drive.send(Input::ChangeRoute {
        route: corner(),
        kind: RouteKind::Drawn,
        rerouted: true,
    });
    // Off the new route too, with nothing asked for it yet.
    for step in 0..10_u32 {
        drive.clock_s += 1;
        drive.send(Input::Location(Fix {
            position: at(500.0 + f64::from(step) * 10.0, -100.0),
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(10.0)),
            bearing: None,
            time_ms: drive.clock_s * 1_000,
        }));
    }
    assert!(drive.model.drive_view().unwrap().off_route);

    drive.send(around_the_block((590.0, -100.0)));

    assert!(!drive.model.trip().unwrap().has_way_back());
}

#[test]
fn a_drawn_line_is_never_calculated_again() {
    let drive = Drive::new(&corner(), RouteKind::Drawn, WayBackMode::Automatic, None);
    assert!(!drive.model.reroutes());
}

/// Off the line and back onto it, at `east_m` of a long straight road.
fn swerve(drive: &mut Drive, east_m: f64) {
    drive.go((east_m, 0.0), 10.0);
    drive.go((east_m + 60.0, -120.0), 10.0);
    drive.go((east_m + 120.0, 0.0), 10.0);
    drive.go((east_m + 180.0, 0.0), 10.0);
}

#[test]
fn leaving_the_line_again_at_once_is_not_said_again() {
    let straight = route(&[(0.0, 0.0), (5_000.0, 0.0)]);
    let mut drive = Drive::new(&straight, RouteKind::Drawn, WayBackMode::Never, None);
    swerve(&mut drive, 500.0);
    swerve(&mut drive, 700.0);
    swerve(&mut drive, 900.0);

    let left = drive
        .events
        .iter()
        .filter(|event| **event == Event::LeftRoute);
    assert_eq!(left.count(), 3, "the screen shows each");
    assert_eq!(drive.said(LEFT), 1, "{:?}", drive.spoken);
    assert_eq!(drive.said(BACK), 1, "{:?}", drive.spoken);

    // The line was followed for a while: this is another mistake.
    swerve(&mut drive, 2_000.0);
    assert_eq!(drive.said(LEFT), 2, "{:?}", drive.spoken);
}

#[test]
fn a_leaving_that_was_not_heard_silences_no_other() {
    let straight = route(&[(0.0, 0.0), (5_000.0, 0.0)]);
    let voice = |on| Input::SetAssist(crate::Assist::LeavingSaid, on);
    let mut drive = Drive::new(&straight, RouteKind::Drawn, WayBackMode::Never, None);
    drive.send(voice(false));
    drive.go((500.0, 0.0), 10.0);
    drive.go((560.0, -120.0), 10.0);
    // Turned on while still off the line.
    drive.send(voice(true));
    drive.go((620.0, 0.0), 10.0);
    swerve(&mut drive, 750.0);
    assert_eq!(drive.said(LEFT), 1, "{:?}", drive.spoken);

    let mut drive = Drive::new(
        &straight,
        RouteKind::Calculated,
        WayBackMode::Automatic,
        None,
    );
    drive.send(voice(false));
    drive.go((500.0, 0.0), 10.0);
    drive.go((560.0, -120.0), 10.0);
    drive.send(Input::WayBackAsked);
    drive.send(Input::ChangeRoute {
        route: route(&[(560.0, -120.0), (5_000.0, -120.0)]),
        kind: RouteKind::Calculated,
        rerouted: true,
    });
    drive.send(voice(true));
    drive.go((640.0, -120.0), 10.0);
    drive.go((640.0, -300.0), 10.0);
    let told = drive.said(LEFT) + drive.said(RECALCULATING);
    assert_eq!(told, 1, "{:?}", drive.spoken);
}

#[test]
fn a_driver_who_turned_it_off_sees_that_they_left_and_hears_nothing_of_it() {
    let straight = route(&[(0.0, 0.0), (5_000.0, 0.0)]);
    for (kind, mode, answer) in [
        (RouteKind::Drawn, WayBackMode::Never, None),
        (
            RouteKind::Drawn,
            WayBackMode::Automatic,
            Some(elsewhere as fn(_) -> _),
        ),
        (
            RouteKind::Drawn,
            WayBackMode::Automatic,
            Some(error as fn(_) -> _),
        ),
        (
            RouteKind::Calculated,
            WayBackMode::Automatic,
            Some(error as fn(_) -> _),
        ),
    ] {
        let mut drive = Drive::new(&straight, kind, mode, answer);
        drive.send(Input::SetAssist(crate::Assist::LeavingSaid, false));
        swerve(&mut drive, 500.0);

        assert!(drive.events.contains(&Event::LeftRoute));
        assert!(drive.events.contains(&Event::BackOnRoute));
        for text in [LEFT, GUIDING, RECALCULATING, BACK] {
            assert_eq!(drive.said(text), 0, "{:?}", drive.spoken);
        }
    }
}
