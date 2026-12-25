//! Lanes and roads kept for cars with several people, as the map marks them:
//! <https://wiki.openstreetmap.org/wiki/Key:hov>

use dw_geo::{Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::way_match::{along_way, geometry_of};

/// A shorter one is where the route only meets it.
const SHORTEST_M: f64 = 30.0;
/// Roads of the map are cut at every junction: a gap up to this is the same lane going on.
const JOINED_M: f64 = 500.0;
/// The people a car needs, when the map gives a number that can be true.
const PEOPLE: std::ops::RangeInclusive<u8> = 2..=9;

/// A stretch of the route along a carpool lane, or on a road that is one.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CarpoolStretch {
    pub from: Meters,
    pub to: Meters,
    /// The whole road is for them, not one lane of it.
    pub whole: bool,
    /// The fewest people in the car. None where the map does not say.
    pub people: Option<u8>,
}

/// Adds the stretches of the route along `way`, if it has such a lane the way it is driven.
pub(crate) fn carpool_stretches(
    way: &Value,
    line: &Polyline,
    index: &SegmentIndex,
    found: &mut Vec<CarpoolStretch>,
) {
    let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
    let kept = |suffix: &str| -> Option<bool> {
        let lanes = tag(&format!("hov:lanes{suffix}"));
        let any = lanes.is_some_and(|lanes| lanes.split('|').any(|lane| lane == "designated"));
        let all = lanes.is_some_and(|lanes| lanes.split('|').all(|lane| lane == "designated"));
        match tag(&format!("hov{suffix}")) {
            _ if any => Some(all),
            Some("designated") => Some(true),
            Some("lane") => Some(false),
            _ => None,
        }
    };
    let both = kept("");
    let forward = kept(":forward").or(both);
    let backward = kept(":backward").or(both);
    if forward.is_none() && backward.is_none() {
        return;
    }
    let Some(points) = geometry_of(way) else {
        return;
    };
    let people = tag("hov:minimum")
        .and_then(|people| people.parse().ok())
        .filter(|people| PEOPLE.contains(people));
    let one_way = tag("oneway") == Some("yes");
    for stretch in along_way(line, index, &points, SHORTEST_M) {
        let whole = match stretch.forward {
            true => forward,
            false if one_way => continue,
            false => backward,
        };
        if let Some(whole) = whole {
            found.push(CarpoolStretch {
                from: Meters::new(stretch.from),
                to: Meters::new(stretch.to),
                whole,
                people,
            });
        }
    }
}

/// In route order, with the pieces of one lane made one.
pub(crate) fn joined(mut stretches: Vec<CarpoolStretch>) -> Vec<CarpoolStretch> {
    stretches.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut whole: Vec<CarpoolStretch> = Vec::new();
    for next in stretches {
        match whole.last_mut() {
            Some(last)
                if next.from.get() - last.to.get() <= JOINED_M
                    && (last.whole, last.people) == (next.whole, next.people) =>
            {
                last.to = Meters::new(last.to.get().max(next.to.get()));
            }
            _ => whole.push(next),
        }
    }
    whole
}
