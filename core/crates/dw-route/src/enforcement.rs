//! The camera kinds beyond the speed camera: red light cameras and the ends of average speed
//! zones, as the roadside files and the map service write them.

use std::collections::{HashMap, HashSet};

use dw_geo::{Bearing, LatLng};
use serde_json::Value;

/// Two nodes of a relation closer than this do not say which way the road goes between them:
/// a few meters to the side of it would turn the answer around.
const MIN_APPROACH_M: f64 = 20.0;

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

/// The heading of a roadside file row: whole degrees from north, 0 to 359.
pub(crate) fn watched_heading(field: Option<&str>) -> Option<Bearing> {
    let degrees = field?.trim().parse::<u16>().ok()?;
    (degrees < 360).then(|| Bearing::new(f64::from(degrees)))
}

/// A check has a start or two and few devices. More in one relation, or in all those of one
/// device, are left out: an answer from outside must not make the work grow with its square.
const MAX_STARTS: usize = 8;
const MAX_DEVICES: usize = 32;

/// Which way the devices of the enforcement relations of an answer look, by node. It is the
/// way from where the check starts to the device, or to where it ends when the two are too
/// close to tell. The `direction` tag of a camera is not read: it says where the lens points,
/// which may be toward the traffic or along with it.
pub(crate) fn watched_from(elements: &[Value]) -> HashMap<u64, Vec<Bearing>> {
    let places: HashMap<u64, LatLng> = elements
        .iter()
        .filter_map(|element| {
            let lat = element.get("lat")?.as_f64()?;
            let lng = element.get("lon")?.as_f64()?;
            Some((element.get("id")?.as_u64()?, LatLng::new(lat, lng).ok()?))
        })
        .collect();
    let mut ways: HashMap<u64, Vec<Bearing>> = HashMap::new();
    for element in elements {
        let enforced = element.pointer("/tags/enforcement").and_then(Value::as_str);
        if !matches!(enforced, Some("maxspeed" | "traffic_signals")) {
            continue;
        }
        let Some(members) = element.get("members").and_then(Value::as_array) else {
            continue;
        };
        let with_role = move |role: &'static str| {
            members
                .iter()
                .filter(move |member| member.get("role").and_then(Value::as_str) == Some(role))
                .filter_map(|member| member.get("ref")?.as_u64())
        };
        let end = with_role("to").find_map(|id| places.get(&id).copied());
        for device in with_role("device").take(MAX_DEVICES) {
            let Some(&at) = places.get(&device) else {
                continue;
            };
            // One relation may tell of both ways of the road, each with its own start.
            for from in with_role("from")
                .take(MAX_STARTS)
                .filter_map(|id| places.get(&id).copied())
            {
                let toward = [Some(at), end]
                    .into_iter()
                    .flatten()
                    .find(|&to| from.distance_to(to).get() >= MIN_APPROACH_M);
                if let Some(to) = toward {
                    let told = ways.entry(device).or_default();
                    if told.len() < MAX_STARTS {
                        told.push(from.bearing_to(to));
                    }
                }
            }
        }
    }
    ways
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
    fn the_way_a_camera_looks_is_read_from_a_tile_that_says_it() {
        let tile = b"c,-23.56000,-46.65778,60,br,305\n\
            r,-23.55903,-46.65909,,br,400\n\
            c,-23.55950,-46.65843,60,br\n";
        let found = road_points_in_tiles(&[tile.as_slice()], &avenue()).unwrap();
        assert_eq!(found.cameras.len(), 2);
        assert_eq!(found.red_lights.len(), 1);
        let way = |at: LatLng| found.watched_way(at).map(Bearing::degrees);
        assert_eq!(way(found.cameras[0].position), Some(305.0));
        assert_eq!(way(found.cameras[1].position), None);
        assert_eq!(way(found.red_lights[0]), None);
    }

    #[test]
    fn the_way_a_camera_looks_is_read_from_its_relation() {
        // Node 2 is watched northward. Node 3 is watched both ways, so no one way is known.
        let answer = br#"{"elements":[
            {"type":"node","id":2,"lat":-23.56,"lon":-46.65,"tags":{"highway":"speed_camera"}},
            {"type":"node","id":3,"lat":-23.57,"lon":-46.65,"tags":{"highway":"speed_camera","direction":"90"}},
            {"type":"relation","id":8,"tags":{"enforcement":"maxspeed"},"members":[
                {"type":"node","ref":10,"role":"from"},{"type":"node","ref":2,"role":"device"}]},
            {"type":"relation","id":9,"tags":{"enforcement":"maxspeed"},"members":[
                {"type":"node","ref":11,"role":"from"},{"type":"node","ref":3,"role":"device"}]},
            {"type":"relation","id":12,"tags":{"enforcement":"maxspeed"},"members":[
                {"type":"node","ref":13,"role":"from"},{"type":"node","ref":3,"role":"device"}]},
            {"type":"node","id":10,"lat":-23.561,"lon":-46.65},
            {"type":"node","id":11,"lat":-23.571,"lon":-46.65},
            {"type":"node","id":13,"lat":-23.569,"lon":-46.65}
        ]}"#;
        let found = road_points(answer).unwrap();
        assert_eq!(found.cameras.len(), 2);
        let north = found.watched_way(found.cameras[0].position).unwrap();
        assert!(north.difference(Bearing::new(0.0)) < 1.0);
        assert_eq!(found.watched_way(found.cameras[1].position), None);
        assert_eq!(found.red_lights, []);
    }

    #[test]
    fn a_camera_with_a_start_on_each_side_of_it_has_no_one_way() {
        let answer = br#"{"elements":[
            {"type":"node","id":3,"lat":-23.57,"lon":-46.65,"tags":{"highway":"speed_camera"}},
            {"type":"relation","id":9,"tags":{"enforcement":"maxspeed"},"members":[
                {"type":"node","ref":11,"role":"from"},{"type":"node","ref":13,"role":"from"},
                {"type":"node","ref":3,"role":"device"}]},
            {"type":"node","id":11,"lat":-23.571,"lon":-46.65},
            {"type":"node","id":13,"lat":-23.569,"lon":-46.65}
        ]}"#;
        let found = road_points(answer).unwrap();
        assert_eq!(found.watched_way(found.cameras[0].position), None);
    }

    #[test]
    fn a_relation_with_too_many_members_is_read_in_part() {
        let mut elements = vec![r#"{"type":"node","id":0,"lat":-23.57,"lon":-46.65}"#.to_owned()];
        let mut members = Vec::new();
        for id in 1..=100 {
            elements.push(format!(
                r#"{{"type":"node","id":{id},"lat":-23.571,"lon":-46.65}}"#
            ));
            members.push(format!(r#"{{"type":"node","ref":{id},"role":"from"}}"#));
            members.push(r#"{"type":"node","ref":0,"role":"device"}"#.to_owned());
        }
        elements.push(format!(
            r#"{{"type":"relation","id":9,"tags":{{"enforcement":"maxspeed"}},"members":[{}]}}"#,
            members.join(",")
        ));
        let elements: Vec<Value> =
            serde_json::from_str(&format!("[{}]", elements.join(","))).unwrap();
        assert_eq!(watched_from(&elements)[&0].len(), MAX_STARTS);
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
        assert!(
            query
                .contains(r#"rel(bn.beside:"device")[enforcement~"^(maxspeed|traffic_signals)$"]"#)
        );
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
