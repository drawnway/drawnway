use std::fmt;

use fluent_bundle::concurrent::FluentBundle;
use fluent_bundle::{FluentArgs, FluentResource, FluentValue};
use unic_langid::LanguageIdentifier;

use crate::{
    Action, Locale, Prompt, SpokenDistance, Status, VoiceError, WeatherDanger, Whereabouts,
};

type Bundle = FluentBundle<FluentResource>;

/// Street names longer than this are cut before being spoken.
const MAX_STREET_CHARS: usize = 80;

/// The prompt texts of every language, loaded once.
pub struct Catalog {
    en: Bundle,
    pt_br: Bundle,
    es: Bundle,
    zh_cn: Bundle,
}

impl fmt::Debug for Catalog {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Catalog").finish_non_exhaustive()
    }
}

impl Catalog {
    /// Loads the prompt files built into the library.
    ///
    /// # Errors
    /// [`VoiceError::BadCatalog`] when a file has a syntax error. The files ship with the
    /// library, so this is a build mistake that the tests catch.
    pub fn new() -> Result<Self, VoiceError> {
        Ok(Self {
            en: bundle(Locale::En, include_str!("../locales/en.ftl"))?,
            pt_br: bundle(Locale::PtBr, include_str!("../locales/pt-BR.ftl"))?,
            es: bundle(Locale::Es, include_str!("../locales/es.ftl"))?,
            zh_cn: bundle(Locale::ZhCn, include_str!("../locales/zh-CN.ftl"))?,
        })
    }

    /// The sentence for a prompt, starting with a capital letter. A message missing from a
    /// language is said in English instead.
    ///
    /// # Errors
    /// [`VoiceError::Message`] when English cannot render it either.
    pub fn render(&self, prompt: &Prompt, locale: Locale) -> Result<String, VoiceError> {
        let text = match self.render_in(prompt, locale) {
            Ok(text) => text,
            Err(_) if locale != Locale::En => self.render_in(prompt, Locale::En)?,
            Err(error) => return Err(error),
        };
        Ok(capitalized(&text))
    }

    fn bundle(&self, locale: Locale) -> &Bundle {
        match locale {
            Locale::En => &self.en,
            Locale::PtBr => &self.pt_br,
            Locale::Es => &self.es,
            Locale::ZhCn => &self.zh_cn,
        }
    }

    pub(crate) fn render_in(&self, prompt: &Prompt, locale: Locale) -> Result<String, VoiceError> {
        match prompt {
            Prompt::Status(status) => self.message(locale, status_key(*status), None),
            Prompt::AverageZone { limit } => {
                let mut args = FluentArgs::new();
                args.set("limit", limit.to_string());
                self.message(locale, "average-zone-limit", Some(&args))
            }
            Prompt::Stretch { status, length } => {
                let mut args = FluentArgs::new();
                args.set("said", self.message(locale, status_key(*status), None)?);
                args.set("distance", self.distance(locale, *length)?);
                self.message(locale, "stretch-length", Some(&args))
            }
            Prompt::TollPrice(price) => {
                let mut args = FluentArgs::new();
                args.set("n", price.number(locale.decimal_separator()));
                args.set("count", FluentValue::from(price.count()));
                let money = self.message(locale, price.key, Some(&args))?;
                let mut args = FluentArgs::new();
                args.set("price", money);
                self.message(locale, "toll-price", Some(&args))
            }
            Prompt::Weather { danger, distance } => self.weather(locale, *danger, *distance),
            Prompt::Camera { distance } => {
                let mut args = FluentArgs::new();
                args.set("distance", self.distance(locale, *distance)?);
                self.message(locale, "camera-ahead", Some(&args))
            }
            Prompt::Place {
                distance,
                whereabouts,
            } => {
                let mut args = FluentArgs::new();
                args.set("distance", self.distance(locale, *distance)?);
                self.message(locale, place_key(*whereabouts), Some(&args))
            }
            Prompt::Maneuver {
                action,
                distance,
                street,
                exit,
                then,
            } => {
                let mut args = FluentArgs::new();
                if let Some(distance) = distance {
                    args.set("distance", self.distance(locale, *distance)?);
                }
                // A name the voice of this language cannot read is left to the screen.
                let said_in = |text: &Option<String>| {
                    text.as_deref()
                        .filter(|text| readable(text, locale))
                        .map(spoken_name)
                };
                let number = exit.as_ref().and_then(|exit| said_in(&exit.number));
                let toward = exit.as_ref().and_then(|exit| said_in(&exit.toward));
                // The sign of an exit says more than the name of its ramp.
                let street = said_in(street).filter(|_| number.is_none() && toward.is_none());
                if let Some(street) = &street {
                    args.set("street", street.as_str());
                    args.set("gender", street_gender(street));
                }
                // Which exit is not known, but the street it leads onto is.
                let by_name = *action == Action::EnterRoundabout && street.is_some();
                args.set(
                    "action",
                    if by_name {
                        self.message(locale, "action-leave-roundabout", None)?
                    } else {
                        self.action(locale, *action)?
                    },
                );
                let key = match (distance.is_some(), street.is_some()) {
                    (true, true) => "announce-ahead-onto",
                    (true, false) => "announce-ahead",
                    (false, true) => "announce-now-onto",
                    (false, false) => "announce-now",
                };
                let mut said = self.message(locale, key, Some(&args))?;
                let signed = [
                    ("announce-exit", "exit", number),
                    ("announce-toward", "toward", toward),
                ];
                for (key, name, value) in signed {
                    if let Some(value) = value {
                        let mut args = FluentArgs::new();
                        args.set("said", said);
                        args.set(name, value);
                        said = self.message(locale, key, Some(&args))?;
                    }
                }
                let Some(then) = then else {
                    return Ok(said);
                };
                let mut args = FluentArgs::new();
                args.set("said", said);
                args.set("action", self.action(locale, *then)?);
                self.message(locale, "announce-then", Some(&args))
            }
        }
    }

    fn weather(
        &self,
        locale: Locale,
        danger: WeatherDanger,
        distance: Option<SpokenDistance>,
    ) -> Result<String, VoiceError> {
        let key = weather_key(danger, distance.is_some());
        let Some(distance) = distance else {
            return self.message(locale, key, None);
        };
        let mut args = FluentArgs::new();
        args.set("distance", self.distance(locale, distance)?);
        self.message(locale, key, Some(&args))
    }

    pub(crate) fn action(&self, locale: Locale, action: Action) -> Result<String, VoiceError> {
        if let Action::Roundabout { exit } = action {
            let mut args = FluentArgs::new();
            args.set("exit", FluentValue::from(exit));
            return self.message(locale, action_key(action), Some(&args));
        }
        self.message(locale, action_key(action), None)
    }

    /// A message of one language, with no English in its place when it fails: a sentence
    /// built from clips must not mix languages.
    pub(crate) fn text(
        &self,
        locale: Locale,
        key: &str,
        args: Option<&FluentArgs<'_>>,
    ) -> Option<String> {
        let bundle = self.bundle(locale);
        let pattern = bundle.get_message(key)?.value()?;
        let mut errors = Vec::new();
        let text = bundle.format_pattern(pattern, args, &mut errors);
        errors.is_empty().then(|| text.into_owned())
    }

    pub(crate) fn distance(
        &self,
        locale: Locale,
        distance: SpokenDistance,
    ) -> Result<String, VoiceError> {
        let mut args = FluentArgs::new();
        let key = match distance {
            SpokenDistance::Meters(meters) => {
                args.set("n", FluentValue::from(meters));
                "distance-meters"
            }
            SpokenDistance::KilometerTenths(tenths) if tenths % 10 == 0 => {
                args.set("n", FluentValue::from(tenths / 10));
                "distance-kilometers"
            }
            SpokenDistance::KilometerTenths(tenths) => {
                let separator = locale.decimal_separator();
                args.set("n", format!("{}{separator}{}", tenths / 10, tenths % 10));
                "distance-kilometers-decimal"
            }
            SpokenDistance::Feet(feet) => {
                args.set("n", FluentValue::from(feet));
                "distance-feet"
            }
            SpokenDistance::MileTenths(tenths) if tenths % 10 == 0 => {
                args.set("n", FluentValue::from(tenths / 10));
                "distance-miles"
            }
            SpokenDistance::MileTenths(tenths) => {
                let separator = locale.decimal_separator();
                args.set("n", format!("{}{separator}{}", tenths / 10, tenths % 10));
                // Under one mile some languages use the singular: "0,5 milha".
                args.set("whole", FluentValue::from(tenths / 10));
                "distance-miles-decimal"
            }
        };
        self.message(locale, key, Some(&args))
    }

    fn message(
        &self,
        locale: Locale,
        key: &'static str,
        args: Option<&FluentArgs<'_>>,
    ) -> Result<String, VoiceError> {
        self.text(locale, key, args)
            .ok_or_else(|| VoiceError::Message {
                key,
                locale: locale.tag(),
            })
    }
}

fn bundle(locale: Locale, source: &'static str) -> Result<Bundle, VoiceError> {
    let tag = locale.tag();
    let language: LanguageIdentifier = tag.parse().map_err(|_| VoiceError::BadLocaleTag(tag))?;
    let resource = FluentResource::try_new(source.to_owned()).map_err(|(_, errors)| {
        VoiceError::BadCatalog {
            locale: tag,
            count: errors.len(),
        }
    })?;
    let mut bundle = FluentBundle::new_concurrent(vec![language]);
    // The text goes to a speech engine, which would read direction marks aloud or stumble.
    bundle.set_use_isolating(false);
    bundle
        .add_resource(resource)
        .map_err(|errors| VoiceError::BadCatalog {
            locale: tag,
            count: errors.len(),
        })?;
    Ok(bundle)
}

pub(crate) fn action_key(action: Action) -> &'static str {
    match action {
        Action::Continue => "action-continue",
        Action::UTurn => "action-u-turn",
        Action::SharpLeft => "action-sharp-left",
        Action::Left => "action-left",
        Action::SlightLeft => "action-slight-left",
        Action::SlightRight => "action-slight-right",
        Action::Right => "action-right",
        Action::SharpRight => "action-sharp-right",
        Action::KeepLeft => "action-keep-left",
        Action::KeepMiddle => "action-keep-middle",
        Action::KeepRight => "action-keep-right",
        Action::Merge => "action-merge",
        Action::TakeRamp => "action-take-ramp",
        Action::TakeExit => "action-take-exit",
        Action::EnterRoundabout => "action-enter-roundabout",
        Action::Arrive => "action-arrive",
        Action::Roundabout { .. } => "action-roundabout",
    }
}

/// The message of weather that is some way off, or of weather the driver is in.
pub(crate) fn weather_key(danger: WeatherDanger, ahead: bool) -> &'static str {
    match (danger, ahead) {
        (WeatherDanger::HeavyRain, true) => "weather-heavy-rain",
        (WeatherDanger::HeavyRain, false) => "weather-heavy-rain-now",
        (WeatherDanger::Storm, true) => "weather-storm",
        (WeatherDanger::Storm, false) => "weather-storm-now",
        (WeatherDanger::Ice, true) => "weather-ice",
        (WeatherDanger::Ice, false) => "weather-ice-now",
    }
}

pub(crate) fn place_key(whereabouts: Whereabouts) -> &'static str {
    match whereabouts {
        Whereabouts::Ahead => "place-ahead",
        Whereabouts::Right => "place-right",
        Whereabouts::Behind => "place-behind",
        Whereabouts::Left => "place-left",
    }
}

pub(crate) fn status_key(status: Status) -> &'static str {
    match status {
        Status::Arrived => "status-arrived",
        Status::StopReached => "status-arrived-stop",
        Status::OffRoute => "status-off-route",
        Status::GuidingBack => "status-guiding-back",
        Status::Recalculating => "status-recalculating",
        Status::BackOnRoute => "status-back-on-route",
        Status::WrongWay => "status-wrong-way",
        Status::NoRoadKnown => "status-no-road-known",
        Status::MovingAway => "status-moving-away",
        Status::TakeBreak => "status-take-break",
        Status::DangerZone => "status-danger-zone",
        Status::RedLight => "status-red-light",
        Status::AverageZone => "status-average-zone",
        Status::AverageZoneEnd => "status-average-zone-end",
        Status::SpeedBump => "status-speed-bump",
        Status::HoleAhead => "status-hole",
        Status::LevelCrossing => "status-level-crossing",
        Status::FloodProne => "status-flood-prone",
        Status::Unpaved => "status-unpaved",
        Status::RoughPaving => "status-rough-paving",
        Status::ClosedRoad => "status-closed-road",
        Status::CameraNear => "status-camera-near",
        Status::LowEmissionZone => "status-low-emission",
        Status::SchoolZone => "status-school-zone",
        Status::Toll => "status-toll",
        Status::SunGlare => "status-sun-glare",
        Status::KeptNoRoad => "status-kept-no-road",
        Status::KeptWrongWay => "status-kept-wrong-way",
        Status::KeptNotForCars => "status-kept-not-cars",
        Status::KeptBannedTurn => "status-kept-banned-turn",
        Status::KeptLowBridge => "status-kept-low-bridge",
        Status::KeptNarrowRoad => "status-kept-narrow",
        Status::KeptWeakRoad => "status-kept-weak",
        Status::KeptRefused => "status-kept-refused",
        Status::ChargeShort => "status-charge-short",
    }
}

/// Street names come from files and servers: keep them short and free of control characters.
fn spoken_name(name: &str) -> String {
    name.chars()
        .filter(|c| !c.is_control())
        .take(MAX_STREET_CHARS)
        .collect()
}

/// The gender of a street in Portuguese, by the word its name starts with, for the sentence to
/// say "na Rua" and "no Viaduto". Other languages do not ask for it.
fn street_gender(name: &str) -> &'static str {
    const FEMININE: [&str; 15] = [
        "rua",
        "r.",
        "avenida",
        "av.",
        "alameda",
        "praça",
        "estrada",
        "rodovia",
        "travessa",
        "ponte",
        "marginal",
        "via",
        "ladeira",
        "passagem",
        "rotatória",
    ];
    const MASCULINE: [&str; 11] = [
        "viaduto", "túnel", "largo", "beco", "elevado", "corredor", "complexo", "parque",
        "rodoanel", "acesso", "anel",
    ];
    let first = name
        .split_whitespace()
        .next()
        .unwrap_or_default()
        .to_lowercase();
    if FEMININE.contains(&first.as_str()) {
        "feminine"
    } else if MASCULINE.contains(&first.as_str()) {
        "masculine"
    } else {
        "unknown"
    }
}

/// Whether the voice of a language reads a name: one written in its script. Numbers and signs
/// are read by all, and so are the capitals of a road number by a Chinese voice.
fn readable(text: &str, locale: Locale) -> bool {
    text.chars()
        .filter(|c| c.is_alphabetic())
        .all(|c| match locale {
            Locale::En | Locale::PtBr | Locale::Es => {
                matches!(c, 'A'..='\u{24f}' | '\u{1e00}'..='\u{1eff}')
            }
            Locale::ZhCn => {
                c.is_ascii_uppercase()
                    || matches!(c, '\u{3400}'..='\u{9fff}' | '\u{f900}'..='\u{faff}')
            }
        })
}

pub(crate) fn capitalized(text: &str) -> String {
    let mut chars = text.chars();
    chars.next().map_or_else(String::new, |first| {
        first.to_uppercase().chain(chars).collect()
    })
}

#[cfg(test)]
mod tests {
    use std::collections::BTreeSet;

    use dw_geo::Meters;
    use dw_route::ExitSign;
    use fluent_syntax::ast::Entry;

    use super::*;
    use crate::{Units, Verbosity, weather_prompt};

    const SOURCES: [(Locale, &str); 4] = [
        (Locale::En, include_str!("../locales/en.ftl")),
        (Locale::PtBr, include_str!("../locales/pt-BR.ftl")),
        (Locale::Es, include_str!("../locales/es.ftl")),
        (Locale::ZhCn, include_str!("../locales/zh-CN.ftl")),
    ];

    fn keys(source: &str) -> BTreeSet<String> {
        let resource = FluentResource::try_new(source.to_owned()).unwrap();
        resource
            .entries()
            .filter_map(|entry| match entry {
                Entry::Message(message) => Some(message.id.name.to_owned()),
                _ => None,
            })
            .collect()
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

    #[test]
    fn every_locale_has_the_same_messages() {
        let english = keys(SOURCES[0].1);
        assert!(english.len() > 20);
        for (locale, source) in SOURCES {
            assert_eq!(keys(source), english, "{}", locale.tag());
        }
    }

    #[test]
    #[expect(clippy::too_many_lines, reason = "the list of every prompt there is")]
    fn every_prompt_renders_in_every_locale() {
        let catalog = Catalog::new().unwrap();
        let mut actions = vec![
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
        actions.extend((1..=6).map(|exit| Action::Roundabout { exit }));
        let distances = [
            None,
            Some(SpokenDistance::Meters(300)),
            Some(SpokenDistance::KilometerTenths(10)),
            Some(SpokenDistance::KilometerTenths(15)),
            Some(SpokenDistance::KilometerTenths(20)),
            Some(SpokenDistance::Feet(350)),
            Some(SpokenDistance::MileTenths(2)),
            Some(SpokenDistance::MileTenths(10)),
            Some(SpokenDistance::MileTenths(15)),
            Some(SpokenDistance::MileTenths(20)),
        ];
        let mut prompts: Vec<Prompt> = [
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
            Status::KeptNoRoad,
            Status::KeptWrongWay,
            Status::KeptNotForCars,
            Status::KeptBannedTurn,
            Status::KeptLowBridge,
            Status::KeptNarrowRoad,
            Status::KeptWeakRoad,
            Status::KeptRefused,
            Status::ChargeShort,
        ]
        .into_iter()
        .map(Prompt::Status)
        .collect();
        prompts.push(Prompt::AverageZone { limit: 80 });
        prompts.extend(crate::SpokenPrice::new(2.5, "EUR").map(Prompt::TollPrice));
        prompts.push(Prompt::Stretch {
            status: Status::Unpaved,
            length: SpokenDistance::KilometerTenths(20),
        });
        for distance in distances.into_iter().flatten() {
            prompts.push(Prompt::Camera { distance });
            for whereabouts in [
                Whereabouts::Ahead,
                Whereabouts::Right,
                Whereabouts::Behind,
                Whereabouts::Left,
            ] {
                prompts.push(Prompt::Place {
                    distance,
                    whereabouts,
                });
            }
        }
        for action in actions {
            for distance in distances {
                for street in [None, Some("Main Street".to_owned())] {
                    prompts.push(Prompt::Maneuver {
                        action,
                        distance,
                        street,
                        exit: None,
                        then: None,
                    });
                }
            }
        }
        for locale in Locale::ALL {
            for prompt in &prompts {
                // `render_in` has no English fallback, so a broken message fails here.
                let text = catalog.render_in(prompt, locale).unwrap();
                assert_ne!(text.trim(), "");
                assert!(!text.contains('{') && !text.contains('$'), "{text}");
            }
        }
    }

    #[test]
    fn sentences_read_naturally() {
        let catalog = Catalog::new().unwrap();
        let left = ahead(
            Action::Left,
            SpokenDistance::Meters(300),
            Some("Main Street"),
        );
        assert_eq!(
            catalog.render(&left, Locale::En).unwrap(),
            "In 300 meters, turn left onto Main Street"
        );
        assert_eq!(
            catalog.render(&left, Locale::PtBr).unwrap(),
            "Em 300 metros, vire à esquerda em Main Street"
        );
        assert_eq!(
            catalog.render(&left, Locale::Es).unwrap(),
            "En 300 metros, gira a la izquierda hacia Main Street"
        );
        assert_eq!(catalog.render(&left, Locale::ZhCn).unwrap(), "300米后左转");

        let round = ahead(
            Action::EnterRoundabout,
            SpokenDistance::Meters(300),
            Some("Rua Augusta"),
        );
        assert_eq!(
            catalog.render(&round, Locale::En).unwrap(),
            "In 300 meters, at the roundabout, leave onto Rua Augusta"
        );
        assert_eq!(
            catalog.render(&round, Locale::PtBr).unwrap(),
            "Em 300 metros, na rotatória, saia na Rua Augusta"
        );

        let now = Prompt::Maneuver {
            action: Action::Roundabout { exit: 2 },
            distance: None,
            street: None,
            exit: None,
            then: None,
        };
        assert_eq!(
            catalog.render(&now, Locale::En).unwrap(),
            "At the roundabout, take the second exit"
        );
        assert_eq!(
            catalog.render(&now, Locale::PtBr).unwrap(),
            "Na rotatória, pegue a segunda saída"
        );
        assert_eq!(
            catalog.render(&now, Locale::ZhCn).unwrap(),
            "在环岛从第2个出口驶出"
        );

        let arrived = Prompt::Status(Status::Arrived);
        assert_eq!(
            catalog.render(&arrived, Locale::Es).unwrap(),
            "Has llegado a tu destino"
        );
    }

    #[test]
    fn a_name_is_said_only_by_a_voice_that_reads_its_script() {
        let catalog = Catalog::new().unwrap();
        let onto = |street| ahead(Action::Left, SpokenDistance::Meters(300), Some(street));
        let say = |street, locale| catalog.render(&onto(street), locale).unwrap();
        assert_eq!(say("长安街", Locale::ZhCn), "300米后左转，进入长安街");
        assert_eq!(say("长安街", Locale::En), "In 300 meters, turn left");
        assert_eq!(say("BR-116", Locale::ZhCn), "300米后左转，进入BR-116");
        assert_eq!(
            say("Rua São João", Locale::Es),
            "En 300 metros, gira a la izquierda hacia Rua São João"
        );
        assert_eq!(
            say("Тверская", Locale::PtBr),
            "Em 300 metros, vire à esquerda"
        );
    }

    #[test]
    fn an_exit_is_said_with_its_number_and_where_it_leads() {
        let catalog = Catalog::new().unwrap();
        let prompt = |toward: &str| Prompt::Maneuver {
            action: Action::KeepRight,
            distance: None,
            street: Some("Ramp".to_owned()),
            exit: Some(ExitSign {
                number: Some("12".to_owned()),
                toward: Some(toward.to_owned()),
            }),
            then: None,
        };
        for (locale, toward, said) in [
            (Locale::En, "Santos", "Keep right, exit 12 toward Santos"),
            (
                Locale::PtBr,
                "Santos",
                "Mantenha-se à direita, saída 12 sentido Santos",
            ),
            (
                Locale::Es,
                "Santos",
                "Mantente a la derecha, salida 12 en dirección a Santos",
            ),
            (Locale::ZhCn, "天津", "靠右行驶，12号出口，往天津方向"),
        ] {
            assert_eq!(catalog.render(&prompt(toward), locale).unwrap(), said);
        }
        assert_eq!(
            catalog.render(&prompt("天津"), Locale::En).unwrap(),
            "Keep right, exit 12"
        );
    }

    #[test]
    fn the_middle_of_three_ways_is_said_in_every_language() {
        let catalog = Catalog::new().unwrap();
        for (locale, said) in [
            (Locale::En, "keep to the middle"),
            (Locale::PtBr, "mantenha-se no meio"),
            (Locale::Es, "mantente en el centro"),
            (Locale::ZhCn, "走中间道路"),
        ] {
            assert_eq!(catalog.action(locale, Action::KeepMiddle).unwrap(), said);
        }
    }

    #[test]
    fn bumps_and_crossings_are_said_in_every_language() {
        let catalog = Catalog::new().unwrap();
        for (locale, bump, crossing) in [
            (Locale::En, "Speed bump ahead", "Level crossing ahead"),
            (
                Locale::PtBr,
                "Lombada à frente",
                "Passagem de nível à frente",
            ),
            (
                Locale::Es,
                "Reductor de velocidad más adelante",
                "Paso a nivel más adelante",
            ),
            (Locale::ZhCn, "前方有减速带", "前方有铁路道口"),
        ] {
            let said = |status| catalog.render_in(&Prompt::Status(status), locale).unwrap();
            assert_eq!(capitalized(&said(Status::SpeedBump)), bump);
            assert_eq!(capitalized(&said(Status::LevelCrossing)), crossing);
        }
    }

    #[test]
    fn rough_surfaces_are_said_in_every_language() {
        let catalog = Catalog::new().unwrap();
        for (locale, unpaved, rough) in [
            (Locale::En, "Unpaved road ahead", "Rough paving ahead"),
            (
                Locale::PtBr,
                "Estrada de terra à frente",
                "Paralelepípedo à frente",
            ),
            (
                Locale::Es,
                "Camino sin asfaltar más adelante",
                "Empedrado más adelante",
            ),
            (Locale::ZhCn, "前方为未铺装路面", "前方为石块路面"),
        ] {
            let said = |status| catalog.render_in(&Prompt::Status(status), locale).unwrap();
            assert_eq!(capitalized(&said(Status::Unpaved)), unpaved);
            assert_eq!(capitalized(&said(Status::RoughPaving)), rough);
        }
    }

    #[test]
    fn a_closed_road_is_said_in_every_language() {
        let catalog = Catalog::new().unwrap();
        for (locale, text) in [
            (Locale::En, "Road closed ahead"),
            (Locale::PtBr, "Via interditada à frente"),
            (Locale::Es, "Vía cortada más adelante"),
            (Locale::ZhCn, "前方道路封闭"),
        ] {
            let said = catalog.render_in(&Prompt::Status(Status::ClosedRoad), locale);
            assert_eq!(capitalized(&said.unwrap()), text);
        }
    }

    #[test]
    fn dangerous_weather_is_said_in_every_language() {
        let catalog = Catalog::new().unwrap();
        let say = |danger, ahead: Option<f64>, locale| {
            let ahead = ahead.map(Meters::new);
            let prompt = weather_prompt(danger, ahead, Verbosity::AlertsOnly, Units::Metric);
            capitalized(&catalog.render_in(&prompt.unwrap(), locale).unwrap())
        };
        for (locale, ahead, now) in [
            (
                Locale::En,
                [
                    "Heavy rain in about 5 kilometers. Slow down",
                    "Thunderstorm in about 5 kilometers. Slow down",
                    "Freezing rain in about 5 kilometers. The road may be icy, slow down",
                ],
                [
                    "Heavy rain here. Slow down",
                    "Thunderstorm here. Slow down",
                    "Freezing rain here. The road may be icy, slow down",
                ],
            ),
            (
                Locale::PtBr,
                [
                    "Chuva forte daqui a cerca de 5 quilômetros. Reduza a velocidade",
                    "Temporal daqui a cerca de 5 quilômetros. Reduza a velocidade",
                    "Chuva congelante daqui a cerca de 5 quilômetros. Pode haver gelo na pista, reduza a velocidade",
                ],
                [
                    "Chuva forte neste trecho. Reduza a velocidade",
                    "Temporal neste trecho. Reduza a velocidade",
                    "Chuva congelante neste trecho. Pode haver gelo na pista, reduza a velocidade",
                ],
            ),
            (
                Locale::Es,
                [
                    "Lluvia fuerte en aproximadamente 5 kilómetros. Reduce la velocidad",
                    "Tormenta eléctrica en aproximadamente 5 kilómetros. Reduce la velocidad",
                    "Lluvia helada en aproximadamente 5 kilómetros. Puede haber hielo en la calzada, reduce la velocidad",
                ],
                [
                    "Lluvia fuerte en este tramo. Reduce la velocidad",
                    "Tormenta eléctrica en este tramo. Reduce la velocidad",
                    "Lluvia helada en este tramo. Puede haber hielo en la calzada, reduce la velocidad",
                ],
            ),
            (
                Locale::ZhCn,
                [
                    "约5公里后有强降雨，请您减速慢行",
                    "约5公里后有雷暴，请您减速慢行",
                    "约5公里后有冻雨，路面可能结冰，请您减速慢行",
                ],
                [
                    "您正处于强降雨路段，请减速慢行",
                    "您正处于雷暴路段，请减速慢行",
                    "您正处于冻雨路段，路面可能结冰，请减速慢行",
                ],
            ),
        ] {
            let dangers = [
                WeatherDanger::HeavyRain,
                WeatherDanger::Storm,
                WeatherDanger::Ice,
            ];
            for ((danger, ahead), now) in dangers.into_iter().zip(ahead).zip(now) {
                // 4 800 m is told as the whole kilometers a forecast can know.
                assert_eq!(say(danger, Some(4_800.0), locale), ahead);
                assert_eq!(say(danger, None, locale), now);
            }
        }
    }

    #[test]
    fn kilometers_use_plurals_and_the_local_decimal_separator() {
        let catalog = Catalog::new().unwrap();
        let say = |tenths, locale| {
            catalog
                .render(
                    &ahead(Action::Right, SpokenDistance::KilometerTenths(tenths), None),
                    locale,
                )
                .unwrap()
        };
        assert_eq!(say(10, Locale::En), "In 1 kilometer, turn right");
        assert_eq!(say(20, Locale::En), "In 2 kilometers, turn right");
        assert_eq!(say(15, Locale::En), "In 1.5 kilometers, turn right");
        assert_eq!(say(10, Locale::PtBr), "Em 1 quilômetro, vire à direita");
        assert_eq!(say(15, Locale::PtBr), "Em 1,5 quilômetros, vire à direita");
        assert_eq!(say(15, Locale::Es), "En 1,5 kilómetros, gira a la derecha");
        assert_eq!(say(15, Locale::ZhCn), "1.5公里后右转");
    }

    #[test]
    fn a_street_is_said_with_its_article_in_portuguese() {
        let catalog = Catalog::new().unwrap();
        let say = |street| {
            let prompt = ahead(Action::Right, SpokenDistance::Meters(300), Some(street));
            catalog.render(&prompt, Locale::PtBr).unwrap()
        };
        assert_eq!(
            say("Rua da Figueira"),
            "Em 300 metros, vire à direita na Rua da Figueira"
        );
        assert_eq!(
            say("Viaduto do Chá"),
            "Em 300 metros, vire à direita no Viaduto do Chá"
        );
        assert_eq!(say("BR-050"), "Em 300 metros, vire à direita em BR-050");

        let now = |street: &str| {
            let prompt = Prompt::Maneuver {
                action: Action::Right,
                distance: None,
                street: Some(street.to_owned()),
                exit: None,
                then: None,
            };
            catalog.render(&prompt, Locale::PtBr).unwrap()
        };
        assert_eq!(now("Av. do Estado"), "Vire à direita na Av. do Estado");
        assert_eq!(now("Viaduto do Chá"), "Vire à direita no Viaduto do Chá");
        assert_eq!(now("BR-050"), "Vire à direita em BR-050");
    }

    #[test]
    fn street_names_are_cut_and_cleaned() {
        let catalog = Catalog::new().unwrap();
        let name = format!("Rua\u{7} {}", "a".repeat(300));
        let prompt = Prompt::Maneuver {
            action: Action::Left,
            distance: None,
            street: Some(name),
            exit: None,
            then: None,
        };
        let text = catalog.render(&prompt, Locale::En).unwrap();
        assert!(text.starts_with("Turn left onto Rua a"));
        assert!(text.chars().count() < 120);
    }

    #[test]
    fn miles_are_spoken_with_the_grammar_of_each_language() {
        let catalog = Catalog::new().unwrap();
        let say = |locale, tenths| {
            catalog
                .distance(locale, SpokenDistance::MileTenths(tenths))
                .unwrap()
        };
        assert_eq!(say(Locale::En, 10), "1 mile");
        assert_eq!(say(Locale::En, 20), "2 miles");
        assert_eq!(say(Locale::En, 5), "0.5 miles");
        assert_eq!(say(Locale::PtBr, 5), "0,5 milha");
        assert_eq!(say(Locale::PtBr, 15), "1,5 milhas");
        assert_eq!(say(Locale::Es, 10), "1 milla");
        assert_eq!(say(Locale::ZhCn, 15), "1.5英里");
    }
}
