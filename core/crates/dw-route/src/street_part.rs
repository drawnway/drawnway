//! A part of a street: the line of the street between two points on it, and where its house
//! numbers are, so that the part can be given as "from 100 to 900".
//!
//! Both come from one answer of the map service. A street is many short ways there, often two
//! carriageways side by side, so its line is found as the shortest way along them.

use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap};

use dw_geo::{Area, LatLng, Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::avoid_street::same_name;
use crate::house_number::{is_house, leading_number};
use crate::refused::{MAX_STRETCH_POINTS, RefusedStreet};
use crate::xml::{check_size, clean_name};

/// How far around the driver's point the street is asked for.
const REACH_M: f64 = 15_000.0;
/// The most ways and the most houses asked for and read.
const MAX_WAYS: usize = 500;
const MAX_HOUSES: usize = 3_000;
const MAX_WAY_POINTS: usize = 2_000;
/// The most points of all ways together.
const MAX_POINTS: usize = 50_000;

/// Ways of the name whose ends are this close are one street. A square or a wide junction
/// can part it.
const ONE_STREET_GAP_M: f64 = 200.0;
/// A house further than this from the street has the address of another one.
const HOUSE_REACH_M: f64 = 150.0;
/// A point further than this from the street is not on it.
const ON_STREET_M: f64 = 150.0;
/// The other carriageway is this far away at most, and no line this near is another one.
pub(crate) const OTHER_SIDE_M: f64 = 60.0;
pub(crate) const SAME_LINE_M: f64 = 5.0;
/// The distance between the points told of the other carriageway, and the most of them.
pub(crate) const OTHER_SIDE_STEP_M: f64 = 80.0;
pub(crate) const MAX_OTHER_SIDE: usize = 25;
/// Going over to another way where they do not meet, or driving one against its direction, is
/// this much longer than it is.
const RELUCTANCE: f64 = 3.0;
const TOLERANCE_M: f64 = 2.0;
/// How often the tolerance is doubled for a part with too many bends: up to 128 m.
const COARSER_TIMES: usize = 7;

/// Fewer different numbers than this say too little of where a number is.
const MIN_NUMBERS: usize = 5;
/// A number this many times the one that three in four are below is a mistake in the map: a
/// telephone number, or a postcode.
const OUTLIER_TIMES: u32 = 10;

/// A house number of a street, and where the house is.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HouseNumber {
    pub number: u32,
    pub at: LatLng,
}

/// Where a house number is on its street.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HousePlace {
    pub at: LatLng,
    /// The map has that very house. When not, the place is worked out from the others.
    pub is_known: bool,
}

/// What the map knows of one street.
#[derive(Debug, Clone, PartialEq)]
pub struct StreetMap {
    ways: Vec<Way>,
    /// By number, each one once.
    numbers: Vec<HouseNumber>,
    /// The numbers as the map writes them, for those that are more than digits: "12A".
    written: Vec<(String, LatLng)>,
}

#[derive(Debug, Clone, PartialEq)]
struct Way {
    line: Polyline,
    /// Driven only the way it is drawn.
    forward_only: bool,
    around: Area,
}

/// The query for the street called `name` near `near`: its ways, and the houses with an address
/// on it. Absent for a name that is none.
#[must_use]
pub fn street_query(name: &str, near: LatLng) -> Option<String> {
    // Control characters are gone from a clean name, which leaves these two to be marked.
    let name = clean_name(name)?.replace('\\', r"\\").replace('"', r#"\""#);
    let around = format!("(around:{REACH_M:.0},{:.5},{:.5})", near.lat(), near.lng());
    Some(format!(
        concat!(
            r#"[out:json][timeout:25];way[highway]["name"="{name}"]{around};"#,
            r#"out geom {ways};nwr["addr:housenumber"]["addr:street"="{name}"]{around};"#,
            "out center {houses};"
        ),
        name = name,
        around = around,
        ways = MAX_WAYS,
        houses = MAX_HOUSES,
    ))
}

/// Reads the answer to [`street_query`] for the same name and point. Absent when the map has no
/// such street there.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not a whole
/// answer of the map service, and the size errors of any file.
pub fn street_map(
    answer: &[u8],
    name: &str,
    near: LatLng,
) -> Result<Option<StreetMap>, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    // The service says in a remark that it gave up part way.
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    let elements = answer
        .get("elements")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let mut room = MAX_POINTS;
    let ways: Vec<Way> = elements
        .iter()
        .filter_map(|element| read_way(element, name))
        .take(MAX_WAYS)
        .take_while(|way| {
            let points = way.line.points().len();
            let fits = points <= room;
            room = room.saturating_sub(points);
            fits
        })
        .collect();
    let ways = nearest_street(ways, near);
    if ways.is_empty() {
        return Ok(None);
    }
    let (houses, texts): (Vec<_>, Vec<_>) = elements
        .iter()
        .filter_map(|element| read_house(element, name))
        .take(MAX_HOUSES)
        .filter(|(house, _)| away_from(&ways, house.at, HOUSE_REACH_M).is_some())
        .unzip();
    let written = texts
        .into_iter()
        .zip(&houses)
        .filter(|(text, _)| text.bytes().any(|sign| !sign.is_ascii_digit()))
        .map(|(text, house)| (text.to_owned(), house.at))
        .collect();
    Ok(Some(StreetMap {
        ways,
        numbers: plausible(houses),
        written,
    }))
}

fn tag<'a>(element: &'a Value, key: &str) -> Option<&'a str> {
    element.get("tags")?.get(key)?.as_str()
}

fn position(at: &Value) -> Option<LatLng> {
    LatLng::new(at.get("lat")?.as_f64()?, at.get("lon")?.as_f64()?).ok()
}

fn read_way(element: &Value, name: &str) -> Option<Way> {
    tag(element, "highway")?;
    if !same_name(tag(element, "name")?, name) {
        return None;
    }
    let drawn = element.get("geometry")?.as_array()?;
    let mut points: Vec<LatLng> = drawn
        .iter()
        .take(MAX_WAY_POINTS)
        .filter_map(position)
        .collect();
    let direction = tag(element, "oneway");
    if direction == Some("-1") {
        points.reverse();
    }
    let line = Polyline::new(points).ok()?;
    let margin = Meters::new(HOUSE_REACH_M);
    let around = line
        .points()
        .iter()
        .map(|&point| Area::around(point, margin))
        .reduce(Area::joined)?;
    Some(Way {
        line,
        forward_only: matches!(direction, Some("yes" | "1" | "true" | "-1")),
        around,
    })
}

fn read_house<'a>(element: &'a Value, name: &str) -> Option<(HouseNumber, &'a str)> {
    if !same_name(tag(element, "addr:street")?, name) {
        return None;
    }
    // "123", but also "123-A" and "120;122". What does not fit a number is none.
    let text = tag(element, "addr:housenumber")?;
    let number = leading_number(text)?;
    // A node has its position, a building the middle of its outline.
    let at = position(element.get("center").unwrap_or(element))?;
    Some((HouseNumber { number, at }, text))
}

/// The houses by number, without the numbers that cannot be ones.
fn plausible(mut houses: Vec<HouseNumber>) -> Vec<HouseNumber> {
    houses.sort_by_key(|house| house.number);
    houses.dedup_by_key(|house| house.number);
    let usual = houses.get(houses.len().saturating_sub(1) * 3 / 4);
    let most = usual.map_or(0, |house| house.number.saturating_mul(OUTLIER_TIMES));
    houses.retain(|house| house.number <= most);
    houses
}

/// The nearest way to a point no further than `reach`, which is at most [`HOUSE_REACH_M`].
fn away_from(ways: &[Way], point: LatLng, reach: f64) -> Option<f64> {
    ways.iter()
        .filter(|way| way.around.contains(point))
        .map(|way| way.line.project(point).lateral.get().abs())
        .filter(|&away| away <= reach)
        .min_by(f64::total_cmp)
}

/// The ways of the street nearest to a point. A city has several of one name.
fn nearest_street(ways: Vec<Way>, near: LatLng) -> Vec<Way> {
    let mut left: Vec<(f64, Way)> = ways
        .into_iter()
        .map(|way| (way.line.project(near).lateral.get().abs(), way))
        .collect();
    // The nearest last, where it is taken from.
    left.sort_by(|a, b| b.0.total_cmp(&a.0));
    let mut street: Vec<Way> = left.pop().map(|(_, way)| way).into_iter().collect();
    let mut looked_at = 0;
    while let Some(ends) = street.get(looked_at).map(ends_of) {
        looked_at += 1;
        let (joined, others): (Vec<_>, Vec<_>) = left.into_iter().partition(|(_, way)| {
            ends_of(way).iter().any(|end| {
                ends.iter()
                    .any(|other| other.distance_to(*end).get() <= ONE_STREET_GAP_M)
            })
        });
        left = others;
        street.extend(joined.into_iter().map(|(_, way)| way));
    }
    street
}

/// The line with as few points as [`TOLERANCE_M`] allows, or fewer when the list takes no more.
pub(crate) fn short_enough(line: &Polyline) -> Option<Polyline> {
    std::iter::successors(Some(TOLERANCE_M), |tolerance| Some(tolerance * 2.0))
        .take(COARSER_TIMES)
        .map(|tolerance| line.simplified(Meters::new(tolerance)))
        .find(|points| points.len() <= MAX_STRETCH_POINTS)
        .and_then(|points| Polyline::new(points).ok())
}

fn ends_of(way: &Way) -> [LatLng; 2] {
    let end = way.line.length();
    [way.line.point_at(Meters::ZERO), way.line.point_at(end)]
}

impl StreetMap {
    /// The house numbers known of the street, each one once, the lowest first.
    #[must_use]
    pub fn numbers(&self) -> &[HouseNumber] {
        &self.numbers
    }

    /// Whether enough numbers are known to ask for one. The map has none for most streets.
    #[must_use]
    pub const fn has_enough_numbers(&self) -> bool {
        self.numbers.len() >= MIN_NUMBERS
    }

    /// Where a number is: its house, or between the two known around it. Absent past the known
    /// ones, and with too few of them.
    #[must_use]
    pub fn place_of(&self, number: u32) -> Option<LatLng> {
        if !self.has_enough_numbers() {
            return None;
        }
        let next = self.numbers.partition_point(|house| house.number < number);
        let above = self.numbers.get(next)?;
        if above.number == number {
            return Some(above.at);
        }
        let below = self.numbers.get(next.checked_sub(1)?)?;
        let part = f64::from(number - below.number) / f64::from(above.number - below.number);
        Some(below.at.lerp(above.at, part))
    }

    /// Where to look for a number, as well as the map can tell: its house, or on the street
    /// between the two known around it, or by the nearest known one. Absent when none is known.
    #[must_use]
    pub fn house(&self, asked: &str) -> Option<HousePlace> {
        let number = leading_number(asked)?;
        let has_letter = asked.chars().any(char::is_alphabetic);
        if has_letter && let Some((_, at)) = self.written.iter().find(|it| is_house(&it.0, asked)) {
            return Some(HousePlace {
                at: *at,
                is_known: true,
            });
        }
        let next = self.numbers.partition_point(|house| house.number < number);
        let above = self.numbers.get(next);
        if let Some(house) = above.filter(|house| house.number == number) {
            return Some(HousePlace {
                at: house.at,
                // Of "12B" the map may have only "12A", which is next to it.
                is_known: !has_letter,
            });
        }
        let below = next.checked_sub(1).and_then(|last| self.numbers.get(last));
        let at = match (below, above) {
            (Some(below), Some(above)) => {
                let part =
                    f64::from(number - below.number) / f64::from(above.number - below.number);
                below.at.lerp(above.at, part)
            }
            (one, other) => self.past_the_known(number, one.or(other)?),
        };
        Some(HousePlace {
            at: self.on_street(at),
            is_known: false,
        })
    }

    /// About where a number lower or higher than all the known ones is, with `edge` the nearest of
    /// them: as far past it as the numbers known on its other side are apart. A number further
    /// from it than any of those is not guessed at, and is looked for at that last one.
    fn past_the_known(&self, number: u32, edge: &HouseNumber) -> LatLng {
        let beyond = edge.number.abs_diff(number);
        // The nearest one far enough away: next door says little of how the numbers run.
        let other = self
            .numbers
            .iter()
            .filter(|house| house.number.abs_diff(edge.number) >= beyond)
            .min_by_key(|house| house.number.abs_diff(edge.number));
        let Some(other) = other else {
            return edge.at;
        };
        let part = f64::from(beyond) / f64::from(other.number.abs_diff(edge.number));
        let away = Meters::new(edge.at.distance_to(other.at).get() * part);
        edge.at.destination(other.at.bearing_to(edge.at), away)
    }

    /// The point of the street nearest to one. A line between two houses leaves a street that bends.
    fn on_street(&self, point: LatLng) -> LatLng {
        self.ways
            .iter()
            .map(|way| way.line.project(point))
            .min_by(|a, b| a.lateral.get().abs().total_cmp(&b.lateral.get().abs()))
            .map_or(point, |place| place.point)
    }

    /// The part of the street between two points on it, to be refused. With `one_way` it is
    /// refused only when driven from the first to the second. Absent when a point is not on the
    /// street, or no line of it goes from one to the other.
    #[must_use]
    pub fn part(&self, from: LatLng, to: LatLng, one_way: bool) -> Option<RefusedStreet> {
        let line = Streets::of(&self.ways, from, to)?.shortest()?;
        let stretch = short_enough(&Polyline::new(line).ok()?)?;
        let points = if one_way {
            Vec::new()
        } else {
            self.other_side(&stretch)
        };
        Some(RefusedStreet {
            points,
            stretch: Some(stretch),
            one_way,
        })
    }

    /// Points on the other carriageway beside a part of the street.
    fn other_side(&self, stretch: &Polyline) -> Vec<LatLng> {
        let length = stretch.length().get();
        let step = OTHER_SIDE_STEP_M.max(length / 20.0);
        (0..MAX_OTHER_SIDE)
            .scan(step.min(length) / 2.0, |next, _| {
                let at = *next;
                *next += step;
                (at < length).then(|| stretch.point_at(Meters::new(at)))
            })
            .filter_map(|point| {
                self.ways
                    .iter()
                    .filter(|way| way.around.contains(point))
                    .map(|way| way.line.project(point))
                    .filter(|beside| {
                        (SAME_LINE_M..=OTHER_SIDE_M).contains(&beside.lateral.get().abs())
                            && stretch.project(beside.point).lateral.get().abs() > SAME_LINE_M
                    })
                    .min_by(|a, b| a.lateral.get().total_cmp(&b.lateral.get()))
                    .map(|beside| beside.point)
            })
            .collect()
    }
}

/// The ways of a street as corners joined by lengths, with a start and an end on them.
struct Streets {
    corners: Vec<LatLng>,
    /// The corners each one leads to, and how long it is there.
    next: Vec<Vec<(usize, f64)>>,
    known: HashMap<(u64, u64), usize>,
    /// Where the way along the street may start and end, and how far that is from the point.
    starts: Vec<(usize, f64)>,
    ends: Vec<(usize, f64)>,
}

impl Streets {
    fn of(ways: &[Way], from: LatLng, to: LatLng) -> Option<Self> {
        let mut streets = Self {
            corners: Vec::new(),
            next: Vec::new(),
            known: HashMap::new(),
            starts: Vec::new(),
            ends: Vec::new(),
        };
        // Either carriageway will do at both ends, the nearest one best.
        let from_reach = away_from(ways, from, ON_STREET_M)? + OTHER_SIDE_M;
        let to_reach = away_from(ways, to, ON_STREET_M)? + OTHER_SIDE_M;
        for way in ways {
            let on = |point: LatLng, reach: f64| {
                let place = way.line.project(point);
                (place.lateral.get().abs() <= reach).then_some(place)
            };
            let (start, end) = (on(from, from_reach), on(to, to_reach));
            let mut stops: Vec<_> = start.iter().chain(end.iter()).collect();
            stops.sort_by(|a, b| a.along.get().total_cmp(&b.along.get()));
            let mut stops = stops.into_iter().peekable();
            let mut previous = None;
            // A stop goes after the first corner of the segment it is on.
            for (segment, &point) in (0_u32..).zip(way.line.points()) {
                previous = Some(streets.add(previous, point, way.forward_only));
                while let Some(stop) = stops.next_if(|stop| stop.segment <= segment) {
                    previous = Some(streets.add(previous, stop.point, way.forward_only));
                }
            }
            for (place, is_start) in [(start, true), (end, false)] {
                let Some(place) = place else { continue };
                let corner = streets.corner(place.point);
                let away = place.lateral.get().abs() * RELUCTANCE;
                if is_start {
                    streets.starts.push((corner, away));
                } else {
                    streets.ends.push((corner, away));
                }
            }
        }
        streets.bridge(ways);
        Some(streets)
    }

    /// Joins the ends of ways that nearly meet: a square of another name, or the place where
    /// one road becomes two.
    fn bridge(&mut self, ways: &[Way]) {
        let ends: Vec<(usize, LatLng)> = ways
            .iter()
            .flat_map(ends_of)
            .map(|end| (self.corner(end), end))
            .collect();
        for (index, &(one, at)) in ends.iter().enumerate() {
            for &(other, there) in ends.iter().skip(index + 1) {
                let gap = at.distance_to(there).get();
                if one != other && gap <= ONE_STREET_GAP_M {
                    self.join(one, other, gap * RELUCTANCE);
                    self.join(other, one, gap * RELUCTANCE);
                }
            }
        }
    }

    /// The corner at a place. Ways that meet have the very same position there.
    fn corner(&mut self, at: LatLng) -> usize {
        let new = self.corners.len();
        let corner = *self
            .known
            .entry((at.lat().to_bits(), at.lng().to_bits()))
            .or_insert(new);
        if corner == new {
            self.corners.push(at);
            self.next.push(Vec::new());
        }
        corner
    }

    fn add(&mut self, previous: Option<usize>, at: LatLng, one_way: bool) -> usize {
        let corner = self.corner(at);
        if let Some((before, there)) =
            previous.and_then(|before| Some((before, *self.corners.get(before)?)))
        {
            let length = there.distance_to(at).get();
            let back = if one_way { RELUCTANCE } else { 1.0 };
            self.join(before, corner, length);
            self.join(corner, before, length * back);
        }
        corner
    }

    fn join(&mut self, from: usize, to: usize, length: f64) {
        if let Some(next) = self.next.get_mut(from) {
            next.push((to, length));
        }
    }

    /// The corners of the shortest way from the start to the end.
    fn shortest(&self) -> Option<Vec<LatLng>> {
        let mut best = vec![(f64::INFINITY, None); self.corners.len()];
        let mut open = BinaryHeap::new();
        for &(corner, away) in &self.starts {
            reach(&mut best, &mut open, corner, away, None);
        }
        while let Some(Reached { length, corner }) = open.pop() {
            if best.get(corner).is_none_or(|known| length > known.0) {
                continue;
            }
            for &(next, step) in self.next.get(corner)? {
                reach(&mut best, &mut open, next, length + step, Some(corner));
            }
        }
        let (end, total) = self
            .ends
            .iter()
            .filter_map(|&(corner, away)| Some((corner, best.get(corner)?.0 + away)))
            .min_by(|a, b| a.1.total_cmp(&b.1))?;
        if !total.is_finite() {
            return None;
        }
        let mut line = Vec::new();
        let mut at = Some(end);
        while let Some(corner) = at {
            line.push(*self.corners.get(corner)?);
            at = best.get(corner)?.1;
        }
        line.reverse();
        Some(line)
    }
}

/// Takes a way to a corner when it is shorter than the one known.
fn reach(
    best: &mut [(f64, Option<usize>)],
    open: &mut BinaryHeap<Reached>,
    corner: usize,
    length: f64,
    from: Option<usize>,
) {
    if let Some(known) = best.get_mut(corner).filter(|known| length < known.0) {
        *known = (length, from);
        open.push(Reached { length, corner });
    }
}

/// A corner to go on from. The nearest one is the greatest, so that it leaves the heap first.
struct Reached {
    length: f64,
    corner: usize,
}

impl Ord for Reached {
    fn cmp(&self, other: &Self) -> Ordering {
        other
            .length
            .total_cmp(&self.length)
            .then(other.corner.cmp(&self.corner))
    }
}

impl PartialOrd for Reached {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

impl PartialEq for Reached {
    fn eq(&self, other: &Self) -> bool {
        self.cmp(other) == Ordering::Equal
    }
}

impl Eq for Reached {}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Refused, RefusedEntry, RefusedPlace};

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn way(points: &[(f64, f64)], tags: &str) -> String {
        let points: Vec<String> = points
            .iter()
            .map(|(lat, lng)| format!(r#"{{"lat":{lat},"lon":{lng}}}"#))
            .collect();
        format!(
            r#"{{"type":"way","geometry":[{}],"tags":{{"highway":"primary","name":"Long Street"{tags}}}}}"#,
            points.join(",")
        )
    }

    fn house(number: &str, lng: f64) -> String {
        format!(
            r#"{{"type":"node","lat":0.0002,"lon":{lng},"tags":{{"addr:street":"Long Street","addr:housenumber":"{number}"}}}}"#
        )
    }

    fn read(elements: &[String]) -> StreetMap {
        let answer = format!(r#"{{"elements":[{}]}}"#, elements.join(","));
        street_map(answer.as_bytes(), "long street", p(0.0, 0.0))
            .unwrap()
            .unwrap()
    }

    fn line_of(street: &RefusedStreet) -> &Polyline {
        street.stretch.as_ref().unwrap()
    }

    #[test]
    fn a_house_with_a_letter_is_known_only_by_that_letter() {
        let way = r#"{"type":"way","tags":{"highway":"residential","name":"Long Street"},"geometry":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":0.01}]}"#;
        let street = read(&[way.to_owned(), house("12", 0.001), house("12A", 0.002)]);
        let exact = street.house("12-a").unwrap();
        assert!(exact.is_known && (exact.at.lng() - 0.002).abs() < 1e-9);
        assert!(!street.house("12B").unwrap().is_known);
        assert!(street.house("12").unwrap().is_known);
    }

    #[test]
    fn the_query_asks_for_the_ways_and_the_houses_of_one_name() {
        let query = street_query("The \"Old\" Road\\", p(1.0, 2.0)).unwrap();
        assert_eq!(
            query,
            concat!(
                r#"[out:json][timeout:25];way[highway]["name"="The \"Old\" Road\\"]"#,
                "(around:15000,1.00000,2.00000);out geom 500;",
                r#"nwr["addr:housenumber"]["addr:street"="The \"Old\" Road\\"]"#,
                "(around:15000,1.00000,2.00000);out center 3000;"
            )
        );
        assert_eq!(street_query("  ", p(1.0, 2.0)), None);
    }

    #[test]
    fn a_part_runs_along_the_ways_whatever_their_order_and_direction() {
        let street = read(&[
            way(&[(0.0, 0.01), (0.0, 0.02)], ""),
            way(&[(0.0, 0.01), (0.0, 0.0)], ""),
            way(&[(0.0, 0.02), (0.005, 0.02)], ""),
        ]);

        let part = street
            .part(p(0.0001, 0.004), p(0.003, 0.0201), false)
            .unwrap();

        let line = line_of(&part);
        assert!(line.points()[0].distance_to(p(0.0, 0.004)).get() < 1.0);
        assert!(line.points()[2].distance_to(p(0.003, 0.02)).get() < 1.0);
        assert_eq!(line.points().len(), 3);
        assert_eq!(part.points, []);
        // Far from the street there is no part of it.
        assert_eq!(street.part(p(0.05, 0.004), p(0.003, 0.02), false), None);
    }

    #[test]
    fn a_part_in_one_direction_is_on_the_carriageway_of_that_direction() {
        let one_way = r#","oneway":"yes""#;
        let street = read(&[
            way(&[(0.0, 0.0), (0.0, 0.02)], one_way),
            way(&[(0.0002, 0.02), (0.0002, 0.0)], one_way),
        ]);
        let middle = 0.0001;

        let east = street
            .part(p(middle, 0.004), p(middle, 0.008), true)
            .unwrap();
        let west = street
            .part(p(middle, 0.008), p(middle, 0.004), true)
            .unwrap();

        assert!(
            line_of(&east)
                .points()
                .iter()
                .all(|point| point.lat().abs() < 1e-9)
        );
        assert!(
            line_of(&west)
                .points()
                .iter()
                .all(|point| (point.lat() - 0.0002).abs() < 1e-9)
        );
        assert!(east.one_way && east.points.is_empty());
        // Refused both ways, the other carriageway is known too.
        let both = street
            .part(p(middle, 0.004), p(middle, 0.008), false)
            .unwrap();
        assert_ne!(both.points, []);
        assert!(
            both.points
                .iter()
                .all(|point| (point.lat() - 0.0002).abs() < 1e-9)
        );
    }

    #[test]
    fn a_street_parted_by_a_square_is_one_and_another_of_the_name_is_not() {
        let street = read(&[
            way(&[(0.0, 0.0), (0.0, 0.01)], ""),
            way(&[(0.0, 0.011), (0.0, 0.02)], ""),
            way(&[(0.05, 0.0), (0.05, 0.01)], ""),
        ]);
        assert_eq!(street.ways.len(), 2);
        let part = street.part(p(0.0, 0.004), p(0.0, 0.015), false).unwrap();
        assert!((line_of(&part).length().get() - 1_223.0).abs() < 2.0);
    }

    #[test]
    fn numbers_are_found_at_their_houses_and_between_them() {
        let street = read(&[
            way(&[(0.0, 0.0), (0.0, 0.02)], ""),
            house("100", 0.001),
            house("200-A", 0.002),
            house("300;302", 0.003),
            house("500", 0.005),
            house("900", 0.009),
            house("1741504", 0.006),
            house("s/n", 0.007),
            // Of a street of the same name elsewhere.
            house("700", 0.09),
        ]);

        let numbers: Vec<u32> = street.numbers().iter().map(|house| house.number).collect();
        assert_eq!(numbers, [100, 200, 300, 500, 900]);
        assert!(street.has_enough_numbers());
        assert_eq!(street.place_of(500), Some(p(0.0002, 0.005)));
        let between = street.place_of(700).unwrap();
        assert!(between.distance_to(p(0.0002, 0.007)).get() < 1.0);
        assert_eq!(street.place_of(50), None);
        assert_eq!(street.place_of(1_000), None);
    }

    #[test]
    fn a_few_numbers_are_too_few() {
        let street = read(&[
            way(&[(0.0, 0.0), (0.0, 0.02)], ""),
            house("100", 0.001),
            house("900", 0.009),
        ]);
        assert!(!street.has_enough_numbers());
        assert_eq!(street.place_of(100), None);
    }

    #[test]
    fn an_address_is_placed_as_well_as_the_map_can_tell() {
        let corner = [
            way(&[(0.0, 0.0), (0.0, 0.01), (0.01, 0.01)], ""),
            house("100", 0.001),
            house("900", 0.009),
        ];
        let street = read(&corner);
        let known = street.house("100").unwrap();
        assert!(known.is_known);
        assert_eq!(known.at, p(0.0002, 0.001));
        // Between two houses, on the street and not beside it.
        let between = street.house("500").unwrap();
        assert!(!between.is_known);
        assert!(between.at.distance_to(p(0.0, 0.005)).get() < 1.0);
        // Past the last one known the driver is taken as far as that one.
        let past = street.house("2000").unwrap();
        assert!(!past.is_known);
        assert!(past.at.distance_to(p(0.0, 0.009)).get() < 1.0);
        assert_eq!(read(&corner[..1]).house("100"), None);
    }

    #[test]
    fn a_number_below_the_first_known_is_nearer_the_start_of_the_street() {
        let street = read(&[
            way(&[(0.0, 0.0), (0.0, 0.02)], ""),
            house("240", 0.0024),
            house("257", 0.0025),
            house("350", 0.0035),
            house("900", 0.009),
        ]);
        let at = |number| {
            let house = street.house(number).unwrap();
            assert!(!house.is_known);
            (house.at.lng() * 1e5).round()
        };
        assert_eq!(at("156"), 156.0);
        assert_eq!(at("1000"), 1_000.0);
        // Never before the street begins.
        assert_eq!(at("1"), 1.0);
    }

    #[test]
    fn an_answer_cut_short_is_no_street() {
        let near = p(0.0, 0.0);
        assert!(street_map(br#"{"elements":[],"remark":"timeout"}"#, "A", near).is_err());
        assert!(street_map(b"not json", "A", near).is_err());
        assert_eq!(street_map(br#"{"elements":[]}"#, "A", near).unwrap(), None);
    }

    #[test]
    fn a_part_with_more_bends_than_the_list_takes_is_kept_all_the_same() {
        // Bends of 11 m, each far over the tolerance.
        let bends: Vec<(f64, f64)> = (0..3_000)
            .map(|step| (f64::from(step % 2) * 0.0001, f64::from(step) * 0.00004))
            .collect();
        let (west, east) = (&bends[..=1_500], &bends[1_500..]);
        let street = read(&[way(west, ""), way(east, "")]);

        let part = street.part(p(0.0, 0.0), p(0.0, 0.1199), true).unwrap();

        assert!(line_of(&part).points().len() <= MAX_STRETCH_POINTS);
        let entry = RefusedEntry {
            id: 0,
            name: Some("Long Street".to_owned()),
            enabled: true,
            place: RefusedPlace::Street(part),
            hours: None,
        };
        assert!(Refused::new(vec![entry]).is_ok());
    }
}
