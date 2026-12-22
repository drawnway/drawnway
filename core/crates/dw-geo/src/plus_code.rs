//! Plus codes (Open Location Code): a place written as a short string such as `8FVC9G8F+6X`.
//!
//! A full code stands alone. A short one, `9G8F+6X`, drops its first digits and means the
//! nearest place of that name to somewhere known, which the caller gives.

use crate::LatLng;
use crate::place_text::PlaceError;

/// The twenty digits of a code, in order of value.
const ALPHABET: &str = "23456789CFGHJMPQRVWX";
const BASE: f64 = 20.0;

/// A full code has this many digits before its `+`.
const DIGITS_BEFORE_PLUS: usize = 8;

/// The first digits come in pairs, one of latitude and one of longitude.
const PAIR_DIGITS: usize = 10;

/// The digits after the pairs each pick a cell of a grid, this many rows by this many columns.
const GRID_ROWS: f64 = 5.0;
const GRID_COLUMNS: u8 = 4;
const MAX_DIGITS: usize = 15;

/// The first pair spans the whole world in steps of this many degrees.
const FIRST_STEP_DEG: f64 = 20.0;
const LAT_SPAN: f64 = 180.0;
const LNG_SPAN: f64 = 360.0;

/// Whether `text` is written like a plus code, right or wrong: only its digits, with a `+`.
pub(crate) fn looks_like(text: &str) -> bool {
    text.contains('+')
        && text
            .chars()
            .all(|c| c == '+' || c == '0' || value(c).is_some())
}

/// The middle of the cell a code names.
pub(crate) fn decode(text: &str, near: Option<LatLng>) -> Result<LatLng, PlaceError> {
    let (before, after) = text.split_once('+').ok_or(PlaceError::NotCoordinates)?;
    let padding = before.chars().rev().take_while(|&c| c == '0').count();
    let digits_before = before.chars().count() - padding;
    let well_formed = !after.contains(['+', '0'])
        && after.chars().count() != 1
        && digits_before % 2 == 0
        && padding % 2 == 0
        && (padding == 0 || after.is_empty());
    if !well_formed {
        return Err(PlaceError::NotCoordinates);
    }
    let mut digits: Vec<u8> = before
        .chars()
        .take(digits_before)
        .chain(after.chars())
        .map(|c| value(c).ok_or(PlaceError::NotCoordinates))
        .collect::<Result<_, _>>()?;
    let dropped = DIGITS_BEFORE_PLUS
        .checked_sub(digits_before + padding)
        .ok_or(PlaceError::NotCoordinates)?;
    if digits.is_empty() || digits.len() + dropped > MAX_DIGITS {
        return Err(PlaceError::NotCoordinates);
    }
    if dropped == 0 {
        return place(cell(&digits)?);
    }
    // A short code: its first digits are those of the place it is near.
    if padding > 0 || dropped == DIGITS_BEFORE_PLUS {
        return Err(PlaceError::NotCoordinates);
    }
    let near = near.ok_or(PlaceError::NeedsPlaceNearby)?;
    let mut full = leading_digits(near, dropped);
    full.append(&mut digits);
    place(nearest(cell(&full)?, near, dropped))
}

/// A cell of the code grid: its south-west corner and its size, in degrees from the south pole
/// and from the 180th meridian.
#[derive(Clone, Copy)]
struct Cell {
    south: f64,
    west: f64,
    height: f64,
    width: f64,
}

fn cell(digits: &[u8]) -> Result<Cell, PlaceError> {
    let mut cell = Cell {
        south: 0.0,
        west: 0.0,
        height: FIRST_STEP_DEG * BASE,
        width: FIRST_STEP_DEG * BASE,
    };
    for (at, &digit) in digits.iter().enumerate() {
        let digit_value = f64::from(digit);
        if at >= PAIR_DIGITS {
            cell.height /= GRID_ROWS;
            cell.width /= f64::from(GRID_COLUMNS);
            cell.south += f64::from(digit / GRID_COLUMNS) * cell.height;
            cell.west += f64::from(digit % GRID_COLUMNS) * cell.width;
        } else if at % 2 == 0 {
            cell.height /= BASE;
            cell.south += digit_value * cell.height;
        } else {
            cell.width /= BASE;
            cell.west += digit_value * cell.width;
        }
    }
    // The first digits can name more world than there is.
    if cell.south >= LAT_SPAN || cell.west >= LNG_SPAN {
        return Err(PlaceError::NotCoordinates);
    }
    Ok(cell)
}

/// The first `count` digits of the code of a place.
fn leading_digits(place: LatLng, count: usize) -> Vec<u8> {
    let mut north = (place.lat() + LAT_SPAN / 2.0).clamp(0.0, LAT_SPAN.next_down());
    let mut east = (place.lng() + LNG_SPAN / 2.0).rem_euclid(LNG_SPAN);
    let mut step = FIRST_STEP_DEG * BASE;
    let mut digits = Vec::with_capacity(count);
    for _ in 0..count / 2 {
        step /= BASE;
        for left in [&mut north, &mut east] {
            let whole = (*left / step).floor().clamp(0.0, BASE - 1.0);
            *left -= whole * step;
            #[expect(
                clippy::cast_possible_truncation,
                clippy::cast_sign_loss,
                reason = "clamped to 0..=19 just above"
            )]
            digits.push(whole as u8);
        }
    }
    digits
}

/// A short code names one cell in every block of the digits it dropped. The cell meant is
/// the one nearest to `near`, which may be in the block next to that of `near`.
fn nearest(found: Cell, near: LatLng, dropped: usize) -> Cell {
    let mut block = FIRST_STEP_DEG * BASE;
    for _ in 0..dropped / 2 {
        block /= BASE;
    }
    let half = block / 2.0;
    let mut cell = found;
    let north = near.lat() + LAT_SPAN / 2.0;
    let middle = cell.south + cell.height / 2.0;
    if north + half < middle && cell.south - block >= 0.0 {
        cell.south -= block;
    } else if north - half > middle && cell.south + block < LAT_SPAN {
        cell.south += block;
    }
    // The east edge of the world is its west edge, as in the digits of `near`.
    let east = (near.lng() + LNG_SPAN / 2.0).rem_euclid(LNG_SPAN);
    let middle = cell.west + cell.width / 2.0;
    if east + half < middle {
        cell.west -= block;
    } else if east - half > middle {
        cell.west += block;
    }
    cell.west = cell.west.rem_euclid(LNG_SPAN);
    cell
}

fn place(cell: Cell) -> Result<LatLng, PlaceError> {
    let lat = (cell.south + cell.height / 2.0).min(LAT_SPAN) - LAT_SPAN / 2.0;
    let lng = cell.west + cell.width / 2.0 - LNG_SPAN / 2.0;
    LatLng::new(lat, lng).map_err(|_| PlaceError::OutOfRange)
}

fn value(digit: char) -> Option<u8> {
    let at = ALPHABET.find(digit.to_ascii_uppercase())?;
    u8::try_from(at).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn close(found: LatLng, lat: f64, lng: f64) {
        assert!(
            (found.lat() - lat).abs() < 1e-9 && (found.lng() - lng).abs() < 1e-9,
            "{found:?} is not {lat}, {lng}"
        );
    }

    #[test]
    fn a_full_code_is_the_middle_of_its_cell() {
        // Worked by hand from the digit values: 8F is 30 north and 0 east, VC adds 17 and 8,
        // 9G adds 0.35 and 0.5, 8F adds 0.015 and 0.0225, 6X adds 0.0005 and 0.002375.
        close(
            decode("8FVC9G8F+6X", None).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
        close(
            decode("8fvc9g8f+6x", None).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
    }

    #[test]
    fn digits_after_the_pairs_stay_inside_the_cell_of_the_pairs() {
        let finer = decode("8FVC9G8F+6XQ", None).unwrap();
        assert!((47.3655..47.365_625).contains(&finer.lat()), "{finer:?}");
        assert!((8.524_875..8.525).contains(&finer.lng()), "{finer:?}");
    }

    #[test]
    fn a_padded_code_is_the_middle_of_a_large_cell() {
        close(decode("8FVC0000+", None).unwrap(), 47.5, 8.5);
        close(decode("8F000000+", None).unwrap(), 40.0, 10.0);
    }

    #[test]
    fn a_short_code_is_the_one_nearest_to_a_known_place() {
        let zurich = at(47.4, 8.6);
        close(
            decode("9G8F+6X", Some(zurich)).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
        close(
            decode("8F+6X", Some(at(47.37, 8.52))).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
        // From the other side of a block edge it is still the same place, not one a degree away.
        close(
            decode("9G8F+6X", Some(at(46.99, 8.3))).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
        // And the nearest of that name is another place for someone a degree to the west.
        close(
            decode("9G8F+6X", Some(at(47.4, 7.6))).unwrap(),
            47.365_562_5,
            7.524_937_5,
        );
        assert_eq!(decode("9G8F+6X", None), Err(PlaceError::NeedsPlaceNearby));
    }

    #[test]
    fn a_short_code_is_looked_for_in_the_block_next_door_too() {
        // 9G8F+6X sits at .3655625 north and .5249375 east in its one degree block,
        // 928F+6X at .0249375 east, X98F+6X at .9655625 north and .3749375 east.
        // Just east of a block edge, the one in the block to the west is nearer.
        close(
            decode("9G8F+6X", Some(at(47.4, 8.01))).unwrap(),
            47.365_562_5,
            7.524_937_5,
        );
        close(
            decode("9G8F+6X", Some(at(47.4, 8.03))).unwrap(),
            47.365_562_5,
            8.524_937_5,
        );
        // Just west of an edge, the one in the block to the east.
        close(
            decode("928F+6X", Some(at(47.4, 8.99))).unwrap(),
            47.365_562_5,
            9.024_937_5,
        );
        // And the same to the south.
        close(
            decode("X98F+6X", Some(at(47.01, 8.6))).unwrap(),
            46.965_562_5,
            8.374_937_5,
        );
    }

    #[test]
    fn a_short_code_is_found_across_the_180th_meridian_and_not_past_a_pole() {
        close(
            decode("928F+6X", Some(at(0.5, 179.99))).unwrap(),
            0.365_562_5,
            -179.975_062_5,
        );
        close(
            decode("928F+6X", Some(at(0.5, 180.0))).unwrap(),
            0.365_562_5,
            -179.975_062_5,
        );
        close(
            decode("9G8F+6X", Some(at(0.5, 180.0))).unwrap(),
            0.365_562_5,
            179.524_937_5,
        );
        close(
            decode("9G8F+6X", Some(at(0.5, -179.99))).unwrap(),
            0.365_562_5,
            179.524_937_5,
        );
        // There is no block beyond a pole to look in.
        close(
            decode("9G8F+6X", Some(at(89.99, 8.6))).unwrap(),
            89.365_562_5,
            8.524_937_5,
        );
        close(
            decode("X98F+6X", Some(at(-89.99, 8.6))).unwrap(),
            -89.034_437_5,
            8.374_937_5,
        );
    }

    #[test]
    fn what_only_looks_like_a_code_is_refused() {
        for text in [
            "+",
            "8FVC9G8F+6",
            "8FVC9G8+6X",
            "8FVC9G8F6X+",
            "8FVC00+",
            "8FVC0000+6X",
            "8F0C9G8F+6X",
            "XX000000+",
            "8FVC9G8F+6XQQQQQQ",
            "8FVC+9G8F+6X",
        ] {
            assert_eq!(
                decode(text, Some(at(0.0, 0.0))),
                Err(PlaceError::NotCoordinates),
                "{text}"
            );
        }
        assert!(looks_like("8FVC9G8F+6X"));
        assert!(!looks_like("1+1"));
        assert!(!looks_like("8FVC9G8F"));
    }
}
