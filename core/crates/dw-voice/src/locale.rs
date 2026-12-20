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
