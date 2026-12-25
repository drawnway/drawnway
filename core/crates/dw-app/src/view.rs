use std::sync::Arc;

use crate::alerts::{CameraAhead, HazardAhead};
use crate::assist::{LowEmissionAhead, TollAhead};
use crate::zones::ZoneAhead;
use dw_geo::{Bearing, Kph, LatLng, Meters, Seconds};
use dw_nav::{Confidence, Deviation, Estimate, Trip, WayBackNext};
use dw_route::{CarpoolStretch, Lane, Maneuver, ManeuverKind, Modifier, SignStyle};

/// The picture for the turn banner.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Sign {
    Depart,
    Straight,
    UTurn,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    KeepLeft,
    KeepMiddle,
    KeepRight,
    Merge,
    Ramp,
    Exit,
    Roundabout,
    Arrive,
    /// A stop on the way: the trip goes on after it.
    Stop,
}

impl Sign {
    /// The sign for a maneuver, as the banner shows it.
    #[must_use]
    pub fn of(kind: ManeuverKind, modifier: Option<Modifier>) -> Self {
        match kind {
            ManeuverKind::Depart => Self::Depart,
            ManeuverKind::Continue => Self::Straight,
            ManeuverKind::Turn => match modifier {
                Some(Modifier::UTurn) => Self::UTurn,
                Some(Modifier::SharpLeft) => Self::SharpLeft,
                Some(Modifier::Left) => Self::Left,
                Some(Modifier::SlightLeft) => Self::SlightLeft,
                Some(Modifier::SlightRight) => Self::SlightRight,
                Some(Modifier::Right) => Self::Right,
                Some(Modifier::SharpRight) => Self::SharpRight,
                Some(Modifier::Straight) | None => Self::Straight,
            },
            ManeuverKind::Fork => match modifier {
                Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => Self::KeepLeft,
                Some(Modifier::SharpRight | Modifier::Right | Modifier::SlightRight) => {
                    Self::KeepRight
                }
                Some(Modifier::Straight) => Self::KeepMiddle,
                Some(Modifier::UTurn) | None => Self::Straight,
            },
            ManeuverKind::Merge => Self::Merge,
            ManeuverKind::OnRamp => Self::Ramp,
            ManeuverKind::OffRamp => match modifier {
                Some(Modifier::SharpLeft | Modifier::Left | Modifier::SlightLeft) => Self::KeepLeft,
                _ => Self::Exit,
            },
            ManeuverKind::Roundabout { .. } => Self::Roundabout,
            ManeuverKind::Arrive => Self::Arrive,
            ManeuverKind::Stop => Self::Stop,
        }
    }
}

/// The next thing the driver has to do, for the banner.
#[derive(Debug, Clone, PartialEq)]
pub struct NextManeuver {
    pub sign: Sign,
    /// The roundabout exit to take, counted from the entry, when it is known.
    pub roundabout_exit: Option<u8>,
    /// The street the maneuver leads onto, when it is known.
    pub street: Option<String>,
    /// The number of the motorway exit taken, when it has one.
    pub exit_number: Option<String>,
    /// What the sign of that exit says it leads to.
    pub toward: Option<String>,
    pub distance: Meters,
    /// What has to be done right after it, when there is no time to be told of it later.
    pub then: Option<Sign>,
    /// The signs of those that come close after it, each soon after the one before.
    pub after: Vec<Sign>,
    /// Whether a wrong road is easily taken there. None when the junction is not known.
    pub tricky: Option<bool>,
    /// The lanes before the maneuver, left to right. None where the map does not tell them.
    pub lanes: Option<Arc<[Lane]>>,
}

impl NextManeuver {
    fn of(maneuver: &Maneuver, distance: Meters) -> Self {
        let exit = maneuver
            .street
            .as_ref()
            .and_then(|street| street.exit.as_ref());
        Self {
            exit_number: exit.and_then(|exit| exit.number.clone()),
            toward: exit.and_then(|exit| exit.toward.clone()),
            sign: Sign::of(maneuver.kind, maneuver.modifier),
            roundabout_exit: match maneuver.kind {
                ManeuverKind::Roundabout { exit } if exit > 0 => Some(exit),
                _ => None,
            },
            street: maneuver
                .street
                .as_ref()
                .and_then(|street| street.name.clone().or_else(|| street.reference.clone())),
            distance,
            then: None,
            after: Vec::new(),
            tricky: None,
            lanes: None,
        }
    }

    /// What comes next on the way back: a turn, or straight on to the line.
    fn on_way_back(next: WayBackNext<'_>) -> Self {
        match next {
            WayBackNext::Turn {
                maneuver, distance, ..
            } => Self::of(maneuver, distance),
            WayBackNext::Join { distance } => Self {
                sign: Sign::Straight,
                roundabout_exit: None,
                street: None,
                exit_number: None,
                toward: None,
                distance,
                then: None,
                after: Vec::new(),
                tricky: None,
                lanes: None,
            },
        }
    }
}

/// The speed limit of the road the vehicle is on.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct RoadLimit {
    pub kph: u16,
    /// The default of the country for that kind of road, not a limit the map has. It is
    /// shown apart and nobody is warned from it.
    pub estimated: bool,
}

/// Everything the driving screen shows. It is state, rebuilt after each step, never an event.
#[expect(
    clippy::struct_excessive_bools,
    reason = "separate facts the screen shows, not one state"
)]
#[derive(Debug, Clone, PartialEq)]
pub struct DriveView {
    /// Where the map draws the vehicle: on the route line or, off the route, where it is.
    pub position: LatLng,
    /// The direction of the route at that position or, off the route, the way the vehicle moves.
    pub bearing: Bearing,
    pub speed: Kph,
    pub remaining: Meters,
    /// The driving time left, estimated from the limits of the roads ahead and the driver's own pace.
    pub time_left: Option<Seconds>,
    /// Off the route with a way back held, this is of the way back.
    pub next: Option<NextManeuver>,
    pub off_route: bool,
    /// How far the route line is from the driver, while off it.
    pub off_route_by: Option<Meters>,
    /// Over the speed limit in force.
    pub speeding: bool,
    /// The stops on the way still ahead.
    pub stops_left: usize,
    /// False while the position is uncertain. The screen should then avoid precise claims.
    pub confident: bool,
    /// How far round to the right of the way the vehicle moves the thing to head for is, from
    /// 0 up to 360 degrees. On a trip straight to a place that is the place: `remaining` is
    /// then how far it is in a straight line, and there is no route line to be on or off.
    /// Off a route it is the nearest point of the line, `off_route_by` away.
    pub turn_toward: Option<f64>,
    /// The speed camera the driver was told of, until it is behind them.
    pub camera: Option<CameraAhead>,
    /// The speed bump or level crossing the driver was told of, until it is behind them, or
    /// the rough stretch, until it starts.
    pub hazard: Option<HazardAhead>,
    /// The average speed zone the driver is in.
    pub zone: Option<ZoneAhead>,
    /// None off the route, with no data for this stretch or with the sign turned off.
    pub road_limit: Option<RoadLimit>,
    /// The low emission zone the driver was told of, until it is left.
    pub low_emission: Option<LowEmissionAhead>,
    /// How far the school zone is that the driver was told of, until it is left. Zero in it.
    pub school: Option<Meters>,
    /// The toll the driver was told of, until it is behind them.
    pub toll: Option<TollAhead>,
    /// The carpool lane or road that starts here.
    pub carpool: Option<CarpoolStretch>,
    /// The low sun is ahead of the vehicle, whatever the weather.
    pub sun_glare: bool,
    /// The route is in a long tunnel here, also while the place is only estimated.
    pub in_tunnel: bool,
    /// The family of road signs of the country of the route. None where it is not known.
    pub sign_style: Option<SignStyle>,
    /// Where the vehicle will be when the next position is due, for the map to glide to. None
    /// when that would be a guess. Everything else here is about `position`.
    pub ahead: Option<Estimate>,
}

impl DriveView {
    /// The view of a trip, once its first position is known.
    pub(crate) fn of(trip: &Trip) -> Option<Self> {
        let cursor = trip.cursor()?;
        let on_route = || {
            let maneuver = trip.route().maneuvers().get(cursor.next_maneuver)?;
            let mut next = NextManeuver::of(maneuver, trip.distance_to_next_maneuver()?);
            next.lanes = trip.route().lanes_for(maneuver).map(Arc::clone);
            Some(next)
        };
        let next = trip
            .way_back_next()
            .map(NextManeuver::on_way_back)
            .or_else(on_route);
        // Off the route the vehicle is drawn where it is, not on a line it has left.
        // With no position coming, it is drawn where it is taken to have got to.
        let on_line = trip
            .estimate()
            .map_or((cursor.snapped, cursor.bearing), |estimate| {
                (estimate.position, estimate.bearing)
            });
        let (position, bearing) = trip.away_at().map_or(on_line, |(position, course)| {
            (position, course.unwrap_or(cursor.bearing))
        });
        Some(Self {
            position,
            bearing,
            speed: cursor.speed,
            remaining: trip.remaining(),
            time_left: trip.time_left(),
            next,
            speeding: false,
            off_route: trip.deviation() == Deviation::OffRoute,
            off_route_by: trip.off_route_by(),
            stops_left: trip.stops_left(),
            confident: cursor.confidence == Confidence::High,
            turn_toward: trip.turn_toward(),
            camera: None,
            hazard: None,
            zone: None,
            road_limit: None,
            low_emission: None,
            school: None,
            toll: None,
            carpool: None,
            sun_glare: false,
            in_tunnel: false,
            sign_style: None,
            ahead: None,
        })
    }
}

/// What a trip came to, for the screen shown when it ends.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct TripSummary {
    /// Driven along the route.
    pub distance: Meters,
    /// From the first position to the last.
    pub duration: Seconds,
    /// The distance over the whole time, stops included.
    pub average_speed: Kph,
    pub top_speed: Kph,
    /// Driven over the speed the driver chose to be warned at. Zero with no such speed.
    pub over_limit: Seconds,
    pub arrived: bool,
    /// Where the vehicle was when the trip arrived: the position that was taken for the
    /// arrival, not the end of the line. Absent for a trip that was stopped.
    pub arrived_at: Option<LatLng>,
}

impl TripSummary {
    /// A trip that was stopped before its first position.
    pub(crate) const NOTHING_DRIVEN: Self = Self {
        distance: Meters::ZERO,
        duration: Seconds::ZERO,
        average_speed: Kph::ZERO,
        top_speed: Kph::ZERO,
        over_limit: Seconds::ZERO,
        arrived: false,
        arrived_at: None,
    };

    /// Sums up a trip that ended: with the position of its arrival, or with none when the
    /// driver stopped it.
    pub(crate) fn of(trip: &Trip, arrived_at: Option<LatLng>, over_limit: Seconds) -> Self {
        let (distance, duration) = (trip.driven(), trip.elapsed());
        let average_mps = if duration.get() > 0.0 {
            distance.get() / duration.get()
        } else {
            0.0
        };
        Self {
            distance,
            duration,
            average_speed: Kph::from_meters_per_second(average_mps),
            top_speed: trip.top_speed(),
            over_limit,
            arrived: arrived_at.is_some(),
            arrived_at,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_middle_of_three_ways_has_a_sign_of_its_own() {
        let sign = |kind| Sign::of(kind, Some(Modifier::Straight));

        assert_eq!(sign(ManeuverKind::Fork), Sign::KeepMiddle);
        assert_eq!(sign(ManeuverKind::Turn), Sign::Straight);
    }
}
