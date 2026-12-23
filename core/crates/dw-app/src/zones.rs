//! Average speed zones on the way: where each starts and ends along the route, and the speed
//! averaged since the driver entered one. Time comes from the caller.

use dw_geo::{Kph, Meters, Nearby};
use dw_route::{RoadPoints, Route, ZoneGate};

use crate::alerts::{BESIDE_ROUTE_M, CameraRule, SAME_PLACE_M};

/// A zone whose end is not on the route stops after this far, so it cannot stay on forever.
const OPEN_ZONE_M: f64 = 20_000.0;
/// An end farther than this past a start is not taken to close it.
const LONGEST_ZONE_M: f64 = 50_000.0;
/// No average is named before this much time and road: it would swing wildly.
const AVERAGE_AFTER_MS: u64 = 5_000;
const AVERAGE_AFTER_M: f64 = 50.0;
/// An average this close above the limit shows as the limit itself once rounded.
const ROUNDING_KPH: f64 = 0.5;

/// The zone the driver is in, for the screen.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct ZoneAhead {
    /// The average speed allowed, in km/h, when the map says it.
    pub limit_kph: Option<u16>,
    /// The speed averaged since the driver entered. None in the first moments.
    pub average: Option<Kph>,
    /// The average is above the limit.
    pub over: bool,
}

/// What a position did to the zones.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub(crate) struct ZoneStep {
    /// A zone whose end is known was left.
    pub(crate) left: bool,
    /// A zone was entered, with its limit when the map says it.
    pub(crate) entered: Option<Entered>,
}

/// The zone just entered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) struct Entered {
    /// When the map says it.
    pub(crate) limit_kph: Option<u16>,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Stretch {
    start: f64,
    end: f64,
    limit_kph: Option<u16>,
    /// Whether the end is a place on the map, and not only where the app gives up.
    has_end: bool,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct Entry {
    along: f64,
    at_ms: u64,
    /// The last position seen inside the zone.
    seen: f64,
    average: Option<f64>,
}

/// The zones along one route, in the order they are met.
#[derive(Debug, Clone, PartialEq, Default)]
pub(crate) struct Zones {
    stretches: Vec<Stretch>,
    /// The first zone not yet behind the driver.
    next: usize,
    /// Since when the driver is in that one.
    entry: Option<Entry>,
}

impl Zones {
    /// Pairs starts and ends by id and order along the route. A start whose end lies only
    /// behind it belongs to the other direction and is dropped.
    pub(crate) fn on_route(route: &Route, points: &RoadPoints) -> Self {
        if CameraRule::of(&points.countries) != CameraRule::Exact {
            return Self::default();
        }
        let mut nearby = Nearby::default();
        let mut beside = |gate: &ZoneGate| {
            route
                .nearest_within(gate.position, Meters::new(BESIDE_ROUTE_M), &mut nearby)
                .map(|hit| hit.along.get())
        };
        let ends: Vec<(f64, &str)> = points
            .zone_ends
            .iter()
            .filter_map(|gate| Some((beside(gate)?, gate.id.as_str())))
            .collect();
        let mut stretches: Vec<Stretch> = points
            .zone_starts
            .iter()
            .filter_map(|gate| {
                let start = beside(gate)?;
                let same = || ends.iter().filter(|(_, id)| *id == gate.id);
                let end = same()
                    .map(|&(along, _)| along)
                    .filter(|&along| along > start && along - start <= LONGEST_ZONE_M)
                    .min_by(f64::total_cmp);
                if end.is_none() && same().any(|&(along, _)| along <= start) {
                    return None;
                }
                Some(Stretch {
                    start,
                    end: end.unwrap_or(start + OPEN_ZONE_M),
                    limit_kph: gate.limit_kph,
                    has_end: end.is_some(),
                })
            })
            .collect();
        stretches.sort_by(|a, b| a.start.total_cmp(&b.start));
        stretches.dedup_by(|later, earlier| later.start - earlier.start < SAME_PLACE_M);
        // A zone with no end known is over where the next one starts, or it would hide it.
        let mut next_start = f64::INFINITY;
        for stretch in stretches.iter_mut().rev() {
            if !stretch.has_end {
                stretch.end = stretch.end.min(next_start);
            }
            next_start = stretch.start;
        }
        Self {
            stretches,
            next: 0,
            entry: None,
        }
    }

    /// Takes over the zone the driver is in from the list this one replaces, so a list handed
    /// over again neither enters it a second time nor starts its average anew. An open zone
    /// that now ends behind the driver is not kept: the next position says which one they are
    /// in. One with a known end is kept, so that position reports it left.
    pub(crate) fn carry_on(&mut self, before: &Self) {
        let Some((entry, inside)) = before.entry.zip(before.stretches.get(before.next)) else {
            return;
        };
        // The end of an open zone is only where the app gives up: it does not tell two apart.
        let same = |stretch: &Stretch| {
            (inside.has_end || entry.seen < stretch.end)
                && (stretch.start - inside.start).abs() < SAME_PLACE_M
                && stretch.has_end == inside.has_end
                && (!inside.has_end || (stretch.end - inside.end).abs() < SAME_PLACE_M)
        };
        if let Some(at) = self.stretches.iter().position(same) {
            self.next = at;
            self.entry = Some(entry);
        }
    }

    /// Moves on to where the driver is now.
    pub(crate) fn advance(&mut self, along: Meters, now_ms: u64) -> ZoneStep {
        let along = along.get();
        let mut step = ZoneStep::default();
        while let Some(stretch) = self.stretches.get(self.next)
            && stretch.end <= along
        {
            step.left |= self.entry.take().is_some() && stretch.has_end;
            self.next += 1;
        }
        let Some(stretch) = self.stretches.get(self.next) else {
            return step;
        };
        match &mut self.entry {
            Some(entry) => {
                entry.seen = along;
                entry.average = average_kph(*entry, along, now_ms);
            }
            None if stretch.start <= along => {
                step.entered = Some(Entered {
                    limit_kph: stretch.limit_kph,
                });
                self.entry = Some(Entry {
                    along,
                    at_ms: now_ms,
                    seen: along,
                    average: None,
                });
            }
            None => {}
        }
        step
    }

    /// The zone the driver is in. No margin is allowed over: a zone enforces its limit.
    pub(crate) fn current(&self) -> Option<ZoneAhead> {
        let entry = self.entry?;
        let limit_kph = self.stretches.get(self.next)?.limit_kph;
        let over = entry
            .average
            .zip(limit_kph)
            .is_some_and(|(average, limit)| average >= f64::from(limit) + ROUNDING_KPH);
        Some(ZoneAhead {
            limit_kph,
            average: entry.average.map(Kph::new),
            over,
        })
    }
}

fn average_kph(entry: Entry, along: f64, now_ms: u64) -> Option<f64> {
    let meters = along - entry.along;
    let ms = now_ms.saturating_sub(entry.at_ms);
    if ms < AVERAGE_AFTER_MS || meters < AVERAGE_AFTER_M {
        return None;
    }
    #[expect(
        clippy::cast_precision_loss,
        reason = "a trip lasts far less than 2^53 ms"
    )]
    let seconds = ms as f64 / 1_000.0;
    Some(meters / seconds * 3.6)
}
