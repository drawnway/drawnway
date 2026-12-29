//! The way back to the line, as other languages ask for it. When to ask is in the drive state,
//! as `way_back_due` and `way_back_offered`. The answer is a leg of its own: the route followed
//! is not touched. A calculated route is asked for again whole instead, and taken with
//! [`Core::follow_loaded_route`]. Both kinds of request are told here, with their errors.

use dw_app::Input;
use dw_app::WayBackMode as AppWayBackMode;
use dw_geo::{LatLng, Meters, Polyline};
use dw_nav::{Trip, spares_a_loop};
use dw_route::way_back_request;

use crate::avoid_street::{AvoidedStreet, known};
use crate::{Core, CoreError, Point, RouteOptions, State, Update, advance, road_leg};

/// What is done when the driver leaves the route.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WayBackMode {
    /// A way back is asked for at once.
    Automatic,
    /// Only when the driver taps the button.
    Ask,
    /// Nothing is asked for: the route is pointed at.
    Never,
}

impl From<WayBackMode> for AppWayBackMode {
    fn from(mode: WayBackMode) -> Self {
        match mode {
            WayBackMode::Automatic => Self::Automatic,
            WayBackMode::Ask => Self::Ask,
            WayBackMode::Never => Self::Never,
        }
    }
}

/// All a way back keeps off. What else is to be left out of the request, such as areas, is a
/// field here, and goes into the body in [`Core::way_back_request`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KeptOff {
    /// The road nearest each of these is avoided.
    pub points: Vec<Point>,
    pub streets: Vec<AvoidedStreet>,
}

/// What came of the answer of the route service.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct WayBackAnswer {
    /// The path to draw. Empty when it is no longer wanted.
    pub path: Vec<Point>,
    /// Of two answers, the one asked for with a place is the one taken.
    pub past: bool,
    /// The drive as it is with the answer taken, to be handled like any other.
    pub update: Update,
}

#[uniffi::export]
impl Core {
    /// What is done when the driver leaves the route.
    pub fn set_way_back_mode(&self, mode: WayBackMode, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetWayBackMode(mode.into()), now_ms)
    }

    /// Tells that the route service is being asked for a way back, by itself or by a tap.
    pub fn way_back_asked(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::WayBackAsked, now_ms)
    }

    /// Tells that it gave none: no network, an error, or no road there.
    pub fn way_back_failed(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::WayBackFailed, now_ms)
    }

    /// The way the vehicle moves, in degrees from north, while it is off a route and that is
    /// known. For [`road_route_request`](crate::road_route_request), so that a route
    /// calculated again does not begin with a U-turn.
    #[must_use]
    pub fn off_route_heading(&self) -> Option<f64> {
        let state = self.lock();
        let trip = state.model.trip().filter(|_| !state.model.is_paused());
        let heading = trip.and_then(Trip::away_at)?.1?;
        Some(heading.degrees())
    }

    /// The driver sees that the road ahead is closed. Gives the place, to be kept off in every
    /// request of this trip. The route is not touched: a way back joins it past that place.
    /// None off the route, with no line to follow, and at the end of the route. When there is
    /// no way out before that place, it is asked for again `further_m` ahead of it.
    #[must_use]
    pub fn mark_road_closed(&self, further_m: f64) -> Option<Point> {
        let further = Meters::new(further_m);
        self.lock().model.mark_closed(further).map(Point::from)
    }

    /// The body to send the route service for a way back to the line. None when the driver is
    /// not off a route. With `past_m`, from [`Self::way_back_loops`], the line is joined past it.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] when an avoided point is not on Earth.
    pub fn way_back_request(
        &self,
        options: RouteOptions,
        off: KeptOff,
        past_m: Option<f64>,
    ) -> Result<Option<String>, CoreError> {
        let mut away = off
            .points
            .into_iter()
            .map(|point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace))
            .collect::<Result<Vec<_>, _>>()?;
        let streets = known(off.streets)?;
        let ask = self.lock().model.way_back_ask(past_m.map(Meters::new));
        Ok(ask.map(|ask| {
            // The service takes a few: the nearest ones are those in the way.
            let near = |place: &LatLng| ask.from.distance_to(*place).get();
            away.sort_by(|a, b| near(a).total_cmp(&near(b)));
            way_back_request(
                (ask.from, ask.heading),
                (ask.to, ask.to_heading),
                options.into(),
                &away,
                &streets,
            )
        }))
    }

    /// Whether the answer meets the line ahead and then drives a loop to join it from behind:
    /// how far along the line it meets it, to ask again with. None when it is good as it is.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when the answer holds no line.
    pub fn way_back_loops(&self, answer: &[u8]) -> Result<Option<f64>, CoreError> {
        let path = leg_of(answer)?;
        let state = self.lock();
        let met = state
            .model
            .trip()
            .and_then(|trip| trip.way_back_loops(path));
        Ok(met.map(Meters::get))
    }

    /// Takes the answer of the route service and gives the path to draw: the one held, which is
    /// an earlier one when the driver is no longer where this one starts. None when the driver
    /// is back on the line, stopped, or somewhere else by now.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when the answer holds no line.
    pub fn take_way_back(&self, answer: &[u8], now_ms: u64) -> Result<WayBackAnswer, CoreError> {
        let line = leg_of(answer)?;
        Ok(taken(&mut self.lock(), Input::SetWayBack(line), now_ms))
    }

    /// The same with two answers: `past`, asked for with a place of [`Self::way_back_loops`],
    /// and `answer`, taken when the driver is no longer where the other begins. One call, so
    /// that no position comes between the choice and the taking.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when one holds no line.
    pub fn take_either_way_back(
        &self,
        answer: &[u8],
        past: &[u8],
        now_ms: u64,
    ) -> Result<WayBackAnswer, CoreError> {
        let (first, past) = (leg_of(answer)?, leg_of(past)?);
        let path = Polyline::new(past.clone());
        let mut state = self.lock();
        let trip = state.model.trip();
        let begins =
            matches!((trip, path), (Some(trip), Ok(path)) if trip.way_back_begins(&path).is_some());
        let input = if begins {
            Input::SetWayBackPast(past)
        } else {
            Input::SetWayBack(first)
        };
        let answer = taken(&mut state, input, now_ms);
        Ok(WayBackAnswer {
            past: begins,
            ..answer
        })
    }
}

/// Hands a path to the core and gives the one it holds then.
fn taken(state: &mut State, path: Input, now_ms: u64) -> WayBackAnswer {
    let update = advance(state, path, now_ms);
    let held = state.model.trip().and_then(Trip::way_back_path);
    WayBackAnswer {
        path: held
            .unwrap_or_default()
            .iter()
            .copied()
            .map(Point::from)
            .collect(),
        past: false,
        update,
    }
}

fn leg_of(answer: &[u8]) -> Result<Vec<LatLng>, CoreError> {
    road_leg(answer)?
        .iter()
        .map(|point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace))
        .collect()
}

/// Whether `other`, asked for with a place of [`Core::way_back_loops`], is shorter than `answer`
/// by a loop. An answer that goes nowhere spares nothing.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when one holds no line.
#[uniffi::export]
pub fn way_back_spares_a_loop(answer: &[u8], other: &[u8]) -> Result<bool, CoreError> {
    let paths = (
        Polyline::new(leg_of(answer)?),
        Polyline::new(leg_of(other)?),
    );
    Ok(matches!(paths, (Ok(answer), Ok(other)) if spares_a_loop(&answer, &other)))
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;

    use super::*;
    use crate::{LocationFix, RouteStyle, VehicleKind};

    const ROUTE: &[u8] = br#"<gpx version="1.1"><trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.005"/></trkseg></trk></gpx>"#;
    /// From (0.001, 0.002) east and then south back to the line, as the service writes it.
    const ANSWER: &[u8] = br#"{"trip":{"legs":[{"shape":"o}@_|B?o}@n}@?"}]}}"#;

    fn options() -> RouteOptions {
        RouteOptions {
            style: RouteStyle::Comfortable,
            avoid_highways: false,
            avoid_tolls: false,
            avoid_ferries: false,
            avoid_unpaved: false,
            vehicle_kind: VehicleKind::Car,
            vehicle: None,
            curves: None,
            aboard: 1,
        }
    }

    fn nothing() -> KeptOff {
        KeptOff {
            points: Vec::new(),
            streets: Vec::new(),
        }
    }

    #[test]
    fn it_is_asked_only_off_the_route_and_leaves_the_route_as_it_is() {
        let core = Core::new("en").unwrap();
        core.load_route(ROUTE, false).unwrap();
        core.start_trip(0).unwrap();
        let go = |second: u64, lat: f64, lng: f64| {
            let fix = LocationFix {
                lat,
                lng,
                accuracy_m: 5.0,
                speed_mps: Some(11.0),
                bearing_deg: None,
                time_ms: second * 1_000,
            };
            core.location(fix, second * 1_000)
        };
        for step in 0..=10_u32 {
            go(u64::from(step) + 1, 0.0, 0.0001 * f64::from(step));
        }
        assert_eq!(
            core.way_back_request(options(), nothing(), None).unwrap(),
            None
        );
        assert_eq!(core.off_route_heading(), None);
        assert_eq!(core.take_way_back(ANSWER, 11_500).unwrap().path, []);
        let before = core.lock().route.clone().unwrap();

        let mut last = None;
        let mut due = 0;
        for step in 1..=10_u32 {
            let lng = 0.001 + 0.000_08 * f64::from(step);
            last = go(u64::from(step) + 11, 0.0001 * f64::from(step), lng).drive;
            if last.as_ref().is_some_and(|drive| drive.way_back_due) {
                due += 1;
                core.way_back_asked((u64::from(step) + 11) * 1_000);
            }
        }
        assert!(last.unwrap().off_route);
        assert_eq!(due, 1);
        let asked = core.way_back_request(options(), nothing(), None).unwrap();
        assert!(asked.unwrap().contains(r#""heading_tolerance""#));
        // It was driving north east when it left.
        let heading = core.off_route_heading().unwrap();
        assert!((0.0..90.0).contains(&heading), "{heading}");
        // From (0.002, 0.002) on: too far from the driver, so the first one is taken instead of
        // ending the request with nothing.
        let far = br#"{"trip":{"legs":[{"shape":"_}B_|B?o}@"}]}}"#;
        let taken = core.take_either_way_back(ANSWER, far, 22_000).unwrap();
        assert_eq!((taken.path.len(), taken.past), (3, false));
        core.way_back_asked(22_100);
        let short = br#"{"trip":{"legs":[{"shape":"o}@_|B?o}@"}]}}"#;
        let taken = core.take_either_way_back(ANSWER, short, 22_200).unwrap();
        assert_eq!((taken.path.len(), taken.past), (2, true));
        core.way_back_asked(22_300);
        assert_eq!(core.take_way_back(ANSWER, 22_400).unwrap().path.len(), 3);
        assert!(go(23, 0.001, 0.002).drive.unwrap().way_back);
        assert!(Arc::ptr_eq(&core.lock().route.clone().unwrap(), &before));
    }

    #[test]
    fn only_a_calculated_route_followed_its_own_way_is_asked_for_again() {
        let calculated = String::from_utf8_lossy(ROUTE)
            .replace("<gpx ", r#"<gpx creator="Drawnway road route" "#)
            .into_bytes();
        let core = Core::new("en").unwrap();
        for (file, reversed, reroutes) in [
            (ROUTE, false, false),
            (calculated.as_slice(), false, true),
            (calculated.as_slice(), true, false),
        ] {
            core.load_route(file, reversed).unwrap();
            core.start_trip(0).unwrap();
            assert_eq!(core.lock().model.reroutes(), reroutes);
            // Loaded under a trip it is told apart too.
            core.follow_loaded_route(0, true).unwrap();
            assert_eq!(core.lock().model.reroutes(), reroutes);
        }
    }

    #[test]
    fn a_second_answer_is_taken_only_when_it_spares_a_loop() {
        // Its first two points only: 111 m less.
        let short = br#"{"trip":{"legs":[{"shape":"o}@_|B?o}@"}]}}"#;
        assert!(way_back_spares_a_loop(ANSWER, short).unwrap());
        assert!(!way_back_spares_a_loop(ANSWER, ANSWER).unwrap());
        assert!(!way_back_spares_a_loop(short, ANSWER).unwrap());
        assert!(way_back_spares_a_loop(ANSWER, b"{}").is_err());
        let core = Core::new("en").unwrap();
        assert_eq!(core.way_back_loops(ANSWER).unwrap(), None);
        assert!(core.way_back_loops(b"{}").is_err());
        assert!(core.take_either_way_back(ANSWER, b"{}", 0).is_err());
    }

    #[test]
    fn an_answer_with_no_line_is_an_error() {
        let core = Core::new("en").unwrap();
        assert!(core.take_way_back(b"{}", 0).is_err());
    }
}
