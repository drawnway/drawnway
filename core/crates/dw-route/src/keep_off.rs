//! Asking the route service to stay off what the driver refuses, and a line corrected where
//! it runs into it or where a car cannot follow it.

use dw_geo::{Bearing, LatLng, Meters, Polygon, Polyline};
use serde_json::{Value, json};

use crate::avoid_street::END_CLEAR_M;
use crate::check::{FIX_MARGIN_M, fix_anchors, fix_span};
use crate::refused::{Refused, RefusedPlace, RefusedStreet};
use crate::request::{MAX_EXCLUDED, RouteOptions, way_back_request};
use crate::{ProblemKind, RouteError, RouteProblem};

/// The perimeter of all areas of one request together. The service takes 10,000 m, and
/// measures on a slightly larger globe.
const MAX_PERIMETER_M: f64 = 9_950.0;
/// The corners of all areas of one request together, each ring closed. The default of the
/// service: <https://github.com/valhalla/valhalla/blob/master/scripts/valhalla_build_config>.
const MAX_RING_POINTS: usize = 100;
/// Two excluded points this close are one.
const SAME_POINT_M: f64 = 1.0;
/// The distance between the points a part of a street is left out by: about a city block.
const STREET_STEP_M: f64 = 80.0;
/// A corrected stretch starts right beside what it goes around, so only what is on its very
/// ends is let through.
const FIX_CLEAR_M: f64 = 10.0;

/// The most stretches of one line that are replaced. More means the file is the wrong one,
/// and each is a request to a service shared by everyone.
pub const MAX_CORRECTIONS: usize = 10;
/// How much earlier a way around a refused place leaves the line, and how much later it comes
/// back, than one around a road that is wrong. The service closes a road that enters an area
/// over its whole length, also where a route ends on it: closer to the area there is no way.
const REFUSED_MARGIN_M: f64 = 170.0;
/// Stretches this close are replaced as one: each way around starts a little before its own.
const JOINED_WITHIN_M: f64 = 2.0 * FIX_MARGIN_M + 20.0;
/// How far to each side of its end the line is looked at for the way it runs there.
const HEADING_HALF_M: f64 = 15.0;
/// A way around this near the line goes back over it.
const RETRACED_M: f64 = 15.0;

/// The body of a route request with what the driver refuses left out of the route: the areas
/// nearest the way, as far as the service takes them, and the spots and streets as points,
/// after those the request already leaves out. Works on the body of any route request of this
/// crate, and gives back one with nothing to leave out as it is.
///
/// Not everything may fit, and the service closes no more than the road nearest a point, so
/// the answer is to be checked with [`check_route`](crate::check_route).
#[must_use]
pub fn off_refused(body: &str, refused: &Refused) -> String {
    off_refused_beyond(body, refused, END_CLEAR_M)
}

fn off_refused_beyond(body: &str, refused: &Refused, clear_m: f64) -> String {
    let changed = || {
        let mut request: Value = serde_json::from_str(body).ok()?;
        let way = positions(request.get("locations")?);
        let mut points = request
            .get("exclude_locations")
            .and_then(Value::as_array)
            .cloned()
            .unwrap_or_default();
        let before = points.len();
        let known = positions(&Value::Array(points.clone()));
        let more = points_of(refused, &way, &known, clear_m);
        points.extend(
            more.into_iter()
                .take(MAX_EXCLUDED.saturating_sub(before))
                .map(excluded),
        );
        let areas = areas_near(refused, &way);
        if points.len() == before && areas.is_empty() {
            return None;
        }
        let asked = request.as_object_mut()?;
        if !points.is_empty() {
            asked.insert("exclude_locations".to_owned(), Value::Array(points));
        }
        if !areas.is_empty() {
            let rings: Vec<Value> = areas.into_iter().map(ring).collect();
            asked.insert("exclude_polygons".to_owned(), Value::Array(rings));
        }
        Some(request.to_string())
    };
    changed().unwrap_or_else(|| body.to_owned())
}

/// The places of a list of locations of a request.
fn positions(list: &Value) -> Vec<LatLng> {
    let place = |at: &Value| LatLng::new(at.get("lat")?.as_f64()?, at.get("lon")?.as_f64()?).ok();
    list.as_array()
        .into_iter()
        .flatten()
        .filter_map(place)
        .collect()
}

/// A place in millionths of a degree, about 10 cm.
fn rounded(degrees: f64) -> f64 {
    (degrees * 1e6).round() / 1e6
}

/// A point to leave out, and the direction of the road that is refused there if only one is.
type Away = (LatLng, Option<Bearing>);

fn excluded((point, heading): Away) -> Value {
    let mut place = json!({"lat": rounded(point.lat()), "lon": rounded(point.lng())});
    if let (Some(heading), Some(place)) = (heading, place.as_object_mut()) {
        place.insert("heading".to_owned(), json!(heading.degrees().round()));
    }
    place
}

/// An area as the service takes it: a ring of longitude and latitude, closed.
fn ring(area: &Polygon) -> Value {
    let corners = area.corners();
    let closed = corners.iter().chain(corners.first());
    closed
        .map(|corner| json!([rounded(corner.lng()), rounded(corner.lat())]))
        .collect()
}

/// How far a point is from the straight way through the places of a request.
fn away_from_way(straight: Option<&Polyline>, way: &[LatLng], point: LatLng) -> f64 {
    let place = way.first().copied().unwrap_or(point);
    straight.map_or_else(
        || place.distance_to(point).get(),
        |line| line.project(point).lateral.get().abs(),
    )
}

/// The refused areas to send, the nearest to the way first, until the service takes no more.
///
/// One that holds a place of the route is left out: with every road there closed the answer
/// would be that there is no way at all. One over the 180th meridian is not taken by the
/// service. The check of the answer finds both.
fn areas_near<'a>(refused: &'a Refused, way: &[LatLng]) -> Vec<&'a Polygon> {
    let straight = Polyline::new(way.to_vec()).ok();
    let mut near: Vec<(f64, &Polygon)> = refused
        .enabled()
        .filter_map(|entry| match &entry.place {
            RefusedPlace::Area(area) => Some(area),
            _ => None,
        })
        .filter(|area| !area.crosses_antimeridian())
        .filter(|area| way.iter().all(|&place| !area.contains(place)))
        .map(|area| {
            let crossed = straight
                .as_ref()
                .is_some_and(|line| !area.stretches(line).is_empty());
            let corners = area.corners().iter();
            let away = corners
                .map(|&corner| away_from_way(straight.as_ref(), way, corner))
                .fold(f64::INFINITY, f64::min);
            (if crossed { 0.0 } else { away }, area)
        })
        .collect();
    near.sort_by(|a, b| a.0.total_cmp(&b.0));
    let (mut perimeter, mut corners) = (0.0, 0);
    near.into_iter()
        .map(|(_, area)| area)
        .filter(|area| {
            let all = perimeter + area.perimeter().get();
            let ring = corners + area.corners().len() + 1;
            let fits = all <= MAX_PERIMETER_M && ring <= MAX_RING_POINTS;
            if fits {
                (perimeter, corners) = (all, ring);
            }
            fits
        })
        .collect()
}

/// The refused spots and then the points of the refused streets, each kind the nearest to the
/// way first, without those `known` already and those at a place of the route, which could
/// then not be reached.
fn points_of(refused: &Refused, way: &[LatLng], known: &[LatLng], clear_m: f64) -> Vec<Away> {
    let straight = Polyline::new(way.to_vec()).ok();
    let mut points: Vec<(bool, f64, Away)> = Vec::new();
    for entry in refused.enabled() {
        let (is_street, found) = match &entry.place {
            RefusedPlace::Spot(point) => (false, vec![(*point, None)]),
            RefusedPlace::Street(street) => (true, street_points_of(street)),
            RefusedPlace::Area(_) => continue,
        };
        let clear = found.into_iter().filter(|(point, _)| {
            way.iter()
                .all(|place| place.distance_to(*point).get() > clear_m)
                && known
                    .iter()
                    .all(|other| other.distance_to(*point).get() > SAME_POINT_M)
        });
        points.extend(clear.map(|away| {
            let far = away_from_way(straight.as_ref(), way, away.0);
            (is_street, far, away)
        }));
    }
    points.sort_by(|a, b| a.0.cmp(&b.0).then(a.1.total_cmp(&b.1)));
    points.into_iter().map(|(_, _, away)| away).collect()
}

fn street_points_of(street: &RefusedStreet) -> Vec<Away> {
    let Some(stretch) = &street.stretch else {
        return street.points.iter().map(|&point| (point, None)).collect();
    };
    let length = stretch.length().get();
    // From half a step in: the point on the corner at the end would close the road across.
    let along = (0..MAX_EXCLUDED).scan(STREET_STEP_M.min(length) / 2.0, |next, _| {
        let at = *next;
        *next += STREET_STEP_M;
        (at < length).then_some(Meters::new(at))
    });
    let half = Meters::new(HEADING_HALF_M);
    let mut points: Vec<Away> = along
        .map(|at| {
            let heading = street.one_way.then(|| stretch.bearing_around(at, half));
            (stretch.point_at(at), heading)
        })
        .collect();
    if !street.one_way {
        // Those known of the other carriageway.
        points.extend(street.points.iter().map(|&point| (point, None)));
    }
    points
}

/// A stretch of a line to replace, and what to ask the route service for it.
#[derive(Debug, Clone, PartialEq)]
pub struct Correction {
    pub from: Meters,
    pub to: Meters,
    pub request: String,
}

/// What to ask to correct a line, in route order.
#[derive(Debug, Clone, PartialEq)]
pub struct Corrections {
    pub asked: Vec<Correction>,
    /// There are more stretches than [`MAX_CORRECTIONS`], and only the first are asked about.
    pub too_many: bool,
}

/// The way the service gave for a [`Correction`]. `None` when there is no way around.
#[derive(Debug, Clone, PartialEq)]
pub struct CorrectionAnswer {
    pub from: Meters,
    pub to: Meters,
    pub way: Option<Vec<LatLng>>,
}

/// A line with its bad stretches replaced.
#[derive(Debug, Clone, PartialEq)]
pub struct CorrectedLine {
    pub line: Polyline,
    /// How many stretches were replaced. With none the line is the one drawn.
    pub replaced: usize,
    /// The problems with no way around them, on the line as it was drawn: it is kept there.
    pub no_way_around: Vec<RouteProblem>,
}

/// The stretch a problem is replaced by, before the margins of its anchors.
fn span_of(problem: &RouteProblem, length: f64) -> (f64, f64) {
    let margin = match problem.kind {
        ProblemKind::NoRoad | ProblemKind::WrongWay | ProblemKind::NotForCars => 0.0,
        ProblemKind::RefusedStreet | ProblemKind::RefusedSpot | ProblemKind::RefusedArea => {
            REFUSED_MARGIN_M
        }
    };
    (
        (problem.from.get() - margin).max(0.0),
        (problem.to.get() + margin).min(length),
    )
}

/// What to ask the route service to correct the `problems` of a line: one request for each
/// stretch, with everything refused left out. Problems close together are one stretch.
#[must_use]
pub fn corrections(
    line: &Polyline,
    problems: &[RouteProblem],
    options: RouteOptions,
    refused: &Refused,
) -> Corrections {
    let length = line.length().get();
    let mut spans: Vec<(f64, f64)> = problems
        .iter()
        .map(|problem| span_of(problem, length))
        .collect();
    spans.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut joined: Vec<(f64, f64)> = Vec::new();
    for (from, to) in spans {
        match joined.last_mut() {
            Some(last) if from <= last.1 + JOINED_WITHIN_M => last.1 = last.1.max(to),
            _ => joined.push((from, to)),
        }
    }
    let too_many = joined.len() > MAX_CORRECTIONS;
    let half = Meters::new(HEADING_HALF_M);
    let asked = joined
        .into_iter()
        .take(MAX_CORRECTIONS)
        .map(|(from, to)| {
            let (from, to) = (Meters::new(from), Meters::new(to));
            let (start, end) = fix_anchors(line, from, to);
            let (_, end_at) = fix_span(line, from, to);
            // It may leave the line any way, and joins it the way it runs.
            let joins = line.bearing_around(Meters::new(end_at), half);
            let body = way_back_request((start, None), (end, joins), options, &[], &[]);
            Correction {
                from,
                to,
                request: off_refused_beyond(&body, refused, FIX_CLEAR_M),
            }
        })
        .collect();
    Corrections { asked, too_many }
}

/// The line with each stretch the service gave a way around replaced, and the rest as drawn.
/// A way that itself runs into a refused spot or area is not one, and the line is kept there.
///
/// # Errors
/// [`RouteError::Geometry`] when what is left is not a line.
pub fn corrected_line(
    line: &Polyline,
    problems: &[RouteProblem],
    mut answers: Vec<CorrectionAnswer>,
    refused: &Refused,
) -> Result<CorrectedLine, RouteError> {
    answers.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let length = line.length().get();
    let mut points: Vec<LatLng> = Vec::new();
    let mut solved: Vec<(f64, f64)> = Vec::new();
    // How far along the line what is written reaches.
    let mut done = 0.0;
    for answer in &answers {
        let Some(way) = answer.way.as_ref().and_then(|way| {
            let way = Polyline::new(way.clone()).ok()?;
            refused.on_line(&way).is_empty().then_some(way)
        }) else {
            continue;
        };
        let (start, end) = fix_span(line, answer.from, answer.to);
        if start < done {
            continue;
        }
        let (start, end, way) = without_retraced(line, (start, end), done, way.points());
        if start > done {
            let kept = line.slice(Meters::new(done), Meters::new(start))?;
            points.extend_from_slice(kept.points());
        }
        points.extend_from_slice(way);
        done = end;
        solved.push((answer.from.get(), answer.to.get()));
    }
    if done < length {
        points.extend_from_slice(line.slice(Meters::new(done), line.length())?.points());
    }
    let no_way_around = problems
        .iter()
        .filter(|problem| {
            let (from, to) = span_of(problem, length);
            !solved
                .iter()
                .any(|&(start, end)| start <= from && to <= end)
        })
        .cloned()
        .collect();
    Ok(CorrectedLine {
        line: if solved.is_empty() {
            line.clone()
        } else {
            Polyline::new(points)?
        },
        replaced: solved.len(),
        no_way_around,
    })
}

/// The ends of a replaced stretch, and the way between them, without what the way drives of
/// the line itself: back to the last corner before it could turn off, or past the end and back
/// again. Otherwise the driver would be sent there and back. The start stays after `floor`.
fn without_retraced<'a>(
    line: &Polyline,
    (mut start, mut end): (f64, f64),
    floor: f64,
    way: &'a [LatLng],
) -> (f64, f64, &'a [LatLng]) {
    let near = |point: LatLng, from: f64, to: f64| {
        // Only the part it could be going over: a line can pass the same place twice.
        let part = line.slice(Meters::new(from), Meters::new(to)).ok()?;
        let hit = part.project(point);
        (hit.lateral.get().abs() <= RETRACED_M).then(|| from + hit.along.get())
    };
    let mut first = 0;
    for (index, &point) in way.iter().enumerate().skip(1) {
        match near(point, floor, start) {
            Some(at) if at < start - 1.0 => {
                start = at;
                first = index;
            }
            _ => break,
        }
    }
    let mut last = way.len();
    let length = line.length().get();
    for (index, &point) in way.iter().enumerate().rev().skip(1) {
        if index <= first {
            break;
        }
        match near(point, end, length) {
            Some(at) if at > end + 1.0 => {
                end = at;
                last = index + 1;
            }
            _ => break,
        }
    }
    (start, end, way.get(first..last).unwrap_or(way))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{RefusedEntry, road_leg_request};

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn east(degrees: f64) -> Polyline {
        Polyline::new(vec![p(0.0, 0.0), p(0.0, degrees)]).unwrap()
    }

    fn list(places: Vec<RefusedPlace>) -> Refused {
        let entry = |place| RefusedEntry {
            id: 0,
            name: Some("Name".to_owned()),
            enabled: true,
            place,
        };
        Refused::new(places.into_iter().map(entry).collect()).unwrap()
    }

    /// A square with its corner at the place and sides of about 111 m for each thousandth.
    fn square(south: f64, west: f64, side: f64) -> RefusedPlace {
        let (north, east) = (south + side, west + side);
        let corners = vec![
            p(south, west),
            p(south, east),
            p(north, east),
            p(north, west),
        ];
        RefusedPlace::Area(Polygon::new(corners).unwrap())
    }

    fn leg(refused: &Refused) -> Value {
        let options = RouteOptions::default();
        let body = road_leg_request(p(0.0, 0.0), p(0.0, 0.1), options, &[p(0.001, 0.05)], &[]);
        serde_json::from_str(&off_refused(&body, refused)).unwrap()
    }

    #[test]
    fn areas_and_points_go_together_in_one_request() {
        let body = leg(&list(vec![
            RefusedPlace::Spot(p(0.002, 0.04)),
            RefusedPlace::Spot(p(0.001, 0.05)),
            square(-0.001, 0.02, 0.002),
        ]));

        let points = body["exclude_locations"].as_array().unwrap();
        // The second spot is left out by the request already.
        assert_eq!(points.len(), 2);
        assert_eq!(points[1], json!({"lat": 0.002, "lon": 0.04}));
        assert_eq!(
            body["exclude_polygons"],
            json!([[
                [0.02, -0.001],
                [0.022, -0.001],
                [0.022, 0.001],
                [0.02, 0.001],
                [0.02, -0.001]
            ]])
        );
        assert_eq!(body["costing"], "auto");
    }

    #[test]
    fn with_nothing_refused_the_request_is_the_same() {
        let options = RouteOptions::default();
        let body = road_leg_request(p(0.0, 0.0), p(0.0, 0.1), options, &[], &[]);
        assert_eq!(off_refused(&body, &Refused::default()), body);
        assert_eq!(off_refused("not json", &Refused::default()), "not json");
    }

    #[test]
    fn the_nearest_areas_go_until_the_service_takes_no_more() {
        // Each of 4,450 m of perimeter: two fit and three do not.
        let far = square(0.05, 0.04, 0.01);
        let near = square(0.01, 0.04, 0.01);
        let crossed = square(-0.005, 0.02, 0.01);
        let body = leg(&list(vec![far, near, crossed]));

        let rings = body["exclude_polygons"].as_array().unwrap();
        assert_eq!(rings.len(), 2);
        assert_eq!(rings[0][0], json!([0.02, -0.005]));
        assert_eq!(rings[1][0], json!([0.04, 0.01]));
    }

    #[test]
    fn an_area_around_the_destination_does_not_close_every_way() {
        let body = leg(&list(vec![square(-0.001, 0.099, 0.002)]));
        assert_eq!(body.get("exclude_polygons"), None);
    }

    #[test]
    fn a_request_never_leaves_out_more_points_than_the_service_takes() {
        let spots = (0..50).map(|step| RefusedPlace::Spot(p(0.01, 0.01 + f64::from(step) * 0.001)));
        let street = RefusedPlace::Street(RefusedStreet {
            points: vec![p(0.0, 0.03)],
            stretch: None,
            one_way: false,
        });
        let body = leg(&list(spots.chain([street]).collect()));
        assert_eq!(
            body["exclude_locations"].as_array().unwrap().len(),
            MAX_EXCLUDED
        );
    }

    #[test]
    fn a_part_of_a_street_is_left_out_along_its_line_and_in_its_direction() {
        let street = |one_way| {
            let stretch = Polyline::new(vec![p(0.01, 0.04), p(0.01, 0.042)]).unwrap();
            list(vec![RefusedPlace::Street(RefusedStreet {
                points: vec![p(0.0102, 0.041)],
                stretch: Some(stretch),
                one_way,
            })])
        };
        let one = leg(&street(true));
        let one = one["exclude_locations"].as_array().unwrap();
        // 222 m in steps of 80 m, after the point of the request.
        assert_eq!(one.len(), 4);
        assert!(one[1..].iter().all(|point| point["heading"] == 90.0));
        let both = leg(&street(false));
        let both = both["exclude_locations"].as_array().unwrap();
        assert_eq!(both.len(), 5);
        assert!(both.iter().all(|point| point.get("heading").is_none()));
    }

    fn problem(kind: ProblemKind, from: f64, to: f64) -> RouteProblem {
        RouteProblem {
            kind,
            from: Meters::new(from),
            to: Meters::new(to),
            at: p(0.0, 0.0),
            road: None,
            refused: None,
        }
    }

    #[test]
    fn stretches_close_together_are_asked_once_and_only_the_first_ten() {
        let line = east(0.1);
        let ask = |problems: &[RouteProblem]| {
            corrections(
                &line,
                problems,
                RouteOptions::default(),
                &list(vec![square(-0.001, 0.02, 0.002)]),
            )
        };
        let two = ask(&[
            problem(ProblemKind::RefusedArea, 2_224.0, 2_446.0),
            problem(ProblemKind::NoRoad, 2_600.0, 2_700.0),
            problem(ProblemKind::WrongWay, 5_000.0, 5_100.0),
        ]);
        assert!(!two.too_many);
        let [first, second] = two.asked.as_slice() else {
            panic!("{two:?}");
        };
        assert_eq!((first.from.get(), first.to.get()), (2_054.0, 2_700.0));
        assert_eq!((second.from.get(), second.to.get()), (5_000.0, 5_100.0));
        assert!(first.request.contains("exclude_polygons"));
        assert!(first.request.contains(r#""heading":90"#));

        let many: Vec<RouteProblem> = (0..12)
            .map(|step| {
                let from = f64::from(step) * 500.0;
                problem(ProblemKind::NoRoad, from, from + 100.0)
            })
            .collect();
        let many = ask(&many);
        assert!(many.too_many);
        assert_eq!(many.asked.len(), MAX_CORRECTIONS);
    }

    #[test]
    fn only_the_stretches_with_a_way_around_are_replaced() {
        let line = east(0.1);
        let refused = list(vec![square(-0.001, 0.02, 0.002)]);
        let problems = [
            problem(ProblemKind::RefusedArea, 2_224.0, 2_446.0),
            problem(ProblemKind::NoRoad, 5_000.0, 5_100.0),
            problem(ProblemKind::WrongWay, 8_000.0, 8_100.0),
        ];
        let answer = |from: f64, to: f64, way: Option<Vec<LatLng>>| CorrectionAnswer {
            from: Meters::new(from),
            to: Meters::new(to),
            way,
        };
        let around = vec![
            p(0.0, 0.0182),
            p(0.002, 0.0182),
            p(0.002, 0.024),
            p(0.0, 0.0238),
        ];
        let through = vec![p(0.0, 0.0182), p(0.0, 0.0238)];
        let detour = vec![p(0.0, 0.0447), p(0.001, 0.0453), p(0.0, 0.0461)];

        let fixed = corrected_line(
            &line,
            &problems,
            vec![
                answer(8_000.0, 8_100.0, None),
                answer(5_000.0, 5_100.0, Some(detour.clone())),
                answer(2_054.0, 2_616.0, Some(around)),
            ],
            &refused,
        )
        .unwrap();

        assert_eq!(fixed.replaced, 2);
        assert_eq!(refused.on_line(&fixed.line), []);
        assert!(fixed.line.points().contains(&detour[1]));
        assert_eq!(fixed.line.points().last(), line.points().last());
        let left: Vec<ProblemKind> = fixed.no_way_around.iter().map(|p| p.kind).collect();
        assert_eq!(left, [ProblemKind::WrongWay]);

        let answers = vec![answer(2_054.0, 2_616.0, Some(through))];
        let same = corrected_line(&line, &problems, answers, &refused).unwrap();
        // Point by point the line that was drawn.
        assert_eq!((same.replaced, same.line), (0, line));
        assert_eq!(same.no_way_around, problems);
    }

    #[test]
    fn a_way_around_does_not_go_there_and_back_over_the_line() {
        let line = east(0.1);
        // It turns round to the corner at 0.010, goes around, and joins from 0.020 back to 0.018.
        let way = vec![
            p(0.0, 0.012),
            p(0.0, 0.010),
            p(0.002, 0.010),
            p(0.002, 0.020),
            p(0.0, 0.020),
            p(0.0, 0.018),
        ];
        let from = line.project(p(0.0, 0.012)).along.get();
        let to = line.project(p(0.0, 0.018)).along.get();

        let (start, end, kept) = without_retraced(&line, (from, to), 0.0, &way);

        assert!((start - 1_112.0).abs() < 1.0 && (end - 2_224.0).abs() < 1.0);
        assert_eq!(kept, &way[1..5]);
    }
}
