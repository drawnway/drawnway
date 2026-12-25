//! The doors of the building a place is in, so the last stretch on foot ends at one.

use dw_geo::{LatLng, Polygon};
use serde_json::Value;

use crate::RouteError;
use crate::opening_hours::{elements, position, tag};

/// A door is a corner of the outline of its building, up to rounding.
const ON_OUTLINE_M: f64 = 0.5;
/// A building with more is told by the first ones.
const MAX_DOORS: usize = 20;

/// The doors a visitor may use of the building `at` is inside of, from the answer to
/// [`crate::place_hours_query`]. Only the main ones when the map tells which they are. Empty
/// when `at` is in no mapped building: the door of the one beside it would be a wrong answer.
///
/// # Errors
/// As [`crate::places_open`].
pub fn place_entrances(answer: &[u8], at: LatLng) -> Result<Vec<LatLng>, RouteError> {
    let elements = elements(answer)?;
    // One building can be drawn inside another: the smaller one is the place.
    let Some(building) = elements
        .iter()
        .filter_map(outline)
        .filter(|outline| outline.contains(at))
        .min_by(|a, b| a.perimeter().get().total_cmp(&b.perimeter().get()))
    else {
        return Ok(Vec::new());
    };
    let doors: Vec<(bool, LatLng)> = elements
        .iter()
        .filter_map(|element| {
            let kind = tag(element, "entrance").filter(|kind| for_visitors(kind))?;
            let shut = matches!(tag(element, "access"), Some("no" | "private"));
            let door = position(element).filter(|_| !shut)?;
            building
                .corners()
                .iter()
                .any(|corner| corner.distance_to(door).get() <= ON_OUTLINE_M)
                .then_some((kind == "main", door))
        })
        .collect();
    let has_main = doors.iter().any(|(main, _)| *main);
    Ok(doors
        .into_iter()
        .filter(|(main, _)| *main || !has_main)
        .map(|(_, door)| door)
        .take(MAX_DOORS)
        .collect())
}

fn for_visitors(kind: &str) -> bool {
    !matches!(
        kind,
        "no" | "exit" | "emergency" | "service" | "garage" | "home"
    )
}

fn outline(element: &Value) -> Option<Polygon> {
    tag(element, "building")?;
    let corners = element
        .get("geometry")?
        .as_array()?
        .iter()
        .map(position)
        .collect::<Option<Vec<_>>>()?;
    Polygon::zone(corners).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::place_hours_query;

    /// Two buildings side by side, 110 m wide each, with these nodes.
    fn doors(nodes: &str, lng: f64) -> Vec<f64> {
        let block = |west: f64, east: f64| {
            format!(
                r#"{{"type":"way","tags":{{"building":"yes"}},"geometry":[{{"lat":0.0,"lon":{west}}},{{"lat":0.0,"lon":0.0005}},{{"lat":0.0,"lon":{east}}},{{"lat":0.001,"lon":{east}}},{{"lat":0.001,"lon":{west}}},{{"lat":0.0,"lon":{west}}}]}}"#
            )
        };
        let other = block(0.002, 0.003).replace(r#"{"lat":0.0,"lon":0.0005},"#, "");
        let answer = format!(r#"{{"elements":[{},{other},{nodes}]}}"#, block(0.0, 0.001));
        place_entrances(answer.as_bytes(), LatLng::new(0.0005, lng).unwrap())
            .unwrap()
            .iter()
            .map(|door| door.lng())
            .collect()
    }

    fn node(lng: f64, tags: &str) -> String {
        format!(r#"{{"type":"node","lat":0.0,"lon":{lng},"tags":{{{tags}}}}}"#)
    }

    #[test]
    fn the_doors_are_those_of_the_building_the_place_is_in() {
        let nodes = [
            node(0.0005, r#""entrance":"yes""#),
            node(0.002, r#""entrance":"yes""#),
        ]
        .join(",");
        assert_eq!(doors(&nodes, 0.0004), [0.0005]);
        assert_eq!(doors(&nodes, 0.0025), [0.002]);
        // On the pavement between the two.
        assert_eq!(doors(&nodes, 0.0015), [0.0; 0]);
    }

    #[test]
    fn the_main_door_wins_and_one_a_visitor_cannot_use_is_left_out() {
        let main = [
            node(0.0, r#""entrance":"yes""#),
            node(0.0005, r#""entrance":"main""#),
        ]
        .join(",");
        assert_eq!(doors(&main, 0.0004), [0.0005]);
        let shut = [
            node(0.0, r#""entrance":"emergency""#),
            node(0.0005, r#""entrance":"yes","access":"private""#),
            node(0.001, r#""entrance":"yes""#),
        ]
        .join(",");
        assert_eq!(doors(&shut, 0.0004), [0.001]);
    }

    #[test]
    fn the_question_for_the_hours_brings_the_doors_too() {
        let query = place_hours_query(LatLng::new(0.0, 0.0).unwrap());
        assert!(query.contains("node(around:150,0.00000,0.00000)[entrance]->.doors"));
        assert!(place_entrances(b"[]", LatLng::new(0.0, 0.0).unwrap()).is_err());
    }
}
