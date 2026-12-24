//! Street names are said only by a voice of the language of the country: any other turns them
//! into sounds nobody knows the street by.

use crate::{Locale, Prompt};

/// The countries where the signs of the roads are in each language.
const ENGLISH: &str = "AG AU BB BM BS BZ CA CM DM FJ GB GD GG GH GI GM GU GY HK IE IM IN JE JM KE \
    KN KY LC LR MT MU MW NA NG NZ PG PH PK PR RW SB SC SG SL SS SZ TC TO TT TZ UG US VC VG VI VU \
    WS ZA ZM ZW";
const PORTUGUESE: &str = "AO BR CV GW MO MZ PT ST TL";
const SPANISH: &str = "AR BO CL CO CR CU DO EC ES GQ GT HN MX NI PA PE PR PY SV UY VE";
const CHINESE: &str = "CN HK MO SG TW";

impl Locale {
    /// Whether the roads of the country of a two-letter code are named in this language.
    #[must_use]
    pub fn names_roads_of(self, country: &str) -> bool {
        let countries = match self {
            Self::En => ENGLISH,
            Self::PtBr => PORTUGUESE,
            Self::Es => SPANISH,
            Self::ZhCn => CHINESE,
        };
        countries
            .split_whitespace()
            .any(|code| code.eq_ignore_ascii_case(country))
    }
}

/// The number of a road, such as `BR-116` or `M25`, which every language reads.
fn is_road_number(name: &str) -> bool {
    name.chars().any(|c| c.is_ascii_digit())
        && name
            .chars()
            .all(|c| c.is_ascii_digit() || c.is_ascii_uppercase() || " -/;".contains(c))
}

impl Prompt {
    /// The prompt with no name that a voice of `locale` cannot say well in any of the
    /// `countries` of the route. With no country known nothing is left out.
    #[must_use]
    pub fn with_local_names(mut self, locale: Locale, countries: &[String]) -> Self {
        let known =
            countries.is_empty() || countries.iter().any(|code| locale.names_roads_of(code));
        if known {
            return self;
        }
        if let Self::Maneuver { street, exit, .. } = &mut self {
            let number = |name: &String| is_road_number(name);
            *street = street.take().filter(number);
            if let Some(exit) = exit {
                exit.toward = exit.toward.take().filter(number);
            }
        }
        self
    }
}

#[cfg(test)]
mod tests {
    use dw_route::ExitSign;

    use super::*;
    use crate::Action;

    fn onto(street: &str, toward: &str) -> Prompt {
        Prompt::Maneuver {
            action: Action::Right,
            distance: None,
            street: Some(street.to_owned()),
            exit: Some(ExitSign {
                number: Some("12B".to_owned()),
                toward: Some(toward.to_owned()),
            }),
            then: None,
        }
    }

    fn codes(list: &[&str]) -> Vec<String> {
        list.iter().map(|&code| code.to_owned()).collect()
    }

    #[test]
    fn a_name_is_said_by_a_voice_of_the_country_and_left_out_by_any_other() {
        let prompt = || onto("Rua Augusta", "Centro");
        let said =
            |locale, countries: &[&str]| prompt().with_local_names(locale, &codes(countries));

        assert_eq!(said(Locale::PtBr, &["BR"]), prompt());
        assert_eq!(said(Locale::PtBr, &["br"]), prompt());
        // On both sides of a border, and where the country is not known.
        assert_eq!(said(Locale::Es, &["BR", "UY"]), prompt());
        assert_eq!(said(Locale::En, &[]), prompt());

        let Prompt::Maneuver { street, exit, .. } = said(Locale::En, &["BR"]) else {
            panic!("a maneuver stays one");
        };
        assert_eq!(street, None);
        let exit = exit.unwrap();
        assert_eq!((exit.number.as_deref(), exit.toward), (Some("12B"), None));
    }

    #[test]
    fn a_road_number_is_said_everywhere() {
        let abroad = |name| onto(name, name).with_local_names(Locale::En, &codes(&["FR"]));
        assert_eq!(abroad("BR-116"), onto("BR-116", "BR-116"));
        assert_ne!(abroad("Rua 25"), onto("Rua 25", "Rua 25"));
        assert_ne!(abroad("RUA"), onto("RUA", "RUA"));
    }
}
