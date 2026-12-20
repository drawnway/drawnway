use dw_geo::Meters;

/// A fact about the trip, reported once when it happens.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum NavEvent {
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
