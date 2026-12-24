//! A link as a QR code, for a phone beside this one.

use qrcode::{Color, EcLevel, QrCode};

/// A code with more squares a side than this is too fine for a camera to read off a phone.
const MAX_SIDE: usize = 125;

/// The squares of a QR code, row by row, `true` where dark. The quiet edge is not included.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct QrSquares {
    pub side: u32,
    pub dark: Vec<bool>,
}

/// The QR code of a text. Absent when the text is too long for one that a camera can read.
#[uniffi::export]
#[must_use]
pub fn qr_squares(text: &str) -> Option<QrSquares> {
    let code = QrCode::with_error_correction_level(text, EcLevel::L).ok()?;
    if code.width() > MAX_SIDE {
        return None;
    }
    Some(QrSquares {
        side: u32::try_from(code.width()).ok()?,
        dark: code
            .to_colors()
            .into_iter()
            .map(|square| square == Color::Dark)
            .collect(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_short_text_is_a_square_with_its_three_corners() {
        let code = qr_squares("drawnway://route#1").unwrap();
        let side = usize::try_from(code.side).unwrap();
        assert_eq!(code.dark.len(), side * side);
        for corner in [0, side - 1, side * (side - 1)] {
            assert!(code.dark[corner], "a finder mark starts dark at {corner}");
        }
        assert_eq!(side, 25, "18 letters need the second size");
    }

    #[test]
    fn a_text_too_long_to_scan_has_no_code() {
        assert!(qr_squares(&"a".repeat(1_300)).is_some());
        assert!(qr_squares(&"a".repeat(8_000)).is_none());
        assert!(qr_squares(&"a".repeat(2_500)).is_none());
    }
}
