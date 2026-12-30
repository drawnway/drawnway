//! What a route costs once it is open: what is read beside it, the limits of its roads, and
//! the fixes that follow. All through the foreign interface, as the app calls it.
//!
//! Run from `core/`: `cargo bench -p dw-ffi --bench core`.
#![expect(
    clippy::unwrap_used,
    clippy::print_stderr,
    reason = "a benchmark: a broken setup should stop it, and it tells the size of what is kept"
)]

use std::fmt::Write as _;
use std::hint::black_box;
use std::sync::Arc;
use std::time::Duration;

use criterion::{Criterion, criterion_group, criterion_main};
use dw_ffi::{Core, LocationFix, Point};

const POINTS: u32 = 20_000;

/// The winding road of the other benchmarks: a point about every 11 m.
fn position(i: f64) -> (f64, f64) {
    ((i / 50.0).sin() * 0.001, i * 0.0001)
}

/// The road as a GPX file, with a named place at each of `places`: its point of the line,
/// how far north of it in degrees, and whether it is marked as a stop.
fn gpx(points: u32, places: &[(u32, f64, bool)]) -> Vec<u8> {
    let mut text = String::from("<gpx>");
    for &(at, north, stop) in places {
        let (lat, lng) = position(f64::from(at));
        let mark = if stop { "<type>dw-stop</type>" } else { "" };
        write!(
            text,
            r#"<wpt lat="{:.7}" lon="{lng:.7}"><name>Place</name>{mark}</wpt>"#,
            lat + north
        )
        .unwrap();
    }
    text.push_str("<trk><trkseg>");
    for i in 0..points {
        let (lat, lng) = position(f64::from(i));
        write!(text, r#"<trkpt lat="{lat:.7}" lon="{lng:.7}"/>"#).unwrap();
    }
    text.push_str("</trkseg></trk></gpx>");
    text.into_bytes()
}

/// 5,000 points and 100 zone gates along the road: half on it, half just past the reach that
/// keeps each kind on the route, though near enough to be read from the files.
fn tile() -> Vec<u8> {
    let kinds = [
        ("c", 0.000_30),
        ("s", 0.000_18),
        ("r", 0.000_30),
        ("b", 0.000_125),
        ("x", 0.000_125),
    ];
    let mut text = String::new();
    for i in 0..5_000_u32 {
        let &(kind, off) = kinds.get(usize::try_from(i % 5).unwrap()).unwrap();
        let (lat, lng) = position(f64::from(i) * 4.0);
        let lat = if (i / 5) % 2 == 0 { lat } else { lat + off };
        writeln!(text, "{kind},{lat:.7},{lng:.7},50,BR").unwrap();
    }
    for i in 0..50_u32 {
        for (kind, at) in [("a", 0.0), ("z", 150.0)] {
            let (lat, lng) = position(f64::from(i) * 390.0 + at);
            writeln!(text, "{kind},{lat:.7},{lng:.7},60,BR,zone{i}").unwrap();
        }
    }
    text.into_bytes()
}

/// About 190 km of the road, the most whose limits are asked for.
const LIMIT_POINTS: u32 = 17_000;

/// An answer of the map service with 3,000 junctions where the road forks, a limit that
/// changes at each, and short stretches off any road.
fn limits_answer(core: &Core, load: u64) -> Vec<u8> {
    let samples = core
        .road_limits_requests(load)
        .unwrap()
        .concat()
        .matches(r#""lat""#)
        .count();
    let edges: Vec<String> = (0..3_001)
        .map(|i| {
            let kph = if i % 2 == 0 { 50 } else { 60 };
            let name = if i % 4 < 2 { "First" } else { "Second" };
            format!(
                r#"{{"speed_limit":{kph},"surface":"paved_smooth","use":"road","road_class":"secondary","names":["{name}"],"begin_heading":90,"end_heading":90,"end_node":{{"intersecting_edges":[{{"begin_heading":105,"driveability":"forward","use":"road","road_class":"secondary"}}]}}}}"#
            )
        })
        .collect();
    let matched: Vec<String> = (0..samples)
        .map(|i| {
            if i % 100 < 4 {
                r#"{"type":"unmatched"}"#.to_owned()
            } else {
                let edge = i * 3_001 / samples;
                format!(r#"{{"type":"matched","edge_index":{edge},"distance_along_edge":0.5}}"#)
            }
        })
        .collect();
    format!(
        r#"{{"edges":[{}],"matched_points":[{}]}}"#,
        edges.join(","),
        matched.join(",")
    )
    .into_bytes()
}

fn fix(at: f64, time_ms: u64) -> LocationFix {
    let (lat, lng) = position(at);
    LocationFix {
        lat,
        lng,
        accuracy_m: 5.0,
        speed_mps: Some(14.0),
        bearing_deg: Some(90.0),
        time_ms,
    }
}

fn open_core(route: &[u8]) -> (Arc<Core>, u64) {
    let core = Core::new("en").unwrap();
    let load = core.load_route(route, false).unwrap().load;
    (core, load)
}

fn beside(criterion: &mut Criterion) {
    let route = gpx(POINTS, &[]);
    let files = tile();
    let (core, load) = open_core(&route);
    core.start_trip(0).unwrap();
    criterion.bench_function("take road points on a trip", |bencher| {
        bencher.iter(|| {
            core.set_road_tiles(load, vec![files.clone()], 0).unwrap();
        });
    });

    let long = gpx(LIMIT_POINTS, &[]);
    let (core, load) = open_core(&long);
    core.start_trip(0).unwrap();
    let answer = limits_answer(&core, load);
    let kept = core.take_road_limits(load, &answer, 0).unwrap();
    eprintln!(
        "kept limits: {} bytes, {:?} turns",
        kept.len(),
        core.route_turns(load)
    );
    criterion.bench_function("take road limits again", |bencher| {
        bencher.iter(|| core.take_road_limits(load, black_box(&answer), 0).unwrap());
    });
    criterion.bench_function("restore road limits", |bencher| {
        bencher.iter(|| core.restore_road_limits(load, black_box(&kept), 0).unwrap());
    });

    core.set_road_tiles(load, vec![tile()], 0).unwrap();
    let mut time_ms = 0;
    core.location(fix(5_000.0, time_ms), time_ms);
    criterion.bench_function("fix with limits and alerts", |bencher| {
        bencher.iter(|| {
            time_ms += 1_000;
            black_box(core.location(fix(5_000.0, time_ms), time_ms))
        });
    });
}

fn free_drive(criterion: &mut Criterion) {
    let core = Core::new("en").unwrap();
    core.start_free_drive(0);
    // All within reach of the vehicle: a grid 2 km each way.
    let mut text = String::new();
    for i in 0..5_000_u32 {
        let kind = ["c", "r", "b", "x"]
            .get(usize::try_from(i % 4).unwrap())
            .unwrap();
        let lat = f64::from(i / 100) * 0.0004 - 0.01;
        let lng = f64::from(i % 100) * 0.0004 - 0.02;
        writeln!(text, "{kind},{lat:.7},{lng:.7},50,BR").unwrap();
    }
    let at = Point { lat: 0.0, lng: 0.0 };
    core.set_around_tiles(vec![text.into_bytes()], at, 0)
        .unwrap();
    let mut time_ms = 0;
    criterion.bench_function("free drive fix", |bencher| {
        bencher.iter(|| {
            time_ms += 1_000;
            // 11 m a second eastwards, so the way the vehicle faces is known.
            let at = f64::from(u32::try_from(time_ms / 1_000 % 100).unwrap());
            black_box(core.location(fix(at, time_ms), time_ms))
        });
    });
}

fn opening(criterion: &mut Criterion) {
    let mut group = criterion.benchmark_group("open");
    group.sample_size(10);
    // 500 named places, all 330 m off the line: each is looked for along the whole of it.
    for points in [POINTS, 200_000] {
        let away: Vec<(u32, f64, bool)> = (0..500).map(|i| (i * 39, 0.003, false)).collect();
        let route = gpx(points, &away);
        let core = Core::new("en").unwrap();
        group.bench_function(format!("{points} points, 500 places"), |bencher| {
            bencher.iter(|| core.load_route(black_box(&route), false).unwrap());
        });
    }
    for points in [POINTS, 200_000] {
        let route = gpx(points, &[]);
        let core = Core::new("en").unwrap();
        group.bench_function(format!("{points} points, no places"), |bencher| {
            bencher.iter(|| core.load_route(black_box(&route), false).unwrap());
        });
    }
    // Marked stops, half of them not on the line.
    let stops: Vec<(u32, f64, bool)> = (1..=8)
        .map(|i| (i * 2_000, if i % 2 == 0 { 0.0 } else { 0.003 }, true))
        .collect();
    for points in [POINTS, 200_000] {
        let route = gpx(points, &stops);
        let core = Core::new("en").unwrap();
        group.bench_function(format!("{points} points, 8 stops"), |bencher| {
            bencher.iter(|| core.load_route(black_box(&route), false).unwrap());
        });
    }
    group.finish();
}

fn config() -> Criterion {
    Criterion::default()
        .warm_up_time(Duration::from_secs(1))
        .measurement_time(Duration::from_secs(3))
        .sample_size(20)
}

criterion_group! {
    name = benches;
    config = config();
    targets = beside, free_drive, opening
}
criterion_main!(benches);
