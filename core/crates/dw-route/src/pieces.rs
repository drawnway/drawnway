//! A line too long to be matched to the roads in one request is asked about in pieces that
//! overlap, and their answers are made one, as if the service had taken the whole line.

use serde_json::{Map, Value, json};

use crate::RouteError;
use crate::xml::{MAX_BYTES, check_size};

/// The points sent in one request: 180 km of line. The service takes 200 km and 16 000 points,
/// and measures the length in a way of its own.
const PIECE: usize = 9_000;
/// The points two requests share, 2 km. A match is unsure at its ends, where it knows nothing
/// of the road before or after.
const SHARED: usize = 100;

/// The pieces of the points of a line, in order. Each but the last has [`PIECE`] points, and
/// begins with the last [`SHARED`] of the one before it.
pub(crate) fn pieces<T>(points: &[T]) -> impl Iterator<Item = &[T]> {
    let step = PIECE - SHARED;
    let more = points.len().saturating_sub(PIECE).div_ceil(step);
    (0..=more).filter_map(move |piece| {
        let from = piece * step;
        points.get(from..points.len().min(from + PIECE))
    })
}

/// Makes the answers to all the requests about one line the answer about the line. They are in
/// the order of the requests.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] for what is not an
/// answer about a piece, and [`RouteError::TooLarge`] when they are too large together.
pub fn joined_answers(answers: Vec<Vec<u8>>) -> Result<Vec<u8>, RouteError> {
    let size = answers.iter().map(Vec::len).sum();
    if size > MAX_BYTES {
        return Err(RouteError::TooLarge {
            size,
            limit: MAX_BYTES,
        });
    }
    let mut answers = answers.into_iter();
    let first = answers.next().ok_or(RouteError::UnknownFormat)?;
    if answers.len() == 0 {
        return Ok(first);
    }
    let mut whole = Answer::read(&first)?;
    for next in answers {
        whole.join(Answer::read(&next)?)?;
    }
    let whole = json!({
        "edges": whole.edges,
        "matched_points": whole.points,
        "admins": whole.admins,
    });
    let whole = whole.to_string().into_bytes();
    check_size(&whole)?;
    Ok(whole)
}

/// The parts of an answer that are read, see [`crate::read_road_limits`].
struct Answer {
    edges: Vec<Value>,
    points: Vec<Value>,
    admins: Vec<Value>,
}

impl Answer {
    fn read(bytes: &[u8]) -> Result<Self, RouteError> {
        let mut answer: Map<String, Value> =
            serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
        let mut list = |key: &str| match answer.remove(key) {
            Some(Value::Array(list)) => Some(list),
            _ => None,
        };
        Ok(Self {
            edges: list("edges").ok_or(RouteError::UnknownFormat)?,
            points: list("matched_points").ok_or(RouteError::UnknownFormat)?,
            admins: list("admins").unwrap_or_default(),
        })
    }

    /// The road a point lies on. None off the roads.
    fn road_of(&self, point: usize) -> Option<usize> {
        let index = self.points.get(point)?.get("edge_index")?.as_u64()?;
        usize::try_from(index)
            .ok()
            .filter(|&index| index < self.edges.len())
    }

    /// Whether the line passes to another road between a point and the one before it.
    fn turns_at(&self, point: usize) -> bool {
        let before = point.checked_sub(1).and_then(|before| self.road_of(before));
        before.is_some() && self.road_of(point).is_some() && before != self.road_of(point)
    }

    /// Adds the answer about the next piece. The two are put together at a junction both saw at
    /// the same point, the one nearest the middle of what they share.
    fn join(&mut self, mut next: Self) -> Result<(), RouteError> {
        let start = self
            .points
            .len()
            .checked_sub(SHARED)
            .filter(|_| next.points.len() > SHARED)
            .ok_or(RouteError::UnknownFormat)?;
        let middle = SHARED / 2;
        let nearest = |fits: &dyn Fn(usize) -> bool| {
            (1..SHARED)
                .filter(|&at| fits(at))
                .min_by_key(|at| at.abs_diff(middle))
        };
        let at = nearest(&|at| self.turns_at(start + at) && next.turns_at(at))
            .or_else(|| {
                nearest(&|at| self.road_of(start + at).is_some() && next.road_of(at).is_some())
            })
            .unwrap_or(middle);
        // The road at the seam is taken from the next answer, for the points before it too.
        let ours = self.road_of(start + at).unwrap_or_else(|| {
            (0..start + at)
                .rev()
                .find_map(|point| self.road_of(point))
                .map_or(0, |last| last + 1)
        });
        let theirs = (at..next.points.len())
            .find_map(|point| next.road_of(point))
            .unwrap_or(next.edges.len());
        self.points.truncate(start + at);
        self.edges.truncate(ours);
        let countries = self.admins.len();
        for mut road in next.edges.drain(theirs..) {
            if let Some(country) = road.pointer_mut("/end_node/admin_index") {
                move_index(country, 0, countries);
            }
            self.edges.push(road);
        }
        for mut point in next.points.drain(at..) {
            if let Some(road) = point.get_mut("edge_index") {
                move_index(road, theirs, ours);
            }
            self.points.push(point);
        }
        self.admins.append(&mut next.admins);
        Ok(())
    }
}

/// Moves an index that counted from `from` to count from `to`. One that is none stays none.
fn move_index(index: &mut Value, from: usize, to: usize) {
    let moved = index
        .as_u64()
        .and_then(|index| usize::try_from(index).ok())
        .and_then(|index| index.checked_sub(from)?.checked_add(to));
    *index = moved.map_or(Value::Null, Value::from);
}

#[cfg(test)]
mod tests {
    use dw_geo::{LatLng, Polyline};

    use super::*;
    use crate::{read_road_limits, road_limits_requests};

    /// The country and the limit of a road of the test, by its number.
    fn road(number: usize) -> Value {
        json!({
            "names": [format!("Road {number}")],
            "speed_limit": 40 + number % 2 * 40,
            "length": 0.6,
            "end_node": {"admin_index": 0},
        })
    }

    /// What the service answers about points `from..to` of a line on roads of 30 points each.
    fn answer(from: usize, to: usize) -> Value {
        let first = from / 30;
        let points: Vec<Value> = (from..to)
            .map(|point| json!({"type": "matched", "edge_index": point / 30 - first}))
            .collect();
        json!({
            "edges": (first..=(to - 1) / 30).map(road).collect::<Vec<_>>(),
            "matched_points": points,
            "admins": [{"country_code": "PT"}],
        })
    }

    fn joined(answers: &[Value]) -> Value {
        let answers = answers.iter().map(|a| a.to_string().into_bytes());
        serde_json::from_slice(&joined_answers(answers.collect()).unwrap()).unwrap()
    }

    #[test]
    fn a_line_of_300_km_is_asked_about_and_read_from_end_to_end() {
        let p = |lng| LatLng::new(0.0, lng).unwrap();
        let line = Polyline::new(vec![p(0.0), p(2.7)]).unwrap();
        assert!(line.length().get() > 300_000.0);

        let sizes: Vec<usize> = road_limits_requests(&line)
            .iter()
            .map(|body| {
                let body: Value = serde_json::from_str(body).unwrap();
                body["shape"].as_array().unwrap().len()
            })
            .collect();
        assert_eq!(sizes.len(), 2);
        assert_eq!(sizes[0], PIECE);

        let from = PIECE - SHARED;
        let answers = [answer(0, PIECE), answer(from, from + sizes[1])];
        let whole = joined(&answers).to_string();
        let limits = read_road_limits(whole.as_bytes(), &line).unwrap();
        let last = limits.stretches().last().unwrap();
        assert!((last.to.get() - line.length().get()).abs() < 1.0);
        // 600 m of each limit in turn, at the seam as well.
        for pair in limits.stretches().windows(2) {
            assert_ne!(pair[0].kph, pair[1].kph);
            assert!((pair[1].from.get() - pair[0].from.get() - 600.0).abs() < 21.0);
        }
    }

    #[test]
    fn the_seam_is_a_junction_both_saw_and_no_road_is_told_twice() {
        let from = PIECE - SHARED;
        let whole = joined(&[answer(0, PIECE), answer(from, from + 500)]);
        let mut expected = answer(0, from + 500);
        let twice = json!([{"country_code": "PT"}, {"country_code": "PT"}]);
        expected["admins"] = twice;
        for road in whole["edges"].as_array().unwrap() {
            assert!(road["end_node"]["admin_index"].as_u64().unwrap() < 2);
        }
        let names = |answer: &Value| -> Vec<Value> {
            let roads = answer["edges"].as_array().unwrap();
            roads.iter().map(|road| road["names"].clone()).collect()
        };
        assert_eq!(names(&whole), names(&expected));
        assert_eq!(whole["matched_points"], expected["matched_points"]);
        assert_eq!(whole["admins"], expected["admins"]);
    }

    #[test]
    fn a_road_longer_than_what_is_shared_is_one_road() {
        let points = |count: usize| vec![json!({"type": "matched", "edge_index": 0}); count];
        let one = |count| json!({"edges": [road(1)], "matched_points": points(count)});
        let whole = joined(&[one(PIECE), one(500)]);
        assert_eq!(whole["edges"].as_array().unwrap().len(), 1);
        assert_eq!(whole["matched_points"], json!(points(PIECE + 500 - SHARED)));
    }

    #[test]
    fn a_seam_off_the_roads_keeps_what_was_seen_on_either_side() {
        let lost = |mut answer: Value, from: usize, to: usize| {
            for point in from..to {
                answer["matched_points"][point] = json!({"type": "unmatched"});
            }
            answer
        };
        let from = PIECE - SHARED;
        let whole = joined(&[
            lost(answer(0, PIECE), from, PIECE),
            lost(answer(from, from + 500), 0, SHARED),
        ]);
        let point = |at: usize| whole["matched_points"][at]["edge_index"].as_u64();
        let name = |at: usize| {
            let road = usize::try_from(point(at).unwrap()).unwrap();
            whole["edges"][road]["names"][0].clone()
        };
        assert_eq!(
            whole["matched_points"].as_array().unwrap().len(),
            from + 500
        );
        assert_eq!(point(from + 10), None);
        assert_eq!(name(from - 1), json!(format!("Road {}", (from - 1) / 30)));
        assert_eq!(
            name(from + 200),
            json!(format!("Road {}", (from + 200) / 30))
        );
    }

    #[test]
    fn answers_that_are_not_pieces_of_a_line_are_refused() {
        let text = |answer: Value| answer.to_string().into_bytes();
        let short = || text(answer(0, SHARED));
        for bad in [
            vec![],
            vec![short(), short()],
            vec![text(answer(0, PIECE)), b"{}".to_vec()],
            vec![text(answer(0, PIECE)), b"[".to_vec()],
        ] {
            assert!(joined_answers(bad).is_err());
        }
    }

    #[test]
    fn every_point_is_in_a_piece() {
        for count in [2, PIECE, PIECE + 1, 2 * PIECE - SHARED, 40_001] {
            let points: Vec<usize> = (0..count).collect();
            let mut seen = 0;
            for piece in pieces(&points) {
                assert!(piece.len() > SHARED || count <= PIECE);
                assert!(piece[0] <= seen);
                seen = piece[piece.len() - 1] + 1;
            }
            assert_eq!(seen, count);
        }
    }
}
