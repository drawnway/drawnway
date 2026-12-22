//! Speed cameras on the way: which one is next, when the driver is told, and what the law of
//! the country lets the app say.

use dw_geo::{Kph, Meters};
use dw_route::{Camera, RoadPoints, Route};

/// A camera farther than this from the route line is on another road.
const BESIDE_ROUTE_M: f64 = 30.0;
/// Cameras closer together than this along the route are one place to the driver.
const SAME_PLACE_M: f64 = 80.0;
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

/// The camera coming up, for the screen.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CameraAhead {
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

/// The cameras along one route, in the order they are met.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct RoadAlerts {
    spots: Vec<Spot>,
    rule: CameraRule,
    /// The first camera not yet behind the driver.
    next: usize,
    /// Whether the driver was told of that one.
    told: bool,
}

impl RoadAlerts {
    pub(crate) fn on_route(route: &Route, points: &RoadPoints) -> Self {
        let rule = CameraRule::of(&points.countries);
        let mut spots: Vec<Spot> = if rule == CameraRule::Silent {
            Vec::new()
        } else {
            points
                .cameras
                .iter()
                .filter_map(|camera| {
                    let projected = route.line().project(camera.position);
                    (projected.lateral.get() <= BESIDE_ROUTE_M).then(|| Spot {
                        along: projected.along.get(),
                        limit_kph: camera.limit_kph,
                    })
                })
                .collect()
        };
        spots.sort_by(|a, b| a.along.total_cmp(&b.along));
        spots.dedup_by(|later, earlier| later.along - earlier.along < SAME_PLACE_M);
        Self {
            spots,
            rule,
            next: 0,
            told: false,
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

    fn view_of(&self, spot: Spot, along: Meters) -> CameraAhead {
        let exact = self.rule == CameraRule::Exact;
        CameraAhead {
            distance: exact.then(|| Meters::new((spot.along - along.get()).max(0.0))),
            limit_kph: spot.limit_kph.filter(|_| exact),
        }
    }

    /// Moves on to where the driver is now. Answers with the camera to tell them of, once
    /// for each camera.
    pub(crate) fn advance(&mut self, along: Meters, speed: Kph) -> Option<CameraAhead> {
        while self
            .spots
            .get(self.next)
            .is_some_and(|spot| spot.along + PASSED_M < along.get())
        {
            self.next += 1;
            self.told = false;
        }
        let spot = *self.spots.get(self.next)?;
        if self.told || spot.along - along.get() > self.warn_distance(speed) {
            return None;
        }
        self.told = true;
        Some(self.view_of(spot, along))
    }

    /// The camera the driver was told of and has not passed yet.
    pub(crate) fn ahead(&self, along: Meters) -> Option<CameraAhead> {
        let spot = *self.spots.get(self.next).filter(|_| self.told)?;
        Some(self.view_of(spot, along))
    }
}
