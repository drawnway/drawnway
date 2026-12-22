//! Where the road of a line is rough, from the surface the map service gives for each road it
//! matched. It comes in the same answer as the speed limits, see [`crate::road_limits_request`].

use dw_geo::Meters;
use serde_json::Value;

use crate::road_limits::{Span, filled_from, spans_of};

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
        .map(stretch_of)
        .collect()
}

/// The stretches `told` by an answer, with those known from `before` where the answer has a gap.
/// All are in route order and do not overlap.
pub(crate) fn rough_filled(
    told: &[RoughStretch],
    before: &[RoughStretch],
    gaps: &[(Meters, Meters)],
) -> Vec<RoughStretch> {
    let spans = |stretches: &[RoughStretch]| -> Vec<Span<SurfaceKind>> {
        let span = |stretch: &RoughStretch| Span {
            from: stretch.from,
            to: stretch.to,
            of: stretch.kind,
        };
        stretches.iter().map(span).collect()
    };
    filled_from(spans(told), &spans(before), gaps, ROUGH_GAP_M)
        .into_iter()
        .take(MAX_ROUGH)
        .map(stretch_of)
        .collect()
}

const fn stretch_of(span: Span<SurfaceKind>) -> RoughStretch {
    RoughStretch {
        from: span.from,
        to: span.to,
        kind: span.of,
    }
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
