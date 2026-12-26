//! What the map says of the roads under a line that matching them does not: turns that may not
//! be made, and limits of height, width and weight the vehicle does not meet. Asked of the map in
//! one request: <https://wiki.openstreetmap.org/wiki/Overpass_API/Overpass_QL>
//!
//! A limit the map does not have is not known. It is never taken to mean that the vehicle fits.

use std::collections::HashSet;
use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Nearby, Polyline, SegmentIndex};
use serde_json::Value;

use crate::RouteError;
use crate::check::{MAX_PROBLEMS, MERGE_GAP_M, ProblemKind, RouteProblem};
use crate::conditional::{LocalTime, TimedAccess};
use crate::provider::query_points;
use crate::request::{RouteOptions, VehicleKind, VehicleSize};
use crate::way_match::{Along, ON_WAY_M, along_way, geometry_of};
use crate::xml::{check_size, clean_name};

/// Elements read from one answer, and asked of each of its parts.
const MAX_ELEMENTS: usize = 10_000;
/// The lists [`map_rules_query`] asks for, each of so many at most.
const MAX_LISTS: usize = 9;
/// Members read of one restriction.
const MAX_MEMBERS: usize = 100;
/// Times the line passes one junction that are looked at.
const MAX_PASSES: usize = 100;
/// How far before and after a junction the line is asked which road it is on: far enough to
/// tell the arms of a junction apart, and no farther than the road before it goes.
const SAMPLE_M: f64 = 20.0;
const MIN_SAMPLE_M: f64 = 8.0;
/// A turn is marked this far to either side of its junction.
const TURN_MARGIN_M: f64 = 20.0;
/// A point of a road is a barrier's own when it is this near. The map gives both the same place.
const SAME_POINT_M: f64 = 0.5;
/// A line that goes through a barrier is on its road this far to either side of it.
const THROUGH_M: f64 = 30.0;
/// Nearer than this to a barrier, and along its road, the line goes through it though it turns
/// off right before or after.
const AT_BARRIER_M: f64 = 5.0;
/// Two directions this near are the same way or its opposite.
const ALONG_ROAD_DEG: f64 = 45.0;
/// A barrier across the road is marked this far to either side of it.
const BARRIER_MARGIN_M: f64 = 5.0;
/// A road as wide as the vehicle leaves no room for it.
const NARROW_MARGIN_M: f64 = 0.5;
/// The road under a low bridge can be very short.
const SHORTEST_LIMIT_M: f64 = 5.0;
/// Bridges this close along the line are one, as the two carriageways of a road.
const SAME_BRIDGE_M: f64 = 30.0;
const METRES_PER_FOOT: f64 = 0.304_8;
const METRES_PER_INCH: f64 = 0.025_4;
const TONNES_PER_POUND: f64 = 0.000_453_592;
/// The first field of the kept form. It changes when the form does.
const KEPT_FORM: &str = "dwrules4";
/// The first field of the row of a [`Closure`].
const CLOSURE: &str = "c";
/// Of the row of a turn banned at some hours.
const TIMED_TURN: &str = "t";
/// Of the row of a road that is one way against the line at some hours.
const TIMED_WAY: &str = "o";
/// Of the row of a street that closes at times that cannot be read.
const UNREAD: &str = "u\t";
/// What stands across a road and lets no car through, unless the map says that it does.
const FIXED_BARRIERS: [&str; 5] = ["bollard", "block", "jersey_barrier", "log", "debris"];
/// Stretches closed at some hours that are kept of one line.
const MAX_CLOSURES: usize = 200;
/// A shorter run along a road is where the line only crosses it.
const SHORTEST_CLOSURE_M: f64 = 30.0;
/// How far the kept distances may go past the end of the line, rounded as they are.
const KEPT_SLACK_M: f64 = 1.0;

/// A stretch of the line on a road that is closed at some hours, or a turn banned then.
#[derive(Debug, Clone, PartialEq)]
pub struct Closure {
    kind: ProblemKind,
    from: f64,
    to: f64,
    road: Option<String>,
    hours: TimedAccess,
    /// The hours as the map writes them, to be kept.
    text: String,
}

/// What the map says of a line for one vehicle.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct MapRules {
    /// In route order.
    pub problems: Vec<RouteProblem>,
    /// Turns on the line that are banned at hours that cannot be read.
    pub timed_turns: u32,
    /// In route order.
    pub closures: Vec<Closure>,
    /// The streets of the line that close at times that cannot be read, each once.
    pub unread: Vec<String>,
    /// Bridges over the line with no height in the map.
    pub unmeasured_bridges: u32,
    /// False when the limits were read for a vehicle of another size, or for none.
    pub size_checked: bool,
}

/// The vehicle the limits are held against. Only a car can be large.
pub(crate) fn size_of(options: RouteOptions) -> Option<VehicleSize> {
    options
        .vehicle
        .filter(|_| options.vehicle_kind == VehicleKind::Car)
}

/// What tells one vehicle from another in the kept form.
fn size_key(size: Option<VehicleSize>) -> String {
    size.map_or_else(
        || "-".to_owned(),
        |size| {
            format!(
                "{:.2},{:.2},{:.2}",
                size.height_m(),
                size.width_m(),
                size.weight_t()
            )
        },
    )
}

/// The query for the turn restrictions of the roads along `line`, the hours they close and what
/// stands across them and, for a large vehicle, the limits of size and weight on them and the bridges around them.
#[must_use]
pub fn map_rules_query(line: &Polyline, options: RouteOptions) -> String {
    let (points, tolerance) = query_points(line);
    let reach = ON_WAY_M + tolerance;
    let mut around = String::new();
    for point in &points {
        // Writing to a `String` cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    let mut query = format!(
        "[out:json][timeout:25];way(around:{reach:.0}{around})[highway]->.road;\
         rel(bw.road)[type=restriction];out geom {MAX_ELEMENTS};\
         way.road[~\"^(access|vehicle|motor_vehicle|motorcar|motorcycle|moped|hgv)\
         (:forward|:backward)?:conditional$\"~\"no\"];out tags geom {MAX_ELEMENTS};\
         way.road[\"oneway:conditional\"];out tags geom {MAX_ELEMENTS};\
         node(around:{reach:.0}{around})[barrier]->.any;\
         (node.any[barrier~\"^({fixed})$\"];\
         node.any[~\"^(access|vehicle|motor_vehicle|motorcar|motorcycle|moped|hgv)$\"~\"^no$\"];)->.bar;\
         .bar out body {MAX_ELEMENTS};way(bn.bar)[highway];out tags geom {MAX_ELEMENTS};",
        fixed = FIXED_BARRIERS.join("|")
    );
    if size_of(options).is_some() {
        let _ = write!(
            query,
            "(way.road[maxheight];way.road[\"maxheight:physical\"];way.road[maxwidth];\
             way.road[\"maxwidth:physical\"];way.road[maxweight];way.road[maxweightrating];\
             way.road[\"maxweight:hgv\"];way.road[width~\"^[0-3]([.,][0-9]+)?( ?m)?$\"];);\
             out tags geom {MAX_ELEMENTS};\
             node(around:{reach:.0}{around})[maxheight]->.low;.low out body {MAX_ELEMENTS};\
             way(bn.low)[highway];out tags geom {MAX_ELEMENTS};\
             way(around:{reach:.0}{around})[bridge][bridge!=no];out tags geom {MAX_ELEMENTS};"
        );
    }
    query
}

/// Reads the answer to [`map_rules_query`] for the same line and vehicle.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, and the size errors of any file.
pub fn read_map_rules(
    answer: &[u8],
    line: &Polyline,
    options: RouteOptions,
) -> Result<MapRules, RouteError> {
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
    let mut reading = Reading::of(line, options);
    let mut seen = HashSet::new();
    for element in elements.iter().take(MAX_LISTS * MAX_ELEMENTS) {
        let kind = element.get("type").and_then(Value::as_str);
        let id = element.get("id").and_then(Value::as_u64);
        // A road with a limit that is also a bridge is listed by both parts of the query.
        if seen.insert((kind, id)) {
            reading.take(kind, element);
        }
    }
    reading.barriers(elements);
    Ok(reading.finish())
}

/// The names under which the map tells what holds for this vehicle, the narrowest first.
pub(crate) fn modes(kind: VehicleKind, size: Option<VehicleSize>) -> &'static [&'static str] {
    match kind {
        VehicleKind::Car if size.is_some_and(VehicleSize::is_truck) => {
            &["hgv", "motor_vehicle", "vehicle"]
        }
        VehicleKind::Car => &["motorcar", "motor_vehicle", "vehicle"],
        VehicleKind::Motorcycle => &["motorcycle", "motor_vehicle", "vehicle"],
        VehicleKind::Scooter => &["moped", "motor_vehicle", "vehicle"],
    }
}

struct Reading<'a> {
    line: &'a Polyline,
    index: SegmentIndex,
    modes: &'static [&'static str],
    size: Option<VehicleSize>,
    nearby: Nearby,
    problems: Vec<RouteProblem>,
    timed_turns: u32,
    unread: Vec<String>,
    closures: Vec<Closure>,
    /// The stretches of the line with a height in the map.
    measured: Vec<(f64, f64)>,
    /// Where bridges cross over the line.
    bridges: Vec<f64>,
}

/// A turn restriction that holds for the vehicle.
#[derive(Debug, Clone, Copy)]
struct Rule<'a> {
    /// Only this way may be taken, where the other kind bans this way.
    only: bool,
    /// It holds at some hours only.
    timed: bool,
    /// Those hours, when they are written as a condition.
    condition: Option<&'a str>,
}

fn rule_of<'a>(tags: &'a Value, modes: &[&str]) -> Option<Rule<'a>> {
    let tag = |key: &str| tags.get(key).and_then(Value::as_str);
    let excepted = tag("except").is_some_and(|list| {
        list.split(';')
            .any(|excepted| modes.contains(&excepted.trim()))
    });
    let own = modes
        .iter()
        .find_map(|mode| tag(&format!("restriction:{mode}")));
    // What is excepted is excepted from the rule for all, not from one written for it.
    let general = tag("restriction").filter(|_| !excepted);
    let conditional = modes
        .iter()
        .find_map(|mode| tag(&format!("restriction:{mode}:conditional")))
        .or_else(|| tag("restriction:conditional").filter(|_| !excepted));
    let value = own.or(general).or(conditional)?.trim();
    let only = value.starts_with("only_");
    if !only && !value.starts_with("no_") {
        return None;
    }
    let hours = ["day_on", "day_off", "hour_on", "hour_off", "opening_hours"];
    let timed = own.or(general).is_none() || hours.iter().any(|key| tag(key).is_some());
    let condition = own.or(general).is_none().then_some(value);
    Some(Rule {
        only,
        timed,
        condition,
    })
}

/// The hours a road is closed to the vehicle of `modes` one way along it, and as the map writes
/// them.
pub(crate) fn closing_hours<'a>(
    way: &'a Value,
    modes: &[&str],
    side: &str,
) -> Option<(TimedAccess, &'a str)> {
    let text = hours_text(way, modes, side)?;
    Some((TimedAccess::read(text)?, text))
}

/// The hours that count for the vehicle of `modes` one way along a road, as the map writes them.
fn hours_text<'a>(way: &'a Value, modes: &[&str], side: &str) -> Option<&'a str> {
    let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
    // What is written for this kind of vehicle counts before what is written for all.
    for mode in modes.iter().copied().chain(["access"]) {
        let value = tag(&format!("{mode}:{side}:conditional"))
            .or_else(|| tag(&format!("{mode}:conditional")));
        if value.is_some() || tag(mode).is_some() {
            return value;
        }
    }
    None
}

/// What `oneway:conditional` says of one direction of a road.
#[derive(Default)]
struct Turned {
    /// When it is closed, and the text to keep of that.
    closed: Option<(TimedAccess, String)>,
    /// Whether some rule lets it be driven, against what the road says for the rest of the time.
    opens: bool,
    /// Whether it closes at times that cannot be read.
    unread: bool,
}

/// The times at which a road is one way against each direction of it, the first of the pair being
/// along it: `yes @ (Mo-Fr 07:00-09:00)` closes it backwards then, and `-1 @ ...` forwards. Each
/// opens the other way, and `no @ ...` both: of two that hold together the last written counts.
fn turned_way(value: &str) -> (Turned, Turned) {
    // Hours have the same `;` between them as rules, so a rule goes on up to the next `@`.
    let mut rules: Vec<(&str, String)> = Vec::new();
    for piece in value.split(';') {
        match (piece.split_once('@'), rules.last_mut()) {
            (Some((way, when)), _) => rules.push((way.trim(), when.trim().to_owned())),
            (None, Some((_, when))) if !piece.trim().is_empty() => {
                let _ = write!(when, "; {}", piece.trim());
            }
            _ => {}
        }
    }
    let of = |forward: bool| {
        let mut turned = Turned::default();
        let mut text = String::new();
        for (way, when) in &rules {
            let closes = match *way {
                "-1" | "reverse" => forward,
                "yes" => !forward,
                "no" => false,
                // Such as `reversible`: which way it is open is on a sign.
                _ => {
                    turned.unread = true;
                    return turned;
                }
            };
            turned.opens |= !closes;
            let parted = if text.is_empty() { "" } else { "; " };
            let access = if closes { "no" } else { "yes" };
            let _ = write!(text, "{parted}{access} @ {when}");
        }
        turned.unread = TimedAccess::is_unread(&text);
        turned.closed = TimedAccess::read(&text).map(|hours| (hours, text));
        turned
    };
    (of(true), of(false))
}

/// Whether a barrier has no way through for the vehicle of `modes`.
fn stops_cars(node: &Value, modes: &[&str]) -> bool {
    let tag = |key: &str| node.get("tags")?.get(key)?.as_str();
    let Some(barrier) = tag("barrier") else {
        return false;
    };
    match modes.iter().copied().chain(["access"]).find_map(tag) {
        Some(access) => access == "no",
        // A motorcycle goes between two bollards.
        None => {
            FIXED_BARRIERS.contains(&barrier)
                && !modes
                    .iter()
                    .any(|mode| ["motorcycle", "moped"].contains(mode))
        }
    }
}

fn place_of(node: &Value) -> Option<LatLng> {
    let degrees = |key: &str| node.get(key).and_then(Value::as_f64);
    LatLng::new(degrees("lat")?, degrees("lon")?).ok()
}

/// The hours of `no_left_turn @ (Mo-Fr 07:00-19:00)`, and the text to keep of them.
fn closed_turn(value: &str) -> Option<(TimedAccess, String)> {
    let (turn, when) = value.split_once('@')?;
    // A second rule may be of another turn, which this one is not about.
    let one = !turn.trim().contains(char::is_whitespace) && !when.contains('@');
    let text = one.then(|| format!("no @{when}"))?;
    Some((TimedAccess::read(&text)?, text))
}

/// The roads and junction a restriction is about.
#[derive(Default)]
struct Members {
    from: Vec<(u64, Polyline)>,
    to: Vec<(u64, Polyline)>,
    via_ways: Vec<Polyline>,
    via_node: Option<LatLng>,
}

fn members_of(relation: &Value) -> Option<Members> {
    let mut members = Members::default();
    for member in relation
        .get("members")?
        .as_array()?
        .iter()
        .take(MAX_MEMBERS)
    {
        let role = member.get("role").and_then(Value::as_str)?;
        let way = || Polyline::new(geometry_of(member)?).ok();
        let id = member
            .get("ref")
            .and_then(Value::as_u64)
            .unwrap_or_default();
        match (role, member.get("type").and_then(Value::as_str)?) {
            ("from", "way") => members.from.extend(way().map(|way| (id, way))),
            ("to", "way") => members.to.extend(way().map(|way| (id, way))),
            ("via", "way") => members.via_ways.extend(way()),
            ("via", "node") => {
                let lat = member.get("lat")?.as_f64()?;
                let lng = member.get("lon")?.as_f64()?;
                members.via_node = LatLng::new(lat, lng).ok();
            }
            _ => {}
        }
    }
    let known = !members.from.is_empty()
        && !members.to.is_empty()
        && (members.via_node.is_some() || !members.via_ways.is_empty());
    known.then_some(members)
}

fn is_near<'a>(point: LatLng, mut ways: impl Iterator<Item = &'a Polyline>) -> bool {
    ways.any(|way| way.project(point).lateral.get() <= ON_WAY_M)
}

/// Whether one of `roads` leaves `via` the way `point` lies. Where a wide junction cuts its roads
/// into pieces of a few meters, the pieces of all of them are near the line, and only this tells
/// them apart. For longer roads being near is enough, so a line that cuts the corner still counts.
fn leads(roads: &[(u64, Polyline)], via: LatLng, point: LatLng) -> bool {
    let taken = via.bearing_to(point);
    roads.iter().any(|(_, road)| {
        let ends = road.points().first().zip(road.points().last());
        road.length().get() >= MIN_SAMPLE_M
            || ends.is_some_and(|(&one, &other)| {
                let near_one = via.distance_to(one).get() <= via.distance_to(other).get();
                let (near, far) = if near_one { (one, other) } else { (other, one) };
                near.bearing_to(far).difference(taken) <= ALONG_ROAD_DEG
            })
    })
}

/// The end of a via road that meets one of `roads`.
fn end_beside(via: &[Polyline], roads: &[(u64, Polyline)]) -> Option<LatLng> {
    let ends = via
        .iter()
        .flat_map(|way| [way.points().first(), way.points().last()])
        .flatten()
        .copied();
    let away = |end: LatLng| {
        roads
            .iter()
            .map(|(_, road)| road.project(end).lateral.get())
            .fold(f64::INFINITY, f64::min)
    };
    ends.min_by(|a, b| away(*a).total_cmp(&away(*b)))
}

/// The closures of `ways` along `line`: roads of the map, in the form its service answers in.
pub(crate) fn closures_along<'a>(
    ways: impl Iterator<Item = &'a Value>,
    line: &Polyline,
    options: RouteOptions,
) -> MapRules {
    let mut reading = Reading::of(line, options);
    for way in ways {
        reading.closure(way);
    }
    reading.finish()
}

impl<'a> Reading<'a> {
    fn of(line: &'a Polyline, options: RouteOptions) -> Self {
        let size = size_of(options);
        Self {
            line,
            index: SegmentIndex::build(line),
            modes: modes(options.vehicle_kind, size),
            size,
            nearby: Nearby::default(),
            problems: Vec::new(),
            timed_turns: 0,
            unread: Vec::new(),
            closures: Vec::new(),
            measured: Vec::new(),
            bridges: Vec::new(),
        }
    }
}

impl Reading<'_> {
    fn take(&mut self, kind: Option<&str>, element: &Value) {
        let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
        match kind {
            Some("relation") if tag("type") == Some("restriction") => self.turn(element),
            Some("way") => {
                self.closure(element);
                self.road(element);
            }
            _ => {}
        }
    }

    /// The distances at which the line passes `place`, once for each time.
    fn passes(&mut self, place: LatLng) -> Vec<f64> {
        let reach = Meters::new(ON_WAY_M);
        self.index.find(self.line, place, reach, &mut self.nearby);
        let mut passes: Vec<(f64, f64)> = Vec::new();
        let mut before = f64::NEG_INFINITY;
        for hit in &self.nearby.hits {
            let (along, away) = (hit.along.get(), hit.lateral.get());
            let same_pass = along - before <= ON_WAY_M;
            if let Some(pass) = passes.last_mut().filter(|_| same_pass) {
                if away < pass.1 {
                    *pass = (along, away);
                }
            } else if passes.len() < MAX_PASSES {
                passes.push((along, away));
            } else {
                break;
            }
            before = along;
        }
        passes.into_iter().map(|(along, _)| along).collect()
    }

    fn turn(&mut self, relation: &Value) {
        let Some(rule) = relation
            .get("tags")
            .and_then(|tags| rule_of(tags, self.modes))
        else {
            return;
        };
        let Some(members) = members_of(relation) else {
            return;
        };
        let (entry, exit, through_m) = if let Some(node) = members.via_node {
            (node, node, 0.0)
        } else {
            let (Some(entry), Some(exit)) = (
                end_beside(&members.via_ways, &members.from),
                end_beside(&members.via_ways, &members.to),
            ) else {
                return;
            };
            let through = members.via_ways.iter().map(|way| way.length().get()).sum();
            (entry, exit, through)
        };
        let exits = if members.via_node.is_some() {
            Vec::new()
        } else {
            self.passes(exit)
        };
        for entered in self.passes(entry) {
            let left = if members.via_node.is_some() {
                Some(entered)
            } else {
                // Along the via road and no other way round.
                exits.iter().copied().find(|&left| {
                    let middle = self
                        .line
                        .point_at(Meters::new(f64::midpoint(entered, left)));
                    left >= entered
                        && left - entered <= 1.5 * through_m + 30.0
                        && is_near(middle, members.via_ways.iter())
                })
            };
            let Some(left) = left else {
                continue;
            };
            if self.is_banned(rule, &members, entered, left) {
                let hours = rule.condition.and_then(closed_turn);
                if let Some((hours, text)) = hours
                    && self.closures.len() < MAX_ELEMENTS
                {
                    let length = self.line.length().get();
                    self.closures.push(Closure {
                        kind: ProblemKind::BannedTurn,
                        from: (entered - TURN_MARGIN_M).max(0.0),
                        to: (left + TURN_MARGIN_M).min(length),
                        road: None,
                        hours,
                        text,
                    });
                } else if rule.timed {
                    self.timed_turns = self.timed_turns.saturating_add(1);
                } else {
                    self.add(
                        ProblemKind::BannedTurn,
                        entered - TURN_MARGIN_M,
                        left + TURN_MARGIN_M,
                        None,
                    );
                }
            }
        }
    }

    /// Whether the line, in at `entered` and out at `left`, makes a turn the rule bans.
    fn is_banned(&self, rule: Rule, members: &Members, entered: f64, left: f64) -> bool {
        let longest = members
            .from
            .iter()
            .map(|(_, way)| way.length().get())
            .fold(0.0, f64::max);
        let reach = SAMPLE_M.min(longest).max(MIN_SAMPLE_M);
        let (before, after) = (entered - reach, left + reach);
        if before < 0.0 || after > self.line.length().get() {
            return false;
        }
        let before = self.line.point_at(Meters::new(before));
        let after = self.line.point_at(Meters::new(after));
        let via = self.line.point_at(Meters::new(entered));
        if !is_near(before, members.from.iter().map(|(_, way)| way))
            || !leads(&members.from, via, before)
        {
            return false;
        }
        let took = is_near(after, members.to.iter().map(|(_, way)| way));
        if rule.only {
            return !took;
        }
        // Back along the road it came by is the only turn a rule from a road to itself bans.
        let same = members
            .from
            .iter()
            .any(|(id, _)| members.to.iter().any(|(other, _)| other == id));
        took && (!same || before.distance_to(after).get() <= ON_WAY_M)
    }

    /// The stretches along a road that is closed to this vehicle at some hours.
    fn closure(&mut self, way: &Value) {
        let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
        let hours = |side| closing_hours(way, self.modes, side);
        let (ahead, back) = (hours("forward"), hours("backward"));
        let unread = |side| hours_text(way, self.modes, side).is_some_and(TimedAccess::is_unread);
        let (unread_ahead, unread_back) = (unread("forward"), unread("backward"));
        let (turned_ahead, turned_back) = tag("oneway:conditional")
            .map(turned_way)
            .unwrap_or_default();
        let says = |turned: &Turned| turned.closed.is_some() || turned.unread;
        let closes = ahead.is_some() || back.is_some() || unread_ahead || unread_back;
        if !closes && !says(&turned_ahead) && !says(&turned_back) {
            return;
        }
        let Some(points) = geometry_of(way) else {
            return;
        };
        let one_way = tag("oneway");
        let name = || tag("name").and_then(clean_name);
        for stretch in along_way(self.line, &self.index, &points, SHORTEST_CLOSURE_M) {
            let (turned, hours, unread, against) = if stretch.forward {
                (&turned_ahead, &ahead, unread_ahead, "-1")
            } else {
                (&turned_back, &back, unread_back, "yes")
            };
            if let Some((hours, text)) = &turned.closed {
                self.close(ProblemKind::WrongWay, &stretch, name(), hours, text);
            }
            // Against a one way road is beside it, on another one, unless it opens at some hours.
            let beside = one_way == Some(against) && !turned.opens;
            if (turned.unread || (unread && !beside))
                && let Some(road) = name()
                && !self.unread.contains(&road)
                && self.unread.len() < MAX_CLOSURES
            {
                self.unread.push(road);
            }
            if let Some((hours, text)) = hours
                && !beside
            {
                self.close(ProblemKind::ClosedNow, &stretch, name(), hours, text);
            }
        }
    }

    fn close(
        &mut self,
        kind: ProblemKind,
        stretch: &Along,
        road: Option<String>,
        hours: &TimedAccess,
        text: &str,
    ) {
        if self.closures.len() < MAX_ELEMENTS {
            self.closures.push(Closure {
                kind,
                from: stretch.from,
                to: stretch.to,
                road,
                hours: hours.clone(),
                text: text.to_owned(),
            });
        }
    }

    fn road(&mut self, way: &Value) {
        let Some(size) = self.size else {
            return;
        };
        let Some(points) = geometry_of(way) else {
            return;
        };
        let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
        let least = |keys: &[&str], read: fn(&str) -> Option<f64>| {
            keys.iter()
                .filter_map(|&key| read(tag(key)?))
                .reduce(f64::min)
        };
        let height = least(&["maxheight", "maxheight:physical"], metres);
        let width = least(&["maxwidth", "maxwidth:physical"], metres);
        let road_width = least(&["width"], metres);
        let mut weights = vec!["maxweight", "maxweightrating"];
        if size.is_truck() {
            weights.push("maxweight:hgv");
        }
        let weight = least(&weights, tonnes);
        let low = height.is_some_and(|limit| size.height_m() > limit);
        let narrow = width.is_some_and(|limit| size.width_m() > limit)
            || road_width.is_some_and(|wide| size.width_m() + NARROW_MARGIN_M > wide);
        let weak = weight.is_some_and(|limit| size.weight_t() > limit);
        let bridge = tag("bridge").is_some_and(|bridge| bridge != "no");
        if !(height.is_some() || narrow || weak || bridge) {
            return;
        }
        let driven = along_way(self.line, &self.index, &points, SHORTEST_LIMIT_M);
        if driven.is_empty() {
            if bridge {
                self.crossing(&points);
            }
            return;
        }
        let name = tag("name").and_then(clean_name);
        for run in driven {
            if height.is_some() {
                self.measured.push((run.from, run.to));
            }
            for (holds, kind) in [
                (low, ProblemKind::LowBridge),
                (narrow, ProblemKind::NarrowRoad),
                (weak, ProblemKind::WeakRoad),
            ] {
                if holds {
                    self.add(kind, run.from, run.to, name.clone());
                }
            }
        }
    }

    /// Notes where a bridge the line does not drive on goes over it.
    fn crossing(&mut self, bridge: &[LatLng]) {
        for (&a, &b) in bridge.iter().zip(bridge.iter().skip(1)) {
            let middle = a.lerp(b, 0.5);
            let reach = Meters::new(a.distance_to(b).get() / 2.0 + 1.0);
            self.index.find(self.line, middle, reach, &mut self.nearby);
            let points = self.line.points();
            let over = self.nearby.hits.iter().find(|hit| {
                let at = usize::try_from(hit.segment).unwrap_or(usize::MAX);
                let ends = points.get(at).zip(points.get(at.saturating_add(1)));
                ends.is_some_and(|(&c, &d)| crosses((a, b), (c, d)))
            });
            if let Some(along) = over.map(|hit| hit.along.get())
                && self.bridges.len() < MAX_ELEMENTS
            {
                self.bridges.push(along);
            }
        }
    }

    /// The barriers come before the roads they are on, so they are read after all the rest.
    fn barriers(&mut self, elements: &[Value]) {
        let of = |wanted: &'static str| {
            elements
                .iter()
                .take(MAX_LISTS * MAX_ELEMENTS)
                .filter(move |element| element.get("type").and_then(Value::as_str) == Some(wanted))
        };
        let nodes: Vec<&Value> = of("node").take(MAX_ELEMENTS).collect();
        if nodes.is_empty() {
            return;
        }
        let roads: Vec<Polyline> = of("way")
            .filter_map(|way| Polyline::new(geometry_of(way)?).ok())
            .collect();
        for node in nodes {
            self.barrier(node, &roads);
            self.blocked(node, &roads);
        }
    }

    /// Where the line is driven through a barrier at `place`, by the roads it stands on: the one
    /// of a car park beside the street is not. With its road not known each pass counts.
    fn through(&mut self, place: LatLng, roads: &[Polyline]) -> Vec<f64> {
        let passes = self.passes(place);
        let mut through = Vec::new();
        let mut known = false;
        for road in roads {
            let on = road.project(place);
            if on.lateral.get() > SAME_POINT_M {
                continue;
            }
            known = true;
            let sides = [
                (on.along.get() - THROUGH_M).max(0.0),
                (on.along.get() + THROUGH_M).min(road.length().get()),
            ];
            let sides = sides.map(|side| self.passes(road.point_at(Meters::new(side))));
            let road_way = road.bearing_at(on.along);
            through.extend(passes.iter().copied().filter(|&pass| {
                let near = |side: &Vec<f64>| {
                    (side.iter()).any(|along| (along - pass).abs() <= THROUGH_M + 2.0 * ON_WAY_M)
                };
                let at = Meters::new(pass);
                let apart = self.line.bearing_at(at).difference(road_way).abs();
                let along_it = self.line.point_at(at).distance_to(place).get() <= AT_BARRIER_M
                    && apart.min(180.0 - apart) <= ALONG_ROAD_DEG;
                along_it || sides.iter().all(near)
            }));
        }
        if !known {
            return passes;
        }
        through.sort_by(f64::total_cmp);
        through.dedup();
        through
    }

    /// A barrier that lets no car through is a point on the road itself.
    fn blocked(&mut self, node: &Value, roads: &[Polyline]) {
        if !stops_cars(node, self.modes) {
            return;
        }
        let Some(place) = place_of(node) else {
            return;
        };
        for along in self.through(place, roads) {
            let (from, to) = (along - BARRIER_MARGIN_M, along + BARRIER_MARGIN_M);
            self.add(ProblemKind::NotForCars, from, to, None);
        }
    }

    /// A height barrier is a point on the road itself.
    fn barrier(&mut self, node: &Value, roads: &[Polyline]) {
        let Some(size) = self.size else {
            return;
        };
        let height = node
            .get("tags")
            .and_then(|tags| tags.get("maxheight")?.as_str())
            .and_then(metres);
        let (Some(height), Some(place)) = (height, place_of(node)) else {
            return;
        };
        for along in self.through(place, roads) {
            let (from, to) = (along - BARRIER_MARGIN_M, along + BARRIER_MARGIN_M);
            self.measured.push((from, to));
            if size.height_m() > height {
                self.add(ProblemKind::LowBridge, from, to, None);
            }
        }
    }

    fn add(&mut self, kind: ProblemKind, from: f64, to: f64, road: Option<String>) {
        if self.problems.len() >= MAX_ELEMENTS {
            return;
        }
        let length = self.line.length().get();
        let from = from.max(0.0).min(length);
        let to = to.max(from).min(length);
        self.problems.push(problem(self.line, kind, from, to, road));
    }

    fn finish(mut self) -> MapRules {
        let problems = merged(self.line, self.problems);
        self.closures.sort_by(|a, b| a.from.total_cmp(&b.from));
        let mut closures: Vec<Closure> = Vec::new();
        for next in self.closures {
            match closures.last_mut() {
                // A street is many roads of the map, one after the other.
                Some(held)
                    if held.kind == ProblemKind::ClosedNow
                        && held.kind == next.kind
                        && held.text == next.text
                        && held.road == next.road
                        && next.from - held.to <= MERGE_GAP_M =>
                {
                    held.to = held.to.max(next.to);
                }
                _ => closures.push(next),
            }
        }
        closures.truncate(MAX_CLOSURES);
        self.bridges.sort_by(f64::total_cmp);
        self.bridges.dedup_by(|a, b| *a - *b <= SAME_BRIDGE_M);
        let unmeasured = self.bridges.iter().filter(|&&at| {
            !self
                .measured
                .iter()
                .any(|&(from, to)| (from - SAME_BRIDGE_M..=to + SAME_BRIDGE_M).contains(&at))
        });
        MapRules {
            problems,
            timed_turns: self.timed_turns,
            closures,
            unread: self.unread,
            unmeasured_bridges: u32::try_from(unmeasured.count()).unwrap_or(u32::MAX),
            size_checked: self.size.is_some(),
        }
    }
}

/// In route order, with those of one kind that touch as one.
fn merged(line: &Polyline, mut found: Vec<RouteProblem>) -> Vec<RouteProblem> {
    found.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut problems: Vec<RouteProblem> = Vec::new();
    for next in found {
        let same = problems
            .iter_mut()
            .rev()
            .find(|held| held.kind == next.kind);
        match same {
            Some(held) if next.from.get() - held.to.get() <= MERGE_GAP_M => {
                let to = held.to.get().max(next.to.get());
                let road = held.road.take().or(next.road);
                *held = problem(line, held.kind, held.from.get(), to, road);
            }
            _ => problems.push(next),
        }
    }
    problems.truncate(MAX_PROBLEMS);
    problems
}

fn problem(
    line: &Polyline,
    kind: ProblemKind,
    from: f64,
    to: f64,
    road: Option<String>,
) -> RouteProblem {
    RouteProblem {
        kind,
        from: Meters::new(from),
        to: Meters::new(to),
        at: line.point_at(Meters::new(f64::midpoint(from, to))),
        road,
        refused: None,
    }
}

/// Whether two short segments cross. Over a few hundred meters the degrees are flat enough.
fn crosses((a, b): (LatLng, LatLng), (c, d): (LatLng, LatLng)) -> bool {
    let side = |from: LatLng, to: LatLng, point: LatLng| {
        (to.lng() - from.lng()) * (point.lat() - from.lat())
            - (to.lat() - from.lat()) * (point.lng() - from.lng())
    };
    side(a, b, c) * side(a, b, d) < 0.0 && side(c, d, a) * side(c, d, b) < 0.0
}

/// A number that can be a limit: finite and above zero.
fn measure(text: &str) -> Option<f64> {
    let number: f64 = text.trim().replace(',', ".").parse().ok()?;
    (number.is_finite() && number > 0.0).then_some(number)
}

/// A length as the map writes it: meters, with or without `m`, or feet and inches as `10'6"`.
/// `None` for words such as `default`, which name no number.
fn metres(text: &str) -> Option<f64> {
    let text = text.trim();
    if let Some((feet, inches)) = text.split_once('\'') {
        let inches = inches.trim().trim_end_matches('"');
        let inches = if inches.is_empty() {
            0.0
        } else {
            measure(inches).unwrap_or(0.0)
        };
        return Some(measure(feet)? * METRES_PER_FOOT + inches * METRES_PER_INCH);
    }
    measure(text.strip_suffix('m').unwrap_or(text))
}

/// A weight as the map writes it: metric tons, or with its unit.
fn tonnes(text: &str) -> Option<f64> {
    let text = text.trim();
    if let Some(kilograms) = text.strip_suffix("kg") {
        return Some(measure(kilograms)? / 1_000.0);
    }
    if let Some(pounds) = text.strip_suffix("lbs") {
        return Some(measure(pounds)? * TONNES_PER_POUND);
    }
    measure(text.strip_suffix('t').unwrap_or(text))
}

const fn letter(kind: ProblemKind) -> Option<char> {
    match kind {
        ProblemKind::BannedTurn => Some('b'),
        ProblemKind::NotForCars => Some('x'),
        ProblemKind::LowBridge => Some('h'),
        ProblemKind::NarrowRoad => Some('n'),
        ProblemKind::WeakRoad => Some('w'),
        _ => None,
    }
}

fn kind_of(letter: &str) -> Option<ProblemKind> {
    match letter {
        "b" => Some(ProblemKind::BannedTurn),
        "x" => Some(ProblemKind::NotForCars),
        "h" => Some(ProblemKind::LowBridge),
        "n" => Some(ProblemKind::NarrowRoad),
        "w" => Some(ProblemKind::WeakRoad),
        _ => None,
    }
}

impl MapRules {
    /// The stretches that are closed and the turns that are banned at that time.
    #[must_use]
    pub fn closed_at(&self, line: &Polyline, at: LocalTime) -> Vec<RouteProblem> {
        let closed = self
            .closures
            .iter()
            .filter(|closure| closure.hours.is_closed(at))
            .map(|closure| {
                let road = closure.road.clone();
                problem(line, closure.kind, closure.from, closure.to, road)
            });
        merged(line, closed.collect())
    }

    /// These rules with nothing of roads that close at some hours: the files of closed roads are
    /// newer. The turns banned at some hours stay, which no such file tells of.
    #[must_use]
    pub fn without_closed_roads(mut self) -> Self {
        self.closures
            .retain(|closure| closure.kind == ProblemKind::BannedTurn);
        self.unread.clear();
        self
    }

    /// The names of the streets that close at other hours, each once and in route order.
    #[must_use]
    pub fn closing_later(&self, at: LocalTime) -> Vec<String> {
        let mut names: Vec<String> = Vec::new();
        for closure in &self.closures {
            if let Some(road) = &closure.road
                && !closure.hours.is_closed(at)
                && !names.contains(road)
            {
                names.push(road.clone());
            }
        }
        names
    }

    /// Whether the answers of this for a line are of one hour, of a street with no name too.
    #[must_use]
    pub fn change_with_the_hour(&self) -> bool {
        !self.closures.is_empty()
    }

    /// The turns of the line that are banned at some hours, and not known to be at that time.
    #[must_use]
    pub fn turns_at_other_hours(&self, at: LocalTime) -> u32 {
        let open = self.closures.iter().filter(|closure| {
            closure.kind == ProblemKind::BannedTurn && !closure.hours.is_closed(at)
        });
        let open = u32::try_from(open.count()).unwrap_or(u32::MAX);
        self.timed_turns.saturating_add(open)
    }

    /// The text to keep beside the route, so that what was found is there with no network.
    #[must_use]
    pub fn to_kept(&self, line: &Polyline, options: RouteOptions) -> String {
        let mut text = format!(
            "{KEPT_FORM}\t{:.0}\t{:016x}\t{}\t{}\t{}\t{}\n",
            line.length().get(),
            mark_of(line),
            mode_of(options),
            size_key(size_of(options)),
            self.timed_turns,
            self.unmeasured_bridges
        );
        for problem in &self.problems {
            if let Some(letter) = letter(problem.kind) {
                // Writing to a `String` cannot fail.
                let _ = writeln!(
                    text,
                    "{letter}\t{:.0}\t{:.0}\t{}",
                    problem.from.get(),
                    problem.to.get(),
                    problem.road.as_deref().unwrap_or_default()
                );
            }
        }
        for closure in &self.closures {
            let kind = match closure.kind {
                ProblemKind::BannedTurn => TIMED_TURN,
                ProblemKind::WrongWay => TIMED_WAY,
                _ => CLOSURE,
            };
            let _ = writeln!(
                text,
                "{kind}\t{:.0}\t{:.0}\t{}\t{}",
                closure.from,
                closure.to,
                closure.road.as_deref().unwrap_or_default(),
                closure.text
            );
        }
        for road in &self.unread {
            let _ = writeln!(text, "{UNREAD}{road}");
        }
        text
    }

    /// Reads what [`to_kept`](Self::to_kept) wrote. The limits of size read for another vehicle
    /// are left out, and `size_checked` is then false.
    ///
    /// # Errors
    /// [`RouteError::UnknownFormat`] when it is damaged or was kept of another line.
    pub fn from_kept(
        text: &str,
        line: &Polyline,
        options: RouteOptions,
    ) -> Result<Self, RouteError> {
        check_size(text.as_bytes())?;
        let mut rows = text.lines();
        let mut rules = read_head(rows.next(), line, options).ok_or(RouteError::UnknownFormat)?;
        for row in rows.take(MAX_PROBLEMS + 2 * MAX_CLOSURES) {
            if let Some(road) = row.strip_prefix(UNREAD) {
                rules.unread.extend(clean_name(road));
                continue;
            }
            let timed = [
                (CLOSURE, ProblemKind::ClosedNow),
                (TIMED_TURN, ProblemKind::BannedTurn),
                (TIMED_WAY, ProblemKind::WrongWay),
            ];
            let timed = timed
                .into_iter()
                .find_map(|(prefix, kind)| Some((row.strip_prefix(prefix)?, kind)));
            if let Some((row, kind)) = timed {
                let closure = read_closure(row, kind, line).ok_or(RouteError::UnknownFormat)?;
                rules.closures.push(closure);
                continue;
            }
            let problem = read_row(row, line).ok_or(RouteError::UnknownFormat)?;
            let of_any = [ProblemKind::BannedTurn, ProblemKind::NotForCars];
            if of_any.contains(&problem.kind) || rules.size_checked {
                rules.problems.push(problem);
            }
        }
        Ok(rules)
    }
}

/// Tells one line from another of the same length. It is the same on every device and version.
fn mark_of(line: &Polyline) -> u64 {
    /// The FNV-1a hash.
    const START: u64 = 0xcbf2_9ce4_8422_2325;
    const STEP: u64 = 0x0000_0100_0000_01b3;
    line.points()
        .iter()
        .flat_map(|point| [point.lat(), point.lng()])
        .flat_map(|degrees| degrees.to_bits().to_le_bytes())
        .fold(START, |mark, byte| {
            (mark ^ u64::from(byte)).wrapping_mul(STEP)
        })
}

/// A turn can be banned for a truck and not for a car.
fn mode_of(options: RouteOptions) -> &'static str {
    modes(options.vehicle_kind, size_of(options))
        .first()
        .copied()
        .unwrap_or_default()
}

fn read_head(row: Option<&str>, line: &Polyline, options: RouteOptions) -> Option<MapRules> {
    let size = size_of(options);
    let mut fields = row?.split('\t');
    let form = fields.next()?;
    let length: f64 = fields.next()?.parse().ok()?;
    let same_line = u64::from_str_radix(fields.next()?, 16).ok()? == mark_of(line);
    let same_mode = fields.next()? == mode_of(options);
    let kept_size = fields.next()?;
    let timed_turns = fields.next()?.parse().ok()?;
    let bridges = fields.next()?.parse().ok()?;
    let same_length = (length - line.length().get()).abs() <= KEPT_SLACK_M;
    if form != KEPT_FORM || !same_length || !same_line || !same_mode {
        return None;
    }
    let size_checked = size.is_some() && kept_size == size_key(size);
    Some(MapRules {
        problems: Vec::new(),
        timed_turns,
        closures: Vec::new(),
        unread: Vec::new(),
        unmeasured_bridges: if size_checked { bridges } else { 0 },
        size_checked,
    })
}

fn read_closure(row: &str, kind: ProblemKind, line: &Polyline) -> Option<Closure> {
    let mut fields = row.split('\t').skip(1);
    let from = f64::from(fields.next()?.parse::<u32>().ok()?);
    let to = f64::from(fields.next()?.parse::<u32>().ok()?);
    let road = clean_name(fields.next()?);
    let text = fields.next()?.to_owned();
    let hours = TimedAccess::read(&text)?;
    (from <= to && to <= line.length().get() + KEPT_SLACK_M).then_some(Closure {
        kind,
        from,
        to,
        road,
        hours,
        text,
    })
}

fn read_row(row: &str, line: &Polyline) -> Option<RouteProblem> {
    let mut fields = row.split('\t');
    let kind = kind_of(fields.next()?)?;
    let from = f64::from(fields.next()?.parse::<u32>().ok()?);
    let to = f64::from(fields.next()?.parse::<u32>().ok()?);
    let road = clean_name(fields.next()?);
    (from <= to && to <= line.length().get() + KEPT_SLACK_M)
        .then(|| problem(line, kind, from, to, road))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Meters east and north of a point on the equator.
    fn at(east_m: f64, north_m: f64) -> LatLng {
        const DEGREE_M: f64 = 111_195.0;
        LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
    }

    /// East for 100 m, then north for 100 m: a left turn at the corner.
    fn left_turn() -> Polyline {
        Polyline::new(vec![at(0.0, 0.0), at(100.0, 0.0), at(100.0, 100.0)]).unwrap()
    }

    fn geometry(points: &[LatLng]) -> String {
        let points: Vec<String> = points
            .iter()
            .map(|point| format!(r#"{{"lat":{},"lon":{}}}"#, point.lat(), point.lng()))
            .collect();
        format!("[{}]", points.join(","))
    }

    fn restriction(tags: &str) -> String {
        restriction_from(tags, &[at(0.0, 0.0), at(100.0, 0.0)])
    }

    fn restriction_from(tags: &str, from: &[LatLng]) -> String {
        let node = at(100.0, 0.0);
        format!(
            r#"{{"type":"relation","id":1,"tags":{{"type":"restriction",{tags}}},"members":[
            {{"type":"way","ref":10,"role":"from","geometry":{}}},
            {{"type":"node","ref":11,"role":"via","lat":{},"lon":{}}},
            {{"type":"way","ref":12,"role":"to","geometry":{}}}]}}"#,
            geometry(from),
            node.lat(),
            node.lng(),
            geometry(&[at(100.0, 0.0), at(100.0, 100.0)]),
        )
    }

    fn road(tags: &str, points: &[LatLng]) -> String {
        format!(
            r#"{{"type":"way","id":2,"tags":{{{tags}}},"geometry":{}}}"#,
            geometry(points)
        )
    }

    fn read(line: &Polyline, element: &str, options: RouteOptions) -> MapRules {
        let answer = format!(r#"{{"elements":[{element}]}}"#);
        read_map_rules(answer.as_bytes(), line, options).unwrap()
    }

    fn van() -> RouteOptions {
        RouteOptions {
            vehicle: VehicleSize::new(3.5, 2.2, 6.0, 3.5),
            ..RouteOptions::default()
        }
    }

    /// A road under the whole first side of [`left_turn`].
    fn road_with(tags: &str) -> String {
        format!(
            r#"{{"type":"way","id":20,"tags":{{"highway":"primary","name":"Avenida Paulista",{tags}}},"geometry":{}}}"#,
            geometry(&[at(0.0, 0.0), at(100.0, 0.0)])
        )
    }

    /// `weekday` counts from Monday, 2026-12-28.
    fn on(weekday: u8, minute: u16) -> LocalTime {
        let minutes = (20_815 + i64::from(weekday)) * 1_440 + i64::from(minute);
        LocalTime::at(at(0.0, 0.0), minutes * 60_000, 0)
    }

    const SUNDAY_NOON: (u8, u16) = (6, 720);
    const MONDAY_NOON: (u8, u16) = (0, 720);

    #[test]
    fn a_street_closed_on_sundays_is_a_problem_on_sundays_only() {
        let line = left_turn();
        let road = road_with(r#""motor_vehicle:conditional":"no @ (Su 09:00-17:00)""#);
        let rules = read(&line, &road, RouteOptions::default());
        assert_eq!(rules.problems, []);

        let (day, minute) = SUNDAY_NOON;
        let closed = rules.closed_at(&line, on(day, minute));
        assert_eq!(closed.len(), 1);
        assert_eq!(closed[0].kind, ProblemKind::ClosedNow);
        assert_eq!(closed[0].road.as_deref(), Some("Avenida Paulista"));
        assert!((closed[0].to.get() - 100.0).abs() < 5.0);
        assert_eq!(rules.closing_later(on(day, minute)), Vec::<String>::new());

        let (day, minute) = MONDAY_NOON;
        assert_eq!(rules.closed_at(&line, on(day, minute)), []);
        assert_eq!(rules.closing_later(on(day, minute)), ["Avenida Paulista"]);
    }

    #[test]
    fn what_is_written_for_this_vehicle_and_direction_counts() {
        let line = left_turn();
        let (day, minute) = SUNDAY_NOON;
        let closed = |tags: &str, options| {
            let rules = read(&line, &road_with(tags), options);
            rules.closed_at(&line, on(day, minute)).len()
        };
        let car = RouteOptions::default();
        let motorcycle = RouteOptions {
            vehicle_kind: VehicleKind::Motorcycle,
            ..car
        };
        let cars_only = r#""motorcar:conditional":"no @ (Su)""#;
        assert_eq!(closed(cars_only, car), 1);
        assert_eq!(closed(cars_only, motorcycle), 0);
        let cars_may = r#""motorcar":"yes","access:conditional":"no @ (Su)""#;
        assert_eq!(closed(cars_may, car), 0);
        assert_eq!(closed(cars_may, motorcycle), 1);
        assert_eq!(
            closed(r#""vehicle:forward:conditional":"no @ (Su)""#, car),
            1
        );
        assert_eq!(
            closed(r#""vehicle:backward:conditional":"no @ (Su)""#, car),
            0
        );
    }

    #[test]
    fn streets_that_close_are_kept_beside_the_route() {
        let line = left_turn();
        let options = RouteOptions::default();
        let road = road_with(r#""motor_vehicle:conditional":"no @ (Su 09:00-17:00)""#);
        let rules = read(&line, &road, options);
        let kept = MapRules::from_kept(&rules.to_kept(&line, options), &line, options).unwrap();
        let (day, minute) = SUNDAY_NOON;
        assert_eq!(kept.closed_at(&line, on(day, minute)).len(), 1);
    }

    #[test]
    fn a_banned_turn_on_the_line_is_found_at_its_junction() {
        let rules = read(
            &left_turn(),
            &restriction(r#""restriction":"no_left_turn""#),
            RouteOptions::default(),
        );

        assert_eq!(rules.problems.len(), 1);
        assert_eq!(rules.problems[0].kind, ProblemKind::BannedTurn);
        assert!((rules.problems[0].from.get() - 80.0).abs() < 1.0);
    }

    #[test]
    fn a_turn_banned_from_a_short_road_beside_the_one_driven_is_no_problem() {
        let tags = r#""restriction":"no_u_turn""#;
        let count = |from: &[LatLng]| {
            let rules = read(
                &left_turn(),
                &restriction_from(tags, from),
                RouteOptions::default(),
            );
            rules.problems.len()
        };

        // Down the other half of the cross street, where the line comes from the west.
        assert_eq!(count(&[at(99.0, 6.0), at(100.0, 0.0)]), 0);
        // The last few meters of the road the line is on, drawn either way.
        assert_eq!(count(&[at(94.0, 0.0), at(100.0, 0.0)]), 1);
        assert_eq!(count(&[at(100.0, 0.0), at(94.0, 0.0)]), 1);
    }

    #[test]
    fn a_turn_banned_for_others_or_at_some_hours_is_no_problem() {
        let line = left_turn();
        let count = |tags: &str| {
            let rules = read(&line, &restriction(tags), RouteOptions::default());
            (rules.problems.len(), rules.turns_at_other_hours(on(0, 720)))
        };

        assert_eq!(
            count(r#""restriction":"no_left_turn","except":"motorcar""#),
            (0, 0)
        );
        assert_eq!(count(r#""restriction:hgv":"no_left_turn""#), (0, 0));
        assert_eq!(
            count(r#""restriction":"no_right_turn","hour_on":"07:00""#),
            (0, 1)
        );
        assert_eq!(
            count(r#""restriction:conditional":"no_left_turn @ (07:00-09:00)""#),
            (0, 1)
        );
    }

    #[test]
    fn a_turn_banned_at_some_hours_is_a_problem_at_those_hours() {
        let line = left_turn();
        let tags = r#""restriction:conditional":"no_left_turn @ (Mo-Fr 07:00-09:00)""#;
        let rules = read(&line, &restriction(tags), RouteOptions::default());
        // Also from what is kept beside the route.
        let text = rules.to_kept(&line, RouteOptions::default());
        let kept = MapRules::from_kept(&text, &line, RouteOptions::default()).unwrap();
        for rules in [rules, kept] {
            let banned = rules.closed_at(&line, on(0, 8 * 60));
            assert_eq!(banned.len(), 1);
            assert_eq!(banned[0].kind, ProblemKind::BannedTurn);
            assert_eq!(rules.turns_at_other_hours(on(0, 8 * 60)), 0);
            assert_eq!(rules.closed_at(&line, on(6, 8 * 60)), []);
            assert_eq!(rules.turns_at_other_hours(on(6, 8 * 60)), 1);
        }
    }

    #[test]
    fn a_road_that_turns_its_way_round_is_a_wrong_way_at_those_hours() {
        let line = left_turn();
        let morning = |tag: &str| {
            let road = road_with(&format!(r#""oneway:conditional":"{tag}""#));
            let rules = read(&line, &road, RouteOptions::default());
            let text = rules.to_kept(&line, RouteOptions::default());
            let kept = MapRules::from_kept(&text, &line, RouteOptions::default()).unwrap();
            assert_eq!(kept.closed_at(&line, on(0, 720)), [], "{tag}");
            let found = kept.closed_at(&line, on(0, 480));
            found.iter().map(|problem| problem.kind).collect::<Vec<_>>()
        };
        // The line goes the way the road is drawn.
        assert_eq!(morning("-1 @ (Mo-Fr 07:00-09:00)"), [ProblemKind::WrongWay]);
        assert_eq!(
            morning("yes @ (Mo-Fr 17:00-20:00); -1 @ (Mo-Fr 07:00-09:00)"),
            [ProblemKind::WrongWay]
        );
        assert_eq!(morning("yes @ (Mo-Fr 07:00-09:00)"), []);
        // Of two that hold together the last written counts.
        assert_eq!(
            morning("-1 @ (Mo-Fr 07:00-09:00); no @ (Mo-Fr 07:30-08:30)"),
            []
        );
        assert_eq!(
            morning("-1 @ (Mo-Fr 07:00-09:00); no @ (Mo-Fr 08:30-08:45)"),
            [ProblemKind::WrongWay]
        );
        for value in [
            "yes @ (Mo-Fr 17:00-20:00) ; -1 @ (Mo-Fr 07:00-09:00)",
            "yes @ Mo-Fr 17:00-20:00; -1 @ Mo-Fr 07:00-09:00",
        ] {
            assert_eq!(morning(value), [ProblemKind::WrongWay], "{value}");
        }
    }

    #[test]
    fn a_road_that_turns_at_times_that_cannot_be_read_is_named_and_not_banned() {
        let line = left_turn();
        let rules = |value: &str| {
            let road = road_with(&format!(r#""oneway:conditional":"{value}""#));
            read(&line, &road, RouteOptions::default())
        };
        for value in [
            "-1 @ (Mo 07:00-09:00); no @ (Mo 08:00+)",
            "reversible @ (Mo)",
        ] {
            let found = rules(value);
            assert_eq!(found.closures, [], "{value}");
            assert_eq!(found.unread, ["Avenida Paulista"], "{value}");
        }
        assert_eq!(rules("yes @ (08:00+)").unread, Vec::<String>::new());
    }

    #[test]
    fn the_street_beside_a_one_way_road_is_not_named_for_it() {
        let line = left_turn();
        let back = [at(100.0, 0.0), at(0.0, 0.0)];
        let tags = r#""name":"Beside","oneway":"yes","motor_vehicle:conditional":"no @ winter""#;
        let rules = read(&line, &road(tags, &back), RouteOptions::default());
        assert_eq!(rules.unread, Vec::<String>::new());
    }

    #[test]
    fn a_road_that_turns_its_way_round_is_closed_that_way_too() {
        let line = left_turn();
        let back = [at(100.0, 0.0), at(0.0, 0.0)];
        let closed = |tags: &str| {
            let tags = format!(r#""oneway":"yes","motor_vehicle:conditional":"no @ (Su)"{tags}"#);
            let rules = read(&line, &road(&tags, &back), RouteOptions::default());
            rules.closed_at(&line, on(6, 720)).len()
        };
        assert_eq!(closed(""), 0, "it is another road beside the line");
        assert_eq!(closed(r#","oneway:conditional":"-1 @ (Su)""#), 1);
        assert_eq!(closed(r#","oneway:conditional":"no @ (Su)""#), 1);
    }

    #[test]
    fn limits_after_long_lists_of_other_things_are_still_read() {
        let other = r#"{"type":"node"},"#.repeat(4 * MAX_ELEMENTS);
        let under = road(r#""maxheight":"3""#, &[at(40.0, 0.0), at(60.0, 0.0)]);
        let rules = read(&left_turn(), &format!("{other}{under}"), van());
        assert_eq!(rules.problems.len(), 1);
    }

    #[test]
    fn a_barrier_with_no_way_through_is_not_for_cars() {
        let line = left_turn();
        let place = at(50.0, 0.0);
        let found = |tags: &str, options: RouteOptions| {
            let node = format!(
                r#"{{"type":"node","id":7,"lat":{},"lon":{},"tags":{{{tags}}}}}"#,
                place.lat(),
                place.lng()
            );
            let road = road_with(r#""surface":"asphalt""#);
            let rules = read(&line, &format!("{node},{road}"), options);
            let text = rules.to_kept(&line, options);
            let kept = MapRules::from_kept(&text, &line, options).unwrap();
            assert_eq!(kept.problems.len(), rules.problems.len());
            kept.problems.iter().map(|one| one.kind).collect::<Vec<_>>()
        };
        let car = RouteOptions::default();
        let closed = [ProblemKind::NotForCars];
        assert_eq!(found(r#""barrier":"bollard""#, car), closed);
        assert_eq!(found(r#""barrier":"gate","access":"no""#, car), closed);
        // One that opens, or that the map says a car goes through.
        assert_eq!(found(r#""barrier":"lift_gate""#, car), []);
        assert_eq!(
            found(r#""barrier":"bollard","motor_vehicle":"yes""#, car),
            []
        );
        assert_eq!(
            found(r#""barrier":"gate","access":"no","motorcar":"yes""#, car),
            []
        );
        let motorcycle = RouteOptions {
            vehicle_kind: VehicleKind::Motorcycle,
            ..car
        };
        assert_eq!(found(r#""barrier":"bollard""#, motorcycle), []);
    }

    #[test]
    fn a_street_that_closes_at_times_that_cannot_be_read_is_named() {
        let line = left_turn();
        let unread = |tags: &str| read(&line, &road_with(tags), RouteOptions::default()).unread;
        assert_eq!(
            unread(r#""motor_vehicle:conditional":"no @ (20:00+)""#),
            ["Avenida Paulista"]
        );
        assert_eq!(
            unread(r#""motor_vehicle:conditional":"no @ (Su)""#),
            Vec::<String>::new()
        );
        assert_eq!(
            unread(r#""motor_vehicle:conditional":"no @ (learner)""#),
            Vec::<String>::new()
        );
        // Each way along the road by itself: the line goes the way it is drawn.
        assert_eq!(
            unread(
                r#""motorcar:backward:conditional":"yes @ (Su)","motor_vehicle:forward:conditional":"no @ (20:00+)""#
            ),
            ["Avenida Paulista"]
        );
        assert_eq!(
            unread(r#""motor_vehicle:backward:conditional":"no @ (20:00+)""#),
            Vec::<String>::new()
        );
        // What is written for cars counts before what is written for all.
        assert_eq!(
            unread(r#""motorcar":"yes","access:conditional":"no @ winter""#),
            Vec::<String>::new()
        );
    }

    #[test]
    fn going_on_where_only_the_turn_is_allowed_is_a_banned_turn() {
        let on = Polyline::new(vec![at(0.0, 0.0), at(200.0, 0.0)]).unwrap();
        let only = restriction(r#""restriction":"only_left_turn""#);

        assert_eq!(read(&on, &only, RouteOptions::default()).problems.len(), 1);
        assert_eq!(
            read(&left_turn(), &only, RouteOptions::default())
                .problems
                .len(),
            0
        );
    }

    #[test]
    fn a_bridge_of_three_meters_stops_a_van_of_three_and_a_half() {
        let line = left_turn();
        let under = road(r#""maxheight":"3""#, &[at(40.0, 0.0), at(60.0, 0.0)]);

        let found = read(&line, &under, van());

        assert_eq!(found.problems.len(), 1);
        assert_eq!(found.problems[0].kind, ProblemKind::LowBridge);
        assert_eq!(
            read(&line, &under, RouteOptions::default()).problems.len(),
            0
        );
    }

    #[test]
    fn the_barrier_of_a_car_park_beside_the_street_is_not_on_the_way() {
        let place = at(50.0, 8.0);
        let barrier = format!(
            r#"{{"type":"node","id":7,"lat":{},"lon":{},"tags":{{"maxheight":"2"}}}}"#,
            place.lat(),
            place.lng()
        );
        let with = |points: &[LatLng]| {
            let way = road(r#""highway":"service""#, points);
            read(&left_turn(), &format!("{barrier},{way}"), van())
                .problems
                .len()
        };

        // Into the car park, along the street, and with its road not known.
        assert_eq!(with(&[at(50.0, 0.0), place, at(50.0, 60.0)]), 0);
        assert_eq!(with(&[at(10.0, 8.0), place, at(90.0, 8.0)]), 1);
        assert_eq!(read(&left_turn(), &barrier, van()).problems.len(), 1);
    }

    #[test]
    fn a_barrier_counts_though_the_line_turns_off_right_after_it() {
        // The line turns at 100 m, and the road of the barrier goes on.
        let place = at(90.0, 0.0);
        let barrier = format!(
            r#"{{"type":"node","id":7,"lat":{},"lon":{},"tags":{{"maxheight":"2"}}}}"#,
            place.lat(),
            place.lng()
        );
        let way = road(
            r#""highway":"residential""#,
            &[at(0.0, 0.0), place, at(300.0, 0.0)],
        );
        let found = read(&left_turn(), &format!("{barrier},{way}"), van());
        assert_eq!(found.problems.len(), 1);
    }

    #[test]
    fn a_barrier_counts_only_where_the_line_goes_through_it() {
        // Through it going east, and later near it on a side street, where the line turns away.
        let line = Polyline::new(vec![
            at(0.0, 0.0),
            at(200.0, 0.0),
            at(200.0, 100.0),
            at(100.0, 100.0),
            at(100.0, 8.0),
            at(101.0, 100.0),
        ])
        .unwrap();
        let place = at(100.0, 0.0);
        let barrier = format!(
            r#"{{"type":"node","id":7,"lat":{},"lon":{},"tags":{{"barrier":"bollard"}}}}"#,
            place.lat(),
            place.lng()
        );
        let way = road(
            r#""highway":"residential""#,
            &[at(0.0, 0.0), place, at(200.0, 0.0)],
        );
        let rules = read(&line, &format!("{barrier},{way}"), RouteOptions::default());
        assert_eq!(rules.problems.len(), 1);
        assert!((rules.problems[0].from.get() - 95.0).abs() < 1.0);
    }

    #[test]
    fn a_bridge_over_the_line_with_no_height_is_counted_as_unknown() {
        let bridge = road(r#""bridge":"yes""#, &[at(50.0, -20.0), at(50.0, 20.0)]);

        let rules = read(&left_turn(), &bridge, van());

        assert_eq!(rules.problems.len(), 0);
        assert_eq!(rules.unmeasured_bridges, 1);
    }

    #[test]
    fn what_was_kept_of_a_size_does_not_speak_for_another() {
        let line = left_turn();
        let under = road(r#""maxheight":"3""#, &[at(40.0, 0.0), at(60.0, 0.0)]);
        let kept = read(&line, &under, van()).to_kept(&line, van());

        let same = MapRules::from_kept(&kept, &line, van()).unwrap();
        let other = MapRules::from_kept(&kept, &line, RouteOptions::default()).unwrap();

        assert!(same.size_checked && same.problems.len() == 1);
        assert!(!other.size_checked && other.problems.is_empty());
        assert!(MapRules::from_kept("damaged", &line, van()).is_err());
    }

    #[test]
    fn what_was_kept_is_of_one_line_and_one_kind_of_vehicle() {
        let line = left_turn();
        let right = Polyline::new(vec![at(0.0, 0.0), at(100.0, 0.0), at(100.0, -100.0)]).unwrap();
        let truck = RouteOptions {
            vehicle: VehicleSize::new(4.0, 2.5, 12.0, 16.0),
            ..RouteOptions::default()
        };
        let kept = MapRules::default().to_kept(&line, van());

        assert!(MapRules::from_kept(&kept, &line, van()).is_ok());
        assert!(MapRules::from_kept(&kept, &right, van()).is_err());
        assert!(MapRules::from_kept(&kept, &line, truck).is_err());
    }

    #[test]
    fn measures_are_read_as_the_map_writes_them() {
        assert_eq!(metres("3,5 m"), Some(3.5));
        assert!((metres("10'6\"").unwrap() - 3.2004).abs() < 1e-9);
        assert_eq!(metres("default"), None);
        assert_eq!(tonnes("7500 kg"), Some(7.5));
    }
}
