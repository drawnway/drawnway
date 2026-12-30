//! What a stretch closed to cars means for setting off, as other languages ask for it.

use dw_geo::Meters;
use dw_route::Stretch;

use crate::check::{ProblemKind, WarnedStretch};

/// How far the driver's request for a way around got.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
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

impl From<WayAround> for dw_route::WayAround {
    fn from(way: WayAround) -> Self {
        match way {
            WayAround::Asked => Self::Asked,
            WayAround::Found => Self::Found,
            WayAround::NoneFound => Self::NoneFound,
            WayAround::Unknown => Self::Unknown,
        }
    }
}

/// What a forbidden stretch means for setting off.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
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

impl From<dw_route::Forbidden> for Forbidden {
    fn from(forbidden: dw_route::Forbidden) -> Self {
        match forbidden {
            dw_route::Forbidden::None => Self::None,
            dw_route::Forbidden::First => Self::First,
            dw_route::Forbidden::Choose => Self::Choose,
            dw_route::Forbidden::Unsolved => Self::Unsolved,
            dw_route::Forbidden::Remains => Self::Remains,
        }
    }
}

impl From<Forbidden> for dw_route::Forbidden {
    fn from(forbidden: Forbidden) -> Self {
        match forbidden {
            Forbidden::None => Self::None,
            Forbidden::First => Self::First,
            Forbidden::Choose => Self::Choose,
            Forbidden::Unsolved => Self::Unsolved,
            Forbidden::Remains => Self::Remains,
        }
    }
}

/// Whether the law lets no car through there. Not the driver's to keep.
#[uniffi::export]
pub fn is_forbidden(kind: ProblemKind) -> bool {
    dw_route::ProblemKind::from(kind).is_forbidden()
}

/// Whether it is a limit of the map the vehicle does not meet.
#[uniffi::export]
pub fn is_of_size(kind: ProblemKind) -> bool {
    dw_route::ProblemKind::from(kind).is_of_size()
}

/// Which of the stretches `found` on a route have to be recalculated, by their place in the list.
#[uniffi::export]
pub fn to_be_recalculated(found: Vec<WarnedStretch>) -> Vec<u32> {
    let found: Vec<Stretch> = found
        .into_iter()
        .map(|one| Stretch {
            kind: one.kind.into(),
            from: Meters::new(one.from_m),
            to: Meters::new(one.to_m),
        })
        .collect();
    dw_route::to_be_recalculated(&found)
        .into_iter()
        .filter_map(|index| u32::try_from(index).ok())
        .collect()
}

/// What the problems `on_line`, the line that is open, mean for setting off. `corrected` says
/// that this is the line with the ways around in it, and `way` is none until the driver asks
/// for one.
#[uniffi::export]
pub fn forbidden_on(
    on_line: Vec<ProblemKind>,
    corrected: bool,
    way: Option<WayAround>,
) -> Forbidden {
    let on_line = on_line.into_iter().map(dw_route::ProblemKind::from);
    dw_route::Forbidden::of(on_line, corrected, way.map(Into::into)).into()
}

/// Whether the trip may start with that on the line.
#[uniffi::export]
pub fn lets_go(forbidden: Forbidden) -> bool {
    dw_route::Forbidden::from(forbidden).lets_go()
}
