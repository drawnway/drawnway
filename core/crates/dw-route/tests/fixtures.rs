//! The route files kept in the repository for tests and demos. They are synthetic lines
//! between public landmarks. A real recorded drive shows where someone lives, so a file
//! that leaves these areas fails the build.

#![expect(
    clippy::disallowed_methods,
    reason = "a test of the files kept in the repository, never part of the core"
)]

use std::fs;
use std::path::Path;

use dw_route::DrawnFile;

/// Around each landmark area: south, west, north, east.
const PUBLIC_AREAS: [(f64, f64, f64, f64); 3] = [
    (-23.60, -46.67, -23.55, -46.65),
    (48.85, 2.28, 48.88, 2.30),
    (35.65, 139.73, 35.69, 139.76),
];

#[test]
fn every_fixture_is_a_route_between_public_places() {
    let folder = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../fixtures/routes");
    let mut seen = 0;
    for entry in fs::read_dir(&folder).unwrap() {
        let path = entry.unwrap().path();
        let file = DrawnFile::from_bytes(&fs::read(&path).unwrap()).unwrap();
        for line in &file.lines {
            assert!(line.name.is_some(), "{}", path.display());
        }
        let on_lines = file.lines.iter().flat_map(|line| line.line.points());
        // The named places of a file say where someone goes as much as its line does.
        let places = file.waypoints.iter().map(|place| &place.position);
        for point in on_lines.chain(places) {
            let public = PUBLIC_AREAS.iter().any(|&(south, west, north, east)| {
                (south..=north).contains(&point.lat()) && (west..=east).contains(&point.lng())
            });
            assert!(
                public,
                "{} leaves the public areas at {point:?}",
                path.display()
            );
        }
        seen += 1;
    }
    assert_eq!(seen, 3);
}
