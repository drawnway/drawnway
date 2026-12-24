//! How a route climbs and falls, from the heights a service gives along it.

use dw_geo::{Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::xml::check_size;

/// The heights asked for along a route: enough for a drawing as wide as a phone.
const SAMPLES: u32 = 200;
/// A rise smaller than this is the noise of the height data, not a hill.
const HILL_M: f64 = 10.0;
/// No road is lower or higher than these.
const ON_EARTH_M: std::ops::RangeInclusive<f64> = -500.0..=9_000.0;

/// How high the road is at a distance along the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HeightAt {
    pub at: Meters,
    pub height: Meters,
}

/// The heights along a route, and how much it goes up and down in all.
#[derive(Debug, Clone, PartialEq)]
pub struct Heights {
    pub along: Vec<HeightAt>,
    pub up: Meters,
    pub down: Meters,
}

/// The body of the request for the heights along a line, at even distances.
#[must_use]
pub fn heights_request(line: &Polyline) -> String {
    let step = line.length().get() / f64::from(SAMPLES - 1);
    let shape: Vec<String> = (0..SAMPLES)
        .map(|index| {
            let point = line.point_at(Meters::new(step * f64::from(index)));
            format!(r#"{{"lat":{:.5},"lon":{:.5}}}"#, point.lat(), point.lng())
        })
        .collect();
    format!(r#"{{"range":true,"shape":[{}]}}"#, shape.join(","))
}

/// Reads the answer. A place the service knows no height of is left out.
///
/// # Errors
/// [`RouteError::TooLarge`] and [`RouteError::Json`] for an answer that cannot be read,
/// [`RouteError::NoLine`] when it holds no two heights.
pub fn heights(bytes: &[u8]) -> Result<Heights, RouteError> {
    check_size(bytes)?;
    let answer: Value =
        serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
    let rows = answer
        .get("range_height")
        .and_then(Value::as_array)
        .ok_or(RouteError::NoLine)?;
    let mut last = 0.0;
    let along: Vec<HeightAt> = rows
        .iter()
        .take(usize::try_from(SAMPLES).unwrap_or(usize::MAX))
        .filter_map(|row| {
            let at = row.get(0)?.as_f64()?;
            let height = row.get(1)?.as_f64()?;
            if at < last || !ON_EARTH_M.contains(&height) {
                return None;
            }
            last = at;
            Some(HeightAt {
                at: Meters::new(at),
                height: Meters::new(height),
            })
        })
        .collect();
    if along.len() < 2 {
        return Err(RouteError::NoLine);
    }
    let (up, down) = climbs(&along);
    Ok(Heights { along, up, down })
}

/// How much the route rises and falls, counting only what is a hill.
fn climbs(along: &[HeightAt]) -> (Meters, Meters) {
    let (mut up, mut down) = (0.0, 0.0);
    let mut from = along.first().map_or(0.0, |it| it.height.get());
    for height in along.iter().map(|it| it.height.get()) {
        let rise = height - from;
        if rise.abs() < HILL_M {
            continue;
        }
        if rise > 0.0 {
            up += rise;
        } else {
            down -= rise;
        }
        from = height;
    }
    (Meters::new(up), Meters::new(down))
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

    #[test]
    fn the_whole_line_is_asked_for_at_even_distances() {
        let line = Polyline::new(vec![
            LatLng::new(0.0, 0.0).unwrap(),
            LatLng::new(0.0, 1.99).unwrap(),
        ])
        .unwrap();
        let body: Value = serde_json::from_str(&heights_request(&line)).unwrap();
        let shape = body["shape"].as_array().unwrap();
        assert_eq!(shape.len(), 200);
        assert_eq!(shape[1]["lon"], 0.01);
        assert_eq!(shape[199]["lon"], 1.99);
        assert_eq!(body["range"], true);
    }

    #[test]
    fn hills_are_counted_and_noise_is_not() {
        let answer = br#"{"range_height":[[0,100],[10,104],[20,99],[30,150],[40,147],[50,120]]}"#;
        let read = heights(answer).unwrap();
        assert_eq!(read.along.len(), 6);
        assert!((read.up.get() - 50.0).abs() < 1e-9, "{:?}", read.up);
        assert!((read.down.get() - 30.0).abs() < 1e-9, "{:?}", read.down);
    }

    #[test]
    fn a_height_that_is_not_known_is_left_out() {
        let answer = br#"{"range_height":[[0,10],[10,null],[20,99999],[15,12],[30,12]]}"#;
        assert_eq!(heights(answer).unwrap().along.len(), 3);
    }

    #[test]
    fn an_answer_with_no_heights_is_an_error() {
        assert!(matches!(heights(b"nonsense"), Err(RouteError::Json(_))));
        assert!(matches!(heights(b"{}"), Err(RouteError::NoLine)));
        let one = br#"{"range_height":[[0,10]]}"#;
        assert!(matches!(heights(one), Err(RouteError::NoLine)));
    }
}
