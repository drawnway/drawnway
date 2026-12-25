//! Driving restrictions by the last digit of the plate: the rules file and the question whether
//! a route enters a restricted zone at a restricted time.
//!
//! Nothing here knows a city. Zones, hours and dates all come from the file. The clock is the
//! caller's, and local time is a fixed offset from UTC that each zone states, since the core
//! carries no time zone database.

use std::collections::HashSet;
use std::ops::RangeInclusive;

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;
use thiserror::Error;

use crate::request::{VehicleKind, VehicleSize};
use crate::xml::clean_name;

/// The format this reader knows. A file of another one is refused as a whole.
const FORMAT_VERSION: u64 = 1;
/// A file for the whole world stays far below this.
const MAX_BYTES: usize = 2 * 1024 * 1024;
const MAX_ZONES: usize = 500;
/// Bounds the work per segment of a route.
const MAX_POLYGON_POINTS: usize = 500;
const MAX_WINDOWS: usize = 32;
const MAX_SUSPENSIONS: usize = 64;
const MAX_HOLIDAYS: usize = 400;
/// Room for kinds that a newer file may name and this reader does not know.
const MAX_VEHICLES: usize = 16;
const MAX_ID_CHARS: usize = 80;

/// A shorter stretch inside a zone is a road touching its edge, not a drive into it.
const MIN_INSIDE_M: f64 = 50.0;
/// The pace a drive is guessed at when nothing better is known: city traffic.
const CITY_PACE_MPS: f64 = 30.0 / 3.6;
/// No drive is planned further ahead than this. It also bounds the days looked at.
const MAX_DURATION_MS: u64 = 7 * 24 * 60 * 60 * 1000;

const MINUTE_MS: i64 = 60 * 1000;
const MINUTES_PER_DAY: u16 = 24 * 60;
const DAY_MS: i64 = 24 * 60 * MINUTE_MS;
/// The widest offsets from UTC in use, in minutes.
const UTC_OFFSETS: RangeInclusive<i64> = -720..=840;
const WEEKDAYS: [&str; 7] = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"];

/// Why a rules file could not be read at all. A single bad zone is not one of these: it is left
/// out and counted.
#[derive(Debug, Error)]
pub enum RestrictionsError {
    #[error("rules file is {size} bytes, the limit is {limit}")]
    TooLarge { size: usize, limit: usize },
    #[error("rules file is not well-formed JSON")]
    Json(#[source] serde_json::Error),
    #[error("file is not a list of restriction rules")]
    NotRules,
    #[error("rules file has format version {0}, which this app does not read")]
    Version(u64),
    #[error("rules file has {got} zones, the limit is {limit}")]
    TooManyZones { got: usize, limit: usize },
}

/// The kinds of vehicle a rule can name. It is not [`VehicleKind`]: that one is what a road route
/// is asked for, where a truck is a car with a size.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestrictedVehicle {
    Car,
    Motorcycle,
    Scooter,
    Truck,
}

impl RestrictedVehicle {
    /// What the rules take the driver to have. Only a car with a size can be a truck.
    #[must_use]
    pub fn of(kind: VehicleKind, size: Option<VehicleSize>) -> Self {
        match kind {
            VehicleKind::Car if size.is_some_and(VehicleSize::is_truck) => Self::Truck,
            VehicleKind::Car => Self::Car,
            VehicleKind::Motorcycle => Self::Motorcycle,
            VehicleKind::Scooter => Self::Scooter,
        }
    }

    fn named(name: &str) -> Option<Self> {
        match name {
            "car" => Some(Self::Car),
            "motorcycle" => Some(Self::Motorcycle),
            "scooter" => Some(Self::Scooter),
            "truck" => Some(Self::Truck),
            _ => None,
        }
    }
}

/// The zones of a rules file, ready to be asked about.
#[derive(Debug, Clone)]
pub struct RestrictionRules {
    zones: Vec<Zone>,
    skipped: usize,
}

#[derive(Debug, Clone)]
struct Zone {
    id: String,
    name: String,
    /// The boundary is a rough drawing of the real one.
    coarse: bool,
    utc_offset_ms: i64,
    /// Days since 1970-01-01, local. The rule is in force from the first to the last.
    valid: RangeInclusive<i64>,
    polygon: Vec<LatLng>,
    bounds: Bounds,
    windows: Vec<Window>,
    /// Per weekday from Monday, a bit for each restricted last digit.
    digits: [u16; 7],
    /// Days on which the rule does not apply: suspensions and holidays.
    off: Vec<RangeInclusive<i64>>,
    /// The kinds of vehicle the rule holds for. `None` for a rule that names none, which holds
    /// for every kind.
    vehicles: Option<Vec<RestrictedVehicle>>,
}

/// Hours of one weekday. `end_min` may be past midnight, on the day after.
#[derive(Debug, Clone, Copy)]
struct Window {
    weekday: usize,
    start_min: u16,
    end_min: u16,
}

#[derive(Debug, Clone, Copy)]
struct Bounds {
    south: f64,
    west: f64,
    north: f64,
    east: f64,
}

/// A zone the route is inside of while the plate is restricted there.
#[derive(Debug, Clone, PartialEq)]
pub struct RestrictionHit {
    pub zone_id: String,
    pub name: String,
    /// Where along the route the vehicle is first inside and restricted.
    pub along: Meters,
    /// The hours of the window, in minutes of the local day. An `end_min` not above
    /// `start_min` is on the day after.
    pub start_min: u16,
    pub end_min: u16,
    /// When that window is over.
    pub ends_unix_ms: i64,
    /// The boundary is a rough drawing, so the warning should not sound exact.
    pub coarse: bool,
    /// The boundary, to ask for a way around it.
    pub outline: Vec<LatLng>,
}

/// A zone the route enters whose rule ran out: whether the plate may drive there is not known.
#[derive(Debug, Clone, PartialEq)]
pub struct OutOfDateZone {
    pub zone_id: String,
    pub name: String,
    pub along: Meters,
}

/// What the rules say about one drive, each list in the order the route meets the zones.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct RouteRestrictions {
    pub hits: Vec<RestrictionHit>,
    pub out_of_date: Vec<OutOfDateZone>,
}

/// The digit restrictions are decided by: the last one anywhere in the plate.
#[must_use]
pub fn plate_last_digit(plate: &str) -> Option<u8> {
    plate
        .bytes()
        .rev()
        .find(u8::is_ascii_digit)
        .map(|digit| digit - b'0')
}

/// How long a drive of this length is expected to take when no estimate comes with the route.
#[must_use]
pub fn expected_duration_ms(length: Meters) -> u64 {
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "a float cast saturates, and a length is not negative"
    )]
    let milliseconds = (length.get() / CITY_PACE_MPS * 1000.0).round() as u64;
    milliseconds
}

impl RestrictionRules {
    /// Reads a rules file. Fields it does not know are ignored, and a zone it cannot read is
    /// left out, so that one mistake does not silence every other city.
    ///
    /// # Errors
    /// [`RestrictionsError`] when the file as a whole cannot be used.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, RestrictionsError> {
        if bytes.len() > MAX_BYTES {
            return Err(RestrictionsError::TooLarge {
                size: bytes.len(),
                limit: MAX_BYTES,
            });
        }
        let file: Value = serde_json::from_slice(bytes).map_err(RestrictionsError::Json)?;
        let version = file
            .get("version")
            .and_then(Value::as_u64)
            .ok_or(RestrictionsError::NotRules)?;
        if version != FORMAT_VERSION {
            return Err(RestrictionsError::Version(version));
        }
        let entries = file
            .get("zones")
            .and_then(Value::as_array)
            .ok_or(RestrictionsError::NotRules)?;
        if entries.len() > MAX_ZONES {
            return Err(RestrictionsError::TooManyZones {
                got: entries.len(),
                limit: MAX_ZONES,
            });
        }
        let mut ids = HashSet::new();
        let zones: Vec<Zone> = entries
            .iter()
            .filter_map(read_zone)
            .filter(|zone| ids.insert(zone.id.clone()))
            .collect();
        Ok(Self {
            skipped: entries.len() - zones.len(),
            zones,
        })
    }

    /// How many zones of the file could not be read.
    #[must_use]
    pub const fn skipped_zones(&self) -> usize {
        self.skipped
    }

    /// What each zone is called, once each and in the order of the file.
    #[must_use]
    pub fn names(&self) -> Vec<&str> {
        let mut names: Vec<&str> = Vec::new();
        for zone in &self.zones {
            // A file has a few dozen zones at most.
            if !names.contains(&zone.name.as_str()) {
                names.push(&zone.name);
            }
        }
        names
    }

    /// The first moment at which some rule of the file is no longer vouched for, in
    /// milliseconds since 1970 UTC. A newer file is due by then.
    #[must_use]
    pub fn expires_unix_ms(&self) -> Option<i64> {
        self.zones
            .iter()
            .map(|zone| (zone.valid.end() + 1) * DAY_MS - zone.utc_offset_ms)
            .min()
    }

    /// Which zones a drive of `line` enters while restricted, leaving at `start_unix_ms` and
    /// taking `duration_ms` at an even pace. Without a digit nothing is restricted, and the
    /// zones with rules out of date are still told of. A rule that does not hold for `vehicle`
    /// is not told of at all.
    #[must_use]
    pub fn check(
        &self,
        digit: Option<u8>,
        vehicle: RestrictedVehicle,
        line: &Polyline,
        start_unix_ms: i64,
        duration_ms: u64,
    ) -> RouteRestrictions {
        let mut found = RouteRestrictions::default();
        let Some(route_bounds) = Bounds::around(line.points()) else {
            return found;
        };
        let near: Vec<&Zone> = self
            .zones
            .iter()
            .filter(|zone| zone.holds_for(vehicle) && zone.bounds.overlaps(route_bounds))
            .collect();
        if near.is_empty() {
            return found;
        }
        let along = distances(line.points());
        let drive = Drive {
            start_unix_ms,
            duration_ms: duration_ms.min(MAX_DURATION_MS),
            length: line.length().get(),
        };
        for zone in near {
            let mut hit: Option<(i64, RestrictionHit)> = None;
            let mut stale: Option<f64> = None;
            for (from, to) in zone.stretches_inside(line.points(), &along) {
                let (enters, leaves) = (drive.time_at(from), drive.time_at(to));
                if stale.is_none() && zone.local_day(leaves) > *zone.valid.end() {
                    stale = Some(from);
                }
                let Some((first, ends, window)) =
                    digit.and_then(|digit| zone.first_restricted(digit, enters, leaves))
                else {
                    continue;
                };
                if hit.as_ref().is_some_and(|(earliest, _)| *earliest <= first) {
                    continue;
                }
                hit = Some((
                    first,
                    RestrictionHit {
                        zone_id: zone.id.clone(),
                        name: zone.name.clone(),
                        along: Meters::new(place_at(first, (enters, leaves), (from, to))),
                        start_min: window.start_min,
                        end_min: window.end_min % MINUTES_PER_DAY,
                        ends_unix_ms: ends,
                        coarse: zone.coarse,
                        outline: zone.polygon.clone(),
                    },
                ));
            }
            found.hits.extend(hit.map(|(_, hit)| hit));
            found.out_of_date.extend(stale.map(|along| OutOfDateZone {
                zone_id: zone.id.clone(),
                name: zone.name.clone(),
                along: Meters::new(along),
            }));
        }
        found
            .hits
            .sort_by(|a, b| a.along.get().total_cmp(&b.along.get()));
        found
            .out_of_date
            .sort_by(|a, b| a.along.get().total_cmp(&b.along.get()));
        found
    }
}

/// When a drive is where.
#[derive(Debug, Clone, Copy)]
struct Drive {
    start_unix_ms: i64,
    duration_ms: u64,
    length: f64,
}

impl Drive {
    fn time_at(self, along: f64) -> i64 {
        #[expect(
            clippy::cast_precision_loss,
            clippy::cast_possible_truncation,
            reason = "a duration is capped at a week, far below 2^52 milliseconds"
        )]
        let after = (self.duration_ms as f64 * (along / self.length).clamp(0.0, 1.0)) as i64;
        self.start_unix_ms.saturating_add(after)
    }
}

/// Where on a stretch the vehicle is at `time`, given when it enters and leaves it.
fn place_at(time: i64, (enters, leaves): (i64, i64), (from, to): (f64, f64)) -> f64 {
    if leaves <= enters {
        return from;
    }
    #[expect(
        clippy::cast_precision_loss,
        reason = "both are at most a week of milliseconds"
    )]
    let share = (time - enters) as f64 / (leaves - enters) as f64;
    from + (to - from) * share.clamp(0.0, 1.0)
}

/// The distance from the start to each point, as [`Polyline`] measures it.
fn distances(points: &[LatLng]) -> Vec<f64> {
    let mut total = 0.0;
    let mut previous = points.first().copied();
    points
        .iter()
        .map(|&point| {
            if let Some(before) = previous.replace(point) {
                total += before.distance_to(point).get();
            }
            total
        })
        .collect()
}

impl Zone {
    fn holds_for(&self, vehicle: RestrictedVehicle) -> bool {
        self.vehicles
            .as_ref()
            .is_none_or(|kinds| kinds.contains(&vehicle))
    }

    fn local_day(&self, unix_ms: i64) -> i64 {
        unix_ms
            .saturating_add(self.utc_offset_ms)
            .div_euclid(DAY_MS)
    }

    /// The first moment between `enters` and `leaves` at which the digit is restricted, when
    /// that window ends, and the window.
    fn first_restricted(&self, digit: u8, enters: i64, leaves: i64) -> Option<(i64, i64, Window)> {
        let bit = 1_u16.checked_shl(u32::from(digit))?;
        // The day before counts too: its window may run past midnight.
        (self.local_day(enters) - 1..=self.local_day(leaves))
            .filter(|day| self.valid.contains(day) && !self.off.iter().any(|off| off.contains(day)))
            .flat_map(|day| {
                let weekday = weekday(day);
                let midnight = day * DAY_MS - self.utc_offset_ms;
                let restricted = self.digits.get(weekday).is_some_and(|set| set & bit != 0);
                self.windows
                    .iter()
                    .filter(move |window| restricted && window.weekday == weekday)
                    .map(move |&window| (midnight, window))
            })
            .filter_map(|(midnight, window)| {
                let ends = midnight + i64::from(window.end_min) * MINUTE_MS;
                let first = enters.max(midnight + i64::from(window.start_min) * MINUTE_MS);
                (first < ends && first <= leaves).then_some((first, ends, window))
            })
            .min_by_key(|&(first, ..)| first)
    }

    /// The parts of the route inside the zone, as distances from the start. Segments are cut
    /// where they cross the boundary, so a long straight one with both ends outside is seen.
    fn stretches_inside(&self, points: &[LatLng], along: &[f64]) -> Vec<(f64, f64)> {
        let mut stretches = Vec::new();
        let mut open: Option<(f64, f64)> = None;
        // Which side the route was last known to be on. A segment that crosses no edge stays.
        let mut side: Option<bool> = None;
        let mut cuts: Vec<f64> = Vec::new();
        let mut close = |open: &mut Option<(f64, f64)>| {
            stretches.extend(open.take().filter(|(from, to)| to - from >= MIN_INSIDE_M));
        };
        for (ends, distances) in points.windows(2).zip(along.windows(2)) {
            let (&[a, b], &[start, end]) = (ends, distances) else {
                continue;
            };
            // A segment across the 180th meridian is not cut: no zone spans it.
            if !self.bounds.overlaps(Bounds::of(a, b)) || (a.lng() - b.lng()).abs() > 180.0 {
                close(&mut open);
                side = Some(false);
                continue;
            }
            cuts.clear();
            self.crossings(a, b, &mut cuts);
            if !cuts.is_empty() {
                side = None;
            }
            cuts.sort_by(f64::total_cmp);
            cuts.push(1.0);
            let mut from = 0.0;
            for &to in &cuts {
                if to <= from {
                    continue;
                }
                let inside =
                    side.unwrap_or_else(|| self.contains(a.lerp(b, f64::midpoint(from, to))));
                let (piece_start, piece_end) =
                    (start + (end - start) * from, start + (end - start) * to);
                if inside {
                    open = Some((open.map_or(piece_start, |(first, _)| first), piece_end));
                } else {
                    close(&mut open);
                }
                // The next piece is past a cut and has to be looked at again.
                side = (to >= 1.0 && cuts.len() == 1).then_some(inside);
                from = to;
            }
        }
        close(&mut open);
        stretches
    }

    fn edges(&self) -> impl Iterator<Item = (LatLng, LatLng)> + '_ {
        self.polygon
            .iter()
            .copied()
            .zip(self.polygon.iter().copied().cycle().skip(1))
    }

    /// The fractions of the segment `a` to `b` at which it meets the boundary.
    fn crossings(&self, a: LatLng, b: LatLng, cuts: &mut Vec<f64>) {
        let segment = Bounds::of(a, b);
        let (rx, ry) = (b.lng() - a.lng(), b.lat() - a.lat());
        for (c, d) in self.edges() {
            if !segment.overlaps(Bounds::of(c, d)) {
                continue;
            }
            let (sx, sy) = (d.lng() - c.lng(), d.lat() - c.lat());
            let cross = rx * sy - ry * sx;
            // A segment along an edge has no single crossing. The edges at its ends cut it.
            if cross == 0.0 {
                continue;
            }
            let (qx, qy) = (c.lng() - a.lng(), c.lat() - a.lat());
            let t = (qx * sy - qy * sx) / cross;
            let u = (qx * ry - qy * rx) / cross;
            if (0.0..=1.0).contains(&t) && (0.0..=1.0).contains(&u) {
                cuts.push(t);
            }
        }
    }

    /// Even and odd rule, on the plane of degrees the boundary is drawn on.
    fn contains(&self, point: LatLng) -> bool {
        self.edges().fold(false, |inside, (c, d)| {
            let spans = (c.lat() > point.lat()) != (d.lat() > point.lat());
            let east_of_point = || {
                let share = (point.lat() - c.lat()) / (d.lat() - c.lat());
                c.lng() + (d.lng() - c.lng()) * share > point.lng()
            };
            inside != (spans && east_of_point())
        })
    }
}

impl Bounds {
    const fn of(a: LatLng, b: LatLng) -> Self {
        Self {
            south: a.lat().min(b.lat()),
            west: a.lng().min(b.lng()),
            north: a.lat().max(b.lat()),
            east: a.lng().max(b.lng()),
        }
    }

    fn around(points: &[LatLng]) -> Option<Self> {
        let first = *points.first()?;
        Some(
            points
                .iter()
                .fold(Self::of(first, first), |bounds, &point| Self {
                    south: bounds.south.min(point.lat()),
                    west: bounds.west.min(point.lng()),
                    north: bounds.north.max(point.lat()),
                    east: bounds.east.max(point.lng()),
                }),
        )
    }

    fn overlaps(self, other: Self) -> bool {
        self.south <= other.north
            && other.south <= self.north
            && self.west <= other.east
            && other.west <= self.east
    }
}

/// One zone of the file, or nothing when any part of it cannot be relied on.
fn read_zone(zone: &Value) -> Option<Zone> {
    let text = |key: &str| zone.get(key).and_then(Value::as_str);
    let id = text("id").filter(|id| !id.is_empty() && id.chars().count() <= MAX_ID_CHARS)?;
    let name = clean_name(text("name")?)?;
    text("country")
        .filter(|code| code.len() == 2 && code.bytes().all(|b| b.is_ascii_uppercase()))?;
    text("source").filter(|source| !source.is_empty())?;
    let offset = zone
        .get("utc_offset_min")
        .and_then(Value::as_i64)
        .filter(|offset| UTC_OFFSETS.contains(offset))?;
    let valid = read_day(zone.get("valid_from")?)?..=read_day(zone.get("valid_until")?)?;
    if valid.is_empty() {
        return None;
    }

    let polygon: Vec<LatLng> = list(zone, "polygon", MAX_POLYGON_POINTS)?
        .iter()
        .map(|point| {
            let [lat, lng] = point.as_array()?.as_slice() else {
                return None;
            };
            LatLng::new(lat.as_f64()?, lng.as_f64()?).ok()
        })
        .collect::<Option<_>>()?;
    let bounds = Bounds::around(&polygon)?;
    // Wider than half the world is a polygon across the 180th meridian, which is not supported.
    if polygon.len() < 3 || bounds.east - bounds.west > 180.0 {
        return None;
    }

    let windows: Vec<Window> = list(zone, "windows", MAX_WINDOWS)?
        .iter()
        .map(read_window)
        .collect::<Option<_>>()?;
    if windows.is_empty() {
        return None;
    }

    let mut digits = [0_u16; 7];
    for (day, restricted) in zone.get("digits")?.as_object()? {
        let set = digits.get_mut(WEEKDAYS.iter().position(|name| name == day)?)?;
        for digit in restricted.as_array()? {
            *set |= 1 << digit.as_u64().filter(|&digit| digit <= 9)?;
        }
    }

    let mut off = Vec::new();
    for range in list(zone, "suspended", MAX_SUSPENSIONS)? {
        let days = read_day(range.get("from")?)?..=read_day(range.get("until")?)?;
        if days.is_empty() {
            return None;
        }
        off.push(days);
    }
    for holiday in list(zone, "holidays", MAX_HOLIDAYS)? {
        let day = read_day(holiday)?;
        off.push(day..=day);
    }
    let vehicles = match zone.get("vehicles") {
        None => None,
        Some(_) => Some(read_vehicles(zone)?),
    };

    Some(Zone {
        id: id.to_owned(),
        name,
        coarse: text("precision") == Some("coarse"),
        utc_offset_ms: offset * MINUTE_MS,
        valid,
        polygon,
        bounds,
        windows,
        digits,
        off,
        vehicles,
    })
}

/// The kinds a rule names. A name this reader does not know is passed over, so a list of only
/// such names holds for nobody: the rule was written for vehicles this app does not know.
fn read_vehicles(zone: &Value) -> Option<Vec<RestrictedVehicle>> {
    let mut kinds = Vec::new();
    for name in list(zone, "vehicles", MAX_VEHICLES)? {
        kinds.extend(RestrictedVehicle::named(name.as_str()?));
    }
    Some(kinds)
}

fn list<'a>(zone: &'a Value, key: &str, limit: usize) -> Option<&'a [Value]> {
    zone.get(key)?
        .as_array()
        .map(Vec::as_slice)
        .filter(|entries| entries.len() <= limit)
}

fn read_window(window: &Value) -> Option<Window> {
    let day = window.get("weekday")?.as_str()?;
    let minute = |key: &str| {
        window
            .get(key)
            .and_then(Value::as_u64)
            .and_then(|minute| u16::try_from(minute).ok())
            .filter(|&minute| minute <= MINUTES_PER_DAY)
    };
    let start_min = minute("start_min").filter(|&start| start < MINUTES_PER_DAY)?;
    let end_min = minute("end_min").filter(|&end| end != start_min)?;
    Some(Window {
        weekday: WEEKDAYS.iter().position(|name| *name == day)?,
        start_min,
        end_min: if end_min < start_min {
            end_min + MINUTES_PER_DAY
        } else {
            end_min
        },
    })
}

/// Monday is 0. The first day of 1970 was a Thursday.
fn weekday(day: i64) -> usize {
    usize::try_from((day + 3).rem_euclid(7)).unwrap_or_default()
}

/// A `YYYY-MM-DD` date as days since 1970-01-01.
fn read_day(value: &Value) -> Option<i64> {
    let mut parts = value.as_str()?.split('-');
    let mut number = |width: usize| {
        parts
            .next()
            .filter(|part| part.len() == width && part.bytes().all(|b| b.is_ascii_digit()))
            .and_then(|part| part.parse::<i64>().ok())
    };
    let (year, month, day) = (number(4)?, number(2)?, number(2)?);
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days_in_month = match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if leap => 29,
        2 => 28,
        _ => return None,
    };
    (parts.next().is_none() && (1..=days_in_month).contains(&day))
        .then(|| days_from_civil(year, month, day))
}

/// Howard Hinnant's algorithm. Years start in March here, so the leap day comes last.
const fn days_from_civil(year: i64, month: i64, day: i64) -> i64 {
    let year = if month <= 2 { year - 1 } else { year };
    let era = year.div_euclid(400);
    let year_of_era = year.rem_euclid(400);
    let day_of_year = (153 * ((month + 9) % 12) + 2) / 5 + day - 1;
    let day_of_era = year_of_era * 365 + year_of_era / 4 - year_of_era / 100 + day_of_year;
    era * 146_097 + day_of_era - 719_468
}

#[cfg(test)]
mod tests;
