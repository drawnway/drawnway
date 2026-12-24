//! Whether places are open, and where to take a break along the route, as records.

use dw_geo::Meters;

use crate::{Core, CoreError, Point};

/// Whether a place is open. Unknown is never to be shown as open.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OpenState {
    Open,
    Closed,
    Unknown,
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
            open: match stop.open {
                dw_route::OpenState::Open => OpenState::Open,
                dw_route::OpenState::Closed => OpenState::Closed,
                dw_route::OpenState::Unknown => OpenState::Unknown,
            },
        }
    }
}
