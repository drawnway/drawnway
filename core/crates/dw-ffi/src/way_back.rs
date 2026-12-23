//! The way back to the line, as other languages ask for it. The request is made once, when
//! the driver asks, and the answer is only drawn: the route followed is not touched.

use dw_app::Input;
use dw_geo::LatLng;
use dw_nav::Trip;
use dw_route::way_back_request;

use crate::avoid_street::{AvoidedStreet, known};
use crate::{Core, CoreError, Point, RouteOptions, Update, advance, road_leg};

/// What came of the answer of the route service.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct WayBackAnswer {
    /// The path to draw. Empty when it is no longer wanted.
    pub path: Vec<Point>,
    /// The drive as it is with the answer taken, to be handled like any other.
    pub update: Update,
}

#[uniffi::export]
impl Core {
    /// The body to send the route service for a way back to the line, staying off the road
    /// nearest each of the `avoided` points. None when the driver is not off a route.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] when an avoided point is not on Earth.
    pub fn way_back_request(
        &self,
        options: RouteOptions,
        avoided: Vec<Point>,
        streets: Vec<AvoidedStreet>,
    ) -> Result<Option<String>, CoreError> {
        let mut away = avoided
            .into_iter()
            .map(|point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace))
            .collect::<Result<Vec<_>, _>>()?;
        let streets = known(streets)?;
        let ask = {
            let state = self.lock();
            let trip = state.model.trip().filter(|_| !state.model.is_paused());
            trip.and_then(Trip::way_back_ask)
        };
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

    /// Takes the answer of the route service and gives the path to draw: the one held, which is
    /// an earlier one when the driver is no longer where this one starts. None when the driver
    /// is back on the line, stopped, or somewhere else by now.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when the answer holds no line.
    pub fn take_way_back(&self, answer: &[u8], now_ms: u64) -> Result<WayBackAnswer, CoreError> {
        let line = road_leg(answer)?
            .iter()
            .map(|point| LatLng::new(point.lat, point.lng).map_err(|_| CoreError::BadPlace))
            .collect::<Result<Vec<_>, _>>()?;
        let mut state = self.lock();
        let update = advance(&mut state, Input::SetWayBack(line), now_ms);
        let held = state.model.trip().and_then(Trip::way_back_path);
        let path = held
            .unwrap_or_default()
            .iter()
            .copied()
            .map(Point::from)
            .collect();
        drop(state);
        Ok(WayBackAnswer { path, update })
    }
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
            vehicle_kind: VehicleKind::Car,
            vehicle: None,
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
            core.way_back_request(options(), Vec::new(), Vec::new())
                .unwrap(),
            None
        );
        assert_eq!(core.take_way_back(ANSWER, 11_500).unwrap().path, []);
        let before = core.lock().route.clone().unwrap();

        let mut last = None;
        for step in 1..=10_u32 {
            let lng = 0.001 + 0.000_08 * f64::from(step);
            last = go(u64::from(step) + 11, 0.0001 * f64::from(step), lng).drive;
        }
        assert!(last.unwrap().off_route);
        let asked = core
            .way_back_request(options(), Vec::new(), Vec::new())
            .unwrap();
        assert!(asked.unwrap().contains(r#""heading_tolerance""#));
        assert_eq!(core.take_way_back(ANSWER, 22_000).unwrap().path.len(), 3);
        assert!(go(23, 0.001, 0.002).drive.unwrap().way_back);
        assert!(Arc::ptr_eq(&core.lock().route.clone().unwrap(), &before));
    }

    #[test]
    fn an_answer_with_no_line_is_an_error() {
        let core = Core::new("en").unwrap();
        assert!(core.take_way_back(b"{}", 0).is_err());
    }
}
