//! Places that flood in heavy rain, for the platform that brings their files.

use std::sync::Arc;

use dw_app::{FloodsAround, Input};
use dw_geo::{Bearing, LatLng, Meters, Polyline};
use dw_route::{
    WeatherAhead as RouteWeatherAhead, road_tiles, road_tiles_around, same_weather_place,
};

use crate::electric::whole;
use crate::warnings::OfficialWarning;
use crate::weather::WeatherAhead;
use crate::{Core, CoreError, Point, RoadTile, places};

/// Long enough to be a line, and short enough to be one place.
const AROUND_LINE_M: f64 = 100.0;
/// More stretches than the wettest way has.
pub(crate) const MOST_AHEAD: usize = 1_000;

/// A stretch of the way, in meters along it.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FloodStretch {
    pub from_m: f64,
    pub to_m: f64,
}

impl From<FloodStretch> for dw_route::FloodStretch {
    fn from(part: FloodStretch) -> Self {
        Self {
            from: Meters::new(part.from_m),
            to: Meters::new(part.to_m),
        }
    }
}

impl From<dw_route::FloodStretch> for FloodStretch {
    fn from(part: dw_route::FloodStretch) -> Self {
        Self {
            from_m: part.from.get(),
            to_m: part.to.get(),
        }
    }
}

/// Who tells of a place that floods.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FloodSource {
    pub name: String,
    pub site: String,
    /// The day of the data, as the source writes it.
    pub date: String,
}

/// A place that floods, near the wet part of a way.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FloodPlace {
    /// The points of a road, or the corners of an area.
    pub points: Vec<Point>,
    pub is_area: bool,
    /// Its place among the sources.
    pub source: u32,
    /// Points of the way inside it. Empty for a place the way does not go through.
    pub driven: Vec<Point>,
}

/// What floods along a way.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Floods {
    /// In the order they are met.
    pub ahead: Vec<FloodStretch>,
    /// How far the way goes through them, in meters.
    pub flooded_m: f64,
    /// Where the way enters each of `ahead`, for a sign on the map.
    pub entered: Vec<Point>,
    pub places: Vec<FloodPlace>,
    pub sources: Vec<FloodSource>,
}

/// Where along a way it rains hard, or an official warning of flooding holds. A forecast made for
/// another way between the same places counts too, `scale` being how much longer this one is.
#[uniffi::export]
#[must_use]
pub fn wet_stretches(
    weather: Vec<WeatherAhead>,
    scale: f64,
    warnings: Vec<OfficialWarning>,
) -> Vec<FloodStretch> {
    let scaled = |at: Meters| Meters::new(at.get() * scale);
    let weather: Vec<RouteWeatherAhead> = weather
        .into_iter()
        .map(RouteWeatherAhead::from)
        .map(|ahead| RouteWeatherAhead {
            from: scaled(ahead.from),
            certain: scaled(ahead.certain),
            to: scaled(ahead.to),
            ..ahead
        })
        .collect();
    let warnings: Vec<_> = warnings.into_iter().map(Into::into).collect();
    let wet = dw_route::wet_stretches(&weather, &warnings);
    wet.into_iter().map(FloodStretch::from).collect()
}

/// A line around a place, to ask what floods there for who drives with no route: the weather is that
/// of the place, and [`floods_along`] looks some kilometers to each side.
///
/// # Errors
/// [`CoreError::BadPlace`] when the place is not on Earth.
#[uniffi::export]
pub fn line_around(at: Point) -> Result<Vec<Point>, CoreError> {
    let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
    // Toward the equator: a pole has nothing past it.
    let (toward, away) = if at.lat() > 0.0 {
        (180.0, 0.0)
    } else {
        (0.0, 180.0)
    };
    let end = |way| at.destination(Bearing::new(way), Meters::new(AROUND_LINE_M));
    // Two places in the question would tell that the driver is right between them.
    let end = Some(end(toward))
        .filter(|end| same_weather_place(at, *end))
        .unwrap_or_else(|| end(away));
    Ok(vec![at.into(), end.into()])
}

/// The files with what floods on the `wet` parts of a line.
///
/// # Errors
/// [`CoreError::BadPlace`] or a route error for points that make no line.
#[uniffi::export]
pub fn flood_tiles(line: Vec<Point>, wet: Vec<FloodStretch>) -> Result<Vec<RoadTile>, CoreError> {
    let line = whole(line)?;
    let parts = wet
        .into_iter()
        .filter_map(|part| part_of(&line, part))
        .flat_map(|part| {
            // Where the way begins the driver may still turn to any side.
            let around = part.points().first().map(|at| road_tiles_around(*at));
            road_tiles(&part)
                .into_iter()
                .chain(around.into_iter().flatten())
        });
    let mut tiles: Vec<RoadTile> = Vec::new();
    for tile in parts.map(RoadTile::from) {
        // A few dozen at most.
        if !tiles.contains(&tile) {
            tiles.push(tile);
        }
    }
    Ok(tiles)
}

fn part_of(line: &Polyline, part: FloodStretch) -> Option<Polyline> {
    let part = dw_route::FloodStretch::from(part);
    line.slice(part.from, part.to).ok()
}

/// The places of `files` that flood near the `wet` parts of a line, and where it goes through them.
///
/// # Errors
/// [`CoreError::BadPlace`] or a route error for points that make no line, and
/// [`CoreError::BadRouteFile`] for a file that is not one of places that flood.
#[expect(
    clippy::needless_pass_by_value,
    reason = "the binding hands a list over by value"
)]
#[uniffi::export]
pub fn floods_along(
    files: Vec<Vec<u8>>,
    line: Vec<Point>,
    wet: Vec<FloodStretch>,
) -> Result<Floods, CoreError> {
    let files: Vec<&[u8]> = files.iter().map(Vec::as_slice).collect();
    let wet: Vec<_> = wet.into_iter().map(Into::into).collect();
    let found = dw_route::floods_along(&files, &whole(line)?, &wet)?;
    let points = |list: Vec<LatLng>| -> Vec<Point> { list.into_iter().map(Point::from).collect() };
    let places = found.places.into_iter().map(|place| {
        let (shape, is_area) = match place.shape {
            dw_route::FloodShape::Road(points) => (points, false),
            dw_route::FloodShape::Area(corners) => (corners, true),
        };
        FloodPlace {
            points: points(shape),
            is_area,
            source: u32::try_from(place.source).unwrap_or(u32::MAX),
            driven: points(place.driven),
        }
    });
    let sources = found.sources.into_iter().map(|source| FloodSource {
        name: source.name,
        site: source.site,
        date: source.date,
    });
    Ok(Floods {
        ahead: found.ahead.into_iter().map(Into::into).collect(),
        flooded_m: found.flooded.get(),
        entered: points(found.entered),
        places: places.collect(),
        sources: sources.collect(),
    })
}

/// A route request that keeps off the places a way went through, as far as the service takes
/// them. None when there is nothing to keep off, as where the driver goes to such a place.
///
/// # Errors
/// [`CoreError::BadPlace`] for a point that is not on Earth.
#[uniffi::export]
pub fn off_floods(
    request: &str,
    from_places: Vec<FloodPlace>,
) -> Result<Option<String>, CoreError> {
    let found: Vec<dw_route::FloodPlace> = from_places
        .into_iter()
        .filter(|place| !place.driven.is_empty())
        .map(|place| {
            let driven = places(place.driven.clone())?;
            Ok(dw_route::FloodPlace {
                shape: shape_of(place)?,
                source: 0,
                driven,
            })
        })
        .collect::<Result<_, CoreError>>()?;
    Ok(dw_route::off_floods(request, &found))
}

fn shape_of(place: FloodPlace) -> Result<dw_route::FloodShape, CoreError> {
    let points = places(place.points)?;
    Ok(if place.is_area {
        dw_route::FloodShape::Area(points)
    } else {
        dw_route::FloodShape::Road(points)
    })
}

#[uniffi::export]
impl Core {
    /// Where to look for what floods around now, on a drive with no route. None while what was
    /// found still serves.
    #[must_use]
    pub fn floods_due(&self) -> Option<Point> {
        Some(self.lock().model.floods_due()?.into())
    }

    /// The places that flood around `at` while it rains hard there, on a drive with no route.
    /// None of them when it does not. With no `at` they are forgotten, and wanted again at once.
    ///
    /// # Errors
    /// [`CoreError::BadPlace`] for a point that is not on Earth.
    pub fn set_floods_around(
        &self,
        found: Vec<FloodPlace>,
        at: Option<Point>,
        now_ms: u64,
    ) -> Result<(), CoreError> {
        let Some(at) = at else {
            let floods = Arc::default();
            self.lock().between(now_ms, |state| {
                state.take(Input::SetFloodsAround { floods, at: None }, now_ms);
            });
            return Ok(());
        };
        let at = LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace)?;
        let shapes = found.into_iter().map(shape_of);
        // Read with the core free, as the closed roads are.
        let floods = Arc::new(FloodsAround::new(shapes.collect::<Result<_, _>>()?, at));
        self.lock().between(now_ms, |state| {
            let at = Some(at);
            state.take(Input::SetFloodsAround { floods, at }, now_ms);
        });
        Ok(())
    }
}

/// One of some ways between the same places.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FloodedWay {
    pub seconds: f64,
    /// How far it goes through places that flood, in meters.
    pub flooded_m: f64,
}

/// Which of some ways to offer first: the first one, or one much drier that is no unreasonable
/// detour.
#[uniffi::export]
#[must_use]
pub fn driest_way(ways: Vec<FloodedWay>) -> u32 {
    let ways: Vec<_> = ways
        .into_iter()
        .map(|way| (way.seconds, Meters::new(way.flooded_m)))
        .collect();
    u32::try_from(dw_route::driest(&ways)).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;

    const FILE: &str = r#"{"name":"City","site":"https://city.example","date":"2026-11-27",
        "areas":[[[-0.001,0.02],[-0.001,0.022],[0.001,0.022],[0.001,0.02]]]}"#;

    fn line() -> Vec<Point> {
        [0.0, 0.1].map(|lng| Point { lat: 0.0, lng }).to_vec()
    }

    #[test]
    fn heavy_rain_leads_to_a_request_off_the_place_that_floods() {
        let rain = WeatherAhead {
            kind: crate::weather::WeatherKind::HeavyRain,
            from_m: 0.0,
            certain_m: 0.0,
            to_m: 2_500.0,
            at_unix: 0,
        };
        let wet = wet_stretches(vec![rain], 2.0, Vec::new());
        assert_eq!(
            wet,
            [FloodStretch {
                from_m: 0.0,
                to_m: 5_000.0
            }]
        );
        assert_ne!(flood_tiles(line(), wet.clone()).unwrap(), []);
        let floods = floods_along(vec![FILE.into()], line(), wet).unwrap();
        assert_eq!(floods.ahead.len(), 1);
        assert_eq!(floods.sources[0].date, "2026-11-27");
        let body = r#"{"locations":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":0.1}]}"#;
        let asked = off_floods(body, floods.places).unwrap().unwrap();
        assert!(asked.contains("exclude_polygons"), "{asked}");
    }

    #[test]
    fn a_dry_way_goes_before_one_that_floods() {
        let ways = [90.0, 0.0].map(|flooded_m| FloodedWay {
            seconds: 60.0,
            flooded_m,
        });
        assert_eq!(driest_way(ways.to_vec()), 1);
        assert_eq!(driest_way(Vec::new()), 0);
    }

    #[test]
    fn what_floods_is_found_around_a_place_with_no_route() {
        for lat in [90.0, -90.0, 0.0] {
            let line = line_around(Point { lat, lng: 0.019 }).unwrap();
            assert_eq!(line.len(), 2, "{lat}");
            let wet = vec![FloodStretch {
                from_m: 0.0,
                to_m: AROUND_LINE_M,
            }];
            assert_ne!(flood_tiles(line.clone(), wet.clone()).unwrap(), []);
            let floods = floods_along(vec![FILE.into()], line, wet).unwrap();
            assert_eq!(floods.places.len(), usize::from(lat == 0.0), "{lat}");
        }
    }

    #[test]
    fn the_forecast_is_asked_about_one_place_around_a_driver() {
        // Beside the latitudes where the rounded one changes, and where the sign does.
        for lat in [
            40.0504, -40.0504, 0.0005, -0.0005, 0.0, -0.0, 0.0504, 89.9504, 90.0,
        ] {
            let line = line_around(Point { lat, lng: 7.0 }).unwrap();
            let line = Polyline::new(places(line).unwrap());
            let asked = dw_route::weather_request(&line.unwrap());
            let lats = asked.split('&').next().unwrap();
            let mut lats: Vec<_> = lats.trim_start_matches("latitude=").split(',').collect();
            lats.dedup();
            assert_eq!(lats.len(), 1, "{lat}: {asked}");
        }
    }

    #[test]
    fn beside_the_edge_of_a_file_the_next_one_is_asked_for_too() {
        // One kilometer west of the meridian where two tiles meet.
        let line = line_around(Point {
            lat: 0.5,
            lng: -0.009,
        })
        .unwrap();
        let wet = vec![FloodStretch {
            from_m: 0.0,
            to_m: AROUND_LINE_M,
        }];
        let tiles = flood_tiles(line, wet).unwrap();
        assert!(tiles.iter().any(|tile| tile.x == 63), "{tiles:?}");
        assert!(tiles.iter().any(|tile| tile.x == 64), "{tiles:?}");
    }

    #[test]
    fn with_nothing_wet_no_file_is_asked_for() {
        assert_eq!(wet_stretches(Vec::new(), 1.0, Vec::new()), []);
        assert_eq!(flood_tiles(line(), Vec::new()).unwrap(), []);
    }
}
