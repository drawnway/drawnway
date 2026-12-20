use dw_geo::Meters;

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
    /// The driver is following the route backwards.
    WrongWay,
    Arrived,
}
