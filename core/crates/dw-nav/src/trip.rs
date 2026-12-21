use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Nearby, Seconds};
use dw_route::Route;

use crate::{Fix, RouteKind, Stage};

/// How much the position along the route can be trusted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Confidence {
    High,
    /// Fixes are being ignored, or a jump along the route is waiting to be confirmed.
    Low,
}

/// Where the driver is on the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Cursor {
    pub along: Meters,
    /// The position on the route line.
    pub snapped: LatLng,
    /// The direction of the route at that position.
    pub bearing: Bearing,
    pub speed: Kph,
    /// Position in the route's list of the next maneuver ahead.
    pub next_maneuver: usize,
    pub confidence: Confidence,
}

/// Whether the driver is on the route.
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum Deviation {
    OnRoute,
    /// Beyond the threshold, not yet for long enough to say so.
    Leaving {
        fixes: u32,
    },
    OffRoute,
}

/// A jump along the route that is waiting for more fixes before it is believed.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct PendingJump {
    pub along: f64,
    pub confirmations: u32,
}

/// The time left as it was last worked out.
#[derive(Debug, Clone, Copy, PartialEq)]
pub(crate) struct TimeLeft {
    pub seconds: f64,
    /// The time of the fix it was worked out at.
    pub at_ms: u64,
}

/// The state of one drive along one route. Small on purpose: the geometry lives in the route.
#[derive(Debug, Clone)]
pub struct Trip {
    pub(crate) route: Arc<Route>,
    pub(crate) kind: RouteKind,
    pub(crate) cursor: Option<Cursor>,
    pub(crate) deviation: Deviation,
    pub(crate) last_fix: Option<Fix>,
    pub(crate) rejected_in_a_row: u32,
    pub(crate) pending_jump: Option<PendingJump>,
    pub(crate) reversing_since_ms: Option<u64>,
    pub(crate) wrong_way_reported: bool,
    pub(crate) progress_m: f64,
    pub(crate) arrived: bool,
    /// The last stage announced, and for which maneuver.
    pub(crate) announced: Option<(usize, Stage)>,
    /// The speed shown, in meters per second, smoothed over the last readings.
    pub(crate) shown_speed_mps: Option<f64>,
    /// The driver's usual speed while moving, in meters per second.
    pub(crate) pace_mps: Option<f64>,
    pub(crate) time_left: Option<TimeLeft>,
    /// The time of the first fix the trip accepted.
    pub(crate) started_ms: Option<u64>,
    /// Buffers for the search around each fix, kept so that a fix allocates nothing.
    pub(crate) nearby: Nearby,
}

impl Trip {
    #[must_use]
    pub fn new(route: Arc<Route>, kind: RouteKind) -> Self {
        Self {
            route,
            kind,
            cursor: None,
            deviation: Deviation::OnRoute,
            last_fix: None,
            rejected_in_a_row: 0,
            pending_jump: None,
            reversing_since_ms: None,
            wrong_way_reported: false,
            progress_m: 0.0,
            arrived: false,
            announced: None,
            shown_speed_mps: None,
            pace_mps: None,
            time_left: None,
            started_ms: None,
            nearby: Nearby::default(),
        }
    }

    #[must_use]
    pub fn route(&self) -> &Arc<Route> {
        &self.route
    }

    #[must_use]
    pub fn kind(&self) -> RouteKind {
        self.kind
    }

    /// The position on the route, once a first fix has been matched.
    #[must_use]
    pub fn cursor(&self) -> Option<&Cursor> {
        self.cursor.as_ref()
    }

    #[must_use]
    pub fn deviation(&self) -> Deviation {
        self.deviation
    }

    #[must_use]
    pub fn has_arrived(&self) -> bool {
        self.arrived
    }

    /// Distance left to the end of the route.
    #[must_use]
    pub fn remaining(&self) -> Meters {
        let length = self.route.line().length();
        self.cursor.map_or(length, |cursor| {
            Meters::new((length.get() - cursor.along.get()).max(0.0))
        })
    }

    /// The driving time left to the end of the route, once a position is known. It is an
    /// estimate from the driver's own pace, and it only counts down between two estimates.
    #[must_use]
    pub fn time_left(&self) -> Option<Seconds> {
        let left = self.time_left?;
        let now_ms = self.last_fix.map_or(left.at_ms, |fix| fix.time_ms);
        let passed = millis_as_seconds(now_ms.saturating_sub(left.at_ms));
        Some(Seconds::new((left.seconds - passed).max(0.0)))
    }

    /// The distance driven along the route so far.
    #[must_use]
    pub fn driven(&self) -> Meters {
        Meters::new(self.progress_m)
    }

    /// The time since the first position of the trip.
    #[must_use]
    pub fn elapsed(&self) -> Seconds {
        let (Some(started), Some(last)) = (self.started_ms, self.last_fix) else {
            return Seconds::ZERO;
        };
        Seconds::new(millis_as_seconds(last.time_ms.saturating_sub(started)))
    }
}

pub(crate) fn millis_as_seconds(millis: u64) -> f64 {
    #[expect(
        clippy::cast_precision_loss,
        reason = "durations stay far below 2^53 ms"
    )]
    let seconds = millis as f64 / 1000.0;
    seconds
}
