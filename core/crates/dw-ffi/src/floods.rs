//! Places that flood in heavy rain, for the platform that brings their files.

use dw_geo::{LatLng, Meters, Polyline};
use dw_route::{WeatherAhead as RouteWeatherAhead, road_tiles};

use crate::electric::whole;
use crate::warnings::OfficialWarning;
use crate::weather::WeatherAhead;
use crate::{CoreError, Point, RoadTile, places};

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
        .flat_map(|part| road_tiles(&part));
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
            let shape = places(place.points)?;
            Ok(dw_route::FloodPlace {
                shape: if place.is_area {
                    dw_route::FloodShape::Area(shape)
                } else {
                    dw_route::FloodShape::Road(shape)
                },
                source: 0,
                driven: places(place.driven)?,
            })
        })
        .collect::<Result<_, CoreError>>()?;
    Ok(dw_route::off_floods(request, &found))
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
    fn with_nothing_wet_no_file_is_asked_for() {
        assert_eq!(wet_stretches(Vec::new(), 1.0, Vec::new()), []);
        assert_eq!(flood_tiles(line(), Vec::new()).unwrap(), []);
    }
}
