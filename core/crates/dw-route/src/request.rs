//! What the route service is asked for a road route, in the words of Valhalla.
//!
//! The options are those of its `auto` costing, of its `truck` costing for a large
//! vehicle, and of its `motorcycle` and `motor_scooter` costings:
//! <https://valhalla.github.io/valhalla/api/route/api-reference/>

use std::ops::RangeInclusive;

use dw_geo::{Bearing, LatLng};
use serde_json::Value;

use crate::avoid_street::{AvoidedStreet, points_to_avoid};
use crate::curves::Curves;
use crate::road::{MAX_ROAD_CHOICES, MAX_STOPS};

/// Seconds a turn onto another road costs when fewer turns are wanted. The service charges 5.
const FEWER_TURNS_PENALTY_S: u32 = 60;

/// The most spots the driver points at that a road route is asked to stay away from.
pub const MAX_AVOIDED: usize = 10;

/// The most points of any kind one request leaves out. The public service takes no more.
pub(crate) const MAX_EXCLUDED: usize = 50;

/// How far from the heading asked for a road may run and still be taken.
const HEADING_TOLERANCE_DEG: u32 = 60;

/// Which road route to ask for.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum RouteStyle {
    /// The route of the service as it comes, with nothing changed.
    #[default]
    Comfortable,
    /// Highways are favoured.
    Fastest,
    /// The least distance, off the tolls and the highways when these are avoided.
    Shortest,
    /// A longer way is taken over leaving the road.
    FewerTurns,
    /// The road that bends the most, for the pleasure of the drive.
    Curvy(Curves),
}

/// The size of a large vehicle: a van, a motorhome or a truck.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct VehicleSize {
    height_m: f64,
    width_m: f64,
    length_m: f64,
    weight_t: f64,
}

const HEIGHT_M: RangeInclusive<f64> = 1.5..=5.0;
const WIDTH_M: RangeInclusive<f64> = 1.5..=3.0;
const LENGTH_M: RangeInclusive<f64> = 3.0..=25.0;
const WEIGHT_T: RangeInclusive<f64> = 1.0..=60.0;
/// Up to this weight most countries license and sign a vehicle as a car.
const LIGHT_UP_TO_T: f64 = 3.5;

impl VehicleSize {
    /// `None` when any of the four is outside what a road vehicle can be. Metres and metric
    /// tons.
    #[must_use]
    pub fn new(height_m: f64, width_m: f64, length_m: f64, weight_t: f64) -> Option<Self> {
        let valid = HEIGHT_M.contains(&height_m)
            && WIDTH_M.contains(&width_m)
            && LENGTH_M.contains(&length_m)
            && WEIGHT_T.contains(&weight_t);
        valid.then_some(Self {
            height_m,
            width_m,
            length_m,
            weight_t,
        })
    }

    pub(crate) const fn height_m(self) -> f64 {
        self.height_m
    }

    pub(crate) const fn width_m(self) -> f64 {
        self.width_m
    }

    pub(crate) const fn weight_t(self) -> f64 {
        self.weight_t
    }

    /// Whether it is over [`LIGHT_UP_TO_T`], where it stops counting as a car.
    pub(crate) const fn is_truck(self) -> bool {
        self.weight_t > LIGHT_UP_TO_T
    }

    /// The costing model and its members. A van or a motorhome up to [`LIGHT_UP_TO_T`] is a
    /// car that is tall and wide: as a truck it would be kept off every road closed to goods
    /// vehicles, which it may use.
    fn costing(self) -> (&'static str, Vec<String>) {
        let mut members = vec![
            format!(r#""height":{:.2}"#, self.height_m),
            format!(r#""width":{:.2}"#, self.width_m),
        ];
        if !self.is_truck() {
            return ("auto", members);
        }
        members.push(format!(r#""length":{:.2}"#, self.length_m));
        members.push(format!(r#""weight":{:.2}"#, self.weight_t));
        ("truck", members)
    }
}

/// What the driver rides.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum VehicleKind {
    #[default]
    Car,
    Motorcycle,
    /// A small two wheeler, which the service keeps to the roads a moped may use.
    Scooter,
}

/// The choices of the driver for a road route.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
#[expect(
    clippy::struct_excessive_bools,
    reason = "each one is a switch of its own the driver sees"
)]
pub struct RouteOptions {
    pub style: RouteStyle,
    pub avoid_highways: bool,
    pub avoid_tolls: bool,
    pub avoid_ferries: bool,
    /// Set, the service finds no route at all when only an unpaved one leads there.
    pub avoid_unpaved: bool,
    pub vehicle_kind: VehicleKind,
    /// Set for a large vehicle, which is then kept off roads it does not fit. Only a car can
    /// be one: it is not used for a motorcycle or a scooter.
    pub vehicle: Option<VehicleSize>,
    /// How many people are in the car, the driver included. With two or more it may use the
    /// carpool lanes for that many. Zero, the default, is taken as one.
    pub aboard: u8,
}

impl RouteOptions {
    /// The members of the costing options, none when the service is left to its own.
    fn costing(self) -> Vec<String> {
        let mut costing = Vec::new();
        match self.style {
            RouteStyle::Shortest => {
                // The scooter costing has no say on highways or tolls.
                let avoids = self.avoid_ferries
                    || (self.vehicle_kind != VehicleKind::Scooter
                        && (self.avoid_highways || self.avoid_tolls));
                // `shortest` makes the service weigh the length and nothing else, the switches
                // included. `use_distance` weighs the length in place of the time, and leaves
                // the factors of tolls and highways in force.
                costing.push(
                    if avoids {
                        r#""use_distance":1.0"#
                    } else {
                        r#""shortest":true"#
                    }
                    .to_owned(),
                );
            }
            RouteStyle::FewerTurns => {
                costing.push(format!(r#""maneuver_penalty":{FEWER_TURNS_PENALTY_S}"#));
            }
            RouteStyle::Comfortable | RouteStyle::Fastest | RouteStyle::Curvy(_) => {}
        }
        if self.avoid_ferries {
            costing.push(r#""use_ferry":0.0"#.to_owned());
        }
        if self.vehicle_kind == VehicleKind::Car && self.vehicle.is_none() {
            if self.aboard >= 2 {
                costing.push(r#""include_hov2":true"#.to_owned());
            }
            if self.aboard >= 3 {
                costing.push(r#""include_hov3":true"#.to_owned());
            }
        }
        if self.avoid_unpaved {
            costing.push(r#""exclude_unpaved":true"#.to_owned());
        }
        if self.vehicle_kind == VehicleKind::Scooter {
            return costing;
        }
        if self.avoid_highways {
            costing.push(r#""use_highways":0.0"#.to_owned());
        } else if self.style == RouteStyle::Fastest {
            costing.push(r#""use_highways":1.0"#.to_owned());
        } else if let RouteStyle::Curvy(curves) = self.style {
            costing.push(format!(r#""use_highways":{:.1}"#, curves.use_highways()));
        }
        if self.avoid_tolls {
            costing.push(r#""use_tolls":0.0"#.to_owned());
        }
        costing
    }
}

/// The body of a route request: a vehicle from one point to another through `stops` in order,
/// nothing spoken. With no stops other routes are asked for too, which the service does not
/// give for a route with stops. Nor are they asked for on the way, with a `heading`, where nobody
/// chooses and the answer is waited for: only when one of them may be the one off the `streets`, or
/// the one with no toll or ferry, or with the curves, that the `options` ask for. No more than [`MAX_STOPS`] stops are asked for. The road
/// nearest each of the `avoided` points is left out, up to [`MAX_AVOIDED`] of them, and so
/// are the known stretches of the `streets`. The answer names the roads it takes, to tell the
/// routes apart and whether one still runs along a street to avoid. With a `heading`, the way the
/// vehicle moves, the route leaves that way, so it does not begin with a U-turn.
#[must_use]
pub fn road_route_request(
    (from, heading): (LatLng, Option<Bearing>),
    stops: &[LatLng],
    to: LatLng,
    options: RouteOptions,
    avoided: &[LatLng],
    streets: &[AvoidedStreet],
) -> String {
    let picky = options.avoid_tolls
        || options.avoid_ferries
        || matches!(options.style, RouteStyle::Curvy(_));
    let others = if stops.is_empty() && (heading.is_none() || !streets.is_empty() || picky) {
        MAX_ROAD_CHOICES - 1
    } else {
        0
    };
    let way: Vec<LatLng> = std::iter::once(from)
        .chain(stops.iter().copied())
        .chain(std::iter::once(to))
        .collect();
    let away = away_from(avoided, streets, &way);
    let extras = Extras {
        others,
        names: true,
        facing: (heading, None),
        picked: true,
    };
    request(from, stops, to, options, &away, extras)
}

/// The `avoided` spots, then the stretches of the `streets` in the `way`, as many as fit.
fn away_from(avoided: &[LatLng], streets: &[AvoidedStreet], way: &[LatLng]) -> Vec<LatLng> {
    let mut away: Vec<LatLng> = avoided.iter().take(MAX_AVOIDED).copied().collect();
    away.extend(points_to_avoid(streets, way, MAX_EXCLUDED - away.len()));
    away
}

/// The body of a request for one leg of a line the driver draws. As [`road_route_request`]
/// with no stops, but no other routes are asked for: the driver chooses with the next point.
/// A leg that leads `onto` a line already there arrives the way that line runs.
#[must_use]
pub fn road_leg_request(
    from: LatLng,
    to: LatLng,
    options: RouteOptions,
    avoided: &[LatLng],
    streets: &[AvoidedStreet],
    onto: Option<Bearing>,
) -> String {
    let away = away_from(avoided, streets, &[from, to]);
    let extras = Extras {
        picked: true,
        facing: (None, onto),
        ..Extras::default()
    };
    request(from, &[], to, options, &away, extras)
}

/// The body of a request for one leg of a drawn line and for the other ways to drive it.
#[must_use]
pub fn road_leg_ways_request(
    from: LatLng,
    to: LatLng,
    options: RouteOptions,
    avoided: &[LatLng],
    streets: &[AvoidedStreet],
) -> String {
    let extras = Extras {
        others: MAX_ROAD_CHOICES - 1,
        picked: true,
        ..Extras::default()
    };
    let away = away_from(avoided, streets, &[from, to]);
    request(from, &[], to, options, &away, extras)
}

/// The body of the one request for a way back to a drawn line: from where the driver is,
/// facing the way they move when that is known, to a point of the line, joined the way the
/// line runs there. [`road_leg_request`] otherwise.
#[must_use]
pub fn way_back_request(
    (from, heading): (LatLng, Option<Bearing>),
    (to, to_heading): (LatLng, Bearing),
    options: RouteOptions,
    avoided: &[LatLng],
    streets: &[AvoidedStreet],
) -> String {
    let extras = Extras {
        facing: (heading, Some(to_heading)),
        // The way may come by a street to avoid between the points it was told: its name tells.
        names: !streets.is_empty(),
        ..Extras::default()
    };
    let away = away_from(avoided, streets, &[from, to]);
    request(from, &[], to, options, &away, extras)
}

/// What a request asks for besides the way itself.
#[derive(Clone, Copy, Default)]
struct Extras {
    /// How many other routes.
    others: usize,
    /// The names of the roads taken.
    names: bool,
    /// The headings to leave and to arrive in.
    facing: (Option<Bearing>, Option<Bearing>),
    /// The places were picked on a map, where nobody means the tunnel under a street.
    picked: bool,
}

fn request(
    from: LatLng,
    stops: &[LatLng],
    to: LatLng,
    options: RouteOptions,
    avoided: &[LatLng],
    extras: Extras,
) -> String {
    let (first, last) = extras.facing;
    let kind = if stops.is_empty() {
        ""
    } else {
        r#","type":"break""#
    };
    let end = stops.len().min(MAX_STOPS) + 1;
    let locations: Vec<String> = std::iter::once(&from)
        .chain(stops.iter().take(MAX_STOPS))
        .chain(std::iter::once(&to))
        .enumerate()
        .map(|(at, point)| {
            let heading = match at {
                0 => first,
                at if at == end => last,
                _ => None,
            };
            // A vehicle on the move may be in a tunnel, so its own place is taken as it is. One
            // that stands still with a position has a view of the sky.
            let facing = match heading {
                Some(heading) => format!(
                    r#","heading":{:.0},"heading_tolerance":{HEADING_TOLERANCE_DEG}"#,
                    heading.degrees()
                ),
                None if extras.picked => r#","search_filter":{"exclude_tunnel":true}"#.to_owned(),
                None => String::new(),
            };
            format!(
                r#"{{"lat":{:.6},"lon":{:.6}{kind}{facing}}}"#,
                point.lat(),
                point.lng()
            )
        })
        .collect();
    let alternates = if extras.others > 0 {
        format!(r#","alternates":{}"#, extras.others)
    } else {
        String::new()
    };
    let mut costing = options.costing();
    let model = match (options.vehicle_kind, options.vehicle) {
        (VehicleKind::Car, Some(vehicle)) => {
            let (model, members) = vehicle.costing();
            costing.extend(members);
            model
        }
        (VehicleKind::Car, None) => "auto",
        (VehicleKind::Motorcycle, _) => "motorcycle",
        (VehicleKind::Scooter, _) => "motor_scooter",
    };
    let costing_options = if costing.is_empty() {
        String::new()
    } else {
        format!(
            r#","costing_options":{{"{model}":{{{}}}}}"#,
            costing.join(",")
        )
    };
    let excluded: Vec<String> = avoided
        .iter()
        .take(MAX_EXCLUDED)
        .map(|point| format!(r#"{{"lat":{:.6},"lon":{:.6}}}"#, point.lat(), point.lng()))
        .collect();
    let exclude_locations = if excluded.is_empty() {
        String::new()
    } else {
        format!(r#","exclude_locations":[{}]"#, excluded.join(","))
    };
    // The lanes are of the turns, so they come only where those are named.
    let directions = if extras.names {
        r#"maneuvers","turn_lanes":true"#
    } else {
        r#"none""#
    };
    format!(
        r#"{{"locations":[{}],"costing":"{model}","directions_type":"{directions},"units":"kilometers"{alternates}{costing_options}{exclude_locations}}}"#,
        locations.join(","),
    )
}

/// The body of a route request for a car that leaves at `local_time`, such as `2027-01-10T11:00`,
/// by the clock where it is: roads closed at that hour are then gone around. The whole way is
/// calculated for that one moment, or the service would give no second way beside the best.
/// Works on the body of any route request of this crate, and gives one back as it is for what is
/// not a time.
#[must_use]
pub fn leaving_at(body: &str, local_time: &str) -> String {
    /// The service's word for a moment that does not move on along the way.
    const ONE_MOMENT: u8 = 3;
    let is_time = local_time.len() == "2027-01-10T11:00".len()
        && local_time.bytes().enumerate().all(|(at, byte)| match at {
            4 | 7 => byte == b'-',
            10 => byte == b'T',
            13 => byte == b':',
            _ => byte.is_ascii_digit(),
        });
    match body.trim_end().strip_suffix('}') {
        Some(open) if is_time => {
            format!(r#"{open},"date_time":{{"type":{ONE_MOMENT},"value":"{local_time}"}}}}"#)
        }
        _ => body.to_owned(),
    }
}

/// How far from a place a road still counts as the road to it, once the nearest one let no car
/// through. A wide avenue closed for the day and the block beside it fit in this.
const FURTHER_M: u32 = 100;

/// The body of a route request that may start, stop and end on any road within
/// [`FURTHER_M`] of its places, not only on the nearest: the way to a place on a street that is
/// closed at this hour then ends on the open one beside it. A vehicle on the move is where it
/// is, so with `moving` the start is left alone. `None` for what is not a route request.
#[must_use]
pub fn reaching_further(body: &str, moving: bool) -> Option<String> {
    let mut request: Value = serde_json::from_str(body).ok()?;
    let places = request.get_mut("locations")?.as_array_mut()?;
    for place in places.iter_mut().skip(usize::from(moving)) {
        place
            .as_object_mut()?
            .insert("radius".to_owned(), Value::from(FURTHER_M));
    }
    Some(request.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const PLAIN: &str = r#"{"locations":[{"lat":-23.561414,"lon":-46.655881,"search_filter":{"exclude_tunnel":true}},{"lat":48.858370,"lon":2.294481,"search_filter":{"exclude_tunnel":true}}],"costing":"auto","directions_type":"maneuvers","turn_lanes":true,"units":"kilometers","alternates":2}"#;

    #[test]
    fn a_request_can_say_when_the_car_leaves() {
        let timed = leaving_at(PLAIN, "2027-01-10T11:00");
        let read: Value = serde_json::from_str(&timed).unwrap();
        assert_eq!(read["date_time"]["value"], "2027-01-10T11:00");
        assert_eq!(read["date_time"]["type"], 3);
        assert_eq!(read["alternates"], 2);
        for wrong in ["", "now", "2027-01-10 11:00", r#"2027-01-10T1","a"#] {
            assert_eq!(leaving_at(PLAIN, wrong), PLAIN);
        }
    }

    #[test]
    fn a_wider_request_reaches_the_roads_beside_each_place_and_keeps_the_rest() {
        let wide = reaching_further(&leaving_at(PLAIN, "2027-01-10T11:00"), false).unwrap();
        let mut read: Value = serde_json::from_str(&wide).unwrap();
        for place in read["locations"].as_array_mut().unwrap() {
            assert_eq!(
                place.as_object_mut().unwrap().remove("radius").unwrap(),
                100
            );
        }
        let timed: Value = serde_json::from_str(&leaving_at(PLAIN, "2027-01-10T11:00")).unwrap();
        assert_eq!(read, timed);

        for wrong in ["", "[]", r#"{"locations":1}"#, r#"{"locations":[1]}"#] {
            assert_eq!(reaching_further(wrong, false), None, "{wrong}");
        }
    }

    #[test]
    fn a_wider_request_leaves_a_vehicle_on_the_move_on_its_own_road() {
        let wide: Value = serde_json::from_str(&reaching_further(PLAIN, true).unwrap()).unwrap();

        assert!(wide["locations"][0].get("radius").is_none());
        assert_eq!(wide["locations"][1]["radius"], 100);
    }

    #[test]
    fn other_routes_are_asked_for_on_the_move_only_when_one_may_serve_better() {
        let at = |lng| LatLng::new(0.0, lng).unwrap();
        let with = |options, heading, streets: &[AvoidedStreet]| {
            road_route_request((at(0.0), heading), &[], at(0.1), options, &[], streets)
                .contains("alternates")
        };
        let ask =
            |heading, streets: &[AvoidedStreet]| with(RouteOptions::default(), heading, streets);
        let moving = Some(Bearing::new(270.0));
        let street = AvoidedStreet {
            name: "Avoided Street".to_owned(),
            points: vec![at(0.05)],
            missed: Vec::new(),
        };

        assert!(ask(None, &[]));
        assert!(!ask(moving, &[]));
        assert!(ask(moving, &[street]));
        // What the driver rules out is only weighed by the service: another route may have none.
        let no_tolls = RouteOptions {
            avoid_tolls: true,
            ..RouteOptions::default()
        };
        let no_ferries = RouteOptions {
            avoid_ferries: true,
            ..RouteOptions::default()
        };
        assert!(with(no_tolls, moving, &[]));
        assert!(with(no_ferries, moving, &[]));
    }

    #[test]
    fn a_route_asked_for_on_the_move_leaves_the_way_the_vehicle_faces() {
        let at = |lng| LatLng::new(0.0, lng).unwrap();
        let ask = |heading| {
            let options = RouteOptions::default();
            road_route_request((at(0.0), heading), &[at(0.05)], at(0.1), options, &[], &[])
        };

        let facing = ask(Some(Bearing::new(270.0)));

        let first = r#""lon":0.000000,"type":"break","heading":270,"heading_tolerance":60}"#;
        assert!(facing.contains(first), "{facing}");
        assert_eq!(facing.matches("heading_tolerance").count(), 1, "{facing}");
        assert!(!ask(None).contains("heading"));
        // The vehicle may be in a tunnel. A place picked on the map is never one.
        assert_eq!(facing.matches("exclude_tunnel").count(), 2, "{facing}");
        assert_eq!(ask(None).matches("exclude_tunnel").count(), 3);
    }

    #[test]
    fn a_street_is_left_out_with_the_spots_and_the_roads_are_named() {
        let at = |lat, lng| LatLng::new(lat, lng).unwrap();
        let spot = at(0.002, 0.05);
        let points: Vec<LatLng> = (0..60)
            .map(|i| at(0.001, 0.01 + f64::from(i) * 0.001))
            .collect();
        let streets = [AvoidedStreet {
            name: "High Street".to_owned(),
            points,
            missed: Vec::new(),
        }];
        let ask = |spots: &[LatLng], streets: &[AvoidedStreet]| {
            let options = RouteOptions::default();
            road_route_request(
                (at(0.0, 0.0), None),
                &[],
                at(0.0, 0.1),
                options,
                spots,
                streets,
            )
        };
        let body: serde_json::Value = serde_json::from_str(&ask(&[spot], &streets)).unwrap();
        let excluded = body["exclude_locations"].as_array().unwrap();
        // The service refuses a request with more.
        assert_eq!(excluded.len(), MAX_EXCLUDED);
        assert_eq!(excluded[0]["lat"], 0.002);
        assert_eq!(body["directions_type"], "maneuvers");
        // The roads are named with no street to avoid too: they tell the routes apart.
        assert!(ask(&[spot], &[]).contains(r#""directions_type":"maneuvers""#));
    }

    #[test]
    fn a_way_back_faces_the_way_driven_and_joins_the_way_the_line_runs() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions::default();

        let body = way_back_request(
            (from, Some(Bearing::new(90.0))),
            (to, Bearing::new(180.0)),
            options,
            &[],
            &[],
        );
        assert!(body.contains(r#""lon":-46.655881,"heading":90,"heading_tolerance":60}"#));
        assert!(body.contains(r#""lon":2.294481,"heading":180,"heading_tolerance":60}"#));
        assert!(!body.contains("alternates"));

        let still = way_back_request((from, None), (to, Bearing::new(0.0)), options, &[], &[]);
        assert!(still.contains(r#""lon":-46.655881}"#));
    }

    #[test]
    fn the_ways_of_a_leg_are_asked_for_as_the_leg_with_other_routes() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions::default();

        let ways = road_leg_ways_request(from, to, options, &[], &[]);

        assert!(ways.contains(r#""alternates":2"#));
        assert_eq!(
            ways.replace(r#","alternates":2"#, ""),
            road_leg_request(from, to, options, &[], &[], None)
        );
    }

    #[test]
    fn a_way_back_asks_for_names_only_to_know_the_streets_to_avoid() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(-23.56, -46.65).unwrap();
        let ask = |streets: &[AvoidedStreet]| {
            way_back_request(
                (from, None),
                (to, Bearing::new(90.0)),
                RouteOptions::default(),
                &[],
                streets,
            )
        };
        let street = AvoidedStreet {
            name: "Rua Augusta".to_owned(),
            points: Vec::new(),
            missed: Vec::new(),
        };
        assert!(ask(&[]).contains(r#""directions_type":"none""#));
        assert!(ask(&[street]).contains(r#""directions_type":"maneuvers""#));
    }

    #[test]
    fn a_drawn_leg_asks_for_no_other_routes() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions::default();

        let leg = road_leg_request(from, to, options, &[], &[], None);
        let route = road_route_request((from, None), &[], to, options, &[], &[]);

        assert_eq!(
            leg,
            route.replace(r#","alternates":2"#, "").replace(
                r#""directions_type":"maneuvers","turn_lanes":true"#,
                r#""directions_type":"none""#
            )
        );
        assert_ne!(leg, route);

        // Onto a line already there it arrives the way that line runs, and leaves as it likes.
        let onto = Some(Bearing::new(90.0));
        let joining = road_leg_request(from, to, options, &[], &[], onto);
        assert_eq!(joining.matches(r#""heading":90"#).count(), 1);
        assert!(joining.contains(r#""lon":2.294481,"heading":90"#));
    }

    #[test]
    fn a_curvy_route_leaves_the_highway_the_more_the_more_curves_are_wanted() {
        let few = asked(RouteStyle::Curvy(Curves::Few), false, false);
        assert!(few.contains(r#""use_highways":0.3"#));
        let most = asked(RouteStyle::Curvy(Curves::Most), false, false);
        assert!(most.contains(r#""use_highways":0.0"#));
        let avoided = asked(RouteStyle::Curvy(Curves::Few), true, false);
        assert_eq!(avoided.matches("use_highways").count(), 1);
        assert!(avoided.contains(r#""use_highways":0.0"#));
    }

    fn asked(style: RouteStyle, avoid_highways: bool, avoid_tolls: bool) -> String {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions {
            style,
            avoid_highways,
            avoid_tolls,
            ..RouteOptions::default()
        };
        road_route_request((from, None), &[], to, options, &[], &[])
    }

    fn large(style: RouteStyle, vehicle: Option<VehicleSize>) -> String {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions {
            style,
            vehicle,
            ..RouteOptions::default()
        };
        road_route_request((from, None), &[], to, options, &[], &[])
    }

    fn with_truck(members: &str) -> String {
        let plain = PLAIN.replace(r#""costing":"auto""#, r#""costing":"truck""#);
        let open = plain.strip_suffix('}').unwrap();
        format!(r#"{open},"costing_options":{{"truck":{{{members}}}}}}}"#)
    }

    #[test]
    fn a_large_vehicle_is_asked_for_as_a_truck_of_its_size() {
        let size = VehicleSize::new(3.2, 2.3, 7.0, 7.5);
        let sizes = r#""height":3.20,"width":2.30,"length":7.00,"weight":7.50"#;
        assert_eq!(large(RouteStyle::Comfortable, size), with_truck(sizes));
        assert_eq!(
            large(RouteStyle::Shortest, size),
            with_truck(&format!(r#""shortest":true,{sizes}"#))
        );
        assert_eq!(large(RouteStyle::Comfortable, None), PLAIN);
    }

    #[test]
    fn a_light_van_is_a_tall_wide_car_and_not_a_truck() {
        let van = VehicleSize::new(3.2, 2.3, 7.0, 3.5);
        assert_eq!(
            large(RouteStyle::Comfortable, van),
            with_costing(r#""height":3.20,"width":2.30"#)
        );
    }

    #[test]
    fn a_size_no_vehicle_has_is_not_taken() {
        assert!(VehicleSize::new(1.5, 1.5, 3.0, 1.0).is_some());
        assert!(VehicleSize::new(5.0, 3.0, 25.0, 60.0).is_some());
        for (height, width, length, weight) in [
            (1.4, 2.0, 6.0, 3.0),
            (3.0, 3.1, 6.0, 3.0),
            (3.0, 2.0, 25.5, 3.0),
            (3.0, 2.0, 6.0, 0.0),
            (f64::NAN, 2.0, 6.0, 3.0),
            (3.0, 2.0, 6.0, f64::INFINITY),
        ] {
            assert_eq!(VehicleSize::new(height, width, length, weight), None);
        }
    }

    fn with_costing(members: &str) -> String {
        let open = PLAIN.strip_suffix('}').unwrap();
        format!(r#"{open},"costing_options":{{"auto":{{{members}}}}}}}"#)
    }

    fn ridden(
        vehicle_kind: VehicleKind,
        style: RouteStyle,
        vehicle: Option<VehicleSize>,
    ) -> String {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        let options = RouteOptions {
            style,
            avoid_highways: true,
            avoid_tolls: true,
            vehicle_kind,
            vehicle,
            ..RouteOptions::default()
        };
        road_route_request((from, None), &[], to, options, &[], &[])
    }

    fn with_model(model: &str, members: &str) -> String {
        let plain = PLAIN.replace(r#""costing":"auto""#, &format!(r#""costing":"{model}""#));
        if members.is_empty() {
            return plain;
        }
        let open = plain.strip_suffix('}').unwrap();
        format!(r#"{open},"costing_options":{{"{model}":{{{members}}}}}}}"#)
    }

    #[test]
    fn a_motorcycle_is_asked_for_as_one_whatever_size_was_given() {
        assert_eq!(RouteOptions::default().vehicle_kind, VehicleKind::Car);
        let size = VehicleSize::new(3.2, 2.3, 7.0, 7.5);
        for vehicle in [None, size] {
            assert_eq!(
                ridden(VehicleKind::Motorcycle, RouteStyle::FewerTurns, vehicle),
                with_model(
                    "motorcycle",
                    r#""maneuver_penalty":60,"use_highways":0.0,"use_tolls":0.0"#
                )
            );
        }
    }

    #[test]
    fn a_scooter_is_not_asked_about_highways_or_tolls() {
        let size = VehicleSize::new(3.2, 2.3, 7.0, 7.5);
        for (style, members) in [
            (RouteStyle::Comfortable, ""),
            (RouteStyle::FewerTurns, r#""maneuver_penalty":60"#),
            (RouteStyle::Shortest, r#""shortest":true"#),
        ] {
            assert_eq!(
                ridden(VehicleKind::Scooter, style, size),
                with_model("motor_scooter", members)
            );
        }
    }

    #[test]
    fn stops_are_asked_for_in_order_and_without_other_routes() {
        let at = |lat| LatLng::new(lat, 2.0).unwrap();
        let body = road_route_request(
            (at(1.0), None),
            &[at(3.0), at(2.0)],
            at(4.0),
            RouteOptions::default(),
            &[],
            &[],
        );
        assert_eq!(
            body,
            r#"{"locations":[{"lat":1.000000,"lon":2.000000,"type":"break","search_filter":{"exclude_tunnel":true}},{"lat":3.000000,"lon":2.000000,"type":"break","search_filter":{"exclude_tunnel":true}},{"lat":2.000000,"lon":2.000000,"type":"break","search_filter":{"exclude_tunnel":true}},{"lat":4.000000,"lon":2.000000,"type":"break","search_filter":{"exclude_tunnel":true}}],"costing":"auto","directions_type":"maneuvers","turn_lanes":true,"units":"kilometers"}"#
        );
    }

    #[test]
    fn no_more_stops_are_asked_for_than_the_limit() {
        let at = LatLng::new(1.0, 2.0).unwrap();
        let body = road_route_request((at, None), &[at; 20], at, RouteOptions::default(), &[], &[]);
        assert_eq!(body.matches(r#""lat""#).count(), MAX_STOPS + 2);
    }

    #[test]
    fn the_default_asks_for_nothing_more() {
        assert_eq!(asked(RouteStyle::default(), false, false), PLAIN);
        assert_eq!(RouteOptions::default().style, RouteStyle::Comfortable);
    }

    #[test]
    fn each_style_asks_in_its_own_way() {
        assert_eq!(
            asked(RouteStyle::Fastest, false, false),
            with_costing(r#""use_highways":1.0"#)
        );
        assert_eq!(
            asked(RouteStyle::Shortest, false, false),
            with_costing(r#""shortest":true"#)
        );
        assert_eq!(
            asked(RouteStyle::FewerTurns, false, false),
            with_costing(r#""maneuver_penalty":60"#)
        );
    }

    #[test]
    fn each_switch_keeps_the_route_off_what_it_names() {
        assert_eq!(
            asked(RouteStyle::Comfortable, true, false),
            with_costing(r#""use_highways":0.0"#)
        );
        assert_eq!(
            asked(RouteStyle::Comfortable, false, true),
            with_costing(r#""use_tolls":0.0"#)
        );
        assert_eq!(
            asked(RouteStyle::FewerTurns, true, true),
            with_costing(r#""maneuver_penalty":60,"use_highways":0.0,"use_tolls":0.0"#)
        );
    }

    #[test]
    fn a_ferry_and_an_unpaved_road_are_kept_off_with_any_vehicle() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        for (vehicle_kind, model) in [
            (VehicleKind::Car, "auto"),
            (VehicleKind::Scooter, "motor_scooter"),
        ] {
            let options = RouteOptions {
                style: RouteStyle::Shortest,
                avoid_ferries: true,
                avoid_unpaved: true,
                vehicle_kind,
                ..RouteOptions::default()
            };
            assert_eq!(
                road_route_request((from, None), &[], to, options, &[], &[]),
                with_model(
                    model,
                    r#""use_distance":1.0,"use_ferry":0.0,"exclude_unpaved":true"#
                )
            );
        }
    }

    #[test]
    fn avoiding_highways_wins_over_favouring_them() {
        assert_eq!(
            asked(RouteStyle::Fastest, true, false),
            with_costing(r#""use_highways":0.0"#)
        );
    }

    #[test]
    fn carpool_lanes_are_asked_for_only_with_enough_people_in_a_car() {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let asked = |aboard, vehicle_kind, vehicle| {
            let options = RouteOptions {
                vehicle_kind,
                vehicle,
                aboard,
                ..RouteOptions::default()
            };
            let body = road_route_request((from, None), &[], from, options, &[], &[]);
            (body.contains("include_hov2"), body.contains("include_hov3"))
        };
        let (car, none) = (VehicleKind::Car, (false, false));
        assert_eq!(asked(0, car, None), none);
        assert_eq!(asked(1, car, None), none);
        assert_eq!(asked(2, car, None), (true, false));
        assert_eq!(asked(3, car, None), (true, true));
        assert_eq!(asked(3, VehicleKind::Motorcycle, None), none);
        let truck = VehicleSize::new(3.5, 2.5, 10.0, 12.0);
        assert!(truck.is_some());
        assert_eq!(asked(3, car, truck), none);
    }

    #[test]
    fn the_shortest_way_still_keeps_off_tolls_and_highways() {
        for (highways, tolls, members) in [
            (
                true,
                true,
                r#""use_distance":1.0,"use_highways":0.0,"use_tolls":0.0"#,
            ),
            (true, false, r#""use_distance":1.0,"use_highways":0.0"#),
            (false, true, r#""use_distance":1.0,"use_tolls":0.0"#),
        ] {
            let body = asked(RouteStyle::Shortest, highways, tolls);
            assert_eq!(body, with_costing(members));
        }
    }

    fn avoiding(avoided: &[LatLng]) -> String {
        let from = LatLng::new(-23.561_414, -46.655_881).unwrap();
        let to = LatLng::new(48.858_37, 2.294_481).unwrap();
        road_route_request((from, None), &[], to, RouteOptions::default(), avoided, &[])
    }

    #[test]
    fn each_place_to_avoid_is_left_out_of_the_route() {
        let at = |lat, lng| LatLng::new(lat, lng).unwrap();
        let open = PLAIN.strip_suffix('}').unwrap();
        assert_eq!(avoiding(&[]), PLAIN);
        assert_eq!(
            avoiding(&[at(1.0, 2.0), at(-3.5, 4.25)]),
            format!(
                r#"{open},"exclude_locations":[{{"lat":1.000000,"lon":2.000000}},{{"lat":-3.500000,"lon":4.250000}}]}}"#
            )
        );
    }

    #[test]
    fn no_more_places_are_avoided_than_the_limit() {
        let at = LatLng::new(1.0, 2.0).unwrap();
        let body = avoiding(&[at; 20]);
        assert_eq!(body.matches(r#""lat""#).count(), MAX_AVOIDED + 2);
    }
}
