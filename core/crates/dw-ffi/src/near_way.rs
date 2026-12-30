//! Which of the places the driver refuses matter for a line, as other languages ask for it.
//!
//! These answer what is near what, so a point that is on no map is left out: it is near nothing.

use dw_geo::LatLng;

use crate::Point;
use crate::avoid_street::StreetStretch;
use crate::refused::{RefusedEntry, RefusedPlace, entry_of, place_of};

/// What the places near a line are looked for.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NearFor {
    /// To tell whether a change of the list changes anything for the line.
    Comparing,
    /// To write down which list the line was made for. Reaches further.
    Writing,
}

impl From<NearFor> for dw_route::NearFor {
    fn from(what_for: NearFor) -> Self {
        match what_for {
            NearFor::Comparing => Self::Comparing,
            NearFor::Writing => Self::Writing,
        }
    }
}

fn on_map(points: Vec<Point>) -> Vec<LatLng> {
    points
        .into_iter()
        .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
        .collect()
}

/// The places in the list, by number, of those that pass `test`.
fn numbers(tests: impl Iterator<Item = bool>) -> Vec<u32> {
    (0..)
        .zip(tests)
        .filter(|&(_, passes)| passes)
        .map(|(at, _)| at)
        .collect()
}

/// Which of `places` are near `line`, or areas it runs in, by their place in the list.
#[uniffi::export]
pub fn refused_near(places: Vec<RefusedPlace>, line: Vec<Point>, what_for: NearFor) -> Vec<u32> {
    let line = on_map(line);
    let near = |place| place_of(place).is_ok_and(|place| place.is_near(&line, what_for.into()));
    numbers(places.into_iter().map(near))
}

/// How far, in meters, the nearest point of each group is from the `way`: the straight line from
/// the start through the stops to the destination. None for a group a route there does not come by.
#[uniffi::export]
pub fn away_from_way(groups: Vec<Vec<Point>>, way: Vec<Point>) -> Vec<Option<f64>> {
    let way = on_map(way);
    let away = |group| dw_route::away_from_way(&on_map(group), &way).map(dw_geo::Meters::get);
    groups.into_iter().map(away).collect()
}

/// The spots one route request avoids: the `own` ones of the plan, then the nearest `kept` ones.
#[uniffi::export]
pub fn spots_to_avoid(own: Vec<Point>, kept: Vec<Point>, way: Vec<Point>) -> Vec<Point> {
    dw_route::spots_to_avoid(&on_map(own), &on_map(kept), &on_map(way))
        .into_iter()
        .map(Point::from)
        .collect()
}

/// Which of `entries` are streets refused whole that one of `places` can be on, by number.
#[uniffi::export]
pub fn streets_that_hold(entries: Vec<RefusedEntry>, places: Vec<Point>) -> Vec<u32> {
    let places = on_map(places);
    let holds = |entry| entry_of(entry).is_ok_and(|entry| entry.can_hold(&places));
    numbers(entries.into_iter().map(holds))
}

/// Which of `entries` are refused streets where a stop or the destination is, by number. `along`
/// is where the routes still run on a street they were asked to stay off.
#[uniffi::export]
pub fn streets_at_ends(
    entries: Vec<RefusedEntry>,
    along: &[StreetStretch],
    places: Vec<Point>,
) -> Vec<u32> {
    let names: Vec<&str> = along
        .iter()
        .filter(|stretch| stretch.ends)
        .map(|stretch| stretch.street.as_str())
        .collect();
    let places = on_map(places);
    let ends = |entry| entry_of(entry).is_ok_and(|entry| entry.is_at_an_end(&names, &places));
    numbers(entries.into_iter().map(ends))
}
