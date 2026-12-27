//! The unlit crossings and turns of the alternatives of one calculation, and the way with
//! fewer of them.

use dw_geo::{LatLng, Polyline, Seconds};
use dw_route::{DrawnFile, Offered};

use crate::Point;
use crate::road::places;

/// How much longer a drive may take to cross at lights.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Detour {
    Short,
    Medium,
    Long,
}

impl From<Detour> for dw_route::Detour {
    fn from(detour: Detour) -> Self {
        match detour {
            Detour::Short => Self::Short,
            Detour::Medium => Self::Medium,
            Detour::Long => Self::Long,
        }
    }
}

/// What makes one route more comfortable than another.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ComfortFacts {
    pub time_s: f64,
    /// The crossings and turns without a light. Absent where they are not known.
    pub unlit: Option<u32>,
    /// The fast roads joined and left again at once. Absent where they are not known.
    #[uniffi(default = None)]
    pub weaves: Option<u32>,
}

/// The crossings without a light of one route, each as a spot on the road that leads into it.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct UnlitCrossings {
    pub spots: Vec<Point>,
    /// The short weaves of the same route. Absent where they cannot be told.
    pub weaves: Option<u32>,
}

/// The line of each route file, or none of them: the counts are only asked about together.
fn lines(gpx: &[Vec<u8>]) -> Option<Vec<Polyline>> {
    gpx.iter()
        .map(|file| {
            let file = DrawnFile::from_gpx(file).ok()?;
            Some(file.lines.into_iter().next()?.line)
        })
        .collect()
}

/// The one request about all the route files of `gpx`. Absent when it cannot be asked, and
/// their counts are then unknown.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_crossings_request(gpx: Vec<Vec<u8>>) -> Option<String> {
    dw_route::crossing_count_request(&lines(&gpx)?)
}

/// The crossings of each route file of `gpx` in the answer to [`road_crossings_request`] for
/// the same files. Absent where they cannot be told, which is not none.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_unlit_crossings(answer: &[u8], gpx: Vec<Vec<u8>>) -> Vec<Option<UnlitCrossings>> {
    let Some(lines) = lines(&gpx) else {
        return vec![None; gpx.len()];
    };
    dw_route::unlit_crossings(answer, &lines)
        .into_iter()
        .zip(dw_route::short_weaves(answer, &lines))
        .map(|(spots, weaves)| {
            let spots = spots?.into_iter().map(Point::from).collect();
            Some(UnlitCrossings { spots, weaves })
        })
        .collect()
}

/// The mean lanes in the way driven of each route file of `gpx`, from the answer to
/// [`road_crossings_request`] for the same files. Absent where they cannot be told.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_mean_lanes(answer: &[u8], gpx: Vec<Vec<u8>>) -> Vec<Option<f64>> {
    lines(&gpx).map_or_else(
        || vec![None; gpx.len()],
        |lines| dw_route::mean_lanes(answer, &lines),
    )
}

/// The `body` of a route request that leaves fast roads for last. Absent when it does already.
#[uniffi::export]
#[must_use]
pub fn road_request_off_fast_roads(body: &str) -> Option<String> {
    dw_route::off_fast_roads(body)
}

/// The `body` of a route request that would rather take other roads than those of the route
/// files of `gpx`. Absent when they are too long to ask with.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_request_beside(body: &str, gpx: Vec<Vec<u8>>) -> Option<String> {
    dw_route::beside_ways(body, &lines(&gpx)?)
}

/// A route to be told from others.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RoadWay {
    pub gpx: Vec<u8>,
    pub time_s: f64,
}

/// The places in the list of the ways worth offering, in the order given: the first `kept`, and
/// those different enough from each before them and not much slower. The first `kept` only, when
/// one of them cannot be read.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn distinct_ways(ways: Vec<RoadWay>, kept: u32) -> Vec<u32> {
    let read: Option<Vec<(Polyline, Seconds)>> = ways
        .iter()
        .map(|way| {
            let file = DrawnFile::from_gpx(&way.gpx).ok()?;
            Some((
                file.lines.into_iter().next()?.line,
                Seconds::new(way.time_s),
            ))
        })
        .collect();
    let first = usize::try_from(kept).unwrap_or(usize::MAX);
    read.map_or_else(
        || (0..kept).take(ways.len()).collect(),
        |read| places(&dw_route::distinct_ways(&read, first)),
    )
}

/// The place in the list of the route with the fewest crossings without a light, then the
/// fewest short weaves, among those no longer than the `detour` accepted. Absent when none of them is known.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn most_comfortable_route(routes: Vec<ComfortFacts>, detour: Detour) -> Option<u32> {
    let routes: Vec<Offered> = routes
        .iter()
        .map(|route| Offered {
            time: Seconds::new(route.time_s),
            unlit: route.unlit,
            weaves: route.weaves,
        })
        .collect();
    let best = dw_route::most_comfortable(&routes, detour.into())?;
    u32::try_from(best).ok()
}

/// The `body` of a route request that goes around the crossings at the `spots`. Absent when
/// there is nothing new to ask for.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_request_around(body: &str, spots: Vec<Point>) -> Option<String> {
    let spots: Vec<LatLng> = spots
        .iter()
        .filter_map(|spot| LatLng::new(spot.lat, spot.lng).ok())
        .collect();
    dw_route::around_crossings(body, &spots)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_that_cannot_be_read_have_unknown_counts() {
        let files = vec![b"not a route".to_vec(), Vec::new()];
        assert_eq!(road_crossings_request(files.clone()), None);
        assert_eq!(road_unlit_crossings(b"{}", files.clone()), [None, None]);
        assert_eq!(road_mean_lanes(b"{}", files.clone()), [None, None]);
        assert_eq!(road_request_beside("{}", files.clone()), None);
        let ways = files.into_iter().map(|gpx| RoadWay { gpx, time_s: 60.0 });
        assert_eq!(distinct_ways(ways.collect(), 1), [0]);
    }
}
