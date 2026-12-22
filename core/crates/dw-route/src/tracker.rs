//! The answers of a Traccar server, the tracker a driver runs for their own vehicle. See
//! <https://www.traccar.org/api-reference/>.

use dw_geo::LatLng;
use serde_json::Value;

use crate::RouteError;
use crate::xml::clean_name;

/// One vehicle's position or a list of devices is far below this.
const MAX_ANSWER_BYTES: usize = 1024 * 1024;
/// Devices are a short list to pick from.
const MAX_DEVICES: usize = 200;
/// Traccar gives speeds in knots.
const KPH_PER_KNOT: f64 = 1.852;
const FULL_TURN_DEG: f64 = 360.0;

/// Where a tracker last said its vehicle was.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TrackedPosition {
    pub position: LatLng,
    /// When the tracker fixed it, in milliseconds since 1970 UTC.
    pub fix_time_ms: i64,
    pub speed_kph: Option<f64>,
    /// Clockwise from north.
    pub course_deg: Option<f64>,
}

/// A device of the tracker account.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrackedDevice {
    pub id: i64,
    pub name: String,
}

/// Reads the answer to `GET /api/positions?deviceId=`. `None` when the server has no position
/// of the device yet.
///
/// # Errors
/// [`RouteError::TooLarge`], [`RouteError::Json`] for broken JSON,
/// [`RouteError::UnknownFormat`] when it is not a list, and [`RouteError::BadPoint`] for a
/// position with no usable place or time.
pub fn tracked_position(bytes: &[u8]) -> Result<Option<TrackedPosition>, RouteError> {
    list(bytes)?.first().map(position).transpose()
}

/// Reads the answer to `GET /api/devices`. An entry with no usable id is left out.
///
/// # Errors
/// [`RouteError::TooLarge`], [`RouteError::Json`] for broken JSON and
/// [`RouteError::UnknownFormat`] when it is not a list.
pub fn tracked_devices(bytes: &[u8]) -> Result<Vec<TrackedDevice>, RouteError> {
    Ok(list(bytes)?
        .iter()
        .filter_map(device)
        .take(MAX_DEVICES)
        .collect())
}

fn list(bytes: &[u8]) -> Result<Vec<Value>, RouteError> {
    if bytes.len() > MAX_ANSWER_BYTES {
        return Err(RouteError::TooLarge {
            size: bytes.len(),
            limit: MAX_ANSWER_BYTES,
        });
    }
    match serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))? {
        Value::Array(entries) => Ok(entries),
        _ => Err(RouteError::UnknownFormat),
    }
}

fn position(entry: &Value) -> Result<TrackedPosition, RouteError> {
    let bad = |attribute| RouteError::BadPoint {
        index: 0,
        attribute,
    };
    let number = |key| entry.get(key).and_then(Value::as_f64);
    let lat = number("latitude").ok_or_else(|| bad("latitude"))?;
    let lng = number("longitude").ok_or_else(|| bad("longitude"))?;
    Ok(TrackedPosition {
        position: LatLng::new(lat, lng).map_err(|_| bad("latitude"))?,
        fix_time_ms: entry
            .get("fixTime")
            .and_then(Value::as_str)
            .and_then(unix_millis)
            .ok_or_else(|| bad("fixTime"))?,
        speed_kph: number("speed")
            .filter(|knots| *knots >= 0.0)
            .map(|knots| knots * KPH_PER_KNOT),
        course_deg: number("course").filter(|degrees| (0.0..=FULL_TURN_DEG).contains(degrees)),
    })
}

fn device(entry: &Value) -> Option<TrackedDevice> {
    let id = entry
        .get("id")
        .and_then(Value::as_i64)
        .filter(|id| *id > 0)?;
    let name = entry
        .get("name")
        .and_then(Value::as_str)
        .and_then(clean_name)
        .unwrap_or_else(|| id.to_string());
    Some(TrackedDevice { id, name })
}

/// The ISO 8601 time Traccar writes, as `2024-05-01T10:20:30.000+00:00`, in milliseconds
/// since 1970 UTC. Read here so the core needs no date library for one field.
fn unix_millis(text: &str) -> Option<i64> {
    let (date, rest) = text.split_once('T')?;
    let (clock, zone) = rest.split_at(rest.find(['Z', '+', '-'])?);
    let mut date = date.split('-');
    let year = digits(date.next()?, 4, 1970..=9999)?;
    let month = digits(date.next()?, 2, 1..=12)?;
    let day = digits(date.next()?, 2, 1..=31)?;
    let (clock, fraction) = clock.split_once('.').unwrap_or((clock, ""));
    let mut parts = clock.split(':');
    let hour = digits(parts.next()?, 2, 0..=23)?;
    let minute = digits(parts.next()?, 2, 0..=59)?;
    let second = digits(parts.next()?, 2, 0..=60)?;
    if date.next().is_some() || parts.next().is_some() {
        return None;
    }
    if !fraction.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    let millis = fraction
        .bytes()
        .chain(std::iter::repeat(b'0'))
        .take(3)
        .fold(0_i64, |sum, byte| sum * 10 + i64::from(byte - b'0'));
    let minutes = (days_since_1970(year, month, day) * 24 + hour) * 60 + minute;
    Some(((minutes - offset_minutes(zone)?) * 60 + second) * 1000 + millis)
}

fn offset_minutes(zone: &str) -> Option<i64> {
    if zone == "Z" {
        return Some(0);
    }
    let (sign, rest) = match zone.strip_prefix('+') {
        Some(rest) => (1, rest),
        None => (-1, zone.strip_prefix('-')?),
    };
    let (hours, minutes) = rest.split_once(':').or_else(|| rest.split_at_checked(2))?;
    Some(sign * (digits(hours, 2, 0..=23)? * 60 + digits(minutes, 2, 0..=59)?))
}

/// Exactly `length` digits making a number within `range`.
fn digits(text: &str, length: usize, range: std::ops::RangeInclusive<i64>) -> Option<i64> {
    if text.len() != length || !text.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    text.parse().ok().filter(|number| range.contains(number))
}

/// Days from 1 January 1970 to a date of the Gregorian calendar. Years are counted from
/// March, which puts the leap day last.
const fn days_since_1970(year: i64, month: i64, day: i64) -> i64 {
    let year = if month <= 2 { year - 1 } else { year };
    let era = year.div_euclid(400);
    let of_era = year - era * 400;
    let of_year = (153 * ((month + 9) % 12) + 2) / 5 + day - 1;
    era * 146_097 + of_era * 365 + of_era / 4 - of_era / 100 + of_year - 719_468
}

#[cfg(test)]
mod tests {
    use super::*;

    const ONE: &[u8] = br#"[{"id":7,"deviceId":3,"latitude":48.8584,"longitude":2.2945,
        "fixTime":"2024-03-01T12:00:00.500+00:00","speed":10.0,"course":90.0}]"#;

    fn answer(latitude: &str, fix_time: &str) -> Vec<u8> {
        format!(r#"[{{"latitude":{latitude},"longitude":2.0,"fixTime":"{fix_time}"}}]"#)
            .into_bytes()
    }

    #[test]
    fn a_position_is_read_with_its_speed_in_kph() {
        let read = tracked_position(ONE).unwrap().unwrap();
        assert_eq!(read.position, LatLng::new(48.8584, 2.2945).unwrap());
        assert_eq!(read.fix_time_ms, 1_709_294_400_500);
        assert!((read.speed_kph.unwrap() - 18.52).abs() < 1e-9);
        assert_eq!(read.course_deg, Some(90.0));
    }

    #[test]
    fn a_time_is_read_in_any_zone() {
        for text in [
            "2024-03-01T12:00:00Z",
            "2024-03-01T09:00:00-03:00",
            "2024-03-01T17:30:00+0530",
        ] {
            assert_eq!(unix_millis(text), Some(1_709_294_400_000), "{text}");
        }
        assert_eq!(unix_millis("1970-01-01T00:00:00Z"), Some(0));
        for text in [
            "",
            "2024-03-01",
            "2024-03-01T12:00:00",
            "2024-13-01T12:00:00Z",
            "2024-03-01T12:00:00.x+00:00",
            "2024-03-01T12:00:00+é1",
        ] {
            assert_eq!(unix_millis(text), None, "{text}");
        }
    }

    #[test]
    fn no_position_yet_is_not_an_error() {
        assert_eq!(tracked_position(b"[]").unwrap(), None);
        assert_eq!(tracked_devices(b"[]").unwrap(), Vec::new());
    }

    #[test]
    fn what_is_not_a_list_is_refused() {
        assert!(matches!(
            tracked_position(b"<html>"),
            Err(RouteError::Json(_))
        ));
        assert!(matches!(
            tracked_devices(b"{}"),
            Err(RouteError::UnknownFormat)
        ));
    }

    #[test]
    fn a_position_off_the_earth_or_with_no_time_is_refused() {
        for bytes in [
            answer("91.0", "2024-03-01T12:00:00Z"),
            answer("null", "2024-03-01T12:00:00Z"),
            answer("1.0", "yesterday"),
        ] {
            assert!(matches!(
                tracked_position(&bytes),
                Err(RouteError::BadPoint { .. })
            ));
        }
    }

    #[test]
    fn an_answer_too_large_is_refused() {
        let bytes = vec![b' '; MAX_ANSWER_BYTES + 1];
        assert!(matches!(
            tracked_position(&bytes),
            Err(RouteError::TooLarge { .. })
        ));
    }

    #[test]
    fn devices_are_listed_and_those_with_no_id_left_out() {
        let read =
            tracked_devices(br#"[{"id":3,"name":"  Car "},{"name":"ghost"},{"id":4,"name":""}]"#)
                .unwrap();
        let names: Vec<_> = read.iter().map(|d| (d.id, d.name.as_str())).collect();
        assert_eq!(names, [(3, "Car"), (4, "4")]);
    }
}
