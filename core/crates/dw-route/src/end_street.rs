//! The street a calculated route ends on, kept in the route file the app writes. It tells the
//! way to a point that has no name. It is no name of that point, which the file keeps as it is.

use std::fmt::Write as _;

use serde_json::Value;

use crate::gpx::write_name;
use crate::is_road_route;
use crate::xml::{self, clean_name, elements, name_of};

/// The element of the route file that keeps the street.
const TAG: &str = "dw-end-street";
/// How far before the end the last street with a name may stop, as for a yard or a car park.
const NEAR_END_KM: f64 = 0.15;

/// The street the driver is on at the end of `trip`, or just before it.
pub(crate) fn end_street(trip: &Value) -> Option<String> {
    let steps = trip
        .get("legs")?
        .as_array()?
        .last()?
        .get("maneuvers")?
        .as_array()?;
    let mut past = 0.0;
    for step in steps.iter().rev() {
        let name = step.pointer("/street_names/0").and_then(Value::as_str);
        if let Some(name) = name.and_then(clean_name) {
            return Some(name);
        }
        past += step.get("length").and_then(Value::as_f64).unwrap_or(0.0);
        // A length that is no number says nothing of how near the end this is.
        if past.is_nan() || past > NEAR_END_KM {
            return None;
        }
    }
    None
}

/// Adds the street to a written route file.
pub(crate) fn with_end_street(mut gpx: String, street: Option<&str>) -> String {
    let Some(end) = gpx.rfind("</gpx>").filter(|_| street.is_some()) else {
        return gpx;
    };
    let mut kept = format!("<extensions><{TAG}>");
    write_name(&mut kept, street);
    // Writing to a `String` cannot fail, so the result carries nothing.
    let _ = writeln!(kept, "</{TAG}></extensions>");
    gpx.insert_str(end, &kept);
    gpx
}

/// The street a calculated route the app wrote ends on. Any other file tells none.
#[must_use]
pub fn route_end_street(bytes: &[u8]) -> Option<String> {
    let marked = || bytes.windows(TAG.len()).any(|part| part == TAG.as_bytes());
    if !is_road_route(bytes) || !marked() {
        return None;
    }
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "extensions")
            .flat_map(elements)
            .find(|node| node.tag_name().name() == TAG)
            .and_then(name_of))
    })
    .ok()
    .flatten()
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    const ROAD: &str = r#"<gpx version="1.1" creator="Drawnway road route"></gpx>"#;

    fn ending(steps: &[(Option<&str>, f64)]) -> Option<String> {
        let steps: Vec<Value> = steps
            .iter()
            .map(|(name, length)| match name {
                Some(name) => json!({"street_names": [name, "Other name"], "length": length}),
                None => json!({"length": length}),
            })
            .collect();
        end_street(&json!({"legs": [
            {"maneuvers": [{"street_names": ["Stop Street"], "length": 1.0}]},
            {"maneuvers": steps},
        ]}))
    }

    #[test]
    fn a_route_ends_on_its_last_street_or_in_a_yard_beside_it() {
        let main = (Some("Main Street"), 1.0);
        let arrival = (None, 0.0);
        assert_eq!(ending(&[main, arrival]).as_deref(), Some("Main Street"));
        assert_eq!(
            ending(&[main, (Some("High Street"), 0.02), (None, 0.1), arrival]).as_deref(),
            Some("High Street")
        );
        // Far down a road with no name, the last street is not where it ends.
        assert_eq!(ending(&[main, (None, 0.4), arrival]), None);
        // Nor is the street of an earlier leg, or of an answer that names none.
        assert_eq!(ending(&[arrival]), None);
        assert_eq!(ending(&[]), None);
        assert_eq!(end_street(&json!({})), None);
    }

    #[test]
    fn the_street_is_read_back_from_a_file_of_the_app_alone() {
        let file = with_end_street(ROAD.to_owned(), Some("A & B <\"North\"> Street"));
        assert_eq!(
            route_end_street(file.as_bytes()).as_deref(),
            Some("A & B <\"North\"> Street")
        );
        assert_eq!(with_end_street(ROAD.to_owned(), None), ROAD);
        assert_eq!(route_end_street(ROAD.as_bytes()), None);
        let other = file.replace("Drawnway road route", "Other");
        assert_eq!(route_end_street(other.as_bytes()), None);
        assert_eq!(route_end_street(b"nope"), None);
    }
}
