//! School zones, where the map has their signs:
//! <https://wiki.openstreetmap.org/wiki/Tag:hazard%3Dschool_zone>

use dw_geo::{Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::way_match::{along_way, geometry_of};

/// A shorter one is where the route only meets it.
const SHORTEST_M: f64 = 30.0;
/// Roads of the map are cut at every junction, and each way of a street is a road of its own.
const JOINED_M: f64 = 100.0;

/// A stretch of the route in a school zone.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SchoolStretch {
    pub from: Meters,
    pub to: Meters,
}

/// Adds the stretches of the route along `way`, if it is signed as a school zone.
pub(crate) fn school_stretches(
    way: &Value,
    line: &Polyline,
    index: &SegmentIndex,
    found: &mut Vec<SchoolStretch>,
) {
    let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
    if tag("hazard") != Some("school_zone") {
        return;
    }
    let Some(points) = geometry_of(way) else {
        return;
    };
    let one_way = tag("oneway") == Some("yes");
    for stretch in along_way(line, index, &points, SHORTEST_M) {
        // Against a one way road is beside it: on another one, such as a service lane.
        if stretch.forward || !one_way {
            found.push(SchoolStretch {
                from: Meters::new(stretch.from),
                to: Meters::new(stretch.to),
            });
        }
    }
}

/// In route order, with the pieces of one zone made one.
pub(crate) fn whole_zones(mut stretches: Vec<SchoolStretch>) -> Vec<SchoolStretch> {
    stretches.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut zones: Vec<SchoolStretch> = Vec::new();
    for next in stretches {
        match zones.last_mut() {
            Some(last) if next.from.get() - last.to.get() <= JOINED_M => {
                last.to = Meters::new(last.to.get().max(next.to.get()));
            }
            _ => zones.push(next),
        }
    }
    zones
}
