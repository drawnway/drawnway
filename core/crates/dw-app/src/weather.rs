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

    /// How far apart the two are. Nothing when they meet.
    fn gap(&self, other: &Self) -> f64 {
        (self.from - other.to).max(other.from - self.to).max(0.0)
    }
}

/// Weather of the forecast in use.
#[derive(Debug, Clone, Copy)]
struct Ahead {
    stretch: Stretch,
    /// Whether the driver knows of it, by itself or as part of what was told.
    known: bool,
}

/// The dangerous weather on the route of the trip under way.
#[derive(Debug, Clone, Default)]
pub(crate) struct WeatherOnWay {
    /// In the order they are met.
    ahead: Vec<Ahead>,
    /// What the driver was told of. It outlives a new forecast and a new route.
    told: Vec<Stretch>,
    /// What the forecasts before the one in use had that was not told yet.
    untold: Vec<Stretch>,
}

impl WeatherOnWay {
    /// What is known to be ahead beside what was told, so that the two are not taken for one.
    fn untold(&self) -> Vec<Stretch> {
        // One the last forecast does not have may come back with the next.
        let gone = |before: &&Stretch| {
            let same = |ahead: &Ahead| {
                ahead.stretch.danger == before.danger
                    && before.gap(&ahead.stretch) <= SAME_WEATHER_M
            };
            !self.ahead.iter().any(same)
        };
        let ahead = self.ahead.iter().filter(|ahead| !ahead.known);
        ahead
            .map(|ahead| ahead.stretch)
            .chain(self.untold.iter().filter(gone).copied())
            .collect()
    }

    /// Takes a forecast in place of the one before.
    pub(crate) fn take(&mut self, found: &[WeatherAhead]) {
        let mut found: Vec<Stretch> = found.iter().filter_map(Stretch::of).collect();
        found.sort_by(|a, b| a.from.total_cmp(&b.from));
        self.untold = self.untold();
        let ahead = found
            .iter()
            .map(|stretch| Ahead {
                stretch: *stretch,
                known: self
                    .told
                    .iter()
                    .any(|told| self.is_still(told, stretch, &found)),
            })
            .collect();
        self.ahead = ahead;
        // Weather that moved on a little is still the one told of. One less bad beside it is not:
        // it would hide a danger that comes back at its far end.
        for Ahead { stretch, .. } in self.ahead.iter().filter(|ahead| ahead.known) {
            let same = |told: &&mut Stretch| {
                told.danger == stretch.danger && told.gap(stretch) <= SAME_WEATHER_M
            };
            for told in self.told.iter_mut().filter(same) {
                told.from = told.from.min(stretch.from);
                told.to = told.to.max(stretch.to);
            }
        }
    }

    /// Whether `stretch`, one of those `found` now, is what the driver was `told` of: weather no
    /// worse that meets it, or the nearest of its kind that may have moved there.
    fn is_still(&self, told: &Stretch, stretch: &Stretch, found: &[Stretch]) -> bool {
        let gap = told.gap(stretch);
        if stretch.danger > told.danger || gap > SAME_WEATHER_M {
            return false;
        }
        let same = |other: &&Stretch| other.danger == stretch.danger;
        let nearer = found.iter().filter(same).any(|other| told.gap(other) < gap);
        // One the forecast before had apart from it, and that was not told yet, is another one.
        let another = self
            .untold
            .iter()
            .filter(same)
            .any(|before| before.gap(stretch) < gap);
        // Less bad, and known before as not told yet: not what the worse one became.
        let own = stretch.danger != told.danger
            && self
                .untold
                .iter()
                .filter(same)
                .any(|before| before.gap(stretch) == 0.0);
        !own && (gap == 0.0 || !(nearer || another))
    }

    /// What is known when the route changes with the driver `along` the one before: the forecast is
    /// of the old line, and what was told is as far from the driver as it was.
    pub(crate) fn for_next_route(&self, along: Option<Meters>) -> Self {
        let Some(along) = along else {
            return Self::default();
        };
        let behind = along.get();
        let moved = |stretch: &Stretch| Stretch {
            from: stretch.from - behind,
            to: stretch.to - behind,
            danger: stretch.danger,
        };
        Self {
            ahead: Vec::new(),
            told: self.told.iter().map(moved).collect(),
            untold: self.untold().iter().map(moved).collect(),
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
        let mut due = self
            .ahead
            .iter()
            .filter(|ahead| !ahead.known && ahead.stretch.to > along)
            .map(|ahead| ahead.stretch);
        let first = due.next().filter(|first| first.from - along <= lead)?;
        let together = first.from.max(along) + TOGETHER_M;
        let next =
            due.take_while(|stretch| stretch.from <= together)
                .fold(first, |worst, stretch| {
                    if stretch.danger > worst.danger {
                        stretch
                    } else {
                        worst
                    }
                });
        self.told.push(next);
        for ahead in &mut self.ahead {
            // One less bad that begins farther on goes on being a danger of its own, also where the
            // two meet.
            let more = ahead.stretch.danger == next.danger && ahead.stretch.gap(&next) == 0.0;
            let part = ahead.stretch.from <= together && ahead.stretch.danger <= next.danger;
            ahead.known |= more || part;
        }
        let distance = next.from - along;
        let distance = (distance >= HERE_M).then(|| Meters::new(distance));
        Some((next.danger, distance))
    }
}
