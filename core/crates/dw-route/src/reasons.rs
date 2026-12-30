//! Why a driver would take one of the routes offered rather than another.

use dw_geo::{Meters, Seconds};

/// Two routes nearer than this in time show the same number of minutes.
const SAME_TIME_S: f64 = 60.0;
/// Two routes nearer than this in length look the same to a driver.
const SAME_LENGTH_M: f64 = 100.0;
/// One turn less is chance: a route with fewer turns has this many less than any other.
const FEWER_TURNS_BY: u32 = 2;
/// Bends are told apart from this much more road along them.
const MORE_BENDS_M: f64 = 500.0;
/// A wider route has this many more lanes on the mean than any other.
const MORE_LANES: f64 = 0.1;
/// A straighter route runs straight for this much more of its length.
const MORE_STRAIGHT: f64 = 0.03;

/// What sets one route apart from all the others offered with it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ChoiceReason {
    NoFerry,
    NoToll,
    /// The most lanes in the way driven.
    Widest,
    Fastest,
    Shortest,
    Straightest,
    /// The fewest crossings and turns without a traffic light.
    FewestUnlit,
    FewestTurns,
    NoHighway,
    Curviest,
}

/// What is known of one of the routes offered.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ChoiceFacts {
    /// Zero when the service gave none.
    pub time: Seconds,
    pub length: Meters,
    pub turns: u32,
    pub has_highway: bool,
    pub has_toll: bool,
    pub has_ferry: bool,
    /// The crossings and turns without a light. `None` until they are counted.
    pub unlit: Option<u32>,
    /// How much of it bends. `None` unless a curvy route was asked for.
    pub bends: Option<Meters>,
    /// The mean lanes in the way driven. `None` until they are counted.
    pub lanes: Option<f64>,
    /// How much of it runs straight on, from 0 to 1.
    pub straight: Option<f64>,
}

/// The reason of each route, in order. A reason belongs to one route at most, so no two are
/// told apart by the same words. `None` for a route that nothing sets apart, and for a route
/// offered alone.
#[must_use]
pub fn choice_reasons(choices: &[ChoiceFacts]) -> Vec<Option<ChoiceReason>> {
    let mut reasons = vec![None; choices.len()];
    if choices.len() < 2 {
        return reasons;
    }
    let holders = [
        // Asked for, so it is told before what comes with any route.
        (
            ChoiceReason::Curviest,
            least(choices, MORE_BENDS_M, |choice| {
                choice.bends.map(|bends| -bends.get())
            }),
        ),
        (
            ChoiceReason::NoFerry,
            only(choices, |choice| !choice.has_ferry),
        ),
        (
            ChoiceReason::NoToll,
            only(choices, |choice| !choice.has_toll),
        ),
        // The time and the length stand beside each route anyway, the width does not.
        (
            ChoiceReason::Widest,
            least(choices, MORE_LANES, |choice| {
                choice.lanes.map(|lanes| -lanes)
            }),
        ),
        (
            ChoiceReason::Fastest,
            least(choices, SAME_TIME_S, |choice| {
                Some(choice.time.get()).filter(|time| *time > 0.0)
            }),
        ),
        (
            ChoiceReason::Shortest,
            least(choices, SAME_LENGTH_M, |choice| Some(choice.length.get())),
        ),
        (
            ChoiceReason::Straightest,
            least(choices, MORE_STRAIGHT, |choice| {
                choice.straight.map(|straight| -straight)
            }),
        ),
        (
            ChoiceReason::FewestUnlit,
            least(choices, 1.0, |choice| choice.unlit.map(f64::from)),
        ),
        (
            ChoiceReason::FewestTurns,
            least(choices, f64::from(FEWER_TURNS_BY), |choice| {
                Some(f64::from(choice.turns))
            }),
        ),
        (
            ChoiceReason::NoHighway,
            only(choices, |choice| !choice.has_highway),
        ),
    ];
    for (reason, holder) in holders {
        if let Some(free) = holder
            .and_then(|index| reasons.get_mut(index))
            .filter(|taken| taken.is_none())
        {
            *free = Some(reason);
        }
    }
    reasons
}

/// The last routes taken that tell what the driver likes. What they took before no longer counts.
pub const TAKEN_KEPT: usize = 10;
/// Fewer than this for the same reason is chance.
const USUAL_FROM: usize = 3;

/// The route to put first: the one offered for the reason the driver usually takes a route for.
/// `taken` has the reasons of those they took, the latest last. `None` until most of them are for
/// one reason, and when no route is offered for it.
#[must_use]
pub fn usual_choice(offered: &[Option<ChoiceReason>], taken: &[ChoiceReason]) -> Option<usize> {
    let latest = taken
        .get(taken.len().saturating_sub(TAKEN_KEPT)..)
        .unwrap_or_default();
    let times = |reason| latest.iter().filter(|taken| **taken == reason).count();
    let usual = latest
        .iter()
        .copied()
        .find(|reason| times(*reason) >= USUAL_FROM && 2 * times(*reason) > latest.len())?;
    offered.iter().position(|reason| *reason == Some(usual))
}

/// The one route that `holds`, when there is exactly one.
fn only(choices: &[ChoiceFacts], holds: impl Fn(&ChoiceFacts) -> bool) -> Option<usize> {
    let mut holding = choices
        .iter()
        .enumerate()
        .filter(|(_, choice)| holds(choice));
    let (index, _) = holding.next()?;
    holding.next().is_none().then_some(index)
}

/// The route with the least of something, when every other has at least `margin` more. `None`
/// when it is not known of all of them.
fn least(
    choices: &[ChoiceFacts],
    margin: f64,
    amount: impl Fn(&ChoiceFacts) -> Option<f64>,
) -> Option<usize> {
    let amounts = choices.iter().map(amount).collect::<Option<Vec<f64>>>()?;
    let (index, least) = amounts
        .iter()
        .copied()
        .enumerate()
        .min_by(|a, b| a.1.total_cmp(&b.1))?;
    amounts
        .iter()
        .enumerate()
        .all(|(other, amount)| other == index || amount - least >= margin)
        .then_some(index)
}

/// The road to name each route by: the one it runs longest on among those no other route
/// takes, else the one it runs longest on. `roads` holds the roads of each route, the longest
/// first.
#[must_use]
pub fn telling_roads(roads: &[Vec<String>]) -> Vec<Option<String>> {
    roads
        .iter()
        .enumerate()
        .map(|(index, own)| {
            let taken = |road: &String| {
                roads
                    .iter()
                    .enumerate()
                    .any(|(other, theirs)| other != index && theirs.contains(road))
            };
            own.iter()
                .find(|road| !taken(road))
                .or_else(|| own.first())
                .cloned()
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_kind_of_route_mostly_taken_goes_first() {
        use ChoiceReason::{Fastest, NoToll, Shortest, Widest};
        let offered = [Some(Fastest), None, Some(Widest)];
        assert_eq!(usual_choice(&offered, &[Widest; 3]), Some(2));
        // Twice is chance, and half of them is no habit.
        assert_eq!(usual_choice(&offered, &[Widest; 2]), None);
        let half = [Widest, Fastest, Widest, Fastest, Widest, Shortest];
        assert_eq!(usual_choice(&offered, &half), None);
        // None is offered for it this time.
        assert_eq!(usual_choice(&offered, &[NoToll; 5]), None);
        assert_eq!(usual_choice(&offered, &[]), None);
    }

    #[test]
    fn a_new_habit_takes_the_place_of_the_old_one() {
        use ChoiceReason::{Fastest, Widest};
        let offered = [Some(Fastest), Some(Widest)];
        let mut taken = vec![Widest; 30];
        taken.extend([Fastest; 5]);
        assert_eq!(usual_choice(&offered, &taken), None);
        taken.push(Fastest);
        assert_eq!(usual_choice(&offered, &taken), Some(0));
    }

    fn route(minutes: f64, km: f64) -> ChoiceFacts {
        ChoiceFacts {
            time: Seconds::new(minutes * 60.0),
            length: Meters::new(km * 1_000.0),
            turns: 9,
            has_highway: false,
            has_toll: false,
            has_ferry: false,
            unlit: None,
            bends: None,
            lanes: None,
            straight: None,
        }
    }

    #[test]
    fn wide_and_straight_routes_are_told_as_such() {
        let along = |lanes, straight| ChoiceFacts {
            lanes: Some(lanes),
            straight: Some(straight),
            ..route(20.0, 5.0)
        };
        assert_eq!(
            choice_reasons(&[along(1.8, 0.7), along(2.4, 0.5)]),
            [Some(ChoiceReason::Straightest), Some(ChoiceReason::Widest)]
        );
        assert_eq!(
            choice_reasons(&[along(2.4, 0.51), along(2.35, 0.5)]),
            [None, None]
        );
        // The widest one is not known while one is still to be counted.
        let uncounted = ChoiceFacts {
            lanes: None,
            ..along(0.0, 0.5)
        };
        assert_eq!(choice_reasons(&[along(3.0, 0.5), uncounted]), [None, None]);
    }

    #[test]
    fn the_curviest_route_is_told_as_such_where_curves_were_asked_for() {
        let bending = |bends| ChoiceFacts {
            bends: Some(Meters::new(bends)),
            ..route(20.0, 5.0)
        };
        assert_eq!(
            choice_reasons(&[bending(4_000.0), bending(1_000.0)]),
            [Some(ChoiceReason::Curviest), None]
        );
        assert_eq!(
            choice_reasons(&[bending(1_200.0), bending(1_000.0)]),
            [None, None]
        );
    }

    #[test]
    fn three_routes_of_one_trip_have_three_reasons() {
        let quiet = ChoiceFacts {
            unlit: Some(1),
            ..route(20.0, 5.7)
        };
        let fast = ChoiceFacts {
            unlit: Some(4),
            ..route(18.0, 5.5)
        };
        let short = ChoiceFacts {
            unlit: Some(6),
            ..route(20.0, 5.1)
        };
        assert_eq!(
            choice_reasons(&[fast, short, quiet]),
            [
                Some(ChoiceReason::Fastest),
                Some(ChoiceReason::Shortest),
                Some(ChoiceReason::FewestUnlit)
            ]
        );
    }

    #[test]
    fn routes_that_look_the_same_are_given_no_reason() {
        assert_eq!(
            choice_reasons(&[route(18.0, 5.50), route(18.5, 5.55)]),
            [None, None]
        );
        assert_eq!(choice_reasons(&[route(18.0, 5.5)]), [None]);
        assert_eq!(choice_reasons(&[]), []);
    }

    #[test]
    fn a_count_not_known_of_every_route_sets_none_apart() {
        let known = ChoiceFacts {
            unlit: Some(0),
            ..route(18.0, 5.5)
        };
        assert_eq!(choice_reasons(&[known, route(18.0, 5.5)]), [None, None]);
        // A time the service did not give is not the least time.
        assert_eq!(
            choice_reasons(&[route(0.0, 5.5), route(18.0, 5.5)]),
            [None, None]
        );
    }

    #[test]
    fn the_only_route_off_a_toll_says_so_before_being_the_shortest() {
        let toll = ChoiceFacts {
            has_toll: true,
            ..route(18.0, 9.0)
        };
        assert_eq!(
            choice_reasons(&[toll, route(30.0, 5.0)]),
            [Some(ChoiceReason::Fastest), Some(ChoiceReason::NoToll)]
        );
    }

    #[test]
    fn a_route_is_named_by_a_road_the_others_do_not_take() {
        let roads = |names: &[&str]| names.iter().map(|name| (*name).to_owned()).collect();
        assert_eq!(
            telling_roads(&[
                roads(&["Avenida Paulista", "Rua Augusta"]),
                roads(&["Avenida Paulista", "Avenida Brasil"]),
                roads(&["Avenida Paulista"]),
                roads(&[]),
            ]),
            [
                Some("Rua Augusta".to_owned()),
                Some("Avenida Brasil".to_owned()),
                Some("Avenida Paulista".to_owned()),
                None
            ]
        );
    }
}
