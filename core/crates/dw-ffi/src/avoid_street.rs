//! Streets avoided by name, as other languages ask for them.

use dw_geo::LatLng;
use dw_route::NamedStretch;

use crate::{CoreError, FoundPlace, Point};

/// A street to stay off, and a point on each stretch of it that is known.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AvoidedStreet {
    pub name: String,
    pub points: Vec<Point>,
    /// Points an earlier answer still ran through. They go before any other.
    pub missed: Vec<Point>,
}

/// Where a route runs along a street it was asked to stay off.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct StreetStretch {
    pub street: String,
    /// A point of that stretch, to stay off it when asking again.
    pub at: Point,
    /// A stop or the destination is on it, so no route there stays off the street.
    #[uniffi(default = false)]
    pub ends: bool,
    /// The part of the route on it, to mark on the map.
    #[uniffi(default = [])]
    pub line: Vec<Point>,
}

/// The streets in the answer of the place search for `text`, one row for each: those called
/// just that first, and the nearest to `near` before the others.
///
/// # Errors
/// [`CoreError::BadPlace`] when `near` is not on Earth, [`CoreError::BadRouteFile`] when the
/// answer is not a list of places.
#[uniffi::export]
pub fn found_streets(
    answer: &[u8],
    text: &str,
    near: Option<Point>,
) -> Result<Vec<FoundPlace>, CoreError> {
    let near = near
        .map(|near| LatLng::new(near.lat, near.lng).map_err(|_| CoreError::BadPlace))
        .transpose()?;
    Ok(dw_route::found_streets(answer, text, near)?
        .into_iter()
        .map(|street| FoundPlace {
            name: street.name,
            detail: street.detail,
            point: Point::from(street.position),
            away_m: near.map(|near| near.distance_to(street.position).get()),
            is_street: true,
            approximate: false,
        })
        .collect())
}

/// A point on each stretch of the street called `name` near `near`, from an answer of the
/// place search.
///
/// # Errors
/// [`CoreError::BadPlace`] when `near` is not on Earth, [`CoreError::BadRouteFile`] when the
/// answer is not a list of places.
#[uniffi::export]
pub fn street_points(answer: &[u8], name: &str, near: Point) -> Result<Vec<Point>, CoreError> {
    let near = LatLng::new(near.lat, near.lng).map_err(|_| CoreError::BadPlace)?;
    let points = dw_route::street_points(answer, name, near)?;
    Ok(points.into_iter().map(Point::from).collect())
}

pub(crate) fn known(
    streets: Vec<AvoidedStreet>,
) -> Result<Vec<dw_route::AvoidedStreet>, CoreError> {
    let places = |points: Vec<Point>| -> Result<Vec<LatLng>, CoreError> {
        points
            .into_iter()
            .map(|at| LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace))
            .collect()
    };
    streets
        .into_iter()
        .map(|street| {
            Ok(dw_route::AvoidedStreet {
                name: street.name,
                points: places(street.points)?,
                missed: places(street.missed)?,
            })
        })
        .collect()
}

pub(crate) fn stretches(
    roads: &[NamedStretch],
    streets: &[dw_route::AvoidedStreet],
) -> Vec<StreetStretch> {
    dw_route::still_along(roads, streets)
        .into_iter()
        .filter_map(|(street, stretch)| {
            Some(StreetStretch {
                street: streets.get(street)?.name.clone(),
                at: stretch.at.into(),
                ends: stretch.ends,
                line: stretch.line.iter().copied().map(Into::into).collect(),
            })
        })
        .collect()
}
