//! The cost of opening a route, paid once per file.
//!
//! Run from `core/`: `cargo bench -p dw-route`.
#![expect(
    clippy::unwrap_used,
    reason = "a benchmark: a broken setup should stop it"
)]

use std::fmt::Write as _;
use std::hint::black_box;

use criterion::{BatchSize, Criterion, criterion_group, criterion_main};
use dw_geo::{LatLng, Meters, Polyline};
use dw_route::{DrawnFile, Route, SegmentTable, infer_maneuvers};

const POINTS: u32 = 200_000;

fn position(i: u32) -> (f64, f64) {
    let i = f64::from(i);
    ((i / 50.0).sin() * 0.001, i * 0.0001)
}

/// A winding road of 200,000 points about 11 m apart: 2,200 km.
fn line() -> Polyline {
    let points = (0..POINTS)
        .map(|i| {
            let (lat, lng) = position(i);
            LatLng::new(lat, lng).unwrap()
        })
        .collect();
    Polyline::new(points).unwrap()
}

/// The same road as a GPX file of about 9 MB.
fn gpx() -> Vec<u8> {
    let mut text = String::from("<gpx><trk><name>Bench</name><trkseg>");
    for i in 0..POINTS {
        let (lat, lng) = position(i);
        write!(
            text,
            r#"<trkpt lat="{lat:.7}" lon="{lng:.7}"><ele>760</ele></trkpt>"#
        )
        .unwrap();
    }
    text.push_str("</trkseg></trk></gpx>");
    text.into_bytes()
}

fn load(criterion: &mut Criterion) {
    let mut group = criterion.benchmark_group("route of 200,000 points");
    group.sample_size(10);
    let gpx = gpx();
    group.bench_function("read the GPX file", |bencher| {
        bencher.iter(|| DrawnFile::from_gpx(black_box(&gpx)).unwrap());
    });
    let line = line();
    group.bench_function("find the turns", |bencher| {
        bencher.iter(|| infer_maneuvers(black_box(&line)));
    });
    group.bench_function("build the route and its index", |bencher| {
        bencher.iter_batched(
            || line.clone(),
            |line| Route::new(line, Vec::new(), SegmentTable::default()).unwrap(),
            BatchSize::LargeInput,
        );
    });
    group.bench_function("reduce the line for the map", |bencher| {
        bencher.iter(|| black_box(&line).simplified(Meters::new(1.0)));
    });
    group.finish();
}

criterion_group!(benches, load);
criterion_main!(benches);
