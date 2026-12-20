use dw_geo::{Bearing, Kph, LatLng, Meters};
use dw_nav::{Confidence, Deviation, Trip};
use dw_route::{ManeuverKind, Modifier};

/// The next thing the driver has to do, for the banner.
#[derive(Debug, Clone, PartialEq)]
pub struct NextManeuver {
    pub kind: ManeuverKind,
    pub modifier: Option<Modifier>,
    /// The street the maneuver leads onto, when it is known.
    pub street: Option<String>,
    pub distance: Meters,
}

/// Everything the driving screen shows. It is state, rebuilt after each step, never an event.
#[derive(Debug, Clone, PartialEq)]
pub struct DriveView {
    /// The position on the route line, where the map draws the vehicle.
    pub position: LatLng,
    /// The direction of the route at that position.
    pub bearing: Bearing,
    pub speed: Kph,
    pub remaining: Meters,
    pub next: Option<NextManeuver>,
    pub off_route: bool,
    /// False while the position is uncertain. The screen should then avoid precise claims.
    pub confident: bool,
}

impl DriveView {
    /// The view of a trip, once its first position is known.
    pub(crate) fn of(trip: &Trip) -> Option<Self> {
        let cursor = trip.cursor()?;
        let next = trip
            .route()
            .maneuvers()
            .get(cursor.next_maneuver)
            .and_then(|maneuver| {
                Some(NextManeuver {
                    kind: maneuver.kind,
                    modifier: maneuver.modifier,
                    street: maneuver.street.as_ref().and_then(|street| {
                        street.name.clone().or_else(|| street.reference.clone())
                    }),
                    distance: trip.distance_to_next_maneuver()?,
                })
            });
        Some(Self {
            position: cursor.snapped,
            bearing: cursor.bearing,
            speed: cursor.speed,
            remaining: trip.remaining(),
            next,
            off_route: trip.deviation() == Deviation::OffRoute,
            confident: cursor.confidence == Confidence::High,
        })
    }
}
