//! Where the road of a line is rough, from the surface the map service gives for each road it
//! matched. It comes in the same answer as the speed limits, see [`crate::road_limits_request`].

use dw_geo::Meters;
use serde_json::Value;

use crate::road_limits::spans_of;

/// A shorter stretch is crossed before slowing for it would matter, and is often a patch at a
/// junction.
const MIN_ROUGH_M: f64 = 100.0;
/// Rough stretches of one kind closer than this are one: a bridge or a paved crossing in a dirt
/// road must not have the driver warned again.
const ROUGH_GAP_M: f64 = 100.0;
/// As many as the limits.
pub(crate) const MAX_ROUGH: usize = 5_000;

/// What makes a road rough to drive on.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SurfaceKind {
    Unpaved,
    /// Paved and rough, which in `OpenStreetMap` is mostly cobblestone or sett.
    RoughPaving,
}

/// One stretch of the line with a rough surface.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct RoughStretch {
    pub from: Meters,
    pub to: Meters,
    pub kind: SurfaceKind,
}

/// The surface of one road of the answer. A road with none told, or with a smooth one, gives
/// nothing.
pub(crate) fn surface_of(edge: &Value) -> Option<SurfaceKind> {
    match edge.get("surface")?.as_str()? {
        "compacted" | "dirt" | "gravel" | "path" => Some(SurfaceKind::Unpaved),
        "paved_rough" => Some(SurfaceKind::RoughPaving),
        _ => None,
    }
}

/// The stretches of the surfaces found at the points `along` the line.
pub(crate) fn rough_stretches(
    points: impl Iterator<Item = (f64, Option<SurfaceKind>)>,
    end: f64,
) -> Vec<RoughStretch> {
    spans_of(points, end, MIN_ROUGH_M, ROUGH_GAP_M)
        .into_iter()
        .take(MAX_ROUGH)
        .map(|span| RoughStretch {
            from: span.from,
            to: span.to,
            kind: span.of,
        })
        .collect()
}

/// The stretches `told` by an answer, with those known from `before` where the answer has a gap.
/// Both are in route order and do not overlap, and neither do the gaps.
pub(crate) fn filled_from(
    told: &[RoughStretch],
    before: &[RoughStretch],
    gaps: &[(Meters, Meters)],
) -> Vec<RoughStretch> {
    let mut next_gap = 0;
    let mut all = told.to_vec();
    for stretch in before {
        // Those that end before this stretch are of no use to the ones after it either.
        let passed = |gap: &(Meters, Meters)| gap.1.get() <= stretch.from.get();
        next_gap += gaps
            .iter()
            .skip(next_gap)
            .take_while(|gap| passed(gap))
            .count();
        let within = gaps
            .iter()
            .skip(next_gap)
            .take_while(|gap| gap.0.get() < stretch.to.get());
        all.extend(within.map(|&(from, to)| RoughStretch {
            from: Meters::new(from.get().max(stretch.from.get())),
            to: Meters::new(to.get().min(stretch.to.get())),
            kind: stretch.kind,
        }));
    }
    all.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut filled: Vec<RoughStretch> = Vec::with_capacity(all.len());
    for mut stretch in all {
        if let Some(last) = filled.last_mut() {
            if last.kind == stretch.kind && stretch.from.get() - last.to.get() <= ROUGH_GAP_M {
                last.to = Meters::new(last.to.get().max(stretch.to.get()));
                continue;
            }
            stretch.from = Meters::new(stretch.from.get().max(last.to.get()));
        }
        if stretch.from.get() < stretch.to.get() {
            filled.push(stretch);
        }
    }
    // What a gap cut out of a stretch can be too short to matter by itself.
    filled.retain(|stretch| stretch.to.get() - stretch.from.get() >= MIN_ROUGH_M);
    filled.truncate(MAX_ROUGH);
    filled
}

/// The letter of a kind in the kept form.
pub(crate) const fn kept_letter(kind: SurfaceKind) -> char {
    match kind {
        SurfaceKind::Unpaved => 'u',
        SurfaceKind::RoughPaving => 'r',
    }
}

/// One rough line of the kept form: `from,to,u` or `r`, in whole meters.
pub(crate) fn kept_rough(row: &str) -> Option<RoughStretch> {
    let mut fields = row.split(',');
    let mut number = || fields.next()?.parse::<u32>().ok();
    let (from, to) = (number()?, number()?);
    let kind = match (fields.next()?, fields.next()) {
        ("u", None) => SurfaceKind::Unpaved,
        ("r", None) => SurfaceKind::RoughPaving,
        _ => return None,
    };
    Some(RoughStretch {
        from: Meters::new(f64::from(from)),
        to: Meters::new(f64::from(to)),
        kind,
    })
}
