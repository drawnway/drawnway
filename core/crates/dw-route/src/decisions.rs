//! The places along a line where a driver can take the wrong road although the line hardly
//! bends: a fork, a ramp that leaves beside the road, or two streets on the same side. They
//! come from the roads the map service says leave each junction, never from the shape of the
//! line, and they are told as maneuvers of their own.

use dw_geo::Meters;
use serde_json::Value;

use crate::check::{MAX_EDGES, NOT_FOR_CARS};
use crate::{Maneuver, ManeuverKind, Modifier};

/// Up to this change of direction a road is kept to. Past it, it is turned into.
const KEEP_MAX_DEG: f64 = 45.0;
/// Two roads out of a junction closer than this can be taken for one another.
const RIVAL_DEG: f64 = 45.0;
/// After a turn, the roads must be closer than this for the side to be told.
const RIVAL_AFTER_TURN_DEG: f64 = 35.0;
/// Another road this far from straight ahead is no rival of one kept to.
const AHEAD_DEG: f64 = 60.0;
/// The road taken is plainly the one ahead when the other bends off by this much more.
const PLAINLY_AHEAD_DEG: f64 = 20.0;
/// With this many other roads to take, any turn deserves a picture.
const MANY_OTHERS: usize = 3;
/// A side road this short before a turn, on the same side, can be taken by mistake.
const EARLY_ROAD_M: f64 = 40.0;
/// How far off straight a road must be to count as one to the side.
const SIDE_DEG: f64 = 30.0;
/// The bend of the line that belongs to a junction is found within this distance of it.
pub(crate) const SAME_PLACE_M: f64 = 40.0;
/// A fork takes the place of a bend of the line only this close to it. One farther off is a
/// turn of its own.
const OWN_BEND_M: f64 = 15.0;
/// Two maneuvers this close to an end of the line are left to the departure and the arrival.
pub(crate) const END_M: f64 = 5.0;
/// More roads than this do not meet at one place.
pub(crate) const MAX_ROADS: usize = 16;
pub(crate) const MAX_DECISIONS: usize = 5_000;

/// Which of the roads close to one another is the one to take.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Keep {
    Left,
    /// Between two others.
    Middle,
    Right,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Choice {
    /// The road divides ahead.
    Fork(Keep),
    /// The road turned into is one of two on that side: the turn, then the side to keep to.
    TurnThenKeep(Keep),
    /// Nothing more to say than the turn, but it is easily missed: worth a picture.
    Turn,
}

/// One junction where a wrong road is easily taken.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Decision {
    pub at: Meters,
    pub choice: Choice,
    /// How far the road taken is from straight ahead, positive to the right.
    pub turn_deg: f64,
}

/// What the answer tells of the junctions of the line.
pub(crate) struct Junctions {
    /// In route order.
    pub(crate) decisions: Vec<Decision>,
    /// Around each junction told without the directions of its roads, in route order. Nothing
    /// is known of these, which is not the same as nothing to decide.
    pub(crate) unknown: Vec<(f64, f64)>,
}

/// A road of the answer, as far as its junctions need it.
pub(crate) struct Road<'a> {
    /// As the answer has it.
    pub(crate) raw: &'a Value,
    /// Of the part the line takes.
    pub(crate) length_m: f64,
    /// Where on the whole road that part begins and ends, as a share of it. A line that starts
    /// in the middle of a road takes only the rest of it.
    part: (f64, f64),
    pub(crate) begin: Option<f64>,
    pub(crate) end: Option<f64>,
    pub(crate) kind: Kind<'a>,
    pub(crate) roundabout: bool,
    /// The other roads at its end.
    pub(crate) others: &'a [Value],
    /// The roads at its end are told in a form that cannot be read.
    unreadable: bool,
}

impl Road<'_> {
    /// Meters left to the end of the part taken, from a share of the whole road.
    fn left_m(&self, share: f64) -> f64 {
        let (from, to) = self.part;
        let taken = to - from;
        if taken > 0.0 {
            self.length_m * ((to - share) / taken).clamp(0.0, 1.0)
        } else {
            0.0
        }
    }

    /// Whether the answer tells which way each road at its end leaves. One that cars may not
    /// take needs no direction.
    pub(crate) fn tells_others(&self) -> bool {
        !self.unreadable
            && self.others.iter().all(|road| {
                way_of(road).is_some()
                    && (!may_be_taken(road) || heading(road, "begin_heading").is_some())
            })
    }
}

#[derive(Clone, Copy, PartialEq)]
pub(crate) struct Kind<'a> {
    pub(crate) class: Option<&'a str>,
    pub(crate) used_as: Option<&'a str>,
}

impl<'a> Kind<'a> {
    pub(crate) fn of(road: &'a Value) -> Self {
        let text = |key: &str| road.get(key).and_then(Value::as_str);
        Self {
            class: text("road_class"),
            used_as: text("use"),
        }
    }

    /// The lower, the more important. A class not known is as minor as they come.
    pub(crate) fn rank(self) -> usize {
        const ORDER: [&str; 7] = [
            "motorway",
            "trunk",
            "primary",
            "secondary",
            "tertiary",
            "unclassified",
            "residential",
        ];
        ORDER
            .iter()
            .position(|&class| Some(class) == self.class)
            .unwrap_or(ORDER.len())
    }

    fn leads_off(self) -> bool {
        matches!(self.used_as, Some("ramp" | "turn_channel"))
    }
}

/// Another road a car can take at a junction, `turn` degrees from straight ahead.
#[derive(Clone, Copy)]
pub(crate) struct Other<'a> {
    pub(crate) turn: f64,
    pub(crate) kind: Kind<'a>,
}

/// One junction of the line.
struct Node<'a> {
    at: f64,
    turn: f64,
    from: Kind<'a>,
    to: Kind<'a>,
    others: Vec<Other<'a>>,
}

/// How far round `to` is from `from`, in `-180.0..180.0`, positive to the right.
pub(crate) fn turn_between(from: f64, to: f64) -> f64 {
    (to - from + 180.0).rem_euclid(360.0) - 180.0
}

fn heading(road: &Value, key: &str) -> Option<f64> {
    road.get(key).and_then(Value::as_f64)
}

pub(crate) fn road(edge: &Value) -> Road<'_> {
    // Left out by the service where no other road meets the line.
    let told = edge
        .get("end_node")
        .and_then(|node| node.get("intersecting_edges"));
    let others = told
        .and_then(Value::as_array)
        .map_or(&[][..], Vec::as_slice);
    let share = |key: &str| edge.get(key).and_then(Value::as_f64);
    Road {
        raw: edge,
        part: (
            share("source_percent_along").unwrap_or(0.0),
            share("target_percent_along").unwrap_or(1.0),
        ),
        length_m: edge.get("length").and_then(Value::as_f64).unwrap_or(0.0) * 1_000.0,
        begin: heading(edge, "begin_heading"),
        end: heading(edge, "end_heading"),
        kind: Kind::of(edge),
        roundabout: edge.get("roundabout").and_then(Value::as_bool) == Some(true),
        others,
        unreadable: told.is_some_and(|told| !told.is_array()),
    }
}

/// Which way the road may be driven. The service leaves it out for a road no car may take, as a
/// crossing on foot. None when it is there in a form that cannot be read.
pub(crate) fn way_of(road: &Value) -> Option<&str> {
    match road.as_object()?.get("driveability") {
        None => Some("none"),
        Some(way) => way
            .as_str()
            .filter(|way| matches!(*way, "forward" | "backward" | "both" | "none")),
    }
}

/// Whether a road leaves the junction and cars may take it that way. One that only comes in
/// cannot be taken by mistake, and neither is a yard or a bicycle path a way on.
fn may_be_taken(road: &Value) -> bool {
    let open = matches!(way_of(road), Some("forward" | "both"));
    let kind = Kind::of(road);
    let for_cars = kind.class != Some("service_other")
        && kind
            .used_as
            .is_none_or(|used| !NOT_FOR_CARS.contains(&used));
    open && for_cars
}

/// A road that may be taken by mistake, and how far it turns from the way in.
pub(crate) fn other(road: &Value, arrive: f64) -> Option<Other<'_>> {
    let turn = turn_between(arrive, heading(road, "begin_heading")?);
    may_be_taken(road).then(|| Other {
        turn,
        kind: Kind::of(road),
    })
}

/// Whether the answer tells the directions of the roads. One that does not says nothing about
/// the junctions, and the service is asked again another time.
pub(crate) fn tells_junctions(edges: &[Value]) -> bool {
    edges.is_empty()
        || edges
            .iter()
            .any(|edge| heading(edge, "begin_heading").is_some())
}

/// The last point of the line on each road: how far along the line it is, and how far along
/// the road, as a share of it.
fn last_points(points: &[(f64, &Value)], roads: usize) -> Vec<Option<(f64, f64)>> {
    let mut last = vec![None; roads.min(MAX_EDGES)];
    for (along, point) in points {
        let slot = point
            .get("edge_index")
            .and_then(Value::as_u64)
            .and_then(|index| last.get_mut(usize::try_from(index).ok()?));
        let share = point.get("distance_along_edge").and_then(Value::as_f64);
        if let (Some(slot), Some(share)) = (slot, share) {
            *slot = Some((*along, share.clamp(0.0, 1.0)));
        }
    }
    last
}

/// How far along the line each road but the last ends, in the order of the roads. None before
/// the first point seen.
pub(crate) fn road_ends(roads: &[Road<'_>], points: &[(f64, &Value)]) -> Vec<Option<f64>> {
    let last = last_points(points, roads.len());
    let mut end: Option<f64> = None;
    roads
        .iter()
        .take(roads.len().saturating_sub(1))
        .enumerate()
        .map(|(index, road)| {
            // A road too short for a point of its own starts where the one before it ended.
            end = last
                .get(index)
                .copied()
                .flatten()
                .map(|(along, share)| along + road.left_m(share))
                .or_else(|| end.map(|end| end + road.length_m))
                .map(|at| end.map_or(at, |before| at.max(before)));
            end
        })
        .collect()
}

/// The junctions the line passes with another road to take, and where those are of which the
/// directions were not told, both in route order.
fn nodes<'a>(
    edges: &'a [Value],
    points: &[(f64, &Value)],
    length: f64,
) -> (Vec<Node<'a>>, Vec<f64>) {
    let roads: Vec<Road<'a>> = edges.iter().map(road).collect();
    let mut found = Vec::new();
    let mut unknown = Vec::new();
    for (pair, end) in roads.windows(2).zip(road_ends(&roads, points)) {
        let [from, to] = pair else { continue };
        let Some(at) = end.filter(|_| from.unreadable || !from.others.is_empty()) else {
            continue;
        };
        // A roundabout is told by its exit, not by each road that leaves it.
        if from.roundabout || to.roundabout || !(END_M..=length - END_M).contains(&at) {
            continue;
        }
        // The roads told alone could give the wrong side.
        if !from.tells_others() {
            unknown.push(at);
            continue;
        }
        let (Some(arrive), Some(leave)) = (from.end, to.begin) else {
            unknown.push(at);
            continue;
        };
        let others: Vec<Other<'a>> = from
            .others
            .iter()
            .take(MAX_ROADS)
            .filter_map(|road| other(road, arrive))
            .collect();
        if !others.is_empty() {
            found.push(Node {
                at,
                turn: turn_between(arrive, leave),
                from: from.kind,
                to: to.kind,
                others,
            });
        }
    }
    (found, unknown)
}

/// Whether anyone would go on along the road taken without being told: it is the one ahead,
/// or the same road goes on and only a lesser one or a ramp leaves it.
fn is_plain(node: &Node<'_>, other: &Other<'_>) -> bool {
    let (taken, left) = (node.turn.abs(), other.turn.abs());
    let lesser =
        other.kind.rank() > node.to.rank() || (other.kind.leads_off() && !node.to.leads_off());
    taken + PLAINLY_AHEAD_DEG < left || (taken <= left && node.from == node.to && lesser)
}

/// Where the road taken lies among its rivals. None without any.
pub(crate) fn keep_among<'a>(
    turn: f64,
    rivals: impl Iterator<Item = &'a Other<'a>>,
) -> Option<Keep> {
    let (mut left, mut right) = (false, false);
    for rival in rivals {
        if turn_between(turn, rival.turn) < 0.0 {
            left = true;
        } else {
            right = true;
        }
    }
    match (left, right) {
        (true, true) => Some(Keep::Middle),
        (true, false) => Some(Keep::Right),
        (false, true) => Some(Keep::Left),
        (false, false) => None,
    }
}

fn choice_at(node: &Node<'_>, before: &[Node<'_>]) -> Option<Choice> {
    let apart = |other: &Other<'_>| turn_between(node.turn, other.turn).abs();
    if node.turn.abs() <= KEEP_MAX_DEG {
        let rivals = node.others.iter().filter(|other| {
            apart(other) <= RIVAL_DEG && other.turn.abs() <= AHEAD_DEG && !is_plain(node, other)
        });
        return keep_among(node.turn, rivals).map(Choice::Fork);
    }
    let same_side = |turn: f64| turn.signum() * node.turn.signum() > 0.0;
    let beside = node.others.iter().filter(|other| {
        apart(other) <= RIVAL_AFTER_TURN_DEG
            && same_side(other.turn)
            && other.turn.abs() > KEEP_MAX_DEG
    });
    match keep_among(node.turn, beside) {
        Some(keep @ (Keep::Left | Keep::Right)) => return Some(Choice::TurnThenKeep(keep)),
        Some(Keep::Middle) => return Some(Choice::Turn),
        None => {}
    }
    let early_road = before
        .iter()
        .rev()
        .take_while(|earlier| node.at - earlier.at <= EARLY_ROAD_M)
        .take(MAX_ROADS)
        .flat_map(|earlier| &earlier.others)
        .any(|other| same_side(other.turn) && other.turn.abs() > SIDE_DEG);
    let hard = early_road
        || node.others.len() >= MANY_OTHERS
        || node.others.iter().any(|other| apart(other) <= RIVAL_DEG);
    hard.then_some(Choice::Turn)
}

/// The decisions along a line of `length` meters, from the roads of the answer and the points
/// of the line matched to them, each with how far along the line it is.
pub(crate) fn decisions(edges: &[Value], points: &[(f64, &Value)], length: f64) -> Junctions {
    let (nodes, unknown) = nodes(edges, points, length);
    let decisions = nodes
        .iter()
        .enumerate()
        .filter_map(|(index, node)| {
            let choice = choice_at(node, nodes.get(..index)?)?;
            Some(Decision {
                // Whole meters, as it is kept, so that both give the same maneuvers.
                at: Meters::new(node.at.round()),
                choice,
                turn_deg: node.turn,
            })
        })
        .take(MAX_DECISIONS)
        .collect();
    let around = |at: f64| {
        (
            (at - SAME_PLACE_M).max(0.0),
            (at + SAME_PLACE_M).min(length),
        )
    };
    Junctions {
        decisions,
        unknown: unknown.into_iter().map(around).collect(),
    }
}

/// The letter a choice is kept as.
pub(crate) const fn kept_choice(choice: Choice) -> char {
    match choice {
        Choice::Fork(Keep::Left) => 'l',
        Choice::Fork(Keep::Middle) => 'm',
        Choice::Fork(Keep::Right) => 'r',
        Choice::TurnThenKeep(Keep::Left) => 'L',
        Choice::TurnThenKeep(Keep::Middle) => 'M',
        Choice::TurnThenKeep(Keep::Right) => 'R',
        Choice::Turn => 't',
    }
}

/// One line of the kept form: `j`, the distance in whole meters, the letter and the turn in
/// whole degrees.
pub(crate) fn kept_decision(row: &str) -> Option<Decision> {
    let mut fields = row.strip_prefix("j,")?.split(',');
    let at = fields.next()?.parse::<u32>().ok()?;
    let choice = match fields.next()? {
        "l" => Choice::Fork(Keep::Left),
        "m" => Choice::Fork(Keep::Middle),
        "r" => Choice::Fork(Keep::Right),
        "L" => Choice::TurnThenKeep(Keep::Left),
        "M" => Choice::TurnThenKeep(Keep::Middle),
        "R" => Choice::TurnThenKeep(Keep::Right),
        "t" => Choice::Turn,
        _ => return None,
    };
    let turn = fields.next()?.parse::<i16>().ok()?;
    (-180..=180).contains(&turn).then_some(Decision {
        at: Meters::new(f64::from(at)),
        choice,
        turn_deg: f64::from(turn),
    })
}

pub(crate) fn fork(at: Meters, keep: Keep) -> Maneuver {
    Maneuver {
        at,
        kind: ManeuverKind::Fork,
        modifier: Some(match keep {
            Keep::Left => Modifier::SlightLeft,
            // A fork straight on is one between two others.
            Keep::Middle => Modifier::Straight,
            Keep::Right => Modifier::SlightRight,
        }),
        street: None,
    }
}

/// The turn guessed from the line that belongs to a junction: the nearest one that `fits`.
fn turn_near(
    maneuvers: &[Maneuver],
    at: Meters,
    fits: impl Fn(&Maneuver) -> bool,
) -> Option<usize> {
    let away = |maneuver: &Maneuver| (maneuver.at.get() - at.get()).abs();
    maneuvers
        .iter()
        .enumerate()
        .filter(|(_, maneuver)| {
            maneuver.kind == ManeuverKind::Turn && away(maneuver) <= SAME_PLACE_M && fits(maneuver)
        })
        .min_by(|a, b| away(a.1).total_cmp(&away(b.1)))
        .map(|(index, _)| index)
}

/// Whether a turn goes to the same side as a decision.
const fn is_to_side(turn: &Maneuver, turn_deg: f64) -> bool {
    match turn.modifier {
        Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => turn_deg < 0.0,
        Some(Modifier::SharpRight | Modifier::Right | Modifier::SlightRight) => turn_deg > 0.0,
        Some(Modifier::UTurn) => true,
        _ => false,
    }
}

/// Whether a bend of the line is the one of the fork itself, and not a turn just beside it.
fn is_of_fork(bend: &Maneuver, decision: &Decision) -> bool {
    let turn_deg = decision.turn_deg;
    if (bend.at.get() - decision.at.get()).abs() > OWN_BEND_M {
        return false;
    }
    match bend.modifier {
        Some(Modifier::SlightLeft) => turn_deg <= 0.0,
        Some(Modifier::SlightRight) => turn_deg >= 0.0,
        Some(Modifier::Left) => turn_deg <= -SIDE_DEG,
        Some(Modifier::Right) => turn_deg >= SIDE_DEG,
        _ => false,
    }
}

/// Whether a maneuver already tells the driver which road to take where the way divides.
const fn tells_the_way(kind: ManeuverKind) -> bool {
    matches!(
        kind,
        ManeuverKind::Fork
            | ManeuverKind::Merge
            | ManeuverKind::OnRamp
            | ManeuverKind::OffRamp
            | ManeuverKind::Roundabout { .. }
    )
}

/// Adds to the maneuvers of a route what the junctions of the map ask of the driver. What a
/// routing service already told of a place is left as it is.
pub(crate) fn with_decisions(maneuvers: &[Maneuver], decisions: &[Decision]) -> Vec<Maneuver> {
    let mut told = maneuvers.to_vec();
    let mut forks = Vec::new();
    for decision in decisions {
        let known = maneuvers.iter().any(|maneuver| {
            tells_the_way(maneuver.kind)
                && (maneuver.at.get() - decision.at.get()).abs() <= SAME_PLACE_M
        });
        if known {
            continue;
        }
        match decision.choice {
            Choice::Fork(keep) => {
                let own = turn_near(&told, decision.at, |bend| is_of_fork(bend, decision));
                let of_service = own
                    .and_then(|index| told.get(index))
                    .is_some_and(|bend| bend.street.is_some());
                // A turn with a street came from a service, which knows the place better.
                if of_service {
                    continue;
                }
                if let Some(index) = own {
                    told.remove(index);
                }
                forks.push(fork(decision.at, keep));
            }
            // With no bend found the line is too coarse there: the turn is not made up.
            Choice::TurnThenKeep(keep) => {
                let turn = turn_near(&told, decision.at, |turn| {
                    is_to_side(turn, decision.turn_deg)
                });
                // Two junctions beside one turn could ask for both sides of it.
                let at = turn
                    .and_then(|index| told.get(index))
                    .map(|turn| turn.at)
                    .filter(|at| forks.iter().all(|fork: &Maneuver| fork.at != *at));
                forks.extend(at.map(|at| fork(at, keep)));
            }
            Choice::Turn => {}
        }
    }
    told.extend(forks);
    // The sort is stable, so a fork at the place of its turn stays after it.
    told.sort_by(|a, b| a.at.get().total_cmp(&b.at.get()));
    told
}

/// Whether one of the decisions is at a maneuver.
pub(crate) fn is_decision(decisions: &[Decision], at: Meters) -> bool {
    let from = decisions.partition_point(|decision| decision.at.get() < at.get() - SAME_PLACE_M);
    decisions
        .get(from)
        .is_some_and(|decision| decision.at.get() <= at.get() + SAME_PLACE_M)
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::StreetName;

    /// A road that ends in a direction, at a junction with others that leave it.
    fn edge(begin: i32, end: i32, used_as: &str, class: &str, others: &[(i32, &str)]) -> Value {
        let others: Vec<Value> = others
            .iter()
            .map(|(heading, way)| {
                json!({"begin_heading": heading, "driveability": way, "use": "road", "road_class": "secondary"})
            })
            .collect();
        json!({"length": 0.1, "begin_heading": begin, "end_heading": end, "use": used_as,
            "road_class": class, "end_node": {"intersecting_edges": others}})
    }

    fn found(edges: &[Value]) -> Vec<Decision> {
        judged(edges).decisions
    }

    fn judged(edges: &[Value]) -> Junctions {
        // One point in the middle of each road of 100 m.
        let points: Vec<(f64, Value)> = (0..edges.len())
            .map(|index| {
                let along = f64::from(u32::try_from(index).unwrap()) * 100.0 + 50.0;
                (
                    along,
                    json!({"edge_index": index, "distance_along_edge": 0.5}),
                )
            })
            .collect();
        let points: Vec<(f64, &Value)> = points.iter().map(|(at, point)| (*at, point)).collect();
        decisions(
            edges,
            &points,
            f64::from(u32::try_from(points.len()).unwrap()) * 100.0,
        )
    }

    /// What is decided coming in at `arrive` and going out at `leave`.
    fn at_junction(arrive: i32, leave: i32, others: &[(i32, &str)]) -> Option<Choice> {
        let edges = [
            edge(arrive, arrive, "road", "secondary", others),
            edge(leave, leave, "road", "secondary", &[]),
        ];
        found(&edges).first().map(|decision| decision.choice)
    }

    #[test]
    fn a_road_that_divides_with_hardly_a_bend_is_a_fork() {
        let fork = |keep| Some(Choice::Fork(keep));
        // Headings measured at real junctions.
        for (arrive, leave, other, keep) in [
            (351, 0, 344, Keep::Right),
            (5, 337, 21, Keep::Left),
            (336, 3, 336, Keep::Right),
            (204, 192, 206, Keep::Left),
            (151, 137, 151, Keep::Left),
            (147, 110, 151, Keep::Left),
            (76, 115, 76, Keep::Right),
        ] {
            let choice = at_junction(arrive, leave, &[(other, "forward")]);
            assert_eq!(choice, fork(keep), "{arrive} to {leave}");
        }
        let between = at_junction(0, 0, &[(340, "both"), (18, "forward")]);
        assert_eq!(between, fork(Keep::Middle));
    }

    #[test]
    fn a_turn_into_one_of_two_roads_side_by_side_says_which() {
        let others = [(222, "forward"), (341, "forward")];
        assert_eq!(
            at_junction(340, 237, &others),
            Some(Choice::TurnThenKeep(Keep::Right))
        );
        assert_eq!(
            at_junction(340, 222, &[(237, "forward")]),
            Some(Choice::TurnThenKeep(Keep::Left))
        );
    }

    #[test]
    fn a_junction_with_a_road_of_unknown_direction_is_not_judged_by_the_others() {
        let mut first = edge(
            0,
            0,
            "road",
            "secondary",
            &[(20, "forward"), (40, "forward")],
        );
        let after = edge(30, 30, "road", "secondary", &[]);
        let whole = found(&[first.clone(), after.clone()]);
        assert_eq!(whole[0].choice, Choice::Fork(Keep::Middle));

        let others = &mut first["end_node"]["intersecting_edges"];
        others[0].as_object_mut().unwrap().remove("begin_heading");
        assert_eq!(found(&[first.clone(), after.clone()]), []);

        // One closed to cars does not matter, whichever way it goes.
        first["end_node"]["intersecting_edges"][0]["driveability"] = json!("none");
        let left = found(&[first, after]);
        assert_eq!(left[0].choice, Choice::Fork(Keep::Left));
    }

    #[test]
    fn a_road_with_no_way_for_cars_does_not_hide_the_junction() {
        let mut first = edge(
            0,
            0,
            "road",
            "secondary",
            &[(20, "forward"), (40, "forward")],
        );
        let after = edge(30, 30, "road", "secondary", &[]);
        // As the service answers for a crossing on foot: with no word on driving.
        first["end_node"]["intersecting_edges"]
            .as_array_mut()
            .unwrap()
            .push(json!({"begin_heading": 90, "use": "pedestrian_crossing", "road_class": "service_other"}));
        assert_eq!(found(&[first, after])[0].choice, Choice::Fork(Keep::Middle));
    }

    #[test]
    fn a_junction_told_in_a_form_that_cannot_be_read_is_not_judged() {
        let mut first = edge(30, 30, "road", "secondary", &[]);
        let after = edge(30, 30, "road", "secondary", &[]);
        assert!(road(&first).tells_others());

        // Left out where no other road meets the line.
        first["end_node"] = json!({});
        assert!(road(&first).tells_others());
        let roads = |others: Value| {
            let mut first = first.clone();
            first["end_node"] = json!({"intersecting_edges": others});
            [first, after.clone()]
        };
        let way_not_told = json!([{"driveability": null, "use": "road"}]);
        for others in [json!("damaged"), Value::Null, json!([null]), way_not_told] {
            let edges = roads(others);
            assert!(!road(&edges[0]).tells_others());
            let Junctions { decisions, unknown } = judged(&edges);
            assert_eq!(decisions, []);
            assert_eq!(unknown.len(), 1);
        }
        // Closed for certain, so no direction is missed.
        let closed = roads(json!([{"driveability": "none", "use": "road"}]));
        assert_eq!(judged(&closed).unknown, []);
    }

    #[test]
    fn a_road_nobody_would_take_by_mistake_is_no_decision() {
        // To the side, coming in only, or closed to cars.
        assert_eq!(at_junction(49, 52, &[(301, "forward")]), None);
        assert_eq!(at_junction(63, 58, &[(351, "both")]), None);
        assert_eq!(at_junction(351, 0, &[(344, "backward")]), None);
        assert_eq!(at_junction(351, 0, &[(344, "none")]), None);
        // An ordinary corner.
        assert_eq!(at_junction(0, 90, &[(0, "both"), (270, "both")]), None);
    }

    #[test]
    fn the_same_road_going_on_past_a_lesser_one_is_plain() {
        let past = |class: &str| {
            let edges = [
                edge(0, 0, "road", class, &[(12, "forward")]),
                edge(0, 0, "road", class, &[]),
            ];
            found(&edges).len()
        };
        assert_eq!(past("motorway"), 0);
        assert_eq!(past("secondary"), 1);
    }

    #[test]
    fn a_side_road_just_before_the_turn_deserves_a_picture() {
        let mut first = edge(0, 0, "road", "secondary", &[(90, "both")]);
        first["length"] = json!(0.08);
        let mut short = edge(0, 0, "road", "secondary", &[(0, "both")]);
        short["length"] = json!(0.03);
        let edges = [first, short, edge(90, 90, "road", "secondary", &[])];
        let points = [json!({"edge_index": 0, "distance_along_edge": 0.0})];
        let choices: Vec<_> = decisions(&edges, &[(0.0, &points[0])], 500.0)
            .decisions
            .iter()
            .map(|decision| (decision.at.get().round(), decision.choice))
            .collect();
        assert_eq!(choices, [(110.0, Choice::Turn)]);
    }

    #[test]
    fn a_roundabout_is_left_to_its_exit() {
        let mut ring = edge(0, 0, "road", "secondary", &[(20, "forward")]);
        ring["roundabout"] = json!(true);
        assert_eq!(found(&[ring, edge(340, 340, "road", "secondary", &[])]), []);
    }

    fn turn(at: f64, modifier: Modifier) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind: ManeuverKind::Turn,
            modifier: Some(modifier),
            street: None,
        }
    }

    fn decision(at: f64, choice: Choice, turn_deg: f64) -> Decision {
        Decision {
            at: Meters::new(at),
            choice,
            turn_deg,
        }
    }

    fn told(maneuvers: &[Maneuver]) -> Vec<(f64, ManeuverKind, Option<Modifier>)> {
        maneuvers
            .iter()
            .map(|maneuver| (maneuver.at.get(), maneuver.kind, maneuver.modifier))
            .collect()
    }

    #[test]
    fn decisions_take_their_place_among_the_turns() {
        use ManeuverKind::{Fork, Turn};
        let turns = [
            turn(100.0, Modifier::SlightLeft),
            turn(300.0, Modifier::Left),
            turn(500.0, Modifier::Right),
        ];
        let decisions = [
            decision(110.0, Choice::Fork(Keep::Left), -28.0),
            decision(200.0, Choice::Fork(Keep::Right), 9.0),
            decision(305.0, Choice::TurnThenKeep(Keep::Right), -103.0),
            // Beside a turn the other way, which stays.
            decision(490.0, Choice::Fork(Keep::Left), -8.0),
        ];
        let expected = [
            (110.0, Fork, Some(Modifier::SlightLeft)),
            (200.0, Fork, Some(Modifier::SlightRight)),
            (300.0, Turn, Some(Modifier::Left)),
            (300.0, Fork, Some(Modifier::SlightRight)),
            (490.0, Fork, Some(Modifier::SlightLeft)),
            (500.0, Turn, Some(Modifier::Right)),
        ];
        assert_eq!(told(&with_decisions(&turns, &decisions)), expected);
    }

    #[test]
    fn what_a_routing_service_told_is_not_told_twice() {
        let mut ramp = turn(100.0, Modifier::SlightRight);
        ramp.kind = ManeuverKind::OnRamp;
        let mut named = turn(300.0, Modifier::SlightRight);
        named.street = Some(StreetName::default());
        let came = [ramp, named];
        let decisions = [
            decision(105.0, Choice::Fork(Keep::Right), 20.0),
            decision(300.0, Choice::Fork(Keep::Right), 20.0),
        ];
        assert_eq!(told(&with_decisions(&came, &decisions)), told(&came));
    }

    #[test]
    fn a_decision_is_kept_and_read_again() {
        for keep in [Keep::Left, Keep::Middle, Keep::Right] {
            for choice in [Choice::Fork(keep), Choice::TurnThenKeep(keep), Choice::Turn] {
                let row = format!("j,120,{},-103", kept_choice(choice));
                assert_eq!(kept_decision(&row), Some(decision(120.0, choice, -103.0)));
            }
        }
        for damaged in ["j,1,x,0", "j,-1,l,0", "j,1,l,400", "j,1,l", "1,2,50,s"] {
            assert_eq!(kept_decision(damaged), None, "{damaged}");
        }
    }

    fn maneuver(kind: ManeuverKind, at: f64, modifier: Modifier) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind,
            modifier: Some(modifier),
            street: None,
        }
    }

    #[test]
    fn a_fork_leaves_the_turn_after_it_alone() {
        let turn = maneuver(ManeuverKind::Turn, 235.0, Modifier::Left);

        let all = with_decisions(
            std::slice::from_ref(&turn),
            &[decision(200.0, Choice::Fork(Keep::Left), -35.0)],
        );

        assert_eq!(
            all,
            [
                maneuver(ManeuverKind::Fork, 200.0, Modifier::SlightLeft),
                turn
            ]
        );
    }

    #[test]
    fn a_turn_gets_one_side_to_keep_to_and_only_from_a_junction_that_turns_its_way() {
        let turn = maneuver(ManeuverKind::Turn, 200.0, Modifier::Right);
        let keep = |at, side, deg| decision(at, Choice::TurnThenKeep(side), deg);

        let all = with_decisions(
            std::slice::from_ref(&turn),
            &[
                keep(180.0, Keep::Right, -90.0),
                keep(195.0, Keep::Left, 90.0),
                keep(205.0, Keep::Right, 90.0),
            ],
        );

        assert_eq!(
            all,
            [
                turn,
                maneuver(ManeuverKind::Fork, 200.0, Modifier::SlightLeft)
            ]
        );
    }
}
