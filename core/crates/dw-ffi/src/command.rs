//! What the driver says to the app, for the platform to do.

use dw_voice as voice;

use crate::Language;

/// A command with nothing to fill in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum SpokenAction {
    Pause,
    Resume,
    Stop,
    Mute,
    Unmute,
    Fuel,
    Parking,
    Charging,
    Food,
    Menu,
    AvoidedPlaces,
    Search,
    Yes,
    No,
}

/// A route the driver keeps, by the name they gave it.
#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Record)]
pub struct NamedRoute {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum VoiceCommand {
    UseRoute {
        route: NamedRoute,
    },
    /// The street, spelt as it was heard.
    AvoidStreet {
        name: String,
    },
    Plain {
        action: SpokenAction,
    },
}

/// Why a command is not done.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum CommandRefusal {
    NotUnderstood,
    NoSuchRoute,
    OnlyOnTrip,
    OnlyOffTrip,
    NeedsRoute,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum CommandAnswer {
    Do {
        command: VoiceCommand,
    },
    /// It changes the trip, and waits for a yes.
    Ask {
        command: VoiceCommand,
    },
    /// More than one route goes by the name.
    Which {
        routes: Vec<NamedRoute>,
    },
    Refuse {
        why: CommandRefusal,
    },
    /// The driver said no to what was asked.
    Drop,
}

/// What is done about the `text` heard, in the language of the app. `asked` is the command that
/// waits for a yes, when one does.
#[uniffi::export]
#[must_use]
pub fn heard_command(
    text: &str,
    language: Language,
    routes: Vec<NamedRoute>,
    asked: Option<VoiceCommand>,
    driving: bool,
    has_route: bool,
) -> CommandAnswer {
    let routes: Vec<_> = routes.into_iter().map(Into::into).collect();
    let now = voice::Moment { driving, has_route };
    let asked = asked.map(Into::into);
    voice::heard_command(text, language.into(), &routes, asked.as_ref(), now).into()
}

/// What is done after a yes to `asked`. The trip may have ended while it was asked.
#[uniffi::export]
#[must_use]
pub fn agreed_command(asked: VoiceCommand, driving: bool, has_route: bool) -> CommandAnswer {
    voice::agreed_command(&asked.into(), voice::Moment { driving, has_route }).into()
}

impl From<NamedRoute> for voice::NamedRoute {
    fn from(NamedRoute { id, name }: NamedRoute) -> Self {
        Self { id, name }
    }
}

impl From<voice::NamedRoute> for NamedRoute {
    fn from(voice::NamedRoute { id, name }: voice::NamedRoute) -> Self {
        Self { id, name }
    }
}

impl From<VoiceCommand> for voice::VoiceCommand {
    fn from(command: VoiceCommand) -> Self {
        match command {
            VoiceCommand::UseRoute { route } => Self::UseRoute(route.into()),
            VoiceCommand::AvoidStreet { name } => Self::AvoidStreet(name),
            VoiceCommand::Plain { action } => Self::Plain(action.into()),
        }
    }
}

impl From<voice::VoiceCommand> for VoiceCommand {
    fn from(command: voice::VoiceCommand) -> Self {
        match command {
            voice::VoiceCommand::UseRoute(route) => Self::UseRoute {
                route: route.into(),
            },
            voice::VoiceCommand::AvoidStreet(name) => Self::AvoidStreet { name },
            voice::VoiceCommand::Plain(action) => Self::Plain {
                action: action.into(),
            },
        }
    }
}

impl From<voice::CommandAnswer> for CommandAnswer {
    fn from(answer: voice::CommandAnswer) -> Self {
        match answer {
            voice::CommandAnswer::Do(command) => Self::Do {
                command: command.into(),
            },
            voice::CommandAnswer::Ask(command) => Self::Ask {
                command: command.into(),
            },
            voice::CommandAnswer::Which(routes) => Self::Which {
                routes: routes.into_iter().map(Into::into).collect(),
            },
            voice::CommandAnswer::Refuse(why) => Self::Refuse { why: why.into() },
            voice::CommandAnswer::Drop => Self::Drop,
        }
    }
}

/// The same names on both sides of the boundary.
macro_rules! same {
    ($name:ident: $($variant:ident),+ $(,)?) => {
        impl From<voice::$name> for $name {
            fn from(from: voice::$name) -> Self {
                match from { $(voice::$name::$variant => Self::$variant),+ }
            }
        }
    };
}

same!(SpokenAction: Pause, Resume, Stop, Mute, Unmute, Fuel, Parking, Charging, Food, Menu,
    AvoidedPlaces, Search, Yes, No);
same!(CommandRefusal: NotUnderstood, NoSuchRoute, OnlyOnTrip, OnlyOffTrip, NeedsRoute);

impl From<SpokenAction> for voice::SpokenAction {
    fn from(action: SpokenAction) -> Self {
        match action {
            SpokenAction::Pause => Self::Pause,
            SpokenAction::Resume => Self::Resume,
            SpokenAction::Stop => Self::Stop,
            SpokenAction::Mute => Self::Mute,
            SpokenAction::Unmute => Self::Unmute,
            SpokenAction::Fuel => Self::Fuel,
            SpokenAction::Parking => Self::Parking,
            SpokenAction::Charging => Self::Charging,
            SpokenAction::Food => Self::Food,
            SpokenAction::Menu => Self::Menu,
            SpokenAction::AvoidedPlaces => Self::AvoidedPlaces,
            SpokenAction::Search => Self::Search,
            SpokenAction::Yes => Self::Yes,
            SpokenAction::No => Self::No,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_route_asked_for_is_done_after_a_yes() {
        let home = NamedRoute {
            id: "1".to_owned(),
            name: "Home".to_owned(),
        };
        let command = VoiceCommand::UseRoute {
            route: home.clone(),
        };
        let heard = |text: &str, asked| {
            heard_command(
                text,
                Language::English,
                vec![home.clone()],
                asked,
                true,
                true,
            )
        };
        assert_eq!(
            heard("use route home", None),
            CommandAnswer::Ask {
                command: command.clone()
            }
        );
        let done = CommandAnswer::Do {
            command: command.clone(),
        };
        assert_eq!(heard("yes", Some(command.clone())), done);
        assert_eq!(agreed_command(command, true, true), done);
    }
}
