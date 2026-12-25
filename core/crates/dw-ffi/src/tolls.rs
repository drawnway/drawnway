//! The tolls of a route, as records.

use dw_geo::{LatLng, Meters};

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
    /// The price is the one the driver paid before.
    pub own: bool,
}

impl From<dw_app::TollAhead> for TollAhead {
    fn from(toll: dw_app::TollAhead) -> Self {
        Self {
            along_m: toll.along.get(),
            distance_m: toll.distance.get(),
            price: toll.price.map(TollSum::from),
            as_of: toll.as_of,
            own: toll.own,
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

/// A toll on a route.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Toll {
    pub at: Point,
    pub along_m: f64,
    pub price: Option<TollSum>,
    pub as_of: Option<String>,
    /// The price is the one the driver paid before.
    pub own: bool,
}

/// What the driver paid at a toll, which counts for more than the map.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OwnToll {
    pub at: Point,
    pub price: TollSum,
    /// The year and month it was paid, as `2026-03`.
    pub as_of: String,
}

/// The prices that can be ones. What was kept badly is left out, and spoils no other.
pub(crate) fn own_prices(own: Vec<OwnToll>) -> Vec<dw_route::OwnToll> {
    own.into_iter()
        .filter_map(|paid| {
            Some(dw_route::OwnToll {
                at: LatLng::new(paid.at.lat, paid.at.lng).ok()?,
                price: dw_route::TollSum::new(paid.price.amount, &paid.price.currency)?,
                as_of: paid.as_of,
            })
        })
        .collect()
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Tolls {
    pub plazas: Vec<Toll>,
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

impl From<dw_route::Tolls> for Tolls {
    fn from(tolls: dw_route::Tolls) -> Self {
        Self {
            plazas: tolls.plazas.into_iter().map(Toll::from).collect(),
            points: tolls.points,
            priced: tolls.priced,
            sums: tolls.sums.into_iter().map(TollSum::from).collect(),
            as_of: tolls.as_of,
            passes: tolls.passes,
        }
    }
}

impl From<dw_route::TollPlaza> for Toll {
    fn from(plaza: dw_route::TollPlaza) -> Self {
        Self {
            at: plaza.at.into(),
            along_m: plaza.along.get(),
            price: plaza.price.map(TollSum::from),
            as_of: plaza.as_of,
            own: plaza.own,
        }
    }
}

/// What a trip comes to, and what of it is not known.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TripCost {
    /// One sum for each currency, that of the vehicle first.
    pub sums: Vec<TollSum>,
    /// How many tolls have no price, and are not in the sums.
    pub unpriced: u32,
}

/// The cost of a trip of `length_m`. `a_kilometer` is what the driver says one costs, in fuel or
/// energy. Without it the sums are the tolls alone.
#[uniffi::export]
#[must_use]
pub fn trip_cost(length_m: f64, a_kilometer: Option<TollSum>, tolls: Option<Tolls>) -> TripCost {
    let each = a_kilometer.and_then(|each| dw_route::TollSum::new(each.amount, &each.currency));
    let tolls = tolls.map(|tolls| dw_route::Tolls {
        points: tolls.points,
        priced: tolls.priced,
        sums: tolls
            .sums
            .iter()
            .filter_map(|sum| dw_route::TollSum::total(sum.amount, &sum.currency))
            .collect(),
        ..dw_route::Tolls::default()
    });
    let cost = dw_route::trip_cost(Meters::new(length_m), each.as_ref(), tolls.as_ref());
    TripCost {
        sums: cost.sums.into_iter().map(TollSum::from).collect(),
        unpriced: cost.unpriced,
    }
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
pub fn tolls_along(line: Vec<Point>, answer: &[u8], own: Vec<OwnToll>) -> Result<Tolls, CoreError> {
    let tolls = dw_route::tolls_along(answer, &whole(line)?, &own_prices(own))?;
    Ok(tolls.into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tolls_that_add_up_to_more_than_one_price_can_be_are_in_the_cost() {
        let tolls = Tolls {
            points: 3,
            priced: 3,
            sums: vec![TollSum {
                amount: 1_200_000.0,
                currency: "VND".to_owned(),
            }],
            as_of: None,
            passes: Vec::new(),
            plazas: Vec::new(),
        };
        let cost = trip_cost(1_000.0, None, Some(tolls));
        assert_eq!(cost.sums.len(), 1);
    }
}
