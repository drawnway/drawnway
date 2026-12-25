//! What a stretch of a route takes from the battery: the flat road, its climbs and descents,
//! the speed of the road, the cold or heat, and what this car has shown before.
//!
//! The model is kept small on purpose. The maker's consumption stands for the flat road in mild
//! weather at everyday speeds, and each of the rest corrects it by one named number.

use dw_geo::Meters;

use crate::{HeightAt, LimitStretch};

/// A mid sized electric car with its driver. They run from 1400 to 2500 kg, and the error this
/// leaves in a climb is learned with the rest of the car.
const MASS_KG: f64 = 1_800.0;
/// Standard gravity.
const GRAVITY: f64 = 9.81;
/// What of the battery's energy reaches the wheels: motor, inverter and gears lose the rest.
const DRIVE_SHARE: f64 = 0.9;
/// What of the energy of a descent goes back into the battery. Brakes, the same losses and
/// rolling take the rest.
const REGEN_SHARE: f64 = 0.6;
/// A change of height smaller than this is noise of the height data, not a hill.
const HILL_M: f64 = 10.0;
/// The temperature at which a car needs no heating nor cooling to speak of.
pub const MILD_C: f64 = 20.0;
/// Above this the cabin and the battery are cooled.
const HOT_C: f64 = 25.0;
/// More use for each degree below [`MILD_C`]: cabin heat and a cold battery, about 30% at
/// freezing.
const PER_COLD_DEGREE: f64 = 0.015;
/// More use for each degree above [`HOT_C`].
const PER_HOT_DEGREE: f64 = 0.008;
/// Temperatures past these are taken as these.
const TEMPERATURE_C: std::ops::RangeInclusive<f64> = -40.0..=55.0;
/// Up to this limit the maker's number holds.
const EVERYDAY_KPH: f64 = 90.0;
/// Few drive faster than this for long, also where the limit is higher or there is none.
const TOP_KPH: f64 = 130.0;
/// The part of the use at [`EVERYDAY_KPH`] that is air drag, which grows with the square of the
/// speed. About 30% more at 120 km/h.
const DRAG_SHARE: f64 = 0.4;
/// The ratios of real to estimated use that are believed: outside them a number was mistyped.
const BELIEVED: std::ops::RangeInclusive<f64> = 0.5..=2.0;
/// How far learning may move the estimate.
const LEARNED: std::ops::RangeInclusive<f64> = 0.6..=1.8;
/// The last trips the car's own use is learned from, so that new tyres or a new season count.
const LEARNED_FROM: usize = 5;
const J_PER_KWH: f64 = 3_600_000.0;

/// What is known of the road under a line. Empty slices for what is not known.
#[derive(Debug, Clone, Copy, Default)]
pub struct Ground<'a> {
    /// The heights along the line, in route order. With none the road is taken as flat.
    pub heights: &'a [HeightAt],
    /// The speed limits along the line, in route order.
    pub limits: &'a [LimitStretch],
}

/// The battery and the conditions a profile is made with.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Use {
    pub kwh: f64,
    pub kwh_per_100_km: f64,
    pub temperature_c: f64,
    /// Real use over estimated use, as learned. One when nothing was.
    pub factor: f64,
}

/// How much more than in mild weather is used at `celsius`.
fn weather(celsius: f64) -> f64 {
    let celsius = if celsius.is_finite() {
        celsius.clamp(*TEMPERATURE_C.start(), *TEMPERATURE_C.end())
    } else {
        MILD_C
    };
    1.0 + PER_COLD_DEGREE * (MILD_C - celsius).max(0.0)
        + PER_HOT_DEGREE * (celsius - HOT_C).max(0.0)
}

/// How much more than at everyday speeds is used on a road of `kph`.
fn speed(kph: u16) -> f64 {
    let ratio = f64::from(kph).min(TOP_KPH) / EVERYDAY_KPH;
    1.0 + DRAG_SHARE * (ratio * ratio - 1.0).max(0.0)
}

/// The percent of the battery a meter of flat road takes at everyday speeds.
pub(crate) fn flat_percent_per_m(car: Use) -> f64 {
    car.kwh_per_100_km / 100_000.0 * weather(car.temperature_c) * car.factor / car.kwh * 100.0
}

/// The charge used up to each place of a line, in percent of the battery.
#[derive(Debug, Clone)]
pub(crate) struct Profile {
    /// Meters along the line, rising, from 0 to the length.
    at: Vec<f64>,
    /// Percent used from the start to each of them. It falls where the car charges going down.
    used: Vec<f64>,
    /// Percent for a meter of flat road off the line.
    pub flat_per_m: f64,
}

impl Profile {
    pub fn new(length: f64, car: Use, ground: &Ground<'_>) -> Self {
        let hills = hills(ground.heights);
        let mut at: Vec<f64> = hills
            .iter()
            .map(|hill| hill.0)
            .chain(
                ground
                    .limits
                    .iter()
                    .flat_map(|stretch| [stretch.from.get(), stretch.to.get()]),
            )
            .filter(|at| *at > 0.0 && *at < length)
            .chain([0.0, length])
            .collect();
        at.sort_by(f64::total_cmp);
        at.dedup();
        let per_m = car.kwh_per_100_km / 100_000.0;
        let flat = per_m * weather(car.temperature_c);
        let percent = car.factor / car.kwh * 100.0;
        let mut total = 0.0;
        let mut used = Vec::with_capacity(at.len());
        used.push(0.0);
        for pair in at.windows(2) {
            let &[from, to] = pair else { continue };
            let middle = from.midpoint(to);
            let after = ground
                .limits
                .partition_point(|stretch| stretch.from.get() <= middle);
            let of_speed = after
                .checked_sub(1)
                .and_then(|index| ground.limits.get(index))
                .filter(|stretch| middle <= stretch.to.get())
                .map_or(1.0, |stretch| speed(stretch.kph));
            let rise = height_at(&hills, to) - height_at(&hills, from);
            let work = MASS_KG * GRAVITY * rise / J_PER_KWH;
            let climb = if rise > 0.0 {
                work / DRIVE_SHARE
            } else {
                work * REGEN_SHARE
            };
            total += (flat * of_speed * (to - from) + climb) * percent;
            used.push(total);
        }
        Self {
            at,
            used,
            flat_per_m: flat_percent_per_m(car),
        }
    }

    /// The percent used from the start of the line to `along`.
    pub fn used_at(&self, along: f64) -> f64 {
        between(&self.at, &self.used, along)
    }

    /// The way ahead of `from`, walked once for all that is asked of it. The battery has `room`
    /// percent to fill: on a way down it takes no more than that.
    pub fn ahead(&self, from: f64, room: f64) -> Ahead {
        let first = self.at.partition_point(|&at| at <= from);
        let start = self.used_at(from);
        let mut ahead = Ahead {
            at: vec![from],
            used: vec![0.0],
            peaks: vec![0.0],
        };
        let room = room.max(0.0);
        let (mut lost, mut most) = (0.0_f64, 0.0_f64);
        let mut before = (from, 0.0);
        for (&at, &used) in self.at.iter().zip(&self.used).skip(first) {
            // What a full battery could not take is not there further on.
            let free = used - start + lost;
            if free < -room {
                // It is full somewhere since the place before, and stays so.
                let part = (before.1 + room) / (before.1 - free);
                ahead.at.push(before.0 + (at - before.0) * part);
                ahead.used.push(-room);
                ahead.peaks.push(most);
                lost -= free + room;
            }
            let used = free.max(-room);
            most = most.max(used);
            before = (at, used);
            ahead.at.push(at);
            ahead.used.push(used);
            ahead.peaks.push(most);
        }
        ahead
    }
}

/// What the way from one place of a [`Profile`] to its end takes.
#[derive(Debug)]
pub(crate) struct Ahead {
    /// Meters along the line, rising: the place it is told from, then those of the profile.
    at: Vec<f64>,
    /// The percent used from the first to each of them.
    used: Vec<f64>,
    /// The most used on the way from the first to each of them. It never falls.
    peaks: Vec<f64>,
}

impl Ahead {
    /// How far along the line one gets with `budget` percent: the first place where more than
    /// that is used, or the end.
    pub fn reach(&self, budget: f64) -> f64 {
        let over = self.peaks.partition_point(|&most| most <= budget);
        let place = |index: usize| Some((*self.at.get(index)?, *self.used.get(index)?));
        match (over.checked_sub(1).and_then(place), place(over)) {
            (Some((at, used)), Some((next, next_used))) => {
                at + (next - at) * (budget - used) / (next_used - used)
            }
            (None, Some((at, _))) | (Some((at, _)), None) => at,
            (None, None) => 0.0,
        }
    }

    /// The percent used on the way to `along`.
    pub fn used_to(&self, along: f64) -> f64 {
        between(&self.at, &self.used, along)
    }

    /// The percent used on the way to the end.
    pub fn used(&self) -> f64 {
        self.used.last().copied().unwrap_or(0.0)
    }

    /// The most used on the way to the end, which a descent at the end does not take off: the
    /// charge must be there at the top.
    pub fn need(&self) -> f64 {
        self.peaks.last().copied().unwrap_or(0.0)
    }

    /// The most used on the way to `along`.
    pub fn need_to(&self, along: f64) -> f64 {
        let passed = self.at.partition_point(|&at| at <= along);
        let most = passed
            .checked_sub(1)
            .and_then(|index| self.peaks.get(index));
        most.copied().unwrap_or(0.0).max(self.used_to(along))
    }
}

/// The heights with the noise taken out: a new one is kept once it differs enough from the last.
fn hills(heights: &[HeightAt]) -> Vec<(f64, f64)> {
    let mut kept: Vec<(f64, f64)> = Vec::new();
    for sample in heights {
        let (at, height) = (sample.at.get(), sample.height.get());
        if kept
            .last()
            .is_none_or(|&(_, last)| (height - last).abs() >= HILL_M)
        {
            kept.push((at, height));
        }
    }
    // The end keeps the last height believed, so that noise there is not a hill either.
    if let (Some(end), Some(&(at, height))) = (heights.last(), kept.last())
        && end.at.get() > at
    {
        kept.push((end.at.get(), height));
    }
    kept
}

fn height_at(hills: &[(f64, f64)], along: f64) -> f64 {
    let after = hills.partition_point(|&(at, _)| at <= along);
    let before = after.checked_sub(1).and_then(|index| hills.get(index));
    match (before, hills.get(after)) {
        (Some(&(from, low)), Some(&(to, high))) if to > from => {
            low + (high - low) * (along - from) / (to - from)
        }
        (Some(&(_, height)), _) | (None, Some(&(_, height))) => height,
        (None, None) => 0.0,
    }
}

/// The value at `along` of the line drawn through the points of `at` and `values`.
fn between(at: &[f64], values: &[f64], along: f64) -> f64 {
    let after = at.partition_point(|&place| place <= along);
    let before = after.checked_sub(1);
    let from = before.and_then(|index| Some((at.get(index)?, values.get(index)?)));
    match (from, at.get(after).zip(values.get(after))) {
        (Some((&from, &low)), Some((&to, &high))) if to > from => {
            low + (high - low) * (along - from) / (to - from)
        }
        (Some((_, &value)), _) | (None, Some((_, &value))) => value,
        (None, None) => 0.0,
    }
}

/// What a trip shows of the car: real use over estimated use. `estimated` is what the model,
/// with nothing learned, said would be used from `start` percent, and `left` is what the driver
/// read at the end. None for a trip too short to tell, or numbers that cannot be.
#[must_use]
pub fn use_ratio(start: f64, left: f64, estimated: f64) -> Option<f64> {
    /// Below this the whole percents of a car's gauge say nothing.
    const LEAST_USED: f64 = 5.0;
    let ratio = (start - left) / estimated;
    (estimated >= LEAST_USED && BELIEVED.contains(&ratio)).then_some(ratio)
}

/// The correction of the estimate from the ratios of past trips, oldest first. One with none.
#[must_use]
pub fn learned_factor(ratios: &[f64]) -> f64 {
    let (sum, count) = ratios
        .iter()
        .rev()
        .filter(|ratio| BELIEVED.contains(*ratio))
        .take(LEARNED_FROM)
        .fold((0.0, 0.0), |(sum, count), ratio| (sum + ratio, count + 1.0));
    if count > 0.0 {
        (sum / count).clamp(*LEARNED.start(), *LEARNED.end())
    } else {
        1.0
    }
}

/// Meters as the profile takes them, for callers that hold a length.
pub(crate) fn meters(length: Meters) -> f64 {
    length.get().max(0.0)
}

#[cfg(test)]
mod tests {
    use super::*;

    const CAR: Use = Use {
        kwh: 40.0,
        kwh_per_100_km: 20.0,
        temperature_c: MILD_C,
        factor: 1.0,
    };

    fn height(at: f64, height: f64) -> HeightAt {
        HeightAt {
            at: Meters::new(at),
            height: Meters::new(height),
        }
    }

    fn used(car: Use, ground: &Ground<'_>) -> f64 {
        Profile::new(20_000.0, car, ground).used_at(20_000.0)
    }

    #[test]
    fn a_mountain_takes_more_than_a_flat_road_and_gives_some_back() {
        let heights = [
            height(0.0, 0.0),
            height(10_000.0, 800.0),
            height(20_000.0, 0.0),
        ];
        let up = Profile::new(
            20_000.0,
            CAR,
            &Ground {
                heights: &heights,
                limits: &[],
            },
        );
        let flat = used(CAR, &Ground::default());
        assert!((flat - 10.0).abs() < 1e-9);
        // 800 m take 4.4 kWh on the way up and 2.4 come back.
        assert!((up.used_at(10_000.0) - 5.0 - 10.9).abs() < 0.1);
        assert!(up.used_at(20_000.0) > flat);
        assert!(up.used_at(20_000.0) < up.used_at(10_000.0));
        // What is needed is what the top takes, not what is left at the end.
        assert!((up.ahead(0.0, 100.0).need() - up.used_at(10_000.0)).abs() < 1e-9);
    }

    #[test]
    fn a_full_battery_takes_nothing_on_the_way_down() {
        let heights = [
            height(0.0, 800.0),
            height(10_000.0, 0.0),
            height(20_000.0, 0.0),
        ];
        let ground = Ground {
            heights: &heights,
            limits: &[],
        };
        let down = Profile::new(20_000.0, CAR, &ground);
        // The descent gives more than it takes, and the flat road after it takes 5 percent.
        assert!(down.used_at(10_000.0) < 0.0);
        assert!((down.ahead(0.0, 0.0).used() - 5.0).abs() < 1e-9);
        assert!(down.ahead(0.0, 50.0).used() < 5.0);
        assert!((down.ahead(0.0, 0.0).need() - 5.0).abs() < 1e-9);
        // Half the room the descent has use for: it is full halfway down, not at the bottom.
        let half = -down.used_at(10_000.0) / 2.0;
        assert!((down.ahead(0.0, half).used_to(5_000.0) + half).abs() < 1e-6);
        assert!((down.ahead(0.0, half).used_to(7_500.0) + half).abs() < 1e-6);
    }

    #[test]
    fn noise_in_the_heights_is_no_hill() {
        let heights: Vec<HeightAt> = (0..=200)
            .map(|index| height(f64::from(index) * 100.0, f64::from(index % 2) * 6.0))
            .collect();
        let ground = Ground {
            heights: &heights,
            limits: &[],
        };
        assert!((used(CAR, &ground) - 10.0).abs() < 1e-9);
    }

    #[test]
    fn cold_and_fast_roads_leave_less() {
        let mild = used(CAR, &Ground::default());
        let cold = used(
            Use {
                temperature_c: 0.0,
                ..CAR
            },
            &Ground::default(),
        );
        assert!((cold / mild - 1.3).abs() < 1e-9);
        let motorway = [LimitStretch {
            from: Meters::ZERO,
            to: Meters::new(20_000.0),
            kph: 120,
            source: crate::SpeedLimitSource::Signed,
        }];
        let fast = used(
            CAR,
            &Ground {
                heights: &[],
                limits: &motorway,
            },
        );
        assert!(fast / mild > 1.25 && fast / mild < 1.4);
    }

    #[test]
    fn the_reach_is_where_the_budget_ends() {
        let flat = Profile::new(400_000.0, CAR, &Ground::default());
        assert!((flat.ahead(0.0, 100.0).reach(50.0) - 100_000.0).abs() < 1.0);
        assert!((flat.ahead(0.0, 100.0).reach(500.0) - 400_000.0).abs() < 1.0);
        assert!((flat.ahead(7_000.0, 100.0).reach(-1.0) - 7_000.0).abs() < 1e-9);
    }

    #[test]
    fn three_trips_bring_the_estimate_of_a_fourth_closer() {
        // The car uses a quarter more than its maker says: of 40 points estimated, 50 go.
        let ratios: Vec<f64> = (0..3).filter_map(|_| use_ratio(90.0, 40.0, 40.0)).collect();
        let factor = learned_factor(&ratios);
        assert!((factor - 1.25).abs() < 1e-9);
        assert!(use_ratio(90.0, 89.0, 2.0).is_none());
        assert!(use_ratio(50.0, 60.0, 20.0).is_none());
        assert!((learned_factor(&[]) - 1.0).abs() < 1e-9);
    }
}
