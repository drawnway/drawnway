use serde_json::json;

use super::*;

const UTC_MINUS_3: i64 = -180;
const HOUR_MS: i64 = 60 * MINUTE_MS;

/// The moment a clock at UTC-3 shows this.
fn at(month: i64, day: i64, hour: i64, minute: i64) -> i64 {
    let year = if month == 12 { 2026 } else { 2027 };
    days_from_civil(year, month, day) * DAY_MS + hour * HOUR_MS + (minute - UTC_MINUS_3) * MINUTE_MS
}

/// A square of 0.1 degrees around (0.05, 0.05), with the hours and digits of a weekday rule.
fn zone() -> Value {
    let windows: Vec<Value> = ["mon", "tue", "wed", "thu", "fri"]
        .iter()
        .flat_map(|day| {
            [
                json!({"weekday": day, "start_min": 420, "end_min": 600}),
                json!({"weekday": day, "start_min": 1020, "end_min": 1200}),
            ]
        })
        .collect();
    json!({
        "id": "xx-test",
        "name": "Test zone",
        "country": "BR",
        "source": "https://example.org/rule",
        "valid_from": "2020-01-01",
        "valid_until": "2027-12-31",
        "utc_offset_min": UTC_MINUS_3,
        "polygon": [[0.0, 0.0], [0.0, 0.1], [0.1, 0.1], [0.1, 0.0]],
        "windows": windows,
        "digits": {"mon": [1, 2], "tue": [3, 4], "wed": [5, 6], "thu": [7, 8], "fri": [9, 0]},
        "suspended": [{"from": "2026-12-21", "until": "2027-01-08"}],
        "holidays": ["2027-04-21"],
        "unknown_field": {"ignored": true}
    })
}

fn file(zones: &[Value]) -> Vec<u8> {
    json!({"version": 1, "updated": "2026-12-22", "zones": zones})
        .to_string()
        .into_bytes()
}

fn rules(zones: &[Value]) -> RestrictionRules {
    RestrictionRules::from_bytes(&file(zones)).unwrap()
}

fn with(key: &str, value: Value) -> Value {
    let mut changed = zone();
    changed[key] = value;
    changed
}

fn line(points: &[(f64, f64)]) -> Polyline {
    Polyline::new(
        points
            .iter()
            .map(|&(lat, lng)| LatLng::new(lat, lng).unwrap())
            .collect(),
    )
    .unwrap()
}

/// West to east across the middle of the zone, a third of the way in each of the three parts.
fn across() -> Polyline {
    line(&[(0.05, -0.1), (0.05, 0.2)])
}

/// A drive that stays inside.
fn inside() -> Polyline {
    line(&[(0.05, 0.02), (0.05, 0.08)])
}

fn hit_count(rules: &RestrictionRules, digit: u8, start: i64) -> usize {
    rules
        .check(Some(digit), RestrictedVehicle::Car, &inside(), start, 0)
        .hits
        .len()
}

#[test]
fn the_last_digit_is_found_anywhere_in_a_plate() {
    assert_eq!(plate_last_digit("ABC1D23"), Some(3));
    assert_eq!(plate_last_digit("AB-120-CD"), Some(0));
    assert_eq!(plate_last_digit("ABCDEFG"), None);
    assert_eq!(plate_last_digit(""), None);
    assert_eq!(plate_last_digit("ABC\u{0663}"), None);
}

#[test]
fn each_weekday_restricts_its_own_digits_only() {
    let rules = rules(&[zone()]);
    // 2026-12-14 was a Monday.
    for (date, restricted) in [
        (14, [1, 2]),
        (15, [3, 4]),
        (16, [5, 6]),
        (17, [7, 8]),
        (18, [9, 0]),
    ] {
        let start = at(12, date, 8, 0);
        for digit in 0..=9 {
            assert_eq!(
                hit_count(&rules, digit, start) == 1,
                restricted.contains(&digit),
                "digit {digit} on December {date}"
            );
        }
    }
    for weekend in [12, 13] {
        assert!((0..=9).all(|digit| hit_count(&rules, digit, at(12, weekend, 8, 0)) == 0));
    }
}

#[test]
fn a_window_holds_its_first_minute_and_not_its_last() {
    let rules = rules(&[zone()]);
    for (hour, minute, hits) in [
        (6, 59, 0),
        (7, 0, 1),
        (9, 59, 1),
        (10, 0, 0),
        (16, 59, 0),
        (17, 0, 1),
        (19, 59, 1),
        (20, 0, 0),
    ] {
        assert_eq!(
            hit_count(&rules, 1, at(12, 14, hour, minute)),
            hits,
            "{hour}:{minute:02}"
        );
    }
}

#[test]
fn a_hit_says_where_the_zone_is_entered_and_which_window() {
    let found = rules(&[zone()]).check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        at(12, 14, 8, 0),
        600_000,
    );
    let [hit] = found.hits.as_slice() else {
        panic!("{found:?}");
    };
    assert_eq!(hit.zone_id, "xx-test");
    assert_eq!(hit.name, "Test zone");
    assert!((hit.along.get() - across().length().get() / 3.0).abs() < 1.0);
    assert_eq!((hit.start_min, hit.end_min), (420, 600));
    assert_eq!(hit.ends_unix_ms, at(12, 14, 10, 0));
    assert!(!hit.coarse);
    assert_eq!(found.out_of_date, []);
}

#[test]
fn a_window_that_opens_during_the_drive_is_met_where_the_vehicle_then_is() {
    // Leaves at 06:00 and drives three hours: the zone is entered at 07:00 sharp.
    let rules = rules(&[zone()]);
    let found = rules.check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        at(12, 14, 5, 30),
        10_800_000,
    );
    let along = found.hits[0].along.get() / across().length().get();
    assert!((along - 0.5).abs() < 0.001, "{along}");
    // Gone before it opens.
    let early = rules.check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        at(12, 14, 4, 0),
        3_600_000,
    );
    assert_eq!(early.hits, []);
    // Left the zone before it opens, though the drive goes on.
    let past = rules.check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        at(12, 14, 4, 0),
        3 * 3_600_000,
    );
    assert!(past.hits.is_empty(), "{past:?}");
}

#[test]
fn suspended_days_and_holidays_are_free() {
    let rules = rules(&[zone()]);
    // Monday the 21st opens the suspension, Friday January 8th closes it.
    assert_eq!(hit_count(&rules, 1, at(12, 21, 8, 0)), 0);
    assert_eq!(hit_count(&rules, 9, at(1, 8, 8, 0)), 0);
    assert_eq!(hit_count(&rules, 1, at(1, 11, 8, 0)), 1);
    // April 21st 2027 is a Wednesday.
    assert_eq!(hit_count(&rules, 5, at(4, 21, 8, 0)), 0);
    assert_eq!(hit_count(&rules, 5, at(4, 14, 8, 0)), 1);
}

#[test]
fn a_rule_is_not_applied_before_it_starts() {
    let rules = rules(&[with("valid_from", json!("2026-12-15"))]);
    let found = rules.check(
        Some(1),
        RestrictedVehicle::Car,
        &inside(),
        at(12, 14, 8, 0),
        0,
    );
    assert_eq!(found, RouteRestrictions::default());
}

#[test]
fn an_expired_rule_is_unknown_and_not_free() {
    let rules = rules(&[with("valid_until", json!("2026-12-14"))]);
    assert_eq!(hit_count(&rules, 1, at(12, 14, 8, 0)), 1);
    for digit in [Some(3), None] {
        let found = rules.check(
            digit,
            RestrictedVehicle::Car,
            &across(),
            at(12, 15, 8, 0),
            0,
        );
        assert_eq!(found.hits, []);
        assert_eq!(found.out_of_date[0].zone_id, "xx-test");
    }
    let elsewhere = line(&[(1.0, 1.0), (1.0, 1.1)]);
    let found = rules.check(
        Some(3),
        RestrictedVehicle::Car,
        &elsewhere,
        at(12, 15, 8, 0),
        0,
    );
    assert_eq!(found, RouteRestrictions::default());
}

#[test]
fn the_file_expires_with_its_first_rule() {
    let mut other = with("valid_until", json!("2026-12-31"));
    other["id"] = json!("xx-other");
    let rules = rules(&[zone(), other]);
    assert_eq!(rules.expires_unix_ms(), Some(at(1, 1, 0, 0)));
}

#[test]
fn a_window_across_midnight_belongs_to_the_day_it_starts_on() {
    let mut night = with(
        "windows",
        json!([{"weekday": "fri", "start_min": 1320, "end_min": 120}]),
    );
    night["digits"] = json!({"fri": [9]});
    let rules = rules(&[night]);
    assert_eq!(hit_count(&rules, 9, at(12, 18, 21, 59)), 0);
    assert_eq!(hit_count(&rules, 9, at(12, 18, 23, 0)), 1);
    assert_eq!(hit_count(&rules, 9, at(12, 19, 1, 59)), 1);
    assert_eq!(hit_count(&rules, 9, at(12, 19, 2, 0)), 0);
    assert_eq!(hit_count(&rules, 9, at(12, 18, 1, 0)), 0);
    let found = rules.check(
        Some(9),
        RestrictedVehicle::Car,
        &inside(),
        at(12, 19, 1, 0),
        0,
    );
    assert_eq!(
        (found.hits[0].start_min, found.hits[0].end_min),
        (1320, 120)
    );
    assert_eq!(found.hits[0].ends_unix_ms, at(12, 19, 2, 0));
}

#[test]
fn a_route_outside_or_only_touching_the_edge_is_not_in_the_zone() {
    let rules = rules(&[zone()]);
    let start = at(12, 14, 8, 0);
    for points in [
        // Beside it.
        vec![(0.2, 0.0), (0.2, 0.1)],
        // Within its box of bounds after a turn, never inside.
        vec![(0.2, 0.05), (0.1001, 0.05), (0.1001, 0.2)],
        // Over a corner for some thirty meters.
        vec![(0.0998, -0.01), (0.0998, 0.0002), (0.11, 0.0002)],
        // Up to the corner and back.
        vec![(0.2, 0.2), (0.1, 0.1), (0.2, 0.15)],
    ] {
        let found = rules.check(Some(1), RestrictedVehicle::Car, &line(&points), start, 0);
        assert!(found.hits.is_empty(), "{points:?}");
    }
}

#[test]
fn a_concave_zone_is_entered_where_it_really_begins() {
    // A U that opens to the north. The first arm is crossed, then the gap, then the second.
    let u = json!([
        [0.0, 0.0],
        [0.0, 0.3],
        [0.3, 0.3],
        [0.3, 0.2],
        [0.1, 0.2],
        [0.1, 0.1],
        [0.3, 0.1],
        [0.3, 0.0]
    ]);
    let rules = rules(&[with("polygon", u)]);
    let gap = line(&[(0.2, 0.15), (0.2, 0.25)]);
    let found = rules.check(Some(1), RestrictedVehicle::Car, &gap, at(12, 14, 8, 0), 0);
    let share = found.hits[0].along.get() / gap.length().get();
    assert!((share - 0.5).abs() < 0.001, "{share}");
}

#[test]
fn one_long_segment_and_many_short_ones_agree() {
    let rules = rules(&[zone()]);
    let dense = across().densified(Meters::new(50.0)).unwrap();
    let start = at(12, 14, 8, 0);
    let long = rules.check(Some(1), RestrictedVehicle::Car, &across(), start, 0);
    let short = rules.check(Some(1), RestrictedVehicle::Car, &dense, start, 0);
    assert!((long.hits[0].along.get() - short.hits[0].along.get()).abs() < 1.0);
}

#[test]
fn zones_come_in_the_order_the_route_meets_them() {
    let mut far = with(
        "polygon",
        json!([[0.0, 0.14], [0.0, 0.18], [0.1, 0.18], [0.1, 0.14]]),
    );
    far["id"] = json!("xx-far");
    let found = rules(&[far, zone()]).check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        at(12, 14, 8, 0),
        0,
    );
    let ids: Vec<&str> = found.hits.iter().map(|hit| hit.zone_id.as_str()).collect();
    assert_eq!(ids, ["xx-test", "xx-far"]);
}

#[test]
fn without_a_digit_nothing_is_restricted() {
    let found =
        rules(&[zone()]).check(None, RestrictedVehicle::Car, &inside(), at(12, 14, 8, 0), 0);
    assert_eq!(found, RouteRestrictions::default());
}

/// Whether a drive inside the zone at a restricted time is warned, for the first test digit.
fn warns(rules: &RestrictionRules, vehicle: RestrictedVehicle) -> bool {
    let found = rules.check(Some(1), vehicle, &inside(), at(12, 14, 8, 0), 0);
    !found.hits.is_empty()
}

const EVERY_VEHICLE: [RestrictedVehicle; 4] = [
    RestrictedVehicle::Car,
    RestrictedVehicle::Motorcycle,
    RestrictedVehicle::Scooter,
    RestrictedVehicle::Truck,
];

#[test]
fn a_rule_holds_for_the_vehicles_it_names_and_with_no_list_for_all() {
    use RestrictedVehicle::{Car, Motorcycle, Scooter, Truck};
    let every = rules(&[zone()]);
    assert!(EVERY_VEHICLE.iter().all(|&vehicle| warns(&every, vehicle)));
    for (list, held) in [
        (json!(["car"]), vec![Car]),
        (json!(["motorcycle"]), vec![Motorcycle]),
        (json!(["scooter", "truck"]), vec![Scooter, Truck]),
        // A name of a newer file is passed over.
        (json!(["hovercraft", "car"]), vec![Car]),
        (json!(["hovercraft"]), vec![]),
        (json!([]), vec![]),
    ] {
        let rules = rules(&[with("vehicles", list.clone())]);
        assert_eq!(rules.skipped_zones(), 0, "{list}");
        for vehicle in EVERY_VEHICLE {
            assert_eq!(
                warns(&rules, vehicle),
                held.contains(&vehicle),
                "{vehicle:?} with {list}"
            );
        }
    }
}

#[test]
fn a_rule_for_other_vehicles_is_not_told_of_as_out_of_date() {
    let mut old = with("valid_until", json!("2026-12-14"));
    old["vehicles"] = json!(["car"]);
    let found = rules(&[old]).check(
        Some(1),
        RestrictedVehicle::Motorcycle,
        &inside(),
        at(12, 15, 8, 0),
        0,
    );
    assert_eq!(found, RouteRestrictions::default());
}

#[test]
fn a_list_of_vehicles_that_cannot_be_read_leaves_the_zone_out() {
    for list in [
        json!(vec!["car"; MAX_VEHICLES + 1]),
        json!("car"),
        json!(null),
        json!([1]),
    ] {
        let rules = rules(&[with("vehicles", list.clone())]);
        assert_eq!(rules.skipped_zones(), 1, "{list}");
    }
    let longest = rules(&[with("vehicles", json!(vec!["car"; MAX_VEHICLES]))]);
    assert_eq!(longest.skipped_zones(), 0);
}

#[test]
fn a_heavy_car_is_a_truck_to_the_rules() {
    let size = |weight| VehicleSize::new(3.0, 2.0, 7.0, weight);
    for (kind, size, vehicle) in [
        (VehicleKind::Car, None, RestrictedVehicle::Car),
        (VehicleKind::Car, size(3.5), RestrictedVehicle::Car),
        (VehicleKind::Car, size(3.6), RestrictedVehicle::Truck),
        (
            VehicleKind::Motorcycle,
            size(7.5),
            RestrictedVehicle::Motorcycle,
        ),
        (VehicleKind::Scooter, size(7.5), RestrictedVehicle::Scooter),
    ] {
        assert_eq!(RestrictedVehicle::of(kind, size), vehicle);
    }
}

#[test]
fn a_bad_zone_is_left_out_and_the_others_stay() {
    let bad = [
        with("id", json!("")),
        with("country", json!("br")),
        with("source", json!(null)),
        with("utc_offset_min", json!(2000)),
        with("valid_until", json!("2027-02-29")),
        with("valid_until", json!("2019-01-01")),
        with("polygon", json!([[0.0, 0.0], [0.0, 0.1]])),
        with("polygon", json!([[0.0, 0.0], [0.0, 200.0], [0.1, 0.1]])),
        with("polygon", json!(vec![[0.0, 0.0]; MAX_POLYGON_POINTS + 1])),
        with("windows", json!([])),
        with(
            "windows",
            json!([{"weekday": "mon", "start_min": 60, "end_min": 60}]),
        ),
        with(
            "windows",
            json!([{"weekday": "mon", "start_min": 0, "end_min": 1441}]),
        ),
        with("digits", json!({"monday": [1]})),
        with("digits", json!({"mon": [10]})),
        with(
            "suspended",
            json!([{"from": "2027-01-02", "until": "2027-01-01"}]),
        ),
        with("holidays", json!(["tomorrow"])),
        json!("not a zone"),
        // The same id twice.
        zone(),
    ];
    let mut zones = vec![zone()];
    zones.extend(bad);
    let rules = rules(&zones);
    assert_eq!(rules.skipped_zones(), zones.len() - 1);
    assert_eq!(hit_count(&rules, 1, at(12, 14, 8, 0)), 1);
}

#[test]
fn a_file_that_cannot_be_used_says_why() {
    let read = |bytes: &[u8]| RestrictionRules::from_bytes(bytes).unwrap_err();
    assert!(matches!(read(b"{"), RestrictionsError::Json(_)));
    assert!(matches!(read(b"[]"), RestrictionsError::NotRules));
    assert!(matches!(
        read(br#"{"version":1}"#),
        RestrictionsError::NotRules
    ));
    assert!(matches!(
        read(br#"{"version":2,"zones":[]}"#),
        RestrictionsError::Version(2)
    ));
    assert!(matches!(
        read(&vec![b' '; MAX_BYTES + 1]),
        RestrictionsError::TooLarge { .. }
    ));
    assert!(matches!(
        read(&file(&vec![json!({}); MAX_ZONES + 1])),
        RestrictionsError::TooManyZones { .. }
    ));
}

#[test]
fn dates_are_counted_from_1970() {
    assert_eq!(days_from_civil(1970, 1, 1), 0);
    assert_eq!(days_from_civil(2000, 3, 1), 11_017);
    assert_eq!(read_day(&json!("2028-02-29")), Some(21_243));
    // A Thursday, and the Wednesday before it.
    assert_eq!(weekday(0), 3);
    assert_eq!(weekday(-1), 2);
}

#[test]
fn a_drive_is_guessed_at_city_pace_and_bounded() {
    assert_eq!(expected_duration_ms(Meters::new(30_000.0)), 3_600_000);
    // A start at the edge of the number range does not overflow.
    let found = rules(&[zone()]).check(
        Some(1),
        RestrictedVehicle::Car,
        &across(),
        i64::MAX,
        u64::MAX,
    );
    assert_eq!(found.hits, []);
}

#[test]
fn each_zone_is_named_once_in_the_order_of_the_file() {
    let zones = [("1", "B"), ("2", "A"), ("3", "B")].map(|(id, name)| {
        let mut zone = with("name", json!(name));
        zone["id"] = json!(id);
        zone
    });
    assert_eq!(rules(&zones).names(), ["B", "A"]);
}
