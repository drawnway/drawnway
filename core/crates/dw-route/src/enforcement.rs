//! The camera kinds beyond the speed camera: red light cameras and the ends of average speed
//! zones, as the roadside files and the map service write them.

use std::collections::HashSet;

use dw_geo::LatLng;
use serde_json::Value;

/// A zone id longer than this is not one.
const MAX_ZONE_ID: usize = 32;

/// Where an average speed zone starts or ends.
#[derive(Debug, Clone, PartialEq)]
pub struct ZoneGate {
    pub position: LatLng,
    /// The average speed allowed, in km/h, when the map says it. Read at the start only.
    pub limit_kph: Option<u16>,
    /// The same on the start and the end of one zone.
    pub id: String,
}

/// The zone id of a roadside file row: 1 to 32 ASCII letters, digits, `-` or `_`.
pub(crate) fn zone_id(field: Option<&str>) -> Option<String> {
    let id = field?.trim();
    let allowed = |byte: u8| byte.is_ascii_alphanumeric() || matches!(byte, b'-' | b'_');
    ((1..=MAX_ZONE_ID).contains(&id.len()) && id.bytes().all(allowed)).then(|| id.to_owned())
}

/// Whether the tags of a camera node say it watches a red light.
pub(crate) fn watches_red_light<'a>(tag: impl Fn(&str) -> Option<&'a str>) -> bool {
    tag("enforcement") == Some("traffic_signals")
        || tag("camera:type") == Some("red_light")
        || tag("speed_camera") == Some("red_light")
}

/// The nodes that are the device of a red light enforcement relation in an answer.
pub(crate) fn red_light_devices(elements: &[Value]) -> HashSet<u64> {
    elements
        .iter()
        .filter(|element| {
            element.pointer("/tags/enforcement").and_then(Value::as_str) == Some("traffic_signals")
        })
        .filter_map(|element| element.get("members")?.as_array())
        .flatten()
        .filter(|member| member.get("role").and_then(Value::as_str) == Some("device"))
        .filter_map(|member| member.get("ref")?.as_u64())
        .collect()
}

#[cfg(test)]
mod tests {
    use dw_geo::Polyline;

    use super::*;
    use crate::{road_points, road_points_in_tiles, road_points_query};

    /// Avenida Paulista, from the museum toward Consolação, in Sao Paulo.
    fn avenue() -> Polyline {
        Polyline::new(vec![
            LatLng::new(-23.561_41, -46.655_88).unwrap(),
            LatLng::new(-23.556_64, -46.662_30).unwrap(),
        ])
        .unwrap()
    }

    #[test]
    fn red_lights_and_zone_ends_are_read_from_a_tile() {
        let tile = b"r,-23.56000,-46.65778,,br\n\
            a,-23.56000,-46.65778,60,br,z-1\n\
            z,-23.55903,-46.65909,,br,z-1\n\
            a,-23.56000,-46.65778,60,br\n\
            a,-23.56000,-46.65778,60,br,not an id\n\
            q,-23.56000,-46.65778,,br,later-kind\n";
        let found = road_points_in_tiles(&[tile.as_slice()], &avenue()).unwrap();
        assert_eq!(found.red_lights.len(), 1);
        assert_eq!(found.cameras, []);
        assert_eq!(found.zone_starts.len(), 1);
        assert_eq!(found.zone_starts[0].limit_kph, Some(60));
        assert_eq!(found.zone_starts[0].id, "z-1");
        assert_eq!(found.zone_ends.len(), 1);
        assert_eq!(found.countries, ["BR"]);
    }

    #[test]
    fn an_id_is_short_and_plain() {
        assert_eq!(zone_id(Some(" A_1-b ")), Some("A_1-b".to_owned()));
        for bad in [
            None,
            Some(""),
            Some("a b"),
            Some(&"x".repeat(MAX_ZONE_ID + 1)),
        ] {
            assert_eq!(zone_id(bad), None, "{bad:?}");
        }
    }

    #[test]
    fn the_map_service_is_asked_for_the_relations_too() {
        let query = road_points_query(&avenue());
        assert!(query.contains(r#"rel(bn.beside:"device")[enforcement=traffic_signals]"#));
    }

    #[test]
    fn a_red_light_camera_is_known_by_its_tags_or_its_relation() {
        let answer = br#"{"elements":[
            {"type":"node","id":1,"lat":-23.56,"lon":-46.65,"tags":{"highway":"speed_camera","enforcement":"traffic_signals"}},
            {"type":"node","id":2,"lat":-23.57,"lon":-46.65,"tags":{"highway":"speed_camera","camera:type":"red_light"}},
            {"type":"node","id":3,"lat":-23.58,"lon":-46.65,"tags":{"highway":"speed_camera"}},
            {"type":"node","id":4,"lat":-23.59,"lon":-46.65,"tags":{"highway":"traffic_signals"}},
            {"type":"node","id":5,"lat":-23.60,"lon":-46.65,"tags":{"highway":"speed_camera","speed_camera":"red_light","maxspeed":"50"}},
            {"type":"node","id":6,"lat":-23.61,"lon":-46.65,"tags":{"highway":"speed_camera"}},
            {"type":"relation","id":9,"tags":{"enforcement":"traffic_signals"},"members":[
                {"type":"node","ref":3,"role":"device"},
                {"type":"node","ref":4,"role":"device"},
                {"type":"node","ref":6,"role":"from"}]}
        ]}"#;
        let found = road_points(answer).unwrap();
        // Nodes 1 to 5 watch a red light. Node 5 checks a speed as well, node 6 only that.
        assert_eq!(found.red_lights.len(), 5);
        assert_eq!(found.cameras.len(), 2);
        assert_eq!(found.signals.len(), 1);
    }
}
