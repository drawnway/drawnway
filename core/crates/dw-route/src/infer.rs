//! Maneuvers guessed from the shape of a line alone, for a drawn route with no map data.
//!
//! The heading before and after each point is compared over a short window. A change that is
//! large and concentrated is a turn. A change that keeps growing with the window is a bend in
//! the road, which is not announced. The thresholds are starting values to tune on real drives.

use dw_geo::{Meters, Polyline};

use crate::{Maneuver, ManeuverKind, Modifier};

/// Distance looked at on each side of a point.
const WINDOW_M: f64 = 30.0;
/// A tighter window. In a turn it sees nearly the same change as the full window.
const TIGHT_WINDOW_M: f64 = 15.0;
/// Distance between the points examined.
const STEP_M: f64 = 10.0;
/// Smallest heading change announced.
const MIN_TURN_DEGREES: f64 = 25.0;
/// Share of the change the tight window must see for the change to count as a turn.
const CONCENTRATION: f64 = 0.75;

/// A departure, an arrival and the turns in between, in order along the line.
#[must_use]
pub fn infer_maneuvers(line: &Polyline) -> Vec<Maneuver> {
    let length = line.length().get();
    let mut maneuvers = vec![plain(0.0, ManeuverKind::Depart)];
    // The strongest point of the turn being scanned: where it is and its signed change.
    let mut current: Option<(f64, f64)> = None;
    let mut along = WINDOW_M;
    while along <= length - WINDOW_M {
        let change = heading_change(line, along, WINDOW_M);
        let tight = heading_change(line, along, TIGHT_WINDOW_M);
        let is_turn =
            change.abs() >= MIN_TURN_DEGREES && tight.abs() >= CONCENTRATION * change.abs();
        if is_turn {
            if current.is_none_or(|(_, strongest)| change.abs() > strongest.abs()) {
                current = Some((along, change));
            }
        } else if let Some((at, strongest)) = current.take() {
            maneuvers.push(turn(at, strongest));
        }
        along += STEP_M;
    }
    if let Some((at, strongest)) = current {
        maneuvers.push(turn(at, strongest));
    }
    maneuvers.push(plain(length, ManeuverKind::Arrive));
    maneuvers
}

/// Signed change of heading at a point, in `-180.0..=180.0`. Positive is to the right.
fn heading_change(line: &Polyline, along: f64, window: f64) -> f64 {
    let here = line.point_at(Meters::new(along));
    let before = line
        .point_at(Meters::new(along - window))
        .bearing_to(here)
        .degrees();
    let after = here
        .bearing_to(line.point_at(Meters::new(along + window)))
        .degrees();
    let change = (after - before).rem_euclid(360.0);
    if change > 180.0 {
        change - 360.0
    } else {
        change
    }
}

fn turn(at: f64, change: f64) -> Maneuver {
    let right = change > 0.0;
    let modifier = match change.abs() {
        size if size >= 160.0 => Modifier::UTurn,
        size if size >= 120.0 => {
            if right {
                Modifier::SharpRight
            } else {
                Modifier::SharpLeft
            }
        }
        size if size >= 45.0 => {
            if right {
                Modifier::Right
            } else {
                Modifier::Left
            }
        }
        _ => {
            if right {
                Modifier::SlightRight
            } else {
                Modifier::SlightLeft
            }
        }
    };
    Maneuver {
        at: Meters::new(at),
        kind: ManeuverKind::Turn,
        modifier: Some(modifier),
        street: None,
    }
}

fn plain(at: f64, kind: ManeuverKind) -> Maneuver {
    Maneuver {
        at: Meters::new(at),
        kind,
        modifier: None,
        street: None,
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

    /// Builds a line from steps in meters east and north of the equator origin.
    fn line(steps: &[(f64, f64)]) -> Polyline {
        let degree = 111_195.0;
        let (mut east, mut north) = (0.0, 0.0);
        let mut points = vec![LatLng::new(0.0, 0.0).unwrap()];
        for (d_east, d_north) in steps {
            east += d_east;
            north += d_north;
            points.push(LatLng::new(north / degree, east / degree).unwrap());
        }
        Polyline::new(points).unwrap()
    }

    fn turns(line: &Polyline) -> Vec<(f64, Modifier)> {
        infer_maneuvers(line)
            .into_iter()
            .filter(|m| m.kind == ManeuverKind::Turn)
            .map(|m| (m.at.get(), m.modifier.unwrap()))
            .collect()
    }

    #[test]
    fn a_straight_line_only_departs_and_arrives() {
        let maneuvers = infer_maneuvers(&line(&[(500.0, 0.0), (500.0, 0.0)]));
        let kinds: Vec<ManeuverKind> = maneuvers.iter().map(|m| m.kind).collect();
        assert_eq!(kinds, vec![ManeuverKind::Depart, ManeuverKind::Arrive]);
        assert!((maneuvers[1].at.get() - 1_000.0).abs() < 1.0);
    }

    #[test]
    fn finds_a_left_and_a_right_at_the_corners() {
        // East, north (a left), east again (a right).
        let found = turns(&line(&[(400.0, 0.0), (0.0, 300.0), (400.0, 0.0)]));
        assert_eq!(found.len(), 2, "{found:?}");
        assert_eq!(found[0].1, Modifier::Left);
        assert!((found[0].0 - 400.0).abs() <= STEP_M, "{found:?}");
        assert_eq!(found[1].1, Modifier::Right);
        assert!((found[1].0 - 700.0).abs() <= STEP_M, "{found:?}");
    }

    #[test]
    fn two_turns_the_same_way_close_together_are_both_found() {
        let found = turns(&line(&[(300.0, 0.0), (0.0, 50.0), (-300.0, 0.0)]));
        assert_eq!(
            found.iter().map(|t| t.1).collect::<Vec<_>>(),
            vec![Modifier::Left, Modifier::Left]
        );
    }

    #[test]
    fn classifies_slight_sharp_and_u_turns() {
        let slight = turns(&line(&[(300.0, 0.0), (300.0, -160.0)]));
        assert_eq!(
            slight.iter().map(|t| t.1).collect::<Vec<_>>(),
            vec![Modifier::SlightRight]
        );
        let sharp = turns(&line(&[(300.0, 0.0), (-300.0, 200.0)]));
        assert_eq!(
            sharp.iter().map(|t| t.1).collect::<Vec<_>>(),
            vec![Modifier::SharpLeft]
        );
        let back = turns(&line(&[(300.0, 0.0), (-300.0, 1.0)]));
        assert_eq!(
            back.iter().map(|t| t.1).collect::<Vec<_>>(),
            vec![Modifier::UTurn]
        );
    }

    #[test]
    fn a_bend_in_the_road_is_not_a_turn() {
        // A quarter circle of 150 m radius, one point every 5 degrees.
        let mut steps = vec![(300.0, 0.0)];
        let radius = 150.0_f64;
        let mut previous = (0.0, 0.0);
        for degrees in (5..=90).step_by(5) {
            let angle = f64::from(degrees).to_radians();
            let point = (radius * angle.sin(), radius * (1.0 - angle.cos()));
            steps.push((point.0 - previous.0, point.1 - previous.1));
            previous = point;
        }
        steps.push((0.0, 300.0));
        assert_eq!(turns(&line(&steps)), vec![]);
    }

    #[test]
    fn a_tight_bend_changes_the_heading_enough_and_still_is_not_a_turn() {
        // A quarter of a circle of 60 m, in pieces of about 5 m, between two straight roads.
        let mut steps = vec![(200.0, 0.0)];
        let on_circle = |piece: i32| (f64::from(piece) * 5.0).to_radians().sin_cos();
        for piece in 0..18 {
            let ((sin, cos), (next_sin, next_cos)) = (on_circle(piece), on_circle(piece + 1));
            steps.push((60.0 * (next_sin - sin), 60.0 * (cos - next_cos)));
        }
        steps.push((0.0, 200.0));
        assert_eq!(turns(&line(&steps)), vec![]);
    }

    #[test]
    fn a_line_shorter_than_the_window_has_no_turns() {
        let maneuvers = infer_maneuvers(&line(&[(20.0, 0.0), (0.0, 20.0)]));
        assert_eq!(maneuvers.len(), 2);
    }
}
