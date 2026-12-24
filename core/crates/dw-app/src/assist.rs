//! Helps beside the guidance, each with a switch: cameras near the route, limits of some
//! hours, low emission zones and the low sun.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, sun_position};
use dw_route::{RoadRules, ZoneStretch};

/// The driver is told of a low emission zone this far before it, while there is still a road
/// to turn off onto.
const ZONE_NOTICE_M: f64 = 500.0;
/// The sun dazzles while it is up and no higher than this,
const GLARE_HEIGHT_DEG: f64 = 20.0;
/// and no farther than this to either side of the way driven.
const GLARE_SIDE_DEG: f64 = 20.0;
/// Standing or crawling, nothing is said of it.
const GLARE_SPEED_KPH: f64 = 20.0;

/// One of the helps.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Assist {
    /// Speed cameras near the route, not on it.
    NearbyCameras,
    /// Limits that hold at some hours or days, such as at a school.
    TimedLimits,
    LowEmissionZones,
    SunGlare,
}

/// Which helps are wanted. All are, unless turned off.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each is a switch of its own that the driver turns"
)]
pub struct Assists {
    /// Told only while the speed cameras are too, and where their place may be shown.
    pub nearby_cameras: bool,
    pub timed_limits: bool,
    pub low_emission: bool,
    pub sun_glare: bool,
}

impl Default for Assists {
    fn default() -> Self {
        Self {
            nearby_cameras: true,
            timed_limits: true,
            low_emission: true,
            sun_glare: true,
        }
    }
}

impl Assists {
    pub(crate) fn set(&mut self, assist: Assist, on: bool) {
        match assist {
            Assist::NearbyCameras => self.nearby_cameras = on,
            Assist::TimedLimits => self.timed_limits = on,
            Assist::LowEmissionZones => self.low_emission = on,
            Assist::SunGlare => self.sun_glare = on,
        }
    }
}

/// The low emission zone coming up, or the one the vehicle is in.
#[derive(Debug, Clone, PartialEq)]
pub struct LowEmissionAhead {
    /// To where it starts. Zero inside it.
    pub distance: Meters,
    pub name: Option<Arc<str>>,
}

/// What holds on stretches of the route, and what of it the driver was told.
#[derive(Debug, Default)]
pub(crate) struct RulesAhead {
    rules: Option<Arc<RoadRules>>,
    /// The first zone not yet behind the driver.
    next: usize,
    /// Where the zone told of last starts, so that new rules of the same route do not tell
    /// of it again.
    told: Option<f64>,
}

impl RulesAhead {
    pub(crate) fn take(&mut self, rules: Arc<RoadRules>) {
        self.rules = Some(rules);
        self.next = 0;
    }

    fn zone(&self) -> Option<&ZoneStretch> {
        self.rules.as_ref()?.low_emission.get(self.next)
    }

    /// Moves on to `along`. True once for each zone, when it is near or around the vehicle.
    pub(crate) fn advance(&mut self, along: Meters) -> bool {
        while self.zone().is_some_and(|zone| zone.to.get() < along.get()) {
            self.next += 1;
        }
        let Some(from) = self.zone().map(|zone| zone.from.get()) else {
            return false;
        };
        let near = from - along.get() <= ZONE_NOTICE_M;
        let new = near && self.told.is_none_or(|told| (told - from).abs() > 1.0);
        if new {
            self.told = Some(from);
        }
        new
    }

    /// The zone told of and not yet left.
    pub(crate) fn low_emission(&self, along: Meters) -> Option<LowEmissionAhead> {
        let zone = self.zone().filter(|zone| {
            zone.to.get() >= along.get()
                && self
                    .told
                    .is_some_and(|told| (told - zone.from.get()).abs() <= 1.0)
        })?;
        Some(LowEmissionAhead {
            distance: Meters::new((zone.from.get() - along.get()).max(0.0)),
            name: zone.name.clone(),
        })
    }

    /// The limit of some hours in force at `along`, on `weekday` at `minute`.
    pub(crate) fn timed_kph(&self, along: Meters, weekday: u8, minute: u16) -> Option<u16> {
        let stretches = &self.rules.as_ref()?.timed;
        let at = stretches.partition_point(|stretch| stretch.to.get() <= along.get());
        stretches
            .get(at)
            .filter(|stretch| stretch.from.get() <= along.get())?
            .kph_at(weekday, minute)
    }
}

/// Whether the sun stands low ahead of a vehicle that moves. The sky is not known: it may as
/// well be clouded.
pub(crate) fn dazzles(position: LatLng, heading: Bearing, speed: Kph, unix_ms: i64) -> bool {
    if speed.get() < GLARE_SPEED_KPH {
        return false;
    }
    let (height, towards) = sun_position(position, unix_ms);
    let aside = (towards - heading.degrees() + 180.0).rem_euclid(360.0) - 180.0;
    (0.0..=GLARE_HEIGHT_DEG).contains(&height) && aside.abs() <= GLARE_SIDE_DEG
}
