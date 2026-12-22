//! The speed limits, rough surfaces and hard junctions along the loaded route: asked of the
//! map service once, and kept by the app as bytes only the core reads.

use std::sync::Arc;

use dw_app::{Input, RoadLimitShown, step};
use dw_geo::Timestamp;
use dw_route::{RoadLimits, Route, read_road_limits, road_limits_request};

use crate::{Core, CoreError, State, Update, advance};

impl State {
    /// Hands the limits of the loaded route to a trip that follows that route.
    pub(crate) fn follow_limits(&mut self, now_ms: u64) {
        if self
            .route
            .as_ref()
            .is_some_and(|route| self.is_driving(route))
        {
            self.hand_limits(now_ms);
        }
    }

    fn is_driving(&self, route: &Arc<Route>) -> bool {
        self.model
            .trip()
            .is_some_and(|trip| Arc::ptr_eq(trip.route(), route))
    }

    fn hand_limits(&mut self, now_ms: u64) {
        if let (Some(route), Some(limits)) = (self.route.clone(), self.limits.clone()) {
            // Nothing is said or shown from this alone.
            step(
                &mut self.model,
                Input::SetRoadLimits { route, limits },
                Timestamp::new(now_ms),
            );
        }
    }
}

impl Core {
    fn loaded_route(&self) -> Result<Arc<Route>, CoreError> {
        self.lock().route.clone().ok_or(CoreError::NoRoute)
    }

    /// Keeps limits read for `route`, unless another route was loaded while they were read,
    /// and adds the junctions they tell of to its maneuvers.
    fn keep_limits(&self, route: &Arc<Route>, limits: RoadLimits, now_ms: u64) {
        let told = Arc::new(route.with_decisions(limits.decisions()));
        let mut state = self.lock();
        if state
            .route
            .as_ref()
            .is_some_and(|loaded| Arc::ptr_eq(loaded, route))
        {
            let driving = state.is_driving(route);
            state.route = Some(told);
            state.limits = Some(Arc::new(limits));
            if driving {
                state.hand_limits(now_ms);
            }
        }
    }
}

#[uniffi::export]
impl Core {
    /// What to ask the map service for the speed limits along the loaded route. Absent with
    /// no route loaded.
    #[must_use]
    pub fn road_limits_request(&self) -> Option<String> {
        self.loaded_route()
            .ok()
            .map(|route| road_limits_request(route.line()))
    }

    /// Takes the answer to [`Self::road_limits_request`] for the loaded route, and gives back
    /// what to keep for [`Self::restore_road_limits`].
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, and [`CoreError::BadRouteFile`] when the
    /// answer is not one for this route.
    pub fn take_road_limits(&self, answer: &[u8], now_ms: u64) -> Result<Vec<u8>, CoreError> {
        let route = self.loaded_route()?;
        let limits = read_road_limits(answer, route.line())?;
        let kept = limits.to_bytes();
        self.keep_limits(&route, limits, now_ms);
        Ok(kept)
    }

    /// Takes limits kept from before for the loaded route. False when they were kept without
    /// the surfaces or the junctions of the road: they are in use, and the map service is still to be asked.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, and [`CoreError::BadRouteFile`] when what
    /// was kept is damaged or belongs to another line.
    pub fn restore_road_limits(&self, kept: &[u8], now_ms: u64) -> Result<bool, CoreError> {
        let route = self.loaded_route()?;
        let limits = RoadLimits::from_bytes(kept, route.line())?;
        let whole = limits.is_whole();
        self.keep_limits(&route, limits, now_ms);
        Ok(whole)
    }

    /// Whether the limit of the road is shown and, with `estimates`, also the default of the
    /// country where the map has no limit.
    pub fn set_road_limit_shown(&self, on: bool, estimates: bool, now_ms: u64) -> Update {
        let shown = match (on, estimates) {
            (false, _) => RoadLimitShown::Nothing,
            (true, false) => RoadLimitShown::Signed,
            (true, true) => RoadLimitShown::SignedAndEstimated,
        };
        advance(&mut self.lock(), Input::SetRoadLimitShown(shown), now_ms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LocationFix, RoadLimit};

    /// About 556 m eastwards on the equator.
    const ROUTE: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;

    fn answer(core: &Core) -> Vec<u8> {
        let points = core
            .road_limits_request()
            .unwrap()
            .matches(r#""lat""#)
            .count();
        let matched = vec![r#"{"type":"matched","edge_index":0}"#; points];
        format!(
            r#"{{"edges":[{{"speed_limit":50,"surface":"paved_smooth","use":"road","begin_heading":90}}],"matched_points":[{}]}}"#,
            matched.join(",")
        )
        .into_bytes()
    }

    fn drive_on(core: &Core, now_ms: u64) -> Option<RoadLimit> {
        let fix = LocationFix {
            lat: 0.0,
            lng: 0.001,
            accuracy_m: 5.0,
            speed_mps: Some(10.0),
            bearing_deg: Some(90.0),
            time_ms: now_ms,
        };
        core.location(fix, now_ms)
            .drive
            .and_then(|drive| drive.road_limit)
    }

    #[test]
    fn the_limit_is_shown_whether_it_came_before_or_after_the_start() {
        let core = Core::new("en").unwrap();
        core.load_route(ROUTE, false).unwrap();
        let kept = core.take_road_limits(&answer(&core), 0).unwrap();
        core.start_trip(0).unwrap();
        let limit = Some(RoadLimit {
            kph: 50,
            estimated: false,
        });
        assert_eq!(drive_on(&core, 1_000), limit);

        core.load_route(ROUTE, false).unwrap();
        core.follow_loaded_route(2_000).unwrap();
        assert_eq!(drive_on(&core, 3_000), None);
        assert!(core.restore_road_limits(&kept, 3_500).unwrap());
        assert_eq!(drive_on(&core, 4_000), limit);
    }

    #[test]
    fn limits_kept_without_surfaces_are_used_and_told_apart() {
        let core = Core::new("en").unwrap();
        core.load_route(ROUTE, false).unwrap();

        let whole = core.restore_road_limits(b"dwlimits1,556\n0,500,50,s\n", 0);

        assert!(!whole.unwrap());
        core.start_trip(0).unwrap();
        assert_eq!(drive_on(&core, 1_000).map(|limit| limit.kph), Some(50));
    }

    #[test]
    fn limits_need_a_route_and_an_answer_for_it() {
        let core = Core::new("en").unwrap();
        assert_eq!(core.road_limits_request(), None);
        assert!(matches!(
            core.restore_road_limits(b"", 0),
            Err(CoreError::NoRoute)
        ));

        core.load_route(ROUTE, false).unwrap();
        assert!(core.take_road_limits(b"{}", 0).is_err());
        assert!(core.restore_road_limits(b"not limits", 0).is_err());
    }
}
