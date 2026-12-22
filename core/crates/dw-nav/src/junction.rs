//! Whether the junction of the next turn is easy to get wrong, and what it looks like.
//!
//! The roads come from the map the caller has on screen, so this works for a drawn route as
//! well as for a calculated one. Nothing here runs once per position: it is worked out once for
//! a turn.

use dw_geo::{Bearing, LatLng, Meters, Polyline};

use crate::NavConfig;

/// More ways than this out of one place is bad data, not a junction.
const MAX_BRANCHES: usize = 16;
/// Bounds on the map data looked at, so a dense town cannot make this slow.
const MAX_ROADS: usize = 600;
const MAX_ROAD_POINTS: usize = 8_000;
const MAX_NODE_CANDIDATES: usize = 64;

/// Map roads and a drawn line may differ by this much at the turn.
const NODE_SEARCH_M: f64 = 30.0;
/// A road this close to a node goes through it. Map tiles round positions by about a meter.
const TOUCH_M: f64 = 2.0;
/// Where along a road its direction out of a node is read, past any rounding of the corner.
const ARM_M: f64 = 30.0;
/// A shorter stub says nothing about where a road goes.
const MIN_ARM_M: f64 = 12.0;
/// Other places on the route this close to the node are seen by the driver as the same junction.
const CLUSTER_M: f64 = 25.0;
/// A node or a road end this close to the line is part of the route.
const ON_ROUTE_M: f64 = 8.0;
const FOLLOWS_ROUTE_M: f64 = 12.0;

/// The line is read this far from the turn, and no nearer, to skip the rounding of the corner.
const HEADING_NEAR_M: f64 = 10.0;
const HEADING_FAR_M: f64 = 40.0;

/// A map road this far off the line's bearing is not the road the route takes.
const MATCH_DEG: f64 = 35.0;
/// Two bearings this close are the same road, seen in two tiles or at two nodes.
const SAME_ROAD_DEG: f64 = 12.0;
/// Another road this close to the one taken can be mistaken for it.
const NEAR_BRANCH_DEG: f64 = 45.0;
/// Both this close to straight ahead make a fork.
const FORK_DEG: f64 = 45.0;
const STRAIGHT_DEG: f64 = 30.0;
/// From this many ways out, anything but straight on needs a picture.
const MANY_BRANCHES: usize = 4;

/// One way out of a junction, as seen by the driver arriving at it.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct JunctionBranch {
    /// Degrees from straight ahead, in `-180.0..=180.0`. Positive is to the right. The way the
    /// driver came in by is at 180 and is not listed.
    pub turn_deg: f64,
    pub taken: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct JunctionView {
    pub branches: Vec<JunctionBranch>,
}

/// How far before a turn its junction is shown: from where the driver is told to get ready.
#[must_use]
pub fn junction_show_from(config: &NavConfig, speed_mps: f64) -> Meters {
    Meters::new(config.prepare_m.max(config.prepare_seconds * speed_mps))
}

/// Decides whether a junction needs a picture. `arrive` is the direction of travel into it,
/// `leave` the direction of the route out of it, and `roads` the direction of every road
/// leaving the node, the one driven in by included. None when the junction is plain, or when
/// the roads do not agree with the route, since a wrong picture is worse than none.
#[must_use]
pub fn classify_junction(
    arrive: Bearing,
    leave: Bearing,
    roads: &[Bearing],
    roundabout: bool,
) -> Option<JunctionView> {
    if roads.len() > MAX_BRANCHES {
        return None;
    }
    let taken = closest(roads, leave, None)?;
    let came_by = closest(roads, arrive.reversed(), Some(taken));
    let mut kept: Vec<Bearing> = roads.get(taken).copied().into_iter().collect();
    for (index, &road) in roads.iter().enumerate() {
        let is_way_in =
            came_by == Some(index) || road.difference(arrive.reversed()) < SAME_ROAD_DEG;
        if !is_way_in
            && kept
                .iter()
                .all(|seen| seen.difference(road) >= SAME_ROAD_DEG)
        {
            kept.push(road);
        }
    }
    let (&way, others) = kept.split_first()?;
    if !is_hard(arrive, way, others, roundabout) {
        return None;
    }
    let branches = kept
        .iter()
        .enumerate()
        .map(|(index, &road)| JunctionBranch {
            turn_deg: turn_between(arrive, road),
            taken: index == 0,
        })
        .collect();
    Some(JunctionView { branches })
}

fn closest(roads: &[Bearing], target: Bearing, skip: Option<usize>) -> Option<usize> {
    roads
        .iter()
        .enumerate()
        .filter(|&(index, road)| Some(index) != skip && road.difference(target) <= MATCH_DEG)
        .min_by(|a, b| a.1.difference(target).total_cmp(&b.1.difference(target)))
        .map(|(index, _)| index)
}

fn is_hard(arrive: Bearing, taken: Bearing, others: &[Bearing], roundabout: bool) -> bool {
    if others.is_empty() {
        return false;
    }
    let off_straight = turn_between(arrive, taken).abs();
    roundabout
        || others
            .iter()
            .any(|road| road.difference(taken) <= NEAR_BRANCH_DEG)
        || (off_straight <= FORK_DEG
            && others
                .iter()
                .any(|&road| turn_between(arrive, road).abs() <= FORK_DEG))
        || (others.len() + 1 >= MANY_BRANCHES && off_straight > STRAIGHT_DEG)
}

fn turn_between(from: Bearing, to: Bearing) -> f64 {
    (to.degrees() - from.degrees() + 180.0).rem_euclid(360.0) - 180.0
}

/// The picture for the turn at `at` along `line`, from the drivable `roads` of the map around
/// it. `line` may be just the stretch of the route around the turn.
#[must_use]
pub fn junction_view(
    line: &Polyline,
    at: Meters,
    roads: &[Vec<LatLng>],
    roundabout: bool,
) -> Option<JunctionView> {
    let at = at.get();
    let length = line.length().get();
    if !(HEADING_NEAR_M..=length - HEADING_NEAR_M).contains(&at)
        || roads.len() > MAX_ROADS
        || roads.iter().map(Vec::len).sum::<usize>() > MAX_ROAD_POINTS
    {
        return None;
    }
    let point = |along: f64| line.point_at(Meters::new(along.clamp(0.0, length)));
    let arrive = point(at - HEADING_FAR_M).bearing_to(point(at - HEADING_NEAR_M));
    let leave = point(at + HEADING_NEAR_M).bearing_to(point(at + HEADING_FAR_M));
    let roads: Vec<Polyline> = roads
        .iter()
        .filter_map(|road| Polyline::new(road.clone()).ok())
        .collect();
    let arms = arms_around(line, point(at), &roads)?;
    classify_junction(arrive, leave, &arms, roundabout)
}

/// The directions out of the junction at the turn: the node nearest to it, then the side roads
/// of nodes just before and after it on the route.
fn arms_around(line: &Polyline, turn: LatLng, roads: &[Polyline]) -> Option<Vec<Bearing>> {
    let distance = |point: &LatLng| point.distance_to(turn).get();
    let mut candidates: Vec<(f64, LatLng)> = roads
        .iter()
        .flat_map(Polyline::points)
        .chain([&turn])
        .map(|point| (distance(point), *point))
        .filter(|&(away, _)| away <= NODE_SEARCH_M)
        .collect();
    candidates.sort_by(|a, b| a.0.total_cmp(&b.0));
    candidates.truncate(MAX_NODE_CANDIDATES);
    let mut nodes = candidates.iter().filter_map(|&(_, node)| {
        let arms = arms_at(node, roads);
        is_junction(&arms).then_some((node, arms))
    });
    let (main, arms) = nodes.next()?;
    let mut all: Vec<Bearing> = arms.iter().map(|&(bearing, _)| bearing).collect();
    for (node, arms) in nodes {
        if node.distance_to(main).get() > CLUSTER_M || line.project(node).lateral.get() > ON_ROUTE_M
        {
            continue;
        }
        for (bearing, end) in arms {
            let side_road = line.project(end).lateral.get() > FOLLOWS_ROUTE_M;
            if side_road
                && all
                    .iter()
                    .all(|seen| seen.difference(bearing) >= SAME_ROAD_DEG)
            {
                all.push(bearing);
            }
        }
    }
    Some(all)
}

/// Three directions that differ: two are only a road going on.
fn is_junction(arms: &[(Bearing, LatLng)]) -> bool {
    let mut seen: Vec<Bearing> = Vec::new();
    for &(bearing, _) in arms {
        if seen
            .iter()
            .all(|other| other.difference(bearing) >= SAME_ROAD_DEG)
        {
            seen.push(bearing);
        }
    }
    seen.len() >= 3
}

/// For each road through `node`, the direction and far end of each way it goes from there.
fn arms_at(node: LatLng, roads: &[Polyline]) -> Vec<(Bearing, LatLng)> {
    let mut arms = Vec::new();
    for road in roads {
        let on = road.project(node);
        if on.lateral.get() > TOUCH_M {
            continue;
        }
        let (along, length) = (on.along.get(), road.length().get());
        for end in [(along + ARM_M).min(length), (along - ARM_M).max(0.0)] {
            if (end - along).abs() >= MIN_ARM_M {
                let end = road.point_at(Meters::new(end));
                arms.push((node.bearing_to(end), end));
            }
        }
    }
    arms
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A point so many meters east and north of an origin on the equator.
    fn at(east: f64, north: f64) -> LatLng {
        let degree = 111_195.0;
        LatLng::new(north / degree, east / degree).unwrap()
    }

    fn line(points: &[(f64, f64)]) -> Polyline {
        Polyline::new(points.iter().map(|&(e, n)| at(e, n)).collect()).unwrap()
    }

    fn road(points: &[(f64, f64)]) -> Vec<LatLng> {
        points.iter().map(|&(e, n)| at(e, n)).collect()
    }

    fn bearings(degrees: &[f64]) -> Vec<Bearing> {
        degrees.iter().copied().map(Bearing::new).collect()
    }

    /// Arriving northwards, with the way in at 180.
    fn classify(leave: f64, roads: &[f64]) -> Option<JunctionView> {
        classify_junction(
            Bearing::new(0.0),
            Bearing::new(leave),
            &bearings(roads),
            false,
        )
    }

    fn taken(view: &JunctionView) -> Vec<f64> {
        view.branches
            .iter()
            .filter(|branch| branch.taken)
            .map(|branch| branch.turn_deg.round())
            .collect()
    }

    #[test]
    fn a_plain_turn_needs_no_picture() {
        assert_eq!(classify(90.0, &[180.0, 90.0]), None);
        assert_eq!(classify(90.0, &[180.0, 90.0, 0.0, 270.0]), None);
        assert_eq!(classify(90.0, &[180.0, 90.0, 0.0]), None);
    }

    #[test]
    fn straight_on_at_a_crossroads_needs_no_picture() {
        assert_eq!(classify(0.0, &[180.0, 0.0, 90.0, 270.0]), None);
    }

    #[test]
    fn two_rights_close_together_show_the_one_taken() {
        let view = classify(90.0, &[180.0, 60.0, 90.0, 0.0]).unwrap();
        assert_eq!(taken(&view), vec![90.0]);
        assert_eq!(view.branches.len(), 3);
    }

    #[test]
    fn a_fork_shows_both_sides() {
        let view = classify(30.0, &[180.0, 330.0, 30.0]).unwrap();
        assert_eq!(taken(&view), vec![30.0]);
        assert!(
            view.branches
                .iter()
                .any(|b| (b.turn_deg + 30.0).abs() < 0.5)
        );
    }

    #[test]
    fn five_roads_and_a_turn_need_a_picture() {
        let view = classify(90.0, &[180.0, 90.0, 0.0, 270.0, 310.0]).unwrap();
        assert_eq!(view.branches.len(), 4);
    }

    #[test]
    fn a_roundabout_is_always_shown() {
        let roads = bearings(&[180.0, 90.0, 0.0]);
        let view = classify_junction(Bearing::new(0.0), Bearing::new(90.0), &roads, true);
        assert_eq!(taken(&view.unwrap()), vec![90.0]);
    }

    #[test]
    fn roads_that_disagree_with_the_route_or_are_too_many_give_nothing() {
        assert_eq!(classify(90.0, &[180.0, 0.0, 270.0]), None);
        assert_eq!(classify(90.0, &[]), None);
        let many: Vec<f64> = (0..20).map(|i| f64::from(i) * 18.0).collect();
        assert_eq!(classify(90.0, &many), None);
        let broken = bearings(&[f64::NAN, f64::INFINITY]);
        let view = classify_junction(Bearing::new(0.0), Bearing::new(90.0), &broken, false);
        assert_eq!(view, None);
    }

    #[test]
    fn map_roads_give_the_two_rights_of_a_drawn_turn() {
        // North, then right. A second street leaves the same node half right, and the
        // through road has no vertex at the node.
        let route = line(&[(0.0, -200.0), (0.0, 0.0), (200.0, 0.0)]);
        let roads = [
            road(&[(0.0, -200.0), (0.0, 200.0)]),
            road(&[(0.0, 0.0), (200.0, 0.0)]),
            road(&[(0.0, 0.0), (100.0, 80.0)]),
        ];
        let view = junction_view(&route, Meters::new(200.0), &roads, false).unwrap();
        assert_eq!(taken(&view), vec![90.0]);
        assert_eq!(view.branches.len(), 3);
    }

    #[test]
    fn a_side_street_just_before_the_turn_counts() {
        let route = line(&[(0.0, -200.0), (0.0, 0.0), (200.0, 0.0)]);
        let roads = [
            road(&[(0.0, -200.0), (0.0, 200.0)]),
            road(&[(-100.0, 0.0), (0.0, 0.0), (200.0, 0.0)]),
            road(&[(0.0, -20.0), (100.0, -20.0)]),
        ];
        let view = junction_view(&route, Meters::new(200.0), &roads, false);
        // It leaves to the right like the turn, so it is the same way at 90 degrees: deduped.
        assert_eq!(view, None);
        let slanted = [
            roads[0].clone(),
            roads[1].clone(),
            road(&[(0.0, -20.0), (87.0, -70.0)]),
        ];
        let view = junction_view(&route, Meters::new(200.0), &slanted, false).unwrap();
        assert_eq!(taken(&view), vec![90.0]);
    }

    #[test]
    fn a_plain_corner_on_the_map_and_unusable_input_give_nothing() {
        let route = line(&[(0.0, -200.0), (0.0, 0.0), (200.0, 0.0)]);
        let corner = [road(&[(0.0, -200.0), (0.0, 0.0), (200.0, 0.0)])];
        assert_eq!(
            junction_view(&route, Meters::new(200.0), &corner, false),
            None
        );
        assert_eq!(junction_view(&route, Meters::new(200.0), &[], false), None);
        assert_eq!(
            junction_view(&route, Meters::new(f64::NAN), &corner, false),
            None
        );
        assert_eq!(
            junction_view(&route, Meters::new(400.0), &corner, false),
            None
        );
        let huge = vec![road(&[(0.0, 0.0), (1.0, 1.0)]); MAX_ROADS + 1];
        assert_eq!(
            junction_view(&route, Meters::new(200.0), &huge, false),
            None
        );
    }

    #[test]
    fn the_picture_comes_with_the_get_ready_prompt() {
        let config = NavConfig::default();
        assert!((junction_show_from(&config, 0.0).get() - config.prepare_m).abs() < 1e-9);
        assert!((junction_show_from(&config, 30.0).get() - 600.0).abs() < 1e-9);
    }
}
