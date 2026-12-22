//! Chooses the position along the route for one fix.

use dw_geo::{Meters, Nearby, Projection};
use dw_route::Route;

use crate::{Fix, NavConfig};

/// What the matcher concluded for one fix.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) enum Match {
    /// A position consistent with where the driver was expected.
    Accepted(Projection),
    /// The only plausible position is far along the route from the expected one. It may be a
    /// loop, a return leg or a parallel stretch, so it needs confirming.
    Jump(Projection),
}

/// Where the driver was expected to be, from the previous position and speed.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct Expected {
    pub along: f64,
    /// Distance covered since the previous fix at the current speed.
    pub step: f64,
}

/// Matches a fix against the whole route, not only the part near the last position, so a drive
/// can start anywhere and a route can cross or repeat itself.
pub(crate) fn match_fix(
    route: &Route,
    fix: &Fix,
    expected: Option<Expected>,
    config: &NavConfig,
    nearby: &mut Nearby,
) -> Match {
    let line = route.line();
    let radius = config.search_radius_m.max(2.0 * fix.accuracy.get());
    route.near(fix.position, Meters::new(radius), nearby);
    let candidates = nearby.hits.as_slice();

    let heading = fix.bearing.filter(|_| {
        fix.speed
            .is_some_and(|speed| speed.meters_per_second() >= config.min_heading_speed_mps)
    });
    // How well a candidate fits what the receiver says now, whatever came before.
    let fit = |candidate: &Projection| {
        let heading_cost = heading.map_or(0.0, |heading| {
            heading.difference(line.bearing_at(candidate.along)) * config.heading_cost_m_per_degree
        });
        candidate.lateral.get() + heading_cost
    };
    let cost = |candidate: &Projection| {
        let continuity_cost = expected.map_or(0.0, |expected| {
            (candidate.along.get() - expected.along).abs() * config.continuity_cost
        });
        fit(candidate) + continuity_cost
    };

    // `Route::near` always gives one candidate; the type cannot say so.
    let Some(&fallback) = candidates.first() else {
        return Match::Accepted(line.project(fix.position));
    };
    let Some(expected) = expected else {
        return Match::Accepted(first_match(candidates, cost, fallback, config));
    };
    let jump_limit = config.jump_m.max(2.0 * expected.step);
    // One pass, one cost per candidate: the cheapest near the expected position and the
    // cheapest far from it. The earliest along the route wins a tie.
    let (mut near, mut far) = (None::<(f64, Projection)>, None::<(f64, Projection)>);
    for candidate in candidates {
        let is_jump = (candidate.along.get() - expected.along).abs() > jump_limit;
        let best = if is_jump { &mut far } else { &mut near };
        let candidate_cost = cost(candidate);
        if best.is_none_or(|(cheapest, _)| candidate_cost.total_cmp(&cheapest).is_lt()) {
            *best = Some((candidate_cost, *candidate));
        }
    }
    match (near, far) {
        // The vehicle heads the way of a far stretch and against the one it was expected
        // on: a road driven both ways, entered on the wrong side. Without this the near
        // stretch would be kept for good, since it is always near.
        (Some((_, near)), Some((_, far)))
            if heading.is_some() && fit(&far) + config.wrong_stretch_margin_m < fit(&near) =>
        {
            Match::Jump(far)
        }
        (Some((_, near)), _) => Match::Accepted(near),
        (None, Some((_, far))) => Match::Jump(far),
        (None, None) => Match::Accepted(fallback),
    }
}

/// With no history, candidates about as good as the best are equal and the earliest along the
/// route wins. A loop that ends where it starts is therefore entered at its start.
fn first_match(
    candidates: &[Projection],
    cost: impl Fn(&Projection) -> f64,
    fallback: Projection,
    config: &NavConfig,
) -> Projection {
    let best = candidates.iter().map(&cost).fold(f64::INFINITY, f64::min);
    candidates
        .iter()
        .find(|candidate| cost(candidate) <= best + config.first_match_tie_m)
        .copied()
        .unwrap_or(fallback)
}
