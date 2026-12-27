//! The house number in an address as a driver types it, apart from the street.

/// Longer runs of digits are postcodes and telephone numbers.
const MAX_DIGITS: usize = 6;
/// A number this long at the end can be a postcode, as in "100 Main Street 10001".
const POSTCODE_DIGITS: usize = 5;
/// What people write before the number.
const MARKERS: [&str; 9] = ["n", "nº", "n°", "nr", "no", "num", "numero", "número", "#"];
/// After a number at the start these say that it is part of a name: "25 de Março".
const OF: [&str; 4] = ["de", "do", "di", "of"];

/// An address typed as one text.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TypedAddress {
    /// All but the number, with what was typed after it, as the city.
    pub street: String,
    /// As it was typed, with its letter: "12A".
    pub number: String,
}

struct Word<'a> {
    text: &'a str,
    /// The number, when it can be the one of a house.
    number: Option<&'a str>,
    /// The street, when it was written in one word with the number, as Chinese is.
    before: &'a str,
}

/// The street and the house number in `text`. A number can also belong to a name, as in "25 de
/// Março", which only the map can tell. Absent when there is no number, or nothing else.
#[must_use]
pub fn typed_address(text: &str) -> Option<TypedAddress> {
    let words: Vec<Word> = text
        .split([' ', '\t', '\n', '\u{a0}', '\u{3000}', ',', '，', ';'])
        .filter(|word| !word.is_empty())
        .map(read_word)
        .collect();
    let at = house_of(&words)?;
    let number = words.get(at)?.number?.to_owned();
    let mut street: Vec<&str> = Vec::new();
    for (index, word) in words.iter().enumerate() {
        let marks_the_number = index + 1 == at && is_marker(word.text);
        // A dash left alone parted the number from what follows it.
        if marks_the_number || word.text.chars().all(|it| matches!(it, '-' | '–' | '—')) {
            continue;
        }
        street.push(if index == at { word.before } else { word.text });
    }
    street.retain(|word| !word.is_empty());
    let named = street
        .iter()
        .any(|word| word.chars().any(char::is_alphabetic));
    named.then(|| TypedAddress {
        street: street.join(" "),
        number,
    })
}

fn is_marker(word: &str) -> bool {
    let word = word.trim_end_matches('.').to_lowercase();
    MARKERS.contains(&word.as_str())
}

fn read_word(text: &str) -> Word<'_> {
    let plain = Word {
        text,
        number: None,
        before: "",
    };
    let bare = text.trim_end_matches('.').trim_start_matches('#');
    let (bare, chinese) = bare
        .strip_suffix(['号', '號'])
        .map_or((bare, false), |rest| (rest, true));
    let before = if chinese {
        bare.trim_end_matches(|letter: char| letter.is_ascii_digit())
    } else {
        ""
    };
    let Some(number) = bare.strip_prefix(before).filter(|it| is_number(it)) else {
        return plain;
    };
    Word {
        text,
        number: Some(number),
        before,
    }
}

/// Digits, with at most one letter after them: "12", "12A", "12-a".
fn is_number(text: &str) -> bool {
    let rest = text.trim_start_matches(|letter: char| letter.is_ascii_digit());
    let digits = text.len() - rest.len();
    let letter = rest.strip_prefix(['-', '/']).unwrap_or(rest);
    (1..=MAX_DIGITS).contains(&digits)
        && !text.starts_with('0')
        && (rest.is_empty() || (letter.len() == 1 && letter.chars().all(char::is_alphabetic)))
}

/// Which of the words is the number of the house: the first one where the number is written
/// before the street, and the last one elsewhere.
fn house_of(words: &[Word]) -> Option<usize> {
    let starts = words.first().is_some_and(|word| word.number.is_some());
    let next = words.get(1).map(|word| word.text.to_lowercase());
    if starts && next.is_some_and(|next| !OF.contains(&next.as_str())) {
        return Some(0);
    }
    let last = |postcodes: bool| {
        words.iter().rposition(|word| {
            word.number
                .is_some_and(|number| postcodes || number.len() < POSTCODE_DIGITS)
        })
    };
    last(false).or_else(|| last(true))
}

/// The number a house number begins with: 12 for "12-A".
#[must_use]
pub fn leading_number(text: &str) -> Option<u32> {
    let text = text.trim_start();
    let end = text
        .find(|letter: char| !letter.is_ascii_digit())
        .unwrap_or(text.len());
    text.get(..end)?
        .parse()
        .ok()
        .filter(|&number: &u32| number > 0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_number_is_told_from_the_street_however_it_is_written() {
        for (text, street, number) in [
            ("Avenida Paulista 1234", "Avenida Paulista", "1234"),
            ("Avenida Paulista, 1234", "Avenida Paulista", "1234"),
            ("Avenida Paulista nº 1234", "Avenida Paulista", "1234"),
            ("Avenida Paulista, n. 1234", "Avenida Paulista", "1234"),
            (
                "Avenida Paulista, 1234 - Bela Vista, São Paulo",
                "Avenida Paulista Bela Vista São Paulo",
                "1234",
            ),
            (
                "Avenida Paulista, 1578, 01310-200",
                "Avenida Paulista 01310-200",
                "1578",
            ),
            ("Rua Augusta 12-A", "Rua Augusta", "12-A"),
            ("25 de Março 100", "25 de Março", "100"),
            ("Rua 25 de Março, 100", "Rua 25 de Março", "100"),
            ("Rua 3, 45", "Rua 3", "45"),
            ("10 Downing Street", "Downing Street", "10"),
            ("100 Main Street 10001", "Main Street 10001", "100"),
            ("Calle Mayor 5 3º B", "Calle Mayor 3º B", "5"),
            ("Camino Real 12345", "Camino Real", "12345"),
            ("中山路123号", "中山路", "123"),
            ("中山路 123 号", "中山路 号", "123"),
        ] {
            let address = typed_address(text).unwrap_or_else(|| panic!("{text}"));
            assert_eq!(
                (address.street.as_str(), address.number.as_str()),
                (street, number),
                "{text}"
            );
        }
    }

    #[test]
    fn a_text_with_no_house_number_has_no_address() {
        for text in [
            "",
            "Avenida Paulista",
            "1234",
            "01310-200",
            "Rua 0",
            "A1",
            "nº 5",
        ] {
            assert_eq!(typed_address(text), None, "{text}");
        }
    }

    #[test]
    fn a_house_number_begins_with_its_number() {
        assert_eq!(leading_number("120;122"), Some(120));
        assert_eq!(leading_number("12-A"), Some(12));
        assert_eq!(leading_number("s/n"), None);
        assert_eq!(leading_number("99999999999"), None);
    }
}
