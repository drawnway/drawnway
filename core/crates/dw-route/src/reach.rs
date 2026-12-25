//! How far the charge goes in every direction, with no route and no service asked.

use dw_geo::{Bearing, LatLng, Meters};

use crate::Battery;
use crate::energy::flat_percent_per_m;

/// How much longer the road to a place is than the straight line to it. It differs between
/// places: about 1.2 to 1.4 between towns, more where water or hills are in the way.
const WINDING: f64 = 1.4;
/// Farther than any car goes on a charge: a number was mistyped, and a circle this large means
/// nothing.
const FARTHEST_M: f64 = 1_500_000.0;
/// The corners a circle is drawn with.
const CORNERS: u16 = 72;

/// Two circles around a place. Within the first the charge should do, past the second it does not.
#[derive(Debug, Clone, PartialEq)]
pub struct Reach {
    /// In a straight line, by roads that wind as roads do.
    pub likely: Meters,
    /// In a straight line, by a road as straight.
    pub most: Meters,
    pub likely_line: Vec<LatLng>,
    pub most_line: Vec<LatLng>,
}

/// How far `battery` goes from `here` before only the reserve is left, on flat roads at everyday
/// speeds. None when the charge is down to the reserve.
#[must_use]
pub fn reach_from(here: LatLng, battery: &Battery) -> Option<Reach> {
    let spare = battery.now_percent - battery.reserve_percent;
    let most = spare / flat_percent_per_m(battery.consumption());
    // Before the limit, which would make a distance of what is not a number.
    if !(most.is_finite() && most > 0.0) {
        return None;
    }
    let most = most.min(FARTHEST_M);
    let likely = most / WINDING;
    Some(Reach {
        likely: Meters::new(likely),
        most: Meters::new(most),
        likely_line: circle(here, likely),
        most_line: circle(here, most),
    })
}

/// Closed: the first point is there again at the end.
fn circle(middle: LatLng, radius: f64) -> Vec<LatLng> {
    (0..=CORNERS)
        .map(|corner| {
            let turned = f64::from(corner % CORNERS) * 360.0 / f64::from(CORNERS);
            middle.destination(Bearing::new(turned), Meters::new(radius))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::MILD_C;

    /// 60 kWh at 20 kWh for 100 km: 300 km when full.
    fn battery(now_percent: f64) -> Battery {
        Battery {
            kwh: 60.0,
            kwh_per_100_km: 20.0,
            max_kw: 100.0,
            now_percent,
            reserve_percent: 10.0,
            temperature_c: MILD_C,
            factor: 1.0,
        }
    }

    fn here() -> LatLng {
        LatLng::new(-23.5614, -46.6559).unwrap()
    }

    #[test]
    fn the_circles_grow_with_the_charge_over_what_is_kept() {
        let half = reach_from(here(), &battery(60.0)).unwrap();
        assert!((half.most.get() - 150_000.0).abs() < 1.0);
        assert!(half.likely < half.most);
        let full = reach_from(here(), &battery(100.0)).unwrap();
        assert!((full.most.get() - 270_000.0).abs() < 1.0);
        for corner in &full.most_line {
            let away = here().distance_to(*corner).get();
            assert!((away - 270_000.0).abs() < 500.0, "{away}");
        }
        assert_eq!(full.most_line.first(), full.most_line.last());
    }

    #[test]
    fn cold_and_a_thirsty_car_draw_them_in() {
        let mild = reach_from(here(), &battery(100.0)).unwrap();
        let cold = Battery {
            temperature_c: 0.0,
            ..battery(100.0)
        };
        let thirsty = Battery {
            factor: 1.2,
            ..battery(100.0)
        };
        assert!(reach_from(here(), &cold).unwrap().most < mild.most);
        assert!(reach_from(here(), &thirsty).unwrap().most < mild.most);
    }

    #[test]
    fn a_charge_down_to_what_is_kept_reaches_nowhere() {
        assert_eq!(reach_from(here(), &battery(10.0)), None);
        assert_eq!(reach_from(here(), &battery(5.0)), None);
        assert_eq!(reach_from(here(), &battery(f64::NAN)), None);
    }
}
