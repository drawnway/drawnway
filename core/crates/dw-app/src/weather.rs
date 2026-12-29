//! Dangerous weather along the route: which stretches there are, and when the driver is told.

use dw_geo::{Kph, Meters};
use dw_route::{WeatherAhead, WeatherKind};
use dw_voice::WeatherDanger;

/// The driver is told this many seconds of driving before the weather,
const WARN_SECONDS: f64 = 300.0;
/// but never closer than this, nor farther than that, in meters.
const WARN_RANGE_M: (f64, f64) = (1_000.0, 10_000.0);
/// Stretches closer than this are one to the driver, and a forecast moves about as much
/// from one asking to the next.
const SAME_STRETCH_M: f64 = 2_000.0;
/// Closer than this a distance says nothing: the driver is in it.
const HERE_M: f64 = 100.0;

#[derive(Debug, Clone, Copy, PartialEq)]
struct Stretch {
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
        let (from, to) = (ahead.from.get(), ahead.to.get());
        (from.is_finite() && to.is_finite() && from <= to).then_some(Self { from, to, danger })
    }

    fn near(&self, other: &Self) -> bool {
        self.from <= other.to + SAME_STRETCH_M && other.from <= self.to + SAME_STRETCH_M
    }

    fn widen(&mut self, other: &Self) {
        self.from = self.from.min(other.from);
        self.to = self.to.max(other.to);
    }

    /// Whether telling of this one told of `other` too.
    fn covers(&self, other: &Self) -> bool {
        self.near(other) && other.danger <= self.danger
    }
}

/// The dangerous weather on the route of the trip under way.
#[derive(Debug, Clone, Default)]
pub(crate) struct WeatherOnWay {
    /// In the order they are met.
    ahead: Vec<Stretch>,
    /// What the driver was told of. It outlives a new forecast.
    told: Vec<Stretch>,
}

impl WeatherOnWay {
    /// Takes a forecast in place of the one before.
    pub(crate) fn take(&mut self, found: &[WeatherAhead]) {
        let mut found: Vec<Stretch> = found.iter().filter_map(Stretch::of).collect();
        found.sort_by(|a, b| a.from.total_cmp(&b.from));
        self.ahead.clear();
        for next in found {
            match self.ahead.last_mut() {
                Some(last) if last.near(&next) => {
                    last.widen(&next);
                    last.danger = last.danger.max(next.danger);
                }
                _ => self.ahead.push(next),
            }
        }
        // Weather that moved on a little is still the one told of.
        for stretch in &self.ahead {
            for told in self.told.iter_mut().filter(|told| told.covers(stretch)) {
                told.widen(stretch);
            }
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
        let next = *self.ahead.iter().find(|stretch| {
            stretch.to > along && !self.told.iter().any(|told| told.covers(stretch))
        })?;
        let distance = next.from - along;
        if distance > lead {
            return None;
        }
        self.told.push(next);
        let distance = (distance >= HERE_M).then(|| Meters::new(distance));
        Some((next.danger, distance))
    }
}
