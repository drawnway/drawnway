//! Dangerous weather along the route: which stretches there are, and when the driver is told.

use dw_geo::{Kph, Meters};
use dw_route::{WeatherAhead, WeatherKind};
use dw_voice::WeatherDanger;

/// The driver is told this many seconds of driving before the weather,
const WARN_SECONDS: f64 = 300.0;
/// but never closer than this, nor farther than that, in meters.
const WARN_RANGE_M: (f64, f64) = (1_000.0, 10_000.0);
/// The forecast is of places this far apart. From one asking to the next the same weather may
/// seem to have moved by as much.
const SAME_WEATHER_M: f64 = 15_000.0;
/// Of two that begin this close to each other, the worse is told.
const TOGETHER_M: f64 = 2_000.0;
/// Closer than this a distance says nothing: the driver is in it.
const HERE_M: f64 = 100.0;

#[derive(Debug, Clone, Copy, PartialEq)]
struct Stretch {
    /// Where it most likely begins: halfway from the last place without it to the first with it.
    from: f64,
    to: f64,
    danger: WeatherDanger,
}

impl Stretch {
    /// None for weather not worth telling, and for distances that are no stretch.
    fn of(ahead: &WeatherAhead) -> Option<Self> {
        let danger = match ahead.kind {
            WeatherKind::HeavyRain => WeatherDanger::HeavyRain,
            WeatherKind::Storm => WeatherDanger::Storm,
            WeatherKind::Ice => WeatherDanger::Ice,
            WeatherKind::Rain | WeatherKind::Snow | WeatherKind::Fog | WeatherKind::StrongWind => {
                return None;
            }
        };
        let from = f64::midpoint(ahead.from.get(), ahead.certain.get());
        let to = ahead.to.get();
        (from.is_finite() && to.is_finite() && from <= to).then_some(Self { from, to, danger })
    }

    /// Whether telling of this one told of `other` too: the same weather, or one no worse near it.
    fn covers(&self, other: &Self) -> bool {
        other.danger <= self.danger
            && self.from <= other.to + SAME_WEATHER_M
            && other.from <= self.to + SAME_WEATHER_M
    }
}

/// The dangerous weather on the route of the trip under way.
#[derive(Debug, Clone, Default)]
pub(crate) struct WeatherOnWay {
    /// In the order they are met.
    ahead: Vec<Stretch>,
    /// What the driver was told of. It outlives a new forecast and a new route.
    told: Vec<Stretch>,
}

impl WeatherOnWay {
    /// Takes a forecast in place of the one before.
    pub(crate) fn take(&mut self, found: &[WeatherAhead]) {
        self.ahead = found.iter().filter_map(Stretch::of).collect();
        self.ahead.sort_by(|a, b| a.from.total_cmp(&b.from));
        // Weather that moved on a little is still the one told of. One less bad beside it is not:
        // it would hide a danger that comes back at its far end.
        for stretch in &self.ahead {
            let same = |told: &&mut Stretch| told.danger == stretch.danger && told.covers(stretch);
            for told in self.told.iter_mut().filter(same) {
                told.from = told.from.min(stretch.from);
                told.to = told.to.max(stretch.to);
            }
        }
    }

    /// What is known when the route changes with the driver `along` the one before: the forecast is
    /// of the old line, and what was told is as far from the driver as it was.
    pub(crate) fn for_next_route(&self, along: Option<Meters>) -> Self {
        let told = along.map_or_else(Vec::new, |along| {
            let behind = along.get();
            let moved = |told: &Stretch| Stretch {
                from: told.from - behind,
                to: told.to - behind,
                danger: told.danger,
            };
            self.told.iter().map(moved).collect()
        });
        Self {
            ahead: Vec::new(),
            told,
        }
    }

    /// The weather to tell of at this place, once: how dangerous, and how far ahead it starts,
    /// with no distance when the driver is in it.
    pub(crate) fn advance(
        &mut self,
        along: Meters,
        speed: Kph,
    ) -> Option<(WeatherDanger, Option<Meters>)> {
        let along = along.get();
        let (least, most) = WARN_RANGE_M;
        let lead = (speed.meters_per_second() * WARN_SECONDS).clamp(least, most);
        let mut due = self.ahead.iter().filter(|stretch| {
            stretch.to > along && !self.told.iter().any(|told| told.covers(stretch))
        });
        let first = due.next().filter(|first| first.from - along <= lead)?;
        let next = *due
            .take_while(|stretch| stretch.from <= first.from.max(along) + TOGETHER_M)
            .fold(first, |worst, stretch| {
                if stretch.danger > worst.danger {
                    stretch
                } else {
                    worst
                }
            });
        self.told.push(next);
        let distance = next.from - along;
        let distance = (distance >= HERE_M).then(|| Meters::new(distance));
        Some((next.danger, distance))
    }
}
