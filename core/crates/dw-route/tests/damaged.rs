//! Files and answers come from strangers. Good ones are damaged in many ways here, and every
//! reader must give an answer or an error: never a panic, and never an endless wait.
//!
//! A few rounds run with the other tests. The `damage` module of dw-geo says how to run longer,
//! and what to do with an input that breaks a reader: put it in `tests/seeds` with the fix.

#![expect(
    clippy::unwrap_used,
    clippy::disallowed_methods,
    reason = "a test stops at the first surprise, and this one reads its seeds from disk"
)]

#[path = "../../dw-geo/tests/damage/mod.rs"]
mod damage;

use std::fs;
use std::path::{Path, PathBuf};
use std::slice::from_ref;

use dw_geo::{LatLng, Meters, Polyline};
use dw_route::{
    DrawnFile, LocalTime, MapRules, NearbyKind, NoteVoice, Refused, RestrictionRules, RoadLimits,
    RouteOptions, WarningAnswer, WarningQuestion, WarningSource, WeekTime, arrival_point,
    arrival_request, best_order, chargers_along, cut_file, distance_in_file, file_extension,
    found_places, found_streets, heights, is_road_route, join_files, joined_answers, line_notes,
    marked_gpx, matrix_request, meant_word, open_state, opening_at, other_spelling, parking_near,
    place_entrances, place_hours, places_along, places_open, planned_gpx, planned_route,
    plate_last_digit, ranked_places, read_driven_roads, read_lit, read_map_rules, read_note_answer,
    read_regions, read_road_here, read_road_limits, read_road_rules, read_route_check,
    read_route_link, read_weather, read_zones_entered, rest_stops, rewritten_gpx, road_choices,
    road_leg_ways, road_part, road_points, road_points_around, road_points_in_tiles,
    road_route_time, route_lanes, route_link, route_stops, same_ends, stop_order, street_map,
    street_points, tolls_along, tracked_devices, tracked_position, unlit_crossings, warnings_along,
    with_line_note, without_line_note, without_notes, without_road_mark,
};

/// A request with enough stops to be put in order.
/// A large place at 0, 0 on a street, and a road that opens to it.
const MARKET: &[u8] = br#"{"features":[{"geometry":{"coordinates":[0.0,0.0]},"properties":{"name":"Market","street":"Front","extent":[-0.0003,0.0003,0.0003,-0.0003]}}]}"#;
const ROADS: &str = r#"[{"edges":[{"correlated_lat":0.0001,"correlated_lon":0.0,"edge":{"classification":{"use":"parking_aisle"}},"edge_info":{"names":[],"shape":"gEfEgEgJ"}},{"correlated_lat":0.0002,"correlated_lon":0.0,"edge":{"classification":{"use":"road"}},"edge_info":{"names":["Front"],"shape":"gEfEgEgJ"}}]}]"#;

const STOPS_REQUEST: &str = r#"{"locations":[{"lat":-23.561,"lon":-46.655},{"lat":-23.563,"lon":-46.653},{"lat":-23.565,"lon":-46.651},{"lat":-23.567,"lon":-46.649},{"lat":-23.570,"lon":-46.646}],"costing":"auto"}"#;

fn read_with_everything(bytes: &[u8], line: &Polyline) {
    read_as_route_file(bytes, line);
    read_as_answer(bytes, line);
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
    let _ = read_zones_entered(bytes, from_ref(line), &[]);
    let at = WeekTime {
        weekday: 6,
        minute: 660,
    };
    if let Ok(rules) = read_map_rules(bytes, line, RouteOptions::default()) {
        let _ = rules.closing_later(LocalTime::at(
            line.point_at(Meters::ZERO),
            1_798_369_200_000,
            0,
        ));
    }
    if let Ok(text) = std::str::from_utf8(bytes) {
        read_as_text(text, line, at);
    }
}

/// The readers of a route file that the list above does not have.
fn read_as_route_file(bytes: &[u8], line: &Polyline) {
    let place = *line.points().first().unwrap();
    if let Ok(mut file) = DrawnFile::from_bytes(bytes) {
        let _ = (marked_gpx(&file, bytes), rewritten_gpx(&file, bytes, true));
        without_notes(&mut file, bytes);
    }
    if let Some(plan) = planned_route(bytes) {
        let _ = planned_gpx(&plan, Some(bytes));
    }
    let _ = (
        with_line_note(bytes, place, "Gate", None, None),
        without_line_note(bytes, place, "Gate", None),
        NoteVoice::new(bytes.to_vec()),
    );
    let _ = (same_ends(bytes, bytes), join_files(bytes, bytes));
    let _ = (distance_in_file(bytes, place), is_road_route(bytes));
    let _ = (
        without_road_mark(bytes),
        DrawnFile::from_road_route(bytes, None),
    );
}

/// The readers of the answer of a service, or of a file the app was given.
fn read_as_answer(bytes: &[u8], line: &Polyline) {
    let from = *line.points().first().unwrap();
    let to = *line.points().last().unwrap();
    let start = Meters::new(0.0);
    let at = WeekTime {
        weekday: 6,
        minute: 660,
    };
    let _ = (
        road_choices(bytes, None, &[], RouteOptions::default()),
        road_route_time(bytes),
        best_order(STOPS_REQUEST, bytes),
    );
    let _ = (read_road_here(bytes), RoadLimits::from_bytes(bytes, line));
    let _ = joined_answers(vec![bytes.to_vec(), bytes.to_vec()]);
    let _ = (
        chargers_along(bytes, line),
        places_along(bytes, line, NearbyKind::Fuel, start),
        parking_near(bytes, to),
        place_entrances(bytes, to),
        arrival_request(bytes, to),
        arrival_point(bytes, ROADS.as_bytes(), to),
        arrival_point(MARKET, bytes, LatLng::new(0.0, 0.0).unwrap()),
    );
    let _ = (
        place_hours(bytes, to, "Cafe"),
        places_open(bytes, at),
        rest_stops(bytes, line, start, at),
    );
    let _ = (
        tolls_along(bytes, line, &[]),
        unlit_crossings(bytes, from_ref(line)),
        road_part(Some(bytes), Some(bytes), from, to, false),
    );
    let _ = (
        found_streets(bytes, "Avenue", Some(from)),
        street_points(bytes, "Avenue", from),
        street_map(bytes, "Avenue", from),
        ranked_places(&[bytes], "avenue", Some(from)),
    );
    let _ = (
        road_points_in_tiles(&[bytes], line),
        road_points_around(&[bytes], from),
    );
    let _ = (
        Refused::from_bytes(bytes),
        RestrictionRules::from_bytes(bytes),
        read_note_answer(200, bytes),
    );
    for region in read_regions(bytes).into_iter().flatten() {
        let _ = region.answers(STOPS_REQUEST);
    }
}

/// The readers of text: typed by a person, or kept by the app.
fn read_as_text(text: &str, line: &Polyline, at: WeekTime) {
    let _ = (
        read_route_link(text),
        open_state(text, at),
        opening_at(text, at),
    );
    let _ = (
        MapRules::from_kept(text, line, RouteOptions::default()),
        Refused::from_old(text, text),
        matrix_request(text),
    );
    let _ = (
        other_spelling(text),
        meant_word(text, 1, &[("avenue".to_owned(), 100)]),
        plate_last_digit(text),
    );
}

fn seeds() -> Vec<(PathBuf, Vec<u8>)> {
    let folder = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/seeds");
    let mut found: Vec<_> = fs::read_dir(folder)
        .unwrap()
        .map(|entry| entry.unwrap().path())
        .map(|path| (path.clone(), fs::read(path).unwrap()))
        .collect();
    found.sort();
    // These depend on the line or on the version of what is kept, so they are written here.
    found.push((PathBuf::from("match.json"), roads_under(&line())));
    found.push((PathBuf::from("long-match.json"), matched(200)));
    let kept = read_map_rules(
        &of_found(&found, "ways.json"),
        &line(),
        RouteOptions::default(),
    )
    .unwrap()
    .to_kept(&line(), RouteOptions::default());
    found.push((PathBuf::from("rules.kept"), kept.into_bytes()));
    let limits = read_road_limits(&of_found(&found, "match.json"), &line()).unwrap();
    found.push((PathBuf::from("limits.kept"), limits.to_bytes()));
    let refused = Refused::from_old("-23.5655\t-46.6512\tGate", "").unwrap();
    found.push((PathBuf::from("refused.kept"), refused.to_bytes()));
    for (name, text) in [
        (
            "matrix.json",
            r#"{"sources_to_targets":[[{"time":1},{"time":2},{"time":3},{"time":4},{"time":5}]]}"#,
        ),
        ("note.json", r#"{"type":"Feature","properties":{"id":7}}"#),
        ("roads-around.json", ROADS),
        ("regions.json", r#"{"format":1,"regions":[]}"#),
        ("restrictions.json", r#"{"version":1,"zones":[]}"#),
    ] {
        found.push((PathBuf::from(name), text.as_bytes().to_vec()));
    }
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
    (2..2_000)
        .map(matched)
        .find(|answer| read_route_check(answer, line).is_ok())
        .unwrap()
}

/// An answer that puts `points` points on one road.
fn matched(points: usize) -> Vec<u8> {
    let edge = r#"{"names":["Avenue"],"traversability":"forward","speed_limit":50,"density":9,"use":"road","road_class":"primary","length":1.4,"end_node":{"admin_index":0}}"#;
    let point = r#"{"type":"matched","edge_index":0,"distance_from_trace_point":2.5}"#;
    let points = vec![point; points].join(",");
    format!(
        r#"{{"admins":[{{"country_code":"BR"}}],"edges":[{edge}],"matched_points":[{points}]}}"#
    )
    .into_bytes()
}

fn of_found(found: &[(PathBuf, Vec<u8>)], name: &str) -> Vec<u8> {
    let seed = found.iter().find(|(path, _)| path.ends_with(name));
    seed.unwrap().1.clone()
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

#[test]
fn no_damage_breaks_a_reader() {
    let line = line();
    damage::break_nothing(&seeds(), &[], |bytes| read_with_everything(bytes, &line));
}
