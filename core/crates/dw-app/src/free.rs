//! A drive with no route: the positions, and what of the points around is ahead of the
//! vehicle. With no line to place them on, a point counts as ahead when it lies in a narrow
//! corridor in front of the vehicle, the way it is heading.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Seconds};
use dw_nav::{COURSE_STEP_M, Fix, NavConfig};
use dw_route::{ClosedRoad, HAZARD_REACH_M, LocalTime, RoadPoints};

use crate::alerts::{
    BUMP_RUN_M, CameraAhead, CameraKind, CameraRule, HazardAhead, HazardKind, PASSED_M,
    SAME_BUMP_M, SAME_PLACE_M, WARN_RANGE_M, WARN_SECONDS, ZONE_WARN_M,
};
use crate::flood_around::{FLOOD_RUN_M, FloodsAround, SAME_FLOOD_M};
use crate::road_here::RoadHere;
use crate::view::{DriveView, RoadLimit, TripSummary};

/// How far to the side of the way ahead a camera may stand. Tighter than along a route: with
/// no line to follow, a camera farther out is as likely to watch the next street.
const CAMERA_SIDE_M: f64 = 20.0;
/// A point this close ahead is being passed, not coming.
pub(crate) const BEHIND_M: f64 = 5.0;
/// A point behind the vehicle and this far from it is forgotten, so that coming back to it
/// tells of it again. Closer, a wandering heading must not tell of it twice.
const FORGET_BEHIND_M: f64 = 300.0;
/// A point this far away is forgotten whichever way the vehicle heads. Farther than any
/// notice is given from.
const FORGET_FAR_M: f64 = 2_500.0;
/// A point told of leaves the screen once it is this much farther than the notice given.
const SHOWN_SLACK_M: f64 = 200.0;
/// And once the vehicle has turned away: this far to the side, and more to the side than ahead.
const TURNED_AWAY_M: f64 = 60.0;
/// The points of the area are read again once the vehicle is this far from where they were
/// last read for. Far less than the area read, so what is ahead is always in it.
const READ_AGAIN_M: f64 = 1_000.0;
/// How many points told of are remembered. A drive past more than this within reach forgets
/// the oldest.
const MAX_TOLD: usize = 64;
/// How far to the side of the way ahead a closed road may begin: close by, as a road beside this
/// one is not it, and farther off a little more, as few roads are straight.
const CLOSED_SIDE_M: (f64, f64) = (12.0, 25.0);
const CLOSED_SIDE_SHARE: f64 = 0.1;
/// A road that goes on this near to the way driven is driven on. One across it is only crossed.
const ONWARDS_DEG: f64 = 45.0;
/// A closed road told of is told of again once the vehicle was this far from it.
const CLOSED_AGAIN_M: f64 = 500.0;
/// Under the meters of a degree of latitude, so a box in degrees is never too small.
const METERS_PER_DEGREE: f64 = 111_000.0;
const BOX_SLACK: f64 = 1.02;

fn seconds_of(millis: u64) -> f64 {
    #[expect(
        clippy::cast_precision_loss,
        reason = "the times of a drive are far below 2^53 ms"
    )]
    let seconds = millis as f64 / 1_000.0;
    seconds
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Thing {
    Camera(CameraKind),
    Hazard(HazardKind),
}

const CLOSED: Thing = Thing::Hazard(HazardKind::ClosedRoad);
const FLOOD: Thing = Thing::Hazard(HazardKind::Flood);

/// How far to the side of the way ahead a road may be, that far off, to be the one driven.
fn road_side(along: f64) -> f64 {
    let (least, most) = CLOSED_SIDE_M;
    (along * CLOSED_SIDE_SHARE).clamp(least, most)
}

/// A street is many roads of the map with one name. One with no name is only itself.
#[derive(Debug, Clone, PartialEq, Eq)]
enum RoadKey {
    Named(String),
    Way(u64),
}

impl RoadKey {
    fn of(road: &ClosedRoad) -> Self {
        let name = road.name.clone();
        name.map_or(Self::Way(road.id), Self::Named)
    }

    fn is_of(&self, road: &ClosedRoad) -> bool {
        match self {
            Self::Named(name) => road.name.as_ref() == Some(name),
            Self::Way(id) => road.name.is_none() && road.id == *id,
        }
    }
}

impl Thing {
    const fn side_reach(self) -> f64 {
        match self {
            Self::Camera(_) => CAMERA_SIDE_M,
            Self::Hazard(_) => HAZARD_REACH_M,
        }
    }

    /// Points of one kind closer than this are one place to the driver.
    const fn same_place(self) -> f64 {
        match self {
            Self::Camera(_) => SAME_PLACE_M,
            Self::Hazard(HazardKind::Flood) => SAME_FLOOD_M,
            Self::Hazard(_) => SAME_BUMP_M,
        }
    }

    fn warn_distance(self, speed: Kph, rule: CameraRule) -> f64 {
        match self {
            Self::Camera(_) if rule == CameraRule::Zone => ZONE_WARN_M,
            Self::Camera(_) => {
                let (least, most) = WARN_RANGE_M;
                (speed.meters_per_second() * WARN_SECONDS).clamp(least, most)
            }
            Self::Hazard(kind) => kind.warn_distance(speed),
        }
    }
}

#[derive(Debug, Clone, Copy)]
struct Point {
    thing: Thing,
    at: LatLng,
    limit_kph: Option<u16>,
    /// The way of the map and the direction along it, of a closed road.
    road: Option<(u64, bool)>,
}

/// A point told of, and whether a sentence was said for it.
#[derive(Debug, Clone, Copy)]
struct Told {
    thing: Thing,
    at: LatLng,
    spoken: bool,
}

/// A point to tell the driver of now.
#[derive(Debug, Clone, Copy)]
pub struct Alert {
    pub thing: Thing,
    pub at: LatLng,
    /// False for a bump or a place that floods of a run already spoken of.
    pub spoken: bool,
}

/// Where a point is, seen from the vehicle.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Offset {
    pub(crate) distance: f64,
    pub(crate) along: f64,
    pub(crate) side: f64,
}

impl Offset {
    pub(crate) fn of(from: LatLng, heading: Bearing, to: LatLng) -> Self {
        let distance = from.distance_to(to).get();
        let turn = (from.bearing_to(to).degrees() - heading.degrees()).to_radians();
        Self {
            distance,
            along: distance * turn.cos(),
            side: (distance * turn.sin()).abs(),
        }
    }
}

/// Whether `at` can be within `reach_m` of `from`: a box around it, a little wider than the
/// distance, that no point inside the reach falls out of.
pub(crate) fn in_box(from: LatLng, at: LatLng, reach_m: f64) -> bool {
    let reach_deg = reach_m * BOX_SLACK / METERS_PER_DEGREE;
    let north = (at.lat() - from.lat()).abs();
    if north > reach_deg {
        return false;
    }
    // A degree of longitude is shortest at the latitude farthest from the equator.
    let poleward = (from.lat().abs() + reach_deg).min(90.0);
    from.lng_to(at).abs() * poleward.to_radians().cos() <= reach_deg
}

/// A drive with no route under way.
#[derive(Debug, Default)]
pub struct FreeDrive {
    points: Arc<RoadPoints>,
    /// Where the vehicle was when those points were read.
    read_at: Option<LatLng>,
    last: Option<Fix>,
    /// The vehicle was followed from the position before: nothing hid where it went since.
    followed: bool,
    /// Where the step that `over_ground` is measured over began.
    step_from: Option<LatLng>,
    /// The way the positions themselves went over the last whole step.
    over_ground: Option<Bearing>,
    /// The way the vehicle moves. None standing still and before the positions say it: nothing
    /// new is told then.
    heading: Option<Bearing>,
    /// The last way it was seen to move, for the screen to point the vehicle.
    course: Option<Bearing>,
    /// The points in the corridor at the position before. One is told of only when two
    /// positions in a row agree, so a swerve or a bend does not reach into the next street.
    seen: Vec<(Thing, LatLng)>,
    told: Vec<Told>,
    /// The roads around that close at some hours, and where they were read for.
    closed: Arc<Vec<ClosedRoad>>,
    closed_at: Option<LatLng>,
    /// The closed roads told of, and where the vehicle was when each was last ahead.
    told_closed: Vec<(RoadKey, LatLng)>,
    /// What floods around, while it rains hard there, and where it was read for.
    floods: Arc<FloodsAround>,
    floods_at: Option<LatLng>,
    /// How far the drive had gone, and where it was, when one of them was last said.
    flood_said: Option<(f64, LatLng)>,
    camera: Option<Point>,
    hazard: Option<Point>,
    /// The road it is on, for its limit.
    pub road: RoadHere,
    first_ms: Option<u64>,
    last_ms: u64,
    driven_m: f64,
    top_mps: f64,
}

impl FreeDrive {
    /// New points of the area around. What was told of is remembered by place, so the same
    /// points read again are not told again.
    pub fn set_points(&mut self, points: Arc<RoadPoints>, at: LatLng) {
        self.points = points;
        self.read_at = Some(at);
    }

    /// The roads of the area that close at some hours. Those told of are remembered by name.
    pub fn set_closed(&mut self, roads: Arc<Vec<ClosedRoad>>, at: LatLng) {
        self.closed = roads;
        self.closed_at = Some(at);
    }

    /// The places around that flood while it rains hard there, none when it does not.
    pub fn set_floods(&mut self, floods: Arc<FloodsAround>, at: Option<LatLng>) {
        // Of one no longer among them there is nothing to show.
        self.hazard = (self.hazard).filter(|shown| shown.thing != FLOOD || floods.has(shown.at));
        self.floods = floods;
        self.floods_at = at;
    }

    /// Where the places that flood have to be looked for, as [`Self::points_due`].
    pub fn floods_due(&self) -> Option<LatLng> {
        self.away_from(self.floods_at)
    }

    /// Where the closed roads of the area have to be read for, as [`Self::points_due`].
    pub fn closed_due(&self) -> Option<LatLng> {
        self.away_from(self.closed_at)
    }

    /// Where the points of the area have to be read for, when they are missing or the
    /// vehicle has moved on from where they were.
    pub fn points_due(&self) -> Option<LatLng> {
        self.away_from(self.read_at)
    }

    fn away_from(&self, read_at: Option<LatLng>) -> Option<LatLng> {
        let position = self.position()?;
        let near = read_at.is_some_and(|at| at.distance_to(position).get() < READ_AGAIN_M);
        (!near).then_some(position)
    }

    /// Takes a position already judged accurate enough.
    pub fn moved(&mut self, fix: &Fix, now_ms: u64, config: &NavConfig) {
        let fastest = config.max_speed_mps;
        let speed = fix.speed.map_or(0.0, Kph::meters_per_second);
        let moving = speed >= config.min_heading_speed_mps;
        if let Some(last) = self.last.filter(|_| moving && self.followed) {
            let step = last.position.distance_to(fix.position).get();
            let seconds = seconds_of(fix.time_ms.saturating_sub(last.time_ms));
            // A step no vehicle makes is the receiver jumping, not distance driven.
            if step <= fastest.mul_add(seconds, fix.accuracy.get()) {
                self.driven_m += step;
            }
        }
        if speed <= fastest {
            self.top_mps = self.top_mps.max(speed);
        }
        self.track_ground(fix.position, moving);
        // Some receivers report north when they have no heading, and only the positions tell on
        // them: until these say which way the vehicle goes, its heading is good for drawing only.
        self.heading = self.over_ground.filter(|_| moving).map(|way| {
            fix.bearing
                .filter(|heading| heading.difference(way) <= config.heading_course_degrees)
                .unwrap_or(way)
        });
        if let Some(heading) = self.heading {
            self.road.moved(fix.position, heading);
        }
        self.course = self
            .heading
            .or_else(|| fix.bearing.filter(|_| moving))
            .or(self.course);
        self.first_ms.get_or_insert(now_ms);
        self.last_ms = now_ms;
        self.last = Some(*fix);
        self.followed = true;
    }

    fn track_ground(&mut self, position: LatLng, moving: bool) {
        if !moving {
            // A step begun before a queue would give the way across the queue.
            self.step_from = Some(position);
            return;
        }
        let from = *self.step_from.get_or_insert(position);
        if from.distance_to(position).get() >= COURSE_STEP_M {
            self.step_from = Some(position);
            self.over_ground = Some(from.bearing_to(position));
        }
    }

    /// The vehicle is not followed for a while: the signal went or the drive was paused.
    pub fn lose_sight(&mut self) {
        self.followed = false;
        self.heading = None;
        self.step_from = None;
        self.over_ground = None;
        self.seen.clear();
        self.road = RoadHere::default();
    }

    /// The limit of the road the vehicle is on.
    pub fn road_limit(&self, estimates: bool) -> Option<RoadLimit> {
        self.road.limit(self.position()?, estimates)
    }

    /// The speed at the last position, while it is still followed.
    pub fn speed(&self) -> Option<Kph> {
        self.last.filter(|_| self.followed)?.speed
    }

    /// The way the vehicle moves, once known.
    pub fn course(&self) -> Option<Bearing> {
        self.course
    }

    pub fn position(&self) -> Option<LatLng> {
        self.last.map(|fix| fix.position)
    }

    /// What has come near enough ahead to be told of at this position: at most one camera
    /// and one hazard. `wanted` says what the driver asked to be told of. What is not wanted
    /// is not marked as told. With no `hour` no road is known to be closed.
    pub fn look(
        &mut self,
        wanted: impl Fn(Thing) -> bool,
        hour: Option<LocalTime>,
    ) -> [Option<Alert>; 2] {
        // Also of one standing still before it, for which nothing new is looked for.
        self.hazard = self.hazard.filter(|shown| {
            let is_closed = |road: &ClosedRoad| hour.is_some_and(|hour| road.is_closed(hour));
            let is_shown = |road: &ClosedRoad| shown.road == Some((road.id, road.back));
            match shown.thing {
                CLOSED => {
                    wanted(CLOSED)
                        && (self.closed.iter()).any(|road| is_shown(road) && is_closed(road))
                }
                // Once the rain is over there is nothing to show.
                FLOOD => wanted(FLOOD) && !self.floods.is_empty(),
                _ => true,
            }
        });
        let (Some(fix), Some(heading)) = (self.last, self.heading) else {
            self.seen.clear();
            return [None, None];
        };
        let speed = fix.speed.unwrap_or(Kph::ZERO);
        let rule = CameraRule::of(&self.points.countries);
        self.forget(fix.position, heading);
        self.drop_shown(fix.position, heading, speed, rule);

        let mut ahead: Vec<(Point, f64)> = self
            .all_points(rule)
            .filter(|point| wanted(point.thing))
            .filter_map(|point| {
                let reach = point.thing.warn_distance(speed, rule);
                // Most points of an area are far off: told apart with no trigonometry each.
                if !in_box(fix.position, point.at, reach) {
                    return None;
                }
                let offset = Offset::of(fix.position, heading, point.at);
                let near = offset.along > BEHIND_M
                    && offset.side <= point.thing.side_reach()
                    && offset.distance <= reach
                    && !self.watches_the_other_way(&point, heading);
                near.then_some((point, offset.distance))
            })
            .collect();
        if let Some(hour) = hour.filter(|_| wanted(CLOSED)) {
            ahead.extend(self.closed_ahead(fix.position, heading, speed, hour));
        }
        if wanted(FLOOD) {
            ahead.extend(self.flood_ahead(fix.position, heading, speed));
        }

        let next = |camera: bool| {
            ahead
                .iter()
                .filter(|(point, _)| matches!(point.thing, Thing::Camera(_)) == camera)
                .filter(|(point, _)| self.was_seen(point))
                .filter(|(point, _)| !self.was_told(point))
                .min_by(|one, other| {
                    // A road that cannot be driven matters more than a bump before it.
                    let open = |point: &Point| point.thing != CLOSED;
                    (open(&one.0).cmp(&open(&other.0))).then(one.1.total_cmp(&other.1))
                })
                .copied()
        };
        let chosen = [next(true), next(false)];
        self.seen = ahead
            .iter()
            .map(|(point, _)| (point.thing, point.at))
            .collect();
        chosen.map(|found| found.map(|(point, _)| self.tell(point)))
    }

    /// The places ahead where the way driven goes on along a road closed at `hour`, of the roads
    /// not told of yet.
    fn closed_ahead(
        &mut self,
        from: LatLng,
        heading: Bearing,
        speed: Kph,
        now: LocalTime,
    ) -> Vec<(Point, f64)> {
        // Once open it is forgotten, so that the next time it closes is told of.
        self.told_closed.retain(|(told, at)| {
            at.distance_to(from).get() <= CLOSED_AGAIN_M
                && (self.closed.iter()).any(|road| told.is_of(road) && road.is_closed(now))
        });
        // A short road has one point, which has to be news again too.
        self.told.retain(|told| {
            let is_there = |road: &ClosedRoad| road.points.iter().any(|point| point.at == told.at);
            told.thing != CLOSED
                || !(self.closed.iter()).any(|road| !road.is_closed(now) && is_there(road))
        });
        let reach = CLOSED.warn_distance(speed, CameraRule::Silent);
        let mut found = Vec::new();
        for road in self.closed.iter() {
            let mut ahead = road
                .points
                .iter()
                .filter(|point| in_box(from, point.at, reach))
                .filter(|point| point.onwards.difference(heading) <= ONWARDS_DEG)
                .filter_map(|point| {
                    let offset = Offset::of(from, heading, point.at);
                    let side = road_side(offset.along);
                    let near = offset.along > BEHIND_M && offset.distance <= reach;
                    let point = Point {
                        thing: CLOSED,
                        at: point.at,
                        limit_kph: None,
                        road: Some((road.id, road.back)),
                    };
                    (near && offset.side <= side).then_some((point, offset.distance))
                })
                .peekable();
            if ahead.peek().is_none() || !road.is_closed(now) {
                continue;
            }
            // A street is many roads of the map: the next of them is no news.
            match self
                .told_closed
                .iter_mut()
                .find(|(told, _)| told.is_of(road))
            {
                Some((_, at)) => *at = from,
                None => found.extend(ahead),
            }
        }
        found
    }

    /// The first of each run of places ahead that flood. One goes on past what is seen of it now, so
    /// what was told of it moves on with the vehicle: the rest of it is no news.
    fn flood_ahead(&mut self, from: LatLng, heading: Bearing, speed: Kph) -> Vec<(Point, f64)> {
        let reach = FLOOD.warn_distance(speed, CameraRule::Silent);
        let plain = |at: LatLng| Point {
            thing: FLOOD,
            at,
            limit_kph: None,
            road: None,
        };
        let mut found = Vec::new();
        for run in self.floods.ahead(from, heading, reach) {
            let told = self.told.iter_mut().find(|told| {
                told.thing == FLOOD
                    && (run.iter()).any(|(at, _)| told.at.distance_to(*at).get() <= SAME_FLOOD_M)
            });
            let Some(&(first, distance)) = run.first() else {
                continue;
            };
            match told {
                Some(told) => told.at = first,
                None => found.push((plain(first), distance)),
            }
        }
        found
    }

    /// Whether the point was ahead at the position before too. Where the way ahead enters an area
    /// is measured anew each time.
    fn was_seen(&self, point: &Point) -> bool {
        self.seen.iter().any(|&(thing, at)| {
            thing == point.thing
                && (at == point.at
                    || (thing == FLOOD && at.distance_to(point.at).get() <= SAME_FLOOD_M))
        })
    }

    fn watches_the_other_way(&self, point: &Point, heading: Bearing) -> bool {
        matches!(point.thing, Thing::Camera(_))
            && self
                .points
                .watched_way(point.at)
                .is_some_and(|way| RoadPoints::looks_the_other_way(way, heading))
    }

    /// The sentence for an alert could not be said now, so the next of its run is spoken of.
    pub fn unsaid(&mut self, at: LatLng) {
        for told in &mut self.told {
            if told.at == at {
                told.spoken = false;
                if told.thing == FLOOD {
                    self.flood_said = None;
                }
            }
        }
    }

    fn tell(&mut self, point: Point) -> Alert {
        // One is said for a run of them.
        let spoken = match point.thing {
            Thing::Hazard(HazardKind::SpeedBump) => !self.told.iter().any(|told| {
                told.thing == point.thing
                    && told.spoken
                    && told.at.distance_to(point.at).get() <= BUMP_RUN_M
            }),
            FLOOD => {
                let here = self.position().unwrap_or(point.at);
                // What is driven while paused or with no signal is not counted, only seen on the map.
                let apart = !self.flood_said.is_some_and(|(driven, at)| {
                    self.driven_m - driven <= FLOOD_RUN_M
                        && at.distance_to(here).get() <= FLOOD_RUN_M
                });
                if apart {
                    self.flood_said = Some((self.driven_m, here));
                }
                apart
            }
            _ => true,
        };
        if self.told.len() >= MAX_TOLD {
            self.told.remove(0);
        }
        if point.thing == CLOSED {
            let from = self.position().unwrap_or(point.at);
            let road = self
                .closed
                .iter()
                .find(|road| point.road == Some((road.id, road.back)));
            self.told_closed
                .extend(road.map(|road| (RoadKey::of(road), from)));
        }
        self.told.push(Told {
            thing: point.thing,
            at: point.at,
            spoken,
        });
        match point.thing {
            Thing::Camera(_) => self.camera = Some(point),
            Thing::Hazard(_) => self.hazard = Some(point),
        }
        Alert {
            thing: point.thing,
            at: point.at,
            spoken,
        }
    }

    fn was_told(&self, point: &Point) -> bool {
        self.told.iter().any(|told| {
            told.thing == point.thing
                && told.at.distance_to(point.at).get() <= point.thing.same_place()
        })
    }

    fn all_points(&self, rule: CameraRule) -> impl Iterator<Item = Point> + '_ {
        let warned = rule != CameraRule::Silent;
        let cameras = self.points.cameras.iter().filter(move |_| warned);
        let red_lights = self.points.red_lights.iter().filter(move |_| warned);
        let plain = |thing, at: &LatLng| Point {
            thing,
            at: *at,
            limit_kph: None,
            road: None,
        };
        cameras
            .map(|camera| Point {
                thing: Thing::Camera(CameraKind::Speed),
                at: camera.position,
                limit_kph: camera.limit_kph,
                road: None,
            })
            .chain(red_lights.map(move |at| plain(Thing::Camera(CameraKind::RedLight), at)))
            .chain(
                self.points
                    .bumps
                    .iter()
                    .map(move |at| plain(Thing::Hazard(HazardKind::SpeedBump), at)),
            )
            .chain(
                self.points
                    .crossings
                    .iter()
                    .map(move |at| plain(Thing::Hazard(HazardKind::LevelCrossing), at)),
            )
    }

    fn forget(&mut self, from: LatLng, heading: Bearing) {
        self.told.retain(|told| {
            let offset = Offset::of(from, heading, told.at);
            let left_behind = offset.along < -PASSED_M && offset.distance > FORGET_BEHIND_M;
            !left_behind && offset.distance <= FORGET_FAR_M
        });
    }

    fn drop_shown(&mut self, from: LatLng, heading: Bearing, speed: Kph, rule: CameraRule) {
        let still = |point: &Point| {
            let offset = Offset::of(from, heading, point.at);
            let turned = offset.side > TURNED_AWAY_M && offset.side > offset.along;
            let far = point.thing.warn_distance(speed, rule) + SHOWN_SLACK_M;
            offset.along > -PASSED_M && !turned && offset.distance <= far
        };
        self.camera = self.camera.filter(still);
        self.hazard = self.hazard.filter(still);
    }

    fn distance_to(&self, point: &Point) -> Meters {
        self.last
            .map_or(Meters::ZERO, |fix| fix.position.distance_to(point.at))
    }

    /// The camera the driver was told of and has not passed yet.
    pub fn camera_ahead(&self) -> Option<CameraAhead> {
        let point = self.camera?;
        let Thing::Camera(kind) = point.thing else {
            return None;
        };
        let rule = CameraRule::of(&self.points.countries);
        if rule == CameraRule::Silent {
            // The points read since the driver was told of it are of another country too.
            return None;
        }
        let exact = rule == CameraRule::Exact;
        Some(CameraAhead {
            near: false,
            kind,
            distance: exact.then(|| self.distance_to(&point)),
            limit_kph: point.limit_kph.filter(|_| exact),
            enforced_kph: point.limit_kph,
        })
    }

    fn hazard_ahead(&self) -> Option<HazardAhead> {
        let point = self.hazard?;
        let Thing::Hazard(kind) = point.thing else {
            return None;
        };
        Some(HazardAhead {
            kind,
            distance: self.distance_to(&point),
            length: None,
        })
    }

    /// What the driving screen shows: the vehicle where it is, its speed and what is ahead.
    /// Nothing before the first position.
    pub fn view(&self, speeding: bool, followed: bool) -> Option<DriveView> {
        let fix = self.last?;
        Some(DriveView {
            position: fix.position,
            bearing: self.course.unwrap_or_else(|| Bearing::new(0.0)),
            speed: fix.speed.unwrap_or(Kph::ZERO),
            remaining: Meters::ZERO,
            time_left: None,
            next: None,
            off_route: false,
            off_route_by: None,
            speeding,
            stops_left: 0,
            confident: followed,
            turn_toward: None,
            camera: self.camera_ahead(),
            hazard: self.hazard_ahead(),
            zone: None,
            road_limit: None,
            low_emission: None,
            school: None,
            toll: None,
            carpool: None,
            sun_glare: false,
            in_tunnel: false,
            sign_style: None,
            ahead: None,
        })
    }

    pub fn summary(&self, over_limit: Seconds) -> TripSummary {
        let millis = self
            .first_ms
            .map_or(0, |first| self.last_ms.saturating_sub(first));
        let seconds = seconds_of(millis);
        let average_mps = if seconds > 0.0 {
            self.driven_m / seconds
        } else {
            0.0
        };
        TripSummary {
            distance: Meters::new(self.driven_m),
            duration: Seconds::new(seconds),
            average_speed: Kph::from_meters_per_second(average_mps),
            top_speed: Kph::from_meters_per_second(self.top_mps),
            over_limit,
            arrived: false,
            arrived_at: None,
        }
    }
}

#[cfg(test)]
mod box_tests {
    use super::*;

    #[test]
    fn the_box_keeps_every_point_within_reach() {
        for lat in [-89.99, -70.0, -23.5, 0.0, 45.0, 69.6, 89.99] {
            for lng in [-179.999, 0.0, 179.999] {
                let from = LatLng::new(lat, lng).unwrap();
                for reach in [15.0, 100.0, 700.0, 2_500.0] {
                    for degrees in 0..360 {
                        let way = Bearing::new(f64::from(degrees));
                        let at = from.destination(way, Meters::new(reach * 0.9999));
                        assert!(in_box(from, at, reach), "{lat} {lng} {reach} {degrees}");
                    }
                }
            }
        }
    }

    #[test]
    fn the_box_leaves_out_what_is_plainly_far() {
        let from = LatLng::new(48.8606, 2.3376).unwrap();
        for degrees in 0..360 {
            let at = from.destination(Bearing::new(f64::from(degrees)), Meters::new(2_000.0));
            assert!(!in_box(from, at, 500.0), "{degrees}");
        }
    }
}
