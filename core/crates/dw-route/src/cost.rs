//! What a trip costs before it is driven: the running of the vehicle and the tolls.

use dw_geo::Meters;

use crate::tolls::{TollSum, Tolls, add_to};

/// What a trip comes to, and what of it is not known.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct TripCost {
    /// One sum for each currency, that of the vehicle first.
    pub sums: Vec<TollSum>,
    /// How many tolls have no price, and are not in the sums.
    pub unpriced: u32,
}

/// The cost of a trip of `length`. `a_kilometer` is what the driver says one costs, in fuel or
/// energy. Without it the sums are the tolls alone.
#[must_use]
pub fn trip_cost(length: Meters, a_kilometer: Option<&TollSum>, tolls: Option<&Tolls>) -> TripCost {
    let mut sums = Vec::new();
    if let Some(each) = a_kilometer {
        sums.push(TollSum {
            amount: each.amount * length.get() / 1_000.0,
            currency: each.currency.clone(),
        });
    }
    for sum in tolls.iter().flat_map(|tolls| &tolls.sums) {
        add_to(&mut sums, sum);
    }
    TripCost {
        sums,
        unpriced: tolls.map_or(0, |tolls| tolls.points.saturating_sub(tolls.priced)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sum(amount: f64, currency: &str) -> TollSum {
        TollSum::new(amount, currency).unwrap()
    }

    #[test]
    fn a_toll_with_no_price_is_said_to_be_missing_from_the_sum() {
        let tolls = Tolls {
            points: 3,
            priced: 2,
            sums: vec![sum(8.0, "EUR"), sum(20.0, "CHF")],
            ..Tolls::default()
        };
        let cost = trip_cost(Meters::new(50_000.0), Some(&sum(0.12, "EUR")), Some(&tolls));

        assert_eq!(cost.unpriced, 1);
        assert_eq!(cost.sums.len(), 2);
        assert!((cost.sums[0].amount - 14.0).abs() < 1e-9);
        assert_eq!(cost.sums[1], sum(20.0, "CHF"));
    }

    #[test]
    fn with_nothing_known_nothing_is_said() {
        assert_eq!(trip_cost(Meters::new(9.0), None, None), TripCost::default());
        assert_eq!(
            trip_cost(Meters::new(9.0), None, Some(&Tolls::default())),
            TripCost::default()
        );
    }
}
