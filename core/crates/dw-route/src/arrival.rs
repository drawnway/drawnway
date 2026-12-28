//! Where a car enters a place found by its name. The map knows a shop, a school or a hospital by
//! the middle of its building, and the road nearest to that is as often as not the street behind.
//!
//! What the place search says of the place (its street and size) and what the route service says of
//! the roads around it are read together: a car park of its own first, else its own street.

use dw_geo::{LatLng, Meters, decode};
use serde_json::Value;

use crate::error::RouteError;
use crate::place_search::words;
use crate::provider::{found_place, places_in};
use crate::xml::check_size;

/// The answer is of the same place when it is this near: positions are asked for rounded.
const SAME_PLACE_M: f64 = 3.0;
/// A place this far from its middle to its corner is large enough for a car park of its own.
const LARGE_M: f64 = 20.0;
/// How far outside the bounds of the place an aisle of its car park may run.
const LOT_MARGIN_M: f64 = 40.0;
/// How far past the corners of the place roads are looked for, and how far at most.
const PAST_CORNERS_M: f64 = 60.0;
const MOST_RADIUS_M: f64 = 200.0;
/// The most roads of an answer read.
const MAX_ROADS: usize = 400;

/// The uses of a road that is not one the public drives through.
const INTERNAL: [&str; 4] = ["parking_aisle", "service_road", "driveway", "alley"];
const AISLE: &str = "parking_aisle";

/// Meters east and north of the place.
type Flat = (f64, f64);

/// What the place search knows of a place.
struct Site {
    street: Option<String>,
    /// Half its width and half its height.
    half: Flat,
    /// The middle of its bounds.
    center: Flat,
}

/// A road near the place, at its point nearest to it.
struct Road {
    point: LatLng,
    at: Flat,
    away_m: f64,
    usage: String,
    names: Vec<String>,
    shape: Vec<Flat>,
}

/// The body of the request for the roads around the place at `at`, from the answer of the place
/// search about that point. None when there is nothing to tell its entrance by: another place
/// answered, or a small one with no street.
///
/// # Errors
/// [`RouteError::Json`] and [`RouteError::UnknownFormat`] for an answer that cannot be read,
/// and the size error of any file.
pub fn arrival_request(place: &[u8], at: LatLng) -> Result<Option<String>, RouteError> {
    Ok(site_at(place, at)?.map(|site| {
        let radius = (site.corner_m() + PAST_CORNERS_M).min(MOST_RADIUS_M);
        format!(
            r#"{{"locations":[{{"lat":{:.6},"lon":{:.6},"radius":{radius:.0},"search_filter":{{"exclude_tunnel":true}}}}],"costing":"auto","verbose":true}}"#,
            at.lat(),
            at.lng(),
        )
    }))
}

/// Where a route to the place at `at` should end, from the same answer of the place search and the
/// one to [`arrival_request`]. None when the map does not tell: the place itself is then as good.
///
/// # Errors
/// As [`arrival_request`].
pub fn arrival_point(place: &[u8], roads: &[u8], at: LatLng) -> Result<Option<LatLng>, RouteError> {
    let Some(site) = site_at(place, at)? else {
        return Ok(None);
    };
    let roads = roads_of(roads, at)?;
    let lot = roads
        .iter()
        .filter(|road| {
            site.is_large() && road.usage == AISLE && site.outside_m(road.at) <= LOT_MARGIN_M
        })
        .find(|road| !is_across_a_street(road, &roads));
    let own_street = || {
        let street = words(site.street.as_deref()?);
        roads
            .iter()
            .find(|road| road.names.iter().any(|name| words(name) == street))
    };
    Ok(lot.or_else(own_street).map(|road| road.point))
}

impl Site {
    fn corner_m(&self) -> f64 {
        self.half.0.hypot(self.half.1)
    }

    fn is_large(&self) -> bool {
        self.corner_m() >= LARGE_M
    }

    /// How far a point is outside the bounds of the place.
    fn outside_m(&self, (east, north): Flat) -> f64 {
        let past = |at: f64, middle: f64, half: f64| ((at - middle).abs() - half).max(0.0);
        past(east, self.center.0, self.half.0).hypot(past(north, self.center.1, self.half.1))
    }
}

/// The place that stands at `at`, when the answer has it and says something to tell its entrance by.
fn site_at(bytes: &[u8], at: LatLng) -> Result<Option<Site>, RouteError> {
    let features = places_in(bytes)?;
    let site = features.iter().find_map(|feature| {
        let middle = found_place(feature)?.position;
        if middle.distance_to(at) > Meters::new(SAME_PLACE_M) {
            return None;
        }
        let properties = feature.get("properties")?;
        let street = properties.get("street").and_then(Value::as_str);
        let (center, half) = bounds(properties, at).unwrap_or_default();
        Some(Site {
            street: street
                .filter(|name| !words(name).is_empty())
                .map(str::to_owned),
            half,
            center,
        })
    });
    Ok(site.filter(|site| site.street.is_some() || site.is_large()))
}

/// The middle and the half size of the bounds of a place, which come as west, north, east, south.
fn bounds(properties: &Value, from: LatLng) -> Option<(Flat, Flat)> {
    let extent = properties.get("extent")?.as_array()?;
    let side = |index: usize| extent.get(index).and_then(Value::as_f64);
    let corner = |lng, lat| LatLng::new(lat, lng).ok().map(|it| flat(from, it));
    let (west, north) = corner(side(0)?, side(1)?)?;
    let (east, south) = corner(side(2)?, side(3)?)?;
    Some((
        (f64::midpoint(west, east), f64::midpoint(north, south)),
        ((east - west).abs() / 2.0, (north - south).abs() / 2.0),
    ))
}

/// The roads of the answer, the nearest first. One that cannot be read is left out.
fn roads_of(bytes: &[u8], from: LatLng) -> Result<Vec<Road>, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let place = answer.get(0).ok_or(RouteError::UnknownFormat)?;
    // With no road around there is no list, which is an answer too.
    let edges = place.get("edges").and_then(Value::as_array);
    let mut roads: Vec<Road> = edges
        .into_iter()
        .flatten()
        .take(MAX_ROADS)
        .filter_map(|edge| road(edge, from))
        .collect();
    roads.sort_by(|a, b| a.away_m.total_cmp(&b.away_m));
    Ok(roads)
}

fn road(edge: &Value, from: LatLng) -> Option<Road> {
    let number = |key| edge.get(key).and_then(Value::as_f64);
    let point = LatLng::new(number("correlated_lat")?, number("correlated_lon")?).ok()?;
    let usage = edge.pointer("/edge/classification/use")?.as_str()?;
    let shape = edge.pointer("/edge_info/shape").and_then(Value::as_str)?;
    let names = edge.pointer("/edge_info/names").and_then(Value::as_array);
    Some(Road {
        point,
        at: flat(from, point),
        away_m: from.distance_to(point).get(),
        usage: usage.to_owned(),
        names: names
            .into_iter()
            .flatten()
            .filter_map(|name| name.as_str().map(str::to_owned))
            .collect(),
        shape: decode(shape, 6)
            .ok()?
            .into_iter()
            .map(|it| flat(from, it))
            .collect(),
    })
}

/// Whether a street everyone drives through runs between the place and the road: the car park is
/// then of the neighbour across it.
fn is_across_a_street(road: &Road, roads: &[Road]) -> bool {
    roads
        .iter()
        .filter(|other| !INTERNAL.contains(&other.usage.as_str()))
        .flat_map(|street| street.shape.iter().zip(street.shape.iter().skip(1)))
        .any(|(&a, &b)| cross((0.0, 0.0), road.at, a, b))
}

/// Whether the stretch from `a` to `b` and the one from `c` to `d` cross.
fn cross(a: Flat, b: Flat, c: Flat, d: Flat) -> bool {
    let side = |p: Flat, q: Flat, r: Flat| (q.0 - p.0) * (r.1 - p.1) - (q.1 - p.1) * (r.0 - p.0);
    side(a, b, c) * side(a, b, d) < 0.0 && side(c, d, a) * side(c, d, b) < 0.0
}

fn flat(from: LatLng, to: LatLng) -> Flat {
    /// Meters in a degree of latitude.
    const DEGREE_M: f64 = 111_195.0;
    (
        from.lng_to(to) * DEGREE_M * from.lat().to_radians().cos(),
        (to.lat() - from.lat()) * DEGREE_M,
    )
}

#[cfg(test)]
mod tests {
    use dw_geo::encode;

    use super::*;

    const DEGREE_M: f64 = 111_195.0;

    /// On the equator, where a degree is as long both ways.
    fn point((east, north): Flat) -> LatLng {
        LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap()
    }

    fn here() -> LatLng {
        point((0.0, 0.0))
    }

    /// The answer about a place `half` meters from its middle to each side, on `street`.
    fn place(street: Option<&str>, half: f64) -> Vec<u8> {
        let side = half / DEGREE_M;
        let street = street.map_or(String::new(), |it| format!(r#""street":"{it}","#));
        format!(
            r#"{{"features":[{{"geometry":{{"coordinates":[0.0,0.0]}},"properties":{{{street}"name":"Market","extent":[-{side},{side},{side},-{side}]}}}}]}}"#
        )
        .into_bytes()
    }

    /// A road from one point to another, nearest to the place at `near`.
    fn road(usage: &str, name: &str, near: Flat, ends: [Flat; 2]) -> String {
        let shape = encode(&ends.map(point), 6).unwrap();
        let shape = serde_json::to_string(&shape).unwrap();
        let near = point(near);
        format!(
            r#"{{"correlated_lat":{},"correlated_lon":{},"edge":{{"classification":{{"use":"{usage}"}}}},"edge_info":{{"names":["{name}"],"shape":{shape}}}}}"#,
            near.lat(),
            near.lng()
        )
    }

    fn answer(roads: &[String]) -> Vec<u8> {
        format!(r#"[{{"edges":[{}]}}]"#, roads.join(",")).into_bytes()
    }

    fn back_street() -> String {
        road(
            "road",
            "Back Street",
            (0.0, 45.0),
            [(-200.0, 45.0), (200.0, 45.0)],
        )
    }

    fn front_street() -> String {
        road(
            "road",
            "Rua São João",
            (0.0, -90.0),
            [(-200.0, -90.0), (200.0, -90.0)],
        )
    }

    fn aisle(north: f64) -> String {
        road(AISLE, "", (0.0, north), [(-20.0, north), (20.0, north)])
    }

    fn arrives(place: &[u8], roads: &[String]) -> Option<f64> {
        arrival_point(place, &answer(roads), here())
            .unwrap()
            .map(|it| (it.lat() * DEGREE_M).round())
    }

    #[test]
    fn a_large_place_is_entered_by_its_own_car_park() {
        let roads = [back_street(), front_street(), aisle(-60.0)];
        assert_eq!(
            arrives(&place(Some("Rua São João"), 35.0), &roads),
            Some(-60.0)
        );
        assert_eq!(arrives(&place(None, 35.0), &roads), Some(-60.0));
    }

    #[test]
    fn a_car_park_across_a_street_or_far_away_is_of_a_neighbour() {
        let street = Some("Rua São João");
        let across = [back_street(), front_street(), aisle(60.0)];
        assert_eq!(arrives(&place(street, 35.0), &across), Some(-90.0));
        let far = [back_street(), front_street(), aisle(-80.0)];
        assert_eq!(arrives(&place(street, 35.0), &far), Some(-90.0));
    }

    #[test]
    fn a_place_with_no_car_park_is_entered_from_the_street_of_its_address() {
        let roads = [back_street(), front_street(), aisle(-20.0)];
        // Written with no accents, and too small to have a car park of its own.
        assert_eq!(
            arrives(&place(Some("rua sao joao"), 8.0), &roads),
            Some(-90.0)
        );
    }

    #[test]
    fn with_nothing_to_tell_the_entrance_by_the_place_itself_stands() {
        assert_eq!(
            arrives(&place(Some("Elsewhere"), 8.0), &[back_street()]),
            None
        );
        assert_eq!(arrives(&place(Some("Elsewhere"), 8.0), &[]), None);
        assert_eq!(arrival_request(&place(None, 8.0), here()).unwrap(), None);
        // What stands beside a point pressed on the map is not that point.
        let beside = point((12.0, 0.0));
        let market = place(Some("Elsewhere"), 35.0);
        assert_eq!(arrival_request(&market, beside).unwrap(), None);
    }

    #[test]
    fn roads_are_looked_for_past_the_corners_of_the_place() {
        let radius = |half| {
            let body = arrival_request(&place(Some("A"), half), here())
                .unwrap()
                .unwrap();
            let body: Value = serde_json::from_str(&body).unwrap();
            body["locations"][0]["radius"].as_f64().unwrap()
        };
        assert!((radius(30.0) - 102.0).abs() < 1.0);
        assert!((radius(900.0) - 200.0).abs() < 1.0);
    }

    #[test]
    fn what_is_no_answer_is_refused() {
        let market = place(Some("A"), 35.0);
        assert!(arrival_request(b"<html>", here()).is_err());
        assert!(arrival_point(&market, b"<html>", here()).is_err());
        assert!(arrival_point(&market, br#"{"error":1}"#, here()).is_err());
    }
}
