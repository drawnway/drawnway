//! A drive with no route: the points of the area around the vehicle, read again as it moves,
//! and what the map draws of roadside points.

use std::sync::Arc;

use dw_app::{CameraRule, Input, shown_cameras, shown_red_lights, step};
use dw_geo::{LatLng, Timestamp};
use dw_route::{
    RoadPoints, closed_roads_around, read_road_here, road_points_around, road_tiles_around,
};

use crate::{
    Core, CoreError, Point, RoadMarks, RoadTile, RouteOptions, SignStyle, Update, advance,
};

/// The files of the roadside data wanted for where the vehicle is.
#[derive(Debug, Clone, uniffi::Record)]
pub struct AroundDue {
    /// Where they are wanted for, to hand back with them.
    pub at: Point,
    pub tiles: Vec<RoadTile>,
}

impl AroundDue {
    fn of(at: LatLng) -> Self {
        Self {
            at: at.into(),
            tiles: road_tiles_around(at)
                .into_iter()
                .map(RoadTile::from)
                .collect(),
        }
    }
}

impl From<dw_route::RoadTile> for RoadTile {
    fn from(tile: dw_route::RoadTile) -> Self {
        Self {
            x: tile.x,
            y: tile.y,
        }
    }
}

impl RoadMarks {
    pub(crate) fn of(points: &RoadPoints) -> Self {
        let point = |position: LatLng| Point {
            lat: position.lat(),
            lng: position.lng(),
        };
        Self {
            cameras: shown_cameras(points)
                .iter()
                .map(|camera| point(camera.position))
                .collect(),
            red_lights: shown_red_lights(points)
                .iter()
                .copied()
                .map(point)
                .collect(),
            zones: if CameraRule::of(&points.countries) == CameraRule::Exact {
                let gates = points.zone_starts.iter().chain(&points.zone_ends);
                gates.map(|gate| point(gate.position)).collect()
            } else {
                Vec::new()
            },
            signals: points.signals.iter().copied().map(point).collect(),
            bumps: points.bumps.iter().copied().map(point).collect(),
            crossings: points.crossings.iter().copied().map(point).collect(),
            sign_style: dw_route::SignStyle::shared(&points.countries).map(SignStyle::from),
        }
    }
}

#[uniffi::export]
impl Core {
    /// Starts a drive with no route. A trip in progress is replaced. It ends with
    /// [`Self::stop_trip`].
    pub fn start_free_drive(&self, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::StartFreeDrive, now_ms)
    }

    /// What to read now, on a drive with no route. None while what was read still serves.
    #[must_use]
    pub fn around_due(&self) -> Option<AroundDue> {
        Some(AroundDue::of(self.lock().model.points_due()?))
    }

    /// The files of closed roads to read now, on a drive with no route: for the same tiles as
    /// those of the points. None while what was read still serves.
    #[must_use]
    pub fn closed_due(&self) -> Option<AroundDue> {
        Some(AroundDue::of(self.lock().model.closed_due()?))
    }

    /// What to ask the router on the device now about the road the vehicle is on, on a drive with
    /// no route. None while the last answer serves. Each question is given once.
    #[must_use]
    pub fn road_here_query(&self) -> Option<String> {
        self.lock().model.ask_road_here()
    }

    /// Takes the answer to [`Self::road_here_query`]. An empty one says there was none.
    pub fn set_road_here(&self, answer: &[u8], now_ms: u64) {
        step(
            &mut self.lock().model,
            Input::SetLimitHere(read_road_here(answer)),
            Timestamp::new(now_ms),
        );
    }

    /// Takes the files [`Self::around_due`] named, with the place it named. Answers with what
    /// the map draws.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when a file is not one of the roadside data,
    /// [`CoreError::BadPlace`] when the place is not on Earth.
    #[expect(
        clippy::needless_pass_by_value,
        reason = "the binding hands a list over by value"
    )]
    pub fn set_around_tiles(
        &self,
        files: Vec<Vec<u8>>,
        at: Point,
        now_ms: u64,
    ) -> Result<RoadMarks, CoreError> {
        let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
        let files: Vec<&[u8]> = files.iter().map(Vec::as_slice).collect();
        // The files are read with the core free: a position must not wait for it.
        let points = Arc::new(road_points_around(&files, at)?);
        let marks = RoadMarks::of(&points);
        step(
            &mut self.lock().model,
            Input::SetAroundPoints { points, at },
            Timestamp::new(now_ms),
        );
        Ok(marks)
    }

    /// Takes the files of closed roads for the tiles [`Self::closed_due`] named, with the place
    /// it named, for the vehicle of `options`.
    ///
    /// # Errors
    /// [`CoreError::BadRouteFile`] when a file is not one of closed roads,
    /// [`CoreError::BadPlace`] when the place is not on Earth.
    #[expect(
        clippy::needless_pass_by_value,
        reason = "the binding hands a list over by value"
    )]
    pub fn set_closed_around(
        &self,
        files: Vec<Vec<u8>>,
        at: Point,
        options: RouteOptions,
        now_ms: u64,
    ) -> Result<(), CoreError> {
        let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
        let files: Vec<&[u8]> = files.iter().map(Vec::as_slice).collect();
        // Read with the core free, as the points are.
        let roads = Arc::new(closed_roads_around(&files, at, options.into())?);
        step(
            &mut self.lock().model,
            Input::SetClosedAround { roads, at },
            Timestamp::new(now_ms),
        );
        Ok(())
    }
}
