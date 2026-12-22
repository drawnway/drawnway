//! How much of a route has its map on the device.

use dw_geo::{Area, LatLng, covered_length};

use crate::{MapArea, Point};

/// How many meters of the line run through the areas, wherever along it. Points and areas that
/// are not on Earth are left out.
#[must_use]
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the bindings hand over owned lists"
)]
pub fn covered_meters(line: Vec<Point>, areas: Vec<MapArea>) -> f64 {
    let line: Vec<LatLng> = line
        .iter()
        .filter_map(|point| LatLng::new(point.lat, point.lng).ok())
        .collect();
    let areas: Vec<Area> = areas
        .iter()
        .filter_map(|area| Area::new(area.south, area.west, area.north, area.east))
        .collect();
    covered_length(&line, &areas).get()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn covered_meters_counts_only_what_is_on_earth_and_inside() {
        let line = vec![
            Point { lat: 0.0, lng: 0.0 },
            Point {
                lat: f64::NAN,
                lng: 0.0,
            },
            Point { lat: 0.0, lng: 0.1 },
        ];
        let around = MapArea {
            south: -1.0,
            west: -1.0,
            north: 1.0,
            east: 1.0,
        };
        let nowhere = MapArea {
            south: 2.0,
            ..around
        };
        assert!(covered_meters(line.clone(), vec![around]) > 11_000.0);
        assert!(covered_meters(line, vec![nowhere]).abs() < f64::EPSILON);
    }
}
