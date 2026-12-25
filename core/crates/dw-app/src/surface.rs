//! The warning before a stretch of rough surface. Unlike a bump it has a length: it is told of
//! before it starts, and nothing is said once the driver is on it.

use dw_geo::{Kph, Meters};
use dw_route::RoadLimits;

use crate::alerts::{HazardAhead, HazardKind};

#[derive(Debug, Clone, Copy, Default)]
pub(crate) struct RoughWarning {
    /// Where the last stretch told of ends. One that starts before this was already told.
    told_to: Option<f64>,
}

impl RoughWarning {
    /// The kind and the length of the stretch to tell the driver of now, once for each.
    pub(crate) fn advance(
        &mut self,
        limits: &RoadLimits,
        along: Meters,
        speed: Kph,
    ) -> Option<(HazardKind, Meters)> {
        let next = limits.next_rough(along)?;
        let kind = HazardKind::of(next.kind);
        let near = next.from.get() - along.get() <= kind.warn_distance(speed);
        let told = self.told_to.is_some_and(|to| next.from.get() < to);
        if !near || told {
            return None;
        }
        self.told_to = Some(next.to.get());
        Some((kind, Meters::new(next.to.get() - next.from.get())))
    }

    /// The stretch the driver was told of and has not reached yet.
    pub(crate) fn ahead(self, limits: &RoadLimits, along: Meters) -> Option<HazardAhead> {
        let next = limits.next_rough(along)?;
        self.told_to
            .filter(|&to| next.from.get() < to)
            .map(|_| HazardAhead {
                kind: HazardKind::of(next.kind),
                distance: Meters::new(next.from.get() - along.get()),
                length: Some(Meters::new(next.to.get() - next.from.get())),
            })
    }
}
