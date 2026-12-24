//! The lanes at the turns of a road route, as the route service tells them, kept in the route
//! file the app writes. Where the service tells none there are none: nothing is guessed.
//!
//! <https://valhalla.github.io/valhalla/api/route/api-reference/>

use std::fmt::Write as _;
use std::sync::Arc;

use dw_geo::{LatLng, Meters};
use serde_json::Value;

use crate::provider::decode_shape;
use crate::xml::{self, elements};
use crate::{Maneuver, Modifier, Route, is_road_route};

/// A road with more lanes than this at one turn is not one.
const MAX_LANES: usize = 16;
/// Turns of one route that keep their lanes.
const MAX_PLACES: usize = 500;
/// How far along the route the turn of the service may be from the one of the line.
const SAME_TURN_M: f64 = 40.0;
/// How far from the line a kept place may be.
const ON_LINE_M: f64 = 15.0;
/// The element of the route file that keeps the lanes of one turn.
const TAG: &str = "dw-lanes";

/// An arrow painted on a lane.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum LaneArrow {
    Through,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    UTurn,
    MergeLeft,
    MergeRight,
}

/// Each arrow with its bit in the answer of the service.
const ARROWS: [(u16, LaneArrow); 10] = [
    (2, LaneArrow::Through),
    (4, LaneArrow::SharpLeft),
    (8, LaneArrow::Left),
    (16, LaneArrow::SlightLeft),
    (32, LaneArrow::SlightRight),
    (64, LaneArrow::Right),
    (128, LaneArrow::SharpRight),
    (256, LaneArrow::UTurn),
    (512, LaneArrow::MergeLeft),
    (1024, LaneArrow::MergeRight),
];

/// One lane before a turn.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Lane {
    directions: u16,
    /// The arrow to follow from this lane for the turn. None for a lane that does not serve it.
    pub take: Option<LaneArrow>,
    /// The lane needs no further change after the turn.
    pub preferred: bool,
}

impl Lane {
    /// The arrows of the lane, left to right as listed in [`LaneArrow`]. None of them for a
    /// lane with no arrow.
    pub fn arrows(&self) -> impl Iterator<Item = LaneArrow> {
        let directions = self.directions;
        ARROWS
            .into_iter()
            .filter_map(move |(bit, arrow)| (directions & bit != 0).then_some(arrow))
    }

    fn read(directions: u64, take: Option<u64>, preferred: bool) -> Option<Self> {
        let directions = u16::try_from(directions).ok()?;
        let take = take.and_then(|taken| {
            ARROWS
                .into_iter()
                .find_map(|(bit, arrow)| (u64::from(bit) == taken).then_some(arrow))
        });
        Some(Self {
            directions,
            preferred: preferred && take.is_some(),
            take,
        })
    }
}

/// The lanes of one turn, left to right, and where the turn is.
#[derive(Debug, Clone, PartialEq)]
pub struct LanePlace {
    pub position: LatLng,
    pub lanes: Arc<[Lane]>,
}

/// Lanes tell nothing unless some serve the turn.
fn place(position: LatLng, lanes: Vec<Lane>) -> Option<LanePlace> {
    let served = lanes.iter().any(|lane| lane.take.is_some());
    (served && (2..=MAX_LANES).contains(&lanes.len())).then(|| LanePlace {
        position,
        lanes: lanes.into(),
    })
}

fn lane_of(lane: &Value) -> Option<Lane> {
    let number = |key| lane.get(key).and_then(Value::as_u64);
    let active = number("active");
    Lane::read(
        number("directions")?,
        active.or_else(|| number("valid")),
        active.is_some(),
    )
}

/// The lanes of the turns of one route of an answer, in the order they are met. A leg or a
/// turn that cannot be read has none.
pub(crate) fn lanes_of_trip(trip: &Value) -> Vec<LanePlace> {
    let legs = trip.get("legs").and_then(Value::as_array);
    let mut found = Vec::new();
    for leg in legs.into_iter().flatten() {
        let Some(turns) = leg.get("maneuvers").and_then(Value::as_array) else {
            continue;
        };
        if !turns.iter().any(|turn| turn.get("lanes").is_some()) {
            continue;
        }
        let mut shape = Vec::new();
        let encoded = leg.get("shape").and_then(Value::as_str).unwrap_or_default();
        if decode_shape(encoded, &mut shape).is_err() {
            continue;
        }
        found.extend(turns.iter().filter_map(|turn| {
            let at = turn.get("begin_shape_index")?.as_u64()?;
            let position = *shape.get(usize::try_from(at).ok()?)?;
            let lanes = turn.get("lanes")?.as_array()?;
            if lanes.len() > MAX_LANES {
                return None;
            }
            // One unreadable lane would shift the others: the whole turn is left out.
            let lanes: Option<Vec<Lane>> = lanes.iter().map(lane_of).collect();
            place(position, lanes?)
        }));
    }
    found.truncate(MAX_PLACES);
    found
}

/// Adds the lanes to a written route file. Each lane is `directions`, and for one that serves
/// the turn `:bit` with `a` for the preferred and `v` for the others.
pub(crate) fn with_lane_places(mut gpx: String, places: &[LanePlace]) -> String {
    let Some(end) = gpx.rfind("</gpx>").filter(|_| !places.is_empty()) else {
        return gpx;
    };
    let mut kept = String::from("<extensions>");
    for place in places {
        let (lat, lng) = (place.position.lat(), place.position.lng());
        // Writing to a `String` cannot fail, so the results carry nothing.
        let _ = write!(kept, r#"<{TAG} lat="{lat:.7}" lon="{lng:.7}" v=""#);
        for (index, lane) in place.lanes.iter().enumerate() {
            let gap = if index == 0 { "" } else { " " };
            let _ = write!(kept, "{gap}{}", lane.directions);
            let bit = lane
                .take
                .and_then(|take| ARROWS.into_iter().find(|(_, arrow)| *arrow == take));
            if let Some((bit, _)) = bit {
                let state = if lane.preferred { 'a' } else { 'v' };
                let _ = write!(kept, ":{bit}{state}");
            }
        }
        kept.push_str(r#""/>"#);
    }
    kept.push_str("</extensions>\n");
    gpx.insert_str(end, &kept);
    gpx
}

fn kept_lane(text: &str) -> Option<Lane> {
    let (directions, taken) = match text.split_once(':') {
        Some((directions, taken)) => (directions, Some(taken)),
        None => (text, None),
    };
    let preferred = taken.is_some_and(|taken| taken.ends_with('a'));
    let take = match taken {
        Some(taken) => Some(taken.strip_suffix(['a', 'v'])?.parse().ok()?),
        None => None,
    };
    Lane::read(directions.parse().ok()?, take, preferred)
}

/// The lanes a route file the app wrote keeps. Any other file has none.
#[must_use]
pub fn route_lanes(bytes: &[u8]) -> Vec<LanePlace> {
    let marked = || bytes.windows(TAG.len()).any(|part| part == TAG.as_bytes());
    if !is_road_route(bytes) || !marked() {
        return Vec::new();
    }
    xml::with_document(bytes, |document| {
        Ok(elements(document.root_element())
            .filter(|node| node.tag_name().name() == "extensions")
            .flat_map(elements)
            .filter(|node| node.tag_name().name() == TAG)
            .filter_map(|node| {
                let number = |name| node.attribute(name)?.parse::<f64>().ok();
                let position = LatLng::new(number("lat")?, number("lon")?).ok()?;
                let lanes: Option<Vec<Lane>> = node
                    .attribute("v")?
                    .split(' ')
                    .take(MAX_LANES + 1)
                    .map(kept_lane)
                    .collect();
                place(position, lanes?)
            })
            .take(MAX_PLACES)
            .collect())
    })
    .unwrap_or_default()
}

/// Whether an arrow leads to the left, to the right, or to neither.
const fn side_of_arrow(arrow: LaneArrow) -> i8 {
    match arrow {
        LaneArrow::SharpLeft | LaneArrow::Left | LaneArrow::SlightLeft | LaneArrow::UTurn => -1,
        LaneArrow::SharpRight | LaneArrow::Right | LaneArrow::SlightRight => 1,
        LaneArrow::Through | LaneArrow::MergeLeft | LaneArrow::MergeRight => 0,
    }
}

/// Whether the lanes to take do not all lead the other way from the maneuver. The turn of the
/// service and the one found on the line may be two different ones close together.
fn agree(maneuver: &Maneuver, lanes: &[Lane]) -> bool {
    let side = match maneuver.modifier {
        Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => -1,
        Some(Modifier::SharpRight | Modifier::Right | Modifier::SlightRight) => 1,
        // A turn back is made to either side, by the side of the road driven on.
        Some(Modifier::Straight | Modifier::UTurn) | None => return true,
    };
    lanes
        .iter()
        .filter_map(|lane| lane.take)
        .any(|take| side_of_arrow(take) != -side)
}

/// The lanes of a route by how far along it their turns are.
pub(crate) type LanesAlong = Arc<[(f64, Arc<[Lane]>)]>;

impl Route {
    /// The same route with the lanes of its turns. A place off the line has none.
    #[must_use]
    pub fn with_lanes(mut self, places: &[LanePlace]) -> Self {
        let mut along: Vec<(f64, Arc<[Lane]>)> = Vec::new();
        let mut nearby = dw_geo::Nearby::default();
        let mut last = 0.0;
        for place in places {
            self.within(place.position, Meters::new(ON_LINE_M), &mut nearby);
            // The places are in the order driven, so a line that passes twice is followed.
            let hit = nearby
                .hits
                .iter()
                .map(|hit| hit.along.get())
                .filter(|&at| at >= last - SAME_TURN_M)
                .min_by(f64::total_cmp);
            if let Some(at) = hit {
                last = at;
                along.push((at, Arc::clone(&place.lanes)));
            }
        }
        along.sort_by(|a, b| a.0.total_cmp(&b.0));
        self.lanes = along.into();
        self
    }

    /// The lanes to show for a maneuver of this route.
    #[must_use]
    pub fn lanes_for(&self, maneuver: &Maneuver) -> Option<&Arc<[Lane]>> {
        let at = maneuver.at.get();
        let first = self
            .lanes
            .partition_point(|(kept, _)| *kept < at - SAME_TURN_M);
        self.lanes
            .get(first..)?
            .iter()
            .take_while(|(kept, _)| *kept <= at + SAME_TURN_M)
            .min_by(|a, b| (a.0 - at).abs().total_cmp(&(b.0 - at).abs()))
            .map(|(_, lanes)| lanes)
            .filter(|lanes| agree(maneuver, lanes))
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::Polyline;

    use super::*;
    use crate::{DrawnFile, ManeuverKind, RouteOptions, road_choices};

    /// Two legs' worth of answer in one: 0.01 degrees east of the MASP, then north.
    fn answer(lanes: &str) -> String {
        let shape = dw_geo::encode(&[start(), corner(), end()], 6).unwrap();
        format!(
            r#"{{"trip":{{"legs":[{{"shape":"{shape}","maneuvers":[{{"type":1,"begin_shape_index":0}},{{"type":15,"begin_shape_index":1,"lanes":{lanes}}}]}}]}}}}"#
        )
    }

    fn start() -> LatLng {
        LatLng::new(-23.561_4, -46.655_9).unwrap()
    }

    fn corner() -> LatLng {
        LatLng::new(-23.561_4, -46.651_9).unwrap()
    }

    fn end() -> LatLng {
        LatLng::new(-23.558_4, -46.651_9).unwrap()
    }

    fn turn(modifier: Modifier, at: f64) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind: ManeuverKind::Turn,
            modifier: Some(modifier),
            street: None,
        }
    }

    fn opened(lanes: &str) -> (Vec<u8>, Route) {
        let choices =
            road_choices(answer(lanes).as_bytes(), None, &[], RouteOptions::default()).unwrap();
        let gpx = choices[0].gpx.clone().into_bytes();
        let file = DrawnFile::from_bytes(&gpx).unwrap();
        let line: Polyline = file.lines[0].line.clone();
        let route = Route::new(line, Vec::new())
            .unwrap()
            .with_lanes(&route_lanes(&gpx));
        (gpx, route)
    }

    const LANES: &str =
        r#"[{"directions":8,"active":8},{"directions":10,"valid":8},{"directions":66}]"#;

    #[test]
    fn the_lanes_of_a_turn_are_kept_in_the_file_and_found_again_at_the_maneuver() {
        let (gpx, route) = opened(LANES);
        let corner_at = start().distance_to(corner()).get();

        let lanes = route
            .lanes_for(&turn(Modifier::Left, corner_at + 5.0))
            .unwrap();

        assert_eq!(lanes.len(), 3);
        assert_eq!(lanes[0].take, Some(LaneArrow::Left));
        assert!(lanes[0].preferred);
        assert_eq!(
            lanes[1].arrows().collect::<Vec<_>>(),
            [LaneArrow::Through, LaneArrow::Left]
        );
        assert_eq!(
            (lanes[1].take, lanes[1].preferred),
            (Some(LaneArrow::Left), false)
        );
        assert_eq!(lanes[2].take, None);
        // The line itself reads as before.
        assert_eq!(DrawnFile::from_bytes(&gpx).unwrap().waypoints, []);
    }

    #[test]
    fn no_lanes_are_shown_for_another_turn_or_one_that_leads_the_other_way() {
        let (_, route) = opened(LANES);
        let corner_at = start().distance_to(corner()).get();

        assert!(
            route
                .lanes_for(&turn(Modifier::Left, corner_at - 100.0))
                .is_none()
        );
        assert!(route.lanes_for(&turn(Modifier::Right, corner_at)).is_none());
    }

    #[test]
    fn an_answer_with_no_usable_lanes_keeps_none() {
        let none_serves = r#"[{"directions":8},{"directions":2}]"#;
        let one_lane = r#"[{"directions":8,"active":8}]"#;
        let unreadable = r#"[{"directions":8,"active":8},{"directions":99999}]"#;
        for lanes in [none_serves, one_lane, unreadable, "[]"] {
            let (gpx, _) = opened(lanes);
            assert_eq!(route_lanes(&gpx), [], "{lanes}");
        }
        // A file somebody else wrote is not believed.
        let (gpx, _) = opened(LANES);
        let foreign = String::from_utf8(gpx)
            .unwrap()
            .replace("Drawnway road", "Other");
        assert_eq!(route_lanes(foreign.as_bytes()), []);
    }
}
