//! The range of an electric vehicle on a route and its stops to charge, as records.

use dw_geo::{Meters, Polyline};

use crate::nearby::NearbyPlace;
use crate::{CoreError, Point, places};

/// The battery of the vehicle and what it has in it. A number no vehicle has is taken as the
/// nearest one that can be.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Battery {
    pub kwh: f64,
    pub kwh_per_100_km: f64,
    /// The most power it takes, in kilowatts.
    pub max_kw: f64,
    pub now_percent: f64,
}

impl From<Battery> for dw_route::Battery {
    fn from(battery: Battery) -> Self {
        Self {
            kwh: battery.kwh.clamp(1.0, 1_000.0),
            kwh_per_100_km: battery.kwh_per_100_km.clamp(1.0, 500.0),
            max_kw: battery.max_kw.clamp(1.0, 1_000.0),
            now_percent: battery.now_percent.clamp(0.0, 100.0),
        }
    }
}

/// A halt to charge at.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChargeStop {
    pub place: NearbyPlace,
    /// Where the driver leaves the route for it.
    pub on_route: Point,
    pub arrive_percent: f64,
    pub leave_percent: f64,
    pub minutes: f64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChargePlan {
    pub stops: Vec<ChargeStop>,
    /// What is left at the destination. Absent when it is not reached with the chargers known.
    pub arrive_percent: Option<f64>,
    /// How far along the route the vehicle gets.
    pub reach_m: f64,
}

/// The query for the chargers beside a whole route. [`charge_plan`] reads the answer.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth, [`CoreError::BadRouteFile`] for a line
/// with no length.
#[uniffi::export]
pub fn chargers_query(line: Vec<Point>) -> Result<String, CoreError> {
    Ok(dw_route::chargers_query(&whole(line)?))
}

/// Where to charge on the way along `line`, at the chargers of the `answer`. With no answer it
/// tells how far the charge there is goes.
///
/// # Errors
/// As [`chargers_query`], and [`CoreError::BadRouteFile`] for an answer that cannot be read.
#[uniffi::export]
pub fn charge_plan(
    line: Vec<Point>,
    battery: Battery,
    answer: Option<Vec<u8>>,
) -> Result<ChargePlan, CoreError> {
    let line = whole(line)?;
    let chargers = match answer {
        Some(answer) => dw_route::chargers_along(&answer, &line)?,
        None => Vec::new(),
    };
    let plan = dw_route::charge_plan(&line, battery.into(), &chargers);
    Ok(ChargePlan {
        stops: plan
            .stops
            .into_iter()
            .map(|stop| ChargeStop {
                place: stop.place.into(),
                on_route: stop.on_route.into(),
                arrive_percent: stop.arrive_percent,
                leave_percent: stop.leave_percent,
                minutes: stop.minutes,
            })
            .collect(),
        arrive_percent: plan.arrive_percent,
        reach_m: Meters::get(plan.reach),
    })
}

pub(crate) fn whole(line: Vec<Point>) -> Result<Polyline, CoreError> {
    Ok(Polyline::new(places(line)?).map_err(dw_route::RouteError::Geometry)?)
}
