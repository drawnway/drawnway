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

/// A recording as a phone makes it: the same road with a few meters of noise on every point,
/// uneven spacing, and a stop every 20,000 points where 500 fixes pile up within meters.
fn noisy_line() -> Polyline {
    // A fixed sequence, so every run reduces the same line.
    let mut seed = 0x2545_F491_4F6C_DD1D_u64;
    let mut noise = move || {
        seed ^= seed << 13;
        seed ^= seed >> 7;
        seed ^= seed << 17;
        // About 3 m either way.
        (f64::from(u32::try_from(seed >> 40).unwrap_or(0)) / f64::from(1_u32 << 24) - 0.5)
            * 0.000_054
    };
    let mut along = 0.0_f64;
    let points = (0..POINTS)
        .map(|i| {
            let stopped = i % 20_000 < 500;
            along += if stopped {
                0.0
            } else {
                0.5 + f64::from(i % 7) * 0.25
            };
            let lat = (along / 50.0).sin() * 0.001 + noise();
            let lng = along * 0.0001 + noise();
            LatLng::new(lat, lng).unwrap()
        })
        .collect();
    Polyline::new(points).unwrap()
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
    let noisy = noisy_line();
    // Not timed: how much of a noisy recording is left to draw.
    eprintln!(
        "a noisy recording keeps {} of {POINTS} points",
        noisy.simplified(Meters::new(1.0)).len()
    );
    group.bench_function("reduce a noisy recording for the map", |bencher| {
        bencher.iter(|| black_box(&noisy).simplified(Meters::new(1.0)));
    });
    group.finish();
}

criterion_group!(benches, load);
criterion_main!(benches);
