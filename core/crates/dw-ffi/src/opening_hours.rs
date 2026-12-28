//! Whether places are open, and where to take a break along the route, as records.

use dw_geo::{LatLng, Meters};

use crate::{Core, CoreError, Point};

/// Whether a place is open. Unknown is never to be shown as open.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OpenState {
    Open,
    Closed,
    Unknown,
}

impl From<dw_route::OpenState> for OpenState {
    fn from(state: dw_route::OpenState) -> Self {
        match state {
            dw_route::OpenState::Open => Self::Open,
            dw_route::OpenState::Closed => Self::Closed,
            dw_route::OpenState::Unknown => Self::Unknown,
        }
    }
}

/// Whether a place is open at a moment, and for how long that holds.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct Opening {
    pub state: OpenState,
    /// Minutes until it opens or closes. Absent when it never does, or the hours are not known.
    pub changes_in_min: Option<u16>,
}

/// What `hours`, as the map writes them, say of the local `weekday`, zero being Monday, and
/// the `minute` of that day.
#[uniffi::export]
#[must_use]
pub fn opening_at(hours: &str, weekday: u8, minute: u16) -> Opening {
    let told = dw_route::opening_at(hours, dw_route::WeekTime { weekday, minute });
    Opening {
        state: told.state.into(),
        changes_in_min: told.changes_in,
    }
}

fn latlng(at: Point) -> Result<LatLng, CoreError> {
    LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)
}

/// The query for the hours of the places around `at`.
///
/// # Errors
/// [`CoreError::BadPlace` for a point off the Earth.
#[uniffi::export]
pub fn place_hours_query(at: Point) -> Result<String, CoreError> {
    Ok(dw_route::place_hours_query(latlng(at)?))
}

/// The hours of the place called `name` at `at`, from the answer to [`place_hours_query`].
///
/// # Errors
/// [`CoreError::BadPlace` for a point off the Earth, and [`CoreError::BadRouteFile`] for
/// an answer that cannot be read.
#[uniffi::export]
pub fn place_hours(answer: &[u8], at: Point, name: &str) -> Result<Option<String>, CoreError> {
    Ok(dw_route::place_hours(answer, latlng(at)?, name)?)
}

/// The doors a visitor may use of the building `at` is in, from the answer to
/// [`place_hours_query`]. Empty when the map has none.
///
/// # Errors
/// As [`place_hours`].
#[uniffi::export]
pub fn place_entrances(answer: &[u8], at: Point) -> Result<Vec<Point>, CoreError> {
    Ok(dw_route::place_entrances(answer, latlng(at)?)?
        .into_iter()
        .map(Into::into)
        .collect())
}

/// The body of the request for the roads around the place at `at`, from the answer of the place
/// search about that point. Absent when nothing there tells by which road it is entered.
///
/// # Errors
/// As [`place_hours`].
#[uniffi::export]
pub fn arrival_request(place: &[u8], at: Point) -> Result<Option<String>, CoreError> {
    Ok(dw_route::arrival_request(place, latlng(at)?)?)
}

/// Where a route to the place at `at` should end: at its car park, or on the street of its
/// address. Takes the same answer about the place, and the one to [`arrival_request`]. Absent
/// when the place itself is as good.
///
/// # Errors
/// As [`place_hours`].
#[uniffi::export]
pub fn arrival_point(place: &[u8], roads: &[u8], at: Point) -> Result<Option<Point>, CoreError> {
    Ok(dw_route::arrival_point(place, roads, latlng(at)?)?.map(Into::into))
}

/// A place whose hours were understood.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct PlaceOpening {
    pub position: Point,
    pub open: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RestKind {
    RestArea,
    Toilets,
}

/// A place to take a break at, ahead along the route.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RestStop {
    pub name: Option<String>,
    pub kind: RestKind,
    pub position: Point,
    pub distance_m: f64,
    pub open: OpenState,
}

/// Which places of a map answer are open at the local `weekday`, zero being Monday, and the
/// `minute` of that day.
///
/// # Errors
/// [`CoreError::BadRouteFile`] for an answer that cannot be read.
#[uniffi::export]
pub fn places_open(
    answer: &[u8],
    weekday: u8,
    minute: u16,
) -> Result<Vec<PlaceOpening>, CoreError> {
    let at = dw_route::WeekTime { weekday, minute };
    Ok(dw_route::places_open(answer, at)?
        .into_iter()
        .map(|(position, open)| PlaceOpening {
            position: position.into(),
            open,
        })
        .collect())
}

#[uniffi::export]
impl Core {
    /// The query for the rest areas and toilets ahead of `from_m` along the loaded route.
    /// Absent with no route, or nothing of it left.
    #[must_use]
    pub fn rest_query(&self, from_m: f64) -> Option<String> {
        let route = self.lock().route.clone()?;
        dw_route::rest_query(route.line(), Meters::new(from_m))
    }

    /// Reads the answer to [`Core::rest_query`].
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route, and [`CoreError::BadRouteFile`] for an answer
    /// that cannot be read.
    pub fn rest_stops(
        &self,
        answer: &[u8],
        from_m: f64,
        weekday: u8,
        minute: u16,
    ) -> Result<Vec<RestStop>, CoreError> {
        // Read outside the lock, which a position waits for.
        let route = self.lock().route.clone().ok_or(CoreError::NoRoute)?;
        let at = dw_route::WeekTime { weekday, minute };
        let found = dw_route::rest_stops(answer, route.line(), Meters::new(from_m), at)?;
        Ok(found.into_iter().map(RestStop::from).collect())
    }
}

impl From<dw_route::RestStop> for RestStop {
    fn from(stop: dw_route::RestStop) -> Self {
        Self {
            name: stop.name,
            kind: match stop.kind {
                dw_route::RestKind::RestArea => RestKind::RestArea,
                dw_route::RestKind::Toilets => RestKind::Toilets,
            },
            position: stop.position.into(),
            distance_m: stop.distance.get(),
            open: stop.open.into(),
        }
    }
}
