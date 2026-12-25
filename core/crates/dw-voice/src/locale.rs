/// The languages prompts are written in.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Locale {
    En,
    PtBr,
    Es,
    ZhCn,
}

impl Locale {
    pub const ALL: [Self; 4] = [Self::En, Self::PtBr, Self::Es, Self::ZhCn];

    /// About how many seconds a speech engine at its usual rate takes to say `text`, the
    /// time it takes to start included. Good enough to start a sentence early, no more.
    #[must_use]
    pub fn seconds_to_say(self, text: &str) -> f64 {
        const TO_START_S: f64 = 0.3;
        // A Chinese character is a syllable, several letters of the other languages.
        let per_second = match self {
            Self::En | Self::PtBr | Self::Es => 14.0,
            Self::ZhCn => 4.5,
        };
        let characters = u32::try_from(text.chars().count()).unwrap_or(u32::MAX);
        TO_START_S + f64::from(characters) / per_second
    }

    /// The BCP 47 tag, as a speech engine expects it.
    #[must_use]
    pub fn tag(self) -> &'static str {
        match self {
            Self::En => "en",
            Self::PtBr => "pt-BR",
            Self::Es => "es",
            Self::ZhCn => "zh-CN",
        }
    }

    /// The closest language for a tag the device reports, such as `pt_PT` or `es-419`.
    /// Anything unknown gets English.
    #[must_use]
    pub fn negotiate(tag: &str) -> Self {
        let language = tag
            .split(['-', '_'])
            .next()
            .unwrap_or_default()
            .to_ascii_lowercase();
        match language.as_str() {
            "pt" => Self::PtBr,
            "es" => Self::Es,
            "zh" => Self::ZhCn,
            _ => Self::En,
        }
    }

    pub(crate) fn decimal_separator(self) -> char {
        match self {
            Self::En | Self::ZhCn => '.',
            Self::PtBr | Self::Es => ',',
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_longer_sentence_takes_longer_to_say() {
        let short = Locale::En.seconds_to_say("Turn left");
        assert!(short > 0.5 && short < 1.5, "{short}");
        assert!(Locale::En.seconds_to_say("Turn left onto Main Street") > short);
        assert!(Locale::ZhCn.seconds_to_say("左转进入长安街") > 1.5);
    }

    #[test]
    fn negotiates_by_language() {
        assert_eq!(Locale::negotiate("pt-BR"), Locale::PtBr);
        assert_eq!(Locale::negotiate("pt_PT"), Locale::PtBr);
        assert_eq!(Locale::negotiate("ES-419"), Locale::Es);
        assert_eq!(Locale::negotiate("zh-Hans-CN"), Locale::ZhCn);
        assert_eq!(Locale::negotiate("en-GB"), Locale::En);
        assert_eq!(Locale::negotiate("fr-FR"), Locale::En);
        assert_eq!(Locale::negotiate(""), Locale::En);
    }
}
