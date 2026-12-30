use dw_geo::Meters;
use dw_route::{ExitSign, Maneuver, ManeuverKind, Modifier};

use crate::{SpokenDistance, SpokenPrice, Units};

/// The length of a shorter stretch is not said: the driver is through it in seconds.
const SHORT_STRETCH_M: f64 = 200.0;

/// How much the app talks.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Default)]
pub enum Verbosity {
    #[default]
    Full,
    /// No early notices and no street names.
    Less,
    /// No navigation prompts at all; alerts are still spoken.
    AlertsOnly,
    Mute,
}

/// When a maneuver is being announced.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Cue {
    /// An early notice, with the distance left.
    Far(Meters),
    /// Time to get ready, with the distance left.
    Prepare(Meters),
    Now,
}

/// What the driver is told to do. One per sentence in the language files.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Action {
    Continue,
    UTurn,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    KeepLeft,
    KeepMiddle,
    KeepRight,
    Merge,
    TakeRamp,
    TakeExit,
    EnterRoundabout,
    Roundabout { exit: u8 },
    Arrive,
}

/// Things said about the trip that are not a maneuver.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Status {
    Arrived,
    /// A stop on the way is reached. The drive goes on.
    StopReached,
    OffRoute,
    /// The driver left the route and a way back is found: its turns follow.
    GuidingBack,
    /// The driver left the route and another one is being made from here.
    Recalculating,
    BackOnRoute,
    WrongWay,
    /// A trip to a place no road is known to reach: there will be no turns to announce.
    NoRoadKnown,
    /// On such a trip, the driver is getting farther from the place.
    MovingAway,
    /// The driver has been at the wheel a long time without a stop.
    TakeBreak,
    /// A stretch where speed is checked lies ahead. Said where the law lets no more be said.
    DangerZone,
    /// A red light camera is coming up.
    RedLight,
    /// An average speed zone starts, with no limit to name.
    AverageZone,
    /// The average speed zone is behind.
    AverageZoneEnd,
    /// A speed bump is coming up.
    SpeedBump,
    /// A hole the driver marked is coming up.
    HoleAhead,
    /// A level crossing of a railway or a tram line is coming up.
    LevelCrossing,
    /// A stretch of dirt or gravel is coming up.
    Unpaved,
    /// A stretch of cobbles or setts is coming up.
    RoughPaving,
    /// The road ahead is closed to cars at this hour.
    ClosedRoad,
    /// A stretch that floods is coming up, and it rains hard there.
    FloodProne,
    /// A speed camera stands near the route, not on it: it may be of another road.
    CameraNear,
    /// The route is about to enter a low emission zone.
    LowEmissionZone,
    /// The route is about to enter a school zone.
    SchoolZone,
    /// A toll is coming up.
    Toll,
    /// The low sun is ahead of the driver.
    SunGlare,
    /// Stretches with a problem that the driver drives anyway, told before each one.
    KeptNoRoad,
    KeptWrongWay,
    KeptNotForCars,
    KeptBannedTurn,
    KeptLowBridge,
    KeptNarrowRoad,
    KeptWeakRoad,
    KeptRefused,
    /// The battery of an electric car will not take the driver to the end of the route.
    ChargeShort,
}

/// Where a place is from the moving vehicle. One sentence each in the language files.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Whereabouts {
    Ahead,
    Right,
    Behind,
    Left,
}

/// Weather ahead that is told while driving, the least dangerous first.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum WeatherDanger {
    HeavyRain,
    Storm,
    /// Rain that freezes on the road.
    Ice,
}

/// How urgent a prompt is, for the queue that plays them.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Priority {
    Low,
    Normal,
    High,
}

/// Something to say, with no words in it yet.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub enum Prompt {
    Maneuver {
        action: Action,
        /// Absent when the maneuver is now.
        distance: Option<SpokenDistance>,
        street: Option<String>,
        /// The sign of the motorway exit taken.
        exit: Option<ExitSign>,
        /// What follows so soon that it is said in the same sentence.
        then: Option<Action>,
    },
    Status(Status),
    /// How far the place of a trip straight to it is, and on which side.
    Place {
        distance: SpokenDistance,
        whereabouts: Whereabouts,
    },
    /// A speed camera this far ahead on the route.
    Camera {
        distance: SpokenDistance,
    },
    /// An average speed zone starts. The limit is in the unit the driver reads.
    AverageZone {
        limit: u16,
    },
    /// What a status says of a stretch ahead, and how long the stretch is.
    Stretch {
        status: Status,
        length: SpokenDistance,
    },
    /// A toll is coming up, and what it costs.
    TollPrice(SpokenPrice),
    /// Dangerous weather this far ahead. Absent when the driver is in it already.
    Weather {
        danger: WeatherDanger,
        distance: Option<SpokenDistance>,
    },
}

impl Prompt {
    /// Says `next` in the same sentence. The street is then left out: the driver has two
    /// things to do, and its name would stand between them.
    #[must_use]
    pub fn followed_by(self, next: &Maneuver) -> Self {
        match (self, action_for(next)) {
            (
                Self::Maneuver {
                    action, distance, ..
                },
                Some(then),
            ) if then != Action::Arrive => Self::Maneuver {
                action,
                distance,
                street: None,
                exit: None,
                then: Some(then),
            },
            (prompt, _) => prompt,
        }
    }

    /// Whether the sentence is wrong once the driver reads other units: it names a distance
    /// or a speed.
    #[must_use]
    pub fn names_units(&self) -> bool {
        match self {
            Self::Maneuver { distance, .. } | Self::Weather { distance, .. } => distance.is_some(),
            Self::Place { .. }
            | Self::Camera { .. }
            | Self::AverageZone { .. }
            | Self::Stretch { .. } => true,
            Self::Status(_) | Self::TollPrice(_) => false,
        }
    }

    #[must_use]
    pub fn priority(&self) -> Priority {
        match self {
            Self::Maneuver { distance: None, .. }
            | Self::Status(
                Status::OffRoute
                | Status::GuidingBack
                | Status::Recalculating
                | Status::WrongWay
                | Status::MovingAway,
            ) => Priority::High,
            // As the one with no length: what floods is a danger, not a nuisance.
            Self::Stretch {
                status: status @ Status::FloodProne,
                ..
            } => Self::Status(*status).priority(),
            // They wait their turn and never take the place of an instruction that is waiting.
            Self::Stretch { .. }
            | Self::Weather { .. }
            | Self::Status(
                Status::SpeedBump
                | Status::HoleAhead
                | Status::Unpaved
                | Status::RoughPaving
                | Status::SunGlare,
            ) => Priority::Low,
            Self::Maneuver { .. }
            | Self::Place { .. }
            | Self::Camera { .. }
            | Self::AverageZone { .. }
            | Self::TollPrice(_)
            | Self::Status(
                Status::Arrived
                | Status::StopReached
                | Status::ChargeShort
                | Status::BackOnRoute
                | Status::NoRoadKnown
                | Status::TakeBreak
                | Status::DangerZone
                | Status::RedLight
                | Status::AverageZone
                | Status::AverageZoneEnd
                | Status::LevelCrossing
                | Status::ClosedRoad
                | Status::FloodProne
                | Status::CameraNear
                | Status::LowEmissionZone
                | Status::SchoolZone
                | Status::Toll
                | Status::KeptNoRoad
                | Status::KeptWrongWay
                | Status::KeptNotForCars
                | Status::KeptBannedTurn
                | Status::KeptLowBridge
                | Status::KeptNarrowRoad
                | Status::KeptWeakRoad
                | Status::KeptRefused,
            ) => Priority::Normal,
        }
    }
}

/// The prompt for a maneuver, or nothing when it should not be spoken.
#[must_use]
pub fn maneuver_prompt(
    maneuver: &Maneuver,
    cue: Cue,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    let with_names = match verbosity {
        Verbosity::Full => true,
        Verbosity::Less => false,
        Verbosity::AlertsOnly | Verbosity::Mute => return None,
    };
    let distance = match cue {
        Cue::Far(_) if !with_names => return None,
        Cue::Far(left) | Cue::Prepare(left) => Some(SpokenDistance::round(left, units)),
        Cue::Now => None,
    };
    let action = action_for(maneuver)?;
    if action == Action::Arrive && distance.is_none() {
        // Arrival itself is a status, said when it happens.
        return None;
    }
    let onto = maneuver
        .street
        .as_ref()
        .filter(|_| with_names && action != Action::Arrive);
    let street = onto.and_then(|onto| onto.name.clone().or_else(|| onto.reference.clone()));
    let exit = onto.and_then(|onto| onto.exit.clone());
    Some(Prompt::Maneuver {
        action,
        distance,
        street,
        exit,
        then: None,
    })
}

/// The prompt for a status, or nothing when navigation prompts are off.
#[must_use]
pub fn status_prompt(status: Status, verbosity: Verbosity) -> Option<Prompt> {
    match verbosity {
        Verbosity::Full | Verbosity::Less => Some(Prompt::Status(status)),
        Verbosity::AlertsOnly | Verbosity::Mute => None,
    }
}

/// The prompt that says where the place of a trip is, or nothing when navigation prompts
/// are off.
#[must_use]
pub fn place_prompt(
    distance: Meters,
    whereabouts: Whereabouts,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    match verbosity {
        Verbosity::Full | Verbosity::Less => Some(Prompt::Place {
            distance: SpokenDistance::round(distance, units),
            whereabouts,
        }),
        Verbosity::AlertsOnly | Verbosity::Mute => None,
    }
}

/// The prompt for a speed camera ahead, or for a stretch where speed is checked when no
/// distance may be given. These are alerts: only a muted voice keeps them back.
#[must_use]
pub fn camera_prompt(
    distance: Option<Meters>,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    match verbosity {
        Verbosity::Mute => None,
        Verbosity::Full | Verbosity::Less | Verbosity::AlertsOnly => Some(distance.map_or(
            Prompt::Status(Status::DangerZone),
            |distance| Prompt::Camera {
                distance: SpokenDistance::round(distance, units),
            },
        )),
    }
}

/// A status that is an alert about the road: only a muted voice keeps it back.
#[must_use]
pub fn alert_prompt(status: Status, verbosity: Verbosity) -> Option<Prompt> {
    (verbosity != Verbosity::Mute).then_some(Prompt::Status(status))
}

/// The prompt for a stretch ahead with something about its road, and its length when it is one
/// worth telling: it lets the driver choose between going on and turning off.
#[must_use]
pub fn stretch_prompt(
    status: Status,
    length: Meters,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    let prompt = if length.get() >= SHORT_STRETCH_M {
        Prompt::Stretch {
            status,
            length: SpokenDistance::round(length, units),
        }
    } else {
        Prompt::Status(status)
    };
    (verbosity != Verbosity::Mute).then_some(prompt)
}

/// The prompt for a toll ahead, with its price when it is to be said and can be.
#[must_use]
pub fn toll_prompt(price: Option<SpokenPrice>, verbosity: Verbosity) -> Option<Prompt> {
    let prompt = price.map_or(Prompt::Status(Status::Toll), Prompt::TollPrice);
    (verbosity != Verbosity::Mute).then_some(prompt)
}

/// The prompt for dangerous weather, `ahead` of the driver or around them: an alert too. From
/// a kilometer or a mile on it names whole ones, as a forecast knows no better.
#[must_use]
pub fn weather_prompt(
    danger: WeatherDanger,
    ahead: Option<Meters>,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    let unit = match units {
        Units::Metric => 1_000.0,
        Units::Imperial => 1_609.344,
    };
    let distance = ahead.map(|ahead| {
        let meters = ahead.get();
        let meters = if meters >= unit {
            (meters / unit).round() * unit
        } else {
            meters
        };
        SpokenDistance::round(Meters::new(meters), units)
    });
    (verbosity != Verbosity::Mute).then_some(Prompt::Weather { danger, distance })
}

/// The prompt at the start of an average speed zone, an alert too. The limit is said in the
/// unit the driver reads, with no unit word, as road signs write it.
#[must_use]
pub fn zone_prompt(limit_kph: Option<u16>, verbosity: Verbosity, units: Units) -> Option<Prompt> {
    let limit = limit_kph.map(|kph| match units {
        Units::Metric => kph,
        // 5 mph is 8 km/h: the limit on the sign comes back after the rounding.
        Units::Imperial => u16::try_from((u32::from(kph) * 1_000 + 804) / 1_609).unwrap_or(kph),
    });
    let prompt = limit.map_or(Prompt::Status(Status::AverageZone), |limit| {
        Prompt::AverageZone { limit }
    });
    (verbosity != Verbosity::Mute).then_some(prompt)
}

fn action_for(maneuver: &Maneuver) -> Option<Action> {
    let action = match maneuver.kind {
        // A stop is only said once it is reached.
        ManeuverKind::Depart | ManeuverKind::Stop => return None,
        ManeuverKind::Continue => Action::Continue,
        ManeuverKind::Turn => match maneuver.modifier {
            Some(Modifier::UTurn) => Action::UTurn,
            Some(Modifier::SharpLeft) => Action::SharpLeft,
            Some(Modifier::Left) => Action::Left,
            Some(Modifier::SlightLeft) => Action::SlightLeft,
            Some(Modifier::SlightRight) => Action::SlightRight,
            Some(Modifier::Right) => Action::Right,
            Some(Modifier::SharpRight) => Action::SharpRight,
            Some(Modifier::Straight) | None => Action::Continue,
        },
        ManeuverKind::Fork => match maneuver.modifier {
            Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => Action::KeepLeft,
            Some(Modifier::SharpRight | Modifier::Right | Modifier::SlightRight) => {
                Action::KeepRight
            }
            // Straight on at a fork is between two other roads.
            Some(Modifier::Straight) => Action::KeepMiddle,
            Some(Modifier::UTurn) | None => Action::Continue,
        },
        ManeuverKind::Merge => Action::Merge,
        ManeuverKind::OnRamp => Action::TakeRamp,
        ManeuverKind::OffRamp => Action::TakeExit,
        ManeuverKind::Roundabout { exit: 0 } => Action::EnterRoundabout,
        ManeuverKind::Roundabout { exit } => Action::Roundabout { exit },
        ManeuverKind::Arrive => Action::Arrive,
    };
    Some(action)
}

#[cfg(test)]
mod tests {
    use dw_route::StreetName;

    use super::*;

    fn maneuver(kind: ManeuverKind, modifier: Option<Modifier>, street: Option<&str>) -> Maneuver {
        let street = street.map(|name| StreetName {
            name: Some(name.to_owned()),
            reference: None,
            exit: None,
        });
        Maneuver {
            at: Meters::new(500.0),
            kind,
            modifier,
            street,
        }
    }

    #[test]
    fn a_turn_ahead_carries_a_rounded_distance_and_the_street() {
        let turn = maneuver(
            ManeuverKind::Turn,
            Some(Modifier::Left),
            Some("Main Street"),
        );
        let prompt = maneuver_prompt(
            &turn,
            Cue::Prepare(Meters::new(289.0)),
            Verbosity::Full,
            Units::Metric,
        );
        assert_eq!(
            prompt,
            Some(Prompt::Maneuver {
                action: Action::Left,
                distance: Some(SpokenDistance::Meters(300)),
                street: Some("Main Street".to_owned()),
                exit: None,
                then: None,
            })
        );
        assert_eq!(prompt.map(|p| p.priority()), Some(Priority::Normal));
    }

    #[test]
    fn less_talk_drops_early_notices_and_street_names() {
        let turn = maneuver(
            ManeuverKind::Turn,
            Some(Modifier::Right),
            Some("Main Street"),
        );
        assert_eq!(
            maneuver_prompt(
                &turn,
                Cue::Far(Meters::new(1_000.0)),
                Verbosity::Less,
                Units::Metric
            ),
            None
        );
        let now = maneuver_prompt(&turn, Cue::Now, Verbosity::Less, Units::Metric);
        assert_eq!(
            now,
            Some(Prompt::Maneuver {
                action: Action::Right,
                distance: None,
                street: None,
                exit: None,
                then: None,
            })
        );
        assert_eq!(now.map(|p| p.priority()), Some(Priority::High));
    }

    #[test]
    fn quiet_modes_say_nothing_about_navigation() {
        let turn = maneuver(ManeuverKind::Turn, Some(Modifier::Left), None);
        for verbosity in [Verbosity::AlertsOnly, Verbosity::Mute] {
            assert_eq!(
                maneuver_prompt(&turn, Cue::Now, verbosity, Units::Metric),
                None
            );
            assert_eq!(status_prompt(Status::OffRoute, verbosity), None);
        }
        assert_eq!(
            status_prompt(Status::Arrived, Verbosity::Less),
            Some(Prompt::Status(Status::Arrived))
        );
    }

    #[test]
    fn departures_and_the_moment_of_arrival_are_not_maneuver_prompts() {
        let depart = maneuver(ManeuverKind::Depart, None, None);
        assert_eq!(
            maneuver_prompt(&depart, Cue::Now, Verbosity::Full, Units::Metric),
            None
        );
        let arrive = maneuver(ManeuverKind::Arrive, None, Some("Main Street"));
        assert_eq!(
            maneuver_prompt(&arrive, Cue::Now, Verbosity::Full, Units::Metric),
            None
        );
        assert_eq!(
            maneuver_prompt(
                &arrive,
                Cue::Prepare(Meters::new(300.0)),
                Verbosity::Full,
                Units::Metric
            ),
            Some(Prompt::Maneuver {
                action: Action::Arrive,
                distance: Some(SpokenDistance::Meters(300)),
                street: None,
                exit: None,
                then: None,
            })
        );
    }

    #[test]
    fn forks_and_roundabouts_map_to_their_own_actions() {
        let fork = maneuver(ManeuverKind::Fork, Some(Modifier::SlightRight), None);
        let roundabout = maneuver(ManeuverKind::Roundabout { exit: 2 }, None, None);
        let unknown = maneuver(ManeuverKind::Roundabout { exit: 0 }, None, None);
        let action =
            |m: &Maneuver| match maneuver_prompt(m, Cue::Now, Verbosity::Full, Units::Metric) {
                Some(Prompt::Maneuver { action, .. }) => Some(action),
                _ => None,
            };
        let middle = maneuver(ManeuverKind::Fork, Some(Modifier::Straight), None);
        assert_eq!(action(&middle), Some(Action::KeepMiddle));
        assert_eq!(action(&fork), Some(Action::KeepRight));
        assert_eq!(action(&roundabout), Some(Action::Roundabout { exit: 2 }));
        assert_eq!(action(&unknown), Some(Action::EnterRoundabout));
    }

    #[test]
    fn a_long_place_that_floods_is_as_urgent_as_a_short_one() {
        let stretch = |status| Prompt::Stretch {
            status,
            length: SpokenDistance::Meters(300),
        };
        assert_eq!(stretch(Status::FloodProne).priority(), Priority::Normal);
        assert_eq!(stretch(Status::Unpaved).priority(), Priority::Low);
    }
}
