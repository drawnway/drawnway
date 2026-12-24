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

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Tolls {
    /// How many toll points the route goes through.
    pub points: u32,
    /// How many of them the map has one clear price for.
    pub priced: u32,
    pub sums: Vec<TollSum>,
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
        sums: tolls
            .sums
            .into_iter()
            .map(|sum| TollSum {
                amount: sum.amount,
                currency: sum.currency,
            })
            .collect(),
        passes: tolls.passes,
    })
}
