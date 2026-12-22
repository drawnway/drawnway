//! What the route service is asked for a road route, in the words of Valhalla.
//!
//! The options are those of its `auto` costing:
//! <https://valhalla.github.io/valhalla/api/route/api-reference/>

use dw_geo::LatLng;

/// Seconds a turn onto another road costs when fewer turns are wanted. The service charges 5.
const FEWER_TURNS_PENALTY_S: u32 = 60;

/// Which road route to ask for.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum RouteStyle {
    /// The route of the service as it comes, with nothing changed.
    #[default]
    Comfortable,
    /// Highways are favoured.
    Fastest,
    /// The least distance. The service then weighs nothing else, so avoiding has no effect.
    Shortest,
    /// A longer way is taken over leaving the road.
    FewerTurns,
}

/// The choices of the driver for a road route.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct RouteOptions {
    pub style: RouteStyle,
    pub avoid_highways: bool,
    pub avoid_tolls: bool,
}

impl RouteOptions {
    /// The members of the costing options, none when the service is left to its own.
    fn costing(self) -> Vec<String> {
        let mut costing = Vec::new();
        match self.style {
            RouteStyle::Shortest => return vec![r#""shortest":true"#.to_owned()],
            RouteStyle::FewerTurns => {
                costing.push(format!(r#""maneuver_penalty":{FEWER_TURNS_PENALTY_S}"#));
            }
            RouteStyle::Comfortable | RouteStyle::Fastest => {}
        }
        if self.avoid_highways {
            costing.push(r#""use_highways":0.0"#.to_owned());
        } else if self.style == RouteStyle::Fastest {
            costing.push(r#""use_highways":1.0"#.to_owned());
        }
        if self.avoid_tolls {
            costing.push(r#""use_tolls":0.0"#.to_owned());
        }
        costing
    }
}

/// The body of a route request: a car from one point to another, nothing spoken.
#[must_use]
pub fn road_route_request(from: LatLng, to: LatLng, options: RouteOptions) -> String {
    let place = |point: LatLng| format!(r#"{{"lat":{:.6},"lon":{:.6}}}"#, point.lat(), point.lng());
    let costing = options.costing();
    let costing_options = if costing.is_empty() {
        String::new()
    } else {
        format!(r#","costing_options":{{"auto":{{{}}}}}"#, costing.join(","))
    };
    format!(
        r#"{{"locations":[{},{}],"costing":"auto","directions_type":"none","units":"kilometers"{costing_options}}}"#,
        place(from),
        place(to),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    const PLAIN: &str = r#"{"locations":[{"lat":-23.561414,"lon":-46.655881},{"lat":48.858370,"lon":2.294481}],"costing":"auto","directions_type":"none","units":"kilometers"}"#;

    fn request(style: RouteStyle, avoid_highways: bool, avoid_tolls: bool) -> String {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions {
            style,
            avoid_highways,
            avoid_tolls,
        };
        road_route_request(from, to, options)
    }

    fn with_costing(members: &str) -> String {
        let open = PLAIN.strip_suffix('}').unwrap();
        format!(r#"{open},"costing_options":{{"auto":{{{members}}}}}}}"#)
    }

    #[test]
    fn the_default_asks_for_nothing_more() {
        assert_eq!(request(RouteStyle::default(), false, false), PLAIN);
        assert_eq!(RouteOptions::default().style, RouteStyle::Comfortable);
    }

    #[test]
    fn each_style_asks_in_its_own_way() {
        assert_eq!(
            request(RouteStyle::Fastest, false, false),
            with_costing(r#""use_highways":1.0"#)
        );
        assert_eq!(
            request(RouteStyle::Shortest, false, false),
            with_costing(r#""shortest":true"#)
        );
        assert_eq!(
            request(RouteStyle::FewerTurns, false, false),
            with_costing(r#""maneuver_penalty":60"#)
        );
    }

    #[test]
    fn each_switch_keeps_the_route_off_what_it_names() {
        assert_eq!(
            request(RouteStyle::Comfortable, true, false),
            with_costing(r#""use_highways":0.0"#)
        );
        assert_eq!(
            request(RouteStyle::Comfortable, false, true),
            with_costing(r#""use_tolls":0.0"#)
        );
        assert_eq!(
            request(RouteStyle::FewerTurns, true, true),
            with_costing(r#""maneuver_penalty":60,"use_highways":0.0,"use_tolls":0.0"#)
        );
    }

    #[test]
    fn avoiding_highways_wins_over_favouring_them() {
        assert_eq!(
            request(RouteStyle::Fastest, true, false),
            with_costing(r#""use_highways":0.0"#)
        );
    }

    #[test]
    fn the_shortest_way_is_weighed_by_distance_alone() {
        assert_eq!(
            request(RouteStyle::Shortest, true, true),
            with_costing(r#""shortest":true"#)
        );
    }
}
