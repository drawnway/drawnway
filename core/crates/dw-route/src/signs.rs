//! What the roads of the map say at the junctions of a line: the street each leads onto, the
//! sign of a motorway exit, and which exit of a roundabout the line takes. They are added to
//! the maneuvers of the route.

use std::fmt::Write as _;

use dw_geo::Meters;
use serde_json::Value;

use crate::check::NOT_FOR_CARS;
use crate::decisions::{
    END_M, Keep, Road, SAME_PLACE_M, fork, keep_among, other, road, road_ends, turn_between,
};
use crate::xml::clean_name;
use crate::{ExitSign, Maneuver, ManeuverKind, Modifier, RouteError, StreetName};

/// More junctions than this are not those of a route that can be asked about.
const MAX_WAYS: usize = 10_000;
const MAX_CIRCLES: usize = 2_000;
/// A road with no name shorter than this only joins two others: what it leads to is told.
const SHORT_LINK_M: f64 = 40.0;
/// Bends of the line this close to a roundabout are those of going round it.
const CIRCLE_BEND_M: f64 = 30.0;
/// A bend this close to a junction outside the roundabout is a turn made there.
const OWN_JUNCTION_M: f64 = 15.0;
/// Past this many, an exit is not counted by anyone.
const MAX_EXIT: u8 = 15;
/// Going round for longer than this, the driver is told again when the exit comes. On a shorter
/// one the first instruction is still being heard there.
const LONG_CIRCLE_M: f64 = 100.0;
const MAX_LISTED: usize = 8;
/// What of a sign fits a banner and a sentence.
const MAX_SIGN_PARTS: usize = 2;
const MAX_EXIT_NUMBER_CHARS: usize = 8;

/// What one junction leads onto.
#[derive(Debug, Clone, PartialEq)]
struct Way {
    at: Meters,
    /// The side a motorway exit leaves on, when this junction is one.
    leaves: Option<Keep>,
    street: StreetName,
}

/// One roundabout the line goes through, with the exit it takes.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Circle {
    /// Where the line enters it.
    at: Meters,
    /// Where the line leaves it.
    end: Meters,
    /// Zero when the exits cannot be counted for sure.
    exit: u8,
    /// It is left to the left, as where traffic keeps to the left.
    to_left: bool,
}

/// The streets, exit signs and roundabout exits of a line, each list in route order.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct RoadSigns {
    ways: Vec<Way>,
    circles: Vec<Circle>,
}

fn texts(value: Option<&Value>) -> impl Iterator<Item = String> {
    value
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .take(MAX_LISTED)
        .filter_map(Value::as_str)
        .filter_map(clean_name)
}

/// Whether a name is a road number, such as "BR-116" or "A 1", and not words.
fn is_reference(name: &str) -> bool {
    name.chars().count() <= 12
        && name.chars().any(|c| c.is_ascii_digit())
        && !name.chars().any(char::is_lowercase)
}

fn exit_sign(edge: &Value) -> Option<ExitSign> {
    let sign = edge.get("sign")?;
    let number = texts(sign.get("exit_number"))
        .next()
        .map(|number| number.chars().take(MAX_EXIT_NUMBER_CHARS).collect());
    let toward = ["exit_toward", "exit_branch", "exit_name"]
        .into_iter()
        .map(|key| {
            let parts: Vec<String> = texts(sign.get(key)).take(MAX_SIGN_PARTS).collect();
            parts.join(", ")
        })
        .find_map(|parts| clean_name(&parts));
    (number.is_some() || toward.is_some()).then_some(ExitSign { number, toward })
}

fn street_of(edge: &Value) -> StreetName {
    let names = || texts(edge.get("names"));
    StreetName {
        name: names().find(|name| !is_reference(name)),
        reference: names().find(|name| is_reference(name)),
        exit: exit_sign(edge),
    }
}

/// For each road, the street a junction leads to by taking it: its own, or the one past the
/// short links with no name. Read from the last road back, so each is looked at once.
fn leads_to(roads: &[Road<'_>]) -> Vec<StreetName> {
    let mut found: Vec<StreetName> = Vec::with_capacity(roads.len());
    let mut after: Option<&Road<'_>> = None;
    for road in roads.iter().rev() {
        let own = street_of(road.raw);
        let link = own == StreetName::default()
            && road.length_m < SHORT_LINK_M
            && after.is_some_and(|after| !after.roundabout);
        let street = found.last().filter(|_| link).cloned().unwrap_or(own);
        found.push(street);
        after = Some(road);
    }
    found.reverse();
    found
}

/// The side of the motorway a signed exit from `from` to `to` leaves on.
fn exit_side(from: &Road<'_>, to: &Road<'_>, street: &StreetName) -> Option<Keep> {
    let motorway = matches!(from.kind.class, Some("motorway" | "trunk"));
    let ramp = |road: &Road<'_>| road.kind.used_as == Some("ramp");
    if !motorway || ramp(from) || !ramp(to) || street.exit.is_none() {
        return None;
    }
    let (arrive, leave) = (from.end?, to.begin?);
    let others: Vec<_> = from
        .others
        .iter()
        .take(MAX_LISTED)
        .filter_map(|road| other(road, arrive))
        .collect();
    keep_among(turn_between(arrive, leave), others.iter())
}

/// How many exits of a roundabout are at the end of one of its roads, besides the way on the
/// line. None where that cannot be counted for sure: a road not told whole, or a service road,
/// which some drivers count and some do not.
fn exits_at(road: &Road<'_>) -> Option<u8> {
    if !road.tells_others() {
        return None;
    }
    let mut exits = 0_u8;
    for leaving in road.others {
        let open = matches!(
            leaving.get("driveability").and_then(Value::as_str),
            Some("forward" | "both")
        );
        let text = |key: &str| leaving.get(key).and_then(Value::as_str);
        let used = text("use");
        if !open || used.is_some_and(|used| NOT_FOR_CARS.contains(&used)) {
            continue;
        }
        if text("road_class") == Some("service_other")
            || matches!(used, Some("driveway" | "parking_aisle" | "alley"))
        {
            return None;
        }
        exits = exits.saturating_add(1);
    }
    Some(exits)
}

/// The signs of a line of `length` meters, from the roads of the answer and the points of the
/// line matched to them, each with how far along the line it is.
pub(crate) fn road_signs(edges: &[Value], points: &[(f64, &Value)], length: f64) -> RoadSigns {
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    let streets = leads_to(&roads);
    let mut signs = RoadSigns::default();
    // Where the roundabout the line is on was entered, and the exits passed since.
    let mut circle: Option<(f64, Option<u8>)> = None;
    for (index, (pair, end)) in roads.windows(2).zip(road_ends(&roads, points)).enumerate() {
        let [from, to] = pair else { continue };
        let Some(at) = end.filter(|at| (END_M..=length - END_M).contains(at)) else {
            circle = None;
            continue;
        };
        let whole = Meters::new(at.round());
        // Where the line leaves the roundabout, the roads told are the rest of the ring.
        if from.roundabout && to.roundabout {
            circle = circle.map(|(entry, passed)| {
                let passed = passed
                    .zip(exits_at(from))
                    .map(|(passed, more)| passed.saturating_add(more));
                (entry, passed)
            });
        } else if to.roundabout {
            circle = Some((at, Some(0)));
        }
        if to.roundabout {
            continue;
        }
        if let Some((entry, passed)) = circle.take().filter(|_| from.roundabout) {
            let exit = passed
                .map(|passed| passed.saturating_add(1))
                .filter(|&exit| exit <= MAX_EXIT)
                .unwrap_or(0);
            if signs.circles.len() < MAX_CIRCLES {
                signs.circles.push(Circle {
                    at: Meters::new(entry.round()),
                    end: whole,
                    exit,
                    to_left: from
                        .end
                        .zip(to.begin)
                        .is_some_and(|(round, out)| turn_between(round, out) < 0.0),
                });
            }
        }
        let Some(street) = streets.get(index + 1).cloned() else {
            continue;
        };
        let before = street_of(from.raw);
        if (street != before || !from.others.is_empty()) && signs.ways.len() < MAX_WAYS {
            let leaves = (street.exit != before.exit)
                .then(|| exit_side(from, to, &street))
                .flatten();
            signs.ways.push(Way {
                at: whole,
                leaves,
                street,
            });
        }
    }
    signs
}

/// Whether a maneuver is one of taking a road.
const fn takes_a_road(kind: ManeuverKind) -> bool {
    matches!(
        kind,
        ManeuverKind::Continue
            | ManeuverKind::Turn
            | ManeuverKind::Fork
            | ManeuverKind::Merge
            | ManeuverKind::OnRamp
            | ManeuverKind::OffRamp
    )
}

fn apart(a: Meters, b: Meters) -> f64 {
    (a.get() - b.get()).abs()
}

/// Adds what the map says to what the maneuver already says, and takes none of it away.
fn fill(street: &mut Option<StreetName>, found: &StreetName) {
    if *found == StreetName::default() {
        return;
    }
    let street = street.get_or_insert_default();
    street.name = street.name.take().or_else(|| found.name.clone());
    street.reference = street.reference.take().or_else(|| found.reference.clone());
    street.exit = street.exit.take().or_else(|| found.exit.clone());
}

impl RoadSigns {
    /// The maneuvers with the streets and signs filled in, a fork added at an exit the line
    /// takes with nothing else told of it, and the roundabouts the line goes through.
    pub(crate) fn applied(&self, mut maneuvers: Vec<Maneuver>) -> Vec<Maneuver> {
        for way in &self.ways {
            let Some(side) = way.leaves else { continue };
            let told = maneuvers.iter().any(|maneuver| {
                (takes_a_road(maneuver.kind)) && apart(maneuver.at, way.at) <= SAME_PLACE_M
            });
            if !told {
                maneuvers.push(fork(way.at, side));
            }
        }
        for circle in &self.circles {
            self.go_round(&mut maneuvers, *circle);
        }
        maneuvers.sort_by(|a, b| a.at.get().total_cmp(&b.at.get()));
        for maneuver in &mut maneuvers {
            let leads_from = match maneuver.kind {
                ManeuverKind::Roundabout { .. } => self
                    .circles
                    .iter()
                    .find(|circle| apart(circle.at, maneuver.at) <= SAME_PLACE_M)
                    .map(|circle| circle.end),
                kind => takes_a_road(kind).then_some(maneuver.at),
            };
            if let Some(way) = leads_from.and_then(|at| self.way_near(at)) {
                fill(&mut maneuver.street, &way.street);
            }
        }
        maneuvers
    }

    /// Tells a roundabout, and where a long one is left: on the maneuvers the route has for it,
    /// or on some that take the place of the bends guessed from the line going round.
    fn go_round(&self, maneuvers: &mut Vec<Maneuver>, circle: Circle) {
        self.enter(maneuvers, circle);
        let told = maneuvers.iter().any(|maneuver| {
            takes_a_road(maneuver.kind)
                && apart(maneuver.at, circle.end) <= CIRCLE_BEND_M
                && !self.is_beside(circle, maneuver.at)
        });
        if !told && apart(circle.at, circle.end) > LONG_CIRCLE_M {
            maneuvers.push(Maneuver {
                at: circle.end,
                kind: ManeuverKind::OffRamp,
                modifier: Some(if circle.to_left {
                    Modifier::SlightLeft
                } else {
                    Modifier::SlightRight
                }),
                street: None,
            });
        }
    }

    /// Whether a place close to a roundabout is at a junction of its own, before the line
    /// enters it or after the line left it.
    fn is_beside(&self, circle: Circle, at: Meters) -> bool {
        let to_circle = apart(at, circle.at).min(apart(at, circle.end));
        let from = self
            .ways
            .partition_point(|way| way.at.get() < at.get() - OWN_JUNCTION_M);
        self.ways
            .iter()
            .skip(from)
            .take_while(|way| way.at.get() <= at.get() + OWN_JUNCTION_M)
            .any(|way| {
                let outside = way.at.get() < circle.at.get() || way.at.get() > circle.end.get();
                outside && apart(way.at, at) < to_circle
            })
    }

    fn enter(&self, maneuvers: &mut Vec<Maneuver>, circle: Circle) {
        let had = maneuvers.iter_mut().find(|maneuver| {
            matches!(maneuver.kind, ManeuverKind::Roundabout { .. })
                && apart(maneuver.at, circle.at) <= SAME_PLACE_M
        });
        if let Some(had) = had {
            if had.kind == (ManeuverKind::Roundabout { exit: 0 }) {
                had.kind = ManeuverKind::Roundabout { exit: circle.exit };
            }
            return;
        }
        let round = circle.at.get() - CIRCLE_BEND_M..=circle.end.get() + CIRCLE_BEND_M;
        // A turn with a street came from a service, and stays.
        maneuvers.retain(|maneuver| {
            !matches!(maneuver.kind, ManeuverKind::Turn | ManeuverKind::Fork)
                || maneuver.street.is_some()
                || !round.contains(&maneuver.at.get())
                || self.is_beside(circle, maneuver.at)
        });
        maneuvers.push(Maneuver {
            at: circle.at,
            kind: ManeuverKind::Roundabout { exit: circle.exit },
            modifier: None,
            street: None,
        });
    }

    /// What the junction at a place leads onto. Where several are as good as there, the one
    /// at which the street changes: the others are only passed.
    fn way_near(&self, at: Meters) -> Option<&Way> {
        let from = self
            .ways
            .partition_point(|way| way.at.get() < at.get() - SAME_PLACE_M);
        let mut before = from.checked_sub(1).and_then(|index| self.ways.get(index));
        self.ways
            .get(from..)?
            .iter()
            .take_while(|way| way.at.get() <= at.get() + SAME_PLACE_M)
            .map(|way| {
                let same = before
                    .replace(way)
                    .is_some_and(|last| last.street == way.street);
                (same, way)
            })
            .min_by(|(a_same, a), (b_same, b)| {
                a_same
                    .cmp(b_same)
                    .then_with(|| apart(a.at, at).total_cmp(&apart(b.at, at)))
            })
            .map(|(_, way)| way)
    }

    /// Writes the rows of the kept form. Names hold no tab and no line end.
    pub(crate) fn keep(&self, text: &mut String) {
        for way in &self.ways {
            let exit = way.street.exit.as_ref();
            let side = match way.leaves {
                Some(Keep::Left) => "l",
                Some(Keep::Middle) => "m",
                Some(Keep::Right) => "r",
                None => "-",
            };
            // Writing to a `String` cannot fail.
            let _ = writeln!(
                text,
                "w\t{:.0}\t{side}\t{}\t{}\t{}\t{}",
                way.at.get(),
                way.street.name.as_deref().unwrap_or_default(),
                way.street.reference.as_deref().unwrap_or_default(),
                exit.and_then(|exit| exit.number.as_deref())
                    .unwrap_or_default(),
                exit.and_then(|exit| exit.toward.as_deref())
                    .unwrap_or_default(),
            );
        }
        for circle in &self.circles {
            let _ = writeln!(
                text,
                "o\t{:.0}\t{:.0}\t{}\t{}",
                circle.at.get(),
                circle.end.get(),
                circle.exit,
                if circle.to_left { "l" } else { "r" }
            );
        }
    }

    /// Takes one row of the kept form. None for a row of something else.
    pub(crate) fn read(&mut self, row: &str, length: f64) -> Option<Result<(), RouteError>> {
        let (kind, rest) = row.split_once('\t')?;
        let taken = match kind {
            "w" => self.read_way(rest, length),
            "o" => self.read_circle(rest, length),
            _ => return None,
        };
        Some(taken.ok_or(RouteError::UnknownFormat))
    }

    fn read_way(&mut self, row: &str, length: f64) -> Option<()> {
        let mut fields = row.split('\t');
        let at = kept_meters(fields.next()?, length)?;
        let leaves = match fields.next()? {
            "l" => Some(Keep::Left),
            "m" => Some(Keep::Middle),
            "r" => Some(Keep::Right),
            "-" => None,
            _ => return None,
        };
        let mut text = || fields.next().map(clean_name);
        let (name, reference, number, toward) = (text()?, text()?, text()?, text()?);
        let ordered = self
            .ways
            .last()
            .is_none_or(|last| last.at.get() <= at.get());
        (ordered && self.ways.len() < MAX_WAYS).then(|| {
            let exit =
                (number.is_some() || toward.is_some()).then_some(ExitSign { number, toward });
            self.ways.push(Way {
                at,
                leaves,
                street: StreetName {
                    name,
                    reference,
                    exit,
                },
            });
        })
    }

    fn read_circle(&mut self, row: &str, length: f64) -> Option<()> {
        let mut fields = row.split('\t');
        let at = kept_meters(fields.next()?, length)?;
        let end = kept_meters(fields.next()?, length)?;
        let exit = fields.next()?.parse::<u8>().ok()?;
        let to_left = match fields.next()? {
            "l" => true,
            "r" => false,
            _ => return None,
        };
        let ordered = at.get() <= end.get()
            && self
                .circles
                .last()
                .is_none_or(|last| last.end.get() <= at.get());
        (ordered && exit <= MAX_EXIT && self.circles.len() < MAX_CIRCLES).then(|| {
            self.circles.push(Circle {
                at,
                end,
                exit,
                to_left,
            });
        })
    }
}

fn kept_meters(text: &str, length: f64) -> Option<Meters> {
    let meters = f64::from(text.parse::<u32>().ok()?);
    (meters <= length + 1.0).then(|| Meters::new(meters))
}

#[cfg(test)]
mod tests {
    use dw_geo::{LatLng, Polyline};
    use serde_json::json;

    use super::*;
    use crate::{RoadLimits, Route, SegmentTable, check, read_road_limits};

    /// Eastwards on the equator, about 400 m.
    fn line() -> Polyline {
        let p = |lng| LatLng::new(0.0, lng).unwrap();
        Polyline::new(vec![p(0.0), p(0.0036)]).unwrap()
    }

    /// Roads that follow one another along the line, each 100 m but the last.
    fn facts(mut edges: Vec<Value>) -> RoadLimits {
        let line = line();
        let last = edges.len() - 1;
        for edge in &mut edges {
            edge["length"] = json!(0.1);
            edge["surface"] = json!("paved");
        }
        let points: Vec<Value> = check::samples(&line)
            .into_iter()
            .map(|along| {
                let index = (0..last)
                    .find(|&index| along <= 100.0 * f64::from(u32::try_from(index).unwrap() + 1))
                    .unwrap_or(last);
                let start = 100.0 * f64::from(u32::try_from(index).unwrap());
                json!({"edge_index": index, "distance_along_edge": ((along - start) / 100.0).min(1.0)})
            })
            .collect();
        let answer = json!({"edges": edges, "matched_points": points});
        read_road_limits(answer.to_string().as_bytes(), &line).unwrap()
    }

    fn road_named(names: &[&str]) -> Value {
        json!({"names": names, "use": "road", "begin_heading": 90, "end_heading": 90})
    }

    fn turn(at: f64) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind: ManeuverKind::Turn,
            modifier: Some(Modifier::Right),
            street: None,
        }
    }

    fn told(limits: &RoadLimits, maneuvers: Vec<Maneuver>) -> Vec<Maneuver> {
        let route = Route::new(line(), maneuvers, SegmentTable::default()).unwrap();
        route.with_road_facts(limits).maneuvers().to_vec()
    }

    fn street(name: Option<&str>, reference: Option<&str>) -> StreetName {
        StreetName {
            name: name.map(str::to_owned),
            reference: reference.map(str::to_owned),
            exit: None,
        }
    }

    #[test]
    fn a_turn_is_told_the_street_it_leads_onto() {
        let limits = facts(vec![
            road_named(&["Avenida Paulista"]),
            road_named(&["BR-116", "Rua Augusta"]),
        ]);

        let found = told(&limits, vec![turn(110.0)]);

        assert_eq!(
            found[0].street,
            Some(street(Some("Rua Augusta"), Some("BR-116")))
        );
        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line()).unwrap();
        assert!(kept.is_whole());
        assert_eq!(told(&kept, vec![turn(110.0)]), found);
    }

    #[test]
    fn a_street_the_maneuver_has_is_not_replaced() {
        let limits = facts(vec![road_named(&["First"]), road_named(&["Second", "A 1"])]);
        let mut named = turn(100.0);
        named.street = Some(street(Some("Told by the service"), None));

        let found = told(&limits, vec![named]);

        assert_eq!(
            found[0].street,
            Some(street(Some("Told by the service"), Some("A 1")))
        );
    }

    #[test]
    fn an_exit_is_told_with_its_number_and_its_sign() {
        let fork_road = json!([{"begin_heading": 90, "driveability": "forward", "use": "road",
            "road_class": "motorway"}]);
        let motorway = json!({"names": ["M1"], "use": "road", "road_class": "motorway",
            "begin_heading": 90, "end_heading": 90,
            "end_node": {"intersecting_edges": fork_road}});
        let ramp = json!({"use": "ramp", "road_class": "motorway", "begin_heading": 98,
            "end_heading": 100, "sign": {"exit_number": ["91B"],
            "exit_toward": ["New York", "Albany", "Troy"]}});
        let limits = facts(vec![motorway, ramp]);
        let exit = Some(ExitSign {
            number: Some("91B".to_owned()),
            toward: Some("New York, Albany".to_owned()),
        });

        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line()).unwrap();
        for limits in [&limits, &kept] {
            let found = told(limits, Vec::new());
            assert_eq!(found.len(), 1);
            assert_eq!(found[0].kind, ManeuverKind::Fork);
            assert_eq!(found[0].modifier, Some(Modifier::SlightRight));
            assert_eq!(found[0].street.as_ref().unwrap().exit, exit);
        }
    }

    fn ring(leaving: &Value) -> Value {
        json!({"use": "road", "roundabout": true, "begin_heading": 90, "end_heading": 90,
            "end_node": {"intersecting_edges": leaving}})
    }

    fn roundabout(first_node: &Value) -> RoadLimits {
        facts(vec![
            road_named(&["In"]),
            ring(first_node),
            // Where the line leaves, the answer lists the rest of the roundabout as another road.
            ring(&json!([{"begin_heading": 80, "driveability": "forward", "use": "road"}])),
            road_named(&["Out"]),
        ])
    }

    #[test]
    fn a_roundabout_is_told_by_its_exit_in_place_of_the_bends_of_the_line() {
        // One road leaves before the one taken, and one only comes in.
        let limits = roundabout(&json!([
            {"begin_heading": 180, "driveability": "forward", "use": "road"},
            {"begin_heading": 170, "driveability": "backward", "use": "road"},
        ]));
        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line()).unwrap();

        for limits in [&limits, &kept] {
            let found = told(limits, vec![turn(105.0), turn(295.0), turn(360.0)]);
            let kinds: Vec<_> = found.iter().map(|m| (m.at.get(), m.kind)).collect();
            assert_eq!(
                kinds,
                [
                    (100.0, ManeuverKind::Roundabout { exit: 2 }),
                    (300.0, ManeuverKind::OffRamp),
                    (360.0, ManeuverKind::Turn)
                ]
            );
            for told in &found[..2] {
                assert_eq!(told.street, Some(street(Some("Out"), None)));
            }
        }
    }

    #[test]
    fn a_turn_at_a_junction_close_to_a_roundabout_is_still_told() {
        let way = |at: f64, name: &str| Way {
            at: Meters::new(at),
            leaves: None,
            street: street(Some(name), None),
        };
        let signs = RoadSigns {
            ways: vec![way(80.0, "Before"), way(300.0, "Out"), way(320.0, "Next")],
            circles: vec![Circle {
                at: Meters::new(100.0),
                end: Meters::new(300.0),
                exit: 2,
                to_left: false,
            }],
        };

        let found = signs.applied([82.0, 105.0, 200.0, 295.0, 318.0].map(turn).to_vec());

        let told: Vec<_> = found
            .iter()
            .map(|m| {
                let name = m.street.as_ref().and_then(|street| street.name.as_deref());
                (m.at.get(), m.kind, name)
            })
            .collect();
        assert_eq!(
            told,
            [
                (82.0, ManeuverKind::Turn, Some("Before")),
                (100.0, ManeuverKind::Roundabout { exit: 2 }, Some("Out")),
                (300.0, ManeuverKind::OffRamp, Some("Out")),
                (318.0, ManeuverKind::Turn, Some("Next")),
            ]
        );
    }

    #[test]
    fn a_short_roundabout_is_told_once_and_one_left_to_the_left_says_so() {
        let left = |name: &str, end: i32| {
            let mut road = ring(&json!([]));
            road["end_heading"] = json!(end);
            road["names"] = json!([name]);
            road
        };
        let short = facts(vec![
            road_named(&["In"]),
            left("Ring", 90),
            road_named(&["Out"]),
        ]);
        assert_eq!(told(&short, Vec::new()).len(), 1);

        let long = facts(vec![
            road_named(&["In"]),
            left("Ring", 90),
            left("Ring", 150),
            road_named(&["Out"]),
        ]);
        let kept = RoadLimits::from_bytes(&long.to_bytes(), &line()).unwrap();
        for limits in [&long, &kept] {
            let found = told(limits, Vec::new());
            assert_eq!(found[1].modifier, Some(Modifier::SlightLeft));
        }
    }

    #[test]
    fn a_roundabout_whose_exits_cannot_be_counted_is_told_by_its_street_alone() {
        for unsure in [
            json!([{"begin_heading": 180, "driveability": "forward", "use": "road",
                "road_class": "service_other"}]),
            json!([{"driveability": "forward", "use": "road"}]),
        ] {
            let limits = roundabout(&unsure);
            let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line()).unwrap();
            for limits in [&limits, &kept] {
                let found = told(limits, vec![turn(105.0), turn(295.0)]);
                assert_eq!(found.len(), 2);
                assert_eq!(found[0].kind, ManeuverKind::Roundabout { exit: 0 });
                assert_eq!(found[0].street, Some(street(Some("Out"), None)));
            }
        }
    }

    #[test]
    fn a_turn_is_not_told_the_street_the_driver_is_on() {
        // A side road is passed at 100 m, and the street changes at 200 m.
        let mut passed = road_named(&["First"]);
        passed["end_node"] = json!({"intersecting_edges": [
            {"begin_heading": 180, "driveability": "both", "use": "road"}]});
        let limits = facts(vec![
            passed,
            road_named(&["First"]),
            road_named(&["Second"]),
        ]);

        let found = told(&limits, vec![turn(165.0)]);
        assert_eq!(found[0].street, Some(street(Some("Second"), None)));

        let both = RoadSigns {
            ways: [(90.0, "First"), (120.0, "Second"), (130.0, "Second")]
                .map(|(at, name)| Way {
                    at: Meters::new(at),
                    leaves: None,
                    street: street(Some(name), None),
                })
                .to_vec(),
            circles: Vec::new(),
        };
        let near = both.way_near(Meters::new(128.0)).unwrap();
        assert!((near.at.get() - 120.0).abs() < f64::EPSILON);
    }

    #[test]
    fn long_and_damaged_signs_are_bounded() {
        let long = "a".repeat(5_000);
        let limits = facts(vec![road_named(&["A"]), road_named(&[&long])]);
        let found = told(&limits, vec![turn(100.0)]);
        let name = found[0].street.as_ref().unwrap().name.as_ref().unwrap();
        assert!(name.chars().count() < 300);

        for damaged in [
            "w\t900\t-\t\t\t\t",
            "w\t100\tz\t\t\t\t",
            "w\t100\t-\ta",
            "o\t100\t50\t2\tr",
            "o\t100\t200\t16\tr",
            "o\t100\t200\t2",
        ] {
            let kept = format!("dwlimits5,400\n{damaged}\n");
            assert!(
                RoadLimits::from_bytes(kept.as_bytes(), &line()).is_err(),
                "{damaged}"
            );
        }
    }

    #[test]
    fn limits_kept_before_signs_were_asked_about_are_read_and_asked_again() {
        let old =
            RoadLimits::from_bytes(b"dwlimits3,400\n0,100,60,s\nj,200,l,0\n", &line()).unwrap();

        assert!(!old.is_whole());
        assert_eq!(old.signs(), None);
        assert_eq!(old.decisions().len(), 1);
    }

    #[test]
    fn a_route_counts_forks_as_turns_and_one_place_once() {
        let fork_at = |at| fork(Meters::new(at), Keep::Left);
        let maneuvers = vec![fork_at(100.0), turn(200.0), fork_at(200.0)];
        let route = Route::new(line(), maneuvers, SegmentTable::default()).unwrap();

        assert_eq!(route.turn_count(), 2);
    }
}
