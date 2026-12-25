//! Files and answers come from strangers. Good ones are damaged in many ways here, and every
//! reader must give an answer or an error: never a panic, and never an endless wait.
//!
//! A few rounds run with the other tests. `DW_DAMAGE_ROUNDS` sets how many, for a long run, and
//! `DW_DAMAGE_SEED` where it starts. An input that breaks a reader is written to the temporary
//! folder: put it in `tests/seeds` with the fix, and it is tried from then on.

#![expect(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::disallowed_methods,
    reason = "a test stops at the first surprise, and this one is told how long to run and times itself"
)]

use std::panic::catch_unwind;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, PoisonError};
use std::time::{Duration, Instant};
use std::{env, fs, process, thread};

use dw_geo::{LatLng, Polyline};
use dw_route::{
    DrawnFile, RouteOptions, WarningAnswer, WarningQuestion, WarningSource, WeekTime, cut_file,
    file_extension, found_places, heights, line_notes, marked_gpx, open_state, opening_at,
    planned_route, read_driven_roads, read_lit, read_map_rules, read_regions, read_road_limits,
    read_road_rules, read_route_check, read_route_link, read_weather, read_zones_entered,
    road_leg_ways, road_points, route_lanes, route_link, route_stops, stop_order, tracked_devices,
    tracked_position, warnings_along,
};

const ROUNDS: u64 = 300;
/// Far above what a file of this size takes, so a busy machine does not fail the test.
const TOO_LONG: Duration = Duration::from_secs(5);
/// The input being read and since when, for the one who watches for an endless wait.
static READING: Mutex<Option<(Instant, String, Vec<u8>)>> = Mutex::new(None);
/// Pieces that readers give a meaning to, put where they do not belong.
const PIECES: [&[u8]; 18] = [
    b"<",
    b">",
    b"&#0;",
    b"]]>",
    b"<!DOCTYPE a [<!ENTITY b \"c\">]>",
    b"\"",
    b"{",
    b"[[[[[[[[",
    b"}",
    b"null",
    b"-1",
    b"1e999",
    b"NaN",
    b"99999999999999999999",
    b"\xff\xfe",
    b"\0",
    b"24:60-",
    b";",
];

/// The xorshift generator: small, and the same everywhere for one seed.
struct Dice(u64);

impl Dice {
    fn below(&mut self, limit: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        usize::try_from(self.0 % u64::try_from(limit.max(1)).unwrap()).unwrap()
    }
}

fn damaged(good: &[u8], dice: &mut Dice) -> Vec<u8> {
    let mut bytes = good.to_vec();
    for _ in 0..=dice.below(4) {
        let at = dice.below(bytes.len());
        let end = (at + 1 + dice.below(40)).min(bytes.len());
        match dice.below(6) {
            0 if at < bytes.len() => bytes[at] ^= 1 << dice.below(8),
            1 => bytes.truncate(at),
            2 => drop(bytes.drain(at..end)),
            3 => {
                let again = bytes[at..end].repeat(1 + dice.below(50));
                bytes.splice(at..at, again);
            }
            4 => drop(bytes.splice(at..end, PIECES[dice.below(PIECES.len())].iter().copied())),
            _ => drop(bytes.splice(at..at, PIECES[dice.below(PIECES.len())].iter().copied())),
        }
    }
    bytes
}

fn read_with_everything(bytes: &[u8], line: &Polyline) {
    if let Ok(file) = DrawnFile::from_bytes(bytes) {
        let _ = marked_gpx(&file, bytes);
    }
    let _ = file_extension(bytes);
    let _ = line_notes(bytes);
    let _ = cut_file(bytes, line.length());
    let _ = route_link(bytes, None);
    let _ = (route_lanes(bytes), route_stops(bytes), stop_order(bytes, 3));
    let _ = (planned_route(bytes), road_leg_ways(bytes));
    let _ = (found_places(bytes), road_points(bytes), heights(bytes));
    let _ = (
        tracked_position(bytes),
        tracked_devices(bytes),
        read_regions(bytes),
    );
    let _ = (read_lit(bytes, line), read_road_rules(bytes, line));
    let _ = (
        read_route_check(bytes, line),
        read_driven_roads(bytes, line),
    );
    let _ = (
        read_road_limits(bytes, line),
        read_weather(bytes, line, 0, None),
    );
    for source in [WarningSource::Nws, WarningSource::Inmet] {
        let place = (source == WarningSource::Nws).then(|| "-23.6,-46.7".to_owned());
        let question = &WarningQuestion { source, place };
        let _ = warnings_along(&[WarningAnswer { question, bytes }], line, 0, None);
    }
    let _ = read_zones_entered(bytes, std::slice::from_ref(line));
    let at = WeekTime {
        weekday: 6,
        minute: 660,
    };
    if let Ok(rules) = read_map_rules(bytes, line, RouteOptions::default()) {
        let _ = rules.closing_later(at.weekday, at.minute);
    }
    if let Ok(text) = std::str::from_utf8(bytes) {
        let _ = (
            read_route_link(text),
            open_state(text, at),
            opening_at(text, at),
        );
    }
}

fn seeds() -> Vec<(PathBuf, Vec<u8>)> {
    let folder = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/seeds");
    let mut found: Vec<_> = fs::read_dir(folder)
        .unwrap()
        .map(|entry| entry.unwrap().path())
        .map(|path| (path.clone(), fs::read(path).unwrap()))
        .collect();
    found.sort();
    // These two depend on the line and on the version of the link, so they are written here.
    found.push((PathBuf::from("match.json"), roads_under(&line())));
    let route = &found
        .iter()
        .find(|(path, _)| path.ends_with("route.gpx"))
        .unwrap()
        .1;
    let link = route_link(route, None).unwrap();
    found.push((PathBuf::from("link.txt"), link.into_bytes()));
    found
}

/// The answer of a service that matched `line` to one road, with a point for each one asked.
fn roads_under(line: &Polyline) -> Vec<u8> {
    let edge = r#"{"names":["Avenue"],"traversability":"forward","speed_limit":50,"density":9,"use":"road","road_class":"primary","length":1.4,"end_node":{"admin_index":0}}"#;
    let point = r#"{"type":"matched","edge_index":0,"distance_from_trace_point":2.5}"#;
    let answer = |points: usize| {
        let points = vec![point; points].join(",");
        format!(
            r#"{{"admins":[{{"country_code":"BR"}}],"edges":[{edge}],"matched_points":[{points}]}}"#
        )
        .into_bytes()
    };
    (2..2_000)
        .map(answer)
        .find(|answer| read_route_check(answer, line).is_ok())
        .unwrap()
}

fn line() -> Polyline {
    let points = [
        (-23.5614, -46.6559),
        (-23.5655, -46.6512),
        (-23.5700, -46.6460),
    ];
    let points = points.map(|(lat, lng)| LatLng::new(lat, lng).unwrap());
    Polyline::new(points.to_vec()).unwrap()
}

fn number(name: &str) -> Option<u64> {
    env::var(name).ok().map(|text| text.parse().unwrap())
}

#[test]
fn the_seeds_are_good_files() {
    for (path, bytes) in seeds() {
        let name = path.file_name().unwrap().to_str().unwrap();
        if name.starts_with("route.") {
            assert!(DrawnFile::from_bytes(&bytes).is_ok(), "{name}");
        }
    }
    let of = |name: &str| {
        seeds()
            .into_iter()
            .find(|(path, _)| path.ends_with(name))
            .unwrap()
            .1
    };
    let rules = read_map_rules(&of("ways.json"), &line(), RouteOptions::default()).unwrap();
    assert_eq!(rules.closures.len(), 1);
    let weather = read_weather(&of("weather.json"), &line(), 0, None);
    assert!(weather.is_ok(), "{weather:?}");
    let question = &WarningQuestion {
        source: WarningSource::Inmet,
        place: None,
    };
    let bytes = &of("warnings.json");
    let warnings = warnings_along(&[WarningAnswer { question, bytes }], &line(), 0, None);
    assert_eq!(warnings.ahead.len(), 1, "{warnings:?}");
    assert_eq!(found_places(&of("places.json")).unwrap().len(), 1);
    assert_eq!(tracked_devices(&of("tracker.json")).unwrap().len(), 1);
    assert!(read_road_limits(&of("match.json"), &line()).is_ok());
    assert!(DrawnFile::from_road_route(&of("road.json"), None).is_ok());
    assert!(read_route_link(std::str::from_utf8(&of("link.txt")).unwrap().trim()).is_ok());
}

fn keep(bytes: &[u8]) -> PathBuf {
    let kept = env::temp_dir().join(format!("damaged-{}", process::id()));
    fs::write(&kept, bytes).unwrap();
    kept
}

/// A reader that never returns is told of too, with what it was reading.
fn watch_for_endless_waits() {
    thread::spawn(|| {
        loop {
            thread::sleep(Duration::from_secs(1));
            let reading = READING.lock().unwrap_or_else(PoisonError::into_inner);
            if let Some((_, what, bytes)) = reading
                .as_ref()
                .filter(|(since, ..)| since.elapsed() > TOO_LONG * 2)
            {
                eprintln!("{what} is read without end: {}", keep(bytes).display());
                process::exit(1);
            }
        }
    });
}

#[test]
fn no_damage_breaks_a_reader() {
    watch_for_endless_waits();
    let line = line();
    let rounds = number("DW_DAMAGE_ROUNDS").unwrap_or(ROUNDS);
    let start = number("DW_DAMAGE_SEED").unwrap_or(1);
    for (path, good) in seeds() {
        read_with_everything(&good, &line);
        for round in start..start + rounds {
            // Never zero, where the generator would stay.
            let bytes = damaged(
                &good,
                &mut Dice(round.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1),
            );
            let what = format!("{} damaged in round {round}", path.display());
            let began = Instant::now();
            *READING.lock().unwrap() = Some((began, what.clone(), bytes.clone()));
            let whole = catch_unwind(|| read_with_everything(&bytes, &line)).is_ok();
            *READING.lock().unwrap() = None;
            assert!(
                whole && began.elapsed() <= TOO_LONG,
                "{what}: {}",
                keep(&bytes).display()
            );
        }
    }
}
