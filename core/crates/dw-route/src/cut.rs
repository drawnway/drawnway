//! Cuts a saved line in two and joins two of them. The line is the driver's: the points that come
//! out are the points that went in, with one point more where a cut falls between two of them.

use std::iter;

use dw_geo::{LatLng, Meters, Polyline};

use crate::line_notes::{Mark, openable, waypoint_marks};
use crate::{DrawnFile, DrawnLine, NamedPoint, RouteError};

/// A part shorter than this is no route: a cut this close to an end is refused.
pub const MIN_CUT_PART_M: f64 = 20.0;
/// Ends farther apart than this are joined only once the driver has been told how far.
pub const JOIN_WARN_M: f64 = 50.0;
/// Ends farther apart than this are not joined: the straight piece between them is no road.
pub const JOIN_MAX_M: f64 = 200.0;
/// Ends of two routes closer than this are the same place to go from and to.
const SAME_END_M: f64 = 200.0;
/// A named point this far past a cut still belongs to the part that ends there.
const AT_CUT_M: f64 = 1.0;
/// Two passes by a place this alike in distance are both beside it.
const SAME_PASS_M: f64 = 5.0;
/// Each place is measured against the whole line. No route a person made has more of them.
const MAX_CUT_PLACES: usize = 2_000;

/// What joining two routes came to.
#[derive(Debug, Clone, PartialEq)]
pub struct JoinedFile {
    /// From the end of the first line to the start of the second.
    pub gap: Meters,
    /// The route file of both, or `None` when the ends are too far apart.
    pub gpx: Option<String>,
}

/// The two parts of `line` cut at `at` from its start, or `None` when that is at or too near an
/// end. Both hold the cut point.
#[must_use]
pub fn cut_line(line: &Polyline, at: Meters) -> Option<(Polyline, Polyline)> {
    let at_m = at.get();
    let length = line.length().get();
    if !(MIN_CUT_PART_M..=length - MIN_CUT_PART_M).contains(&at_m) {
        return None;
    }
    let cut = line.point_at(at);
    let mut before = Vec::new();
    let mut after = vec![cut];
    let mut along = 0.0;
    let mut previous: Option<LatLng> = None;
    for &point in line.points() {
        along += previous.map_or(0.0, |last| last.distance_to(point).get());
        previous = Some(point);
        if along < at_m {
            before.push(point);
        } else {
            after.push(point);
        }
    }
    before.push(cut);
    Some((Polyline::new(before).ok()?, Polyline::new(after).ok()?))
}

/// How far along `line` the point of it nearest to `place` is.
#[must_use]
pub fn distance_of_place(line: &Polyline, place: LatLng) -> Meters {
    line.project(place).along
}

/// From the end of `first` to the start of `second`.
#[must_use]
pub fn join_gap(first: &Polyline, second: &Polyline) -> Meters {
    match (first.points().last(), second.points().first()) {
        (Some(&end), Some(&start)) => end.distance_to(start),
        // A line always has points.
        _ => Meters::new(0.0),
    }
}

/// All the points of `first`, then all of `second`.
///
/// # Errors
/// [`RouteError::Geometry`] when together they have more points than a line may.
pub fn joined_line(first: &Polyline, second: &Polyline) -> Result<Polyline, RouteError> {
    let points = first.points().iter().chain(second.points()).copied();
    Polyline::new(points.collect()).map_err(RouteError::Geometry)
}

/// Whether two route files start at the same place and end at the same place.
///
/// # Errors
/// Those of [`DrawnFile::from_bytes`].
pub fn same_ends(first: &[u8], second: &[u8]) -> Result<bool, RouteError> {
    let (first, second) = (Saved::read(first)?, Saved::read(second)?);
    let ends = |line: &Polyline| {
        line.points()
            .first()
            .zip(line.points().last())
            .map(|(a, b)| (*a, *b))
    };
    Ok(match (ends(&first.line.line), ends(&second.line.line)) {
        (Some((from, to)), Some((other_from, other_to))) => {
            from.distance_to(other_from).get() <= SAME_END_M
                && to.distance_to(other_to).get() <= SAME_END_M
        }
        _ => false,
    })
}

/// How far along the route of `bytes` the point nearest to `place` is.
///
/// # Errors
/// Those of [`DrawnFile::from_bytes`].
pub fn distance_in_file(bytes: &[u8], place: LatLng) -> Result<Meters, RouteError> {
    Ok(distance_of_place(&Saved::read(bytes)?.line.line, place))
}

/// Which of the two parts of a cut line pass by `place`. Both do where the way goes there twice,
/// as at the end of a loop. A place beside the cut itself belongs to the first.
fn parts_beside(before: &Polyline, after: &Polyline, place: LatLng) -> (bool, bool) {
    let (first, second) = (before.project(place), after.project(place));
    let (to_first, to_second) = (first.lateral.get(), second.lateral.get());
    let in_second = to_second <= to_first + SAME_PASS_M && second.along.get() > AT_CUT_M;
    let at_its_end = first.along.get() >= before.length().get() - AT_CUT_M;
    let in_first = to_first <= to_second + SAME_PASS_M && !(at_its_end && in_second);
    (in_first, in_second)
}

/// The route files of the two parts of the route of `bytes`, cut at `at`. Each stop, note and
/// named place goes with the part it is beside. `None` when the cut is at or too near an end.
///
/// # Errors
/// Those of [`DrawnFile::from_bytes`], and [`RouteError::TooLarge`] for a part that could not be
/// opened again.
pub fn cut_file(bytes: &[u8], at: Meters) -> Result<Option<(String, String)>, RouteError> {
    let saved = Saved::read(bytes)?;
    let Some((before, after)) = cut_line(&saved.line.line, at) else {
        return Ok(None);
    };
    if saved.places.len() > MAX_CUT_PLACES {
        return Err(RouteError::TooComplex {
            limit: MAX_CUT_PLACES,
        });
    }
    let (mut first, mut second) = (Vec::new(), Vec::new());
    for place in saved.places {
        let (in_first, in_second) = parts_beside(&before, &after, place.0.position);
        if in_first {
            first.push(place.clone());
        }
        if in_second {
            second.push(place);
        }
    }
    let name = saved.line.name;
    Ok(Some((
        written(name.clone(), before, first)?,
        written(name, after, second)?,
    )))
}

/// The route of `first` followed by that of `second`, with what each has beside it.
///
/// # Errors
/// Those of [`cut_file`].
pub fn join_files(first: &[u8], second: &[u8]) -> Result<JoinedFile, RouteError> {
    let (first, second) = (Saved::read(first)?, Saved::read(second)?);
    let gap = join_gap(&first.line.line, &second.line.line);
    if gap.get() > JOIN_MAX_M {
        return Ok(JoinedFile { gap, gpx: None });
    }
    let line = joined_line(&first.line.line, &second.line.line)?;
    let places = first.places.into_iter().chain(second.places).collect();
    let gpx = written(first.line.name, line, places)?;
    Ok(JoinedFile {
        gap,
        gpx: Some(gpx),
    })
}

/// The line a saved route follows and its waypoints, each with what it is.
struct Saved {
    line: DrawnLine,
    places: Vec<(NamedPoint, Mark)>,
}

impl Saved {
    fn read(bytes: &[u8]) -> Result<Self, RouteError> {
        let file = DrawnFile::from_bytes(bytes)?;
        let line = file.lines.into_iter().next().ok_or(RouteError::NoLine)?;
        let marks = waypoint_marks(bytes)
            .into_iter()
            .chain(iter::repeat(Mark::Place));
        Ok(Self {
            line,
            places: file.waypoints.into_iter().zip(marks).collect(),
        })
    }
}

/// A route file of one line. It is not marked as calculated: a part of a route, or two joined,
/// is a line like any the driver brought, never to be calculated again.
fn written(
    name: Option<String>,
    line: Polyline,
    places: Vec<(NamedPoint, Mark)>,
) -> Result<String, RouteError> {
    let (waypoints, marks): (Vec<_>, Vec<_>) = places.into_iter().unzip();
    let file = DrawnFile {
        lines: vec![DrawnLine { name, line }],
        waypoints,
    };
    openable(file.to_gpx_marked(&marks))
}

#[cfg(test)]
mod tests {
    use super::*;

    const LAT: f64 = -23.5614;
    const LNG: f64 = -46.6559;

    /// A point `east` steps of about 102 m east of the museum, `north` steps of 111 m north.
    fn at(east: f64, north: f64) -> LatLng {
        LatLng::new(LAT + north * 0.001, LNG + east * 0.001).expect("on Earth")
    }

    fn line(points: &[LatLng]) -> Polyline {
        Polyline::new(points.to_vec()).expect("a line")
    }

    fn gpx(line: &Polyline, places: &[(&str, LatLng)]) -> Vec<u8> {
        let places = places
            .iter()
            .map(|&(name, position)| {
                let place = NamedPoint {
                    name: Some(name.to_owned()),
                    position,
                };
                (place, Mark::Place)
            })
            .collect();
        written(None, line.clone(), places)
            .expect("small")
            .into_bytes()
    }

    #[test]
    fn a_cut_between_points_adds_one_point_that_both_parts_hold() {
        let whole = line(&[at(0.0, 0.0), at(1.0, 0.0), at(2.0, 0.0)]);
        let cut_at = Meters::new(150.0);

        let (before, after) = cut_line(&whole, cut_at).expect("in the middle");

        let cut = whole.point_at(cut_at);
        assert_eq!(before.points(), [at(0.0, 0.0), at(1.0, 0.0), cut]);
        assert_eq!(after.points(), [cut, at(2.0, 0.0)]);
        assert!((before.length().get() - 150.0).abs() < 0.5);
        let both = before.length().get() + after.length().get();
        assert!((both - whole.length().get()).abs() < 0.5);
    }

    #[test]
    fn a_cut_at_or_near_an_end_is_refused() {
        let whole = line(&[at(0.0, 0.0), at(1.0, 0.0)]);
        let length = whole.length().get();

        for at_m in [
            0.0,
            5.0,
            length - 5.0,
            length,
            length + 100.0,
            -1.0,
            f64::NAN,
        ] {
            assert_eq!(cut_line(&whole, Meters::new(at_m)), None, "{at_m}");
        }
    }

    #[test]
    fn a_tiny_line_is_never_cut() {
        let tiny = line(&[at(0.0, 0.0), at(0.000_01, 0.0)]);

        assert_eq!(cut_line(&tiny, Meters::new(0.5)), None);
    }

    #[test]
    fn a_place_is_taken_to_the_nearest_point_of_the_line() {
        let whole = line(&[at(0.0, 0.0), at(2.0, 0.0)]);

        let along = distance_of_place(&whole, at(1.0, 0.3));

        assert!((along.get() - whole.length().get() / 2.0).abs() < 1.0);
    }

    #[test]
    fn a_named_place_goes_with_its_part() {
        let whole = line(&[at(0.0, 0.0), at(4.0, 0.0)]);
        let file = gpx(&whole, &[("near", at(1.0, 0.0)), ("far", at(3.0, 0.0))]);

        let (first, second) = cut_file(&file, Meters::new(200.0))
            .expect("readable")
            .expect("in the middle");

        assert!(first.contains("near") && !first.contains("far"));
        assert!(second.contains("far") && !second.contains("near"));
    }

    #[test]
    fn a_stop_the_way_passes_twice_stays_in_both_parts() {
        // Out and back by the same street, with the last stop where it all began.
        let whole = line(&[at(0.0, 0.0), at(4.0, 0.0), at(4.0, 1.0), at(0.0, 0.0)]);
        let file = gpx(&whole, &[("home", at(0.0, 0.0)), ("out", at(2.0, 0.0))]);

        let (first, second) = cut_file(&file, Meters::new(408.0))
            .expect("readable")
            .expect("in the middle");

        assert!(first.contains("home") && first.contains("out"));
        assert!(second.contains("home") && !second.contains("out"));
    }

    #[test]
    fn a_file_with_more_places_than_a_person_makes_is_not_cut() {
        let whole = line(&[at(0.0, 0.0), at(4.0, 0.0)]);
        let many = vec![("p", at(1.0, 0.0)); MAX_CUT_PLACES + 1];

        assert!(matches!(
            cut_file(&gpx(&whole, &many), Meters::new(200.0)),
            Err(RouteError::TooComplex { .. })
        ));
    }

    #[test]
    fn joining_keeps_every_point_in_order_and_tells_the_gap() {
        let first = line(&[at(0.0, 0.0), at(1.0, 0.0)]);
        let second = line(&[at(2.0, 0.0), at(3.0, 0.0)]);

        let joined = joined_line(&first, &second).expect("few points");

        assert_eq!(
            joined.points(),
            [at(0.0, 0.0), at(1.0, 0.0), at(2.0, 0.0), at(3.0, 0.0)]
        );
        assert!((join_gap(&first, &second).get() - 102.0).abs() < 2.0);
    }

    #[test]
    fn a_shared_end_is_written_once() {
        let first = line(&[at(0.0, 0.0), at(1.0, 0.0)]);
        let second = line(&[at(1.0, 0.0), at(1.0, 1.0)]);

        let joined = joined_line(&first, &second).expect("few points");

        assert_eq!(joined.points().len(), 3);
    }

    #[test]
    fn ends_too_far_apart_are_not_joined() {
        let first = gpx(&line(&[at(0.0, 0.0), at(1.0, 0.0)]), &[]);
        let near = gpx(&line(&[at(2.5, 0.0), at(3.0, 0.0)]), &[]);
        let far = gpx(&line(&[at(4.0, 0.0), at(5.0, 0.0)]), &[]);

        let close = join_files(&first, &near).expect("readable");
        let apart = join_files(&first, &far).expect("readable");

        assert!(close.gpx.is_some() && close.gap.get() < JOIN_MAX_M);
        assert!(apart.gpx.is_none() && apart.gap.get() > JOIN_MAX_M);
    }

    #[test]
    fn two_ways_between_the_same_places_have_the_same_ends() {
        let direct = gpx(&line(&[at(0.0, 0.0), at(5.0, 0.0)]), &[]);
        let around = gpx(&line(&[at(0.0, 0.0), at(2.0, 3.0), at(5.0, 0.0)]), &[]);
        let elsewhere = gpx(&line(&[at(0.0, 0.0), at(5.0, 5.0)]), &[]);

        assert!(same_ends(&direct, &around).expect("readable"));
        assert!(!same_ends(&direct, &elsewhere).expect("readable"));
    }
}
