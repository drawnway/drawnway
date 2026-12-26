//! Helps beside the guidance, each with a switch: cameras near the route, limits of some
//! hours, low emission zones, tolls and the low sun.

use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, sun_position};
use dw_route::{CarpoolStretch, RoadRules, SchoolStretch, TollPlaza, TollSum, ZoneStretch};

/// The driver is told of a low emission zone this far before it, while there is still a road
/// to turn off onto.
const ZONE_NOTICE_M: f64 = 500.0;
/// A school zone is told of this long before it, and never nearer than this.
const SCHOOL_NOTICE_S: f64 = 10.0;
const SCHOOL_NOTICE_M: f64 = 150.0;
/// How far along a carpool lane the driver is told of it.
const CARPOOL_TOLD_M: f64 = 800.0;
/// Farther than this from where a zone starts, and out of it, it may be told of again.
const ZONE_FORGOTTEN_M: f64 = 2_000.0;
/// The driver is told of a toll this long before it, within these bounds: enough to find the money
/// and the lane.
const TOLL_NOTICE_S: f64 = 36.0;
const TOLL_NOTICE_M: (f64, f64) = (400.0, 1_000.0);
/// This far past a toll it is behind the driver.
const TOLL_PASSED_M: f64 = 20.0;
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
    /// Speed cameras said only to a driver over their limit. The screen shows them all.
    CamerasOnlyOver,
    /// Limits that hold at some hours or days, such as at a school.
    TimedLimits,
    LowEmissionZones,
    SchoolZones,
    /// A toll coming up, with its price where the map has one.
    Tolls,
    SunGlare,
    /// Street names only by a voice of the language of the country.
    LocalNames,
    /// The price of a toll said, and not only shown.
    TollPrices,
    /// Leaving the route and coming back to it, said and not only shown.
    LeavingSaid,
}

/// Which helps are wanted. All are, unless turned off, but the price of a toll said
/// aloud and the silence of a camera passed within its limit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each is a switch of its own that the driver turns"
)]
pub struct Assists {
    /// Told only while the speed cameras are too, and where their place may be shown.
    pub nearby_cameras: bool,
    pub cameras_only_over: bool,
    pub timed_limits: bool,
    pub low_emission: bool,
    pub schools: bool,
    pub tolls: bool,
    pub sun_glare: bool,
    pub local_names: bool,
    pub toll_prices: bool,
    pub leaving_said: bool,
}

impl Default for Assists {
    fn default() -> Self {
        Self {
            nearby_cameras: true,
            cameras_only_over: false,
            timed_limits: true,
            low_emission: true,
            schools: true,
            tolls: true,
            sun_glare: true,
            local_names: true,
            toll_prices: false,
            leaving_said: true,
        }
    }
}

impl Assists {
    pub(crate) fn set(&mut self, assist: Assist, on: bool) {
        match assist {
            Assist::NearbyCameras => self.nearby_cameras = on,
            Assist::CamerasOnlyOver => self.cameras_only_over = on,
            Assist::TimedLimits => self.timed_limits = on,
            Assist::LowEmissionZones => self.low_emission = on,
            Assist::SchoolZones => self.schools = on,
            Assist::Tolls => self.tolls = on,
            Assist::SunGlare => self.sun_glare = on,
            Assist::LocalNames => self.local_names = on,
            Assist::TollPrices => self.toll_prices = on,
            Assist::LeavingSaid => self.leaving_said = on,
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

/// The toll coming up.
#[derive(Debug, Clone, PartialEq)]
pub struct TollAhead {
    /// Where on the route it is, which tells it from the next one.
    pub along: Meters,
    pub distance: Meters,
    /// The price for a car, when the map has one clear price.
    pub price: Option<TollSum>,
    /// The year and month of that price in the map, as `2026-03`.
    pub as_of: Option<String>,
    /// The price is the one the driver paid before.
    pub own: bool,
}

/// A zone the driver was told of.
#[derive(Debug, Clone, Copy, PartialEq)]
struct Told {
    zone: u64,
    /// Where it starts on this route. None when it was told of on the route before.
    from: Option<f64>,
}

/// What holds on stretches of the route, and what of it the driver was told.
#[derive(Debug, Default)]
pub(crate) struct RulesAhead {
    rules: Option<Arc<RoadRules>>,
    /// Kept when new rules of the same route come, so that a zone is not told of again.
    told: Vec<Told>,
    /// Where the last toll told of is on this route.
    toll_told: Option<f64>,
    /// Where the last school zone told of starts on this route.
    school_told: Option<f64>,
}

impl RulesAhead {
    pub(crate) fn take(&mut self, rules: Arc<RoadRules>) {
        self.rules = Some(rules);
    }

    /// For another route: the zone near or around the vehicle at `along` stays told of.
    pub(crate) fn for_next_route(&self, along: Option<Meters>) -> Self {
        // One carried from the route before and not met yet goes on being carried.
        let waiting = self.told.iter().filter(|told| told.from.is_none());
        let here = along
            .and_then(|along| self.shown(along))
            .map(|zone| zone.zone);
        let mut zones: Vec<u64> = waiting.map(|told| told.zone).chain(here).collect();
        zones.sort_unstable();
        zones.dedup();
        Self {
            rules: None,
            told: zones
                .into_iter()
                .map(|zone| Told { zone, from: None })
                .collect(),
            toll_told: None,
            school_told: None,
        }
    }

    /// The zones near or around the vehicle, in the order they are entered. One may lie in another.
    fn around(&self, along: Meters) -> impl DoubleEndedIterator<Item = &ZoneStretch> {
        let zones = self
            .rules
            .iter()
            .flat_map(|rules| rules.low_emission.iter());
        zones.filter(move |zone| {
            zone.to.get() >= along.get() && zone.from.get() - along.get() <= ZONE_NOTICE_M
        })
    }

    /// Moves on to `along`. True once for each zone, when it is near or around the vehicle, and
    /// again after the driver was far from it.
    pub(crate) fn advance(&mut self, along: Meters) -> bool {
        let near: Vec<(u64, f64)> = self
            .around(along)
            .map(|zone| (zone.zone, zone.from.get()))
            .collect();
        self.told.retain(|told| {
            told.from.is_none_or(|from| {
                near.contains(&(told.zone, from)) || (from - along.get()).abs() <= ZONE_FORGOTTEN_M
            })
        });
        let mut new = false;
        for (zone, from) in near {
            let known = self.told.iter_mut().find(|told| {
                told.zone == zone && told.from.is_none_or(|told| (told - from).abs() <= 1.0)
            });
            if let Some(told) = known {
                told.from = Some(from);
            } else {
                self.told.push(Told {
                    zone,
                    from: Some(from),
                });
                new = true;
            }
        }
        new
    }

    /// The zone told of and not yet left. Of one in another, the inner one.
    fn shown(&self, along: Meters) -> Option<&ZoneStretch> {
        self.around(along).rev().find(|zone| {
            self.told.iter().any(|told| {
                told.zone == zone.zone
                    && told
                        .from
                        .is_some_and(|from| (from - zone.from.get()).abs() <= 1.0)
            })
        })
    }

    pub(crate) fn low_emission(&self, along: Meters) -> Option<LowEmissionAhead> {
        let zone = self.shown(along)?;
        Some(LowEmissionAhead {
            distance: Meters::new((zone.from.get() - along.get()).max(0.0)),
            name: zone.name.clone(),
        })
    }

    /// The first toll not yet behind the driver.
    fn next_toll(&self, along: Meters) -> Option<&TollPlaza> {
        let tolls = &self.rules.as_ref()?.tolls;
        let passed = along.get() - TOLL_PASSED_M;
        tolls.get(tolls.partition_point(|toll| toll.along.get() < passed))
    }

    /// Moves on to `along`. True once for each toll, when it is near.
    pub(crate) fn advance_tolls(&mut self, along: Meters, speed: Kph) -> bool {
        let (least, most) = TOLL_NOTICE_M;
        let notice = (speed.get() / 3.6 * TOLL_NOTICE_S).clamp(least, most);
        let at = self.next_toll(along).map(|toll| toll.along.get());
        // One the driver went back from by far is told of again.
        self.toll_told = self
            .toll_told
            .filter(|told| told - along.get() <= ZONE_FORGOTTEN_M);
        let near = at.filter(|at| at - along.get() <= notice);
        let new = near.is_some_and(|at| self.toll_told.is_none_or(|told| (told - at).abs() > 1.0));
        if new {
            self.toll_told = near;
        }
        new
    }

    /// The toll told of and not yet behind the driver.
    pub(crate) fn toll(&self, along: Meters) -> Option<TollAhead> {
        let next = self.next_toll(along)?;
        let told = self.toll_told?;
        ((told - next.along.get()).abs() <= 1.0).then(|| TollAhead {
            along: next.along,
            distance: Meters::new((next.along.get() - along.get()).max(0.0)),
            price: next.price.clone(),
            as_of: next.as_of.clone(),
            own: next.own,
        })
    }

    /// The first school zone not yet left.
    fn next_school(&self, along: Meters) -> Option<SchoolStretch> {
        let schools = &self.rules.as_ref()?.schools;
        let at = schools.partition_point(|zone| zone.to.get() <= along.get());
        schools.get(at).copied()
    }

    /// Moves on to `along`. True once for each school zone, when it is near or around the vehicle.
    pub(crate) fn advance_schools(&mut self, along: Meters, speed: Kph) -> bool {
        let notice = (speed.get() / 3.6 * SCHOOL_NOTICE_S).max(SCHOOL_NOTICE_M);
        // One the driver went back from by far is told of again.
        self.school_told = self
            .school_told
            .filter(|told| told - along.get() <= ZONE_FORGOTTEN_M);
        let near = self
            .next_school(along)
            .map(|zone| zone.from.get())
            .filter(|from| from - along.get() <= notice);
        let new = near.is_some() && near != self.school_told;
        if new {
            self.school_told = near;
        }
        new
    }

    /// How far the school zone told of is, until it is left.
    pub(crate) fn school(&self, along: Meters) -> Option<Meters> {
        let from = self.next_school(along)?.from.get();
        (self.school_told == Some(from)).then(|| Meters::new((from - along.get()).max(0.0)))
    }

    /// The carpool lane that starts here. It is told at its start and not all along it.
    pub(crate) fn carpool(&self, along: Meters) -> Option<CarpoolStretch> {
        let stretches = &self.rules.as_ref()?.carpool;
        let at = stretches.partition_point(|stretch| stretch.to.get() <= along.get());
        let here = stretches.get(at)?;
        (0.0..=CARPOOL_TOLD_M)
            .contains(&(along.get() - here.from.get()))
            .then_some(*here)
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

#[cfg(test)]
mod tests {
    use super::*;

    fn zone(zone: u64, from: f64, to: f64) -> ZoneStretch {
        ZoneStretch {
            from: Meters::new(from),
            to: Meters::new(to),
            name: None,
            zone,
        }
    }

    fn with(zones: Vec<ZoneStretch>) -> RulesAhead {
        let mut rules = RulesAhead::default();
        rules.take(Arc::new(RoadRules {
            timed: Vec::new(),
            carpool: Vec::new(),
            schools: Vec::new(),
            low_emission: zones,
            tolls: Vec::new(),
        }));
        rules
    }

    #[test]
    fn a_zone_inside_another_is_told_of_too() {
        let mut rules = with(vec![zone(1, 1_000.0, 9_000.0), zone(2, 4_000.0, 5_000.0)]);
        assert!(rules.advance(Meters::new(900.0)));
        assert!(!rules.advance(Meters::new(3_000.0)));
        assert!(rules.advance(Meters::new(3_600.0)));
        let shown = rules.low_emission(Meters::new(3_600.0)).unwrap();
        assert!((shown.distance.get() - 400.0).abs() < 1.0);
        assert!(!rules.advance(Meters::new(8_000.0)));
    }

    #[test]
    fn a_zone_told_of_is_not_told_of_again_on_the_route_asked_for_beside_it() {
        let mut rules = with(vec![zone(1, 1_000.0, 2_000.0)]);
        assert!(rules.advance(Meters::new(900.0)));
        let mut next = rules.for_next_route(Some(Meters::new(900.0)));
        next.take(Arc::new(RoadRules {
            timed: Vec::new(),
            carpool: Vec::new(),
            schools: Vec::new(),
            low_emission: vec![zone(1, 50.0, 700.0), zone(2, 900.0, 1_200.0)],
            tolls: Vec::new(),
        }));
        assert!(!next.advance(Meters::new(10.0)));
        assert!(next.low_emission(Meters::new(10.0)).is_some());
        assert!(next.advance(Meters::new(500.0)), "the other zone is new");
    }

    #[test]
    fn a_zone_driven_into_again_much_later_is_told_of_again() {
        let mut rules = with(vec![zone(1, 5_000.0, 6_000.0)]);
        // The first position is taken for the end of a loop.
        assert!(rules.advance(Meters::new(5_500.0)));
        assert!(!rules.advance(Meters::new(100.0)));
        assert!(rules.advance(Meters::new(4_700.0)));
    }
}
