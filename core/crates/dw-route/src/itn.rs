//! `TomTom` itinerary reader (ITN): one stop per line, as `longitude|latitude|name|kind|`, with
//! the coordinates in hundred-thousandths of a degree.

use dw_geo::LatLng;

use crate::xml::{clean_name, push_line};
use crate::{DrawnFile, NamedPoint, RouteError};

/// Hundred-thousandths of a degree in one degree.
const UNITS_PER_DEGREE: f64 = 100_000.0;
/// An itinerary has a few dozen stops. More lines than this is some other text file.
const MAX_STOPS: usize = 10_000;

/// Reads the stops as one line, in file order, and as named waypoints. The stops of an
/// itinerary are far apart, so the line joins them straight: it is a plan to match to roads,
/// not a recorded path.
///
/// Old devices write the names in a one-byte encoding, so bytes that are not UTF-8 are
/// replaced instead of refused. A file whose lines are not all stops is not an itinerary.
pub(crate) fn read(bytes: &[u8]) -> Result<DrawnFile, RouteError> {
    let text = String::from_utf8_lossy(bytes);
    let mut positions = Vec::new();
    let mut waypoints = Vec::new();
    for line in text.lines().map(str::trim).filter(|line| !line.is_empty()) {
        if positions.len() >= MAX_STOPS {
            return Err(RouteError::UnknownFormat);
        }
        let mut fields = line.split('|');
        let mut degrees = |limit: f64| {
            fields
                .next()
                .and_then(|field| field.trim().parse::<i32>().ok())
                .map(|units| f64::from(units) / UNITS_PER_DEGREE)
                .filter(|value| value.abs() <= limit)
        };
        // Two numbers and a name field, even an empty one. Without that shape this is no
        // itinerary at all, not a bad point in one.
        let (Some(lng), Some(lat), Some(name)) = (degrees(180.0), degrees(90.0), fields.next())
        else {
            return Err(RouteError::UnknownFormat);
        };
        let position = LatLng::new(lat, lng).map_err(RouteError::Geometry)?;
        positions.push(position);
        waypoints.push(NamedPoint {
            name: clean_name(name),
            position,
        });
    }
    if positions.is_empty() {
        return Err(RouteError::UnknownFormat);
    }
    let mut lines = Vec::new();
    push_line(&mut lines, None, positions)?;
    if lines.is_empty() {
        return Err(RouteError::NoLine);
    }
    Ok(DrawnFile { lines, waypoints })
}

#[cfg(test)]
mod tests {
    use proptest::prelude::*;

    use super::*;

    #[test]
    fn reads_the_stops_in_order_with_their_names() {
        let itn = "2000000|1000000|Start|4|\r\n2000000|1000100| Fuel stop |0|\r\n\r\n2000100|1000200||2|\r\n";
        let file = read(itn.as_bytes()).unwrap();
        let points = file.lines[0].line.points();
        assert_eq!(points.len(), 3);
        assert!((points[1].lat() - 10.001).abs() < 1e-9);
        assert!((points[1].lng() - 20.0).abs() < 1e-9);
        let names: Vec<_> = file.waypoints.iter().map(|w| w.name.as_deref()).collect();
        assert_eq!(names, [Some("Start"), Some("Fuel stop"), None]);
    }

    #[test]
    fn a_name_in_an_old_encoding_does_not_refuse_the_file() {
        let mut itn = b"0|0|Caf".to_vec();
        itn.push(0xE9);
        itn.extend_from_slice(b"|4|\n100000|0|End|2|\n");
        assert_eq!(read(&itn).unwrap().lines.len(), 1);
    }

    #[test]
    fn other_text_is_not_an_itinerary() {
        for text in [
            "hello world",
            "1|2",
            "x|y|name|0|",
            "0|0|A|4|\nnot a stop\n",
            "99999999999|0|A|0|",
        ] {
            assert!(
                matches!(read(text.as_bytes()), Err(RouteError::UnknownFormat)),
                "{text}"
            );
        }
    }

    #[test]
    fn one_stop_or_the_same_stop_twice_is_nothing_to_follow() {
        assert!(matches!(read(b"0|0|Only|4|"), Err(RouteError::NoLine)));
        assert!(matches!(
            read(b"0|0|Here|4|\n0|0|Here again|2|"),
            Err(RouteError::NoLine)
        ));
    }

    proptest! {
        #[test]
        fn never_panics_on_arbitrary_bytes(bytes in prop::collection::vec(any::<u8>(), 0..512)) {
            let _ = read(&bytes);
        }

        #[test]
        fn never_panics_on_arbitrary_fields(lng in ".{0,12}", lat in ".{0,12}", name in ".{0,12}") {
            let itn = format!("{lng}|{lat}|{name}|4|\n2000000|1000000|End|2|\n");
            let _ = read(itn.as_bytes());
        }
    }
}
