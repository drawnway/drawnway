//! The comfortable way: fewer crossings and turns across a larger road with no light, and
//! then fewer short weaves on fast roads.
//!
//! The route service cannot be asked for it. The crossings of its answer are found with the
//! map instead, the roads that lead into them are left out, and it is asked again. This holds
//! what is decided in that exchange.

use dw_geo::{LatLng, Seconds};
use serde_json::{Value, json};

use crate::request::MAX_EXCLUDED;

/// A crossing this near a place of the route is not gone around: the road there may be the
/// only one to it, and leaving it out would leave no way at all.
const ENDS_M: f64 = 300.0;
/// The same spot, found again on another answer.
const SAME_SPOT_M: f64 = 10.0;
/// A short drive may always take this much longer.
const ALWAYS_S: f64 = 120.0;

/// How much longer a drive may take to cross at lights.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum Detour {
    Short,
    #[default]
    Medium,
    Long,
}

impl Detour {
    /// The longest drive accepted when the quickest one takes this long.
    fn longest_s(self, quickest_s: f64) -> f64 {
        let factor = match self {
            Self::Short => 1.15,
            Self::Medium => 1.3,
            Self::Long => 1.6,
        };
        (quickest_s * factor).max(quickest_s + ALWAYS_S)
    }
}

/// What is known of one of the routes chosen among. A count is `None` where it is not known.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Offered {
    pub time: Seconds,
    /// The crossings and turns without a light.
    pub unlit: Option<u32>,
    /// The fast roads joined and left again at once, see [`short_weaves`](crate::short_weaves).
    pub weaves: Option<u32>,
}

/// The route with the fewest unlit crossings among those that take no longer than accepted.
/// Of those alike in that, the one with the fewest short weaves, when the weaves of all of
/// them are known, and then the quickest. `None` when no crossing count is known, as nothing
/// can then be said for any of them.
#[must_use]
pub fn most_comfortable(routes: &[Offered], detour: Detour) -> Option<usize> {
    let quickest = routes
        .iter()
        .map(|route| route.time.get())
        .fold(f64::INFINITY, f64::min);
    let longest = detour.longest_s(quickest);
    let within = || {
        routes
            .iter()
            .enumerate()
            .filter(|(_, route)| route.time.get() <= longest)
    };
    let fewest = within().filter_map(|(_, route)| route.unlit).min()?;
    let alike = || within().filter(|(_, route)| route.unlit == Some(fewest));
    let weaves_told = alike().all(|(_, route)| route.weaves.is_some());
    let weaves = |route: &Offered| route.weaves.filter(|_| weaves_told);
    alike()
        .min_by(|(_, a), (_, b)| {
            weaves(a)
                .cmp(&weaves(b))
                .then_with(|| a.time.get().total_cmp(&b.time.get()))
        })
        .map(|(at, _)| at)
}

/// The `body` of a route request with the roads at the `spots` left out too. `None` when that
/// asks for nothing new, as when every spot is near a place of the route or the request is
/// full.
#[must_use]
pub fn around_crossings(body: &str, spots: &[LatLng]) -> Option<String> {
    let mut request: Value = serde_json::from_str(body).ok()?;
    let places = positions(request.get("locations")?);
    let mut excluded = request
        .get("exclude_locations")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut known: Vec<LatLng> = excluded.iter().filter_map(position).collect();
    let before = excluded.len();
    for &spot in spots {
        let near = |points: &[LatLng], within: f64| {
            points
                .iter()
                .any(|point| point.distance_to(spot).get() < within)
        };
        if excluded.len() >= MAX_EXCLUDED {
            break;
        }
        if !near(&places, ENDS_M) && !near(&known, SAME_SPOT_M) {
            excluded.push(json!({"lat": spot.lat(), "lon": spot.lng()}));
            known.push(spot);
        }
    }
    if excluded.len() == before {
        return None;
    }
    request
        .as_object_mut()?
        .insert("exclude_locations".to_owned(), Value::Array(excluded));
    Some(request.to_string())
}

fn positions(places: &Value) -> Vec<LatLng> {
    places
        .as_array()
        .map(|places| places.iter().filter_map(position).collect())
        .unwrap_or_default()
}

fn position(place: &Value) -> Option<LatLng> {
    let lat = place.get("lat")?.as_f64()?;
    let lng = place.get("lon")?.as_f64()?;
    LatLng::new(lat, lng).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn route(minutes: f64, unlit: Option<u32>) -> Offered {
        Offered {
            time: Seconds::new(minutes * 60.0),
            unlit,
            weaves: None,
        }
    }

    fn weaving(minutes: f64, unlit: u32, weaves: Option<u32>) -> Offered {
        Offered {
            weaves,
            ..route(minutes, Some(unlit))
        }
    }

    #[test]
    fn of_equal_crossings_the_fewer_weaves_go_first() {
        let routes = [weaving(20.0, 1, Some(2)), weaving(22.0, 1, Some(0))];
        assert_eq!(most_comfortable(&routes, Detour::Medium), Some(1));
        // Crossings count before weaves, and the time accepted before both.
        let crossed = [weaving(20.0, 1, Some(2)), weaving(22.0, 2, Some(0))];
        assert_eq!(most_comfortable(&crossed, Detour::Medium), Some(0));
        let slow = [weaving(20.0, 1, Some(2)), weaving(40.0, 1, Some(0))];
        assert_eq!(most_comfortable(&slow, Detour::Medium), Some(0));
    }

    #[test]
    fn weaves_not_known_of_all_alike_change_nothing() {
        for (first, second) in [(None, None), (Some(2), None), (None, Some(0))] {
            let routes = [weaving(20.0, 1, first), weaving(22.0, 1, second)];
            assert_eq!(most_comfortable(&routes, Detour::Medium), Some(0));
        }
    }

    #[test]
    fn the_fewest_crossings_win_within_the_time_accepted() {
        let routes = [
            route(20.0, Some(5)),
            route(22.0, Some(3)),
            route(25.0, Some(1)),
            route(31.0, Some(0)),
        ];
        assert_eq!(most_comfortable(&routes, Detour::Short), Some(1));
        assert_eq!(most_comfortable(&routes, Detour::Medium), Some(2));
        assert_eq!(most_comfortable(&routes, Detour::Long), Some(3));
    }

    #[test]
    fn of_two_alike_the_quicker_and_a_short_drive_may_take_two_minutes_more() {
        let alike = [route(21.0, Some(1)), route(20.0, Some(1))];
        assert_eq!(most_comfortable(&alike, Detour::Medium), Some(1));
        let short = [route(3.0, Some(2)), route(5.0, Some(0))];
        assert_eq!(most_comfortable(&short, Detour::Short), Some(1));
    }

    #[test]
    fn a_route_not_counted_is_never_called_the_most_comfortable() {
        let routes = [route(20.0, None), route(21.0, Some(4))];
        assert_eq!(most_comfortable(&routes, Detour::Medium), Some(1));
        assert_eq!(most_comfortable(&[route(20.0, None)], Detour::Medium), None);
        assert_eq!(most_comfortable(&[], Detour::Medium), None);
    }

    const BODY: &str = r#"{"locations":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":0.1}],"costing":"auto","exclude_locations":[{"lat":0.0,"lon":0.03}]}"#;

    fn at(lng: f64) -> LatLng {
        LatLng::new(0.0, lng).unwrap()
    }

    fn left_out(body: &str) -> usize {
        let body: Value = serde_json::from_str(body).unwrap();
        assert_eq!(body["costing"], "auto");
        body["exclude_locations"].as_array().unwrap().len()
    }

    #[test]
    fn crossings_are_left_out_beside_what_was_already() {
        let asked = around_crossings(BODY, &[at(0.05), at(0.06), at(0.050_01)]).unwrap();
        assert_eq!(left_out(&asked), 3);
        let many: Vec<LatLng> = (0..80).map(|i| at(0.01 + f64::from(i) * 0.001)).collect();
        assert_eq!(
            left_out(&around_crossings(BODY, &many).unwrap()),
            MAX_EXCLUDED
        );
    }

    #[test]
    fn nothing_new_to_go_around_asks_nothing() {
        // At the start, at the end, and one that is left out already.
        assert_eq!(
            around_crossings(BODY, &[at(0.001), at(0.099), at(0.03)]),
            None
        );
        assert_eq!(around_crossings(BODY, &[]), None);
        assert_eq!(around_crossings("{", &[at(0.05)]), None);
    }
}
