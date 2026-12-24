//! The tolls of a route, as records.

use crate::electric::whole;
use crate::{CoreError, Point};

/// What the toll points of one currency add up to.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TollSum {
    pub amount: f64,
    /// The three letters of the currency.
    pub currency: String,
}

/// The toll coming up.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TollAhead {
    /// Where on the route it is, which tells it from the next one.
    pub along_m: f64,
    pub distance_m: f64,
    /// The price for a car, when the map has one clear price.
    pub price: Option<TollSum>,
    /// The year and month of that price in the map, as `2026-03`.
    pub as_of: Option<String>,
}

impl From<dw_app::TollAhead> for TollAhead {
    fn from(toll: dw_app::TollAhead) -> Self {
        Self {
            along_m: toll.along.get(),
            distance_m: toll.distance.get(),
            price: toll.price.map(TollSum::from),
            as_of: toll.as_of,
        }
    }
}

impl From<dw_route::TollSum> for TollSum {
    fn from(sum: dw_route::TollSum) -> Self {
        Self {
            amount: sum.amount,
            currency: sum.currency,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Tolls {
    /// How many toll points the route goes through.
    pub points: u32,
    /// How many of them the map has one clear price for.
    pub priced: u32,
    pub sums: Vec<TollSum>,
    /// The year and month of the oldest of those prices in the map, as `2026-03`.
    pub as_of: Option<String>,
    /// The countries on the way that sell a motorway pass, as two-letter codes.
    pub passes: Vec<String>,
}

/// The query for the tolls of a route. [`tolls_along`] reads the answer.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth, [`CoreError::BadRouteFile`] for a line
/// with no length.
#[uniffi::export]
pub fn tolls_query(line: Vec<Point>) -> Result<String, CoreError> {
    Ok(dw_route::tolls_query(&whole(line)?))
}

/// Reads the answer to [`tolls_query`].
///
/// # Errors
/// As [`tolls_query`], and [`CoreError::BadRouteFile`] for an answer that cannot be read.
#[uniffi::export]
pub fn tolls_along(line: Vec<Point>, answer: &[u8]) -> Result<Tolls, CoreError> {
    let tolls = dw_route::tolls_along(answer, &whole(line)?)?;
    Ok(Tolls {
        points: tolls.points,
        priced: tolls.priced,
        sums: tolls.sums.into_iter().map(TollSum::from).collect(),
        as_of: tolls.as_of,
        passes: tolls.passes,
    })
}
