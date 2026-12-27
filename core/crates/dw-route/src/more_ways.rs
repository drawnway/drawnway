//! More ways to the same place than one answer of the route service holds.
//!
//! The service offers few alternatives, and those much alike. It is asked again with the roads
//! already offered made dearer, so that it looks beside them, and once with fast roads left for
//! last. Of what comes back, only the ways that are different and not much slower are offered.

use dw_geo::{Meters, Polyline, Seconds, SegmentIndex, encode};
use serde_json::{Map, Value, json};

/// The most routes offered to choose among.
pub const MAX_OFFERED: usize = 7;
/// How much dearer a road already offered is made. Enough to try the next avenue, not so much
/// that small streets are taken to stay off it.
const DEARER: f64 = 1.4;
/// More points than this make a request too large to send.
const MAX_POINTS: usize = 30_000;
/// The digits after the point the service reads a line with.
const PRECISION: u8 = 6;
/// A way may take this much longer than the quickest one.
const SLOWER: f64 = 1.3;
/// A short drive may always take this much longer.
const ALWAYS_S: f64 = 120.0;
/// With more of it on the roads of another way, a way is the same one to a driver.
const SAME_SHARE: f64 = 0.7;
/// This near another line it runs on the same road.
const SAME_ROAD_M: f64 = 25.0;
const SAMPLE_M: f64 = 50.0;
const MAX_SAMPLES: u32 = 400;

/// The `body` of a route request with fast roads left for last. `None` when they are already,
/// or when the vehicle has no say in it.
#[must_use]
pub fn off_fast_roads(body: &str) -> Option<String> {
    const KEY: &str = "use_highways";
    let mut request: Map<String, Value> = serde_json::from_str(body).ok()?;
    let costing = request.get("costing")?.as_str()?.to_owned();
    if costing == "motor_scooter" {
        return None;
    }
    let options = request
        .entry("costing_options")
        .or_insert_with(|| json!({}))
        .as_object_mut()?
        .entry(costing)
        .or_insert_with(|| json!({}))
        .as_object_mut()?;
    if options.get(KEY).and_then(Value::as_f64) == Some(0.0) {
        return None;
    }
    options.insert(KEY.to_owned(), json!(0.0));
    Some(Value::Object(request).to_string())
}

/// The `body` of a route request that would rather take other roads than those of the `lines`.
/// `None` when there are none, or too much of them to ask with.
#[must_use]
pub fn beside_ways(body: &str, lines: &[Polyline]) -> Option<String> {
    let points: usize = lines.iter().map(|line| line.points().len()).sum();
    if lines.is_empty() || points > MAX_POINTS {
        return None;
    }
    let mut request: Map<String, Value> = serde_json::from_str(body).ok()?;
    let factors = lines
        .iter()
        .map(|line| {
            let shape = encode(line.points(), PRECISION).ok()?;
            Some(json!({"shape": shape, "factor": DEARER}))
        })
        .collect::<Option<Vec<Value>>>()?;
    request.insert("linear_cost_factors".to_owned(), Value::Array(factors));
    Some(Value::Object(request).to_string())
}

/// The places in the list of the ways worth offering, in the order given, [`MAX_OFFERED`] at
/// most. The first `kept` are offered as they are. Any other must be no more than a little
/// slower than the quickest, and run mostly on other roads than each one before it.
#[must_use]
pub fn distinct_ways(ways: &[(Polyline, Seconds)], kept: usize) -> Vec<usize> {
    let quickest = ways
        .iter()
        .map(|(_, time)| time.get())
        .filter(|time| *time > 0.0)
        .fold(f64::INFINITY, f64::min);
    let longest = (quickest * SLOWER).max(quickest + ALWAYS_S);
    let mut offered: Vec<usize> = Vec::new();
    let mut taken: Vec<(&Polyline, SegmentIndex)> = Vec::new();
    for (at, (line, time)) in ways.iter().enumerate() {
        if offered.len() == MAX_OFFERED {
            break;
        }
        let is_new = || {
            taken
                .iter()
                .all(|(other, index)| share_along(line, other, index) <= SAME_SHARE)
        };
        if at < kept || (time.get() <= longest && is_new()) {
            offered.push(at);
            taken.push((line, SegmentIndex::build(line)));
        }
    }
    offered
}

/// How much of `line` runs on the roads of `other`, from 0 to 1.
fn share_along(line: &Polyline, other: &Polyline, index: &SegmentIndex) -> f64 {
    let length = line.length().get();
    let step = SAMPLE_M.max(length / f64::from(MAX_SAMPLES));
    let radius = Meters::new(SAME_ROAD_M);
    let mut nearby = dw_geo::Nearby::default();
    let (mut all, mut along) = (0_u32, 0_u32);
    for sample in (0..=MAX_SAMPLES).map(|sample| f64::from(sample) * step) {
        if sample > length {
            break;
        }
        let point = line.point_at(Meters::new(sample));
        all += 1;
        along += u32::from(index.nearest(other, point, radius, &mut nearby).is_some());
    }
    f64::from(along) / f64::from(all.max(1))
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

    const BODY: &str = r#"{"locations":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":0.1}],"costing":"auto","costing_options":{"auto":{"use_tolls":0.0}},"exclude_locations":[{"lat":0.0,"lon":0.03}]}"#;

    /// Across to the same place, leaving the straight line for `off` degrees from `from` on.
    fn way(from: f64, off: f64) -> Polyline {
        let points = [(0.0, 0.0), (0.0, from), (off, from), (off, 0.1), (0.0, 0.1)];
        let points = points.map(|(lat, lng)| LatLng::new(lat, lng).unwrap());
        Polyline::new(points.to_vec()).unwrap()
    }

    fn minutes(minutes: f64) -> Seconds {
        Seconds::new(minutes * 60.0)
    }

    #[test]
    fn fast_roads_are_left_for_last_beside_what_was_asked() {
        let asked: Value = serde_json::from_str(&off_fast_roads(BODY).unwrap()).unwrap();
        assert_eq!(asked["costing_options"]["auto"]["use_highways"], 0.0);
        assert_eq!(asked["costing_options"]["auto"]["use_tolls"], 0.0);
        assert_eq!(asked["exclude_locations"][0]["lon"], 0.03);
        assert_eq!(off_fast_roads(&asked.to_string()), None);
        assert_eq!(off_fast_roads(r#"{"costing":"motor_scooter"}"#), None);
        assert_eq!(off_fast_roads("{"), None);
    }

    #[test]
    fn the_roads_offered_are_made_dearer_and_what_is_avoided_stays_so() {
        let lines = [way(0.02, 0.01), way(0.05, 0.02)];
        let asked: Value = serde_json::from_str(&beside_ways(BODY, &lines).unwrap()).unwrap();
        let factors = asked["linear_cost_factors"].as_array().unwrap();
        assert_eq!(factors.len(), 2);
        assert_eq!(factors[0]["factor"], DEARER);
        let shape = dw_geo::decode(factors[0]["shape"].as_str().unwrap(), PRECISION).unwrap();
        assert_eq!(shape.len(), lines[0].points().len());
        assert_eq!(asked["exclude_locations"][0]["lon"], 0.03);
        assert_eq!(beside_ways(BODY, &[]), None);
        assert_eq!(beside_ways("[]", &lines), None);
    }

    #[test]
    fn a_way_on_the_same_roads_is_not_offered_twice() {
        let ways = [
            (way(0.01, 0.01), minutes(20.0)),
            // Leaves the first one for the last tenth only.
            (way(0.01, 0.010_1), minutes(20.0)),
            (way(0.01, 0.02), minutes(22.0)),
        ];
        assert_eq!(distinct_ways(&ways, 1), [0, 2]);
        // What the service itself offered stays, however alike.
        assert_eq!(distinct_ways(&ways, 2), [0, 1, 2]);
    }

    #[test]
    fn a_much_slower_way_is_not_offered() {
        let ways = |slow| {
            [
                (way(0.01, 0.01), minutes(20.0)),
                (way(0.01, 0.02), minutes(slow)),
            ]
        };
        assert_eq!(distinct_ways(&ways(26.0), 1), [0, 1]);
        assert_eq!(distinct_ways(&ways(27.0), 1), [0]);
    }

    #[test]
    fn no_more_ways_are_offered_than_can_be_compared() {
        let ways: Vec<(Polyline, Seconds)> = (1..=9_u32)
            .map(|at| (way(0.01, 0.005 * f64::from(at)), minutes(20.0)))
            .collect();
        assert_eq!(distinct_ways(&ways, 1).len(), MAX_OFFERED);
        assert_eq!(distinct_ways(&[], 0), [0_usize; 0]);
    }
}
