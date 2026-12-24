//! The junctions of a route worth a look before leaving.

use dw_geo::Meters;

use crate::{Maneuver, ManeuverKind, Modifier};

/// The most junctions one rehearsal shows, about six seconds each.
pub const MAX_REHEARSED: usize = 5;

/// Two maneuvers nearer than this leave no time to think between them.
const RIGHT_AFTER_M: f64 = 90.0;

/// The maneuvers easiest to get wrong, in the order they are driven, as places in the list.
///
/// Told from the maneuvers alone, so it needs no map: one that comes right after another, a
/// fork, a roundabout left at its third exit or later, an exit, a sharp turn.
#[must_use]
pub fn rehearsal(maneuvers: &[Maneuver]) -> Vec<usize> {
    let mut hard: Vec<(u32, usize)> = maneuvers
        .iter()
        .enumerate()
        .filter_map(|(index, maneuver)| {
            let follows = index
                .checked_sub(1)
                .and_then(|before| maneuvers.get(before))
                .is_some_and(|before| {
                    asks_for_something(before) && nearer(before.at, maneuver.at, RIGHT_AFTER_M)
                });
            let score = hardness(maneuver)? + if follows { 3 } else { 0 };
            (score > 0).then_some((score, index))
        })
        .collect();
    // The hardest are kept. Of two as hard, the one driven first.
    hard.sort_by_key(|&(score, index)| (std::cmp::Reverse(score), index));
    hard.truncate(MAX_REHEARSED);
    let mut places: Vec<usize> = hard.into_iter().map(|(_, index)| index).collect();
    places.sort_unstable();
    places
}

fn nearer(from: Meters, to: Meters, reach: f64) -> bool {
    to.get() - from.get() <= reach
}

fn asks_for_something(maneuver: &Maneuver) -> bool {
    hardness(maneuver).is_some()
}

/// How easily a maneuver is got wrong by itself. `None` when there is nothing to do there.
fn hardness(maneuver: &Maneuver) -> Option<u32> {
    match maneuver.kind {
        ManeuverKind::Depart
        | ManeuverKind::Continue
        | ManeuverKind::Arrive
        | ManeuverKind::Stop => None,
        ManeuverKind::Roundabout { exit } => Some(if exit >= 3 { 3 } else { 1 }),
        ManeuverKind::Fork | ManeuverKind::OffRamp => Some(2),
        ManeuverKind::Turn | ManeuverKind::Merge | ManeuverKind::OnRamp => {
            let sharp = matches!(
                maneuver.modifier,
                Some(Modifier::UTurn | Modifier::SharpLeft | Modifier::SharpRight)
            );
            Some(if sharp { 2 } else { 0 })
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(meters: f64, kind: ManeuverKind, modifier: Modifier) -> Maneuver {
        Maneuver {
            at: Meters::new(meters),
            kind,
            modifier: Some(modifier),
            street: None,
        }
    }

    #[test]
    fn a_route_with_three_hard_junctions_shows_the_three_in_order() {
        let route = [
            at(0.0, ManeuverKind::Depart, Modifier::Straight),
            at(300.0, ManeuverKind::Turn, Modifier::Left),
            at(900.0, ManeuverKind::Turn, Modifier::Right),
            // Right after the one before.
            at(960.0, ManeuverKind::Turn, Modifier::Left),
            at(2_000.0, ManeuverKind::Fork, Modifier::SlightLeft),
            at(
                3_000.0,
                ManeuverKind::Roundabout { exit: 4 },
                Modifier::Left,
            ),
            at(4_000.0, ManeuverKind::Arrive, Modifier::Straight),
        ];
        assert_eq!(rehearsal(&route), [3, 4, 5]);
    }

    #[test]
    fn a_plain_route_has_nothing_to_rehearse() {
        let route = [
            at(0.0, ManeuverKind::Depart, Modifier::Straight),
            // Leaving is not a junction, however near the first turn is.
            at(30.0, ManeuverKind::Turn, Modifier::Left),
            at(900.0, ManeuverKind::Arrive, Modifier::Straight),
        ];
        assert_eq!(rehearsal(&route), Vec::<usize>::new());
        assert_eq!(rehearsal(&[]), Vec::<usize>::new());
    }

    #[test]
    fn the_hardest_are_kept_when_there_are_too_many() {
        let mut route: Vec<Maneuver> = (0..8)
            .map(|n| {
                at(
                    f64::from(n) * 1_000.0,
                    ManeuverKind::Fork,
                    Modifier::SlightLeft,
                )
            })
            .collect();
        route.push(at(7_050.0, ManeuverKind::Turn, Modifier::SharpLeft));
        assert_eq!(rehearsal(&route), [0, 1, 2, 3, 8]);
    }
}
