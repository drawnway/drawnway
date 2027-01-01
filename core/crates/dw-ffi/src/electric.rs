//! The range of an electric vehicle on a route, its stops to charge and the charge of its
//! battery while driving, as records.

use std::sync::Arc;

use dw_geo::{LatLng, Meters, Polyline};

use crate::locked::Locked;
use crate::nearby::{Charger, NearbyPlace};
use crate::planned::RouteHeights;
use crate::{CoreError, Point, places};

/// The battery of the vehicle and what it has in it. A number no vehicle has is taken as the
/// nearest one that can be.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Battery {
    pub kwh: f64,
    pub kwh_per_100_km: f64,
    /// The most power it takes, in kilowatts.
    pub max_kw: f64,
    pub now_percent: f64,
    /// The charge never to go below, in percent.
    #[uniffi(default = 10.0)]
    pub reserve_percent: f64,
    /// How cold or hot it is outside.
    #[uniffi(default = 20.0)]
    pub temperature_c: f64,
    /// Real use over estimated use on past trips, oldest first. See [`TripCharge::ratio`].
    #[uniffi(default = [])]
    pub learned: Vec<f64>,
}

impl From<Battery> for dw_route::Battery {
    fn from(battery: Battery) -> Self {
        Self {
            kwh: battery.kwh.clamp(1.0, 1_000.0),
            kwh_per_100_km: battery.kwh_per_100_km.clamp(1.0, 500.0),
            max_kw: battery.max_kw.clamp(1.0, 1_000.0),
            now_percent: battery.now_percent.clamp(0.0, 100.0),
            reserve_percent: battery.reserve_percent.clamp(0.0, 90.0),
            temperature_c: battery.temperature_c,
            factor: dw_route::learned_factor(&battery.learned),
        }
    }
}

/// A kind of plug of a charging station.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Plug {
    Type1,
    Type2,
    Ccs1,
    Ccs2,
    Chademo,
    Nacs,
    GbAc,
    GbDc,
}

impl From<Plug> for dw_route::Plug {
    fn from(plug: Plug) -> Self {
        match plug {
            Plug::Type1 => Self::Type1,
            Plug::Type2 => Self::Type2,
            Plug::Ccs1 => Self::Ccs1,
            Plug::Ccs2 => Self::Ccs2,
            Plug::Chademo => Self::Chademo,
            Plug::Nacs => Self::Nacs,
            Plug::GbAc => Self::GbAc,
            Plug::GbDc => Self::GbDc,
        }
    }
}

impl From<dw_route::Plug> for Plug {
    fn from(plug: dw_route::Plug) -> Self {
        match plug {
            dw_route::Plug::Type1 => Self::Type1,
            dw_route::Plug::Type2 => Self::Type2,
            dw_route::Plug::Ccs1 => Self::Ccs1,
            dw_route::Plug::Ccs2 => Self::Ccs2,
            dw_route::Plug::Chademo => Self::Chademo,
            dw_route::Plug::Nacs => Self::Nacs,
            dw_route::Plug::GbAc => Self::GbAc,
            dw_route::Plug::GbDc => Self::GbDc,
        }
    }
}

/// A plug a station has, and the most power it gives where the map says.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct PlugPower {
    pub plug: Plug,
    pub kw: Option<f64>,
}

/// What a car needs of a charger. Nothing chosen means anything does.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChargerNeeds {
    pub plugs: Vec<Plug>,
    pub least_kw: Option<f64>,
}

impl From<ChargerNeeds> for dw_route::ChargerNeeds {
    fn from(needs: ChargerNeeds) -> Self {
        Self {
            plugs: needs.plugs.into_iter().map(Into::into).collect(),
            least_kw: needs.least_kw,
        }
    }
}

/// Whether the car can use a charger. What the map does not say is not held against it.
#[uniffi::export]
pub fn charger_fits(charger: Charger, needs: ChargerNeeds) -> bool {
    dw_route::fitting(&charger.into(), &needs.into()).is_some()
}

/// Whether a driver at `at` has got to the `charger`.
#[uniffi::export]
pub fn is_at_charger(at: Point, charger: Point) -> bool {
    on_earth(at)
        .and_then(|at| Ok(dw_route::is_at_charger(at, on_earth(charger)?)))
        .unwrap_or(false)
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

/// A charger that can be got to with what is left.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChargerAhead {
    pub place: NearbyPlace,
    /// Where the driver leaves the route for it.
    pub on_route: Point,
    pub arrive_percent: f64,
}

/// The battery as it is taken to be now.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LiveCharge {
    pub now_percent: f64,
    /// What is left at the destination. Absent when it is not reached.
    pub arrive_percent: Option<f64>,
    /// The destination is not reached with the reserve kept.
    pub short: bool,
    /// The driver is to be told now.
    pub warn: bool,
    pub along_m: f64,
    /// The charger to go to if the driver asks. Absent with none in reach.
    pub next: Option<ChargerAhead>,
}

impl From<dw_route::LiveCharge> for LiveCharge {
    fn from(live: dw_route::LiveCharge) -> Self {
        Self {
            now_percent: live.now_percent,
            arrive_percent: live.arrive_percent,
            short: live.short,
            warn: live.warn,
            along_m: live.along_m,
            next: live.next.map(|next| ChargerAhead {
                place: next.place.into(),
                on_route: next.on_route.into(),
                arrive_percent: next.arrive_percent,
            }),
        }
    }
}

/// The charge of the battery over one drive of one route.
#[derive(uniffi::Object)]
pub struct TripCharge {
    state: Locked<dw_route::TripCharge>,
}

#[uniffi::export]
impl TripCharge {
    /// `battery.now_percent` is the charge at the first position. `heights` and `roads`, the
    /// road data kept of the line, are absent when not known, and the `answer` with the
    /// chargers when they were not asked for.
    ///
    /// # Errors
    /// As [`charge_plan`].
    #[uniffi::constructor]
    pub fn new(
        line: Vec<Point>,
        battery: Battery,
        needs: ChargerNeeds,
        answer: Option<Vec<u8>>,
        heights: Option<RouteHeights>,
        roads: Option<Vec<u8>>,
    ) -> Result<Arc<Self>, CoreError> {
        let line = whole(line)?;
        let chargers = chargers(&line, answer, needs)?;
        let known = Known::of(&line, heights, roads);
        let trip = dw_route::TripCharge::new(line, battery.into(), chargers, &known.ground());
        Ok(Arc::new(Self {
            state: Locked::new(trip),
        }))
    }

    /// Takes a position: `along_m` is how far the route is done.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] when the position is not on Earth.
    pub fn moved(&self, at: Point, along_m: f64, off_route: bool) -> Result<LiveCharge, CoreError> {
        Ok(self
            .state
            .lock()
            .moved(on_earth(at)?, along_m, off_route)
            .into())
    }

    /// The driver says what the car shows.
    #[must_use]
    pub fn correct(&self, percent: f64) -> LiveCharge {
        self.state.lock().correct(percent).into()
    }

    /// Takes the `answer` to [`chargers_query`], asked for on the way.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] for an answer that cannot be read.
    pub fn chargers(&self, answer: Vec<u8>, needs: ChargerNeeds) -> Result<LiveCharge, CoreError> {
        let line = self.state.lock().line().clone();
        let found = chargers(&line, Some(answer), needs)?;
        Ok(self.state.lock().set_chargers(found).into())
    }

    /// Takes the `heights` and the `roads` of the line, known only on the way.
    #[must_use]
    pub fn ground(&self, heights: Option<RouteHeights>, roads: Option<Vec<u8>>) -> LiveCharge {
        let line = self.state.lock().line().clone();
        let known = Known::of(&line, heights, roads);
        self.state.lock().set_ground(&known.ground()).into()
    }

    /// The charger at `at` is taken or broken.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] when the place is not on Earth.
    pub fn give_up(&self, at: Point) -> Result<LiveCharge, CoreError> {
        Ok(self.state.lock().give_up(on_earth(at)?).into())
    }

    /// Real use over estimated use, told by the charge `left` at the end. To be kept, and
    /// given back in [`Battery::learned`]. Absent when the trip tells nothing.
    #[must_use]
    pub fn ratio(&self, left: f64) -> Option<f64> {
        self.state.lock().ratio(left)
    }
}

fn on_earth(point: Point) -> Result<LatLng, CoreError> {
    LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace)
}

/// What is known of the road under a line.
struct Known {
    heights: Vec<dw_route::HeightAt>,
    roads: Option<dw_route::RoadLimits>,
}

impl Known {
    /// Road data of another line, or damaged, is left out.
    fn of(line: &Polyline, heights: Option<RouteHeights>, roads: Option<Vec<u8>>) -> Self {
        let heights = heights.map_or_else(Vec::new, |heights| {
            heights
                .along
                .into_iter()
                .map(|it| dw_route::HeightAt {
                    at: Meters::new(it.at_m),
                    height: Meters::new(it.height_m),
                })
                .collect()
        });
        let roads = roads.and_then(|bytes| dw_route::RoadLimits::from_bytes(&bytes, line).ok());
        Self { heights, roads }
    }

    fn ground(&self) -> dw_route::Ground<'_> {
        dw_route::Ground {
            heights: &self.heights,
            limits: self
                .roads
                .as_ref()
                .map_or(&[][..], dw_route::RoadLimits::stretches),
        }
    }
}

/// The chargers of an answer that the car can use.
fn chargers(
    line: &Polyline,
    answer: Option<Vec<u8>>,
    needs: ChargerNeeds,
) -> Result<Vec<dw_route::NearbyPlace>, CoreError> {
    Ok(match answer {
        Some(answer) => dw_route::usable(&dw_route::chargers_along(&answer, line)?, &needs.into()),
        None => Vec::new(),
    })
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

/// Two circles around a place: within the first the charge should do, past the second it does not.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ChargeReach {
    /// In a straight line, by roads that wind as roads do.
    pub likely_m: f64,
    /// In a straight line, by a road as straight.
    pub most_m: f64,
    pub likely_line: Vec<Point>,
    pub most_line: Vec<Point>,
}

/// How far the battery goes from `here` before only the reserve is left, on flat roads. None when
/// the charge is down to the reserve.
///
/// # Errors
/// [`CoreError::BadPlace`] when `here` is not on Earth.
#[uniffi::export]
pub fn charge_reach(here: Point, battery: Battery) -> Result<Option<ChargeReach>, CoreError> {
    let here = LatLng::new(here.lat, here.lng).map_err(|_| CoreError::BadPlace)?;
    let points = |line: Vec<LatLng>| line.into_iter().map(Point::from).collect();
    Ok(
        dw_route::reach_from(here, &battery.into()).map(|reach| ChargeReach {
            likely_m: reach.likely.get(),
            most_m: reach.most.get(),
            likely_line: points(reach.likely_line),
            most_line: points(reach.most_line),
        }),
    )
}

/// Where to charge on the way along `line`, at the chargers of the `answer` that the car can
/// use. With no answer it tells how far the charge there is goes.
///
/// # Errors
/// As [`chargers_query`], and [`CoreError::BadRouteFile`] for an answer that cannot be read.
#[uniffi::export]
pub fn charge_plan(
    line: Vec<Point>,
    battery: Battery,
    needs: ChargerNeeds,
    answer: Option<Vec<u8>>,
    heights: Option<RouteHeights>,
    roads: Option<Vec<u8>>,
) -> Result<ChargePlan, CoreError> {
    let line = whole(line)?;
    let chargers = chargers(&line, answer, needs)?;
    let known = Known::of(&line, heights, roads);
    let plan = dw_route::charge_plan(&line, battery.into(), &chargers, &known.ground());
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
