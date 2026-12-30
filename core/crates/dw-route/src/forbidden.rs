//! What a stretch where the law lets no car through means for setting off.

use dw_geo::Meters;

use crate::check::ProblemKind;

/// Stretches closer than this are one piece of trouble: there is no road to join between them.
const JOINED_M: f64 = 60.0;

impl ProblemKind {
    /// Where the law lets no car through. Not the driver's to keep, unlike a street on their own list.
    #[must_use]
    pub const fn is_forbidden(self) -> bool {
        match self {
            Self::WrongWay | Self::NotForCars | Self::BannedTurn | Self::ClosedNow => true,
            Self::NoRoad
            | Self::LowBridge
            | Self::NarrowRoad
            | Self::WeakRoad
            | Self::RefusedStreet
            | Self::RefusedSpot
            | Self::RefusedArea => false,
        }
    }

    /// A limit of the map the vehicle does not meet. The map can be wrong, so the driver may keep
    /// the route.
    #[must_use]
    pub const fn is_of_size(self) -> bool {
        matches!(self, Self::LowBridge | Self::NarrowRoad | Self::WeakRoad)
    }
}

/// A stretch of the line with a problem.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Stretch {
    pub kind: ProblemKind,
    pub from: Meters,
    pub to: Meters,
}

/// Which of `found` have to be recalculated, by their place in it: the forbidden stretches, with
/// those that have no road right beside them. A way around that had to come back to the line
/// where it lies on no road could not be found.
#[must_use]
pub fn to_be_recalculated(found: &[Stretch]) -> Vec<usize> {
    let mut in_order: Vec<(usize, &Stretch)> = found
        .iter()
        .enumerate()
        .filter(|(_, one)| one.kind.is_forbidden() || one.kind == ProblemKind::NoRoad)
        .collect();
    in_order.sort_by(|(_, one), (_, other)| one.from.get().total_cmp(&other.from.get()));
    let mut taken: Vec<usize> = Vec::new();
    // One after the other with no room between them, so that a chain of them is taken whole.
    let chains = in_order
        .chunk_by(|(_, one), (_, next)| next.from.get() - one.to.get() <= JOINED_M)
        .filter(|chain| chain.iter().any(|(_, one)| one.kind.is_forbidden()));
    for chain in chains {
        taken.extend(chain.iter().map(|&(index, _)| index));
    }
    taken.sort_unstable();
    taken
}

/// How far the driver's request for a way around got.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WayAround {
    /// The answer is on its way.
    Asked,
    /// The corrected line is there.
    Found,
    /// There is none.
    NoneFound,
    /// It could not be asked for: no network, no answer, or too many stretches.
    Unknown,
}

/// What a forbidden stretch means for setting off.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Forbidden {
    /// The line enters none.
    None,
    /// A way around may be had: the trip waits for it.
    First,
    /// The corrected line is there and the one as drawn is chosen: the trip waits for the other
    /// choice.
    Choose,
    /// Nobody knows of a way around. The driver is told and may go.
    Unsolved,
    /// There is no way around. The driver is told and may go.
    Remains,
}

impl Forbidden {
    /// `on_line` is what is on the line that is open, and `corrected` says that this is the line
    /// with the ways around in it. `way` is none until the driver asks for one.
    pub fn of(
        on_line: impl IntoIterator<Item = ProblemKind>,
        corrected: bool,
        way: Option<WayAround>,
    ) -> Self {
        if !on_line.into_iter().any(ProblemKind::is_forbidden) {
            return Self::None;
        }
        if corrected {
            return Self::Remains;
        }
        match way {
            None | Some(WayAround::Asked) => Self::First,
            Some(WayAround::Found) => Self::Choose,
            Some(WayAround::Unknown) => Self::Unsolved,
            Some(WayAround::NoneFound) => Self::Remains,
        }
    }

    /// Whether the trip may start.
    #[must_use]
    pub const fn lets_go(self) -> bool {
        match self {
            Self::First | Self::Choose => false,
            Self::None | Self::Unsolved | Self::Remains => true,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stretch(kind: ProblemKind, from: f64, to: f64) -> Stretch {
        Stretch {
            kind,
            from: Meters::new(from),
            to: Meters::new(to),
        }
    }

    #[test]
    fn only_what_the_law_forbids_has_to_be_recalculated() {
        let found = [
            stretch(ProblemKind::RefusedStreet, 0.0, 50.0),
            stretch(ProblemKind::WrongWay, 400.0, 450.0),
            stretch(ProblemKind::LowBridge, 460.0, 470.0),
            stretch(ProblemKind::ClosedNow, 900.0, 950.0),
        ];
        assert_eq!(to_be_recalculated(&found), [1, 3]);
    }

    #[test]
    fn a_limit_of_size_is_asked_about_and_not_forbidden() {
        for kind in [
            ProblemKind::LowBridge,
            ProblemKind::NarrowRoad,
            ProblemKind::WeakRoad,
        ] {
            assert!(kind.is_of_size() && !kind.is_forbidden(), "{kind:?}");
        }
        assert!(!ProblemKind::WrongWay.is_of_size());
        assert!(!ProblemKind::NoRoad.is_of_size());
    }

    #[test]
    fn a_chain_with_no_road_beside_a_forbidden_stretch_goes_with_it_whole() {
        let found = [
            stretch(ProblemKind::NoRoad, 700.0, 800.0),
            stretch(ProblemKind::NoRoad, 0.0, 100.0),
            stretch(ProblemKind::NoRoad, 160.0, 200.0),
            stretch(ProblemKind::WrongWay, 250.0, 300.0),
            stretch(ProblemKind::NoRoad, 360.0, 400.0),
        ];
        assert_eq!(to_be_recalculated(&found), [1, 2, 3, 4]);
        let apart = [
            stretch(ProblemKind::WrongWay, 0.0, 100.0),
            stretch(ProblemKind::NoRoad, 160.1, 200.0),
        ];
        assert_eq!(to_be_recalculated(&apart), [0]);
        assert_eq!(to_be_recalculated(&apart[1..]), [] as [usize; 0]);
    }

    #[test]
    fn the_trip_waits_only_where_the_driver_can_still_get_a_way_around() {
        let of = |corrected, way| Forbidden::of([ProblemKind::BannedTurn], corrected, way);
        for (way, means, goes) in [
            (None, Forbidden::First, false),
            (Some(WayAround::Asked), Forbidden::First, false),
            (Some(WayAround::Found), Forbidden::Choose, false),
            (Some(WayAround::Unknown), Forbidden::Unsolved, true),
            (Some(WayAround::NoneFound), Forbidden::Remains, true),
        ] {
            assert_eq!(of(false, way), means, "{way:?}");
            assert_eq!(means.lets_go(), goes, "{way:?}");
            assert_eq!(of(true, way), Forbidden::Remains, "{way:?}");
        }
        let kept = [ProblemKind::NoRoad, ProblemKind::RefusedArea];
        assert_eq!(Forbidden::of(kept, false, None), Forbidden::None);
        assert!(Forbidden::None.lets_go());
    }
}
