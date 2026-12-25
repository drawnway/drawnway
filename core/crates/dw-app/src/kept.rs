//! Stretches of the route with a problem that the driver drives anyway: each one is said once,
//! before it starts.

use std::sync::Arc;

use dw_geo::{Kph, Meters};
use dw_voice::Status;

/// The driver is told this many seconds of driving before the stretch,
const NOTICE_S: f64 = 15.0;
/// but never closer than this, nor farther than that.
const NOTICE_M: (f64, f64) = (200.0, 600.0);
/// Stretches starting this close are one to the driver when they are of one kind.
const SAME_PLACE_M: f64 = 100.0;
/// More than a route is listed with.
const MAX_STRETCHES: usize = 100;

/// What is wrong with a stretch.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum KeptProblem {
    NoRoad,
    WrongWay,
    NotForCars,
    BannedTurn,
    LowBridge,
    NarrowRoad,
    WeakRoad,
    /// A street, spot or area on the driver's own list.
    Refused,
}

impl KeptProblem {
    const fn status(self) -> Status {
        match self {
            Self::NoRoad => Status::KeptNoRoad,
            Self::WrongWay => Status::KeptWrongWay,
            Self::NotForCars => Status::KeptNotForCars,
            Self::BannedTurn => Status::KeptBannedTurn,
            Self::LowBridge => Status::KeptLowBridge,
            Self::NarrowRoad => Status::KeptNarrowRoad,
            Self::WeakRoad => Status::KeptWeakRoad,
            Self::Refused => Status::KeptRefused,
        }
    }
}

/// One such stretch, by its distances along the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct KeptStretch {
    pub from: Meters,
    pub to: Meters,
    pub problem: KeptProblem,
}

/// The stretches of the route of a trip, and those already said.
#[derive(Debug, Default)]
pub(crate) struct KeptAhead {
    stretches: Arc<[KeptStretch]>,
    /// Kept when a new list of the same route comes, so that nothing is said twice.
    told: Vec<(KeptProblem, f64)>,
}

impl KeptAhead {
    pub(crate) fn take(&mut self, stretches: Arc<[KeptStretch]>) {
        self.stretches = stretches;
    }

    /// What to say at `along`, once for each stretch.
    pub(crate) fn advance(&mut self, along: Meters, speed: Kph) -> Option<Status> {
        let notice = (speed.meters_per_second() * NOTICE_S).clamp(NOTICE_M.0, NOTICE_M.1);
        let here = along.get();
        let next = self
            .stretches
            .iter()
            .take(MAX_STRETCHES)
            .find(|stretch| {
                let from = stretch.from.get();
                from - here <= notice
                    && stretch.to.get() > here
                    && !self.told.iter().any(|&(problem, told)| {
                        problem == stretch.problem && (told - from).abs() <= SAME_PLACE_M
                    })
            })
            .copied()?;
        self.told.push((next.problem, next.from.get()));
        Some(next.problem.status())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_stretch_is_said_once_before_it_starts() {
        let stretch = KeptStretch {
            from: Meters::new(1_000.0),
            to: Meters::new(1_100.0),
            problem: KeptProblem::LowBridge,
        };
        let speed = Kph::from_meters_per_second(10.0);
        let mut ahead = KeptAhead::default();
        ahead.take(Arc::new([stretch]));

        assert_eq!(ahead.advance(Meters::new(700.0), speed), None);
        assert_eq!(
            ahead.advance(Meters::new(850.0), speed),
            Some(Status::KeptLowBridge)
        );
        ahead.take(Arc::new([stretch]));
        assert_eq!(ahead.advance(Meters::new(900.0), speed), None);
    }
}
