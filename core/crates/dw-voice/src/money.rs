//! Prices as they are said. The words are in the language files, one message for each currency.

/// The currencies with a name in every language file, with the message that names each.
const NAMED: [(&str, &str); 22] = [
    ("ARS", "money-ars"),
    ("AUD", "money-aud"),
    ("BRL", "money-brl"),
    ("CAD", "money-cad"),
    ("CLP", "money-clp"),
    ("CNY", "money-cny"),
    ("COP", "money-cop"),
    ("CZK", "money-czk"),
    ("DKK", "money-dkk"),
    ("EUR", "money-eur"),
    ("GBP", "money-gbp"),
    ("HUF", "money-huf"),
    ("INR", "money-inr"),
    ("JPY", "money-jpy"),
    ("KRW", "money-krw"),
    ("MXN", "money-mxn"),
    ("NOK", "money-nok"),
    ("PEN", "money-pen"),
    ("PLN", "money-pln"),
    ("SEK", "money-sek"),
    ("USD", "money-usd"),
    ("ZAR", "money-zar"),
];
/// More than this is no toll.
const MOST: f64 = 1_000_000.0;

/// A price that can be said: its currency has a name in every language.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct SpokenPrice {
    /// In hundredths, so that two of the same price are equal.
    hundredths: u32,
    pub(crate) key: &'static str,
}

impl SpokenPrice {
    /// None for no price at all, one past any toll, or a currency with no name here.
    #[must_use]
    pub fn new(amount: f64, currency: &str) -> Option<Self> {
        let &(_, key) = NAMED.iter().find(|(code, _)| *code == currency)?;
        if !(amount > 0.0 && amount <= MOST) {
            return None;
        }
        #[expect(
            clippy::cast_possible_truncation,
            clippy::cast_sign_loss,
            reason = "from zero to a hundred million"
        )]
        let hundredths = (amount * 100.0).round() as u32;
        (hundredths > 0).then_some(Self { hundredths, key })
    }

    /// The number as it is written, with no decimals for a whole one.
    pub(crate) fn number(self, separator: char) -> String {
        let (whole, rest) = (self.hundredths / 100, self.hundredths % 100);
        if rest == 0 {
            whole.to_string()
        } else {
            format!("{whole}{separator}{rest:02}")
        }
    }

    /// What decides between the singular and the plural.
    pub(crate) fn count(self) -> f64 {
        f64::from(self.hundredths) / 100.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Catalog, Locale, Prompt};

    #[test]
    fn every_currency_has_a_name_in_every_language() {
        let catalog = Catalog::new().unwrap();
        for (code, _) in NAMED {
            let price = SpokenPrice::new(2.0, code).unwrap();
            let said = Locale::ALL.map(|locale| {
                catalog
                    .render_in(&Prompt::TollPrice(price), locale)
                    .unwrap_or_else(|error| panic!("{code} in {locale:?}: {error}"))
            });
            assert!(said.iter().all(|text| text.contains('2')), "{said:?}");
        }
    }

    #[test]
    fn a_price_is_said_the_way_it_is_written() {
        let catalog = Catalog::new().unwrap();
        let said = |amount, currency, locale| {
            let price = SpokenPrice::new(amount, currency).unwrap();
            catalog.render(&Prompt::TollPrice(price), locale).unwrap()
        };
        assert_eq!(
            said(14.5, "BRL", Locale::PtBr),
            "Pedágio à frente, 14,50 reais"
        );
        assert_eq!(said(1.0, "BRL", Locale::PtBr), "Pedágio à frente, 1 real");
        assert_eq!(
            said(1.5, "BRL", Locale::PtBr),
            "Pedágio à frente, 1,50 reais"
        );
        assert_eq!(said(2.05, "USD", Locale::En), "Toll ahead, 2.05 dollars");
        assert_eq!(said(1.0, "EUR", Locale::Es), "Peaje más adelante, 1 euro");
    }

    #[test]
    fn what_is_no_price_is_not_said() {
        for amount in [0.0, -1.0, f64::NAN, f64::INFINITY, 2_000_000.0, 0.001] {
            assert_eq!(SpokenPrice::new(amount, "EUR"), None, "{amount}");
        }
        assert_eq!(SpokenPrice::new(3.0, "XXX"), None);
    }
}
