//! The places beside the route and the car parks at its end, as records.

use dw_geo::{LatLng, Meters};

use crate::electric::PlugPower;
use crate::{Core, CoreError, Point};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NearbyKind {
    Fuel,
    Charging,
    Parking,
    Food,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ParkingKind {
    Surface,
    MultiStorey,
    Underground,
}

/// One place of a list.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NearbyPlace {
    /// Its name or brand. Absent when the map has neither.
    pub name: Option<String>,
    pub kind: NearbyKind,
    pub position: Point,
    /// How far ahead along the route it is, or how far from the destination.
    pub distance_m: f64,
    /// How far from the route line it stands, or from the destination.
    pub off_m: f64,
    /// Whether parking there is paid.
    pub fee: Option<bool>,
    pub parking: Option<ParkingKind>,
    pub capacity: Option<u32>,
    /// Only for a charging station.
    #[uniffi(default = None)]
    pub charger: Option<Charger>,
}

/// What is known of a charging station beside its place.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Charger {
    /// The most power of its sockets, in kilowatts.
    pub kw: Option<f64>,
    pub operator: Option<String>,
    /// The plugs the map names, of the kinds known here.
    #[uniffi(default = [])]
    pub plugs: Vec<PlugPower>,
    /// Whether the map says anything of its sockets.
    #[uniffi(default = false)]
    pub mapped: bool,
}

impl From<Charger> for dw_route::Charger {
    fn from(charger: Charger) -> Self {
        Self {
            kw: charger.kw,
            operator: charger.operator,
            plugs: charger
                .plugs
                .into_iter()
                .map(|it| dw_route::PlugPower {
                    plug: it.plug.into(),
                    kw: it.kw,
                })
                .collect(),
            mapped: charger.mapped,
        }
    }
}

#[uniffi::export]
impl Core {
    /// The query for the places of `kind` ahead of `from_m` along the loaded route. Absent
    /// with no route, or nothing of it left.
    #[must_use]
    pub fn nearby_query(&self, kind: NearbyKind, from_m: f64) -> Option<String> {
        let route = self.lock().route.clone()?;
        dw_route::along_query(route.line(), kind.into(), Meters::new(from_m))
    }

    /// Reads the answer to [`Core::nearby_query`] for a driver now at `from_m`.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route, and [`CoreError::BadRouteFile`] for an answer
    /// that cannot be read.
    pub fn nearby_places(
        &self,
        answer: &[u8],
        kind: NearbyKind,
        from_m: f64,
    ) -> Result<Vec<NearbyPlace>, CoreError> {
        // Read outside the lock, which a position waits for.
        let route = self.lock().route.clone().ok_or(CoreError::NoRoute)?;
        let found = dw_route::places_along(answer, route.line(), kind.into(), Meters::new(from_m))?;
        Ok(found.into_iter().map(NearbyPlace::from).collect())
    }
}

/// Whether a route file is a calculated road route, which ends at a destination.
#[uniffi::export]
#[must_use]
pub fn is_road_route_file(bytes: &[u8]) -> bool {
    dw_route::is_road_route(bytes)
}

/// A route file brought in from outside, as a drawn line even if the app once calculated it.
/// Absent when it already is one.
#[uniffi::export]
#[must_use]
pub fn brought_in_route(bytes: &[u8]) -> Option<Vec<u8>> {
    dw_route::without_road_mark(bytes)
}

/// The query for the car parks around `destination`. Absent for a point off the Earth.
#[uniffi::export]
#[must_use]
pub fn parking_query(destination: Point) -> Option<String> {
    let destination = LatLng::new(destination.lat, destination.lng).ok()?;
    Some(dw_route::parking_query(destination))
}

/// Reads the answer to [`parking_query`], the closest car park first.
///
/// # Errors
/// [`CoreError::BadRouteFile`] for an answer that cannot be read.
#[uniffi::export]
pub fn parking_places(answer: &[u8], destination: Point) -> Result<Vec<NearbyPlace>, CoreError> {
    let destination =
        LatLng::new(destination.lat, destination.lng).map_err(dw_route::RouteError::Geometry)?;
    let found = dw_route::parking_near(answer, destination)?;
    Ok(found.into_iter().map(NearbyPlace::from).collect())
}

/// Whether a list asked from `asked_from_m` still serves a driver at `from_m`.
#[uniffi::export]
#[must_use]
pub fn nearby_still_covers(asked_from_m: f64, from_m: f64, length_m: f64) -> bool {
    dw_route::along_still_covers(
        Meters::new(asked_from_m),
        Meters::new(from_m),
        Meters::new(length_m),
    )
}

/// Whether the destination is close enough to offer where to park there.
#[uniffi::export]
#[must_use]
pub fn near_destination(remaining_m: f64) -> bool {
    dw_route::near_destination(Meters::new(remaining_m))
}

impl From<NearbyKind> for dw_route::NearbyKind {
    fn from(kind: NearbyKind) -> Self {
        match kind {
            NearbyKind::Fuel => Self::Fuel,
            NearbyKind::Charging => Self::Charging,
            NearbyKind::Parking => Self::Parking,
            NearbyKind::Food => Self::Food,
        }
    }
}

impl From<dw_route::NearbyPlace> for NearbyPlace {
    fn from(place: dw_route::NearbyPlace) -> Self {
        Self {
            name: place.name,
            kind: match place.kind {
                dw_route::NearbyKind::Fuel => NearbyKind::Fuel,
                dw_route::NearbyKind::Charging => NearbyKind::Charging,
                dw_route::NearbyKind::Parking => NearbyKind::Parking,
                dw_route::NearbyKind::Food => NearbyKind::Food,
            },
            position: place.position.into(),
            distance_m: place.distance.get(),
            off_m: place.off.get(),
            fee: place.fee,
            parking: place.parking.map(|parking| match parking {
                dw_route::ParkingKind::Surface => ParkingKind::Surface,
                dw_route::ParkingKind::MultiStorey => ParkingKind::MultiStorey,
                dw_route::ParkingKind::Underground => ParkingKind::Underground,
            }),
            capacity: place.capacity,
            charger: place.charger.map(|charger| Charger {
                kw: charger.kw,
                operator: charger.operator,
                plugs: charger
                    .plugs
                    .into_iter()
                    .map(|it| PlugPower {
                        plug: it.plug.into(),
                        kw: it.kw,
                    })
                    .collect(),
                mapped: charger.mapped,
            }),
        }
    }
}
