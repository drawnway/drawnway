use std::sync::Arc;

use dw_geo::{Bearing, Kph, LatLng, Meters, Nearby};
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
}
