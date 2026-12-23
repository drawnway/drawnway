use dw_geo::{Bearing, Meters};

/// How far ahead of a maneuver an announcement is made.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Stage {
    /// An early notice on a long stretch.
    Far,
    /// Time to get ready: change lane, slow down.
    Prepare,
    /// Do it now.
    Now,
}

/// A fact about the trip, reported once when it happens.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum NavEvent {
    /// The maneuver at this position in the route's list should be announced now. `distance`
    /// is what is left to it. Each stage is announced at most once per maneuver.
    Announce {
        maneuver: usize,
        stage: Stage,
        distance: Meters,
    },
    /// The maneuver at this position in the route's list is now behind the driver.
    ManeuverPassed {
        index: usize,
    },
    /// The driver left the route. `rejoin_at` is the distance along the route of the nearest
    /// point of it.
    OffRoute {
        lateral: Meters,
        rejoin_at: Meters,
    },
    BackOnRoute,
    /// The turn at this position in the turns of the way back should be announced now. The
    /// stages are those of [`Self::Announce`], and it is only reported off the route.
    AnnounceWayBack {
        maneuver: usize,
        stage: Stage,
        distance: Meters,
    },
    /// The turn at this position in the turns of the way back is now behind the driver.
    WayBackTurnPassed {
        index: usize,
    },
    /// The driver went another way than the way back, which was let go.
    WayBackIgnored,
    /// The driver is following the route backwards.
    WrongWay,
    Arrived,
    /// A stop on the way is reached. The trip goes on.
    StopReached,
    /// On a trip straight to a place: the place is this far, on this side of the way the
    /// vehicle moves. Reported once for each of a few distance marks, the first time it is passed.
    PlaceAt {
        distance: Meters,
        side: Side,
    },
    /// On a trip straight to a place: the driver has moved well away from the nearest they
    /// came to it. Reported once, and again only after they have come nearer than before.
    MovingAway,
}

/// Where something is from a moving vehicle, in quarters: as much as a word can say.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Side {
    Ahead,
    Right,
    Behind,
    Left,
}

impl Side {
    /// The side `toward` is on for a vehicle moving along `course`.
    #[must_use]
    pub fn of(toward: Bearing, course: Bearing) -> Self {
        let turn = (toward.degrees() - course.degrees()).rem_euclid(360.0);
        if !(45.0..315.0).contains(&turn) {
            Self::Ahead
        } else if turn < 135.0 {
            Self::Right
        } else if turn < 225.0 {
            Self::Behind
        } else {
            Self::Left
        }
    }
}
