//! Recorded voices. A voice pack is a set of audio clips, and this module says which clips a
//! pack needs and which of them, in which order, say a prompt.
//!
//! The pieces of a sentence are read out of the language files: each message is rendered with a
//! mark in place of the distance and of the action, and the words around the marks become clips.
//! So word order follows the translation and needs no table of its own.

use fluent_bundle::FluentArgs;

use crate::catalog::{action_key, capitalized, place_key, status_key, weather_key};
use crate::{
    Action, Catalog, Locale, Prompt, SpokenDistance, Status, Units, WeatherDanger, Whereabouts,
};

/// One clip a complete voice pack holds.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Clip {
    /// The file name of the clip, without the extension: `a-z`, `0-9` and `-`.
    pub id: String,
    /// What is read aloud when the clip is recorded.
    pub text: String,
}

/// Exits past this one are left to the speech engine.
const ROUNDABOUT_EXITS: u8 = 8;
/// The kilometer distances that have a clip, in tenths. Announcements fall on these at road
/// speeds. A distance between two of them is left to the speech engine, never rounded again:
/// the voice says what the screen shows.
const KILOMETER_TENTHS: [u32; 16] = [
    10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 25, 30, 35, 40, 50,
];
/// The same for miles. They start lower because feet end at 950.
const MILE_TENTHS: [u32; 21] = [
    2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 25, 30,
];

const DISTANCE_MARK: char = '\u{1}';
const ACTION_MARK: char = '\u{2}';
/// Where the sentence before a joined one goes.
const SAID_MARK: char = '\u{3}';
const MARKS: [char; 3] = [DISTANCE_MARK, ACTION_MARK, SAID_MARK];

const STATUSES: [Status; 35] = [
    Status::Arrived,
    Status::StopReached,
    Status::OffRoute,
    Status::GuidingBack,
    Status::Recalculating,
    Status::BackOnRoute,
    Status::WrongWay,
    Status::NoRoadKnown,
    Status::MovingAway,
    Status::TakeBreak,
    Status::DangerZone,
    Status::RedLight,
    Status::AverageZone,
    Status::AverageZoneEnd,
    Status::SpeedBump,
    Status::HoleAhead,
    Status::LevelCrossing,
    Status::Unpaved,
    Status::RoughPaving,
    Status::FloodProne,
    Status::ClosedRoad,
    Status::CameraNear,
    Status::LowEmissionZone,
    Status::SchoolZone,
    Status::Toll,
    Status::SunGlare,
    Status::ChargeShort,
    Status::KeptNoRoad,
    Status::KeptWrongWay,
    Status::KeptNotForCars,
    Status::KeptBannedTurn,
    Status::KeptLowBridge,
    Status::KeptNarrowRoad,
    Status::KeptWeakRoad,
    Status::KeptRefused,
];

const ACTIONS: [Action; 16] = [
    Action::Continue,
    Action::UTurn,
    Action::SharpLeft,
    Action::Left,
    Action::SlightLeft,
    Action::SlightRight,
    Action::Right,
    Action::SharpRight,
    Action::KeepLeft,
    Action::KeepMiddle,
    Action::KeepRight,
    Action::Merge,
    Action::TakeRamp,
    Action::TakeExit,
    Action::EnterRoundabout,
    Action::Arrive,
];

const WHEREABOUTS: [Whereabouts; 4] = [
    Whereabouts::Ahead,
    Whereabouts::Right,
    Whereabouts::Behind,
    Whereabouts::Left,
];

const DANGERS: [WeatherDanger; 3] = [
    WeatherDanger::HeavyRain,
    WeatherDanger::Storm,
    WeatherDanger::Ice,
];

/// One piece of a sentence that has places to fill.
enum Part {
    Words(Clip),
    Distance,
    Action,
    Said,
}

impl Catalog {
    /// Every clip a complete pack holds for a language and a system of units, in the order a
    /// recording session walks through them.
    #[must_use]
    pub fn clips(&self, locale: Locale, units: Units) -> Vec<Clip> {
        let mut clips = Vec::new();
        for status in STATUSES {
            self.add(&mut clips, locale, status_key(status).to_owned());
        }
        for danger in DANGERS {
            self.add(&mut clips, locale, weather_key(danger, false).to_owned());
        }
        for action in ACTIONS {
            self.add(&mut clips, locale, action_key(action).to_owned());
        }
        for exit in 1..=ROUNDABOUT_EXITS {
            if let Ok(text) = self.action(locale, Action::Roundabout { exit }) {
                clips.push(Clip {
                    id: format!("action-roundabout-{exit}"),
                    text,
                });
            }
        }
        let leads = ["announce-ahead", "announce-then", "camera-ahead"];
        let weather = DANGERS.map(|danger| weather_key(danger, true));
        let places = WHEREABOUTS.map(place_key);
        for key in leads.into_iter().chain(places).chain(weather) {
            let words = self.parts(locale, key).into_iter().flatten();
            clips.extend(words.filter_map(|part| match part {
                Part::Words(clip) => Some(clip),
                Part::Distance | Part::Action | Part::Said => None,
            }));
        }
        for distance in recorded_distances(units) {
            let id = distance_id(distance);
            let text = self.distance(locale, distance);
            if let (Some(id), Ok(text)) = (id, text) {
                clips.push(Clip { id, text });
            }
        }
        clips
    }

    /// The clips that say a prompt, in order. No pack records names, so those of streets and
    /// exit signs are left out. None when the sentence cannot be built from clips: it needs a
    /// number no pack records. It is then said by the speech engine as a whole.
    #[must_use]
    pub fn clip_sequence(&self, prompt: &Prompt, locale: Locale) -> Option<Vec<String>> {
        let (key, distance, action, then) = match prompt {
            // A recorded voice leaves out the length and the price, which the screen shows.
            Prompt::Status(status) | Prompt::Stretch { status, .. } => {
                (status_key(*status), None, None, None)
            }
            Prompt::TollPrice(_) => (status_key(Status::Toll), None, None, None),
            Prompt::Camera { distance } => ("camera-ahead", Some(*distance), None, None),
            Prompt::Weather { danger, distance } => {
                let key = weather_key(*danger, distance.is_some());
                (key, *distance, None, None)
            }
            Prompt::Place {
                distance,
                whereabouts,
            } => (place_key(*whereabouts), Some(*distance), None, None),
            Prompt::Maneuver {
                action,
                distance,
                then,
                ..
            } => {
                let key = if distance.is_some() {
                    "announce-ahead"
                } else {
                    "announce-now"
                };
                (key, *distance, Some(*action), *then)
            }
            // No pack records the numbers of speed limits.
            Prompt::AverageZone { .. } => return None,
        };
        let said = self.sequence(locale, key, distance, action, &[])?;
        match then {
            Some(then) => self.sequence(locale, "announce-then", None, Some(then), &said),
            None => Some(said),
        }
    }

    /// The clips of one message with its places filled.
    fn sequence(
        &self,
        locale: Locale,
        key: &str,
        distance: Option<SpokenDistance>,
        action: Option<Action>,
        said: &[String],
    ) -> Option<Vec<String>> {
        let mut clips = Vec::new();
        for part in self.parts(locale, key)? {
            match part {
                Part::Words(clip) => clips.push(clip.id),
                Part::Distance => clips.push(distance.and_then(distance_id)?),
                Part::Action => clips.push(action.and_then(action_id)?),
                Part::Said => clips.extend_from_slice(said),
            }
        }
        Some(clips)
    }

    /// Adds a sentence that is one clip as a whole.
    fn add(&self, clips: &mut Vec<Clip>, locale: Locale, id: String) {
        let text = self
            .parts(locale, &id)
            .and_then(|parts| parts.into_iter().next());
        if let Some(Part::Words(clip)) = text {
            clips.push(Clip {
                id,
                text: capitalized(&clip.text),
            });
        }
    }

    /// A message cut into the words to record and the places to fill. A message with nothing
    /// to fill is one clip named as the message itself.
    fn parts(&self, locale: Locale, key: &str) -> Option<Vec<Part>> {
        let mut args = FluentArgs::new();
        args.set("distance", DISTANCE_MARK.to_string());
        args.set("action", ACTION_MARK.to_string());
        args.set("said", SAID_MARK.to_string());
        let text = self.text(locale, key, Some(&args))?;
        let marks = text.matches(MARKS).count();
        let mut parts = Vec::new();
        let mut passed = 0;
        for piece in text.split_inclusive(MARKS) {
            let mark = match piece.chars().last() {
                Some(DISTANCE_MARK) => Some(Part::Distance),
                Some(ACTION_MARK) => Some(Part::Action),
                Some(SAID_MARK) => Some(Part::Said),
                _ => None,
            };
            let words = piece.trim_end_matches(MARKS).trim_matches(is_pause);
            if !words.is_empty() {
                let id = match passed {
                    _ if marks == 0 => key.to_owned(),
                    0 => format!("{key}-before"),
                    passed if passed == marks => format!("{key}-after"),
                    _ => format!("{key}-between"),
                };
                parts.push(Part::Words(Clip {
                    id,
                    text: words.to_owned(),
                }));
            }
            if let Some(mark) = mark {
                parts.push(mark);
                passed += 1;
            }
        }
        Some(parts)
    }
}

/// Punctuation and space at the edge of a piece: a pause, which the recording gives by itself.
fn is_pause(c: char) -> bool {
    c.is_whitespace() || matches!(c, ',' | '.' | ';' | ':' | '，' | '。' | '、')
}

fn action_id(action: Action) -> Option<String> {
    match action {
        Action::Roundabout { exit } => (1..=ROUNDABOUT_EXITS)
            .contains(&exit)
            .then(|| format!("action-roundabout-{exit}")),
        other => Some(action_key(other).to_owned()),
    }
}

/// The meters or feet a distance is rounded to: by 10 under 100, by 50 up to 950.
fn small_distances() -> impl Iterator<Item = u32> {
    (10..100).step_by(10).chain((100..1_000).step_by(50))
}

fn recorded_distances(units: Units) -> Vec<SpokenDistance> {
    match units {
        Units::Metric => small_distances()
            .map(SpokenDistance::Meters)
            .chain(KILOMETER_TENTHS.map(SpokenDistance::KilometerTenths))
            .collect(),
        Units::Imperial => small_distances()
            .map(SpokenDistance::Feet)
            .chain(MILE_TENTHS.map(SpokenDistance::MileTenths))
            .collect(),
    }
}

/// The clip of a distance, or nothing when no pack records it.
fn distance_id(distance: SpokenDistance) -> Option<String> {
    let small = |unit: &str, n: u32| {
        small_distances()
            .any(|d| d == n)
            .then(|| format!("{unit}-{n}"))
    };
    let large = |unit: &str, tenths: u32, recorded: &[u32]| {
        recorded.contains(&tenths).then(|| match tenths % 10 {
            0 => format!("{unit}-{}", tenths / 10),
            rest => format!("{unit}-{}-{rest}", tenths / 10),
        })
    };
    match distance {
        SpokenDistance::Meters(n) => small("meters", n),
        SpokenDistance::Feet(n) => small("feet", n),
        SpokenDistance::KilometerTenths(n) => large("kilometers", n, &KILOMETER_TENTHS),
        SpokenDistance::MileTenths(n) => large("miles", n, &MILE_TENTHS),
    }
}

#[cfg(test)]
mod tests {
    use std::collections::BTreeSet;

    use super::*;

    fn catalog() -> Catalog {
        Catalog::new().unwrap()
    }

    fn ahead(action: Action, distance: SpokenDistance, street: Option<&str>) -> Prompt {
        Prompt::Maneuver {
            action,
            distance: Some(distance),
            street: street.map(str::to_owned),
            exit: None,
            then: None,
        }
    }

    fn sequence(prompt: &Prompt, locale: Locale) -> Vec<String> {
        catalog().clip_sequence(prompt, locale).unwrap()
    }

    #[test]
    fn a_turn_ahead_follows_the_word_order_of_each_language() {
        let turn = ahead(Action::Left, SpokenDistance::Meters(300), None);
        for locale in [Locale::En, Locale::PtBr, Locale::Es] {
            assert_eq!(
                sequence(&turn, locale),
                ["announce-ahead-before", "meters-300", "action-left"]
            );
        }
        assert_eq!(
            sequence(&turn, Locale::ZhCn),
            ["meters-300", "announce-ahead-between", "action-left"]
        );
    }

    #[test]
    fn words_after_the_distance_are_a_clip_of_their_own() {
        let camera = Prompt::Camera {
            distance: SpokenDistance::KilometerTenths(15),
        };
        assert_eq!(
            sequence(&camera, Locale::En),
            ["camera-ahead-before", "kilometers-1-5"]
        );
        assert_eq!(
            sequence(&camera, Locale::ZhCn),
            [
                "camera-ahead-before",
                "kilometers-1-5",
                "camera-ahead-after"
            ]
        );
        let place = Prompt::Place {
            distance: SpokenDistance::MileTenths(20),
            whereabouts: Whereabouts::Right,
        };
        assert_eq!(
            sequence(&place, Locale::PtBr),
            ["place-right-before", "miles-2", "place-right-after"]
        );
        let text = |id: &str| {
            let clips = catalog().clips(Locale::En, Units::Metric);
            clips.into_iter().find(|clip| clip.id == id).unwrap().text
        };
        assert_eq!(text("place-right-after"), "away, to your right");
        assert_eq!(text("status-off-route"), "You have left the route");
    }

    #[test]
    fn weather_is_played_from_clips_and_left_to_the_engine_past_the_recorded_distances() {
        let weather = |distance| Prompt::Weather {
            danger: WeatherDanger::Storm,
            distance,
        };
        let five = Some(SpokenDistance::KilometerTenths(50));
        assert_eq!(
            sequence(&weather(five), Locale::En),
            [
                "weather-storm-before",
                "kilometers-5",
                "weather-storm-after"
            ]
        );
        assert_eq!(sequence(&weather(None), Locale::En), ["weather-storm-now"]);
        let ten = weather(Some(SpokenDistance::KilometerTenths(100)));
        assert_eq!(catalog().clip_sequence(&ten, Locale::En), None);
    }

    #[test]
    fn a_street_name_does_not_keep_the_clips_from_being_played() {
        let named = ahead(
            Action::Left,
            SpokenDistance::Meters(300),
            Some("Main Street"),
        );
        let bare = ahead(Action::Left, SpokenDistance::Meters(300), None);
        for locale in Locale::ALL {
            assert_eq!(sequence(&named, locale), sequence(&bare, locale));
        }
    }

    #[test]
    fn what_has_no_clip_is_not_built() {
        let catalog = catalog();
        let cases = [
            ahead(Action::Left, SpokenDistance::KilometerTenths(23), None),
            ahead(Action::Left, SpokenDistance::Meters(315), None),
            ahead(
                Action::Roundabout { exit: 9 },
                SpokenDistance::Meters(300),
                None,
            ),
            Prompt::Camera {
                distance: SpokenDistance::MileTenths(120),
            },
        ];
        for prompt in cases {
            for locale in Locale::ALL {
                assert_eq!(catalog.clip_sequence(&prompt, locale), None, "{prompt:?}");
            }
        }
    }

    #[test]
    fn every_sequence_is_made_of_listed_clips() {
        let catalog = catalog();
        for locale in Locale::ALL {
            for units in [Units::Metric, Units::Imperial] {
                let clips = catalog.clips(locale, units);
                let ids: BTreeSet<_> = clips.iter().map(|clip| clip.id.as_str()).collect();
                assert_eq!(ids.len(), clips.len(), "an id twice in {}", locale.tag());
                assert!(ids.iter().all(|id| {
                    id.chars()
                        .all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')
                }));
                assert!(clips.iter().all(|clip| !clip.text.trim().is_empty()));

                let mut prompts: Vec<Prompt> = STATUSES.into_iter().map(Prompt::Status).collect();
                let actions = ACTIONS
                    .into_iter()
                    .chain((1..=ROUNDABOUT_EXITS).map(|exit| Action::Roundabout { exit }));
                for action in actions {
                    prompts.push(Prompt::Maneuver {
                        action,
                        distance: None,
                        street: None,
                        exit: None,
                        then: None,
                    });
                    prompts.push(ahead(action, recorded_distances(units)[0], None));
                }
                for distance in recorded_distances(units) {
                    prompts.push(Prompt::Camera { distance });
                    prompts.extend(WHEREABOUTS.map(|whereabouts| Prompt::Place {
                        distance,
                        whereabouts,
                    }));
                }
                for prompt in prompts {
                    let said = catalog.clip_sequence(&prompt, locale).unwrap();
                    assert!(said.iter().all(|id| ids.contains(id.as_str())), "{said:?}");
                }
            }
        }
    }

    #[test]
    fn the_size_of_a_pack_is_known_for_each_language() {
        let catalog = catalog();
        let size = |locale, units| catalog.clips(locale, units).len();
        assert_eq!(size(Locale::En, Units::Metric), 122);
        assert_eq!(size(Locale::PtBr, Units::Metric), 122);
        assert_eq!(size(Locale::Es, Units::Metric), 122);
        assert_eq!(size(Locale::ZhCn, Units::Metric), 119);
        assert_eq!(size(Locale::En, Units::Imperial), 127);
    }

    #[test]
    fn the_guide_for_pack_authors_lists_every_clip() {
        let guide = include_str!("../../../../docs/voice-packs.md");
        for locale in Locale::ALL {
            for units in [Units::Metric, Units::Imperial] {
                for clip in catalog().clips(locale, units) {
                    let row = format!("| `{}` | {} |", clip.id, clip.text);
                    assert!(guide.contains(&row), "not in docs/voice-packs.md: {row}");
                }
            }
        }
    }

    #[test]
    fn a_joined_sentence_is_played_from_its_clips() {
        let catalog = Catalog::new().unwrap();
        for locale in Locale::ALL {
            let prompt = Prompt::Maneuver {
                action: Action::Left,
                distance: None,
                street: None,
                exit: None,
                then: Some(Action::KeepRight),
            };
            let clips = catalog.clip_sequence(&prompt, locale).unwrap();
            assert_eq!(clips.len(), 3, "{clips:?}");
            let recorded: BTreeSet<String> = catalog
                .clips(locale, Units::Metric)
                .into_iter()
                .map(|clip| clip.id)
                .collect();
            assert!(
                clips.iter().all(|clip| recorded.contains(clip)),
                "{clips:?}"
            );
        }
    }
}
