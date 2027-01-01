//! What the driver refuses to drive: spots, streets and areas, kept as one list, and where a
//! line runs into one of them.
//!
//! Spots and areas are found with geometry alone, so they are checked with no network. A
//! street is found by the names of the roads the map service told for the line, which are kept
//! with its speed limits.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polygon, PolygonError, Polyline, Projection, SegmentIndex};
use thiserror::Error;

use crate::avoid_street::{MAX_AVOIDED_STREETS, SAME_STREET_M, same_name};
use crate::check::{DrivenRoads, MAX_CHECK_M, MAX_PROBLEMS, MERGE_GAP_M, RoadRun, SPACING_M};
use crate::xml::{check_size, clean_name};
use crate::{ProblemKind, RoadChoice, RouteCheck, RouteProblem, WeekTime};

pub const MAX_REFUSED_SPOTS: usize = 50;
pub const MAX_REFUSED_AREAS: usize = 20;
/// The most roads seen closed on one trip. They go along with the list as spots with the highest
/// numbers there are, and take no room from the spots of the driver.
const MAX_CLOSED: u32 = 8;
/// The most points a street is known by, as many as one request can leave out.
const MAX_STREET_POINTS: usize = 50;
/// The most points of the line of a part of a street.
pub(crate) const MAX_STRETCH_POINTS: usize = 2_000;

/// The first line of the kept form. It changes when the form does.
const KEPT_FORM: &str = "dwrefused1";
/// The form of a list with hours in it. One with none keeps the first form, which older
/// versions of the app read too.
const KEPT_FORM_HOURS: &str = "dwrefused2";
const MINUTES_A_DAY: u16 = 24 * 60;
const ALL_DAYS: u8 = 0b111_1111;

/// A line this near a refused spot runs along it: half a wide road, and what a drawn line is
/// off by. A spot has no direction of its own, so a road that crosses there counts too.
const SPOT_REACH_M: f64 = 20.0;
/// What is marked of the line to either side of a refused spot.
const SPOT_MARGIN_M: f64 = 20.0;
/// Less than this inside an area is a line drawn on its side.
const MIN_IN_AREA_M: f64 = 5.0;
/// Less than this on a refused street is crossing it, or a point matched to it at a corner.
const MIN_ALONG_STREET_M: f64 = 60.0;
/// The two carriageways of an avenue are this far apart at most.
const BOTH_WAYS_REACH_M: f64 = 60.0;
/// One of them is told from the other by its direction, within this of the way it runs.
const SAME_WAY_DEG: f64 = 90.0;
/// How near its end a stretch is no longer beside the line, but behind it or ahead.
const STRETCH_END_M: f64 = 1.0;

/// Why a list of refused places is not taken.
#[derive(Debug, Error, Clone, Copy, PartialEq, Eq)]
pub enum RefusedError {
    #[error("the list can hold at most {max} spots")]
    TooManySpots { max: usize },
    #[error("the list can hold at most {max} streets")]
    TooManyStreets { max: usize },
    #[error("the list can hold at most {max} areas")]
    TooManyAreas { max: usize },
    #[error("a whole street needs a name, and any street at least one point")]
    BadStreet,
    #[error(transparent)]
    BadArea(#[from] PolygonError),
    #[error("the days or hours of an entry make no sense")]
    BadHours,
    #[error("two entries have the same id")]
    SameId,
    #[error("what was kept is damaged or of another version")]
    Damaged,
}

/// A street, or a part of one.
#[derive(Debug, Clone, PartialEq)]
pub struct RefusedStreet {
    /// A point on each stretch of it that is known. Only the street of the name near one of
    /// them is meant: other towns have one too.
    pub points: Vec<LatLng>,
    /// The part refused, as its line. The whole street without it.
    pub stretch: Option<Polyline>,
    /// Refused only in the direction the line of `stretch` runs, else in both.
    pub one_way: bool,
}

/// What an entry of the list refuses.
#[derive(Debug, Clone, PartialEq)]
pub enum RefusedPlace {
    Spot(LatLng),
    Street(RefusedStreet),
    Area(Polygon),
}

/// The days and hours an entry holds, by the clock where the driver is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RefusedHours {
    days: u8,
    from: u16,
    until: u16,
}

impl RefusedHours {
    /// `days` has a bit for each day, the lowest for Monday. An `until` at or before `from` is
    /// on the day after, so the same minute twice is a whole day.
    ///
    /// # Errors
    /// [`RefusedError::BadHours`] with no day, a day that does not exist, or a minute past the
    /// end of the day.
    pub fn new(days: u8, from: u16, until: u16) -> Result<Self, RefusedError> {
        let good = days != 0 && days <= ALL_DAYS && from < MINUTES_A_DAY && until < MINUTES_A_DAY;
        good.then_some(Self { days, from, until })
            .ok_or(RefusedError::BadHours)
    }

    #[must_use]
    pub fn days(self) -> u8 {
        self.days
    }

    #[must_use]
    pub fn from(self) -> u16 {
        self.from
    }

    #[must_use]
    pub fn until(self) -> u16 {
        self.until
    }

    /// Whether it holds at that moment.
    #[must_use]
    pub fn holds_at(self, at: WeekTime) -> bool {
        let today = self.on(at.weekday % 7);
        if self.from < self.until {
            return today && (self.from..self.until).contains(&at.minute);
        }
        let yesterday = self.on((at.weekday % 7 + 6) % 7);
        (today && at.minute >= self.from) || (yesterday && at.minute < self.until)
    }

    fn on(self, weekday: u8) -> bool {
        self.days & (1 << weekday) != 0
    }
}

/// One entry of the list.
#[derive(Debug, Clone, PartialEq)]
pub struct RefusedEntry {
    /// Zero for a new entry: the list then gives it the next free one.
    pub id: u32,
    pub name: Option<String>,
    /// One switched off is kept and refuses nothing.
    pub enabled: bool,
    pub place: RefusedPlace,
    /// When it holds. At any time without it.
    pub hours: Option<RefusedHours>,
}

/// The list of refused places, within its limits.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Refused {
    entries: Vec<RefusedEntry>,
}

impl Refused {
    /// The list of these entries. Names are cleaned, and new entries get an id.
    ///
    /// # Errors
    /// [`RefusedError`] when there are too many of a kind, or an entry makes no sense.
    pub fn new(mut entries: Vec<RefusedEntry>) -> Result<Self, RefusedError> {
        let (mut spots, mut streets, mut areas) = (0, 0, 0);
        let mut last = entries.iter().map(|entry| entry.id).max().unwrap_or(0);
        for entry in &mut entries {
            entry.name = entry.name.as_deref().and_then(clean_name);
            if entry.id == 0 {
                last = last.checked_add(1).ok_or(RefusedError::SameId)?;
                entry.id = last;
            }
            match &entry.place {
                RefusedPlace::Spot(_) if entry.id > u32::MAX - MAX_CLOSED => {}
                RefusedPlace::Spot(_) => spots += 1,
                RefusedPlace::Area(_) => areas += 1,
                RefusedPlace::Street(street) => {
                    streets += 1;
                    let known = !street.points.is_empty() || street.stretch.is_some();
                    let long = street
                        .stretch
                        .as_ref()
                        .is_some_and(|line| line.points().len() > MAX_STRETCH_POINTS);
                    // A whole street is found by its name. A part of one is where it lies, and
                    // many roads have no name on the map.
                    if (entry.name.is_none() && street.stretch.is_none())
                        || !known
                        || long
                        || street.points.len() > MAX_STREET_POINTS
                    {
                        return Err(RefusedError::BadStreet);
                    }
                }
            }
        }
        if spots > MAX_REFUSED_SPOTS {
            return Err(RefusedError::TooManySpots {
                max: MAX_REFUSED_SPOTS,
            });
        }
        if streets > MAX_AVOIDED_STREETS {
            return Err(RefusedError::TooManyStreets {
                max: MAX_AVOIDED_STREETS,
            });
        }
        if areas > MAX_REFUSED_AREAS {
            return Err(RefusedError::TooManyAreas {
                max: MAX_REFUSED_AREAS,
            });
        }
        let mut ids: Vec<u32> = entries.iter().map(|entry| entry.id).collect();
        ids.sort_unstable();
        ids.dedup();
        if ids.len() < entries.len() {
            return Err(RefusedError::SameId);
        }
        Ok(Self { entries })
    }

    /// Every entry, also those switched off.
    #[must_use]
    pub fn entries(&self) -> &[RefusedEntry] {
        &self.entries
    }

    /// The entries that refuse something now.
    pub(crate) fn enabled(&self) -> impl Iterator<Item = &RefusedEntry> {
        self.entries.iter().filter(|entry| entry.enabled)
    }

    /// The text to keep, read again by [`Self::from_bytes`]. One entry for each line.
    #[must_use]
    pub fn to_bytes(&self) -> Vec<u8> {
        let timed = self.entries.iter().any(|entry| entry.hours.is_some());
        let form = if timed { KEPT_FORM_HOURS } else { KEPT_FORM };
        let mut text = format!("{form}\n");
        for entry in &self.entries {
            let kind = match entry.place {
                RefusedPlace::Spot(_) => 's',
                RefusedPlace::Street(_) => 't',
                RefusedPlace::Area(_) => 'a',
            };
            // Writing to a `String` cannot fail.
            let _ = write!(
                text,
                "{kind}\t{}\t{}\t{}\t",
                entry.id,
                u8::from(entry.enabled),
                entry.name.as_deref().unwrap_or_default()
            );
            let _ = match &entry.place {
                RefusedPlace::Spot(point) => write!(text, "{}", kept_points(&[*point])),
                RefusedPlace::Area(area) => write!(text, "{}", kept_points(area.corners())),
                RefusedPlace::Street(street) => {
                    let stretch = street.stretch.as_ref().map_or(&[][..], Polyline::points);
                    write!(
                        text,
                        "{}\t{}\t{}",
                        u8::from(street.one_way),
                        kept_points(&street.points),
                        kept_points(stretch)
                    )
                }
            };
            if let Some(hours) = entry.hours {
                let _ = write!(text, "\t{} {} {}", hours.days, hours.from, hours.until);
            }
            text.push('\n');
        }
        text.into_bytes()
    }

    /// Reads what [`Self::to_bytes`] wrote. All of it or nothing: a list with an entry missing
    /// would call a route clean that is not.
    ///
    /// # Errors
    /// [`RefusedError::Damaged`] when it is not a list this version reads, and the errors of
    /// [`Self::new`].
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, RefusedError> {
        check_size(bytes).map_err(|_| RefusedError::Damaged)?;
        let text = std::str::from_utf8(bytes).map_err(|_| RefusedError::Damaged)?;
        let mut rows = text.lines();
        let timed = match rows.next() {
            Some(KEPT_FORM) => false,
            Some(KEPT_FORM_HOURS) => true,
            _ => return Err(RefusedError::Damaged),
        };
        let most =
            MAX_REFUSED_SPOTS + MAX_CLOSED as usize + MAX_AVOIDED_STREETS + MAX_REFUSED_AREAS;
        let entries: Vec<RefusedEntry> = rows
            .take(most + 1)
            .map(|row| kept_entry(row, timed).ok_or(RefusedError::Damaged))
            .collect::<Result<_, _>>()?;
        if entries.len() > most {
            return Err(RefusedError::Damaged);
        }
        Self::new(entries)
    }

    /// The list made of what the app kept before there was one: `spots`, one for each line as
    /// latitude, longitude and name, and `streets`, one for each line as its name and then the
    /// latitude and longitude of its points, all between tabs. As it always was, a line that
    /// cannot be read is left out.
    ///
    /// # Errors
    /// [`RefusedError::Damaged`] when a text holds something and nothing of it can be read, so
    /// the old data is not given up for an empty list.
    pub fn from_old(spots: &str, streets: &str) -> Result<Self, RefusedError> {
        check_size(spots.as_bytes())
            .and_then(|()| check_size(streets.as_bytes()))
            .map_err(|_| RefusedError::Damaged)?;
        let mut old: Vec<(LatLng, Option<String>)> = Vec::new();
        for (point, name) in spots.lines().filter_map(old_spot) {
            if old.len() < MAX_REFUSED_SPOTS && old.iter().all(|(known, _)| *known != point) {
                old.push((point, name));
            }
        }
        let named: Vec<(String, Vec<LatLng>)> = streets
            .lines()
            .filter_map(old_street)
            .take(MAX_AVOIDED_STREETS)
            .collect();
        let lost = |text: &str, read: usize| read == 0 && !text.trim().is_empty();
        if lost(spots, old.len()) || lost(streets, named.len()) {
            return Err(RefusedError::Damaged);
        }
        let entry = |name, place| RefusedEntry {
            id: 0,
            name,
            enabled: true,
            place,
            hours: None,
        };
        let spots = old
            .into_iter()
            .map(|(point, name)| entry(name, RefusedPlace::Spot(point)));
        let streets = named.into_iter().map(|(name, points)| {
            let street = RefusedStreet {
                points,
                stretch: None,
                one_way: false,
            };
            entry(Some(name), RefusedPlace::Street(street))
        });
        Self::new(spots.chain(streets).collect())
    }

    /// Where `line` runs into a refused spot or area. Needs nothing but the line.
    #[must_use]
    pub fn on_line(&self, line: &Polyline) -> Vec<RouteProblem> {
        let spots: Vec<(&RefusedEntry, LatLng)> = self
            .enabled()
            .filter_map(|entry| match entry.place {
                RefusedPlace::Spot(point) => Some((entry, point)),
                _ => None,
            })
            .collect();
        let mut problems = Vec::new();
        // Built only for spots: areas look at each segment once, and need no index.
        if !spots.is_empty() {
            let index = SegmentIndex::build(line);
            for (entry, point) in spots {
                let spans = passes(&index, line, point);
                problems.extend(problems_of(line, entry, ProblemKind::RefusedSpot, spans));
            }
        }
        for entry in self.enabled() {
            let RefusedPlace::Area(area) = &entry.place else {
                continue;
            };
            let inside = area
                .stretches(line)
                .into_iter()
                .map(|(from, to)| (from.get(), to.get()))
                .filter(|(from, to)| to - from >= MIN_IN_AREA_M)
                .collect();
            problems.extend(problems_of(line, entry, ProblemKind::RefusedArea, inside));
        }
        in_route_order(problems)
    }

    /// The refused spots a line goes past, each with the point of the line nearest to it, once
    /// for each time it does.
    pub(crate) fn passed_on(&self, line: &Polyline) -> Vec<(LatLng, LatLng)> {
        let away = |hit: &Projection| hit.lateral.get().abs();
        let index = SegmentIndex::build(line);
        let mut passed = Vec::new();
        for entry in self.enabled() {
            let RefusedPlace::Spot(spot) = entry.place else {
                continue;
            };
            let hits = index.within(line, spot, Meters::new(SPOT_REACH_M));
            for (from, to) in passes(&index, line, spot) {
                let nearest = hits
                    .iter()
                    .filter(|hit| (from..=to).contains(&hit.along.get()))
                    .min_by(|a, b| away(a).total_cmp(&away(b)));
                passed.extend(nearest.map(|hit| (spot, line.point_at(hit.along))));
            }
        }
        passed
    }

    /// Where a calculated route runs along a refused part of a street. The whole streets are told
    /// by [`still_along`](crate::still_along). Only an answer that names its roads tells this of a
    /// street with a name.
    #[must_use]
    pub fn parts_on(&self, choice: &RoadChoice) -> Vec<RouteProblem> {
        if !self.streets().any(|(_, street)| street.stretch.is_some()) {
            return Vec::new();
        }
        let runs: Vec<RoadRun> = choice
            .roads
            .iter()
            .map(|road| RoadRun {
                from: road.from.min(MAX_CHECK_M),
                to: road.to.min(MAX_CHECK_M),
                names: road.names.clone(),
            })
            .collect();
        let parts = self
            .streets()
            .filter(|(_, street)| street.stretch.is_some());
        in_route_order(on_runs(parts, &choice.line, &runs))
    }

    fn streets(&self) -> impl Iterator<Item = (&RefusedEntry, &RefusedStreet)> {
        self.enabled().filter_map(|entry| match &entry.place {
            RefusedPlace::Street(street) => Some((entry, street)),
            _ => None,
        })
    }
}

/// Where the roads under `line` are one of the refused `streets`.
fn on_runs<'a>(
    streets: impl Iterator<Item = (&'a RefusedEntry, &'a RefusedStreet)>,
    line: &Polyline,
    runs: &[RoadRun],
) -> Vec<RouteProblem> {
    streets
        .flat_map(|(entry, street)| {
            // The map gives a road with no name no run either: its part is known by where it lies.
            let unnamed = entry.name.is_none() && street.stretch.is_some();
            let whole = unnamed.then(|| (0.0, line.length().get().min(MAX_CHECK_M)));
            let name = entry.name.as_deref().unwrap_or_default();
            let named = runs
                .iter()
                .filter(|run| run.names.iter().any(|found| same_name(found, name)))
                .map(|run| (run.from, run.to))
                .chain(whole)
                .flat_map(|run| street.along(line, run));
            let mut spans: Vec<(f64, f64)> = Vec::new();
            for (from, to) in named {
                match spans.last_mut() {
                    // A corner matched to the side street does not part one stretch in two.
                    Some(last) if from - last.1 <= MERGE_GAP_M => last.1 = last.1.max(to),
                    _ => spans.push((from, to)),
                }
            }
            spans.retain(|(from, to)| to - from >= MIN_ALONG_STREET_M);
            problems_of(line, entry, ProblemKind::RefusedStreet, spans)
        })
        .collect()
}

/// The check of a route when it opens: what is known of its `roads`, and what the driver
/// refuses. Without the roads it is still held against the spots and areas, and says that the
/// rest was not checked.
#[must_use]
pub fn check_route(line: &Polyline, roads: Option<&DrivenRoads>, refused: &Refused) -> RouteCheck {
    let mut problems = refused.on_line(line);
    if let Some(roads) = roads {
        problems.extend(roads.problems.iter().cloned());
        problems.extend(on_runs(refused.streets(), line, &roads.runs));
    }
    RouteCheck {
        problems: in_route_order(problems),
        checked: roads.map_or(Meters::ZERO, |_| {
            Meters::new(line.length().get().min(MAX_CHECK_M))
        }),
        one_ways_checked: roads.is_some_and(|roads| roads.one_ways_checked),
        roads_checked: roads.is_some(),
    }
}

impl RefusedStreet {
    /// The parts of a run of the line, on the road of this name, that are on what is refused.
    fn along(&self, line: &Polyline, (start, end): (f64, f64)) -> Vec<(f64, f64)> {
        let Some(stretch) = &self.stretch else {
            let middle = line.point_at(Meters::new(f64::midpoint(start, end)));
            let here = self
                .points
                .iter()
                .any(|point| point.distance_to(middle).get() <= SAME_STREET_M);
            return here.then_some((start, end)).into_iter().collect();
        };
        let mut spans: Vec<(f64, f64)> = Vec::new();
        let mut from = start;
        // Each step moves on, and a run is never longer than the part of the line that is checked.
        while from < end {
            let to = (from + SPACING_M).min(end);
            if self.is_beside(stretch, line, f64::midpoint(from, to)) {
                match spans.last_mut() {
                    Some(last) if from <= last.1 => last.1 = to,
                    _ => spans.push((from, to)),
                }
            }
            from = to;
        }
        spans
    }

    fn is_beside(&self, stretch: &Polyline, line: &Polyline, along: f64) -> bool {
        let along = Meters::new(along);
        let beside = stretch.project(line.point_at(along));
        let on = beside.along.get();
        let within = on > STRETCH_END_M && on < stretch.length().get() - STRETCH_END_M;
        let half = Meters::new(SPACING_M / 2.0);
        within
            && beside.lateral.get().abs() <= BOTH_WAYS_REACH_M
            && (!self.one_way
                || line
                    .bearing_around(along, half)
                    .difference(stretch.bearing_around(beside.along, half))
                    < SAME_WAY_DEG)
    }
}

/// Each time the line goes past a spot, with a margin to either side.
fn passes(index: &SegmentIndex, line: &Polyline, spot: LatLng) -> Vec<(f64, f64)> {
    let length = line.length().get();
    let mut spans: Vec<(f64, f64)> = Vec::new();
    for hit in index.within(line, spot, Meters::new(SPOT_REACH_M)) {
        let from = (hit.along.get() - SPOT_MARGIN_M).max(0.0);
        let to = (hit.along.get() + SPOT_MARGIN_M).min(length);
        match spans.last_mut() {
            Some(last) if from <= last.1 => last.1 = last.1.max(to),
            _ => spans.push((from, to)),
        }
    }
    spans
}

fn problems_of(
    line: &Polyline,
    entry: &RefusedEntry,
    kind: ProblemKind,
    spans: Vec<(f64, f64)>,
) -> Vec<RouteProblem> {
    spans
        .into_iter()
        .take(MAX_PROBLEMS)
        .map(|(from, to)| RouteProblem {
            kind,
            from: Meters::new(from),
            to: Meters::new(to),
            at: line.point_at(Meters::new(f64::midpoint(from, to))),
            road: entry.name.clone(),
            refused: Some(entry.id),
        })
        .collect()
}

fn in_route_order(mut problems: Vec<RouteProblem>) -> Vec<RouteProblem> {
    problems.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    problems.truncate(MAX_PROBLEMS);
    problems
}

/// Positions as `latitude,longitude` with a space between them. Written in full, so that a
/// spot read back is the very one that was kept.
fn kept_points(points: &[LatLng]) -> String {
    let mut text = String::new();
    for (index, point) in points.iter().enumerate() {
        let space = if index == 0 { "" } else { " " };
        // Writing to a `String` cannot fail.
        let _ = write!(text, "{space}{},{}", point.lat(), point.lng());
    }
    text
}

fn read_points(text: &str) -> Option<Vec<LatLng>> {
    text.split_ascii_whitespace()
        .take(MAX_STRETCH_POINTS + 1)
        .map(|pair| {
            let (lat, lng) = pair.split_once(',')?;
            LatLng::new(lat.parse().ok()?, lng.parse().ok()?).ok()
        })
        .collect()
}

fn read_switch(text: &str) -> Option<bool> {
    match text {
        "0" => Some(false),
        "1" => Some(true),
        _ => None,
    }
}

fn kept_hours(text: &str) -> Option<RefusedHours> {
    let mut parts = text.split(' ');
    let days = parts.next()?.parse().ok()?;
    let from = parts.next()?.parse().ok()?;
    let until = parts.next()?.parse().ok()?;
    if parts.next().is_some() {
        return None;
    }
    RefusedHours::new(days, from, until).ok()
}

fn kept_entry(row: &str, timed: bool) -> Option<RefusedEntry> {
    let mut fields = row.split('\t');
    let kind = fields.next()?;
    let id = fields.next()?.parse().ok().filter(|&id| id != 0)?;
    let enabled = read_switch(fields.next()?)?;
    let name = clean_name(fields.next()?);
    let place = match kind {
        "s" => match read_points(fields.next()?)?.as_slice() {
            &[point] => RefusedPlace::Spot(point),
            _ => return None,
        },
        "a" => RefusedPlace::Area(Polygon::new(read_points(fields.next()?)?).ok()?),
        "t" => {
            let one_way = read_switch(fields.next()?)?;
            let points = read_points(fields.next()?)?;
            let stretch = read_points(fields.next()?)?;
            let stretch = if stretch.is_empty() {
                None
            } else {
                Some(Polyline::new(stretch).ok()?)
            };
            RefusedPlace::Street(RefusedStreet {
                points,
                stretch,
                one_way,
            })
        }
        _ => return None,
    };
    let hours = match fields.next() {
        Some(text) if timed => Some(kept_hours(text)?),
        Some(_) => return None,
        None => None,
    };
    fields.next().is_none().then_some(RefusedEntry {
        id,
        name,
        enabled,
        place,
        hours,
    })
}

fn old_point(lat: &str, lng: &str) -> Option<LatLng> {
    LatLng::new(lat.trim().parse().ok()?, lng.trim().parse().ok()?).ok()
}

fn old_spot(row: &str) -> Option<(LatLng, Option<String>)> {
    let mut fields = row.splitn(3, '\t');
    let point = old_point(fields.next()?, fields.next()?)?;
    Some((point, clean_name(fields.next()?)))
}

fn old_street(row: &str) -> Option<(String, Vec<LatLng>)> {
    let mut fields = row.split('\t');
    let name = clean_name(fields.next()?)?;
    let mut points = Vec::new();
    while let Some((lat, lng)) = fields.next().zip(fields.next()) {
        if points.len() < MAX_STREET_POINTS {
            points.extend(old_point(lat, lng));
        }
    }
    (!points.is_empty()).then_some((name, points))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::RoadLimits;
    use crate::check::RoadRun;
    use serde_json::{Value, json};

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    /// Eastwards on the equator, about 111 m for each thousandth of a degree.
    fn east(degrees: f64) -> Polyline {
        Polyline::new(vec![p(0.0, 0.0), p(0.0, degrees)]).unwrap()
    }

    fn entry(name: &str, place: RefusedPlace) -> RefusedEntry {
        RefusedEntry {
            id: 0,
            name: Some(name.to_owned()),
            enabled: true,
            place,
            hours: None,
        }
    }

    fn spot(lat: f64, lng: f64) -> RefusedEntry {
        entry("Spot", RefusedPlace::Spot(p(lat, lng)))
    }

    fn square(west: f64) -> Polygon {
        Polygon::new(vec![
            p(-0.001, west),
            p(-0.001, west + 0.002),
            p(0.001, west + 0.002),
            p(0.001, west),
        ])
        .unwrap()
    }

    #[test]
    fn a_stretch_far_into_one_long_road_is_found() {
        let at = |km: f64| LatLng::new(0.0, km * 1_000.0 / 111_195.0).unwrap();
        let line = Polyline::new(vec![at(0.0), at(400.0)]).unwrap();
        let street = RefusedStreet {
            points: Vec::new(),
            stretch: Some(Polyline::new(vec![at(300.0), at(302.0)]).unwrap()),
            one_way: false,
        };
        let found = street.along(&line, (0.0, 400_000.0));
        assert_eq!(found.len(), 1);
        assert!(
            found[0].0 >= 299_900.0 && found[0].1 <= 302_100.0,
            "{found:?}"
        );
    }

    fn street(name: &str, stretch: Option<Polyline>, one_way: bool) -> RefusedEntry {
        let street = RefusedStreet {
            points: vec![p(0.0, 0.005)],
            stretch,
            one_way,
        };
        entry(name, RefusedPlace::Street(street))
    }

    fn list(entries: Vec<RefusedEntry>) -> Refused {
        Refused::new(entries).unwrap()
    }

    /// What the service tells of a line that is on High Street from its tenth point to its
    /// thirtieth, and on a side road before and after.
    fn limits(line: &Polyline) -> RoadLimits {
        let request: Value = serde_json::from_str(&crate::road_limits_requests(line)[0]).unwrap();
        let points: Vec<Value> = (0..request["shape"].as_array().unwrap().len())
            .map(|index| json!({"edge_index": usize::from((10..=30).contains(&index))}))
            .collect();
        let answer = json!({"matched_points": points, "edges": [
            {"use": "road", "traversability": "both", "forward": true, "names": ["Side Road"]},
            {"use": "road", "traversability": "both", "forward": true,
             "names": ["Ring", "HIGH STREET"]},
        ]});
        crate::read_road_limits(answer.to_string().as_bytes(), line).unwrap()
    }

    fn spans(check: &RouteCheck) -> Vec<(ProblemKind, f64, f64)> {
        let whole = |meters: Meters| meters.get().round();
        check
            .problems
            .iter()
            .map(|problem| (problem.kind, whole(problem.from), whole(problem.to)))
            .collect()
    }

    #[test]
    fn a_list_is_read_back_as_it_was_kept() {
        let mut entries = vec![
            spot(-23.561_414_123_4, -46.655_881),
            street("High\tStreet", Some(east(0.01)), true),
            street("Quai", None, false),
            entry("Around the arch", RefusedPlace::Area(square(0.0))),
        ];
        entries[0].name = None;
        entries[2].enabled = false;
        let kept = list(entries);

        let back = Refused::from_bytes(&kept.to_bytes()).unwrap();

        assert_eq!(back, kept);
        let ids: Vec<u32> = back.entries().iter().map(|entry| entry.id).collect();
        assert_eq!(ids, [1, 2, 3, 4]);
        assert_eq!(back.entries()[1].name.as_deref(), Some("HighStreet"));
        assert_eq!(Refused::from_bytes(b"dwrefused1\n"), Ok(Refused::default()));
    }

    #[test]
    fn what_is_damaged_is_not_read_in_part() {
        for damaged in [
            "",
            "dwrefused9\n",
            "dwrefused1\ns\t1\t1\t\t1.0,2.0\nnonsense",
            "dwrefused1\ns\t1\t1\t\t91.0,2.0",
            "dwrefused1\ns\t0\t1\t\t1.0,2.0",
            "dwrefused1\ns\t1\t2\t\t1.0,2.0",
            "dwrefused1\na\t1\t1\t\t0,0 1,1 1,0 0,1",
            "dwrefused1\nt\t1\t1\tQuai\t0\t1.0,2.0",
        ] {
            assert_eq!(
                Refused::from_bytes(damaged.as_bytes()),
                Err(RefusedError::Damaged),
                "{damaged}"
            );
        }
        let twice = "dwrefused1\ns\t1\t1\t\t1.0,2.0\ns\t1\t1\t\t1.0,3.0";
        assert_eq!(
            Refused::from_bytes(twice.as_bytes()),
            Err(RefusedError::SameId)
        );
    }

    #[test]
    fn the_roads_seen_closed_take_no_room_from_the_spots() {
        let closed = |number: u32| RefusedEntry {
            id: u32::MAX - number,
            ..spot(1.0, 1.0)
        };
        let full = || vec![spot(0.0, 0.0); MAX_REFUSED_SPOTS];
        let with = |closures: u32| {
            full()
                .into_iter()
                .enumerate()
                .map(|(at, entry)| RefusedEntry {
                    id: u32::try_from(at).unwrap() + 1,
                    ..entry
                })
                .chain((0..closures).map(closed))
                .collect::<Vec<_>>()
        };
        assert!(Refused::new(with(MAX_CLOSED)).is_ok());
        // With everything full the list is still read back as it was kept.
        let number = |at: usize| u32::try_from(at).unwrap() + 1;
        let rest = (0..MAX_AVOIDED_STREETS)
            .map(|at| street(&format!("Street {at}"), None, false))
            .chain((0..MAX_REFUSED_AREAS).map(|_| entry("Area", RefusedPlace::Area(square(0.0)))))
            .enumerate()
            .map(|(at, one)| RefusedEntry {
                id: number(MAX_REFUSED_SPOTS + at),
                ..one
            });
        let all: Vec<RefusedEntry> = with(MAX_CLOSED).into_iter().chain(rest).collect();
        let kept = Refused::new(all).unwrap();
        assert_eq!(Refused::from_bytes(&kept.to_bytes()).unwrap(), kept);
        assert!(Refused::new(with(MAX_CLOSED + 1)).is_err());
    }

    #[test]
    fn each_kind_has_its_limit() {
        let spots = vec![spot(0.0, 0.0); MAX_REFUSED_SPOTS + 1];
        assert!(matches!(
            Refused::new(spots),
            Err(RefusedError::TooManySpots { .. })
        ));
        let streets = vec![street("Quai", None, false); MAX_AVOIDED_STREETS + 1];
        assert!(matches!(
            Refused::new(streets),
            Err(RefusedError::TooManyStreets { .. })
        ));
        let areas = vec![entry("A", RefusedPlace::Area(square(0.0))); MAX_REFUSED_AREAS + 1];
        assert!(matches!(
            Refused::new(areas),
            Err(RefusedError::TooManyAreas { .. })
        ));
        assert_eq!(
            Refused::new(vec![street(" ", None, false)]),
            Err(RefusedError::BadStreet)
        );
    }

    #[test]
    fn what_was_kept_before_is_taken_over() {
        let spots = "48.8656\t2.3212\tPlace\n48.8656\t2.3212\tagain\nx\t2\tbad\n48.8738\t2.295\t";
        let streets = "Quai\t48.86\t2.33\t48.87\t2.34\nno points\nBad\t99\t2";
        let taken = Refused::from_old(spots, streets).unwrap();

        assert_eq!(taken.entries().len(), 3);
        assert_eq!(taken.entries()[0].name.as_deref(), Some("Place"));
        assert_eq!(taken.entries()[1].name, None);
        assert!(taken.entries().iter().all(|entry| entry.enabled));
        let RefusedPlace::Street(quai) = &taken.entries()[2].place else {
            panic!("{:?}", taken.entries()[2]);
        };
        assert_eq!(quai.points, [p(48.86, 2.33), p(48.87, 2.34)]);

        assert_eq!(Refused::from_old("", ""), Ok(Refused::default()));
        assert_eq!(
            Refused::from_old("nonsense", ""),
            Err(RefusedError::Damaged)
        );
    }

    #[test]
    fn spots_and_areas_are_found_with_no_answer_of_the_service() {
        let line = east(0.01);
        let refused = list(vec![
            spot(0.000_1, 0.002),
            spot(0.001, 0.002),
            entry("Area", RefusedPlace::Area(square(0.005))),
            street("High Street", None, false),
        ]);

        let check = check_route(&line, None, &refused);

        assert_eq!(
            spans(&check),
            [
                (ProblemKind::RefusedSpot, 202.0, 242.0),
                (ProblemKind::RefusedArea, 556.0, 778.0),
            ]
        );
        assert_eq!(check.problems[0].refused, Some(1));
        // Nothing is claimed of the streets.
        assert!(!check.roads_checked && !check.one_ways_checked);
        assert_eq!(check.checked, Meters::ZERO);
    }

    #[test]
    fn a_street_is_found_in_the_kept_limits_also_when_it_is_refused_later() {
        let line = east(0.01);
        let kept = limits(&line).to_bytes();
        let limits = RoadLimits::from_bytes(&kept, &line).unwrap();
        let check = |refused: &Refused| check_route(&line, limits.driven_roads(), refused);

        assert_eq!(check(&Refused::default()).problems, []);
        assert!(check(&Refused::default()).roads_checked);
        let found = check(&list(vec![street("High Street", None, false)]));
        assert_eq!(spans(&found), [(ProblemKind::RefusedStreet, 190.0, 610.0)]);

        let mut off = street("High Street", None, false);
        off.enabled = false;
        assert_eq!(check(&list(vec![off])).problems, []);
        // The same name far away is another street.
        let mut far = street("High Street", None, false);
        far.place = RefusedPlace::Street(RefusedStreet {
            points: vec![p(1.0, 1.0)],
            stretch: None,
            one_way: false,
        });
        assert_eq!(check(&list(vec![far])).problems, []);
    }

    #[test]
    fn only_the_part_of_the_street_that_is_refused_counts() {
        let line = east(0.01);
        let limits = limits(&line);
        let check = |entry| check_route(&line, limits.driven_roads(), &list(vec![entry]));
        // From 334 m to 445 m, on the other carriageway, against the way driven.
        let part = Polyline::new(vec![p(0.000_3, 0.004), p(0.000_3, 0.003)]).unwrap();

        let both = check(street("High Street", Some(part.clone()), false));
        let [problem] = both.problems.as_slice() else {
            panic!("{:?}", both.problems);
        };
        assert!((problem.from.get() - 334.0).abs() <= SPACING_M);
        assert!((problem.to.get() - 445.0).abs() <= SPACING_M);
        let one_way = check(street("High Street", Some(part.clone()), true));
        assert_eq!(one_way.problems, []);
        let other_name = check(street("Low Street", Some(part), false));
        assert_eq!(other_name.problems, []);
    }

    #[test]
    fn a_part_of_a_road_with_no_name_is_kept_and_found_where_it_lies() {
        let line = east(0.01);
        let limits = limits(&line);
        let part = Polyline::new(vec![p(0.0, 0.003), p(0.0, 0.004)]).unwrap();
        let mut unnamed = street("Track", Some(part), false);
        unnamed.name = None;
        let kept = Refused::from_bytes(&list(vec![unnamed]).to_bytes()).unwrap();
        let check = check_route(&line, limits.driven_roads(), &kept);
        let [problem] = check.problems.as_slice() else {
            panic!("{:?}", check.problems);
        };
        assert!((problem.from.get() - 334.0).abs() <= SPACING_M);
        assert!((problem.to.get() - 445.0).abs() <= SPACING_M);
    }

    /// Two legs east, 1 km each. Only the second names its roads, in `names`.
    fn two_legs(names: &Value) -> RoadChoice {
        let shape = |from: f64| {
            let points = [0.0, 0.0001, 0.009].map(|on| p(0.0, from + on));
            dw_geo::encode(&points, 6).unwrap()
        };
        let mut road = json!({"begin_shape_index": 0, "end_shape_index": 2});
        let all = road.as_object_mut().unwrap();
        all.extend(names.as_object().unwrap().clone());
        let answer = json!({"trip": {"legs": [
            {"shape": shape(0.0)}, {"shape": shape(0.009), "maneuvers": [road]}]}});
        let options = crate::RouteOptions::default();
        crate::road_choices(answer.to_string().as_bytes(), None, &[], options)
            .unwrap()
            .remove(0)
    }

    #[test]
    fn a_calculated_route_is_held_against_parts_of_streets() {
        let high_street = json!({"street_names": ["HIGH street"]});
        let way = two_legs(&high_street);
        let part = |one_way, from, to| {
            let line = Polyline::new(vec![p(0.0, from), p(0.0, to)]).unwrap();
            street("High Street", Some(line), one_way)
        };
        // On the second leg, so that the legs are put one after the other.
        let found_on = |way: &RoadChoice, entry: RefusedEntry| {
            let found = list(vec![entry]).parts_on(way);
            let [problem] = found.as_slice() else {
                panic!("{found:?}");
            };
            assert_eq!(problem.refused, Some(1));
            assert!((problem.from.get() - 1_334.0).abs() <= SPACING_M);
            assert!((problem.to.get() - 1_557.0).abs() <= SPACING_M);
        };
        found_on(&way, part(false, 0.012, 0.014));
        // A road that has the name only where it is entered, or there too, goes on all the same.
        let entered = json!({"begin_street_names": ["High Street"], "street_names": ["Ring Road"]});
        found_on(&two_legs(&entered), part(false, 0.012, 0.014));
        let twice = json!({"begin_street_names": ["High Street"], "street_names": ["High Street"]});
        found_on(&two_legs(&twice), part(false, 0.012, 0.014));
        // A part with no name is known by where it lies.
        let mut unnamed = part(false, 0.012, 0.014);
        unnamed.name = None;
        found_on(&two_legs(&json!({})), unnamed);

        // Only the other way, another street at the same place, and a whole street.
        let mut other = part(false, 0.012, 0.014);
        other.name = Some("Side Road".to_owned());
        let whole = street("High Street", None, false);
        let beside = list(vec![part(true, 0.014, 0.012), other, whole]);
        assert_eq!(beside.parts_on(&way), []);
    }

    #[test]
    fn crossing_a_refused_street_is_allowed() {
        let line = east(0.01);
        let runs = vec![RoadRun {
            from: 200.0,
            to: 240.0,
            names: vec!["High Street".to_owned()],
        }];
        let roads = DrivenRoads {
            problems: Vec::new(),
            runs,
            one_ways_checked: true,
        };
        let refused = list(vec![street("High Street", None, false)]);
        assert_eq!(check_route(&line, Some(&roads), &refused).problems, []);
    }

    #[test]
    fn hours_past_midnight_belong_to_the_day_they_begin() {
        let at = |weekday, minute| WeekTime { weekday, minute };
        // Friday, from 22:00 until 06:00.
        let night = RefusedHours::new(1 << 4, 22 * 60, 6 * 60).unwrap();
        assert!(night.holds_at(at(4, 22 * 60)));
        assert!(night.holds_at(at(5, 5 * 60 + 59)));
        assert!(!night.holds_at(at(5, 6 * 60)));
        assert!(!night.holds_at(at(4, 5 * 60)));
        assert!(!night.holds_at(at(5, 22 * 60)));

        // Sunday night runs into Monday.
        let sunday = RefusedHours::new(1 << 6, 22 * 60, 6 * 60).unwrap();
        assert!(sunday.holds_at(at(0, 60)));

        let day = RefusedHours::new(1, 7 * 60, 10 * 60).unwrap();
        assert!(day.holds_at(at(0, 7 * 60)));
        assert!(!day.holds_at(at(0, 10 * 60)));
        assert!(!day.holds_at(at(1, 8 * 60)));

        for (days, from, until) in [(0, 0, 60), (128, 0, 60), (1, 1_440, 60), (1, 0, 1_440)] {
            assert_eq!(
                RefusedHours::new(days, from, until),
                Err(RefusedError::BadHours)
            );
        }
    }

    #[test]
    fn hours_are_kept_and_a_list_without_them_stays_as_it_was() {
        let plain = Refused::new(vec![spot(48.86, 2.33)]).unwrap();
        assert!(plain.to_bytes().starts_with(b"dwrefused1\n"));

        let mut timed = street("Rue de Rivoli", None, false);
        timed.hours = RefusedHours::new(0b1_1111, 1_320, 360).ok();
        let list = Refused::new(vec![spot(48.86, 2.33), timed]).unwrap();
        let bytes = list.to_bytes();
        assert_eq!(Refused::from_bytes(&bytes).unwrap(), list);

        let text = String::from_utf8(bytes).unwrap();
        for bad in [
            text.replace("dwrefused2", "dwrefused1"),
            text.replace("31 1320 360", "31 1320"),
            text.replace("31 1320 360", "0 1320 360"),
        ] {
            assert_eq!(
                Refused::from_bytes(bad.as_bytes()),
                Err(RefusedError::Damaged)
            );
        }
    }
}
