//! The encoded polyline format used by routing engines (precision 5 or 6 in practice).

use crate::{GeoError, LatLng};

/// Decodes an encoded polyline.
///
/// # Errors
/// [`GeoError::InvalidPrecision`], [`GeoError::MalformedPolyline`] for bad input, and
/// [`GeoError::InvalidCoordinate`] when a decoded point is outside the valid ranges.
pub fn decode(encoded: &str, precision: u8) -> Result<Vec<LatLng>, GeoError> {
    let mut points = Vec::with_capacity(encoded.len() / 4);
    decode_onto(&mut points, encoded, precision, usize::MAX)?;
    Ok(points)
}

/// Decodes an encoded polyline onto the end of `points`, which may hold `most` points at the
/// end. With an error `points` keeps those read before it.
///
/// # Errors
/// Those of [`decode`], and [`GeoError::TooManyPoints`] for more than `most`.
pub fn decode_onto(
    points: &mut Vec<LatLng>,
    encoded: &str,
    precision: u8,
    most: usize,
) -> Result<(), GeoError> {
    let factor = factor(precision)?;
    let mut bytes = encoded.bytes().enumerate();
    let (mut lat, mut lng) = (0_i64, 0_i64);
    while let Some(d_lat) = next_value(&mut bytes, encoded.len(), true)? {
        let d_lng = next_value(&mut bytes, encoded.len(), false)?
            .ok_or(GeoError::MalformedPolyline(encoded.len()))?;
        lat = lat
            .checked_add(d_lat)
            .ok_or(GeoError::MalformedPolyline(encoded.len()))?;
        lng = lng
            .checked_add(d_lng)
            .ok_or(GeoError::MalformedPolyline(encoded.len()))?;
        if points.len() >= most {
            return Err(GeoError::TooManyPoints {
                got: points.len().saturating_add(1),
                max: most,
            });
        }
        points.push(LatLng::new(
            to_degrees(lat, factor),
            to_degrees(lng, factor),
        )?);
    }
    Ok(())
}

/// Encodes points as an encoded polyline.
///
/// # Errors
/// [`GeoError::InvalidPrecision`] when `precision` is outside `1..=7`.
pub fn encode(points: &[LatLng], precision: u8) -> Result<String, GeoError> {
    let factor = factor(precision)?;
    let mut out = String::with_capacity(points.len() * 6);
    let (mut previous_lat, mut previous_lng) = (0_i64, 0_i64);
    for point in points {
        let lat = to_units(point.lat(), factor);
        let lng = to_units(point.lng(), factor);
        push_value(&mut out, lat - previous_lat);
        push_value(&mut out, lng - previous_lng);
        previous_lat = lat;
        previous_lng = lng;
    }
    Ok(out)
}

fn factor(precision: u8) -> Result<f64, GeoError> {
    if (1..=7).contains(&precision) {
        Ok(10_f64.powi(i32::from(precision)))
    } else {
        Err(GeoError::InvalidPrecision(precision))
    }
}

/// Reads one signed value. `Ok(None)` means the input ended cleanly before a value started,
/// which is only allowed when `may_end` is set.
fn next_value(
    bytes: &mut impl Iterator<Item = (usize, u8)>,
    length: usize,
    may_end: bool,
) -> Result<Option<i64>, GeoError> {
    let mut result = 0_i64;
    let mut shift = 0_u32;
    loop {
        let Some((position, byte)) = bytes.next() else {
            return if shift == 0 && may_end {
                Ok(None)
            } else {
                Err(GeoError::MalformedPolyline(length))
            };
        };
        let chunk = match byte.checked_sub(63) {
            Some(chunk) if chunk < 64 => i64::from(chunk),
            _ => return Err(GeoError::MalformedPolyline(position)),
        };
        // Ten chunks of five bits already exceed any coordinate at precision 7.
        if shift > 45 {
            return Err(GeoError::MalformedPolyline(position));
        }
        result |= (chunk & 0x1f) << shift;
        shift += 5;
        if chunk < 0x20 {
            break;
        }
    }
    Ok(Some(if result & 1 == 1 {
        !(result >> 1)
    } else {
        result >> 1
    }))
}

fn push_value(out: &mut String, value: i64) {
    let mut remaining = (value << 1) ^ (value >> 63);
    while remaining >= 0x20 {
        out.push(printable((remaining & 0x1f) | 0x20));
        remaining >>= 5;
    }
    out.push(printable(remaining));
}

/// Maps a six-bit chunk to its printable character.
fn printable(chunk: i64) -> char {
    u8::try_from((chunk & 0x3f) + 63).map_or('?', char::from)
}

fn to_degrees(units: i64, factor: f64) -> f64 {
    #[expect(
        clippy::cast_precision_loss,
        reason = "units are bounded by the 50 bit decode limit"
    )]
    let units = units as f64;
    units / factor
}

fn to_units(degrees: f64, factor: f64) -> i64 {
    // A valid coordinate times 1e7 is at most 1.8e9 in magnitude.
    #[expect(
        clippy::cast_possible_truncation,
        reason = "bounded by the coordinate range"
    )]
    let units = (degrees * factor).round() as i64;
    units
}

#[cfg(test)]
mod tests {
    use super::*;
    use proptest::prelude::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn decodes_the_reference_example() {
        // From the format's published description.
        let points = decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@", 5).unwrap();
        assert_eq!(
            points,
            vec![p(38.5, -120.2), p(40.7, -120.95), p(43.252, -126.453)]
        );
    }

    #[test]
    fn encodes_the_reference_example() {
        let points = [p(38.5, -120.2), p(40.7, -120.95), p(43.252, -126.453)];
        assert_eq!(encode(&points, 5).unwrap(), "_p~iF~ps|U_ulLnnqC_mqNvxq`@");
    }

    #[test]
    fn empty_input_is_an_empty_line() {
        assert_eq!(decode("", 6).unwrap(), vec![]);
        assert_eq!(encode(&[], 6).unwrap(), "");
    }

    #[test]
    fn a_line_is_read_onto_another_up_to_a_limit() {
        let mut points = vec![p(1.0, 1.0)];
        let line = encode(&[p(2.0, 2.0), p(3.0, 3.0)], 6).unwrap();
        decode_onto(&mut points, &line, 6, 3).unwrap();
        assert_eq!(points, [p(1.0, 1.0), p(2.0, 2.0), p(3.0, 3.0)]);
        assert_eq!(
            decode_onto(&mut points, &line, 6, 4),
            Err(GeoError::TooManyPoints { got: 5, max: 4 })
        );
    }

    #[test]
    fn rejects_malformed_input() {
        assert_eq!(decode("_p~iF", 5), Err(GeoError::MalformedPolyline(5)));
        assert_eq!(decode("_p~", 5), Err(GeoError::MalformedPolyline(3)));
        assert_eq!(decode("_p~iF ps|U", 5), Err(GeoError::MalformedPolyline(5)));
        assert!(matches!(
            decode("~~~~~~~~~~~~~~~~", 5),
            Err(GeoError::MalformedPolyline(_))
        ));
        assert_eq!(decode("", 0), Err(GeoError::InvalidPrecision(0)));
        assert_eq!(encode(&[], 8), Err(GeoError::InvalidPrecision(8)));
    }

    #[test]
    fn rejects_points_outside_the_globe() {
        // 200 degrees of latitude at precision 5.
        let encoded = {
            let mut out = String::new();
            push_value(&mut out, 20_000_000);
            push_value(&mut out, 0);
            out
        };
        assert!(matches!(
            decode(&encoded, 5),
            Err(GeoError::InvalidCoordinate { .. })
        ));
    }

    proptest! {
        #[test]
        fn round_trips_at_precision_six(
            raw in prop::collection::vec((-90.0..90.0f64, -180.0..180.0f64), 0..50)
        ) {
            let points: Vec<LatLng> = raw.iter().map(|&(lat, lng)| p(lat, lng)).collect();
            let decoded = decode(&encode(&points, 6).unwrap(), 6).unwrap();
            prop_assert_eq!(decoded.len(), points.len());
            for (a, b) in points.iter().zip(&decoded) {
                prop_assert!((a.lat() - b.lat()).abs() <= 5e-7);
                prop_assert!((a.lng() - b.lng()).abs() <= 5e-7);
            }
        }

        #[test]
        fn never_panics_on_arbitrary_text(text in ".{0,64}") {
            let _ = decode(&text, 5);
        }
    }
}
