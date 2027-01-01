//! The charge of the battery while a route is driven: estimated from what was given at the
//! start and the distance and climbs done, and corrected by the driver.

use dw_geo::{LatLng, Meters, Polyline};

use crate::electric::{Battery, best_charger, within};
use crate::energy::{Ground, Profile, meters, use_ratio};
use crate::nearby::NearbyPlace;

/// A charger this near on the road is the last moment to warn of it.
const WARN_AHEAD_M: f64 = 10_000.0;
/// What may be spent of the reserve to get to a charger when the driver asks for one.
const LAST_RESORT: f64 = 2.0;
/// A step longer than this between two positions is a jump, not driving.
const MOST_STEP_M: f64 = 2_000.0;
/// Going back along the line less than this is the error of the positions.
const JITTER_M: f64 = 100.0;
/// A charger this near to one the driver gave up on is that one.
const SAME_CHARGER_M: f64 = 150.0;

/// This near to a charger the driver is at it.
const AT_CHARGER_M: f64 = 120.0;

/// Whether a driver at `at` has got to the `charger`.
#[must_use]
pub fn is_at_charger(at: LatLng, charger: LatLng) -> bool {
    at.distance_to(charger).get() <= AT_CHARGER_M
}

/// A charger that can be got to with what is left.
#[derive(Debug, Clone, PartialEq)]
pub struct ChargerAhead {
    pub place: NearbyPlace,
    /// Where the driver leaves the route for it.
    pub on_route: LatLng,
    pub arrive_percent: f64,
}

/// The battery as it is taken to be now.
#[derive(Debug, Clone, PartialEq)]
pub struct LiveCharge {
    pub now_percent: f64,
    /// What is left at the destination. None when it is not reached.
    pub arrive_percent: Option<f64>,
    /// The destination is not reached with the reserve kept.
    pub short: bool,
    /// The driver is to be told now. True once, until the trip is no longer short.
    pub warn: bool,
    /// How far along the route the vehicle is, or was when it left it.
    pub along_m: f64,
    /// The charger to go to if the driver asks. None with none in reach.
    pub next: Option<ChargerAhead>,
}

#[derive(Debug, Clone)]
pub struct TripCharge {
    line: Polyline,
    profile: Profile,
    battery: Battery,
    chargers: Vec<NearbyPlace>,
    charge: f64,
    /// The charge at the last word of the driver, and what was estimated to be used since.
    told: f64,
    used_since: f64,
    along: Option<f64>,
    last: Option<LatLng>,
    off_route: bool,
    given_up: Vec<LatLng>,
    warned: bool,
}

impl TripCharge {
    /// `battery.now_percent` is the charge at the first position. The `chargers` are those the
    /// car can use, in the order of the route, and none when they were not asked for.
    #[must_use]
    pub fn new(
        line: Polyline,
        battery: Battery,
        chargers: Vec<NearbyPlace>,
        ground: &Ground<'_>,
    ) -> Self {
        let profile = battery.profile(&line, ground);
        Self {
            line,
            profile,
            battery,
            chargers,
            charge: battery.now_percent,
            told: battery.now_percent,
            used_since: 0.0,
            along: None,
            last: None,
            off_route: false,
            given_up: Vec::new(),
            warned: false,
        }
    }

    /// A position: `along` is how far the route is done. Off the route the way driven is
    /// counted as flat road.
    pub fn moved(&mut self, at: LatLng, along: f64, off_route: bool) -> LiveCharge {
        let along = along.clamp(0.0, meters(self.line.length()));
        let spent = if off_route {
            let step = self.last.map_or(0.0, |last| last.distance_to(at).get());
            self.along.get_or_insert(along);
            if step <= MOST_STEP_M {
                step * self.profile.flat_per_m
            } else {
                0.0
            }
        } else {
            // Back on the route, what was passed by is not driven: the way around was counted.
            let from = self.along.filter(|_| !self.off_route).unwrap_or(along);
            let back = from - along;
            if back > JITTER_M {
                // Turned around, or on another pass of the line: only the first was driven.
                self.along = Some(along);
                if back <= MOST_STEP_M {
                    back * self.profile.flat_per_m
                } else {
                    0.0
                }
            } else {
                let on = along.max(from);
                self.along = Some(on);
                self.profile.used_at(on) - self.profile.used_at(from)
            }
        };
        self.off_route = off_route;
        self.last = Some(at);
        self.charge = (self.charge - spent).clamp(0.0, 100.0);
        self.used_since += spent;
        self.look()
    }

    /// The driver says what the car shows. Also how a charge taken on the way is told.
    pub fn correct(&mut self, percent: f64) -> LiveCharge {
        self.charge = percent.clamp(0.0, 100.0);
        self.told = self.charge;
        self.used_since = 0.0;
        self.warned = false;
        self.look()
    }

    /// The line driven.
    #[must_use]
    pub const fn line(&self) -> &Polyline {
        &self.line
    }

    /// The chargers the car can use, asked for on the way.
    pub fn set_chargers(&mut self, chargers: Vec<NearbyPlace>) -> LiveCharge {
        self.chargers = chargers;
        self.look()
    }

    /// The climbs and the speeds of the line, known only on the way. What was used until now stays.
    pub fn set_ground(&mut self, ground: &Ground<'_>) -> LiveCharge {
        self.profile = self.battery.profile(&self.line, ground);
        self.look()
    }

    /// The charger at `at` is taken or broken: it is not offered again on this trip.
    pub fn give_up(&mut self, at: LatLng) -> LiveCharge {
        self.given_up.push(at);
        self.look()
    }

    /// Real use over estimated use, told by what is `left` at the end. See [`use_ratio`].
    #[must_use]
    pub fn ratio(&self, left: f64) -> Option<f64> {
        use_ratio(self.told, left, self.used_since / self.battery.factor)
    }

    pub fn look(&mut self) -> LiveCharge {
        let along = self.along.unwrap_or(0.0);
        let reserve = self.battery.reserve_percent;
        let profile = &self.profile;
        // Off the route there is the way back to it as well, no shorter than the straight line.
        let away = self.last.filter(|_| self.off_route).map_or(0.0, |last| {
            last.distance_to(self.line.point_at(Meters::new(along)))
                .get()
        });
        let charge = self.charge - away * profile.flat_per_m;
        let ahead = profile.ahead(along, 100.0 - charge);
        let arrive = charge - ahead.used();
        // A descent at the end gives some back, but the charge must be there at the top.
        let need = ahead.need();
        let budget = charge - reserve;
        let short = arrive < reserve || need > budget;
        let reach = ahead.reach(budget);
        let off_per_m = profile.flat_per_m;
        let given_up = &self.given_up;
        let open = self.chargers.iter().filter(|place| {
            !given_up
                .iter()
                .any(|at| at.distance_to(place.position).get() <= SAME_CHARGER_M)
        });
        // The last one that can be got to with the reserve kept.
        let last = open
            .clone()
            .filter(|place| within(place, along, budget, &ahead, off_per_m))
            .map(|place| place.distance.get())
            .reduce(f64::max);
        let next = best_charger(
            open.clone(),
            along,
            along.midpoint(reach),
            budget,
            &ahead,
            off_per_m,
        )
        .or_else(|| best_charger(open, along, along, charge - LAST_RESORT, &ahead, off_per_m))
        .map(|place| ChargerAhead {
            on_route: self.line.point_at(place.distance),
            arrive_percent: (charge
                - ahead.used_to(place.distance.get())
                - place.off.get() * profile.flat_per_m)
                .clamp(0.0, 100.0),
            place: place.clone(),
        });
        // Off the route every meter takes from the reserve, so the warning does not wait.
        let near = self.off_route || last.unwrap_or(reach) - along <= WARN_AHEAD_M;
        let warn = short && near && !self.warned;
        self.warned = short && (self.warned || warn);
        LiveCharge {
            now_percent: self.charge,
            arrive_percent: (arrive >= 0.0 && need <= charge).then_some(arrive.min(100.0)),
            short,
            warn,
            along_m: along,
            next,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::HeightAt;
    use crate::electric::{Charger, RESERVE};
    use crate::nearby::NearbyKind;

    const DEGREE: f64 = 111_195.0;

    fn at(km: f64) -> LatLng {
        LatLng::new(0.0, km * 1_000.0 / DEGREE).unwrap()
    }

    #[test]
    fn the_driver_is_at_a_charger_within_its_yard() {
        assert!(is_at_charger(at(1.0), at(1.119)));
        assert!(!is_at_charger(at(1.0), at(1.121)));
    }

    fn charger(km: f64) -> NearbyPlace {
        NearbyPlace {
            name: None,
            kind: NearbyKind::Charging,
            position: at(km),
            distance: Meters::new(km * 1_000.0),
            off: Meters::ZERO,
            fee: None,
            parking: None,
            capacity: None,
            charger: Some(Charger::default()),
        }
    }

    /// 100 km, on a battery that does 200.
    fn trip(now_percent: f64, chargers: Vec<NearbyPlace>) -> TripCharge {
        let battery = Battery {
            kwh: 40.0,
            kwh_per_100_km: 20.0,
            max_kw: 100.0,
            now_percent,
            reserve_percent: RESERVE,
            temperature_c: 20.0,
            factor: 1.0,
        };
        let line = Polyline::new(vec![at(0.0), at(100.0)]).unwrap();
        TripCharge::new(line, battery, chargers, &Ground::default())
    }

    #[test]
    fn the_charge_falls_with_the_way_done_and_the_driver_corrects_it() {
        let mut trip = trip(90.0, Vec::new());
        trip.moved(at(0.0), 0.0, false);
        let live = trip.moved(at(20.0), 20_000.0, false);
        assert!((live.now_percent - 80.0).abs() < 0.1);
        assert!((live.arrive_percent.unwrap() - 40.0).abs() < 0.1);
        assert!(!live.short && !live.warn);
        let live = trip.correct(75.0);
        assert!((live.arrive_percent.unwrap() - 35.0).abs() < 0.1);
        // Jitter backwards is not driven twice.
        trip.moved(at(19.9), 19_900.0, false);
        let live = trip.moved(at(20.0), 20_000.0, false);
        assert!((live.now_percent - 75.0).abs() < 0.1);
    }

    #[test]
    fn a_detour_that_uses_the_reserve_warns_once_before_the_last_charger() {
        let mut trip = trip(62.0, vec![charger(30.0), charger(60.0)]);
        trip.moved(at(0.0), 0.0, false);
        let live = trip.moved(at(20.0), 20_000.0, false);
        assert!(!live.short);
        let mut km = 20.0;
        let mut warned = Vec::new();
        for _ in 0..10 {
            km += 1.0;
            let live = trip.moved(at(km), 20_000.0, true);
            warned.push(live.warn);
        }
        assert_eq!(warned.iter().filter(|warn| **warn).count(), 1);
        assert!(trip.look().next.is_some());
    }

    #[test]
    fn driving_back_along_the_line_uses_the_battery_too() {
        let mut trip = trip(90.0, Vec::new());
        let mut live = trip.moved(at(20.0), 20_000.0, false);
        for km in (100..=199).rev().map(|tenth| f64::from(tenth) / 10.0) {
            live = trip.moved(at(km), km * 1_000.0, false);
        }
        assert!(
            (live.now_percent - 85.0).abs() < 0.2,
            "{}",
            live.now_percent
        );
        assert!((live.along_m - 10_000.0).abs() < 150.0);
    }

    #[test]
    fn away_from_the_route_the_way_back_to_it_counts() {
        let mut trip = trip(90.0, Vec::new());
        trip.moved(at(20.0), 20_000.0, false);
        let mut live = trip.look();
        for km in 1..=10 {
            let place = LatLng::new(f64::from(km) * 1_000.0 / DEGREE, at(20.0).lng()).unwrap();
            live = trip.moved(place, 20_000.0, true);
        }
        // 80 km to go, 10 km out and 10 km back: a percent for each two.
        assert!((live.now_percent - 85.0).abs() < 0.1);
        assert!((live.arrive_percent.unwrap() - 40.0).abs() < 0.1);
    }

    #[test]
    fn a_mountain_in_the_middle_is_told_though_the_end_is_reached_with_enough() {
        let height = |at: f64, height: f64| HeightAt {
            at: Meters::new(at),
            height: Meters::new(height),
        };
        // 1,500 m up in 20 km, and down again in 10.
        let heights = [
            height(0.0, 0.0),
            height(20_000.0, 1_500.0),
            height(30_000.0, 0.0),
        ];
        let ground = Ground {
            heights: &heights,
            limits: &[],
        };
        let live = |now_percent: f64| {
            let battery = Battery {
                now_percent,
                ..trip(0.0, Vec::new()).battery
            };
            let line = Polyline::new(vec![at(0.0), at(30.0)]).unwrap();
            TripCharge::new(line, battery, Vec::new(), &ground).moved(at(0.0), 0.0, false)
        };
        let tight = live(36.0);
        assert!(tight.arrive_percent.unwrap() > RESERVE);
        assert!(tight.short);
        // This one is empty before the top.
        assert_eq!(live(28.0).arrive_percent, None);
        assert!(!live(60.0).short);
    }

    #[test]
    fn climbs_known_on_the_way_change_what_is_ahead_and_not_what_was_used() {
        let mut trip = trip(80.0, Vec::new());
        trip.moved(at(0.0), 0.0, false);
        // Enough of the battery used to learn from: 20 km at half a percent each.
        let flat = trip.moved(at(20.0), 20_000.0, false);
        let learned = trip.ratio(69.0);
        assert!(learned.is_some());
        let top = HeightAt {
            at: trip.line.length(),
            height: Meters::new(600.0),
        };
        let low = HeightAt {
            at: Meters::ZERO,
            height: Meters::ZERO,
        };
        let steep = trip.set_ground(&Ground {
            heights: &[low, top],
            limits: &[],
        });
        assert!((steep.now_percent - flat.now_percent).abs() < f64::EPSILON);
        assert!(steep.arrive_percent.unwrap() < flat.arrive_percent.unwrap());
        assert_eq!(trip.ratio(69.0), learned);
    }

    #[test]
    fn a_charger_beside_the_end_is_offered_with_a_full_battery() {
        let beside = NearbyPlace {
            off: Meters::new(900.0),
            ..charger(99.5)
        };
        let next = trip(100.0, vec![beside]).moved(at(0.0), 0.0, false).next;
        assert!(next.is_some());
    }

    #[test]
    fn a_hill_before_a_charger_is_behind_when_the_line_is_left() {
        let height = |at: f64, height: f64| HeightAt {
            at: Meters::new(at),
            height: Meters::new(height),
        };
        let heights = [
            height(0.0, 0.0),
            height(10_000.0, 800.0),
            height(20_000.0, 0.0),
        ];
        let ground = Ground {
            heights: &heights,
            limits: &[],
        };
        let line = Polyline::new(vec![at(0.0), at(30.0)]).unwrap();
        let profile = trip(50.0, Vec::new()).battery.profile(&line, &ground);
        let ahead = profile.ahead(0.0, 100.0);
        let place = NearbyPlace {
            off: Meters::new(900.0),
            ..charger(20.0)
        };
        let top = ahead.need_to(20_000.0);
        assert!(within(&place, 0.0, top + 0.01, &ahead, profile.flat_per_m));
        assert!(!within(&place, 0.0, top - 0.01, &ahead, profile.flat_per_m));
    }

    #[test]
    fn a_charger_given_up_is_passed_over_and_with_none_left_none_is_offered() {
        let mut trip = trip(50.0, vec![charger(30.0), charger(60.0)]);
        let first = trip.moved(at(0.0), 0.0, false).next.unwrap();
        let second = trip.give_up(first.place.position).next.unwrap();
        assert_ne!(first.place.position, second.place.position);
        assert_eq!(trip.give_up(second.place.position).next, None);
    }

    #[test]
    fn what_is_left_at_the_end_tells_the_use_of_the_car() {
        let mut trip = trip(90.0, Vec::new());
        trip.moved(at(0.0), 0.0, false);
        trip.moved(at(80.0), 80_000.0, false);
        // 40 estimated, 50 used.
        assert!((trip.ratio(40.0).unwrap() - 1.25).abs() < 0.01);
    }
}
