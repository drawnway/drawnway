//! What the driver says to the app. The words are matched with a fixed list of phrases, and what
//! changes a trip waits for a yes.

use std::cmp::Reverse;
use std::ops::Range;

use dw_route::search_key;

use crate::Locale;
use crate::command_phrases::{Grammar, grammar};

/// More routes than this are not read at a glance.
const MAX_WHICH: usize = 4;
/// No command is this long. What is heard comes from a speech engine, which bounds nothing.
const MAX_HEARD: usize = 300;
/// Shorter than this, a word with a letter changed is most often another word.
const ONE_SLIP_LETTERS: usize = 4;
const TWO_SLIPS_LETTERS: usize = 8;

/// A command with nothing to fill in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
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

impl SpokenAction {
    /// Whether it is a thing to find or a screen to open, which more words can be said before.
    const fn can_be_found(self) -> bool {
        match self {
            Self::Fuel
            | Self::Parking
            | Self::Charging
            | Self::Food
            | Self::Menu
            | Self::AvoidedPlaces
            | Self::Search => true,
            Self::Pause
            | Self::Resume
            | Self::Stop
            | Self::Mute
            | Self::Unmute
            | Self::Yes
            | Self::No => false,
        }
    }
}

/// A route the driver keeps, by the name they gave it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NamedRoute {
    pub id: String,
    pub name: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum VoiceCommand {
    UseRoute(NamedRoute),
    /// The street, spelt as it was heard.
    AvoidStreet(String),
    Plain(SpokenAction),
}

/// Why a command is not done.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CommandRefusal {
    NotUnderstood,
    NoSuchRoute,
    OnlyOnTrip,
    OnlyOffTrip,
    NeedsRoute,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CommandAnswer {
    Do(VoiceCommand),
    /// It changes the trip, and waits for a yes.
    Ask(VoiceCommand),
    /// More than one route goes by the name.
    Which(Vec<NamedRoute>),
    Refuse(CommandRefusal),
    /// The driver said no to what was asked.
    Drop,
}

/// What the app is doing while the command is said.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Moment {
    pub driving: bool,
    pub has_route: bool,
}

/// What is done about the `text` heard. `asked` is the command that waits for a yes, when one does.
#[must_use]
pub fn heard_command(
    text: &str,
    locale: Locale,
    routes: &[NamedRoute],
    asked: Option<&VoiceCommand>,
    now: Moment,
) -> CommandAnswer {
    match (understood(text, grammar(locale), routes), asked) {
        (Some(Heard::Command(VoiceCommand::Plain(SpokenAction::Yes))), Some(asked)) => {
            agreed_command(asked, now)
        }
        (Some(Heard::Command(VoiceCommand::Plain(SpokenAction::No))), Some(_)) => {
            CommandAnswer::Drop
        }
        (Some(Heard::Command(command)), _) => answer_to(command, now),
        (Some(Heard::Routes(mut routes)), _) => match routes.len() {
            0 => CommandAnswer::Refuse(CommandRefusal::NoSuchRoute),
            1 => CommandAnswer::Ask(VoiceCommand::UseRoute(routes.remove(0))),
            _ => {
                routes.truncate(MAX_WHICH);
                CommandAnswer::Which(routes)
            }
        },
        (None, _) => CommandAnswer::Refuse(CommandRefusal::NotUnderstood),
    }
}

/// What is done after a yes to `asked`. The trip may have ended while it was asked.
#[must_use]
pub fn agreed_command(asked: &VoiceCommand, now: Moment) -> CommandAnswer {
    match answer_to(asked.clone(), now) {
        CommandAnswer::Ask(command) => CommandAnswer::Do(command),
        other => other,
    }
}

fn answer_to(command: VoiceCommand, now: Moment) -> CommandAnswer {
    use SpokenAction as Say;

    let refused = match &command {
        VoiceCommand::UseRoute(_) => return CommandAnswer::Ask(command),
        // The street is found and added by hand, which needs eyes on the screen.
        VoiceCommand::AvoidStreet(_) | VoiceCommand::Plain(Say::AvoidedPlaces | Say::Search) => {
            now.driving.then_some(CommandRefusal::OnlyOffTrip)
        }
        VoiceCommand::Plain(Say::Stop) if now.driving => return CommandAnswer::Ask(command),
        VoiceCommand::Plain(Say::Pause | Say::Resume | Say::Stop) => {
            (!now.driving).then_some(CommandRefusal::OnlyOnTrip)
        }
        VoiceCommand::Plain(Say::Mute | Say::Unmute | Say::Menu) => None,
        VoiceCommand::Plain(Say::Yes | Say::No) => Some(CommandRefusal::NotUnderstood),
        VoiceCommand::Plain(Say::Fuel | Say::Parking | Say::Charging | Say::Food) => {
            (!now.has_route).then_some(CommandRefusal::NeedsRoute)
        }
    };
    refused.map_or_else(|| CommandAnswer::Do(command), CommandAnswer::Refuse)
}

enum Heard {
    Command(VoiceCommand),
    /// The routes that go by the name said. Empty when none does.
    Routes(Vec<NamedRoute>),
}

/// A word heard, as it is compared, and where it is in the text. A Chinese character is a word.
#[derive(Clone)]
struct Word {
    key: String,
    at: Range<usize>,
}

fn understood(text: &str, grammar: &Grammar, routes: &[NamedRoute]) -> Option<Heard> {
    if text.chars().count() > MAX_HEARD {
        return None;
    }
    let all = words(text);
    let courtesy: Vec<_> = grammar.courtesy.iter().map(|it| keys(it)).collect();
    let said = without(&all, &courtesy);
    let action = action(said, grammar).or_else(|| {
        longest_first(grammar.find.phrases())
            .iter()
            .filter_map(|opening| action(after(said, opening)?, grammar))
            .find(|action| action.can_be_found())
    });
    if let Some(action) = action {
        return Some(Heard::Command(VoiceCommand::Plain(action)));
    }
    let named = |openings: Vec<Vec<String>>| {
        let rest = openings.iter().find_map(|opening| after(said, opening))?;
        text.get(rest.first()?.at.start..rest.last()?.at.end)
    };
    if let Some(street) = named(longest_first(grammar.avoid.phrases())) {
        return Some(Heard::Command(VoiceCommand::AvoidStreet(street.to_owned())));
    }
    named(longest_first(grammar.use_route.phrases()))
        .map(|name| Heard::Routes(called(name, routes)))
}

fn action(said: &[Word], grammar: &Grammar) -> Option<SpokenAction> {
    let says = |phrase: &str| keys(phrase).iter().eq(said.iter().map(|it| &it.key));
    grammar
        .actions
        .iter()
        .find(|(_, phrases)| phrases.iter().any(|phrase| says(phrase)))
        .map(|&(action, _)| action)
}

/// "avoid the street" is not "avoid" and a street called "the street".
fn longest_first(phrases: impl Iterator<Item = String>) -> Vec<Vec<String>> {
    let mut openings: Vec<_> = phrases.map(|it| keys(&it)).collect();
    openings.sort_by_key(|it| Reverse(it.len()));
    openings
}

/// What follows `opening`, or none when it is not how this begins or nothing follows.
fn after<'a>(said: &'a [Word], opening: &[String]) -> Option<&'a [Word]> {
    let (begins, rest) = said.split_at_checked(opening.len())?;
    (!rest.is_empty() && begins.iter().map(|it| &it.key).eq(opening)).then_some(rest)
}

/// More than one can be said: the name of the app, then a please.
fn without<'a>(mut said: &'a [Word], courtesy: &[Vec<String>]) -> &'a [Word] {
    loop {
        let before = said.len();
        for polite in courtesy {
            if let Some(rest) = after(said, polite) {
                said = rest;
            } else if let Some(at) = said.len().checked_sub(polite.len()).filter(|&at| at > 0)
                && let Some((rest, end)) = said.split_at_checked(at)
                && end.iter().map(|it| &it.key).eq(polite)
            {
                said = rest;
            }
        }
        if said.len() == before {
            return said;
        }
    }
}

fn keys(phrase: &str) -> Vec<String> {
    words(phrase).into_iter().map(|it| it.key).collect()
}

fn words(text: &str) -> Vec<Word> {
    let mut words: Vec<Word> = Vec::new();
    let mut open = false;
    for (start, letter) in text.char_indices() {
        let end = start + letter.len_utf8();
        let alone = is_ideographic(letter);
        // The accents of a letter written as two signs are part of it.
        let part = alone || letter.is_alphanumeric() || is_mark(letter);
        match words.last_mut() {
            Some(word) if part && open && !alone => word.at.end = end,
            _ if part => words.push(Word {
                key: String::new(),
                at: start..end,
            }),
            _ => {}
        }
        open = part && !alone;
    }
    for word in &mut words {
        word.key = text
            .get(word.at.clone())
            .map(search_key)
            .unwrap_or_default();
    }
    words
}

const fn is_mark(letter: char) -> bool {
    matches!(letter, '\u{300}'..='\u{36f}')
}

const fn is_ideographic(letter: char) -> bool {
    matches!(
        letter,
        '\u{3005}'..='\u{3007}'
            | '\u{3400}'..='\u{4dbf}'
            | '\u{4e00}'..='\u{9fff}'
            | '\u{f900}'..='\u{faff}'
            | '\u{20000}'..='\u{323af}'
    )
}

/// The routes by the `name` said: the ones named just so, or else the ones that hold it, or else
/// the ones close to it.
fn called(name: &str, routes: &[NamedRoute]) -> Vec<NamedRoute> {
    let wanted = keys(name);
    if wanted.is_empty() {
        return Vec::new();
    }
    let named: Vec<_> = routes.iter().map(|it| (it, keys(&it.name))).collect();
    let whole = wanted.join(" ");
    let by = |fits: &dyn Fn(&[String]) -> bool| -> Vec<NamedRoute> {
        let fitting = named.iter().filter(|(_, key)| fits(key));
        fitting.map(|(route, _)| (*route).clone()).collect()
    };
    let just_so = by(&|key| key == wanted);
    if !just_so.is_empty() {
        return just_so;
    }
    let holding = by(&|key| key.join(" ").contains(&whole));
    if !holding.is_empty() {
        return holding;
    }
    by(&|key| is_close(&wanted, key))
}

/// Whether each word of `wanted` is, but for a slip or two, how a word of `name` begins. A letter
/// left out, added, changed or swapped with the next is one slip.
fn is_close(wanted: &[String], name: &[String]) -> bool {
    wanted.iter().all(|typed| {
        let allowed = match typed.chars().count() {
            TWO_SLIPS_LETTERS.. => 2,
            ONE_SLIP_LETTERS.. => 1,
            _ => 0,
        };
        name.iter().any(|word| slips(typed, word) <= allowed)
    })
}

/// The fewest slips between `typed` and any beginning of `word`.
fn slips(typed: &str, word: &str) -> usize {
    let word: Vec<char> = word.chars().collect();
    let mut two_before: Vec<usize> = Vec::new();
    let mut before: Vec<usize> = (0..=word.len()).collect();
    let mut last = None;
    for (at, letter) in typed.chars().enumerate() {
        let mut row = Vec::with_capacity(before.len());
        row.push(at + 1);
        for (to, &other) in word.iter().enumerate() {
            // Both rows have one more than the word has letters.
            let cost = |row: &[usize], at: usize| row.get(at).copied().unwrap_or(usize::MAX / 2);
            let mut fewest = (cost(&before, to) + usize::from(letter != other))
                .min(cost(&before, to + 1) + 1)
                .min(cost(&row, to) + 1);
            let swapped = to > 0 && last == Some(other) && word.get(to - 1) == Some(&letter);
            if swapped {
                fewest = fewest.min(cost(&two_before, to - 1) + 1);
            }
            row.push(fewest);
        }
        two_before = before;
        before = row;
        last = Some(letter);
    }
    before.into_iter().min().unwrap_or(usize::MAX)
}

#[cfg(test)]
mod tests {
    use super::*;

    const IDLE: Moment = Moment {
        driving: false,
        has_route: false,
    };
    const DRIVING: Moment = Moment {
        driving: true,
        has_route: true,
    };

    fn route(id: &str, name: &str) -> NamedRoute {
        NamedRoute {
            id: id.to_owned(),
            name: name.to_owned(),
        }
    }

    fn saved() -> Vec<NamedRoute> {
        vec![route("a", "Casa"), route("b", "São João, trabalho")]
    }

    fn hear(locale: Locale, text: &str) -> Option<VoiceCommand> {
        match understood(text, grammar(locale), &saved())? {
            Heard::Command(command) => Some(command),
            Heard::Routes(mut routes) => routes.pop().map(VoiceCommand::UseRoute),
        }
    }

    /// One sentence for each command that takes nothing, in the order of [`Locale::ALL`].
    const SENTENCES: [(SpokenAction, [&str; 4]); 14] = [
        (
            SpokenAction::Pause,
            [
                "Pause the trip",
                "Pausar a viagem",
                "Pausar el viaje",
                "暂停导航",
            ],
        ),
        (
            SpokenAction::Resume,
            ["Continue", "Continuar", "Continúa", "继续"],
        ),
        (
            SpokenAction::Stop,
            [
                "Stop navigation, please.",
                "Encerrar a viagem",
                "Terminar el viaje",
                "请结束行程",
            ],
        ),
        (
            SpokenAction::Mute,
            ["Mute", "Desligar a voz", "Apagar la voz", "静音"],
        ),
        (
            SpokenAction::Unmute,
            [
                "Turn on the voice",
                "Ligar a voz",
                "Activar la voz",
                "取消静音",
            ],
        ),
        (
            SpokenAction::Fuel,
            [
                "Find a gas station",
                "Achar um posto",
                "Buscar una gasolinera",
                "找加油站",
            ],
        ),
        (
            SpokenAction::Parking,
            [
                "Find parking",
                "Procurar estacionamento",
                "Buscar aparcamiento",
                "找停车场",
            ],
        ),
        (
            SpokenAction::Charging,
            [
                "Find a charger",
                "Achar um carregador",
                "Buscar un cargador",
                "找充电站",
            ],
        ),
        (
            SpokenAction::Food,
            [
                "Find a restaurant",
                "Achar restaurante",
                "Buscar un restaurante",
                "找餐厅",
            ],
        ),
        (
            SpokenAction::Menu,
            ["Open the menu", "Abrir o menu", "Abrir el menú", "打开菜单"],
        ),
        (
            SpokenAction::AvoidedPlaces,
            [
                "Open places to avoid",
                "Abrir lugares a evitar",
                "Abrir lugares a evitar",
                "打开避开的地点",
            ],
        ),
        (
            SpokenAction::Search,
            ["Where to?", "Para onde?", "¿A dónde?", "去哪里"],
        ),
        (SpokenAction::Yes, ["Yes", "Sim", "Sí", "好的"]),
        (SpokenAction::No, ["No", "Não", "No", "取消"]),
    ];

    #[test]
    fn each_command_is_understood_in_the_four_languages() {
        for (action, said) in SENTENCES {
            for (locale, text) in Locale::ALL.into_iter().zip(said) {
                assert_eq!(
                    hear(locale, text),
                    Some(VoiceCommand::Plain(action)),
                    "{text}"
                );
            }
        }
    }

    #[test]
    fn no_phrase_of_a_language_means_two_commands() {
        for locale in Locale::ALL {
            let mut all: Vec<_> = grammar(locale)
                .actions
                .iter()
                .flat_map(|(_, phrases)| phrases.iter().map(|it| keys(it)))
                .collect();
            let many = all.len();
            all.sort();
            all.dedup();
            assert_eq!(all.len(), many, "{locale:?}");
        }
    }

    #[test]
    fn a_saved_route_is_found_by_its_name_in_the_four_languages() {
        let asked = [
            "use route Casa",
            "usar a rota casa",
            "abre la ruta Casa",
            "使用路线 Casa",
        ];
        for (locale, text) in Locale::ALL.into_iter().zip(asked) {
            let found = hear(locale, text);
            assert_eq!(
                found,
                Some(VoiceCommand::UseRoute(route("a", "Casa"))),
                "{text}"
            );
        }
    }

    #[test]
    fn a_street_keeps_the_spelling_it_was_heard_with() {
        let street = |name: &str| Some(VoiceCommand::AvoidStreet(name.to_owned()));
        assert_eq!(
            hear(Locale::En, "Avoid Main Street, please"),
            street("Main Street")
        );
        assert_eq!(
            hear(Locale::PtBr, "Drawnway, evitar a Rua São João"),
            street("Rua São João")
        );
        // The accents as signs of their own.
        assert_eq!(
            hear(Locale::PtBr, "evitar Rua Sa\u{303}o"),
            street("Rua Sa\u{303}o")
        );
        assert_eq!(
            hear(Locale::Es, "Evita la Calle Mayor"),
            street("Calle Mayor")
        );
        assert_eq!(hear(Locale::ZhCn, "避开人民路"), street("人民路"));
    }

    #[test]
    fn a_part_of_a_name_or_a_slip_still_finds_the_route() {
        let ids = |name| -> Vec<_> { called(name, &saved()).into_iter().map(|it| it.id).collect() };
        assert_eq!(ids("sao joao"), ["b"]);
        assert_eq!(ids("trabalio"), ["b"]);
        assert_eq!(ids("trablaho"), ["b"]);
        assert_eq!(ids("praia"), [""; 0]);
        assert_eq!(ids("?"), [""; 0]);
    }

    #[test]
    fn a_route_named_just_so_is_not_mistaken_for_one_that_holds_the_name() {
        let both = [route("a", "Casa"), route("d", "Casa da praia")];
        assert_eq!(called("casa", &both), [route("a", "Casa")]);
    }

    #[test]
    fn what_is_not_a_command_is_not_understood_and_does_nothing() {
        let long = "evitar ".repeat(MAX_HEARD);
        for text in [
            "",
            "bom dia",
            "usar",
            "evitar",
            "achar sim",
            "posto velho",
            &long,
        ] {
            let answer = heard_command(text, Locale::PtBr, &saved(), None, DRIVING);
            assert_eq!(
                answer,
                CommandAnswer::Refuse(CommandRefusal::NotUnderstood),
                "{text}"
            );
        }
    }

    #[test]
    fn what_changes_a_trip_waits_for_a_yes() {
        let hear = |text, asked: Option<&VoiceCommand>, now| {
            heard_command(text, Locale::En, &saved(), asked, now)
        };
        let stop = VoiceCommand::Plain(SpokenAction::Stop);
        let using = VoiceCommand::UseRoute(route("a", "Casa"));
        assert_eq!(
            hear("stop", None, DRIVING),
            CommandAnswer::Ask(stop.clone())
        );
        assert_eq!(
            hear("use route casa", None, IDLE),
            CommandAnswer::Ask(using.clone())
        );
        assert_eq!(
            hear("yes", Some(&stop), DRIVING),
            CommandAnswer::Do(stop.clone())
        );
        assert_eq!(hear("no", Some(&stop), DRIVING), CommandAnswer::Drop);
        // Another command takes the place of the one asked about.
        assert_eq!(
            hear("use route casa", Some(&stop), DRIVING),
            CommandAnswer::Ask(using)
        );
        // The trip ended meanwhile, or nothing was asked.
        assert_eq!(
            hear("yes", Some(&stop), IDLE),
            CommandAnswer::Refuse(CommandRefusal::OnlyOnTrip)
        );
        assert_eq!(
            hear("yes", None, DRIVING),
            CommandAnswer::Refuse(CommandRefusal::NotUnderstood)
        );
    }

    #[test]
    fn two_routes_by_one_name_are_offered_and_none_is_refused() {
        let many: Vec<_> = (0..6).map(|it| route(&it.to_string(), "Casa")).collect();
        let hear = |text| heard_command(text, Locale::En, &many, None, IDLE);
        assert_eq!(
            hear("use casa"),
            CommandAnswer::Which(many[..MAX_WHICH].to_vec())
        );
        assert_eq!(
            hear("use beach"),
            CommandAnswer::Refuse(CommandRefusal::NoSuchRoute)
        );
    }

    #[test]
    fn a_command_that_does_not_fit_the_moment_says_why() {
        let refused = |command, now| match answer_to(command, now) {
            CommandAnswer::Refuse(why) => Some(why),
            _ => None,
        };
        let plain = VoiceCommand::Plain;
        for action in [
            SpokenAction::Pause,
            SpokenAction::Resume,
            SpokenAction::Stop,
        ] {
            assert_eq!(
                refused(plain(action), IDLE),
                Some(CommandRefusal::OnlyOnTrip)
            );
            assert_eq!(refused(plain(action), DRIVING), None);
        }
        for action in [SpokenAction::Search, SpokenAction::AvoidedPlaces] {
            assert_eq!(
                refused(plain(action), DRIVING),
                Some(CommandRefusal::OnlyOffTrip)
            );
            assert_eq!(refused(plain(action), IDLE), None);
        }
        assert_eq!(
            refused(plain(SpokenAction::Fuel), IDLE),
            Some(CommandRefusal::NeedsRoute)
        );
        assert_eq!(refused(plain(SpokenAction::Mute), IDLE), None);
        let street = VoiceCommand::AvoidStreet("Main Street".to_owned());
        assert_eq!(refused(street, DRIVING), Some(CommandRefusal::OnlyOffTrip));
    }
}
