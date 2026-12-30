//! What is beside the road on the way: speed and red light cameras, speed bumps and level
//! crossings. Which one is next, when the driver is told, and what the law of the country
//! lets the app say of a camera.

use dw_geo::{Bearing, Kph, LatLng, Meters, Nearby};
use dw_route::{Camera, HAZARD_REACH_M, NEAR_CAMERA_M, RoadPoints, Route, SurfaceKind, ZoneGate};
use dw_voice::Status;

/// A camera farther than this from the route line is on another road.
pub(crate) const BESIDE_ROUTE_M: f64 = 30.0;
/// Cameras closer together than this along the route are one place to the driver.
pub(crate) const SAME_PLACE_M: f64 = 80.0;
/// The driver is told this many seconds of driving before the camera,
pub(crate) const WARN_SECONDS: f64 = 20.0;
/// but never closer than this, nor farther than that.
pub(crate) const WARN_RANGE_M: (f64, f64) = (300.0, 1_000.0);
/// A stretch where speed is checked is told of from this far: the law that asks for
/// stretches asks for long ones.
pub(crate) const ZONE_WARN_M: f64 = 2_000.0;
/// This far past a camera it is behind the driver, whatever the position's error.
pub(crate) const PASSED_M: f64 = 20.0;

/// A point this far behind the driver is not told of as ahead. The position's error is why
/// it is not zero.
const BEHIND_M: f64 = 5.0;
/// A route that comes within reach of a point again this much farther along its line passes
/// it again, as on the way back along the same street.
const NEW_PASS_M: f64 = 150.0;
/// A point told of in the list before is the same point in a new list when it is this close
/// along the route.
const SAME_SPOT_M: f64 = 1.0;
/// Bumps closer together than this are one bump mapped twice. The next one of a street is
/// farther, and the screen shows it on its own.
pub(crate) const SAME_BUMP_M: f64 = 10.0;
/// A bump this close after the one before is part of the same run, which is spoken of once.
pub(crate) const BUMP_RUN_M: f64 = 200.0;
/// Slowing for a bump takes a moment, so less notice is given than of a camera: this many
/// seconds of driving, within this range.
const BUMP_WARN: (f64, (f64, f64)) = (8.0, (60.0, 200.0));
/// A crossing may mean a full stop: more notice than of a bump.
const CROSSING_WARN: (f64, (f64, f64)) = (12.0, (150.0, 400.0));
/// Gravel or cobbles are met at a much lower speed than a paved road is driven at: the notice
/// of a crossing, enough to slow down in.
const ROUGH_WARN: (f64, (f64, f64)) = (12.0, (150.0, 400.0));
/// Before a closed road there is another way to be chosen, and a lane to be reached for it.
const CLOSED_WARN: (f64, (f64, f64)) = (20.0, (200.0, 500.0));

/// There may be another way to take, and it rains: more notice than of any other.
const FLOOD_WARN: (f64, (f64, f64)) = (30.0, (300.0, 1_000.0));

/// What may be said about speed cameras, by the law of where the route runs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub(crate) enum CameraRule {
    /// The camera is shown and its distance is said.
    Exact,
    /// Only a stretch where speed is checked may be named, not the place of the camera.
    Zone,
    /// The driver may not be warned at all.
    Silent,
}

/// Countries whose law forbids warning the driver of speed cameras: Germany (`StVO` §23 1c)
/// and Switzerland.
const SILENT_IN: [&str; 2] = ["DE", "CH"];
/// Countries where only a stretch may be named, not the place of the camera: France.
const ZONE_IN: [&str; 1] = ["FR"];

impl CameraRule {
    /// The strictest rule among the countries a route touches. A route with no country known
    /// is treated as any other place.
    #[must_use]
    pub(crate) fn of(countries: &[String]) -> Self {
        let any = |list: &[&str]| countries.iter().any(|code| list.contains(&code.as_str()));
        if any(&SILENT_IN) {
            Self::Silent
        } else if any(&ZONE_IN) {
            Self::Zone
        } else {
            Self::Exact
        }
    }
}

/// The cameras that may be drawn on the map: none where their place may not be shown.
#[must_use]
pub fn shown_cameras(points: &RoadPoints) -> &[Camera] {
    match CameraRule::of(&points.countries) {
        CameraRule::Exact => &points.cameras,
        CameraRule::Zone | CameraRule::Silent => &[],
    }
}

/// The red light cameras that may be drawn on the map, under the same law as speed cameras.
#[must_use]
pub fn shown_red_lights(points: &RoadPoints) -> &[LatLng] {
    match CameraRule::of(&points.countries) {
        CameraRule::Exact => &points.red_lights,
        CameraRule::Zone | CameraRule::Silent => &[],
    }
}

/// The ends of average speed zones that may be drawn on the map, under the same law.
pub fn shown_zone_gates(points: &RoadPoints) -> impl Iterator<Item = &ZoneGate> {
    let shown = CameraRule::of(&points.countries) == CameraRule::Exact;
    let gates = points.zone_starts.iter().chain(&points.zone_ends);
    gates.filter(move |_| shown)
}

/// What a camera watches.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum CameraKind {
    Speed,
    RedLight,
}

/// The camera coming up, for the screen.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CameraAhead {
    pub kind: CameraKind,
    /// How far it is along the route. Absent where only a stretch may be named.
    pub distance: Option<Meters>,
    /// The speed it enforces, in km/h, when the map says it and the place may be shown.
    pub limit_kph: Option<u16>,
    /// It stands near the route, not on it: it may watch another road, so it is worded as
    /// near and names no speed.
    pub near: bool,
    /// The speed it enforces, also where that may not be shown: only to tell whether the
    /// driver is over it.
    pub(crate) enforced_kph: Option<u16>,
}

/// A thing on the road itself to slow down for.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum HazardKind {
    SpeedBump,
    LevelCrossing,
    /// Where a stretch of dirt or gravel begins.
    Unpaved,
    /// Where a stretch of cobbles or setts begins.
    RoughPaving,
    /// Where the road ahead is closed to cars at this hour.
    ClosedRoad,
    /// Where a stretch begins that floods, while it rains hard there.
    Flood,
}

impl HazardKind {
    pub(crate) const fn of(surface: SurfaceKind) -> Self {
        match surface {
            SurfaceKind::Unpaved => Self::Unpaved,
            SurfaceKind::RoughPaving => Self::RoughPaving,
        }
    }

    /// What is said of it.
    pub(crate) const fn status(self) -> Status {
        match self {
            Self::SpeedBump => Status::SpeedBump,
            Self::LevelCrossing => Status::LevelCrossing,
            Self::Unpaved => Status::Unpaved,
            Self::RoughPaving => Status::RoughPaving,
            Self::ClosedRoad => Status::ClosedRoad,
            Self::Flood => Status::FloodProne,
        }
    }

    pub(crate) fn warn_distance(self, speed: Kph) -> f64 {
        let (seconds, (least, most)) = match self {
            Self::SpeedBump => BUMP_WARN,
            Self::LevelCrossing => CROSSING_WARN,
            Self::Unpaved | Self::RoughPaving => ROUGH_WARN,
            Self::ClosedRoad => CLOSED_WARN,
            Self::Flood => FLOOD_WARN,
        };
        (speed.get() / 3.6 * seconds).clamp(least, most)
    }
}

/// Which of the things on the road ahead is the one to warn of, wherever the trip is shown.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FirstAhead {
    Camera,
    Hazard,
    /// A mark of the driver's own.
    Own,
}

/// Where a camera ahead is, as far as it may be told.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CameraPlace {
    pub distance: Option<Meters>,
    /// It stands near the route, not on it.
    pub near: bool,
}

/// What comes first on the road is told first. A camera hides what is not nearer than it, unless
/// it is only near the route or has no distance: a stretch where speed is checked may last long.
#[must_use]
pub fn first_ahead(
    camera: Option<CameraPlace>,
    hazard: Option<Meters>,
    own: Option<Meters>,
) -> Option<FirstAhead> {
    let far = f64::INFINITY;
    let camera_m = camera
        .filter(|camera| !camera.near)
        .and_then(|camera| camera.distance)
        .map_or(far, Meters::get);
    let hazard_m = hazard.map_or(far, Meters::get);
    let own_m = own.map_or(far, Meters::get);
    if hazard.is_some() && hazard_m < camera_m && hazard_m <= own_m {
        Some(FirstAhead::Hazard)
    } else if own.is_some() && own_m < camera_m {
        Some(FirstAhead::Own)
    } else {
        camera.map(|_| FirstAhead::Camera)
    }
}

/// The bump, crossing or rough stretch coming up, for the screen.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HazardAhead {
    pub kind: HazardKind,
    /// How far it is along the route.
    pub distance: Meters,
    /// How long a rough stretch goes on. None for what is one place.
    pub length: Option<Meters>,
}

/// A bump or crossing to tell the driver of now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct HazardAlert {
    pub(crate) kind: HazardKind,
    /// False for a bump of a run already spoken of.
    pub(crate) spoken: bool,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Spot {
    along: f64,
    limit_kph: Option<u16>,
}

/// The points of one kind, in the order they are met.
#[derive(Debug, Clone, PartialEq, Default)]
struct Queue {
    spots: Vec<Spot>,
    /// The first point not yet behind the driver.
    next: usize,
    /// Whether the driver was told of that one.
    told: bool,
    /// This far past a point it is behind the driver.
    retire_m: f64,
    /// Where the point is that the driver was told of in the list this one took the place of.
    carried: Option<f64>,
}

impl Queue {
    /// Keeps what is within `beside_m` of the line. Points closer together than
    /// `same_place_m` along it are one. A pass the other way from the one `watched` says a
    /// point looks is left out.
    fn on_route(
        route: &Route,
        found: impl Iterator<Item = (LatLng, Option<u16>)>,
        beside_m: f64,
        same_place_m: f64,
        retire_m: f64,
        watched: impl Fn(LatLng) -> Option<Bearing>,
    ) -> Self {
        // The index of the route answers for the segments near a point, where a search of
        // the whole line for each of thousands of points is felt on a long route.
        let mut nearby = Nearby::default();
        let mut spots: Vec<Spot> = Vec::new();
        for (position, limit_kph) in found {
            route.within(position, Meters::new(beside_m), &mut nearby);
            if nearby.hits.is_empty() {
                continue;
            }
            let way = watched(position);
            let mut keep = |along: f64| {
                let other = way.is_some_and(|way| {
                    let heading = route.line().bearing_at(Meters::new(along));
                    RoadPoints::looks_the_other_way(way, heading)
                });
                if !other {
                    spots.push(Spot { along, limit_kph });
                }
            };
            // One spot for each pass of the route by the point: the closest of each.
            let mut pass: Option<(f64, f64)> = None;
            let mut closest = f64::INFINITY;
            for hit in &nearby.hits {
                let (along, lateral) = (hit.along.get(), hit.lateral.get());
                match pass {
                    Some((last, _)) if along - last > NEW_PASS_M => {
                        if let Some((_, best)) = pass {
                            keep(best);
                        }
                        pass = Some((along, along));
                        closest = lateral;
                    }
                    Some((_, best)) => {
                        let best = if lateral < closest { along } else { best };
                        closest = closest.min(lateral);
                        pass = Some((along, best));
                    }
                    None => {
                        pass = Some((along, along));
                        closest = lateral;
                    }
                }
            }
            if let Some((_, best)) = pass {
                keep(best);
            }
        }
        spots.sort_by(|a, b| a.along.total_cmp(&b.along));
        spots.dedup_by(|later, earlier| later.along - earlier.along < same_place_m);
        Self {
            spots,
            next: 0,
            told: false,
            retire_m,
            carried: None,
        }
    }

    /// The point to tell the driver of now, once for each.
    fn advance(&mut self, along: f64, warn_distance: f64) -> Option<Spot> {
        while self
            .spots
            .get(self.next)
            .is_some_and(|spot| spot.along + self.retire_m < along)
        {
            self.next += 1;
            self.told = false;
        }
        let spot = *self.spots.get(self.next)?;
        if self
            .carried
            .is_some_and(|told| (spot.along - told).abs() <= SAME_SPOT_M)
        {
            self.told = true;
        }
        // One just crossed, as when a trip starts past it, is not ahead.
        let behind = spot.along + BEHIND_M < along;
        if self.told || behind || spot.along - along > warn_distance {
            return None;
        }
        self.told = true;
        Some(spot)
    }

    fn told_of(&self) -> Option<Spot> {
        self.spots.get(self.next).copied().filter(|_| self.told)
    }

    /// Takes over what the driver was told from the list this one replaces, so the same
    /// points handed over again during a trip are not told twice. A point new to this list
    /// and before that one is still told.
    fn carry_on(&mut self, before: &Self) {
        self.carried = before.told_of().map(|told| told.along).or(before.carried);
    }
}

/// The cameras, bumps and crossings along one route.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct RoadAlerts {
    speed: Queue,
    red_light: Queue,
    /// Speed cameras off the line but close to it, where their place may be shown.
    near: Queue,
    bumps: Queue,
    crossings: Queue,
    /// Where along the route the last bump told of is, to know a run of them.
    last_bump: Option<f64>,
    rule: CameraRule,
}

impl RoadAlerts {
    pub(crate) fn on_route(route: &Route, points: &RoadPoints) -> Self {
        let rule = CameraRule::of(&points.countries);
        let watched = |position| points.watched_way(position);
        let speed = if rule == CameraRule::Silent {
            Queue::default()
        } else {
            let found = points.cameras.iter();
            let found = found.map(|c: &Camera| (c.position, c.limit_kph));
            Queue::on_route(
                route,
                found,
                BESIDE_ROUTE_M,
                SAME_PLACE_M,
                PASSED_M,
                watched,
            )
        };
        let near = if rule == CameraRule::Exact {
            let mut on_line = Nearby::default();
            let found = points.cameras.iter().filter(|camera| {
                let beside = Meters::new(BESIDE_ROUTE_M);
                route.within(camera.position, beside, &mut on_line);
                on_line.hits.is_empty()
            });
            let found = found.map(|c: &Camera| (c.position, None));
            Queue::on_route(route, found, NEAR_CAMERA_M, SAME_PLACE_M, PASSED_M, watched)
        } else {
            Queue::default()
        };
        // Where only a stretch of speed checks may be named, a red light camera is a place.
        let places = |positions: &[LatLng], beside_m, same_place_m, retire_m| {
            let found = positions.iter().map(|&position| (position, None));
            Queue::on_route(route, found, beside_m, same_place_m, retire_m, watched)
        };
        Self {
            speed,
            red_light: places(
                shown_red_lights(points),
                BESIDE_ROUTE_M,
                SAME_PLACE_M,
                PASSED_M,
            ),
            near,
            // The next bump of a street may be a few meters on: one is behind as soon as it is.
            bumps: places(&points.bumps, HAZARD_REACH_M, SAME_BUMP_M, BEHIND_M),
            // The tracks of one crossing are one place to the driver.
            crossings: places(&points.crossings, HAZARD_REACH_M, SAME_PLACE_M, PASSED_M),
            last_bump: None,
            rule,
        }
    }

    /// Takes over what the driver was told on the same route from the alerts before.
    pub(crate) fn carry_on(&mut self, before: &Self) {
        self.speed.carry_on(&before.speed);
        self.red_light.carry_on(&before.red_light);
        self.near.carry_on(&before.near);
        self.bumps.carry_on(&before.bumps);
        self.crossings.carry_on(&before.crossings);
        self.last_bump = before.last_bump;
    }

    /// The sentence for the bump last told of was not taken: the next one of its run is
    /// spoken of in its place.
    pub(crate) const fn bump_unsaid(&mut self) {
        self.last_bump = None;
    }

    fn warn_distance(&self, speed: Kph) -> f64 {
        match self.rule {
            CameraRule::Zone => ZONE_WARN_M,
            CameraRule::Exact | CameraRule::Silent => {
                let (least, most) = WARN_RANGE_M;
                (speed.get() / 3.6 * WARN_SECONDS).clamp(least, most)
            }
        }
    }

    fn view_of(&self, kind: CameraKind, spot: Spot, along: Meters) -> CameraAhead {
        let exact = self.rule == CameraRule::Exact;
        CameraAhead {
            kind,
            distance: exact.then(|| Meters::new((spot.along - along.get()).max(0.0))),
            limit_kph: spot.limit_kph.filter(|_| exact),
            near: false,
            enforced_kph: spot.limit_kph,
        }
    }

    /// Moves on to where the driver is now. Answers with the cameras to tell them of, once
    /// for each camera: at most one of each kind, and one near the route. Those near are
    /// left as they are unless `near` are wanted.
    pub(crate) fn advance(
        &mut self,
        along: Meters,
        speed: Kph,
        near: bool,
    ) -> [Option<CameraAhead>; 3] {
        let warn = self.warn_distance(speed);
        let fast = self.speed.advance(along.get(), warn);
        let red = self.red_light.advance(along.get(), warn);
        let close = near.then(|| self.near.advance(along.get(), warn)).flatten();
        [
            fast.map(|spot| self.view_of(CameraKind::Speed, spot, along)),
            red.map(|spot| self.view_of(CameraKind::RedLight, spot, along)),
            close.map(|spot| self.near_view(spot, along)),
        ]
    }

    /// Moves on to where the driver is now. Answers with the bumps and crossings to tell them
    /// of, once for each: at most one of each kind, the crossing first. A kind not `wanted`
    /// is left as it is, so one ahead is told when its switch is turned on.
    pub(crate) fn advance_hazards(
        &mut self,
        along: Meters,
        speed: Kph,
        wanted: impl Fn(HazardKind) -> bool,
    ) -> [Option<HazardAlert>; 2] {
        let along = along.get();
        let kind = HazardKind::LevelCrossing;
        let warn = kind.warn_distance(speed);
        let crossing = wanted(kind).then(|| self.crossings.advance(along, warn));
        let crossing = crossing
            .flatten()
            .map(|_| HazardAlert { kind, spoken: true });
        let kind = HazardKind::SpeedBump;
        let warn = kind.warn_distance(speed);
        let bump = wanted(kind).then(|| self.bumps.advance(along, warn));
        let bump = bump.flatten().map(|spot| {
            let before = self.last_bump.replace(spot.along);
            let spoken = before.is_none_or(|before| spot.along - before > BUMP_RUN_M);
            HazardAlert { kind, spoken }
        });
        [crossing, bump]
    }

    /// The nearest bump or crossing the driver was told of and has not passed yet, among the
    /// kinds `wanted`.
    pub(crate) fn hazard_ahead(
        &self,
        along: Meters,
        wanted: impl Fn(HazardKind) -> bool,
    ) -> Option<HazardAhead> {
        [
            (HazardKind::SpeedBump, &self.bumps),
            (HazardKind::LevelCrossing, &self.crossings),
        ]
        .into_iter()
        .filter(|&(kind, _)| wanted(kind))
        .filter_map(|(kind, queue)| queue.told_of().map(|spot| (kind, spot)))
        .min_by(|a, b| a.1.along.total_cmp(&b.1.along))
        .map(|(kind, spot)| HazardAhead {
            kind,
            distance: Meters::new((spot.along - along.get()).max(0.0)),
            length: None,
        })
    }

    fn near_view(&self, spot: Spot, along: Meters) -> CameraAhead {
        CameraAhead {
            near: true,
            ..self.view_of(CameraKind::Speed, spot, along)
        }
    }

    /// The nearest camera the driver was told of and has not passed yet, among the kinds
    /// `wanted`. One near the route is given only with none on it, and when `near` are
    /// wanted.
    pub(crate) fn ahead(
        &self,
        along: Meters,
        wanted: impl Fn(CameraKind) -> bool,
        near: bool,
    ) -> Option<CameraAhead> {
        let close = || {
            let spot = self.near.told_of().filter(|_| near)?;
            Some(self.near_view(spot, along))
        };
        [
            (CameraKind::Speed, &self.speed),
            (CameraKind::RedLight, &self.red_light),
        ]
        .into_iter()
        .filter(|&(kind, _)| wanted(kind))
        .filter_map(|(kind, queue)| queue.told_of().map(|spot| (kind, spot)))
        .min_by(|a, b| a.1.along.total_cmp(&b.1.along))
        .map(|(kind, spot)| self.view_of(kind, spot, along))
        .or_else(close)
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::Polyline;
    use dw_route::WatchedWay;

    use super::*;

    #[test]
    fn the_first_thing_on_the_road_is_the_one_to_warn_of() {
        let m = |meters| Some(Meters::new(meters));
        let camera = |distance: Option<Meters>, near| Some(CameraPlace { distance, near });
        for (at, hazard, own, first) in [
            (None, None, None, None),
            (
                camera(m(200.0), false),
                None,
                None,
                Some(FirstAhead::Camera),
            ),
            (
                camera(m(200.0), false),
                m(100.0),
                m(150.0),
                Some(FirstAhead::Hazard),
            ),
            (
                camera(m(200.0), false),
                m(150.0),
                m(100.0),
                Some(FirstAhead::Own),
            ),
            (None, m(100.0), m(100.0), Some(FirstAhead::Hazard)),
            // As near as a camera is not nearer than it.
            (
                camera(m(100.0), false),
                m(100.0),
                m(100.0),
                Some(FirstAhead::Camera),
            ),
            // One near the route, or in a stretch with no distance, hides nothing.
            (
                camera(m(50.0), true),
                m(300.0),
                None,
                Some(FirstAhead::Hazard),
            ),
            (camera(None, false), None, m(300.0), Some(FirstAhead::Own)),
            (camera(m(50.0), true), None, None, Some(FirstAhead::Camera)),
        ] {
            assert_eq!(
                first_ahead(at, hazard, own),
                first,
                "{at:?} {hazard:?} {own:?}"
            );
        }
    }

    /// How many cameras are told of on a line north that comes back south along itself.
    fn told(watches: Option<f64>) -> Vec<f64> {
        let at = |lat| LatLng::new(lat, 2.3).unwrap();
        let line = Polyline::new(vec![at(48.0), at(48.01), at(48.0)]).unwrap();
        let route = Route::new(line, Vec::new()).unwrap();
        let points = RoadPoints {
            cameras: vec![Camera {
                position: at(48.005),
                limit_kph: Some(50),
            }],
            watched: watches
                .map(|degrees| WatchedWay {
                    position: at(48.005),
                    heading: Bearing::new(degrees),
                })
                .into_iter()
                .collect(),
            ..RoadPoints::default()
        };
        let alerts = RoadAlerts::on_route(&route, &points);
        alerts.speed.spots.iter().map(|spot| spot.along).collect()
    }

    #[test]
    fn a_camera_is_told_only_on_the_way_it_looks() {
        let both = told(None);
        assert_eq!(both.len(), 2);
        assert_eq!(told(Some(0.0)), both[..1]);
        assert_eq!(told(Some(180.0)), both[1..]);
        assert_eq!(told(Some(90.0)), both);
    }
}
