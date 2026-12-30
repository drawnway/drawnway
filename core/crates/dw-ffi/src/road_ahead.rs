//! The one thing ahead to warn of, and the road under the vehicle, as other languages ask for them.

use dw_app::CameraPlace;
use dw_geo::{Bearing, LatLng, Meters};

use crate::own_alerts::OwnAlertAhead;
use crate::{CameraAhead, HazardAhead, Point};

/// Which of the things on the road ahead is the one to warn of.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FirstAhead {
    Camera,
    Hazard,
    /// A mark of the driver's own.
    Own,
}

/// What to warn of first, wherever the trip is shown. None with nothing ahead.
#[uniffi::export]
pub fn first_ahead(
    camera: Option<CameraAhead>,
    hazard: Option<HazardAhead>,
    own: Option<OwnAlertAhead>,
) -> Option<FirstAhead> {
    let camera = camera.map(|camera| CameraPlace {
        distance: camera.distance_m.map(Meters::new),
        near: camera.near,
    });
    let hazard = hazard.map(|hazard| Meters::new(hazard.distance_m));
    let own = own.map(|own| Meters::new(own.distance_m));
    dw_app::first_ahead(camera, hazard, own).map(|first| match first {
        dw_app::FirstAhead::Camera => FirstAhead::Camera,
        dw_app::FirstAhead::Hazard => FirstAhead::Hazard,
        dw_app::FirstAhead::Own => FirstAhead::Own,
    })
}

/// A road of the map with a name, in the pieces the map has of it.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NamedRoad {
    pub name: String,
    pub lines: Vec<Vec<Point>>,
}

/// The named roads around the vehicle. Kept here from one position to the next, as they are many.
#[derive(Debug, uniffi::Object)]
pub struct NamedRoads {
    roads: Vec<dw_nav::NamedRoad>,
}

#[uniffi::export]
impl NamedRoads {
    #[uniffi::constructor]
    pub fn new(roads: Vec<NamedRoad>) -> Self {
        let on_map = |line: Vec<Point>| {
            line.into_iter()
                .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
                .collect()
        };
        let roads = roads
            .into_iter()
            .map(|road| dw_nav::NamedRoad {
                name: road.name,
                lines: road.lines.into_iter().map(on_map).collect(),
            })
            .collect();
        Self { roads }
    }

    /// The name of the road under `at` for a vehicle heading `heading_deg`. The one `shown` stays
    /// until another road is clearly nearer. None on a road with no name, and between roads.
    #[expect(
        clippy::needless_pass_by_value,
        reason = "the interface has no borrowed text that can be absent"
    )]
    pub fn under(&self, at: Point, heading_deg: f64, shown: Option<String>) -> Option<String> {
        let at = LatLng::new(at.lat, at.lng).ok()?;
        let heading = Bearing::new(heading_deg);
        dw_nav::road_under(&self.roads, at, heading, shown.as_deref()).map(str::to_owned)
    }
}
