//! Asking the route service to stay off what the driver refuses, and a line corrected where
//! it runs into it or where a car cannot follow it.

use dw_geo::{Bearing, LatLng, Meters, Polygon, Polyline};
use serde_json::{Value, json};

use crate::avoid_street::END_CLEAR_M;
use crate::check::{FIX_MARGIN_M, OFF_M, fix_anchors, fix_span};
use crate::provider::lines_of_answer;
use crate::refused::{Refused, RefusedEntry, RefusedPlace, RefusedStreet};
use crate::request::{MAX_EXCLUDED, RouteOptions, way_back_request};
use crate::{ProblemKind, RouteError, RouteProblem};

/// The perimeter of all areas of one request together. The service takes 10,000 m, and
/// measures on a slightly larger globe.
pub(crate) const MAX_PERIMETER_M: f64 = 9_950.0;
/// The corners of all areas of one request together, each ring closed. The default of the
/// service: <https://github.com/valhalla/valhalla/blob/master/scripts/valhalla_build_config>.
pub(crate) const MAX_RING_POINTS: usize = 100;
/// Two excluded points this close are one.
const SAME_POINT_M: f64 = 1.0;
/// The distance between the points a part of a street is left out by: about a city block.
const STREET_STEP_M: f64 = 80.0;
/// The most points one part of a street is looked at by. A longer part has them further apart.
const MAX_STREET_STEPS: u32 = 5_000;
/// What is refused this far from the way gives its room to what is nearer. A way that is long
/// itself may go around further out: half its length.
const FAR_M: f64 = 2_000.0;
/// A corrected stretch starts right beside what it goes around, so only what is on its very
/// ends is let through.
const FIX_CLEAR_M: f64 = 10.0;
/// How near an end of a way a refused street is left in the road network, for a driver who
/// starts or ends on it and so has no way with all of it closed.
const PARTIAL_CLEAR_M: f64 = 400.0;

/// The most stretches of one line that are replaced. More means the file is the wrong one,
/// and each is a request to a service shared by everyone. A line driven the other way round
/// can have many one-way streets against it, and a trip waits for each to be gone around.
pub const MAX_CORRECTIONS: usize = 30;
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
/// How far what a way drives of the line may differ in length from the line itself.
const RETRACED_SLACK_M: f64 = 30.0;

/// The body of a route request with what the driver refuses left out of the route: the areas
/// nearest the way, as far as the service takes them, and the spots and streets as points,
/// after those the request already leaves out. Works on the body of any route request of this
/// crate, and gives back one with nothing to leave out as it is.
///
/// Not everything may fit, and the service closes no more than the road nearest a point, so
/// the answer is to be checked with [`check_route`](crate::check_route).
#[must_use]
pub fn off_refused(body: &str, refused: &Refused) -> String {
    off_refused_beyond(body, refused, END_CLEAR_M, END_CLEAR_M)
}

/// Spots within `clear_m` of a place of the route, and points of streets within
/// `street_clear_m` of one, stay in the road network.
fn off_refused_beyond(body: &str, refused: &Refused, clear_m: f64, street_clear_m: f64) -> String {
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
        let more = points_of(refused, &way, &known, (clear_m, street_clear_m));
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

/// The body of a route request again, with the roads its `answer` took past the refused spots left
/// out too. The service closes only the road nearest a spot, and that can be one carriageway of
/// an avenue while the route takes the other.
///
/// None when the first route of the answer goes past no spot, when nothing would be left out that
/// is not already, and for a request or an answer that cannot be read. A spot at a place of the
/// route stays open, as in [`off_refused`].
#[must_use]
pub fn off_passed(body: &str, answer: &[u8], refused: &Refused) -> Option<String> {
    let mut request: Value = serde_json::from_str(body).ok()?;
    let way = positions(request.get("locations")?);
    let mut points = request
        .get("exclude_locations")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut known = positions(&Value::Array(points.clone()));
    let mut more = Vec::new();
    for line in lines_of_answer(answer).ok()? {
        for (spot, point) in refused.passed_on(&line) {
            let apart = |places: &[LatLng], from: LatLng, by_m: f64| {
                places
                    .iter()
                    .all(|place| place.distance_to(from).get() > by_m)
            };
            if apart(&way, spot, END_CLEAR_M)
                && apart(&way, point, END_CLEAR_M)
                && apart(&known, point, SAME_POINT_M)
            {
                known.push(point);
                more.push(excluded((point, None)));
            }
        }
        // With a first route that is clear, the others are not worth another question.
        if more.is_empty() {
            return None;
        }
    }
    // First, those known to matter: of the last ones not all may fit.
    more.append(&mut points);
    more.truncate(MAX_EXCLUDED);
    request
        .as_object_mut()?
        .insert("exclude_locations".to_owned(), Value::Array(more));
    Some(request.to_string())
}

/// The body of a route request kept out of whole `zones` as well, however large. Only for an
/// engine of our own: the public service takes [`MAX_PERIMETER_M`] and no more.
///
/// None when a place of the request is inside a zone, which leaves no way around it, and for a
/// body or a zone that cannot be asked about.
#[must_use]
pub fn off_zones(body: &str, zones: &[Polygon]) -> Option<String> {
    let mut request: Value = serde_json::from_str(body).ok()?;
    let way = positions(request.get("locations")?);
    let blocked = |zone: &Polygon| {
        zone.crosses_antimeridian() || way.iter().any(|&place| zone.contains(place))
    };
    if zones.iter().any(blocked) {
        return None;
    }
    let mut rings = request
        .get("exclude_polygons")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    rings.extend(zones.iter().map(ring));
    request
        .as_object_mut()?
        .insert("exclude_polygons".to_owned(), Value::Array(rings));
    Some(request.to_string())
}

/// The places of a list of locations of a request.
pub(crate) fn positions(list: &Value) -> Vec<LatLng> {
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
pub(crate) type Away = (LatLng, Option<Bearing>);

pub(crate) fn excluded((point, heading): Away) -> Value {
    let mut place = json!({"lat": rounded(point.lat()), "lon": rounded(point.lng())});
    if let (Some(heading), Some(place)) = (heading, place.as_object_mut()) {
        place.insert("heading".to_owned(), json!(heading.degrees().round()));
    }
    place
}

/// An area as the service takes it: a ring of longitude and latitude, closed.
pub(crate) fn ring(area: &Polygon) -> Value {
    let corners = area.corners();
    let closed = corners.iter().chain(corners.first());
    closed
        .map(|corner| json!([rounded(corner.lng()), rounded(corner.lat())]))
        .collect()
}

/// Whether the service can be asked to go around an area at all. One too large for it, or over
/// the 180th meridian, is still found on a route, and no way around it can be had.
#[must_use]
pub fn can_go_around(area: &Polygon) -> bool {
    !area.crosses_antimeridian()
        && area.perimeter().get() <= MAX_PERIMETER_M
        && area.corners().len() < MAX_RING_POINTS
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
/// would be that there is no way at all. So is one the service does not take. The check of the
/// answer finds both.
fn areas_near<'a>(refused: &'a Refused, way: &[LatLng]) -> Vec<&'a Polygon> {
    let straight = Polyline::new(way.to_vec()).ok();
    let mut near: Vec<(f64, &Polygon)> = refused
        .enabled()
        .filter_map(|entry| match &entry.place {
            RefusedPlace::Area(area) => Some(area),
            _ => None,
        })
        .filter(|area| can_go_around(area))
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
/// way first, and after them what is far from it, without those `known` already and those at a place of the route, which could
/// then not be reached. How near such a place is, is given for spots and for streets.
fn points_of(
    refused: &Refused,
    way: &[LatLng],
    known: &[LatLng],
    (spot_clear_m, street_clear_m): (f64, f64),
) -> Vec<Away> {
    let straight = Polyline::new(way.to_vec()).ok();
    let far_m = straight
        .as_ref()
        .map_or(0.0, |line| line.length().get() / 2.0)
        .max(FAR_M);
    let mut points: Vec<((bool, bool), f64, Away)> = Vec::new();
    for entry in refused.enabled() {
        let (is_street, found) = match &entry.place {
            RefusedPlace::Spot(point) => (false, vec![(*point, None)]),
            RefusedPlace::Street(street) => (true, street_points_of(street)),
            RefusedPlace::Area(_) => continue,
        };
        let clear_m = if is_street {
            street_clear_m
        } else {
            spot_clear_m
        };
        let clear = found.into_iter().filter(|(point, _)| {
            way.iter()
                .all(|place| place.distance_to(*point).get() > clear_m)
                && known
                    .iter()
                    .all(|other| other.distance_to(*point).get() > SAME_POINT_M)
        });
        points.extend(clear.map(|away| {
            let beside = away_from_way(straight.as_ref(), way, away.0);
            ((beside > far_m, is_street), beside, away)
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
    let step = STREET_STEP_M.max(length / f64::from(MAX_STREET_STEPS));
    // From half a step in: the point on the corner at the end would close the road across.
    let first = step.min(length) / 2.0;
    let along = (0..MAX_STREET_STEPS)
        .map(|index| first + step * f64::from(index))
        .take_while(|&at| at < length)
        .map(Meters::new);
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
    /// The request with the refused streets left open near both ends, for when `request` is
    /// answered with no way: a driver who starts on such a street leaves it at the first
    /// chance. None when it would be the same.
    pub partial_request: Option<String>,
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
    /// The problems beyond [`MAX_CORRECTIONS`], which were never asked about.
    pub not_asked: Vec<RouteProblem>,
}

/// The stretch a problem is replaced by, before the margins of its anchors.
fn span_of(problem: &RouteProblem, length: f64) -> (f64, f64) {
    let margin = match problem.kind {
        ProblemKind::NoRoad
        | ProblemKind::WrongWay
        | ProblemKind::NotForCars
        | ProblemKind::BannedTurn
        | ProblemKind::ClosedNow
        | ProblemKind::LowBridge
        | ProblemKind::NarrowRoad
        | ProblemKind::WeakRoad => 0.0,
        ProblemKind::RefusedStreet | ProblemKind::RefusedSpot | ProblemKind::RefusedArea => {
            REFUSED_MARGIN_M
        }
    };
    (
        (problem.from.get() - margin).max(0.0),
        (problem.to.get() + margin).min(length),
    )
}

/// The stretches to replace, in route order, with those close together as one.
fn joined_spans(problems: &[RouteProblem], length: f64) -> Vec<(f64, f64)> {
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
    joined
}

/// `refused` with the streets that are closed now, which the service may not know of.
fn with_closed(line: &Polyline, problems: &[RouteProblem], refused: &Refused) -> Refused {
    let mut entries = refused.entries().to_vec();
    let closed = problems
        .iter()
        .filter(|problem| problem.kind == ProblemKind::ClosedNow)
        .filter_map(|problem| line.slice(problem.from, problem.to).ok())
        .map(|stretch| RefusedEntry {
            id: 0,
            name: None,
            enabled: true,
            place: RefusedPlace::Street(RefusedStreet {
                points: stretch.points().first().copied().into_iter().collect(),
                stretch: Some(stretch),
                one_way: false,
            }),
            hours: None,
        });
    entries.extend(closed);
    // A list that is full already keeps what the driver put there.
    Refused::new(entries).unwrap_or_else(|_| refused.clone())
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
    let refused = &with_closed(line, problems, refused);
    let joined = joined_spans(problems, line.length().get());
    let too_many = joined.len() > MAX_CORRECTIONS;
    let half = Meters::new(HEADING_HALF_M);
    // Where the line itself goes past a spot: the road nearest the spot can be another one.
    let passed: Vec<(f64, LatLng)> = problems
        .iter()
        .filter(|problem| problem.kind == ProblemKind::RefusedSpot)
        .map(|problem| {
            let middle = f64::midpoint(problem.from.get(), problem.to.get());
            (middle, line.point_at(Meters::new(middle)))
        })
        .collect();
    let asked = joined
        .into_iter()
        .take(MAX_CORRECTIONS)
        .map(|(from, to)| {
            let (from, to) = (Meters::new(from), Meters::new(to));
            let (start, end) = fix_anchors(line, from, to);
            let (_, end_at) = fix_span(line, from, to);
            // It may leave the line any way, and joins it the way it runs.
            let joins = line.bearing_around(Meters::new(end_at), half);
            let passed: Vec<LatLng> = passed
                .iter()
                .filter(|&&(at, _)| at >= from.get() && at <= to.get())
                .map(|&(_, point)| point)
                .filter(|point| {
                    [start, end]
                        .iter()
                        .all(|place| place.distance_to(*point).get() > FIX_CLEAR_M)
                })
                .collect();
            let body = way_back_request((start, None), (end, joins), options, &passed, &[]);
            let request = off_refused_beyond(&body, refused, FIX_CLEAR_M, FIX_CLEAR_M);
            let partial = off_refused_beyond(&body, refused, FIX_CLEAR_M, PARTIAL_CLEAR_M);
            Correction {
                from,
                to,
                partial_request: (partial != request).then_some(partial),
                request,
            }
        })
        .collect();
    Corrections { asked, too_many }
}

/// The line with each stretch the service gave a way around replaced, and the rest as drawn.
/// A way that itself runs into a refused spot or area, or that does not reach the line, is not
/// one, and the line is kept there.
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
    for (index, answer) in answers.iter().enumerate() {
        let (start, end) = fix_span(line, answer.from, answer.to);
        let Some(way) = answer.way.as_ref().and_then(|way| {
            let way = Polyline::new(way.clone()).ok()?;
            let usable = reaches(line, (start, end), &way) && refused.on_line(&way).is_empty();
            usable.then_some(way)
        }) else {
            continue;
        };
        // The next stretch has a way of its own, which is not to be driven past.
        let ceiling = answers
            .get(index + 1..)
            .unwrap_or_default()
            .iter()
            .find(|next| next.way.is_some())
            .map_or(length, |next| fix_span(line, next.from, next.to).0)
            .max(end);
        if start < done || is_as_drawn(line, (start, end), problems, &way) {
            continue;
        }
        let (start, end, way) = without_retraced(line, (start, end), (done, ceiling), way.points());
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
    let first_not_asked = joined_spans(problems, length)
        .get(MAX_CORRECTIONS)
        .map_or(f64::INFINITY, |span| span.0);
    let (not_asked, no_way_around) = problems
        .iter()
        .filter(|problem| {
            let (from, to) = span_of(problem, length);
            !solved
                .iter()
                .any(|&(start, end)| start <= from && to <= end)
        })
        .cloned()
        .partition(|problem| span_of(problem, length).0 >= first_not_asked);
    Ok(CorrectedLine {
        line: if solved.is_empty() {
            line.clone()
        } else {
            Polyline::new(points)?
        },
        replaced: solved.len(),
        no_way_around,
        not_asked,
    })
}

/// Whether a way starts and ends where the stretch it replaces does. The service answers from the
/// nearest road it may use, which can be streets away: the line would jump there.
fn reaches(line: &Polyline, (start, end): (f64, f64), way: &Polyline) -> bool {
    let near = |point: Option<&LatLng>, at: f64| {
        point.is_some_and(|point| line.point_at(Meters::new(at)).distance_to(*point).get() <= OFF_M)
    };
    near(way.points().first(), start) && near(way.points().last(), end)
}

/// Whether a way around refused streets is the stretch as it was drawn, as when they are left
/// open near both ends and there is no other road. Other problems are not judged: the right
/// side of a road is this near the wrong one.
fn is_as_drawn(
    line: &Polyline,
    (start, end): (f64, f64),
    problems: &[RouteProblem],
    way: &Polyline,
) -> bool {
    let only_streets = problems
        .iter()
        .filter(|problem| problem.from.get() < end && problem.to.get() > start)
        .all(|problem| {
            matches!(
                problem.kind,
                ProblemKind::RefusedStreet | ProblemKind::ClosedNow
            )
        });
    only_streets
        && line
            .slice(Meters::new(start), Meters::new(end))
            .is_ok_and(|drawn| runs_along(way.points(), &drawn) && runs_along(drawn.points(), way))
}

fn runs_along(points: &[LatLng], line: &Polyline) -> bool {
    points
        .iter()
        .all(|point| line.project(*point).lateral.get().abs() <= RETRACED_M)
}

/// The ends of a replaced stretch, and the way between them, without what the way drives of
/// the line itself: back to the last corner before it could turn off, or past the end and back
/// again. Otherwise the driver would be sent there and back. The start stays after `floor`, and
/// the end before `ceiling`.
///
/// The line is only looked at as far from an end as the way has gone from it: a line can pass
/// the same street twice, and another pass of it is not being driven back over.
fn without_retraced<'a>(
    line: &Polyline,
    (mut start, mut end): (f64, f64),
    (floor, ceiling): (f64, f64),
    way: &'a [LatLng],
) -> (f64, f64, &'a [LatLng]) {
    let near = |point: LatLng, from: f64, to: f64| {
        let part = line.slice(Meters::new(from), Meters::new(to)).ok()?;
        let hit = part.project(point);
        (hit.lateral.get().abs() <= RETRACED_M).then(|| from + hit.along.get())
    };
    let mut first = 0;
    for (index, pair) in way.windows(2).enumerate() {
        let &[before, point] = pair else { break };
        let expected = start - before.distance_to(point).get();
        let from = (expected - RETRACED_SLACK_M).max(floor);
        match near(point, from, start.min(expected + RETRACED_SLACK_M)) {
            Some(at) if at < start - 1.0 => {
                start = at;
                first = index + 1;
            }
            _ => break,
        }
    }
    let mut last = way.len();
    for (index, pair) in way.windows(2).enumerate().rev() {
        let &[point, after] = pair else { break };
        if index <= first {
            break;
        }
        let expected = end + point.distance_to(after).get();
        let to = (expected + RETRACED_SLACK_M).min(ceiling);
        match near(point, end.max(expected - RETRACED_SLACK_M), to) {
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
            hours: None,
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
        let body = road_leg_request(
            p(0.0, 0.0),
            p(0.0, 0.1),
            options,
            &[p(0.001, 0.05)],
            &[],
            None,
        );
        serde_json::from_str(&off_refused(&body, refused)).unwrap()
    }

    #[test]
    fn a_street_closed_now_is_left_out_of_the_way_around_it() {
        let line = Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.03)]).unwrap();
        let closed = RouteProblem {
            kind: ProblemKind::ClosedNow,
            from: Meters::new(1_000.0),
            to: Meters::new(1_400.0),
            at: p(0.0, 0.0108),
            road: Some("Avenida Paulista".to_owned()),
            refused: None,
        };
        let options = RouteOptions::default();
        let asked = corrections(
            &line,
            std::slice::from_ref(&closed),
            options,
            &Refused::default(),
        );
        let request: Value = serde_json::from_str(&asked.asked[0].request).unwrap();
        assert!(request["exclude_locations"].as_array().unwrap().len() >= 4);

        let (from, to) = fix_span(&line, asked.asked[0].from, asked.asked[0].to);
        // An answer that drives the closed street all the same is no way around it.
        let answer = CorrectionAnswer {
            from: asked.asked[0].from,
            to: asked.asked[0].to,
            way: Some(vec![
                line.point_at(Meters::new(from)),
                line.point_at(Meters::new(to)),
            ]),
        };
        let kept = corrected_line(&line, &[closed], vec![answer], &Refused::default()).unwrap();
        assert_eq!((kept.replaced, kept.no_way_around.len()), (0, 1));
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

    /// An answer with these routes, the first and its alternates.
    fn answer(routes: &[&[LatLng]]) -> Vec<u8> {
        let trip = |points: &&[LatLng]| json!({"trip": {"legs": [{"shape": dw_geo::encode(points, 6).unwrap()}]}});
        let mut all: Vec<Value> = routes.iter().map(trip).collect();
        let mut first = all.remove(0);
        first["alternates"] = Value::Array(all);
        first.to_string().into_bytes()
    }

    #[test]
    fn a_spot_on_an_avenue_closes_the_carriageway_the_route_took_too() {
        let refused = list(vec![RefusedPlace::Spot(p(0.0, 0.05))]);
        let body = leg(&refused).to_string();
        // The other carriageway, some 15 m to the north, and a street 1 km away.
        let avenue = [p(0.00014, 0.0), p(0.00014, 0.1)];
        let street = [p(0.01, 0.0), p(0.01, 0.1)];

        let asked = off_passed(&body, &answer(&[&avenue, &street]), &refused).unwrap();

        let request: Value = serde_json::from_str(&asked).unwrap();
        let points = request["exclude_locations"].as_array().unwrap();
        let before: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(
            points[1..],
            before["exclude_locations"].as_array().unwrap()[..]
        );
        assert_eq!(points[0], json!({"lat": 0.00014, "lon": 0.05}));
        // Asked with that, the same answer leaves nothing more to close.
        assert_eq!(off_passed(&asked, &answer(&[&avenue]), &refused), None);
        // A first route that is clear is enough.
        assert_eq!(
            off_passed(&body, &answer(&[&street, &avenue]), &refused),
            None
        );
        assert_eq!(off_passed(&body, b"{}", &refused), None);
    }

    #[test]
    fn a_spot_at_an_end_of_the_route_is_not_closed_on_the_way_there() {
        let refused = list(vec![RefusedPlace::Spot(p(0.0, 0.0995))]);
        let avenue = [p(0.00014, 0.0), p(0.00014, 0.1)];

        assert_eq!(
            off_passed(&leg(&refused).to_string(), &answer(&[&avenue]), &refused),
            None
        );
        // Nor where the road goes past it a little further out than the spot itself is.
        let beside = list(vec![RefusedPlace::Spot(p(0.0, 0.0992))]);
        let before = [p(0.00014, 0.0), p(0.00014, 0.09905), p(0.01, 0.09905)];
        assert_eq!(
            off_passed(&leg(&beside).to_string(), &answer(&[&before]), &beside),
            None
        );
    }

    #[test]
    fn a_road_with_many_bends_is_closed_at_one_point_each_time_it_goes_past_a_spot() {
        let refused = list(vec![RefusedPlace::Spot(p(0.0, 0.05))]);
        // A shape point every 5 m or so, past the spot and back on the other side.
        let east = |step: i32| 0.000_05 * f64::from(step);
        let there = (0..=2_000).map(|step| p(0.00014, east(step)));
        let back = (0..=2_000).rev().map(|step| p(-0.0001, east(step)));
        let avenue: Vec<LatLng> = there.chain(back).collect();

        let asked = off_passed(&leg(&refused).to_string(), &answer(&[&avenue]), &refused).unwrap();

        let request: Value = serde_json::from_str(&asked).unwrap();
        let points = positions(&request["exclude_locations"]);
        assert_eq!(points.len(), 2 + 2, "{points:?}");
        assert!(points[0].distance_to(p(0.00014, 0.05)).get() < 1.0);
        assert!(points[1].distance_to(p(-0.0001, 0.05)).get() < 1.0);
    }

    #[test]
    fn with_a_full_request_the_road_taken_is_still_closed() {
        let many = (1..=45).map(|step| RefusedPlace::Spot(p(0.02, f64::from(step) * 0.002)));
        let refused = list(many.chain([RefusedPlace::Spot(p(0.0, 0.05))]).collect());
        let mut body = leg(&refused);
        let full: Vec<Value> = (0..MAX_EXCLUDED)
            .map(|step| json!({"lat": 0.03, "lon": rounded(0.001 * f64::from(u32::try_from(step).unwrap()))}))
            .collect();
        body["exclude_locations"] = Value::Array(full);
        let avenue = [p(0.00014, 0.0), p(0.00014, 0.1)];

        let asked = off_passed(&body.to_string(), &answer(&[&avenue]), &refused).unwrap();

        let request: Value = serde_json::from_str(&asked).unwrap();
        let points = request["exclude_locations"].as_array().unwrap();
        assert_eq!(points.len(), MAX_EXCLUDED);
        assert_eq!(points[0], json!({"lat": 0.00014, "lon": 0.05}));
        // A third carriageway does not open the second again.
        let third = [p(-0.00014, 0.0), p(-0.00014, 0.1)];
        let asked = off_passed(&asked, &answer(&[&third]), &refused).unwrap();
        let request: Value = serde_json::from_str(&asked).unwrap();
        let points = request["exclude_locations"].as_array().unwrap();
        assert_eq!(points.len(), MAX_EXCLUDED);
        assert_eq!(points[0], json!({"lat": -0.00014, "lon": 0.05}));
        assert_eq!(points[1], json!({"lat": 0.00014, "lon": 0.05}));
    }

    #[test]
    fn a_line_past_a_spot_is_corrected_with_its_own_carriageway_closed() {
        let line = Polyline::new(vec![p(0.00014, 0.0), p(0.00014, 0.1)]).unwrap();
        let refused = list(vec![RefusedPlace::Spot(p(0.0, 0.05))]);
        let found = refused.on_line(&line);

        let asked = corrections(&line, &found, RouteOptions::default(), &refused).asked;

        let request: Value = serde_json::from_str(&asked[0].request).unwrap();
        let closed = positions(&request["exclude_locations"]);
        let near = |to: LatLng| closed.iter().any(|point| point.distance_to(to).get() < 1.0);
        assert!(near(p(0.0, 0.05)) && near(p(0.00014, 0.05)), "{closed:?}");
    }

    #[test]
    fn with_nothing_refused_the_request_is_the_same() {
        let options = RouteOptions::default();
        let body = road_leg_request(p(0.0, 0.0), p(0.0, 0.1), options, &[], &[], None);
        assert_eq!(off_refused(&body, &Refused::default()), body);
        assert_eq!(off_refused("not json", &Refused::default()), "not json");
    }

    #[test]
    fn a_whole_zone_is_kept_off_however_large_beside_the_areas_of_the_driver() {
        let options = RouteOptions::default();
        let body = road_leg_request(p(0.0, 0.0), p(0.0, 1.0), options, &[], &[], None);
        let refused = list(vec![square(-0.001, 0.02, 0.002)]);
        let zone = |west: f64| {
            let corners = [
                (-0.1, west),
                (-0.1, west + 0.2),
                (0.1, west + 0.2),
                (0.1, west),
            ];
            Polygon::new(corners.map(|(lat, lng)| p(lat, lng)).to_vec()).unwrap()
        };

        let asked = off_zones(&off_refused(&body, &refused), &[zone(0.4)]).unwrap();
        let asked: Value = serde_json::from_str(&asked).unwrap();

        assert!(!can_go_around(&zone(0.4)));
        assert_eq!(asked["exclude_polygons"].as_array().unwrap().len(), 2);
        // The way starts in this one: there is none around it.
        assert_eq!(off_zones(&body, &[zone(-0.1)]), None);
        assert_eq!(off_zones("not json", &[zone(0.4)]), None);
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

        let many: Vec<RouteProblem> = (0..32)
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
    fn stretches_never_asked_about_are_told_apart_from_those_with_no_way() {
        let line = east(0.2);
        let problems: Vec<RouteProblem> = (0..32)
            .map(|step| {
                let from = f64::from(step) * 500.0;
                problem(ProblemKind::NoRoad, from, from + 100.0)
            })
            .collect();

        let fixed = corrected_line(&line, &problems, Vec::new(), &Refused::default()).unwrap();

        assert_eq!(fixed.no_way_around, problems[..MAX_CORRECTIONS]);
        assert_eq!(fixed.not_asked, problems[MAX_CORRECTIONS..]);
    }

    #[test]
    fn with_no_way_the_refused_street_is_left_open_near_the_ends() {
        let stretch = Polyline::new(vec![p(0.0, 0.018), p(0.0, 0.03)]).unwrap();
        let refused = list(vec![
            RefusedPlace::Street(RefusedStreet {
                points: Vec::new(),
                stretch: Some(stretch),
                one_way: true,
            }),
            RefusedPlace::Spot(p(0.0005, 0.02)),
        ]);
        let problems = [problem(ProblemKind::RefusedStreet, 2_224.0, 3_000.0)];
        let asked = corrections(&east(0.1), &problems, RouteOptions::default(), &refused).asked;
        let [one] = asked.as_slice() else {
            panic!("{asked:?}");
        };
        let excluded = |body: &str| {
            let body: Value = serde_json::from_str(body).unwrap();
            let places = positions(&body["locations"]);
            (positions(&body["exclude_locations"]), places)
        };

        let (all, ends) = excluded(&one.request);
        let (partial, _) = excluded(one.partial_request.as_deref().unwrap());

        assert!(partial.len() < all.len());
        assert!(partial.contains(&p(0.0005, 0.02)), "the spot stays out");
        let street_near_an_end = partial
            .iter()
            .filter(|point| point.lat() == 0.0)
            .any(|point| {
                ends.iter()
                    .any(|end| end.distance_to(*point).get() <= PARTIAL_CLEAR_M)
            });
        assert!(!street_near_an_end, "{partial:?}");
    }

    #[test]
    fn a_way_over_the_refused_street_itself_is_no_way_around() {
        let line = east(0.1);
        let answer = || {
            vec![CorrectionAnswer {
                from: Meters::new(2_054.0),
                to: Meters::new(2_616.0),
                way: Some(vec![p(0.0, 0.0182), p(0.00005, 0.021), p(0.0, 0.0238)]),
            }]
        };
        let street = [problem(ProblemKind::RefusedStreet, 2_224.0, 2_446.0)];
        let same = corrected_line(&line, &street, answer(), &Refused::default()).unwrap();
        assert_eq!((same.replaced, same.line), (0, line.clone()));
        assert_eq!(same.no_way_around, street);

        // The right side of the road is as near the line that was drawn on the wrong one.
        let wrong_way = [problem(ProblemKind::WrongWay, 2_224.0, 2_446.0)];
        let fixed = corrected_line(&line, &wrong_way, answer(), &Refused::default()).unwrap();
        assert_eq!(fixed.replaced, 1);
    }

    #[test]
    fn with_no_street_to_leave_open_there_is_no_second_request() {
        let problems = [problem(ProblemKind::RefusedArea, 2_224.0, 2_446.0)];
        let refused = list(vec![square(-0.001, 0.02, 0.002)]);
        let asked = corrections(&east(0.1), &problems, RouteOptions::default(), &refused).asked;
        assert_eq!(asked[0].partial_request, None);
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

        let (start, end, kept) =
            without_retraced(&line, (from, to), (0.0, line.length().get()), &way);

        assert!((start - 1_112.0).abs() < 1.0 && (end - 2_224.0).abs() < 1.0);
        assert_eq!(kept, &way[1..5]);
    }

    /// East for 2 km and back over the same street.
    fn there_and_back() -> Polyline {
        Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.018), p(0.0, 0.0)]).unwrap()
    }

    #[test]
    fn a_way_on_the_return_leg_does_not_cut_back_to_the_outbound_one() {
        let line = there_and_back();
        let length = line.length().get();
        // Anchors at 0.009 and 0.007 of the way back.
        let (from, to) = (length * 0.75, length * (29.0 / 36.0));
        let way = [
            p(0.0, 0.009),
            p(0.0, 0.0089),
            p(0.001, 0.008),
            p(0.0, 0.007),
        ];

        let (start, end, kept) =
            without_retraced(&line, (from, to), (0.0, line.length().get()), &way);

        assert!(
            (start - from).abs() < 1.0 && (end - to).abs() < 1.0,
            "{start} {end}"
        );
        assert_eq!(kept, way);
    }

    #[test]
    fn a_way_on_the_outbound_leg_does_not_cut_on_to_the_return_one() {
        let line = there_and_back();
        let length = line.length().get();
        // Anchors at 0.007 and 0.009 of the way out.
        let (from, to) = (length * (7.0 / 36.0), length * 0.25);
        let way = [
            p(0.0, 0.007),
            p(0.001, 0.008),
            p(0.0, 0.0089),
            p(0.0, 0.009),
        ];

        let (start, end, kept) =
            without_retraced(&line, (from, to), (0.0, line.length().get()), &way);

        assert!(
            (start - from).abs() < 1.0 && (end - to).abs() < 1.0,
            "{start} {end}"
        );
        assert_eq!(kept, way);
    }

    /// Longer than the service takes points for, with the way over it near its far end.
    #[test]
    fn a_long_street_is_left_out_where_the_way_meets_it() {
        let stretch = Polyline::new(vec![p(-0.2, 0.05), p(0.01, 0.05)]).unwrap();
        let street = RefusedPlace::Street(RefusedStreet {
            points: Vec::new(),
            stretch: Some(stretch),
            one_way: true,
        });
        let body = leg(&list(vec![street]));

        let points = positions(&body["exclude_locations"]);
        assert_eq!(points.len(), MAX_EXCLUDED);
        let near = points[1..]
            .iter()
            .map(|point| point.distance_to(p(0.0, 0.05)).get());
        assert!(near.fold(f64::INFINITY, f64::min) <= STREET_STEP_M);
    }

    #[test]
    fn far_spots_leave_room_for_a_street_beside_the_way() {
        let spots = (0..50).map(|step| RefusedPlace::Spot(p(1.0, f64::from(step) * 0.001)));
        let beside = p(0.0001, 0.03);
        let street = RefusedPlace::Street(RefusedStreet {
            points: vec![beside],
            stretch: None,
            one_way: false,
        });
        let body = leg(&list(spots.chain([street]).collect()));

        let points = positions(&body["exclude_locations"]);
        assert_eq!(points.len(), MAX_EXCLUDED);
        assert!(points.contains(&beside));
    }

    #[test]
    fn a_way_that_does_not_reach_the_line_is_not_put_in_it() {
        let line = east(0.1);
        let problems = [problem(ProblemKind::NoRoad, 5_000.0, 5_100.0)];
        // It ends 100 m beside the line.
        let way = vec![p(0.0, 0.0447), p(0.001, 0.0453), p(0.0009, 0.0461)];
        let answer = CorrectionAnswer {
            from: Meters::new(5_000.0),
            to: Meters::new(5_100.0),
            way: Some(way),
        };
        let same = corrected_line(&line, &problems, vec![answer], &Refused::default()).unwrap();
        assert_eq!((same.replaced, same.line), (0, line));
        assert_eq!(same.no_way_around, problems);
    }

    #[test]
    fn a_straight_way_past_a_drawn_detour_is_not_the_line_as_drawn() {
        // North, along a refused street 500 m away, and back.
        let line = Polyline::new(vec![
            p(0.0, 0.0),
            p(0.0, 0.01),
            p(0.005, 0.01),
            p(0.005, 0.02),
            p(0.0, 0.02),
            p(0.0, 0.03),
        ])
        .unwrap();
        let at = |point| line.project(point).along;
        let (from, to) = (at(p(0.0, 0.0095)), at(p(0.0, 0.0205)));
        let street = [problem(ProblemKind::RefusedStreet, from.get(), to.get())];
        let (start, end) = fix_anchors(&line, from, to);
        let answer = CorrectionAnswer {
            from,
            to,
            way: Some(vec![start, end]),
        };
        let fixed = corrected_line(&line, &street, vec![answer], &Refused::default()).unwrap();
        assert_eq!(fixed.replaced, 1);
        assert!(fixed.line.length().get() < 3_400.0);
    }

    #[test]
    fn a_way_that_overshoots_does_not_take_the_next_stretch_with_it() {
        let line = east(0.1);
        let answer = |from: f64, to: f64, way: Vec<LatLng>| CorrectionAnswer {
            from: Meters::new(from),
            to: Meters::new(to),
            way: Some(way),
        };
        let place = |at: f64| line.point_at(Meters::new(at));
        // The first goes on along the line to 2,600 m and comes back to its end.
        let first = vec![
            place(970.0),
            p(0.002, 0.015),
            place(2_600.0),
            place(1_130.0),
        ];
        let second = vec![place(1_970.0), p(0.001, 0.018), place(2_130.0)];
        let answers = vec![
            answer(1_000.0, 1_100.0, first),
            answer(2_000.0, 2_100.0, second),
        ];
        let problems = [
            problem(ProblemKind::NoRoad, 1_000.0, 1_100.0),
            problem(ProblemKind::NoRoad, 2_000.0, 2_100.0),
        ];
        let fixed = corrected_line(&line, &problems, answers, &Refused::default()).unwrap();
        assert_eq!(fixed.replaced, 2);
    }

    #[test]
    fn an_area_too_large_for_the_service_is_known_before_it_is_kept() {
        let area = |side| match square(0.0, 0.0, side) {
            RefusedPlace::Area(area) => area,
            _ => panic!("not an area"),
        };
        assert!(can_go_around(&area(0.02)));
        assert!(!can_go_around(&area(0.03)));
    }
}
