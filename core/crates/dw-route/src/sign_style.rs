//! The family of road signs of a country, to draw a speed limit as the driver knows it.

/// Which of the two families of signs a country follows.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SignStyle {
    /// A number in a red ring, as most of the world has it.
    Vienna,
    /// A white rectangle with words over the number.
    Mutcd,
}

/// The countries and territories with the rectangular sign. Every other has the ring.
const RECTANGULAR: [&str; 9] = ["US", "CA", "PR", "GU", "VI", "AS", "MP", "UM", "LR"];

impl SignStyle {
    /// The style of the country of a two-letter code, in either case. None for what is no code.
    #[must_use]
    pub fn of(country: &str) -> Option<Self> {
        if country.len() != 2 || !country.bytes().all(|byte| byte.is_ascii_alphabetic()) {
            return None;
        }
        let rectangular = RECTANGULAR
            .iter()
            .any(|code| code.eq_ignore_ascii_case(country));
        Some(if rectangular {
            Self::Mutcd
        } else {
            Self::Vienna
        })
    }

    /// The style all the `countries` share. None with no country, or when they differ: a route
    /// across a border has no one style.
    #[must_use]
    pub fn shared(countries: &[String]) -> Option<Self> {
        let mut styles = countries.iter().filter_map(|code| Self::of(code));
        let first = styles.next()?;
        styles.all(|style| style == first).then_some(first)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_country_has_the_sign_of_its_family_and_a_border_has_none() {
        assert_eq!(SignStyle::of("us"), Some(SignStyle::Mutcd));
        assert_eq!(SignStyle::of("BR"), Some(SignStyle::Vienna));
        assert_eq!(SignStyle::of("JP"), Some(SignStyle::Vienna));
        assert_eq!(SignStyle::of("USA"), None);
        assert_eq!(SignStyle::of("1A"), None);

        let codes = |list: &[&str]| list.iter().map(|&c| c.to_owned()).collect::<Vec<_>>();
        assert_eq!(
            SignStyle::shared(&codes(&["US", "CA"])),
            Some(SignStyle::Mutcd)
        );
        assert_eq!(SignStyle::shared(&codes(&["US", "MX"])), None);
        assert_eq!(SignStyle::shared(&[]), None);
    }
}
