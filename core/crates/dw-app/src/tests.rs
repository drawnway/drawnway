use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Polyline, Seconds, Timestamp};
use dw_nav::{Fix, RouteKind};
use dw_route::{LineNote, Maneuver, ManeuverKind, Modifier, Route, StreetName};
use dw_voice::{Locale, Units, Verbosity};

use crate::{
    Effect, EffectId, EffectResult, Event, Input, Model, RoadLimit, RoadLimitShown, Settings, Sign,
    step,
};

const SPEED_MPS: f64 = 10.0;

pub(crate) fn line(steps: &[(f64, f64)]) -> Polyline {
    let degree = 111_195.0;
    let (mut east, mut north) = (0.0, 0.0);
    let mut points = vec![LatLng::new(0.0, 0.0).unwrap()];
    for (d_east, d_north) in steps {
        east += d_east;
        north += d_north;
        points.push(LatLng::new(north / degree, east / degree).unwrap());
    }
    Polyline::new(points).unwrap()
}

/// 2 km east, a left turn onto Main Street, 500 m north.
fn route() -> Arc<Route> {
    let plain = |at: f64, kind| Maneuver {
        at: Meters::new(at),
        kind,
        modifier: None,
        street: None,
    };
    let turn = Maneuver {
        at: Meters::new(2_000.0),
        kind: ManeuverKind::Turn,
        modifier: Some(Modifier::Left),
        street: Some(StreetName {
            name: Some("Main Street".to_owned()),
            reference: None,
            exit: None,
        }),
    };
    let maneuvers = vec![
        plain(0.0, ManeuverKind::Depart),
        turn,
        plain(2_500.0, ManeuverKind::Arrive),
    ];
    Arc::new(Route::new(line(&[(2_000.0, 0.0), (0.0, 500.0)]), maneuvers).unwrap())
}

pub(crate) fn model(locale: Locale) -> Model {
    Model::new(Settings {
        locale: Some(locale),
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

/// What a platform does: plays each utterance for `speech_ms`, answers every effect.
struct Drive {
    model: Model,
    spoken: Vec<String>,
    clips: Vec<Vec<String>>,
    events: Vec<Event>,
    cancelled: Vec<EffectId>,
    /// The utterance playing and when it ends.
    playing: Option<(EffectId, u64)>,
    speech_ms: u64,
}

impl Drive {
    fn new(model: Model) -> Self {
        Self {
            model,
            spoken: Vec::new(),
            clips: Vec::new(),
            events: Vec::new(),
            cancelled: Vec::new(),
            playing: None,
            speech_ms: 2_500,
        }
    }

    fn send(&mut self, input: Input, now_ms: u64) {
        let output = step(&mut self.model, input, Timestamp::new(now_ms));
        self.events.extend(output.events);
        for effect in output.effects {
            match effect {
                Effect::Speak {
                    id, text, clips, ..
                } => {
                    self.spoken.push(text);
                    self.clips.push(clips);
                    self.playing = Some((id, now_ms + self.speech_ms));
                }
                Effect::Cancel(id) => {
                    self.cancelled.push(id);
                    if self.playing.is_some_and(|(playing, _)| playing == id) {
                        self.playing = None;
                    }
                }
            }
        }
    }

    fn along(&mut self, path: &Polyline, from: f64, to: f64, start_ms: u64) -> u64 {
        let mut along = from;
        let mut now_ms = start_ms;
        while along <= to {
            if let Some((id, _)) = self.playing.filter(|&(_, ends)| ends <= now_ms) {
                self.playing = None;
                self.send(
                    Input::EffectResult {
                        id,
                        result: EffectResult::SpeechDone,
                    },
                    now_ms,
                );
            }
            let fix = Fix {
                position: path.point_at(Meters::new(along)),
                accuracy: Meters::new(5.0),
                speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
                bearing: Some(path.bearing_at(Meters::new(along))),
                time_ms: now_ms,
            };
            self.send(Input::Location(fix), now_ms);
            along += SPEED_MPS;
            now_ms += 1_000;
        }
        now_ms
    }
}

fn drive(locale: Locale, verbosity: Verbosity) -> Drive {
    let route = route();
    let mut drive = Drive::new(model(locale));
    drive.send(Input::SetVerbosity(verbosity), 0);
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    drive.along(route.line(), 0.0, 2_500.0, 0);
    drive
}

#[test]
fn a_whole_drive_is_spoken_in_english() {
    let drive = drive(Locale::En, Verbosity::Full);
    assert_eq!(
        drive.spoken,
        vec![
            "In 1 kilometer, turn left onto Main Street",
            "In 300 meters, turn left onto Main Street",
            "Turn left onto Main Street",
            "In 300 meters, you will arrive at your destination",
            "You have arrived at your destination",
        ]
    );
    assert_eq!(drive.events, vec![Event::TripStarted, Event::Arrived]);
    assert!(drive.model.trip().is_none());
    assert_eq!(drive.model.stale_results(), 0);
    assert_eq!(drive.model.unrendered_prompts(), 0);
}

#[test]
fn stopping_after_arrival_cancels_speech_and_a_late_result_spares_the_next_trip() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.speech_ms = 10_000;
    let start = || Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start(), 0);
    let now = drive.along(route.line(), 0.0, 2_500.0, 0);
    let (arrival, _) = drive.playing.unwrap();
    drive.send(Input::StopTrip, now);
    assert_eq!(drive.playing, None);
    assert_eq!(drive.cancelled.last(), Some(&arrival));
    assert_eq!(drive.events, vec![Event::TripStarted, Event::Arrived]);

    drive.send(start(), now + 1);
    let later = drive.along(route.line(), 1_000.0, 1_010.0, now + 2);
    let next = drive.playing.unwrap();
    drive.send(
        Input::EffectResult {
            id: arrival,
            result: EffectResult::SpeechDone,
        },
        later,
    );
    assert_eq!(drive.playing, Some(next));
    assert_eq!(drive.model.stale_results(), 0);
}

#[test]
fn the_same_drive_in_portuguese_and_chinese() {
    assert_eq!(
        drive(Locale::PtBr, Verbosity::Full).spoken,
        vec![
            "Em 1 quilômetro, vire à esquerda em Main Street",
            "Em 300 metros, vire à esquerda em Main Street",
            "Vire à esquerda em Main Street",
            "Em 300 metros, você chegará ao seu destino",
            "Você chegou ao seu destino",
        ]
    );
    assert_eq!(
        drive(Locale::ZhCn, Verbosity::Full)
            .spoken
            .first()
            .map(String::as_str),
        // No Chinese voice reads a name in Latin letters: it stays on the screen.
        Some("1公里后左转")
    );
}

#[test]
fn less_talk_and_mute() {
    assert_eq!(
        drive(Locale::En, Verbosity::Less).spoken,
        vec![
            "In 300 meters, turn left",
            "Turn left",
            "In 300 meters, you will arrive at your destination",
            "You have arrived at your destination",
        ]
    );
    let muted = drive(Locale::En, Verbosity::Mute);
    assert_eq!(muted.spoken, Vec::<String>::new());
    assert_eq!(muted.events, vec![Event::TripStarted, Event::Arrived]);
}

#[test]
fn an_urgent_prompt_cuts_off_a_slow_one() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    // An utterance so slow that "prepare" is still playing when "now" is due.
    drive.speech_ms = 60_000;
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    drive.along(route.line(), 1_650.0, 1_990.0, 0);
    assert_eq!(
        drive.spoken,
        vec![
            "In 300 meters, turn left onto Main Street",
            "Turn left onto Main Street"
        ]
    );
    assert_eq!(drive.cancelled.len(), 1);
}

#[test]
fn a_stale_answer_is_dropped_and_counted() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let unknown = EffectId::from_raw(999);
    drive.send(
        Input::EffectResult {
            id: unknown,
            result: EffectResult::SpeechDone,
        },
        10,
    );
    assert_eq!(drive.model.stale_results(), 1);
    assert_eq!(drive.spoken, Vec::<String>::new());

    // The answer to a cancelled utterance arrives after the trip was stopped.
    drive.speech_ms = 60_000;
    drive.along(route.line(), 1_000.0, 1_010.0, 1_000);
    let (speaking, _) = drive.playing.unwrap();
    drive.send(Input::StopTrip, 5_000);
    assert_eq!(drive.cancelled, vec![speaking]);
    drive.send(
        Input::EffectResult {
            id: speaking,
            result: EffectResult::Cancelled,
        },
        5_100,
    );
    // The answer for an utterance the core itself stopped is expected, and so is not stale.
    assert_eq!(drive.model.stale_results(), 1);
    assert_eq!(drive.events, vec![Event::TripStarted, Event::TripStopped]);
}

#[test]
fn a_prompt_that_waited_too_long_is_never_said() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.speech_ms = 3_600_000;
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    // "Far" starts playing and is still playing when "prepare" comes, which waits behind it.
    drive.along(route.line(), 1_390.0, 1_720.0, 0);
    assert_eq!(drive.spoken.len(), 1, "{:?}", drive.spoken);
    let (speaking, _) = drive.playing.unwrap();
    drive.send(
        Input::EffectResult {
            id: speaking,
            result: EffectResult::SpeechDone,
        },
        200_000,
    );
    assert_eq!(drive.spoken.len(), 1, "the waiting prompt had expired");
}

#[test]
fn the_drive_view_follows_the_trip() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    assert_eq!(drive.model.drive_view(), None);
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    assert_eq!(drive.model.drive_view(), None, "no position yet");
    drive.along(route.line(), 0.0, 500.0, 0);
    let view = drive.model.drive_view().unwrap();
    assert!((view.remaining.get() - 2_000.0).abs() < 1.0);
    assert!((view.bearing.degrees() - 90.0).abs() < 1.0);
    assert!(view.confident && !view.off_route);
    let next = view.next.unwrap();
    assert_eq!(next.sign, Sign::Left);
    assert_eq!(next.roundabout_exit, None);
    assert_eq!(next.street.as_deref(), Some("Main Street"));
    assert!((next.distance.get() - 1_500.0).abs() < 1.0);
}

#[test]
fn the_turns_that_come_close_after_the_next_one_are_all_shown_with_it() {
    let turn = |at, modifier| Maneuver {
        at: Meters::new(at),
        kind: ManeuverKind::Fork,
        modifier: Some(modifier),
        street: None,
    };
    let maneuvers = vec![
        turn(363.0, Modifier::SlightRight),
        turn(415.0, Modifier::SlightLeft),
        turn(516.0, Modifier::SlightRight),
        turn(900.0, Modifier::SlightLeft),
    ];
    let line = line(&[(1_200.0, 0.0)]);
    let route = Arc::new(Route::new(line, maneuvers).unwrap());
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let mut after = |from, to, at| {
        let at = drive.along(route.line(), from, to, at);
        (drive.model.drive_view().unwrap().next.unwrap().after, at)
    };
    let (far, at) = after(0.0, 100.0, 0);
    assert_eq!(far, vec![Sign::KeepLeft, Sign::KeepRight]);
    let (last, _) = after(110.0, 600.0, at);
    assert_eq!(last, vec![], "the one at 900 m stands alone");
}

#[test]
fn fixes_without_a_trip_do_nothing() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.along(route.line(), 0.0, 100.0, 0);
    assert_eq!(drive.events, vec![]);
    assert_eq!(drive.spoken, Vec::<String>::new());
    drive.send(Input::StopTrip, 0);
    assert_eq!(drive.events, vec![]);
}

#[test]
fn the_language_can_change_mid_drive() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now_ms = drive.along(route.line(), 0.0, 1_200.0, 0);
    drive.send(Input::SetLocale(Locale::Es), now_ms);
    drive.along(route.line(), 1_210.0, 1_800.0, now_ms);
    assert_eq!(
        drive.spoken,
        vec![
            "In 1 kilometer, turn left onto Main Street",
            "En 300 metros, gira a la izquierda hacia Main Street"
        ]
    );
    assert_eq!(drive.model.settings().locale, Some(Locale::Es));
}

#[test]
fn a_trip_with_no_position_for_a_while_says_the_signal_is_gone_once() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    let wake = step(&mut drive.model, start, Timestamp::new(1_000)).wake_at_ms;
    assert_eq!(wake, Some(11_000));
    let now_ms = drive.along(route.line(), 0.0, 100.0, 2_000);
    assert!(drive.model.drive_view().unwrap().confident);

    // A tick that comes early changes nothing. A position is a second late: the next thing
    // to do, a second on, is to start estimating where the vehicle got to.
    let early = step(&mut drive.model, Input::Tick, Timestamp::new(now_ms));
    assert_eq!(
        (early.events.len(), early.wake_at_ms),
        (0, Some(now_ms + 1_000))
    );
    assert!(drive.model.drive_view().unwrap().confident);

    drive.send(Input::Tick, now_ms + 9_000);
    drive.send(Input::Tick, now_ms + 20_000);
    assert_eq!(drive.events, vec![Event::SignalLost]);
    assert!(!drive.model.drive_view().unwrap().confident);
    // With the signal gone the estimate goes on for as long as it moves, second by second.
    let moving = step(
        &mut drive.model,
        Input::Tick,
        Timestamp::new(now_ms + 21_000),
    );
    assert_eq!(moving.wake_at_ms, Some(now_ms + 22_000));
    // Once it has come to rest there is nothing left to wait for.
    let at_rest = step(
        &mut drive.model,
        Input::Tick,
        Timestamp::new(now_ms + 120_000),
    );
    assert_eq!(at_rest.wake_at_ms, None);

    drive.along(route.line(), 400.0, 410.0, now_ms + 130_000);
    assert_eq!(drive.events, vec![Event::SignalLost, Event::SignalBack]);
    assert!(drive.model.drive_view().unwrap().confident);
}

#[test]
fn in_a_tunnel_the_vehicle_goes_on_along_the_route_and_no_turn_is_called_from_a_guess() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 1_000);
    // Into the tunnel 200 m before the turn, at 10 m/s.
    let now_ms = drive.along(route.line(), 0.0, 1_800.0, 2_000);
    let seen = drive.model.drive_view().unwrap();
    let said = drive.spoken.len();

    // Forty seconds with no position. The vehicle stood in a queue for most of them.
    let mut left = seen.remaining.get();
    for second in 1..=40 {
        drive.send(Input::Tick, now_ms + second * 1_000);
        let view = drive.model.drive_view().unwrap();
        // It only ever goes forward, and never past the turn: taking it is not guessed.
        assert!(view.remaining.get() <= left, "second {second}");
        assert!(view.remaining.get() >= 500.0 - 1e-6, "second {second}");
        left = view.remaining.get();
    }
    let guessed = drive.model.drive_view().unwrap();
    assert!(guessed.remaining.get() < seen.remaining.get() - 100.0);
    assert!(guessed.position.distance_to(seen.position).get() > 100.0);
    assert_eq!(guessed.next.as_ref().unwrap().distance.get(), 0.0);
    assert!(!guessed.confident);
    // Nothing was said from the guess, though it reached the turn.
    assert_eq!(drive.spoken.len(), said);
    // Asked to say it again, the driver hears no "now" either.
    drive.send(Input::RepeatPrompt, now_ms + 40_500);
    assert!(
        drive
            .spoken
            .iter()
            .skip(said)
            .all(|text| text.starts_with("In "))
    );

    // Out of the tunnel 130 m before the turn: the vehicle is drawn where it is again, at
    // once, and the turn is still ahead and still to be called.
    drive.along(route.line(), 1_870.0, 1_880.0, now_ms + 41_000);
    let back = drive.model.drive_view().unwrap();
    assert!(back.confident);
    assert!((back.remaining.get() - 620.0).abs() < 1.0, "{back:?}");
    assert!(
        drive
            .spoken
            .iter()
            .skip(said)
            .all(|text| text.starts_with("In "))
    );
    drive.along(route.line(), 1_890.0, 1_990.0, now_ms + 43_000);
    assert_eq!(drive.spoken.last().unwrap(), "Turn left onto Main Street");
}

#[test]
fn the_place_ahead_moves_only_the_map_and_goes_when_the_trip_pauses() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 1_000);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 2_000);
    let view = drive.model.drive_view().unwrap();
    let ahead = view.ahead.unwrap();
    assert!((ahead.along.get() - 310.0).abs() < 0.1, "{ahead:?}");
    // The banner and what is left are those of the position seen.
    assert!((view.remaining.get() - 2_200.0).abs() < 1.0, "{view:?}");
    assert!((view.next.unwrap().distance.get() - 1_700.0).abs() < 1.0);
    assert!(
        view.position
            .distance_to(route.line().point_at(Meters::new(300.0)))
            .get()
            < 0.1
    );

    drive.send(Input::PauseTrip, now_ms);
    assert_eq!(drive.model.drive_view().unwrap().ahead, None);
}

#[test]
fn a_paused_trip_is_not_moved_along_the_route_by_a_guess() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 1_000);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 2_000);
    drive.send(Input::Tick, now_ms + 4_000);
    let guessed = drive.model.drive_view().unwrap().remaining.get();
    assert!(guessed < 2_200.0 - 20.0, "{guessed}");

    // Paused, the vehicle is where it was last seen, and stays there.
    drive.send(Input::PauseTrip, now_ms + 5_000);
    let paused = drive.model.drive_view().unwrap().remaining.get();
    assert!((paused - 2_200.0).abs() < 1.0, "{paused}");
    let tick = step(
        &mut drive.model,
        Input::Tick,
        Timestamp::new(now_ms + 9_000),
    );
    assert_eq!(tick.wake_at_ms, None);
    let later = drive.model.drive_view().unwrap().remaining.get();
    assert!((later - paused).abs() < 1e-9);
}

#[test]
fn a_trip_leaves_a_summary_when_it_ends() {
    let arrived = drive(Locale::En, Verbosity::Full);
    let summary = arrived.model.summary().unwrap();
    assert!(summary.arrived);
    // Arrival is called within 30 m of the end, at 10 m/s.
    assert!(
        (summary.distance.get() - 2_480.0).abs() < 1.0,
        "{summary:?}"
    );
    assert!((summary.duration.get() - 248.0).abs() < 1e-9, "{summary:?}");

    let route = route();
    let mut stopped = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    stopped.send(start.clone(), 0);
    assert_eq!(stopped.model.summary(), None);
    stopped.along(route.line(), 0.0, 500.0, 0);
    stopped.send(Input::StopTrip, 60_000);
    let summary = stopped.model.summary().unwrap();
    assert!(!summary.arrived);
    assert!((summary.distance.get() - 500.0).abs() < 1.0);
    // The next trip starts with no summary of the last one.
    stopped.send(start, 61_000);
    assert_eq!(stopped.model.summary(), None);
}

#[test]
fn the_drive_view_carries_the_time_left() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    drive.along(route.line(), 0.0, 0.0, 0);
    let left = drive.model.drive_view().unwrap().time_left.unwrap().get();
    assert!((left - 2_500.0 / 10.98).abs() < 1.0, "{left}");
}

#[test]
fn going_over_the_chosen_speed_is_reported_once_until_the_speed_is_back() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // The helper drives at 36 km/h. A limit of 35 is inside the margin, so nothing is said.
    drive.send(Input::SetSpeedLimit(Some(35)), 0);
    let now_ms = drive.along(route.line(), 0.0, 100.0, 0);
    assert!(!drive.events.contains(&Event::Speeding));
    assert!(!drive.model.drive_view().unwrap().speeding);

    drive.send(Input::SetSpeedLimit(Some(30)), now_ms);
    let now_ms = drive.along(route.line(), 110.0, 200.0, now_ms);
    let speeding = |events: &[Event]| events.iter().filter(|&&e| e == Event::Speeding).count();
    assert_eq!(speeding(&drive.events), 1);
    assert!(drive.model.drive_view().unwrap().speeding);

    // Still over two minutes later: said once more, and not before.
    let now_ms = drive.along(route.line(), 210.0, 1_300.0, now_ms);
    assert_eq!(speeding(&drive.events), 1);
    let now_ms = drive.along(route.line(), 1_310.0, 1_500.0, now_ms);
    assert_eq!(speeding(&drive.events), 2);

    // Back inside the margin is still over the limit: the warning stays.
    drive.send(Input::SetSpeedLimit(Some(34)), now_ms);
    assert!(drive.model.drive_view().unwrap().speeding);
    drive.send(Input::SetSpeedLimit(None), now_ms);
    assert_eq!(drive.events.last(), Some(&Event::SpeedOk));
    assert!(!drive.model.drive_view().unwrap().speeding);
}

#[test]
fn changing_the_units_stops_a_prompt_that_names_the_old_ones() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    // Slow enough that the prompt is still playing when the units change.
    drive.speech_ms = 60_000;
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now = drive.along(route.line(), 1_650.0, 1_760.0, 0);
    assert_eq!(
        drive.spoken,
        vec!["In 300 meters, turn left onto Main Street"]
    );

    drive.send(Input::SetUnits(Units::Imperial), now);
    assert_eq!(drive.cancelled.len(), 1);

    // The same units again change nothing, so nothing is stopped.
    drive.send(Input::SetUnits(Units::Imperial), now + 1);
    assert_eq!(drive.cancelled.len(), 1);
}

#[test]
fn positions_too_vague_to_use_do_not_count_as_a_signal() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    drive.send(Input::SetSpeedLimit(Some(30)), 0);
    let now_ms = drive.along(route.line(), 0.0, 100.0, 0);
    assert!(drive.model.drive_view().unwrap().speeding);
    let said = drive.events.len();

    // Twelve seconds of fixes with an 80 m circle of doubt, then the tick that was asked for.
    for second in 0..12 {
        let at = now_ms + second * 1_000;
        let fix = Fix {
            position: route.line().point_at(Meters::new(100.0)),
            accuracy: Meters::new(80.0),
            speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
            bearing: None,
            time_ms: at,
        };
        drive.send(Input::Location(fix), at);
    }
    drive.send(Input::Tick, now_ms + 12_000);
    assert_eq!(drive.events.get(said..), Some(&[Event::SignalLost][..]));
    // The speed on the screen is old, so it is no longer called too fast.
    assert!(!drive.model.drive_view().unwrap().speeding);

    drive.along(route.line(), 110.0, 130.0, now_ms + 13_000);
    assert_eq!(drive.events.get(said + 1), Some(&Event::SignalBack));
}

#[test]
fn a_weak_signal_is_told_from_none_at_all() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    let vague = |at| {
        Input::Location(Fix {
            position: route.line().point_at(Meters::new(0.0)),
            accuracy: Meters::new(80.0),
            speed: None,
            bearing: None,
            time_ms: at,
        })
    };
    drive.send(start, 0);
    for second in 1..10 {
        drive.send(vague(second * 1_000), second * 1_000);
        assert!(!drive.model.signal_is_weak());
    }
    drive.send(Input::Tick, 10_000);
    assert!(drive.events.contains(&Event::SignalLost));
    assert!(drive.model.signal_is_weak());

    // The vague positions stop too: ten seconds after the last one there is no signal.
    assert_eq!(drive.model.wake_at_ms(), Some(19_000));
    drive.send(Input::Tick, 19_000);
    assert!(!drive.model.signal_is_weak());
    assert_eq!(drive.model.wake_at_ms(), None);

    // One comes, and then a good one.
    drive.send(vague(20_000), 20_000);
    assert!(drive.model.signal_is_weak());
    drive.along(route.line(), 0.0, 20.0, 21_000);
    assert!(drive.events.contains(&Event::SignalBack));
    assert!(!drive.model.signal_is_weak());
}

#[test]
fn a_paused_trip_is_silent_and_picks_up_where_the_driver_resumes() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.speech_ms = 60_000;
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 1_650.0, 1_760.0, 0);
    assert_eq!(drive.spoken.len(), 1);

    // Pausing stops the prompt being said, once.
    drive.send(Input::PauseTrip, now_ms);
    drive.send(Input::PauseTrip, now_ms);
    assert_eq!(drive.cancelled.len(), 1);
    assert!(drive.model.is_paused());
    let at_pause = drive.model.drive_view().unwrap();

    // The turn is driven while paused: nothing is said, nothing moves, no signal is missed.
    let now_ms = drive.along(route.line(), 1_770.0, 2_100.0, now_ms);
    let quiet = step(
        &mut drive.model,
        Input::Tick,
        Timestamp::new(now_ms + 60_000),
    );
    assert_eq!((quiet.events.len(), quiet.wake_at_ms), (0, None));
    assert_eq!(drive.spoken.len(), 1);
    assert_eq!(
        drive.model.drive_view().unwrap().remaining,
        at_pause.remaining
    );

    drive.send(Input::ResumeTrip, now_ms + 60_000);
    drive.send(Input::ResumeTrip, now_ms + 60_000);
    assert!(!drive.model.is_paused());
    drive.along(route.line(), 2_110.0, 2_300.0, now_ms + 61_000);
    assert!(drive.model.drive_view().unwrap().remaining < at_pause.remaining);
    let paused = drive
        .events
        .iter()
        .filter(|&&e| e == Event::TripPaused)
        .count();
    let resumed = drive
        .events
        .iter()
        .filter(|&&e| e == Event::TripResumed)
        .count();
    assert_eq!((paused, resumed), (1, 1));
    assert!(!drive.events.contains(&Event::SignalLost));
}

#[test]
fn the_next_turn_is_said_again_with_the_distance_left_now() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 1_000.0, 1_100.0, 0);
    let before = drive.spoken.len();
    drive.send(Input::RepeatPrompt, now_ms);
    assert_eq!(drive.spoken.len(), before + 1);
    let said = drive.spoken.last().unwrap();
    assert!(said.contains("turn"), "{said}");
    // Far from the turn, the sentence names the distance left now.
    assert!(said.chars().any(|c| c.is_ascii_digit()), "{said}");

    // Asked what follows it, the driver hears the maneuver after, at its own distance.
    // It waits its turn behind the sentence being said.
    drive.send(Input::SayWhatFollows, now_ms);
    let (id, _) = drive.playing.take().unwrap();
    let done = Input::EffectResult {
        id,
        result: EffectResult::SpeechDone,
    };
    drive.send(done, now_ms + 2_500);
    assert_eq!(drive.spoken.len(), before + 2);
    let after = drive.spoken.last().unwrap().clone();
    assert!(after.contains("arrive"), "{after}");
    assert!(after.chars().any(|c| c.is_ascii_digit()), "{after}");
    drive.spoken.pop();

    // With no signal the place is an old one, and so would the distance be.
    drive.send(Input::Tick, now_ms + 60_000);
    assert!(drive.events.contains(&Event::SignalLost));
    drive.send(Input::RepeatPrompt, now_ms + 60_000);
    drive.send(Input::SayWhatFollows, now_ms + 60_000);
    assert_eq!(drive.spoken.len(), before + 1);
    let now_ms = drive.along(route.line(), 1_100.0, 1_150.0, now_ms + 61_000);
    let before = drive.spoken.len() - 1;

    // Paused, there is nothing to repeat.
    drive.send(Input::PauseTrip, now_ms);
    drive.send(Input::RepeatPrompt, now_ms);
    assert_eq!(drive.spoken.len(), before + 1);
}

#[test]
fn off_the_route_the_view_says_how_far_the_line_is_and_the_trip_sums_up_its_speeds() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 0);
    assert_eq!(drive.model.drive_view().unwrap().off_route_by, None);

    // Two hundred meters north of a line that runs east, and moving away to the north east.
    for second in 1..=8_u32 {
        let step = 10.0 * f64::from(second);
        let on_line = route.line().point_at(Meters::new(300.0 + step));
        let now = now_ms + u64::from(second) * 1_000;
        let north = (200.0 + step) / 111_195.0;
        let beside = Fix {
            position: LatLng::new(on_line.lat() + north, on_line.lng()).unwrap(),
            accuracy: Meters::new(5.0),
            speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
            bearing: None,
            time_ms: now,
        };
        drive.send(Input::Location(beside), now);
    }
    let away = drive
        .model
        .drive_view()
        .unwrap()
        .off_route_by
        .unwrap()
        .get();
    assert!((270.0..290.0).contains(&away), "{away}");
    // The vehicle is drawn where it is, not on the line it left, and heads the way it moves,
    // which is not the way the line runs.
    let view = drive.model.drive_view().unwrap();
    let on_line = route.line().point_at(Meters::new(380.0));
    let drawn_away = view.position.distance_to(on_line).get();
    assert!((270.0..290.0).contains(&drawn_away), "{drawn_away}");
    let heading = view.bearing.degrees();
    assert!((35.0..55.0).contains(&heading), "{heading}");

    // With the signal gone the driver is no nearer the line: the vehicle stays where it was seen.
    drive.send(Input::Tick, now_ms + 70_000);
    assert!(drive.events.contains(&Event::SignalLost));
    let kept = drive.model.drive_view().unwrap();
    assert!(kept.position.distance_to(view.position).get() < 1.0);
    // Nor does it turn to the way the line runs: with no new position nothing moved.
    assert!(
        (kept.bearing.degrees() - heading).abs() < 0.01,
        "{}",
        kept.bearing.degrees()
    );

    drive.send(Input::StopTrip, now_ms + 71_000);
    let summary = drive.model.summary().unwrap();
    // The whole drive was at 36 km/h.
    let top = summary.top_speed.get();
    assert!((35.0..37.0).contains(&top), "{top}");
    assert!(summary.average_speed.get() > 0.0 && summary.average_speed.get() <= top);
}

#[test]
fn a_speed_from_before_the_signal_was_lost_warns_nobody() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 200.0, 0);
    drive.send(Input::Tick, now_ms + 60_000);
    assert!(drive.events.contains(&Event::SignalLost));

    // 36 km/h is still the speed held. A limit set now must not turn it into a warning.
    drive.send(Input::SetSpeedLimit(Some(20)), now_ms + 61_000);
    assert!(!drive.events.contains(&Event::Speeding));
    assert!(!drive.model.drive_view().unwrap().speeding);
}

#[test]
fn a_speed_from_before_the_signal_was_lost_is_not_mixed_into_the_one_after() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    drive.send(Input::SetSpeedLimit(Some(20)), 0);
    // 36 km/h, over the 20 chosen.
    let now_ms = drive.along(route.line(), 0.0, 200.0, 0);
    assert!(drive.events.contains(&Event::Speeding));
    drive.send(Input::Tick, now_ms + 60_000);
    assert!(drive.events.contains(&Event::SignalLost));
    drive.events.clear();

    // The signal comes back with the vehicle standing still.
    let back = now_ms + 61_000;
    let fix = Fix {
        position: route.line().point_at(Meters::new(200.0)),
        accuracy: Meters::new(5.0),
        speed: Some(Kph::new(0.0)),
        bearing: None,
        time_ms: back,
    };
    drive.send(Input::Location(fix), back);
    assert!(drive.events.contains(&Event::SignalBack));
    assert!(!drive.events.contains(&Event::Speeding));
    let view = drive.model.drive_view().unwrap();
    assert!(!view.speeding);
    assert!(view.speed.get() < 1.0, "{:?}", view.speed);
}

#[test]
fn a_trip_continued_after_the_signal_was_lost_says_the_signal_is_back() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 200.0, 0);
    drive.send(Input::Tick, now_ms + 60_000);
    assert!(drive.events.contains(&Event::SignalLost));
    drive.send(Input::PauseTrip, now_ms + 61_000);
    drive.events.clear();

    // The screen heard the signal was lost, so it must hear the wait starts over.
    drive.send(Input::ResumeTrip, now_ms + 62_000);
    assert!(drive.events.contains(&Event::SignalBack));
    assert!(drive.events.contains(&Event::TripResumed));
}

#[test]
fn a_paused_trip_warns_of_no_speed() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // The drive is at 36 km/h when it is paused.
    let now_ms = drive.along(route.line(), 0.0, 200.0, 0);
    drive.send(Input::PauseTrip, now_ms);
    drive.send(Input::SetSpeedLimit(Some(20)), now_ms + 1_000);
    drive.send(Input::SetSpeedTolerance(0), now_ms + 2_000);
    assert!(!drive.events.contains(&Event::Speeding));
    assert!(!drive.model.drive_view().unwrap().speeding);
}

#[test]
fn the_driver_chooses_how_far_over_the_limit_the_warning_starts() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // The drive is at 36 km/h.
    let now_ms = drive.along(route.line(), 0.0, 300.0, 0);
    drive.send(Input::SetSpeedTolerance(10), now_ms);
    drive.send(Input::SetSpeedLimit(Some(30)), now_ms);
    assert!(
        !drive.events.contains(&Event::Speeding),
        "6 over, 10 allowed"
    );

    drive.send(Input::SetSpeedTolerance(0), now_ms);
    assert!(drive.events.contains(&Event::Speeding));
    // A larger margin than any driver means is cut to the largest one.
    drive.send(Input::SetSpeedTolerance(200), now_ms);
    assert_eq!(drive.model.settings().speed_tolerance_kph, 30);
    assert!(drive.events.contains(&Event::SpeedOk));
}

#[test]
fn a_trip_continued_says_the_next_turn_again_and_judges_nothing_from_before_the_pause() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // At 36 km/h, with the turn announced.
    let now_ms = drive.along(route.line(), 1_000.0, 1_100.0, 0);
    drive.send(Input::PauseTrip, now_ms);
    drive.send(Input::ResumeTrip, now_ms + 60_000);
    let before = drive.spoken.len();
    drive.events.clear();

    // No position since the pause: the place and the speed held are from before it.
    drive.send(Input::RepeatPrompt, now_ms + 60_500);
    drive.send(Input::SetSpeedLimit(Some(20)), now_ms + 60_600);
    assert_eq!(drive.spoken.len(), before);
    assert!(!drive.events.contains(&Event::Speeding));

    // The pause dropped what was being said, so the turn is announced again from here.
    drive.send(Input::SetSpeedLimit(None), now_ms + 60_700);
    drive.along(route.line(), 1_100.0, 1_120.0, now_ms + 61_000);
    assert!(drive.spoken.len() > before, "{:?}", drive.spoken);
}

#[test]
fn settings_nobody_chose_keep_the_margin_the_warning_always_had() {
    assert_eq!(
        Settings::default().speed_tolerance_kph,
        crate::DEFAULT_SPEED_TOLERANCE_KPH
    );
}

/// A trip straight to a place 500 m to the east, reached by a way 300 m beside the line.
fn to_a_place(locale: Locale, verbosity: Verbosity) -> Drive {
    let found = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    let mut drive = Drive::new(model(locale));
    drive.send(Input::SetVerbosity(verbosity), 0);
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    drive.along(&found, 0.0, found.length().get(), 0);
    drive
}

/// 500 m east of the origin the test lines start from.
fn place() -> LatLng {
    *line(&[(500.0, 0.0)]).points().last().unwrap()
}

#[test]
fn a_trip_to_a_place_that_waits_for_a_position_is_a_trip_all_the_same() {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    assert!(drive.model.wake_at_ms().is_some());
    // No position ever comes: the driver is told, as on any trip.
    drive.send(Input::Tick, 60_000);
    assert!(
        drive.events.contains(&Event::SignalLost),
        "{:?}",
        drive.events
    );

    // It can be paused and taken up before the first position too.
    drive.send(Input::PauseTrip, 61_000);
    assert!(drive.model.is_paused());
    assert_eq!(drive.model.wake_at_ms(), None);
    drive.send(Input::ResumeTrip, 62_000);
    assert!(!drive.model.is_paused());
    assert!(drive.events.contains(&Event::TripPaused));
    assert!(drive.events.contains(&Event::TripResumed));
    assert!(drive.events.contains(&Event::SignalBack));
}

#[test]
fn a_trip_to_a_place_begins_at_the_first_position_good_enough_to_believe() {
    let found = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    // A position that could be a kilometer off is not where the trip starts.
    let vague = Fix {
        position: found.point_at(Meters::new(0.0)),
        accuracy: Meters::new(1_000.0),
        speed: None,
        bearing: None,
        time_ms: 1_000,
    };
    drive.send(Input::Location(vague), 1_000);
    assert!(drive.model.drive_view().is_none());
    drive.along(&found, 0.0, 50.0, 2_000);
    assert!(drive.model.drive_view().is_some());
}

#[test]
fn in_miles_the_place_is_told_at_round_distances_in_miles() {
    let found = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetUnits(Units::Imperial), 0);
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    drive.along(&found, 0.0, found.length().get(), 0);
    // A quarter of a mile and a tenth, in place of 500 and 200 meters.
    assert_eq!(drive.spoken.len(), 4, "{:?}", drive.spoken);
    assert!(
        drive.spoken.iter().all(|said| !said.contains("meters")),
        "{:?}",
        drive.spoken
    );
}

#[test]
fn a_trip_straight_to_a_place_says_what_it_is_then_how_far_the_place_is_and_the_arrival() {
    let drive = to_a_place(Locale::En, Verbosity::Full);
    assert_eq!(
        drive.spoken,
        vec![
            "No road to this place is known. Follow the direction and the distance on the screen",
            "The place is 500 meters ahead",
            "The place is 200 meters ahead",
            "You have arrived at your destination",
        ]
    );
    // 300 m from the line most of the way, and nobody was told they left a route.
    assert_eq!(drive.events, vec![Event::TripStarted, Event::Arrived]);
    assert_eq!(drive.model.unrendered_prompts(), 0);

    let portuguese = to_a_place(Locale::PtBr, Verbosity::Less);
    assert_eq!(
        portuguese.spoken.get(2).map(String::as_str),
        Some("O lugar está a 200 metros, à frente")
    );
    assert!(
        portuguese
            .spoken
            .first()
            .unwrap()
            .starts_with("Não há caminho conhecido")
    );
    assert_eq!(
        to_a_place(Locale::En, Verbosity::Mute).spoken,
        Vec::<String>::new()
    );
}

#[test]
fn the_view_of_a_trip_straight_to_a_place_points_at_the_place() {
    let north = line(&[(0.0, 300.0)]);
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    // Until a position comes there is a trip and nothing to show of it.
    assert_eq!(drive.events, vec![Event::TripStarted]);
    assert!(drive.model.drive_view().is_none());
    drive.along(&north, 0.0, 300.0, 0);
    let view = drive.model.drive_view().unwrap();
    // 300 m north of the start: the place is 583 m away, to the south east.
    assert!((view.remaining.get() - 583.1).abs() < 1.0, "{view:?}");
    // Driving north, that is a third of the way round to the right.
    assert!((view.turn_toward.unwrap() - 121.0).abs() < 1.0, "{view:?}");
    assert!(!view.off_route && view.next.is_none());
    // A route that is a line to follow points at nothing.
    let mut followed = Drive::new(model(Locale::En));
    followed.send(
        Input::StartTrip {
            route: route(),
            kind: RouteKind::Drawn,
        },
        0,
    );
    followed.along(route().line(), 0.0, 50.0, 0);
    assert_eq!(followed.model.drive_view().unwrap().turn_toward, None);
}

#[test]
fn a_trip_to_a_place_stopped_before_any_position_is_stopped_all_the_same() {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    drive.send(Input::StopTrip, 1_000);
    assert_eq!(drive.events, vec![Event::TripStarted, Event::TripStopped]);
    // It is summed up like any trip that ended: nothing driven, and not arrived.
    let summary = drive.model.summary().unwrap();
    assert_eq!(summary.distance, Meters::ZERO);
    assert!(!summary.arrived);
    // The place is forgotten: a position that comes later starts nothing.
    drive.along(&line(&[(0.0, 100.0)]), 0.0, 50.0, 2_000);
    assert!(drive.model.drive_view().is_none());
}

#[test]
fn a_driver_found_on_the_very_place_arrives_at_once() {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    let fix = Fix {
        position: place(),
        accuracy: Meters::new(5.0),
        speed: None,
        bearing: None,
        time_ms: 1_000,
    };
    drive.send(Input::Location(fix), 1_000);
    assert_eq!(drive.events, vec![Event::TripStarted, Event::Arrived]);
    // The trip is gone with its view, and the summary still says where the vehicle was left.
    let summary = drive.model.summary().unwrap();
    assert!(summary.arrived);
    assert_eq!(summary.arrived_at, Some(place()));
    assert!(drive.model.drive_view().is_none());
}

#[test]
fn the_way_driven_to_a_place_can_be_kept_as_a_route() {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    assert_eq!(drive.model.driven_gpx(), None);
    // Driven along a road that bends, not the straight line the trip shows.
    let road = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    drive.along(&road, 0.0, 600.0, 0);
    // Under way the trip has no way to give yet: half a one would be kept as if it were all.
    assert!(!drive.model.has_driven_way());
    assert_eq!(drive.model.driven_gpx(), None);
    drive.along(&road, 610.0, 1_100.0, 60_000);
    assert!(drive.events.contains(&Event::Arrived), "{:?}", drive.events);
    assert!(drive.model.has_driven_way());

    let gpx = drive.model.driven_gpx().unwrap();
    let file = dw_route::DrawnFile::from_gpx(gpx.as_bytes()).unwrap();
    let kept = &file.lines.first().unwrap().line;
    assert!(kept.points().last().unwrap().distance_to(place()).get() < 30.0);
    // The bends are in it: the way is the road's length, not the 500 m straight to the place.
    assert!(kept.length().get() > 1_000.0, "{}", kept.length().get());

    // The next trip starts with nothing driven yet.
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        900_000,
    );
    assert_eq!(drive.model.driven_gpx(), None);
}

#[test]
fn a_way_driven_in_part_while_paused_is_not_kept() {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    let road = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    let now_ms = drive.along(&road, 0.0, 300.0, 0);
    // The driver pauses, takes the next 200 m unseen and goes on.
    drive.send(Input::PauseTrip, now_ms);
    drive.send(Input::ResumeTrip, now_ms + 60_000);
    drive.along(&road, 500.0, 1_100.0, now_ms + 61_000);
    assert!(drive.events.contains(&Event::Arrived), "{:?}", drive.events);
    assert!(!drive.model.has_driven_way());
    assert_eq!(drive.model.driven_gpx(), None);
}

#[test]
fn a_way_with_the_signal_gone_for_a_stretch_is_not_kept() {
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTripTo {
        place: place(),
        taken_up: false,
    };
    drive.send(start, 0);
    let road = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    let now_ms = drive.along(&road, 0.0, 300.0, 0);
    // The signal goes and comes back 100 m on: too near for a gap, and nobody saw the way.
    drive.send(Input::Tick, now_ms + 11_000);
    assert!(drive.events.contains(&Event::SignalLost));
    drive.along(&road, 400.0, 1_100.0, now_ms + 20_000);
    assert!(drive.events.contains(&Event::Arrived), "{:?}", drive.events);
    assert!(!drive.model.has_driven_way());
}

#[test]
fn a_trip_taken_up_again_has_no_whole_way_to_keep() {
    let mut drive = Drive::new(model(Locale::En));
    // The app was closed on the way: what was driven before is gone with it.
    let start = Input::StartTripTo {
        place: place(),
        taken_up: true,
    };
    drive.send(start, 0);
    let road = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    drive.along(&road, 0.0, 1_100.0, 0);
    assert!(drive.events.contains(&Event::Arrived), "{:?}", drive.events);
    assert!(!drive.model.has_driven_way());
    assert_eq!(drive.model.driven_gpx(), None);
}

#[test]
fn a_trip_on_a_route_leaves_no_way_to_keep() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    // Not even the way of a trip to a place driven just before it.
    drive.send(
        Input::StartTripTo {
            place: place(),
            taken_up: false,
        },
        0,
    );
    let road = line(&[(0.0, 300.0), (500.0, 0.0), (0.0, -300.0)]);
    drive.along(&road, 0.0, 1_100.0, 0);
    assert!(drive.model.has_driven_way());
    drive.send(Input::StopTrip, 200_000);
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    drive.along(route.line(), 0.0, 300.0, 0);
    assert_eq!(drive.model.driven_gpx(), None);
}

#[test]
fn a_trip_that_was_stopped_arrived_nowhere() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 0);
    drive.send(Input::StopTrip, now_ms);
    let summary = drive.model.summary().unwrap();
    assert!(!summary.arrived);
    assert_eq!(summary.arrived_at, None);
}

#[test]
fn after_a_long_time_at_the_wheel_a_break_is_suggested_and_again_as_long_after() {
    let (mut drive, road) = long_drive(Some(60));
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_610);
    assert_eq!(breaks(&drive), 1, "{:?}", drive.spoken);
    // Not again a moment later, and again an hour after it was said.
    at.drive(&mut drive, &road, 600);
    assert_eq!(breaks(&drive), 1);
    at.drive(&mut drive, &road, 3_020);
    assert_eq!(breaks(&drive), 2);

    // A pause of ten minutes is a break: the hour starts over when the trip is taken up.
    drive.send(Input::PauseTrip, at.now_ms);
    at.now_ms += 10 * MINUTE_MS;
    drive.send(Input::ResumeTrip, at.now_ms);
    at.drive(&mut drive, &road, 3_300);
    assert_eq!(breaks(&drive), 2, "{:?}", drive.spoken);
    // A shorter one is not: the hour since the trip was taken up ends on time.
    drive.send(Input::PauseTrip, at.now_ms);
    at.now_ms += 5 * MINUTE_MS;
    drive.send(Input::ResumeTrip, at.now_ms);
    at.drive(&mut drive, &road, 30);
    assert_eq!(breaks(&drive), 3, "{:?}", drive.spoken);

    // Turned off, nothing is said however long the drive.
    drive.send(Input::SetBreakReminder(None), at.now_ms);
    at.drive(&mut drive, &road, 4_000);
    assert_eq!(breaks(&drive), 3);
    // A time out of range is brought into it.
    drive.send(Input::SetBreakReminder(Some(1)), at.now_ms);
    assert_eq!(drive.model.settings().break_after_min, Some(30));
}

const MINUTE_MS: u64 = 60_000;

/// A trip on a road long enough to drive for hours, with a right turn 50 km in.
fn long_drive(break_after_min: Option<u16>) -> (Drive, Polyline) {
    let road = line(&[(0.0, 50_000.0), (300_000.0, 0.0)]);
    let maneuver = |at: f64, kind, modifier| Maneuver {
        at: Meters::new(at),
        kind,
        modifier,
        street: None,
    };
    let maneuvers = vec![
        maneuver(0.0, ManeuverKind::Depart, None),
        maneuver(50_000.0, ManeuverKind::Turn, Some(Modifier::Right)),
        maneuver(road.length().get(), ManeuverKind::Arrive, None),
    ];
    let route = Route::new(road.clone(), maneuvers).unwrap();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetBreakReminder(break_after_min), 0);
    let start = Input::StartTrip {
        route: Arc::new(route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    (drive, road)
}

fn breaks(drive: &Drive) -> usize {
    drive
        .spoken
        .iter()
        .filter(|said| said.contains("break"))
        .count()
}

/// Where a long drive has got to: how far along the road, and what time it is.
#[derive(Default)]
struct Clock {
    along_m: f64,
    now_ms: u64,
}

impl Clock {
    /// Drives on for this many seconds, a position each second.
    fn drive(&mut self, drive: &mut Drive, road: &Polyline, seconds: u32) {
        let to = self.along_m + SPEED_MPS * f64::from(seconds - 1);
        self.now_ms = drive.along(road, self.along_m, to, self.now_ms);
        self.along_m = to + SPEED_MPS;
    }

    /// Stands where the vehicle is for this many seconds, with the trip left on.
    fn stand(&mut self, drive: &mut Drive, road: &Polyline, seconds: u32) {
        let here = Meters::new(self.along_m - SPEED_MPS);
        for _ in 0..seconds {
            let fix = Fix {
                position: road.point_at(here),
                accuracy: Meters::new(5.0),
                speed: Some(Kph::from_meters_per_second(0.0)),
                bearing: None,
                time_ms: self.now_ms,
            };
            drive.send(Input::Location(fix), self.now_ms);
            self.now_ms += 1_000;
        }
    }
}

#[test]
fn with_the_voice_off_the_break_is_still_reported_for_the_screen() {
    let (mut drive, road) = long_drive(Some(60));
    drive.send(Input::SetVerbosity(Verbosity::Mute), 0);
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_590);
    assert!(!drive.events.contains(&Event::BreakSuggested));
    at.drive(&mut drive, &road, 20);
    let suggested = |drive: &Drive| {
        drive
            .events
            .iter()
            .filter(|&&event| event == Event::BreakSuggested)
            .count()
    };
    assert_eq!(suggested(&drive), 1);
    assert_eq!(drive.spoken, Vec::<String>::new());
    // Once, and not at every position after it.
    at.drive(&mut drive, &road, 60);
    assert_eq!(suggested(&drive), 1);
}

#[test]
fn a_stop_with_the_trip_left_on_is_a_break_too() {
    let (mut drive, road) = long_drive(Some(60));
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_000);
    // A quarter of an hour at a standstill, over the hour mark, with positions still coming.
    at.stand(&mut drive, &road, 900);
    at.drive(&mut drive, &road, 1_200);
    assert_eq!(breaks(&drive), 0, "{:?}", drive.spoken);
    // So is the same time with no position at all, as in a car park under ground.
    at.drive(&mut drive, &road, 2_000);
    at.now_ms += 15 * MINUTE_MS;
    at.drive(&mut drive, &road, 1_200);
    assert_eq!(breaks(&drive), 0, "{:?}", drive.spoken);
    // The hour runs from when the vehicle moved again.
    at.drive(&mut drive, &road, 2_420);
    assert_eq!(breaks(&drive), 1, "{:?}", drive.spoken);
}

#[test]
fn a_break_waits_for_what_is_being_said_and_is_not_lost() {
    let (mut drive, road) = long_drive(Some(60));
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_590);
    // A long sentence starts just before the hour is up, and is still being said at the hour.
    drive.speech_ms = 30_000;
    let before = drive.spoken.len();
    drive.send(Input::RepeatPrompt, at.now_ms);
    assert_eq!(drive.spoken.len(), before + 1);
    at.drive(&mut drive, &road, 20);
    assert_eq!(breaks(&drive), 0);
    // It ends, and the suggestion is made then. Nothing was cut off for it.
    at.drive(&mut drive, &road, 20);
    assert_eq!(breaks(&drive), 1, "{:?}", drive.spoken);
    assert_eq!(drive.cancelled, Vec::new());
}

#[test]
fn a_gap_with_no_position_adds_little_to_the_time_over_the_chosen_speed() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetSpeedTolerance(0), 0);
    drive.send(Input::SetSpeedLimit(Some(20)), 0);
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 0);
    // Ten minutes with nothing heard, not even the passing of time, and the trip is stopped.
    drive.send(Input::StopTrip, now_ms + 10 * MINUTE_MS);
    let over = drive.model.summary().unwrap().over_limit.get();
    assert!((20.0..=45.0).contains(&over), "{over}");
}

/// A trip driven for half a minute over a chosen speed of 20 km/h, and when it got there.
fn half_a_minute_too_fast() -> (Drive, u64) {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetSpeedTolerance(0), 0);
    drive.send(Input::SetSpeedLimit(Some(20)), 0);
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now_ms = drive.along(route.line(), 0.0, 300.0, 0);
    // `along` answers with the time of the position after the last one it sent.
    (drive, now_ms - 1_000)
}

#[test]
fn the_time_since_the_last_position_is_counted_whatever_ends_the_count() {
    let over = |drive: &Drive| drive.model.summary().unwrap().over_limit.get();
    // Stopped ten seconds after the last position: those seconds were driven too.
    let (mut stopped, last_ms) = half_a_minute_too_fast();
    stopped.send(Input::StopTrip, last_ms + 10_000);
    let counted = over(&stopped);
    assert!((39.0..=41.0).contains(&counted), "{counted}");

    // The same when the trip is paused first, which forgets the speed.
    let (mut paused, last_ms) = half_a_minute_too_fast();
    paused.send(Input::PauseTrip, last_ms + 10_000);
    paused.send(Input::StopTrip, last_ms + 60_000);
    assert!((over(&paused) - counted).abs() < 0.001, "{}", over(&paused));

    // And when the signal is found lost first, which forgets it too.
    let (mut lost, last_ms) = half_a_minute_too_fast();
    lost.send(Input::Tick, last_ms + 10_000);
    assert!(lost.events.contains(&Event::SignalLost));
    lost.send(Input::StopTrip, last_ms + 10_000);
    assert!((over(&lost) - counted).abs() < 0.001, "{}", over(&lost));
}

#[test]
fn a_break_taken_with_the_trip_left_on_is_reported_once() {
    let taken = |drive: &Drive| {
        drive
            .events
            .iter()
            .filter(|&&event| event == Event::BreakTaken)
            .count()
    };
    let (mut drive, road) = long_drive(Some(60));
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_000);
    // A rest nobody was asked for answers no suggestion: there is nothing to take back.
    at.stand(&mut drive, &road, 900);
    at.drive(&mut drive, &road, 3_620);
    assert!(drive.events.contains(&Event::BreakSuggested));
    assert_eq!(taken(&drive), 0);
    // The driver stops for a quarter of an hour without touching the phone, and drives on.
    at.stand(&mut drive, &road, 900);
    assert_eq!(taken(&drive), 0);
    at.drive(&mut drive, &road, 60);
    assert_eq!(taken(&drive), 1);
    // A second rest right after it has no suggestion left to answer.
    at.stand(&mut drive, &road, 900);
    at.drive(&mut drive, &road, 60);
    assert_eq!(taken(&drive), 1);
}

#[test]
fn speech_the_platform_never_answered_for_does_not_hold_the_break_back() {
    let (mut drive, road) = long_drive(Some(60));
    let mut at = Clock::default();
    at.drive(&mut drive, &road, 3_590);
    // A sentence starts just before the hour is up and its end is never reported.
    drive.speech_ms = u64::MAX / 2;
    drive.send(Input::RepeatPrompt, at.now_ms);
    at.drive(&mut drive, &road, 15);
    assert_eq!(breaks(&drive), 0, "{:?}", drive.spoken);
    // Once it has had the time any sentence gets, the suggestion is made over it.
    at.drive(&mut drive, &road, 60);
    assert_eq!(breaks(&drive), 1, "{:?}", drive.spoken);
    assert!(drive.events.contains(&Event::BreakSuggested));
}

#[test]
fn what_follows_a_turn_close_by_is_said_with_its_distance_and_never_as_now() {
    // 1 km east, a left turn, 15 m north, a right turn, 500 m east.
    let maneuver = |at: f64, kind, modifier| Maneuver {
        at: Meters::new(at),
        kind,
        modifier,
        street: None,
    };
    let maneuvers = vec![
        maneuver(0.0, ManeuverKind::Depart, None),
        maneuver(1_000.0, ManeuverKind::Turn, Some(Modifier::Left)),
        maneuver(1_015.0, ManeuverKind::Turn, Some(Modifier::Right)),
        maneuver(1_515.0, ManeuverKind::Arrive, None),
    ];
    let path = line(&[(1_000.0, 0.0), (0.0, 15.0), (500.0, 0.0)]);
    let route = Arc::new(Route::new(path, maneuvers).unwrap());
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // Twenty meters before the first turn the second is 35 m away.
    let now_ms = drive.along(route.line(), 900.0, 980.0, 0);
    if let Some((id, _)) = drive.playing.take() {
        let done = Input::EffectResult {
            id,
            result: EffectResult::SpeechDone,
        };
        drive.send(done, now_ms);
    }
    let before = drive.spoken.len();
    drive.send(Input::SayWhatFollows, now_ms);
    assert_eq!(drive.spoken.len(), before + 1, "{:?}", drive.spoken);
    let said = drive.spoken.last().unwrap();
    assert!(said.contains("right"), "{said}");
    assert!(said.chars().any(|c| c.is_ascii_digit()), "{said}");
}

#[test]
fn the_trip_sums_up_how_long_it_was_driven_over_the_chosen_speed() {
    let route = route();
    let start = || Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    // The drive is at 36 km/h: over a speed of 20, never over one of 90.
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetSpeedTolerance(0), 0);
    drive.send(Input::SetSpeedLimit(Some(20)), 0);
    drive.send(start(), 0);
    let now_ms = drive.along(route.line(), 0.0, 600.0, 0);
    drive.send(Input::SetSpeedLimit(Some(90)), now_ms);
    let later_ms = drive.along(route.line(), 610.0, 900.0, now_ms + 1_000);
    drive.send(Input::StopTrip, later_ms);
    let summary = drive.model.summary().unwrap();
    let over = summary.over_limit.get();
    // About a minute at 10 m/s over the first speed, and none of the half minute after it.
    assert!((50.0..=62.0).contains(&over), "{over}");
    assert!(over < summary.duration.get());

    // The next trip starts from nothing, and with no chosen speed nothing is counted.
    drive.send(Input::SetSpeedLimit(None), later_ms);
    drive.send(start(), later_ms + 1_000);
    let end_ms = drive.along(route.line(), 0.0, 300.0, later_ms + 1_000);
    drive.send(Input::StopTrip, end_ms);
    assert_eq!(drive.model.summary().unwrap().over_limit, Seconds::ZERO);
}

#[test]
fn past_the_last_turn_what_follows_is_the_arrival_itself() {
    let route = route();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // On the last stretch the next maneuver is the arrival, and there is none after it.
    let now_ms = drive.along(route.line(), 2_100.0, 2_200.0, 0);
    // What was being said has ended, so the answer is not left waiting behind it.
    if let Some((id, _)) = drive.playing.take() {
        let result = EffectResult::SpeechDone;
        drive.send(Input::EffectResult { id, result }, now_ms);
    }
    let before = drive.spoken.len();
    drive.send(Input::SayWhatFollows, now_ms);
    // The driver asked and is answered with what there is: the arrival, at its distance.
    assert_eq!(drive.spoken.len(), before + 1, "{:?}", drive.spoken);
    let said = drive.spoken.last().unwrap();
    assert!(said.contains("arrive") && said.contains("meters"), "{said}");

    // A few steps short of the place the answer still comes, in both ways of asking.
    let now_ms = drive.along(route.line(), 2_210.0, 2_464.0, now_ms + 20_000);
    assert!(
        !drive.events.contains(&Event::Arrived),
        "{:?}",
        drive.events
    );
    for ask in [Input::SayWhatFollows, Input::RepeatPrompt] {
        if let Some((id, _)) = drive.playing.take() {
            let result = EffectResult::SpeechDone;
            drive.send(Input::EffectResult { id, result }, now_ms);
        }
        let before = drive.spoken.len();
        drive.send(ask, now_ms);
        assert_eq!(drive.spoken.len(), before + 1, "{:?}", drive.spoken);
        assert!(drive.spoken.last().unwrap().contains("arrive"));
    }
}

fn camera_at(east_m: f64, countries: &[&str]) -> Arc<dw_route::RoadPoints> {
    let degree = 111_195.0;
    Arc::new(dw_route::RoadPoints {
        cameras: vec![dw_route::Camera {
            // Ten metres beside the road.
            position: LatLng::new(10.0 / degree, east_m / degree).unwrap(),
            limit_kph: Some(50),
        }],
        countries: countries.iter().map(|&code| code.to_owned()).collect(),
        ..dw_route::RoadPoints::default()
    })
}

/// A trip on the route, with no position yet.
fn started(verbosity: Verbosity) -> Drive {
    let mut drive = Drive::new(model(Locale::En));
    drive.send(Input::SetVerbosity(verbosity), 0);
    drive.send(
        Input::StartTrip {
            route: route(),
            kind: RouteKind::Drawn,
        },
        0,
    );
    drive
}

fn drive_past_a_camera(countries: &[&str], verbosity: Verbosity) -> Drive {
    let mut drive = started(verbosity);
    drive.send(Input::SetRoadPoints(camera_at(1_000.0, countries)), 0);
    let path = line(&[(2_000.0, 0.0)]);
    drive.along(&path, 0.0, 1_500.0, 1_000);
    drive
}

#[test]
fn a_street_abroad_is_left_to_the_screen_unless_the_driver_wants_it_said() {
    let said = |countries: &[&str], local_names: bool| {
        let mut drive = started(Verbosity::Full);
        drive.send(Input::SetAssist(crate::Assist::LocalNames, local_names), 0);
        let points = dw_route::RoadPoints {
            countries: countries.iter().map(|&code| code.to_owned()).collect(),
            ..dw_route::RoadPoints::default()
        };
        drive.send(Input::SetRoadPoints(Arc::new(points)), 0);
        drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 1_200.0, 1_000);
        drive.spoken.first().cloned().unwrap()
    };
    let named = "In 1 kilometer, turn left onto Main Street";
    assert_eq!(said(&["BR"], true), "In 1 kilometer, turn left");
    assert_eq!(said(&["BR"], false), named);
    assert_eq!(said(&["US"], true), named);
}

#[test]
fn a_speed_camera_on_the_route_is_told_once_with_its_distance() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(camera_at(1_000.0, &["BR"])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 600.0, 1_000);
    assert!(drive.model.drive_view().unwrap().camera.is_none());
    let at = drive.along(&path, 600.0, 800.0, at);
    let ahead = drive.model.drive_view().unwrap().camera.unwrap();
    assert_eq!(ahead.limit_kph, Some(50));
    assert!((ahead.distance.unwrap().get() - 200.0).abs() < 15.0);
    drive.along(&path, 800.0, 1_500.0, at);
    assert!(drive.model.drive_view().unwrap().camera.is_none());
    let told = drive
        .events
        .iter()
        .filter(|&&event| event == Event::CameraAhead);
    assert_eq!(told.count(), 1);
    assert_eq!(drive.spoken, ["Speed camera in 300 meters"]);
}

#[test]
fn where_the_law_forbids_it_no_camera_is_told_and_where_it_asks_for_a_zone_only_that() {
    let silent = drive_past_a_camera(&["BR", "DE"], Verbosity::AlertsOnly);
    assert!(!silent.events.contains(&Event::CameraAhead));
    assert_eq!(silent.spoken, Vec::<String>::new());

    let zone = drive_past_a_camera(&["FR"], Verbosity::AlertsOnly);
    assert_eq!(zone.spoken, ["Speed check zone ahead"]);
    assert_eq!(crate::shown_cameras(&camera_at(1_000.0, &["FR"])), []);
    assert_eq!(crate::shown_cameras(&camera_at(1_000.0, &["BR"])).len(), 1);
}

#[test]
fn camera_alerts_can_be_switched_off_and_a_muted_voice_still_shows_them() {
    let mut off = started(Verbosity::Full);
    off.send(Input::SetCameraAlerts(false), 0);
    off.send(Input::SetRoadPoints(camera_at(1_000.0, &[])), 0);
    off.along(&line(&[(2_000.0, 0.0)]), 0.0, 900.0, 1_000);
    assert!(!off.events.contains(&Event::CameraAhead));
    assert!(off.model.drive_view().unwrap().camera.is_none());

    let muted = drive_past_a_camera(&[], Verbosity::Mute);
    assert!(muted.events.contains(&Event::CameraAhead));
    assert_eq!(muted.spoken, Vec::<String>::new());
}

/// What is said on the way to a camera at 1,000 m, driven at `before` km/h, and at `after`
/// from 800 m on. The camera is shown in every case.
fn said_of_a_camera(points: Arc<dw_route::RoadPoints>, before: f64, after: f64) -> Vec<String> {
    let mut drive = started(Verbosity::AlertsOnly);
    let only_over = crate::Assist::CamerasOnlyOver;
    drive.send(Input::SetAssist(only_over, true), 0);
    drive.send(Input::SetRoadPoints(points), 0);
    approach(&mut drive, before, after);
    drive.spoken
}

fn approach(drive: &mut Drive, before: f64, after: f64) {
    let path = line(&[(2_000.0, 0.0)]);
    let (mut along, mut now_ms) = (0.0, 1_000);
    while along < 1_300.0 {
        let speed = Kph::new(if along < 800.0 { before } else { after });
        let fix = Fix {
            position: path.point_at(Meters::new(along)),
            accuracy: Meters::new(5.0),
            speed: Some(speed),
            bearing: Some(path.bearing_at(Meters::new(along))),
            time_ms: now_ms,
        };
        drive.send(Input::Location(fix), now_ms);
        along += speed.meters_per_second();
        now_ms += 1_000;
    }
    let shown = drive.events.iter().filter(|&&e| e == Event::CameraAhead);
    assert_eq!(shown.count(), 1);
}

#[test]
fn a_speed_camera_is_said_only_to_a_driver_over_its_limit_and_shown_to_all() {
    let camera = || camera_at(1_000.0, &["BR"]);
    let quiet: [String; 0] = [];
    assert_eq!(said_of_a_camera(camera(), 40.0, 40.0), quiet);
    assert_eq!(said_of_a_camera(camera(), 50.0, 50.0), quiet);
    let over = said_of_a_camera(camera(), 60.0, 60.0);
    assert_eq!(over, ["Speed camera in 300 meters"]);
    // Slowed down after it was said: it is not said again.
    assert_eq!(said_of_a_camera(camera(), 60.0, 40.0), over);
}

#[test]
fn a_driver_who_speeds_up_on_the_way_to_a_camera_only_shown_is_told_of_it_once() {
    let late = said_of_a_camera(camera_at(1_000.0, &["BR"]), 40.0, 70.0);
    assert_eq!(late.len(), 1, "{late:?}");
    assert!(late[0].starts_with("Speed camera in"), "{late:?}");
}

#[test]
fn a_camera_with_no_limit_known_is_said_at_any_speed_and_a_zone_keeps_its_limit_unsaid() {
    let mut unknown = Arc::unwrap_or_clone(camera_at(1_000.0, &["BR"]));
    unknown.cameras[0].limit_kph = None;
    let said = said_of_a_camera(Arc::new(unknown), 30.0, 30.0);
    assert_eq!(said, ["Speed camera in 300 meters"]);

    let zone = || camera_at(1_000.0, &["FR"]);
    assert_eq!(
        said_of_a_camera(zone(), 60.0, 60.0),
        ["Speed check zone ahead"]
    );
    assert_eq!(said_of_a_camera(zone(), 40.0, 40.0), Vec::<String>::new());
}

#[test]
fn on_a_drive_with_no_route_a_camera_is_said_only_over_its_limit_too() {
    let said = |before: f64, after: f64| {
        let mut drive = Drive::new(model(Locale::En));
        drive.send(Input::SetVerbosity(Verbosity::AlertsOnly), 0);
        let only_over = crate::Assist::CamerasOnlyOver;
        drive.send(Input::SetAssist(only_over, true), 0);
        drive.send(Input::StartFreeDrive, 0);
        let points = camera_at(1_000.0, &["BR"]);
        let at = line(&[(2_000.0, 0.0)]).point_at(Meters::ZERO);
        drive.send(Input::SetAroundPoints { points, at }, 0);
        approach(&mut drive, before, after);
        drive.spoken.len()
    };
    assert_eq!(
        [said(40.0, 40.0), said(60.0, 60.0), said(40.0, 70.0)],
        [0, 1, 1]
    );
}

#[test]
fn a_prompt_names_the_clips_in_the_word_order_of_the_recorded_voice() {
    let route = route();
    let mut model = model(Locale::En);
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    let _started = step(&mut model, start, Timestamp::new(0));
    // The turn at the end has no street name, so its sentence can be built from clips.
    let fix = Fix {
        position: route.line().point_at(Meters::new(2_200.0)),
        accuracy: Meters::new(5.0),
        speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
        bearing: Some(route.line().bearing_at(Meters::new(2_200.0))),
        time_ms: 1_000,
    };
    let _driven = step(&mut model, Input::Location(fix), Timestamp::new(1_000));
    let _voice = step(
        &mut model,
        Input::SetClipLocale(Some(Locale::ZhCn)),
        Timestamp::new(2_000),
    );
    // A new model clock far on frees the queue from what the fix had it say.
    let output = step(&mut model, Input::RepeatPrompt, Timestamp::new(90_000));
    let said = output.effects.into_iter().find_map(|effect| match effect {
        Effect::Speak { text, clips, .. } => Some((text, clips)),
        Effect::Cancel(_) => None,
    });
    assert_eq!(
        said,
        Some((
            "In 300 meters, you will arrive at your destination".to_owned(),
            vec![
                "meters-300".to_owned(),
                "announce-ahead-between".to_owned(),
                "action-arrive".to_owned()
            ]
        ))
    );
}

/// A position on the route line, `east_m` along its first leg.
fn east(east_m: f64) -> LatLng {
    LatLng::new(0.0, east_m / 111_195.0).unwrap()
}

fn red_light_at(east_m: f64, countries: &[&str]) -> Arc<dw_route::RoadPoints> {
    Arc::new(dw_route::RoadPoints {
        red_lights: vec![east(east_m)],
        countries: countries.iter().map(|&code| code.to_owned()).collect(),
        ..dw_route::RoadPoints::default()
    })
}

/// A zone with a limit of 30 km/h from `start` to `end` meters, or with no end known.
fn zone(start: f64, end: Option<f64>) -> Arc<dw_route::RoadPoints> {
    let gate = |at, limit_kph| dw_route::ZoneGate {
        position: east(at),
        limit_kph,
        id: "a".to_owned(),
    };
    Arc::new(dw_route::RoadPoints {
        zone_starts: vec![gate(start, Some(30))],
        zone_ends: end.map(|end| gate(end, None)).into_iter().collect(),
        ..dw_route::RoadPoints::default()
    })
}

#[test]
fn a_low_bridge_is_told_after_the_sentence_being_said_however_long_that_is() {
    let mut drive = started(Verbosity::AlertsOnly);
    // Longer than a waiting sentence is of use.
    drive.speech_ms = 8_000;
    let stretch = |from: f64, problem| crate::KeptStretch {
        from: Meters::new(from),
        to: Meters::new(from + 50.0),
        problem,
    };
    let stretches = Arc::new([
        stretch(1_000.0, crate::KeptProblem::NoRoad),
        stretch(1_020.0, crate::KeptProblem::LowBridge),
    ]);
    drive.send(Input::SetKeptStretches(stretches), 0);
    drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 1_100.0, 1_000);
    assert_eq!(drive.spoken.len(), 2, "{:?}", drive.spoken);
}

#[test]
fn the_charge_warning_waits_for_the_sentence_being_said() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.speech_ms = 8_000;
    let path = line(&[(2_000.0, 0.0)]);
    let bridge = crate::KeptStretch {
        from: Meters::new(300.0),
        to: Meters::new(350.0),
        problem: crate::KeptProblem::LowBridge,
    };
    drive.send(Input::SetKeptStretches(Arc::new([bridge])), 0);
    let at = drive.along(&path, 0.0, 100.0, 1_000);
    assert_eq!(drive.spoken.len(), 1);
    drive.send(Input::SayChargeShort, at);
    drive.along(&path, 110.0, 400.0, at);
    assert_eq!(drive.spoken.len(), 2, "{:?}", drive.spoken);
}

#[test]
fn the_charge_warning_of_one_trip_is_not_said_in_the_next() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.speech_ms = 8_000;
    let path = line(&[(2_000.0, 0.0)]);
    let bridge = crate::KeptStretch {
        from: Meters::new(300.0),
        to: Meters::new(350.0),
        problem: crate::KeptProblem::LowBridge,
    };
    drive.send(Input::SetKeptStretches(Arc::new([bridge])), 0);
    let at = drive.along(&path, 0.0, 100.0, 1_000);
    drive.send(Input::SayChargeShort, at);
    let start = Input::StartTrip {
        route: route(),
        kind: RouteKind::Drawn,
    };
    drive.send(start, at);
    let before = drive.spoken.len();
    drive.along(&path, 110.0, 250.0, at + 10_000);
    assert_eq!(drive.spoken.len(), before, "{:?}", drive.spoken);
}

#[test]
fn a_zone_that_starts_where_a_closed_one_ends_is_shown() {
    let gate = |at, id: &str| dw_route::ZoneGate {
        position: east(at),
        limit_kph: Some(30),
        id: id.to_owned(),
    };
    let points = dw_route::RoadPoints {
        zone_starts: vec![gate(300.0, "a"), gate(700.0, "b")],
        zone_ends: vec![gate(700.0, "a"), gate(1_500.0, "b")],
        ..dw_route::RoadPoints::default()
    };
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(Arc::new(points)), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 500.0, 1_000);
    drive.send(Input::CloseNotice(crate::Notice::AverageZone), at);
    let at = drive.along(&path, 510.0, 600.0, at);
    assert!(drive.model.drive_view().unwrap().zone.is_none());
    drive.along(&path, 610.0, 900.0, at);
    assert!(drive.model.drive_view().unwrap().zone.is_some());
}

#[test]
fn a_red_light_camera_has_its_own_words_no_limit_and_its_own_switch() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(red_light_at(1_000.0, &["BR"])), 0);
    drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 800.0, 1_000);
    let ahead = drive.model.drive_view().unwrap().camera.unwrap();
    assert_eq!(ahead.kind, crate::CameraKind::RedLight);
    assert_eq!(ahead.limit_kph, None);
    assert_eq!(drive.spoken, ["Red light camera ahead"]);

    let mut off = started(Verbosity::AlertsOnly);
    off.send(Input::SetRedLightAlerts(false), 0);
    off.send(Input::SetRoadPoints(red_light_at(1_000.0, &["BR"])), 0);
    off.along(&line(&[(2_000.0, 0.0)]), 0.0, 900.0, 1_000);
    assert!(off.model.drive_view().unwrap().camera.is_none());
    assert_eq!(off.spoken, Vec::<String>::new());
    assert_eq!(crate::shown_red_lights(&red_light_at(1_000.0, &["FR"])), []);
}

#[test]
fn a_zone_is_told_at_its_start_and_end_and_its_average_is_kept() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(zone(500.0, Some(1_500.0))), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 400.0, 1_000);
    assert!(drive.model.drive_view().unwrap().zone.is_none());
    let at = drive.along(&path, 400.0, 900.0, at);
    let inside = drive.model.drive_view().unwrap().zone.unwrap();
    assert_eq!(inside.limit_kph, Some(30));
    // Ten meters a second.
    assert!((inside.average.unwrap().get() - 36.0).abs() < 1.0);
    assert!(inside.over);
    drive.along(&path, 900.0, 1_800.0, at);
    assert!(drive.model.drive_view().unwrap().zone.is_none());
    assert_eq!(
        drive.spoken,
        [
            "Average speed zone, limit 30",
            "End of the average speed zone"
        ]
    );
    let count = |wanted| drive.events.iter().filter(|&&e| e == wanted).count();
    assert_eq!(count(Event::ZoneEntered), 1);
    assert_eq!(count(Event::ZoneLeft), 1);
}

#[test]
fn a_zone_whose_end_lies_behind_its_start_is_for_the_other_way() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(zone(1_500.0, Some(500.0))), 0);
    drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 1_800.0, 1_000);
    assert!(!drive.events.contains(&Event::ZoneEntered));
}

#[test]
fn a_zone_with_no_end_stops_after_a_bounded_distance_and_says_nothing_then() {
    let points = zone(100.0, None);
    let route = Route::bare(line(&[(30_000.0, 0.0)]));
    let mut zones = crate::zones::Zones::on_route(&route, &points);
    let entered = zones.advance(Meters::new(200.0), 0).entered.unwrap();
    assert_eq!(entered.limit_kph, Some(30));
    zones.advance(Meters::new(20_000.0), 1_000_000);
    assert!(zones.current().is_some());
    let step = zones.advance(Meters::new(20_101.0), 1_010_000);
    assert!(!step.left);
    assert!(zones.current().is_none());
}

#[test]
fn a_zone_switched_off_is_neither_said_nor_shown() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetZoneAlerts(false), 0);
    drive.send(Input::SetRoadPoints(zone(500.0, Some(1_500.0))), 0);
    drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 900.0, 1_000);
    assert!(drive.model.drive_view().unwrap().zone.is_none());
    assert_eq!(drive.spoken, Vec::<String>::new());
}

/// 1 km east with a stop half way.
fn route_with_a_stop() -> Arc<Route> {
    let maneuver = |at: f64, kind| Maneuver {
        at: Meters::new(at),
        kind,
        modifier: None,
        street: None,
    };
    let maneuvers = vec![
        maneuver(0.0, ManeuverKind::Depart),
        maneuver(500.0, ManeuverKind::Stop),
        maneuver(1_000.0, ManeuverKind::Arrive),
    ];
    let line = line(&[(1_000.0, 0.0)]);
    Arc::new(Route::new(line, maneuvers).unwrap())
}

#[test]
fn a_stop_is_said_apart_from_the_arrival_at_the_end() {
    let route = route_with_a_stop();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );

    drive.along(route.line(), 0.0, 1_000.0, 0);

    let said: Vec<String> = drive
        .spoken
        .iter()
        .map(|text| text.to_lowercase())
        .collect();
    let about = |words: &str| said.iter().filter(|text| text.contains(words)).count();
    assert_eq!(about("arrived at your stop"), 1, "{said:?}");
    assert_eq!(about("arrived at your destination"), 1, "{said:?}");
}

#[test]
fn a_trip_moved_to_another_route_goes_on_without_the_stop() {
    let with_stop = route_with_a_stop();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&with_stop),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now = drive.along(with_stop.line(), 0.0, 200.0, 0);
    assert_eq!(drive.model.drive_view().unwrap().stops_left, 1);

    let other = self::route();
    drive.send(
        Input::ChangeRoute {
            route: Arc::clone(&other),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        now,
    );
    drive.along(other.line(), 200.0, 400.0, now + 1_000);

    assert_eq!(drive.model.drive_view().unwrap().stops_left, 0);
}

#[test]
fn a_zone_of_the_route_left_behind_is_not_told_on_the_new_one() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(zone(500.0, Some(1_500.0))), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 400.0, 1_000);

    drive.send(
        Input::ChangeRoute {
            route: route(),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        now,
    );
    drive.along(&path, 400.0, 900.0, now + 1_000);

    assert!(drive.model.drive_view().unwrap().zone.is_none());
    assert!(!drive.events.contains(&Event::ZoneEntered));
}

/// Speed bumps and level crossings on the first leg, this many meters along it.
fn hazards(bumps: &[f64], crossings: &[f64]) -> Arc<dw_route::RoadPoints> {
    Arc::new(dw_route::RoadPoints {
        bumps: bumps.iter().map(|&at| east(at)).collect(),
        crossings: crossings.iter().map(|&at| east(at)).collect(),
        ..dw_route::RoadPoints::default()
    })
}

fn hazards_told(drive: &Drive) -> usize {
    let told = drive.events.iter();
    told.filter(|&&event| event == Event::HazardAhead).count()
}

#[test]
fn a_bump_and_a_crossing_are_each_told_once_before_them() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(hazards(&[500.0], &[1_200.0])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 400.0, 1_000);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    let at = drive.along(&path, 400.0, 450.0, at);
    let ahead = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(ahead.kind, crate::HazardKind::SpeedBump);
    assert!((ahead.distance.get() - 50.0).abs() < 15.0);
    let at = drive.along(&path, 450.0, 1_100.0, at);
    let ahead = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(ahead.kind, crate::HazardKind::LevelCrossing);
    assert!((ahead.distance.get() - 100.0).abs() < 15.0);
    drive.along(&path, 1_100.0, 1_500.0, at);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    assert_eq!(hazards_told(&drive), 2);
    assert_eq!(drive.spoken, ["Speed bump ahead", "Level crossing ahead"]);
}

#[test]
fn a_run_of_bumps_is_spoken_once_and_each_is_still_shown() {
    let mut drive = started(Verbosity::AlertsOnly);
    let points = hazards(&[500.0, 560.0, 700.0, 1_100.0], &[]);
    drive.send(Input::SetRoadPoints(points), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 540.0, 1_000);
    let next = drive.model.drive_view().unwrap().hazard.unwrap();
    assert!((next.distance.get() - 20.0).abs() < 15.0);
    drive.along(&path, 540.0, 1_500.0, at);
    assert_eq!(hazards_told(&drive), 4);
    // The fourth is far enough after the third to be a run of its own.
    assert_eq!(drive.spoken, ["Speed bump ahead", "Speed bump ahead"]);
}

#[test]
fn each_hazard_has_a_switch_of_its_own() {
    let mut drive = started(Verbosity::AlertsOnly);
    let off = Input::SetHazardAlerts(crate::HazardKind::SpeedBump, false);
    drive.send(off, 0);
    drive.send(Input::SetRoadPoints(hazards(&[500.0], &[1_200.0])), 0);
    drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 1_500.0, 1_000);
    assert_eq!(hazards_told(&drive), 1);
    assert_eq!(drive.spoken, ["Level crossing ahead"]);

    let mut none = started(Verbosity::AlertsOnly);
    let off = Input::SetHazardAlerts(crate::HazardKind::LevelCrossing, false);
    none.send(off, 0);
    none.send(Input::SetRoadPoints(hazards(&[], &[500.0])), 0);
    none.along(&line(&[(2_000.0, 0.0)]), 0.0, 450.0, 1_000);
    assert!(none.model.drive_view().unwrap().hazard.is_none());
    assert_eq!(hazards_told(&none), 0);
    assert_eq!(none.spoken, Vec::<String>::new());
}

#[test]
fn a_bump_of_the_route_left_behind_is_not_told_on_the_new_one() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(hazards(&[500.0], &[])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 300.0, 1_000);

    drive.send(
        Input::ChangeRoute {
            route: route(),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        now,
    );
    drive.along(&path, 300.0, 480.0, now + 1_000);

    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    assert_eq!(hazards_told(&drive), 0);
}

fn bump_alerts(path: Polyline, bumps: &[f64]) -> crate::alerts::RoadAlerts {
    crate::alerts::RoadAlerts::on_route(&Route::bare(path), &hazards(bumps, &[]))
}

fn bump_at(alerts: &mut crate::alerts::RoadAlerts, along: f64) -> Option<bool> {
    let speed = Kph::from_meters_per_second(SPEED_MPS);
    let [_, bump] = alerts.advance_hazards(Meters::new(along), speed, |_| true);
    bump.map(|bump| bump.spoken)
}

#[test]
fn a_bump_passed_twice_on_the_way_out_and_back_is_told_twice() {
    // 1 km east, around a block 200 m north, and back west along the same street.
    let path = line(&[
        (1_000.0, 0.0),
        (0.0, 200.0),
        (200.0, 0.0),
        (0.0, -200.0),
        (-1_200.0, 0.0),
    ]);
    let mut alerts = bump_alerts(path, &[500.0]);

    assert_eq!(bump_at(&mut alerts, 450.0), Some(true));
    assert_eq!(bump_at(&mut alerts, 1_000.0), None);
    // The second pass is 700 m after the corner at 1.6 km.
    assert_eq!(bump_at(&mut alerts, 2_250.0), Some(true));
}

#[test]
fn a_bump_just_crossed_when_the_trip_starts_is_not_told_as_ahead() {
    let mut alerts = bump_alerts(line(&[(2_000.0, 0.0)]), &[500.0, 900.0]);

    assert_eq!(bump_at(&mut alerts, 512.0), None);
    assert_eq!(bump_at(&mut alerts, 850.0), Some(true));
}

#[test]
fn a_bump_whose_sentence_lost_its_turn_leaves_the_run_to_the_next_one() {
    let mut alerts = bump_alerts(line(&[(2_000.0, 0.0)]), &[500.0, 560.0, 620.0]);
    assert_eq!(bump_at(&mut alerts, 450.0), Some(true));
    assert_eq!(bump_at(&mut alerts, 530.0), Some(false));

    alerts.bump_unsaid();

    assert_eq!(bump_at(&mut alerts, 590.0), Some(true));
}

#[test]
fn the_same_points_handed_over_again_are_not_told_twice() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(hazards(&[500.0], &[1_200.0])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 450.0, 1_000);
    assert_eq!(hazards_told(&drive), 1);

    drive.send(Input::SetRoadPoints(hazards(&[500.0], &[1_200.0])), now);
    drive.along(&path, 460.0, 1_500.0, now + 1_000);

    assert_eq!(hazards_told(&drive), 2);
    assert_eq!(drive.spoken, ["Speed bump ahead", "Level crossing ahead"]);
}

#[test]
fn bumps_a_few_meters_apart_are_each_told() {
    let mut alerts = bump_alerts(line(&[(2_000.0, 0.0)]), &[500.0, 515.0]);

    assert_eq!(bump_at(&mut alerts, 450.0), Some(true));
    assert_eq!(bump_at(&mut alerts, 500.0), None);
    assert_eq!(bump_at(&mut alerts, 510.0), Some(false));
}

#[test]
fn a_camera_beyond_the_side_of_the_road_is_not_of_the_route() {
    let route = Route::bare(line(&[(2_000.0, 0.0)]));
    let degree = 111_195.0;
    let points = dw_route::RoadPoints {
        cameras: vec![dw_route::Camera {
            position: LatLng::new(34.0 / degree, 1_000.0 / degree).unwrap(),
            limit_kph: None,
        }],
        countries: vec!["BR".to_owned()],
        ..dw_route::RoadPoints::default()
    };
    let mut alerts = crate::alerts::RoadAlerts::on_route(&route, &points);

    let speed = Kph::from_meters_per_second(SPEED_MPS);
    // Cameras near the route are asked for apart, and told as near only.
    assert_eq!(
        alerts.advance(Meters::new(900.0), speed, false),
        [None, None, None]
    );
}

#[test]
fn a_point_new_to_the_list_before_the_one_told_of_is_still_told_and_that_one_is_not_again() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(hazards(&[], &[1_200.0])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 1_060.0, 1_000);
    assert_eq!(hazards_told(&drive), 1);

    drive.send(Input::SetRoadPoints(hazards(&[], &[1_100.0, 1_200.0])), now);
    drive.along(&path, 1_070.0, 1_500.0, now + 1_000);

    assert_eq!(hazards_told(&drive), 2);
}

#[test]
fn a_hazard_ahead_is_told_when_its_switch_is_turned_on_before_it() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(
        Input::SetHazardAlerts(crate::HazardKind::LevelCrossing, false),
        0,
    );
    drive.send(Input::SetRoadPoints(hazards(&[], &[1_200.0])), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 1_100.0, 1_000);
    assert_eq!(hazards_told(&drive), 0);

    drive.send(
        Input::SetHazardAlerts(crate::HazardKind::LevelCrossing, true),
        now,
    );
    drive.along(&path, 1_110.0, 1_150.0, now + 1_000);

    assert_eq!(hazards_told(&drive), 1);
    assert_eq!(drive.spoken, ["Level crossing ahead"]);
}

/// Cobbles from 600 m to 900 m and dirt from 1.2 km to 1.6 km.
fn rough_on(route: &Route) -> Arc<dw_route::RoadLimits> {
    let kept = format!(
        "dwlimits2,{:.0}\n600,900,r\n1200,1600,u\n",
        route.line().length().get()
    );
    Arc::new(dw_route::RoadLimits::from_bytes(kept.as_bytes(), route.line()).unwrap())
}

#[test]
fn a_rough_stretch_is_told_once_before_it_starts() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: rough_on(&route),
        },
        0,
    );
    let at = drive.along(route.line(), 0.0, 400.0, 1_000);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    let at = drive.along(route.line(), 400.0, 500.0, at);
    let ahead = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(ahead.kind, crate::HazardKind::RoughPaving);
    assert!((ahead.distance.get() - 100.0).abs() < 15.0);
    // The same limits handed over again, as when a trip starts, say nothing anew.
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: rough_on(&route),
        },
        at,
    );
    let at = drive.along(route.line(), 500.0, 700.0, at);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    drive.along(route.line(), 700.0, 1_500.0, at);

    assert_eq!(hazards_told(&drive), 2);
    assert_eq!(ahead.length, Some(Meters::new(300.0)));
    let said = [
        "Rough paving ahead, for 300 meters",
        "Unpaved road ahead, for 400 meters",
    ];
    assert_eq!(drive.spoken, said);
}

fn floods_on(stretches: &[(f64, f64)]) -> Input {
    let ahead = stretches.iter().map(|&(from, to)| dw_route::FloodStretch {
        from: Meters::new(from),
        to: Meters::new(to),
    });
    Input::SetFloodsAhead(ahead.collect())
}

#[test]
fn a_place_that_floods_is_shown_and_said_once_before_it_starts() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(floods_on(&[(800.0, 1_200.0)]), 0);
    let at = drive.along(route.line(), 0.0, 400.0, 1_000);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    let at = drive.along(route.line(), 400.0, 700.0, at);
    let ahead = drive.model.drive_view().unwrap().hazard.unwrap();
    assert_eq!(ahead.kind, crate::HazardKind::Flood);
    assert_eq!(ahead.length, Some(Meters::new(400.0)));
    // The same place in the next reading is not told again.
    drive.send(floods_on(&[(800.0, 1_200.0)]), at);
    drive.along(route.line(), 700.0, 1_500.0, at);
    assert_eq!(hazards_told(&drive), 1);
    let said = ["Stretch that floods in heavy rain ahead, for 400 meters"];
    assert_eq!(drive.spoken, said);
}

#[test]
fn a_place_that_floods_is_told_when_its_switch_goes_on_before_it() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetHazardAlerts(crate::HazardKind::Flood, false), 0);
    drive.send(floods_on(&[(800.0, 1_200.0)]), 0);
    let at = drive.along(route.line(), 0.0, 600.0, 1_000);
    assert_eq!(hazards_told(&drive), 0);
    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    drive.send(Input::SetHazardAlerts(crate::HazardKind::Flood, true), at);
    drive.along(route.line(), 600.0, 700.0, at);
    assert_eq!(hazards_told(&drive), 1);
}

#[test]
fn a_place_that_floods_on_the_route_left_behind_is_not_told_on_the_new_one() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(floods_on(&[(800.0, 1_200.0)]), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 300.0, 1_000);
    drive.send(
        Input::ChangeRoute {
            route: route(),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        now,
    );
    drive.along(&path, 300.0, 780.0, now + 1_000);
    assert_eq!(hazards_told(&drive), 0);
}

#[test]
fn rough_surface_warnings_have_one_switch() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    let off = Input::SetHazardAlerts(crate::HazardKind::Unpaved, false);
    drive.send(off, 0);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: rough_on(&route),
        },
        0,
    );

    drive.along(route.line(), 0.0, 1_500.0, 1_000);

    assert_eq!(hazards_told(&drive), 0);
    assert_eq!(drive.spoken, Vec::<String>::new());
}

#[test]
fn a_rough_stretch_of_the_route_left_behind_is_not_told_on_the_new_one() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(
        Input::SetRoadLimits {
            route: route(),
            limits: rough_on(&route()),
        },
        0,
    );
    let path = line(&[(2_000.0, 0.0)]);
    let now = drive.along(&path, 0.0, 300.0, 1_000);

    drive.send(
        Input::ChangeRoute {
            route: route(),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        now,
    );
    drive.along(&path, 300.0, 580.0, now + 1_000);

    assert!(drive.model.drive_view().unwrap().hazard.is_none());
    assert_eq!(hazards_told(&drive), 0);
}

#[test]
fn a_turn_told_another_way_is_not_said_as_it_was_before() {
    let before = route();
    let mut drive = started(Verbosity::Full);
    drive.speech_ms = 45_000;
    let now = drive.along(before.line(), 1_300.0, 1_720.0, 1_000);
    // The first sentence is still being said, and the one for 300 m waits behind it.
    let (first, _) = drive.playing.unwrap();
    assert_eq!(drive.spoken.len(), 1);

    let mut maneuvers = before.maneuvers().to_vec();
    maneuvers[1].modifier = Some(Modifier::Right);
    let line = before.line().clone();
    let after = Arc::new(Route::new(line, maneuvers).unwrap());
    let limits = limits_on(&after, 60);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&after),
            limits,
        },
        now,
    );
    let result = EffectResult::SpeechDone;
    drive.send(Input::EffectResult { id: first, result }, now);
    // What waited is made again as its turn comes.
    assert_eq!(drive.spoken.len(), 2);
    assert!(drive.spoken[1].contains("turn right"), "{:?}", drive.spoken);
}

#[test]
fn with_no_trip_a_change_of_route_starts_none() {
    let mut drive = Drive::new(model(Locale::En));

    drive.send(
        Input::ChangeRoute {
            route: route(),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        0,
    );

    assert!(drive.model.drive_view().is_none());
}

/// A limit of `kph` from the start to 1 km, then an estimate of 40 km/h to 2 km.
fn limits_on(route: &Route, kph: u16) -> Arc<dw_route::RoadLimits> {
    let kept = format!(
        "dwlimits1,{:.0}\n0,1000,{kph},s\n1000,2000,40,e\n",
        route.line().length().get()
    );
    Arc::new(dw_route::RoadLimits::from_bytes(kept.as_bytes(), route.line()).unwrap())
}

#[test]
fn the_limit_of_the_road_follows_progress_and_its_switches() {
    let route = route();
    let mut drive = started(Verbosity::Full);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: limits_on(&route, 60),
        },
        0,
    );
    let shown = |drive: &Drive| drive.model.drive_view().unwrap().road_limit;

    let now_ms = drive.along(route.line(), 0.0, 900.0, 1_000);
    assert_eq!(
        shown(&drive),
        Some(RoadLimit {
            kph: 60,
            estimated: false
        })
    );
    let now_ms = drive.along(route.line(), 900.0, 1_500.0, now_ms);
    let estimate = Some(RoadLimit {
        kph: 40,
        estimated: true,
    });
    assert_eq!(shown(&drive), estimate);

    drive.send(Input::SetRoadLimitShown(RoadLimitShown::Signed), now_ms);
    assert_eq!(shown(&drive), None);
    drive.send(Input::SetRoadLimitShown(RoadLimitShown::Nothing), now_ms);
    assert_eq!(shown(&drive), None);
    drive.send(
        Input::SetRoadLimitShown(RoadLimitShown::SignedAndEstimated),
        now_ms,
    );
    assert_eq!(shown(&drive), estimate);
}

#[test]
fn the_limit_of_the_road_neither_warns_nor_is_spoken() {
    let route = route();
    let mut plain = started(Verbosity::Full);
    plain.along(route.line(), 0.0, 1_900.0, 1_000);
    let mut drive = started(Verbosity::Full);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: limits_on(&route, 5),
        },
        0,
    );

    drive.along(route.line(), 0.0, 1_900.0, 1_000);

    assert!(
        drive
            .model
            .drive_view()
            .unwrap()
            .road_limit
            .unwrap()
            .estimated
    );
    assert!(!drive.events.contains(&Event::Speeding));
    assert_eq!(drive.spoken, plain.spoken);
}

/// The limits of `route`, with one junction 400 m along it.
fn junction_on(route: &Route, choice: &str) -> Arc<dw_route::RoadLimits> {
    let kept = format!(
        "dwlimits3,{:.0}\nj,400,{choice}\n",
        route.line().length().get()
    );
    Arc::new(dw_route::RoadLimits::from_bytes(kept.as_bytes(), route.line()).unwrap())
}

/// A straight way of 1 km with one turn on it, if any, and the junction told of.
fn past_junction(turn_at: Option<f64>, choice: &str) -> (Drive, Arc<Route>) {
    let degree = 111_195.0;
    let line = Polyline::new(vec![
        LatLng::new(0.0, 0.0).unwrap(),
        LatLng::new(1_000.0 / degree, 0.0).unwrap(),
    ])
    .unwrap();
    let turns = turn_at.map(|at| Maneuver {
        at: Meters::new(at),
        kind: ManeuverKind::Turn,
        modifier: Some(Modifier::Left),
        street: None,
    });
    let plain = Route::new(line, turns.into_iter().collect()).unwrap();
    let limits = junction_on(&plain, choice);
    let told = Arc::new(plain.with_decisions(limits.decisions()));
    let mut drive = drive(Locale::PtBr, Verbosity::Full);
    drive.send(
        Input::StartTrip {
            route: Arc::new(plain),
            kind: RouteKind::Drawn,
        },
        0,
    );
    // They become known during the drive, as with a slow network.
    let at = drive.along(told.line(), 0.0, 50.0, 1_000);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&told),
            limits,
        },
        at,
    );
    drive.along(told.line(), 50.0, 380.0, at);
    (drive, told)
}

#[test]
fn a_tunnel_is_known_to_be_one_also_with_no_position_and_ends_where_it_ends() {
    let route = route();
    let length = route.line().length().get();
    let kept = format!("dwlimits5,{length:.0}\nv\nv,500,900\n");
    let limits = Arc::new(dw_route::RoadLimits::from_bytes(kept.as_bytes(), route.line()).unwrap());
    let mut drive = Drive::new(model(Locale::En));
    let kind = RouteKind::Drawn;
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind,
        },
        0,
    );
    let told = Arc::clone(&route);
    drive.send(
        Input::SetRoadLimits {
            route: told,
            limits,
        },
        500,
    );
    let inside = |drive: &Drive| drive.model.drive_view().unwrap().in_tunnel;

    let at = drive.along(route.line(), 0.0, 490.0, 1_000);
    assert!(!inside(&drive));
    // The signal is lost at the mouth of it, at 10 m/s.
    for second in 1..=10 {
        drive.send(Input::Tick, at + second * 1_000);
    }
    assert!(!drive.model.drive_view().unwrap().confident);
    assert!(inside(&drive));

    drive.along(route.line(), 910.0, 950.0, at + 45_000);
    assert!(!inside(&drive));
}

#[test]
fn a_junction_learned_before_a_turn_that_waits_does_not_silence_the_turn() {
    let line = line(&[(1_000.0, 0.0)]);
    let turn = Maneuver {
        at: Meters::new(680.0),
        kind: ManeuverKind::Turn,
        modifier: Some(Modifier::Left),
        street: None,
    };
    let plain = Route::new(line, vec![turn]).unwrap();
    let limits = junction_on(&plain, "r,9");
    let told = Arc::new(plain.with_decisions(limits.decisions()));
    assert_eq!(told.maneuvers().len(), plain.maneuvers().len() + 1);
    let mut drive = Drive::new(model(Locale::En));
    let kind = RouteKind::Drawn;
    let route = Arc::new(plain);
    drive.send(Input::StartTrip { route, kind }, 0);
    let at = drive.along(told.line(), 0.0, 340.0, 1_000);
    // Something long is being said when the turn is announced, so the turn waits behind it.
    drive.speech_ms = 9_000;
    drive.send(Input::RepeatPrompt, at);
    let at = drive.along(told.line(), 350.0, 390.0, at);

    let route = Arc::clone(&told);
    drive.send(Input::SetRoadLimits { route, limits }, at);
    drive.speech_ms = 1_000;
    let before = drive.spoken.len();
    drive.along(told.line(), 400.0, 560.0, at);

    let said = drive.spoken.get(before..).unwrap();
    assert!(
        said.iter().any(|text| text.contains("turn left")),
        "{said:?}"
    );
}

#[test]
fn a_fork_the_line_does_not_show_is_told() {
    let (drive, _) = past_junction(None, "r,9");
    let next = drive.model.drive_view().unwrap().next.unwrap();
    assert_eq!((next.sign, next.tricky), (Sign::KeepRight, Some(true)));
    assert!(
        drive
            .spoken
            .iter()
            .any(|said| said == "Mantenha-se à direita"),
        "{:?}",
        drive.spoken
    );
}

#[test]
fn a_turn_into_one_of_two_roads_is_told_with_the_side_to_keep_to() {
    let (drive, _) = past_junction(Some(400.0), "R,-103");
    let next = drive.model.drive_view().unwrap().next.unwrap();
    assert_eq!((next.sign, next.then), (Sign::Left, Some(Sign::KeepRight)));
    assert!(
        drive
            .spoken
            .iter()
            .any(|said| said == "Vire à esquerda e depois mantenha-se à direita"),
        "{:?}",
        drive.spoken
    );
}

#[test]
fn off_the_route_no_camera_of_it_is_shown() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(camera_at(1_000.0, &["BR"])), 0);
    let at = drive.along(&line(&[(2_000.0, 0.0)]), 0.0, 800.0, 1_000);
    assert!(drive.model.drive_view().unwrap().camera.is_some());

    // Two hundred meters north of the line.
    let north = 200.0 / 111_195.0;
    let beside = Polyline::new(vec![
        LatLng::new(north, 0.0).unwrap(),
        LatLng::new(north, east(2_000.0).lng()).unwrap(),
    ])
    .unwrap();
    drive.along(&beside, 810.0, 880.0, at);

    let view = drive.model.drive_view().unwrap();
    assert!(view.off_route);
    assert_eq!(view.camera, None);
}

#[test]
fn road_points_read_again_inside_a_zone_do_not_enter_it_twice() {
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetRoadPoints(zone(500.0, Some(1_500.0))), 0);
    let path = line(&[(2_000.0, 0.0)]);
    let at = drive.along(&path, 0.0, 900.0, 1_000);

    drive.send(Input::SetRoadPoints(zone(500.0, Some(1_500.0))), at);

    let inside = drive.model.drive_view().unwrap().zone.unwrap();
    assert!(inside.average.is_some());
    drive.along(&path, 900.0, 1_100.0, at);
    let entered = drive
        .events
        .iter()
        .filter(|&&event| event == Event::ZoneEntered);
    assert_eq!(entered.count(), 1);
}

#[test]
fn a_zone_with_no_end_gives_way_to_the_next_one() {
    let gate = |at, limit_kph, id: &str| dw_route::ZoneGate {
        position: east(at),
        limit_kph: Some(limit_kph),
        id: id.to_owned(),
    };
    let points = dw_route::RoadPoints {
        zone_starts: vec![gate(100.0, 30, "a"), gate(500.0, 60, "b")],
        zone_ends: vec![gate(1_500.0, 60, "b")],
        ..dw_route::RoadPoints::default()
    };
    let route = Route::bare(line(&[(2_000.0, 0.0)]));
    let mut zones = crate::zones::Zones::on_route(&route, &points);
    let first = zones.advance(Meters::new(200.0), 0).entered.unwrap();
    assert_eq!(first.limit_kph, Some(30));

    let second = zones.advance(Meters::new(600.0), 40_000);

    assert!(!second.left);
    assert_eq!(second.entered.unwrap().limit_kph, Some(60));
}

#[test]
fn the_arrival_is_said_over_a_turn_that_waits() {
    let route = route();
    let mut drive = started(Verbosity::Full);
    let mut now = drive.along(route.line(), 0.0, 2_400.0, 1_000);
    // From here on nothing finishes being said, so what is asked for waits.
    drive.speech_ms = 100_000;
    let mut along = 2_410.0;
    while !drive.events.contains(&Event::Arrived) && along <= 2_500.0 {
        // The first may be said at once, the second waits.
        drive.send(Input::RepeatPrompt, now);
        drive.send(Input::RepeatPrompt, now);
        now = drive.along(route.line(), along, along, now);
        along += 10.0;
    }
    assert!(drive.events.contains(&Event::Arrived));

    let (id, _) = drive.playing.unwrap();
    drive.send(
        Input::EffectResult {
            id,
            result: EffectResult::SpeechDone,
        },
        now,
    );

    assert_eq!(
        drive.spoken.last().map(String::as_str),
        Some("You have arrived at your destination")
    );
}

/// A place `east_m` meters east of Praça da Sé.
fn east_of_se(east_m: f64) -> LatLng {
    LatLng::new(-23.5503, -46.6339)
        .unwrap()
        .destination(Bearing::new(90.0), Meters::new(east_m))
}

/// 1 km east with a stop at 500 m and a left turn at 800 m.
fn route_with_a_stop_before_a_turn() -> Arc<Route> {
    let maneuver = |at: f64, kind, modifier| Maneuver {
        at: Meters::new(at),
        kind,
        modifier,
        street: None,
    };
    let maneuvers = vec![
        maneuver(0.0, ManeuverKind::Depart, None),
        maneuver(500.0, ManeuverKind::Stop, None),
        maneuver(800.0, ManeuverKind::Turn, Some(Modifier::Left)),
        maneuver(1_000.0, ManeuverKind::Arrive, None),
    ];
    let line = Polyline::new(vec![east_of_se(0.0), east_of_se(1_000.0)]).unwrap();
    Arc::new(Route::new(line, maneuvers).unwrap())
}

#[test]
fn a_stop_is_said_over_a_turn_that_waits_and_the_turn_is_said_after_it() {
    let route = route_with_a_stop_before_a_turn();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now = drive.along(route.line(), 100.0, 100.0, 1_000);
    // Still being said when the stop is reached.
    drive.speech_ms = 100_000;
    drive.send(Input::RepeatPrompt, now);
    let (first, _) = drive.playing.unwrap();
    let now = drive.along(route.line(), 110.0, 460.0, now);
    // One position both reaches the stop and calls the turn.
    let now = drive.along(route.line(), 510.0, 520.0, now);
    let before = drive.spoken.len();
    drive.speech_ms = 2_500;

    drive.send(
        Input::EffectResult {
            id: first,
            result: EffectResult::SpeechDone,
        },
        now,
    );
    drive.along(route.line(), 530.0, 600.0, now);

    let said: Vec<String> = drive
        .spoken
        .iter()
        .skip(before)
        .map(|text| text.to_lowercase())
        .collect();
    assert!(
        matches!(
            said.as_slice(),
            [stop, turn, ..]
                if stop.contains("arrived at your stop") && turn.contains("turn left")
        ),
        "{said:?}"
    );
}

#[test]
fn a_turn_made_while_a_stop_is_being_said_is_not_said_after_it() {
    let route = route_with_a_stop_before_a_turn();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now = drive.along(route.line(), 100.0, 460.0, 1_000);
    // The stop is still being said when the turn after it is made.
    drive.speech_ms = 1_000_000;
    let now = drive.along(route.line(), 470.0, 850.0, now);
    let (stop, _) = drive.playing.unwrap();
    let before = drive.spoken.len();

    drive.send(
        Input::EffectResult {
            id: stop,
            result: EffectResult::SpeechDone,
        },
        now,
    );

    let said: Vec<&String> = drive.spoken.iter().skip(before).collect();
    assert!(
        said.iter()
            .all(|text| !text.to_lowercase().contains("left")),
        "{said:?}"
    );
}

/// 1 km east, a left turn, 1.5 km north, a right turn, 500 m east.
fn left_and_then_right() -> Arc<Route> {
    let maneuver = |at: f64, kind, modifier| Maneuver {
        at: Meters::new(at),
        kind,
        modifier,
        street: None,
    };
    let maneuvers = vec![
        maneuver(0.0, ManeuverKind::Depart, None),
        maneuver(1_000.0, ManeuverKind::Turn, Some(Modifier::Left)),
        maneuver(2_500.0, ManeuverKind::Turn, Some(Modifier::Right)),
        maneuver(3_000.0, ManeuverKind::Arrive, None),
    ];
    let path = line(&[(1_000.0, 0.0), (0.0, 1_500.0), (500.0, 0.0)]);
    Arc::new(Route::new(path, maneuvers).unwrap())
}

/// The left turn is told to the end, and the driver asks what follows it while something else is
/// being said if `waits`, or hears the answer at once.
fn asked_what_follows(route: &Arc<Route>, waits: bool) -> (Drive, u64) {
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    let now = drive.along(route.line(), 600.0, 800.0, 0);
    drive.speech_ms = 4_000;
    if waits {
        drive.send(Input::RepeatPrompt, now);
    }
    drive.send(Input::SayWhatFollows, now);
    (drive, now)
}

#[test]
fn an_answer_about_a_later_turn_outlives_the_turn_before_it() {
    let route = left_and_then_right();
    let mut drive = Drive::new(model(Locale::En));
    let start = Input::StartTrip {
        route: Arc::clone(&route),
        kind: RouteKind::Drawn,
    };
    drive.send(start, 0);
    // The left turn is still being said when the driver asks what follows it, and then makes it.
    drive.speech_ms = 1_000_000;
    let now = drive.along(route.line(), 900.0, 990.0, 0);
    drive.send(Input::SayWhatFollows, now);
    let now = drive.along(route.line(), 1_000.0, 1_020.0, now);
    let (left, _) = drive.playing.unwrap();
    let before = drive.spoken.len();

    let result = EffectResult::SpeechDone;
    drive.send(Input::EffectResult { id: left, result }, now);

    let said: Vec<&String> = drive.spoken.iter().skip(before).collect();
    assert!(
        matches!(said.as_slice(), [text] if text.contains("right")),
        "{said:?}"
    );
}

#[test]
fn an_answer_cut_by_new_units_is_given_again_in_them() {
    let route = left_and_then_right();
    let (mut drive, now) = asked_what_follows(&route, false);
    let before = drive.spoken.len();
    assert!(drive.spoken[before - 1].contains("turn right"));

    drive.send(Input::SetUnits(Units::Imperial), now);
    drive.along(route.line(), 805.0, 830.0, now);

    let said = &drive.spoken[before..];
    assert!(
        matches!(said, [text] if text.contains("mile") && text.contains("turn right")),
        "{said:?}"
    );
}

#[test]
fn a_turn_cut_by_new_units_is_said_again_before_the_one_that_waits() {
    let route = left_and_then_right();
    let (mut drive, now) = asked_what_follows(&route, true);
    let before = drive.spoken.len();

    drive.send(Input::SetUnits(Units::Imperial), now);
    drive.along(route.line(), 805.0, 890.0, now);

    let said = &drive.spoken[before..];
    assert!(
        matches!(said, [first, then, ..] if first.contains("turn left") && then.contains("turn right")),
        "{said:?}"
    );
}

#[test]
fn an_answer_cut_by_new_units_is_given_again_when_a_fork_took_the_place_of_its_bend() {
    let route = left_and_then_right();
    let (mut drive, now) = asked_what_follows(&route, false);
    let mut maneuvers = route.maneuvers().to_vec();
    maneuvers[2].kind = ManeuverKind::Fork;
    maneuvers[2].modifier = Some(Modifier::SlightRight);
    maneuvers[2].at = Meters::new(maneuvers[2].at.get() - 5.0);
    let line = route.line().clone();
    let told = Arc::new(Route::new(line, maneuvers).unwrap());
    let limits = limits_on(&told, 60);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&told),
            limits,
        },
        now,
    );
    let before = drive.spoken.len();

    drive.send(Input::SetUnits(Units::Imperial), now);
    drive.along(told.line(), 805.0, 830.0, now);

    let said = &drive.spoken[before..];
    assert!(
        matches!(said, [text] if text.contains("mile") && text.contains("keep right")),
        "{said:?}"
    );
}

#[test]
fn an_answer_that_waits_follows_its_turn_past_a_junction_learned_before_it() {
    let route = left_and_then_right();
    let (mut drive, now) = asked_what_follows(&route, true);
    let mut maneuvers = route.maneuvers().to_vec();
    let mut junction = maneuvers[1].clone();
    junction.at = Meters::new(1_500.0);
    junction.kind = ManeuverKind::Fork;
    maneuvers.insert(2, junction);
    let line = route.line().clone();
    let told = Arc::new(Route::new(line, maneuvers).unwrap());
    let limits = limits_on(&told, 60);
    let before = drive.spoken.len();

    let route = Arc::clone(&told);
    drive.send(Input::SetRoadLimits { route, limits }, now);
    drive.along(told.line(), 805.0, 870.0, now + 1_000);

    let said = &drive.spoken[before..];
    assert!(
        matches!(said, [text] if text.contains("turn right")),
        "{said:?}"
    );
}

#[test]
fn a_zone_cut_behind_the_driver_by_a_new_list_is_not_kept() {
    let gate = |at, limit_kph, id: &str| dw_route::ZoneGate {
        position: east_of_se(at),
        limit_kph: Some(limit_kph),
        id: id.to_owned(),
    };
    let points = |zone_starts| dw_route::RoadPoints {
        zone_starts,
        ..dw_route::RoadPoints::default()
    };
    let route = Route::bare(Polyline::new(vec![east_of_se(0.0), east_of_se(2_000.0)]).unwrap());
    let before = points(vec![gate(100.0, 30, "a")]);
    let mut zones = crate::zones::Zones::on_route(&route, &before);
    zones.advance(Meters::new(200.0), 0);
    zones.advance(Meters::new(600.0), 40_000);

    let after = points(vec![gate(100.0, 30, "a"), gate(500.0, 60, "b")]);
    let mut reloaded = crate::zones::Zones::on_route(&route, &after);
    reloaded.carry_on(&zones);

    assert_eq!(reloaded.current(), None);
    let next = reloaded.advance(Meters::new(610.0), 41_000);
    assert_eq!(next.entered.unwrap().limit_kph, Some(60));
}

#[test]
fn a_zone_whose_known_end_moves_back_past_the_driver_is_still_left() {
    let gate = |at| dw_route::ZoneGate {
        position: east_of_se(at),
        limit_kph: Some(30),
        id: "a".to_owned(),
    };
    let points = |end| dw_route::RoadPoints {
        zone_starts: vec![gate(100.0)],
        zone_ends: vec![gate(end)],
        ..dw_route::RoadPoints::default()
    };
    let route = Route::bare(Polyline::new(vec![east_of_se(0.0), east_of_se(2_000.0)]).unwrap());
    let mut zones = crate::zones::Zones::on_route(&route, &points(600.0));
    zones.advance(Meters::new(200.0), 0);
    zones.advance(Meters::new(598.0), 40_000);

    let mut reloaded = crate::zones::Zones::on_route(&route, &points(595.0));
    reloaded.carry_on(&zones);

    let next = reloaded.advance(Meters::new(610.0), 41_000);
    assert!(next.left);
    assert_eq!(next.entered, None);
}

#[test]
fn a_units_change_does_not_lose_a_reached_stop_that_waits() {
    let route = route_with_a_stop_before_a_turn();
    let mut drive = Drive::new(model(Locale::En));
    drive.send(
        Input::StartTrip {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
        },
        0,
    );
    let now = drive.along(route.line(), 100.0, 100.0, 1_000);
    // Still being said when the stop is reached.
    drive.speech_ms = 100_000;
    drive.send(Input::RepeatPrompt, now);
    let now = drive.along(route.line(), 110.0, 520.0, now);
    let before = drive.spoken.len();

    drive.send(Input::SetUnits(Units::Imperial), now);

    let said: Vec<String> = drive
        .spoken
        .iter()
        .skip(before)
        .map(|text| text.to_lowercase())
        .collect();
    assert!(
        matches!(said.as_slice(), [stop] if stop.contains("arrived at your stop")),
        "{said:?}"
    );
}

/// A sign of 30 km/h over the whole route.
fn signed_30(route: &Route) -> Arc<dw_route::RoadLimits> {
    let length = route.line().length().get();
    let kept = format!("dwlimits2,{length:.0}\n0,{length:.0},30,s\n");
    Arc::new(dw_route::RoadLimits::from_bytes(kept.as_bytes(), route.line()).unwrap())
}

#[test]
fn the_sign_of_the_road_goes_before_the_speed_chosen_and_the_margin_can_be_a_share() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    drive.send(Input::SetSpeedTolerance(0), 0);
    drive.send(Input::SetSpeedLimit(Some(100)), 0);
    // At 36 km/h, under the speed chosen, and no limit of the road is known yet.
    let at = drive.along(route.line(), 0.0, 200.0, 1_000);
    assert!(!drive.events.contains(&Event::Speeding));

    // 25 % over 30 km/h is more than 36, 15 % is not.
    drive.send(Input::SetSpeedTolerancePercent(25), at);
    drive.send(
        Input::SetRoadLimits {
            route: Arc::clone(&route),
            limits: signed_30(&route),
        },
        at,
    );
    let at = drive.along(route.line(), 200.0, 300.0, at);
    assert!(!drive.events.contains(&Event::Speeding));
    drive.send(Input::SetSpeedTolerancePercent(15), at);
    assert!(drive.events.contains(&Event::Speeding));

    // With the warning off the sign alone warns of nothing.
    drive.send(Input::SetSpeedLimit(None), at);
    assert!(drive.events.contains(&Event::SpeedOk));
}

#[test]
fn a_note_on_the_route_is_read_out_before_its_place_and_goes_with_the_route() {
    let route = route();
    let note = |at: f64, text: &str| LineNote {
        at: Meters::new(at),
        text: text.to_owned(),
        position: route.line().point_at(Meters::new(at)),
        clip: None,
    };
    let mut drive = started(Verbosity::AlertsOnly);
    let notes = vec![note(400.0, "Ask at the gate"), note(900.0, "Low branch")];
    drive.send(Input::SetLineNotes(notes), 0);

    let at = drive.along(route.line(), 0.0, 290.0, 1_000);
    assert_eq!(drive.spoken, Vec::<String>::new());
    let at = drive.along(route.line(), 290.0, 500.0, at);
    assert_eq!(drive.spoken, ["Ask at the gate"]);

    drive.send(
        Input::ChangeRoute {
            route: Arc::clone(&route),
            kind: RouteKind::Drawn,
            rerouted: false,
        },
        at,
    );
    drive.along(route.line(), 500.0, 1_000.0, at);
    assert_eq!(drive.spoken, ["Ask at the gate"]);
}

#[test]
fn a_note_is_not_read_out_while_muted_nor_left_over_once_the_trip_ends() {
    let route = route();
    let mut drive = started(Verbosity::Mute);
    let notes = [400.0, 900.0].map(|at| LineNote {
        at: Meters::new(at),
        text: "Ask at the gate".to_owned(),
        position: route.line().point_at(Meters::new(at)),
        clip: None,
    });
    drive.send(Input::SetLineNotes(notes.to_vec()), 0);

    let at = drive.along(route.line(), 0.0, 500.0, 1_000);
    assert_eq!(drive.spoken, Vec::<String>::new());
    assert_eq!(drive.model.notes_left().len(), 2);

    drive.send(Input::StopTrip, at);
    assert_eq!(drive.model.notes_left(), []);
}

#[test]
fn a_note_left_with_a_voice_is_asked_for_by_its_sound_and_its_text() {
    let route = route();
    let mut drive = started(Verbosity::AlertsOnly);
    let note = LineNote {
        at: Meters::new(400.0),
        text: "Ask at the gate".to_owned(),
        position: route.line().point_at(Meters::new(400.0)),
        clip: Some("note-1".to_owned()),
    };
    drive.send(Input::SetLineNotes(vec![note]), 0);
    drive.along(route.line(), 0.0, 500.0, 1_000);
    assert_eq!(drive.spoken, ["Ask at the gate"]);
    assert_eq!(drive.clips, [["note-1"]]);
}

#[test]
fn the_end_of_another_sentence_does_not_drop_the_answer_that_waits() {
    let route = left_and_then_right();
    let (mut drive, now) = asked_what_follows(&route, true);
    let (playing, _) = drive.playing.unwrap();
    // The position is not trusted for a moment, so no sentence can be made from it.
    let poor = Fix {
        position: route.line().point_at(Meters::new(810.0)),
        accuracy: Meters::new(1_000.0),
        speed: Some(Kph::from_meters_per_second(SPEED_MPS)),
        bearing: None,
        time_ms: now,
    };
    drive.send(Input::Location(poor), now);
    let mut others = crate::effect::EffectIds::default();
    let other = std::iter::repeat_with(|| others.next())
        .find(|&id| id != playing)
        .unwrap();
    let result = EffectResult::Cancelled;
    drive.send(Input::EffectResult { id: other, result }, now);
    let before = drive.spoken.len();

    drive.along(route.line(), 820.0, 900.0, now + 1_000);

    let said = &drive.spoken[before..];
    assert!(
        said.iter().any(|text| text.contains("turn right")),
        "{said:?}"
    );
}

#[test]
fn a_turn_driven_past_is_given_once_and_told_of_earlier_on_the_next_trip() {
    let start = || Input::StartTrip {
        route: route(),
        kind: RouteKind::Drawn,
    };
    let straight_on = line(&[(3_000.0, 0.0)]);
    let mut drive = Drive::new(model(Locale::En));
    drive.send(start(), 0);
    let now_ms = drive.along(&straight_on, 0.0, 2_200.0, 0);
    assert!(drive.events.contains(&Event::LeftRoute));
    let missed = drive.model.take_missed_turn().unwrap();
    let corner = route().line().point_at(Meters::new(2_000.0));
    assert!(missed.distance_to(corner).get() < 1.0, "{missed:?}");
    assert_eq!(drive.model.take_missed_turn(), None);

    // Told 1.5 km before the turn now, and not only 1 km before it.
    drive.send(Input::SetMissedTurns(vec![missed]), now_ms);
    drive.send(start(), now_ms);
    drive.spoken.clear();
    drive.along(route().line(), 0.0, 700.0, now_ms);
    assert_eq!(drive.spoken.len(), 1, "{:?}", drive.spoken);
}
