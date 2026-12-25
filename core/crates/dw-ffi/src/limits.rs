//! The speed limits, rough surfaces and hard junctions along the loaded route: asked of the
//! map service once, and kept by the app as bytes only the core reads.

use std::sync::Arc;

use dw_app::{Input, RoadLimitShown, step};
use dw_geo::Timestamp;
use dw_route::{RoadLimits, Route, read_road_limits, road_limits_requests};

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

    pub(crate) fn is_driving(&self, route: &Arc<Route>) -> bool {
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
    /// The loaded route, if it is still the one of that `load`.
    pub(crate) fn route_of(&self, load: u64) -> Result<Arc<Route>, CoreError> {
        let state = self.lock();
        let route = state.route.clone().ok_or(CoreError::NoRoute)?;
        if state.load == load {
            Ok(route)
        } else {
            Err(CoreError::OtherRoute)
        }
    }

    /// What is already known of the road of the route of a `load`.
    fn limits_of(&self, load: u64) -> Option<Arc<RoadLimits>> {
        let state = self.lock();
        state.limits.clone().filter(|_| state.load == load)
    }

    /// Keeps limits read for the route of a `load`, unless another was loaded while they were
    /// read, and adds the junctions they tell of to its maneuvers.
    fn keep_limits(
        &self,
        load: u64,
        route: &Arc<Route>,
        limits: RoadLimits,
        now_ms: u64,
    ) -> Result<(), CoreError> {
        let told = Arc::new(route.with_road_facts(&limits));
        let mut state = self.lock();
        if state.load != load {
            return Err(CoreError::OtherRoute);
        }
        let driving = state
            .route
            .as_ref()
            .is_some_and(|loaded| state.is_driving(loaded));
        state.route = Some(told);
        state.limits = Some(Arc::new(limits));
        if driving {
            state.hand_limits(now_ms);
        }
        drop(state);
        Ok(())
    }
}

#[uniffi::export]
impl Core {
    /// How many places along the route of a `load` ask something of the driver, as far as is
    /// known now: the junctions of the map add to what the line alone told. Absent when it is
    /// not the one loaded.
    #[must_use]
    pub fn route_turns(&self, load: u64) -> Option<u32> {
        self.route_of(load)
            .ok()
            .map(|route| u32::try_from(route.turn_count()).unwrap_or(u32::MAX))
    }

    /// What to ask the map service for the speed limits along the route of a `load`, as told
    /// in [`RouteInfo::load`](crate::RouteInfo::load). Absent when it is not the one loaded.
    #[must_use]
    pub fn road_limits_requests(&self, load: u64) -> Option<Vec<String>> {
        self.route_of(load)
            .ok()
            .map(|route| road_limits_requests(route.line()))
    }

    /// Takes the answer to [`Self::road_limits_requests`] for the same `load`, and gives back
    /// what to keep for [`Self::restore_road_limits`].
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since, and [`CoreError::BadRouteFile`] when the answer is not one for this route.
    pub fn take_road_limits(
        &self,
        load: u64,
        answer: &[u8],
        now_ms: u64,
    ) -> Result<Vec<u8>, CoreError> {
        let route = self.route_of(load)?;
        let read = read_road_limits(answer, route.line())?;
        let before = self.limits_of(load);
        let limits = match before {
            Some(before) => read.or_known_from(&before),
            None => read,
        };
        let kept = limits.to_bytes();
        self.keep_limits(load, &route, limits, now_ms)?;
        Ok(kept)
    }

    /// Takes limits kept from before for the route of a `load`. False when they were kept
    /// without the surfaces or the junctions of the road: they are in use, and the map service
    /// is still to be asked.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since, and [`CoreError::BadRouteFile`] when what was kept is damaged or belongs
    /// to another line.
    pub fn restore_road_limits(
        &self,
        load: u64,
        kept: &[u8],
        now_ms: u64,
    ) -> Result<bool, CoreError> {
        let route = self.route_of(load)?;
        let limits = RoadLimits::from_bytes(kept, route.line())?;
        let whole = limits.is_whole();
        self.keep_limits(load, &route, limits, now_ms)?;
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

    /// Whether going over the signs of the road is warned of, also with no speed chosen.
    pub fn set_sign_warning(&self, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetSignWarning(on), now_ms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LocationFix, RoadLimit};

    /// About 556 m eastwards on the equator.
    const ROUTE: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;

    fn answer(core: &Core, load: u64) -> Vec<u8> {
        let points = core
            .road_limits_requests(load)
            .unwrap()
            .concat()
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
    fn an_answer_with_no_surfaces_keeps_those_known_from_before() {
        let core = Core::new("en").unwrap();
        let load = core.load_route(ROUTE, false).unwrap().load;
        let whole = answer(&core, load);
        let bare = String::from_utf8(whole.clone())
            .unwrap()
            .replace(r#""surface":"paved_smooth","#, "")
            .into_bytes();
        let kept = core.take_road_limits(load, &whole, 0).unwrap();

        let again = core.take_road_limits(load, &bare, 0).unwrap();
        assert_eq!(again, kept);

        // Nothing is carried over to another route.
        let load = core.load_route(ROUTE, false).unwrap().load;
        let alone = core.take_road_limits(load, &bare, 0).unwrap();
        assert!(!core.restore_road_limits(load, &alone, 0).unwrap());
    }

    #[test]
    fn the_limit_is_shown_whether_it_came_before_or_after_the_start() {
        let core = Core::new("en").unwrap();
        let load = core.load_route(ROUTE, false).unwrap().load;
        let kept = core
            .take_road_limits(load, &answer(&core, load), 0)
            .unwrap();
        core.start_trip(0).unwrap();
        let limit = Some(RoadLimit {
            kph: 50,
            estimated: false,
        });
        assert_eq!(drive_on(&core, 1_000), limit);

        let load = core.load_route(ROUTE, false).unwrap().load;
        core.follow_loaded_route(2_000, false).unwrap();
        assert_eq!(drive_on(&core, 3_000), None);
        assert!(core.restore_road_limits(load, &kept, 3_500).unwrap());
        assert_eq!(drive_on(&core, 4_000), limit);
    }

    #[test]
    fn limits_kept_without_surfaces_are_used_and_told_apart() {
        let core = Core::new("en").unwrap();
        let load = core.load_route(ROUTE, false).unwrap().load;

        let whole = core.restore_road_limits(load, b"dwlimits1,556\n0,500,50,s\n", 0);

        assert!(!whole.unwrap());
        core.start_trip(0).unwrap();
        assert_eq!(drive_on(&core, 1_000).map(|limit| limit.kph), Some(50));
    }

    #[test]
    fn limits_need_a_route_and_an_answer_for_it() {
        let core = Core::new("en").unwrap();
        assert_eq!(core.road_limits_requests(0), None);
        assert!(matches!(
            core.restore_road_limits(0, b"", 0),
            Err(CoreError::NoRoute)
        ));

        let load = core.load_route(ROUTE, false).unwrap().load;
        assert!(core.take_road_limits(load, b"{}", 0).is_err());
        assert!(core.restore_road_limits(load, b"not limits", 0).is_err());
    }

    #[test]
    fn an_answer_for_the_route_before_is_not_taken_for_the_one_loaded_now() {
        let core = Core::new("en").unwrap();
        let before = core.load_route(ROUTE, false).unwrap().load;
        let answer = answer(&core, before);
        let kept = core.take_road_limits(before, &answer, 0).unwrap();

        // The same line the other way round takes as many points and is as long.
        let now = core.load_route(ROUTE, true).unwrap().load;

        assert_eq!(core.road_limits_requests(before), None);
        assert!(matches!(
            core.take_road_limits(before, &answer, 0),
            Err(CoreError::OtherRoute)
        ));
        assert!(matches!(
            core.restore_road_limits(before, &kept, 0),
            Err(CoreError::OtherRoute)
        ));
        assert!(core.take_road_limits(now, &answer, 0).is_ok());
    }
}
