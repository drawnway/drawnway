//! Speed and red light cameras on the way: which one is next, when the driver is told, and
//! what the law of the country lets the app say.

use dw_geo::{Kph, LatLng, Meters};
use dw_route::{Camera, RoadPoints, Route};

/// A camera farther than this from the route line is on another road.
pub(crate) const BESIDE_ROUTE_M: f64 = 30.0;
/// Cameras closer together than this along the route are one place to the driver.
pub(crate) const SAME_PLACE_M: f64 = 80.0;
/// The driver is told this many seconds of driving before the camera,
const WARN_SECONDS: f64 = 20.0;
/// but never closer than this, nor farther than that.
const WARN_RANGE_M: (f64, f64) = (300.0, 1_000.0);
/// A stretch where speed is checked is told of from this far: the law that asks for
/// stretches asks for long ones.
const ZONE_WARN_M: f64 = 2_000.0;
/// This far past a camera it is behind the driver, whatever the position's error.
const PASSED_M: f64 = 20.0;

/// What may be said about speed cameras, by the law of where the route runs.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum CameraRule {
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
    pub fn of(countries: &[String]) -> Self {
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
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Spot {
    along: f64,
    limit_kph: Option<u16>,
}

/// The cameras of one kind, in the order they are met.
#[derive(Debug, Clone, PartialEq, Default)]
struct Queue {
    spots: Vec<Spot>,
    /// The first camera not yet behind the driver.
    next: usize,
    /// Whether the driver was told of that one.
    told: bool,
}

impl Queue {
    fn on_route(route: &Route, found: impl Iterator<Item = (LatLng, Option<u16>)>) -> Self {
        let mut spots: Vec<Spot> = found
            .filter_map(|(position, limit_kph)| {
                let projected = route.line().project(position);
                (projected.lateral.get() <= BESIDE_ROUTE_M).then(|| Spot {
                    along: projected.along.get(),
                    limit_kph,
                })
            })
            .collect();
        spots.sort_by(|a, b| a.along.total_cmp(&b.along));
        spots.dedup_by(|later, earlier| later.along - earlier.along < SAME_PLACE_M);
        Self {
            spots,
            next: 0,
            told: false,
        }
    }

    /// The camera to tell the driver of now, once for each.
    fn advance(&mut self, along: f64, warn_distance: f64) -> Option<Spot> {
        while self
            .spots
            .get(self.next)
            .is_some_and(|spot| spot.along + PASSED_M < along)
        {
            self.next += 1;
            self.told = false;
        }
        let spot = *self.spots.get(self.next)?;
        if self.told || spot.along - along > warn_distance {
            return None;
        }
        self.told = true;
        Some(spot)
    }

    fn told_of(&self) -> Option<Spot> {
        self.spots.get(self.next).copied().filter(|_| self.told)
    }
}

/// The cameras along one route.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct RoadAlerts {
    speed: Queue,
    red_light: Queue,
    rule: CameraRule,
}

impl RoadAlerts {
    pub(crate) fn on_route(route: &Route, points: &RoadPoints) -> Self {
        let rule = CameraRule::of(&points.countries);
        let speed = if rule == CameraRule::Silent {
            Queue::default()
        } else {
            let found = points.cameras.iter();
            Queue::on_route(route, found.map(|c: &Camera| (c.position, c.limit_kph)))
        };
        // Where only a stretch of speed checks may be named, a red light camera is a place.
        let red = shown_red_lights(points).iter();
        Self {
            speed,
            red_light: Queue::on_route(route, red.map(|&position| (position, None))),
            rule,
        }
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
        }
    }

    /// Moves on to where the driver is now. Answers with the cameras to tell them of, once
    /// for each camera: at most one of each kind.
    pub(crate) fn advance(&mut self, along: Meters, speed: Kph) -> [Option<CameraAhead>; 2] {
        let warn = self.warn_distance(speed);
        let fast = self.speed.advance(along.get(), warn);
        let red = self.red_light.advance(along.get(), warn);
        [
            fast.map(|spot| self.view_of(CameraKind::Speed, spot, along)),
            red.map(|spot| self.view_of(CameraKind::RedLight, spot, along)),
        ]
    }

    /// The nearest camera the driver was told of and has not passed yet, among the kinds
    /// `wanted`.
    pub(crate) fn ahead(
        &self,
        along: Meters,
        wanted: impl Fn(CameraKind) -> bool,
    ) -> Option<CameraAhead> {
        [
            (CameraKind::Speed, &self.speed),
            (CameraKind::RedLight, &self.red_light),
        ]
        .into_iter()
        .filter(|&(kind, _)| wanted(kind))
        .filter_map(|(kind, queue)| queue.told_of().map(|spot| (kind, spot)))
        .min_by(|a, b| a.1.along.total_cmp(&b.1.along))
        .map(|(kind, spot)| self.view_of(kind, spot, along))
    }
}
