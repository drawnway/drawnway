//! The places where the line turns back along the road it came by, through a gap in the middle
//! of a wide avenue. The bend there is too long to look like a turn of the line, and as wide as
//! a hairpin of a mountain road, so they are found from the roads of the map service: the
//! direction is the opposite within a few meters, and there was a way to go straight on.

use dw_geo::Meters;
use serde_json::Value;

use crate::check::MAX_ROAD_NAMES;
use crate::decisions::{END_M, MAX_ROADS, Road, other, road, road_ends, turn_between};
use crate::{Maneuver, ManeuverKind, Modifier, RouteError};

/// The direction must change by this much for the way to be the one back.
const BACK_DEG: f64 = 150.0;
/// The longest way across the middle of an avenue.
const MAX_ACROSS_M: f64 = 60.0;
/// The roads that way can be told in.
const MAX_ROADS_ACROSS: usize = 16;
/// A road this far from straight ahead is still the way on.
const ON_DEG: f64 = 45.0;
/// The bend of the line can be found this far from where the roads meet.
const BEND_M: f64 = 15.0;
/// Two turns back this close are the same one.
const SAME_RETURN_M: f64 = 30.0;
const MAX_RETURNS: usize = 1_000;
/// Read twice, a junction is found this close to where it was. Less than a way across.
const SAME_JUNCTION_M: f64 = 2.0;
/// Begins each kept line of the returns. Alone, it says that they were asked about.
pub(crate) const KEPT_RETURN: &str = "u";

/// Where the road is left, and where it is taken the other way.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Return {
    pub(crate) from: Meters,
    pub(crate) to: Meters,
    /// The side it goes round by, which the side of the traffic decides.
    left: bool,
}

/// Whether a car could have gone on ahead where the line leaves a road. The avenue itself goes
/// on there. At a hairpin only a lesser street may, or nothing does.
fn could_go_on(road: &Road<'_>, arrive: f64) -> bool {
    road.others
        .iter()
        .take(MAX_ROADS)
        .filter_map(|next| other(next, arrive))
        .any(|next| next.turn.abs() <= ON_DEG && next.kind.rank() <= road.kind.rank())
}

fn names<'a>(road: &Road<'a>) -> &'a [Value] {
    let names = road.raw.get("names").and_then(Value::as_array);
    let names = names.map_or(&[][..], Vec::as_slice);
    names.get(..MAX_ROAD_NAMES).unwrap_or(names)
}

/// Whether both roads have names and share none: round a narrow block, not back along a road.
fn are_two_streets(left: &Road<'_>, taken: &Road<'_>) -> bool {
    let (left, taken) = (names(left), names(taken));
    !left.is_empty() && !taken.is_empty() && !left.iter().any(|name| taken.contains(name))
}

/// How far the line turns from the end of the first road to the start of the last, bend by
/// bend: left is below zero. Between opposite directions alone the side cannot be told.
fn turned(way: &[Road<'_>]) -> f64 {
    let headings: Vec<f64> = way
        .iter()
        .enumerate()
        .flat_map(|(index, road)| {
            let begin = road.begin.filter(|_| index > 0);
            let end = road.end.filter(|_| index + 1 < way.len());
            [begin, end]
        })
        .flatten()
        .collect();
    headings
        .iter()
        .zip(headings.iter().skip(1))
        .map(|(from, to)| turn_between(*from, *to))
        .sum()
}

/// Whether a way over some roads, from the first to the last, is one back along the first.
fn is_back(way: &[Road<'_>]) -> bool {
    let (Some(left), Some(taken)) = (way.first(), way.last()) else {
        return false;
    };
    let (Some(arrive), Some(leave)) = (left.end, taken.begin) else {
        return false;
    };
    turn_between(arrive, leave).abs() >= BACK_DEG
        && !way.iter().any(|road| road.roundabout)
        && !are_two_streets(left, taken)
        && could_go_on(left, arrive)
}

/// The returns along a line of `length` meters, in route order, from the roads of the answer
/// and the points of the line matched to them.
pub(crate) fn returns(edges: &[Value], points: &[(f64, &Value)], length: f64) -> Vec<Return> {
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    let ends = road_ends(&roads, points);
    let end_of = |index: usize| ends.get(index).copied().flatten();
    let mut found = Vec::new();
    // A return leaves no road before the one the return before it took.
    let mut free = 0;
    for back in 1..roads.len() {
        let Some(to) = end_of(back - 1) else { continue };
        let left = (free..back)
            .rev()
            .take(MAX_ROADS_ACROSS)
            .map_while(|index| Some((roads.get(index..=back)?, end_of(index)?)))
            .take_while(|(_, from)| to - from <= MAX_ACROSS_M)
            .find(|(way, _)| is_back(way));
        let Some((way, from)) = left else { continue };
        free = back;
        if from >= END_M && to <= length - END_M && found.len() < MAX_RETURNS {
            // Whole meters, as they are kept, so that both give the same maneuvers.
            found.push(Return {
                from: Meters::new(from.round()),
                to: Meters::new(to.round()),
                left: turned(way) < 0.0,
            });
        }
    }
    found
}

/// The junctions that were read and have no way on ahead: no return begins there.
pub(crate) fn no_way_on(edges: &[Value], points: &[(f64, &Value)]) -> Vec<Meters> {
    let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
    roads
        .iter()
        .zip(road_ends(&roads, points))
        .filter(|(road, _)| road.tells_others())
        .filter(|(road, _)| road.end.is_some_and(|arrive| !could_go_on(road, arrive)))
        .filter_map(|(_, at)| at.map(Meters::new))
        .collect()
}

/// The returns `told` by an answer, with those known `before` where it could not read the
/// junction they leave or join: one of `gaps`. One that was read and has none keeps none, and
/// so does a return left at one of `no_way_on`.
pub(crate) fn returns_filled(
    mut told: Vec<Return>,
    before: &[Return],
    gaps: &[(Meters, Meters)],
    no_way_on: &[Meters],
) -> Vec<Return> {
    let refused = |from: Meters| {
        no_way_on
            .iter()
            .any(|at| (at.get() - from.get()).abs() <= SAME_JUNCTION_M)
    };
    let unread = |at: Meters| {
        gaps.iter()
            .any(|(from, to)| (from.get()..=to.get()).contains(&at.get()))
    };
    let missed: Vec<Return> = before
        .iter()
        .filter(|back| (unread(back.from) || unread(back.to)) && !refused(back.from))
        .filter(|back| {
            !told.iter().any(|known| {
                known.from.get() <= back.to.get() + SAME_RETURN_M
                    && back.from.get() <= known.to.get() + SAME_RETURN_M
            })
        })
        .copied()
        .collect();
    told.extend(missed);
    told.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    // More than this would not be read again.
    told.truncate(MAX_RETURNS);
    told
}

/// Whether a maneuver guessed from the line, or from the junctions on the way across, is part
/// of a return. Its bend can be found a little before or after it. A turn to the other side
/// there is one of its own, as into a side street right after.
fn is_part_of(maneuver: &Maneuver, back: &Return) -> bool {
    use Modifier::{Left, Right, SharpLeft, SharpRight, SlightLeft, SlightRight, UTurn};
    if !matches!(maneuver.kind, ManeuverKind::Turn | ManeuverKind::Fork) {
        return false;
    }
    let at = maneuver.at.get();
    let away = (back.from.get() - at).max(at - back.to.get());
    let same_side = match maneuver.modifier {
        Some(UTurn) => return away <= SAME_RETURN_M,
        Some(Left | SharpLeft | SlightLeft) => back.left,
        Some(Right | SharpRight | SlightRight) => !back.left,
        _ => false,
    };
    away <= 0.0 || (same_side && maneuver.kind == ManeuverKind::Turn && away <= BEND_M)
}

/// The maneuvers with each return told as one, in place of the bends guessed from the line and
/// of the forks on the way across. What a routing service told with a street stays as it is.
pub(crate) fn with_returns(mut maneuvers: Vec<Maneuver>, returns: &[Return]) -> Vec<Maneuver> {
    for back in returns {
        let told = maneuvers
            .iter()
            .any(|maneuver| is_part_of(maneuver, back) && maneuver.street.is_some());
        if told {
            continue;
        }
        maneuvers.retain(|maneuver| !is_part_of(maneuver, back));
        let place = maneuvers.partition_point(|maneuver| maneuver.at.get() <= back.from.get());
        maneuvers.insert(
            place,
            Maneuver {
                at: back.from,
                kind: ManeuverKind::Turn,
                modifier: Some(Modifier::UTurn),
                street: None,
            },
        );
    }
    maneuvers
}

/// One line of the kept form: `u,from,to,side`, in whole meters.
pub(crate) fn kept_return(back: &Return) -> String {
    let side = if back.left { 'l' } else { 'r' };
    format!(
        "{KEPT_RETURN},{:.0},{:.0},{side}",
        back.from.get(),
        back.to.get()
    )
}

fn read_return(rest: &str) -> Option<Return> {
    let meters = |text: &str| Some(Meters::new(f64::from(text.parse::<u32>().ok()?)));
    let mut parts = rest.split(',');
    let (from, to) = (meters(parts.next()?)?, meters(parts.next()?)?);
    let left = match parts.next()? {
        "l" => true,
        "r" => false,
        _ => return None,
    };
    parts.next().is_none().then_some(Return { from, to, left })
}

/// Reads one line of [`kept_return`], or the mark alone. None for a line of something else.
pub(crate) fn keep_return(
    returns: &mut Option<Vec<Return>>,
    row: &str,
    length: f64,
) -> Option<Result<(), RouteError>> {
    if row == KEPT_RETURN {
        returns.get_or_insert_default();
        return Some(Ok(()));
    }
    let rest = row.strip_prefix(KEPT_RETURN)?.strip_prefix(',')?;
    let taken = read_return(rest).and_then(|next| {
        let kept = returns.as_mut()?;
        let after = kept.last().map_or(0.0, |last| last.to.get());
        let fits = kept.len() < MAX_RETURNS
            && next.from.get() >= after
            && next.to.get() >= next.from.get()
            && next.to.get() <= length;
        fits.then(|| kept.push(next))
    });
    Some(taken.ok_or(RouteError::UnknownFormat))
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    /// A road of `meters` that begins and ends in a direction, with the others at its end.
    fn edge(meters: f64, begin: i32, end: i32, others: &[i32]) -> Value {
        let others: Vec<Value> = others
            .iter()
            .map(|heading| {
                json!({"begin_heading": heading, "driveability": "forward", "use": "road"})
            })
            .collect();
        json!({"length": meters / 1_000.0, "begin_heading": begin, "end_heading": end,
            "use": "road", "end_node": {"intersecting_edges": others}})
    }

    fn found(edges: &[Value]) -> Vec<(f64, f64)> {
        let mut along = 0.0;
        let points: Vec<(f64, Value)> = edges
            .iter()
            .enumerate()
            .map(|(index, edge)| {
                let length = edge["length"].as_f64().unwrap() * 1_000.0;
                along += length;
                let point = json!({"edge_index": index, "distance_along_edge": 0.5});
                (along - length / 2.0, point)
            })
            .collect();
        let points: Vec<(f64, &Value)> = points.iter().map(|(at, point)| (*at, point)).collect();
        returns(edges, &points, along)
            .into_iter()
            .map(|back| (back.from.get(), back.to.get()))
            .collect()
    }

    /// The headings of a real avenue with a wide middle, where the bend is 53 m long.
    fn avenue(ahead: &[i32]) -> Vec<Value> {
        vec![
            edge(794.0, 315, 315, ahead),
            edge(30.0, 294, 225, &[]),
            edge(23.0, 225, 150, &[]),
            edge(217.0, 135, 135, &[45]),
            edge(300.0, 225, 225, &[]),
        ]
    }

    #[test]
    fn the_way_back_across_a_wide_avenue_is_a_return() {
        assert_eq!(found(&avenue(&[315])), [(794.0, 847.0)]);
    }

    #[test]
    fn a_hairpin_with_no_other_way_on_is_a_bend_of_the_road() {
        assert_eq!(found(&avenue(&[])), []);
        // A side street there is not a way to go on.
        assert_eq!(found(&avenue(&[45])), []);
    }

    #[test]
    fn a_way_back_round_a_block_or_a_roundabout_is_not_a_return() {
        let block = [
            edge(300.0, 0, 0, &[0]),
            edge(80.0, 270, 270, &[270]),
            edge(300.0, 180, 180, &[]),
        ];
        assert_eq!(found(&block), []);

        let mut circle = avenue(&[315]);
        circle[1]["roundabout"] = json!(true);
        assert_eq!(found(&circle), []);
    }

    /// The curve of a mountain road, 40 m long, with the streets that meet it where it begins
    /// and where it ends.
    fn hairpin(before: &[i32], after: &[i32]) -> [Value; 3] {
        [
            edge(300.0, 0, 0, before),
            edge(40.0, 320, 220, after),
            edge(300.0, 180, 180, &[]),
        ]
    }

    #[test]
    fn a_hairpin_with_a_lesser_street_ahead_is_a_bend_of_the_road() {
        let mut lesser = hairpin(&[0], &[]);
        for edge in &mut lesser {
            edge["road_class"] = json!("secondary");
        }
        lesser[0]["end_node"]["intersecting_edges"][0]["road_class"] = json!("residential");
        assert_eq!(found(&lesser), []);

        // The same with a road as important ahead is a way back.
        lesser[0]["end_node"]["intersecting_edges"][0]["road_class"] = json!("secondary");
        assert_eq!(found(&lesser), [(300.0, 340.0)]);
    }

    #[test]
    fn a_street_behind_the_end_of_a_hairpin_is_no_way_on() {
        assert_eq!(found(&hairpin(&[], &[0])), []);
    }

    #[test]
    fn round_a_narrow_block_there_are_two_turns_and_no_return() {
        let block = |third: &str| {
            let mut roads = [
                edge(300.0, 0, 0, &[0]),
                edge(50.0, 270, 270, &[270]),
                edge(300.0, 180, 180, &[]),
            ];
            for (road, name) in roads.iter_mut().zip(["First", "Across", third]) {
                road["names"] = json!([name]);
            }
            roads
        };
        assert_eq!(found(&block("Second")), []);
        assert_eq!(found(&block("First")), [(300.0, 350.0)]);

        // Only the first few names of a road are looked at, however many an answer gives.
        let mut many = block("First");
        many[2]["names"] = json!(["A", "B", "C", "D", "First"]);
        assert_eq!(found(&many), []);
    }

    #[test]
    fn a_turn_back_at_one_junction_is_found_and_the_next_one_is_its_own() {
        let twice = [
            edge(300.0, 0, 0, &[0]),
            edge(40.0, 180, 180, &[180]),
            edge(300.0, 0, 0, &[]),
        ];
        assert_eq!(found(&twice), [(300.0, 300.0), (340.0, 340.0)]);
    }

    fn maneuver(at: f64, kind: ManeuverKind, modifier: Modifier) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind,
            modifier: Some(modifier),
            street: None,
        }
    }

    fn back(left: bool) -> Return {
        Return {
            from: Meters::new(794.0),
            to: Meters::new(847.0),
            left,
        }
    }

    #[test]
    fn a_return_takes_the_place_of_what_was_guessed_there_and_of_nothing_else() {
        use ManeuverKind::{Fork, Turn};
        let before = maneuver(702.0, Fork, Modifier::SlightRight);
        let after = maneuver(1_064.0, Turn, Modifier::Right);
        let guessed = vec![
            before.clone(),
            maneuver(785.0, Turn, Modifier::SlightLeft),
            maneuver(824.0, Fork, Modifier::SlightLeft),
            after.clone(),
        ];

        let told = with_returns(guessed, &[back(true)]);

        let turned = maneuver(794.0, Turn, Modifier::UTurn);
        assert_eq!(told, [before, turned, after]);

        let mut named = maneuver(800.0, Turn, Modifier::UTurn);
        named.street = Some(crate::StreetName::default());
        assert_eq!(with_returns(vec![named.clone()], &[back(true)]), [named]);
    }

    #[test]
    fn a_turn_to_the_other_side_right_after_a_return_is_still_told() {
        use ManeuverKind::Turn;
        let into_a_street = maneuver(857.0, Turn, Modifier::Right);
        let turned = maneuver(794.0, Turn, Modifier::UTurn);

        let told = with_returns(vec![into_a_street.clone()], &[back(true)]);
        assert_eq!(told, [turned.clone(), into_a_street.clone()]);
        // Round by the right, the same bend is the end of the return.
        assert_eq!(with_returns(vec![into_a_street], &[back(false)]), [turned]);
    }

    #[test]
    fn the_side_of_a_return_is_the_one_it_goes_round_by() {
        let side = |edges: &[Value]| {
            let roads: Vec<Road<'_>> = edges.iter().map(road).collect();
            turned(&roads[..=3]) < 0.0
        };
        assert!(side(&avenue(&[315])));
        let mirrored = [
            edge(794.0, 45, 45, &[45]),
            edge(30.0, 66, 135, &[]),
            edge(23.0, 135, 210, &[]),
            edge(217.0, 225, 225, &[]),
        ];
        assert!(!side(&mirrored));
    }
}
