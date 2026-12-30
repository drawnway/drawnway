//! What holds on stretches of a route and is not in the answer of the map matching: limits of
//! some hours, low emission zones and tolls. All are asked of the map in one request:
//! <https://wiki.openstreetmap.org/wiki/Overpass_API/Overpass_QL>

use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::sync::Arc;

use dw_geo::{LatLng, Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::RouteError;
use crate::carpool::{CarpoolStretch, carpool_stretches, joined};
use crate::conditional::{TimedRule, timed_rules};
use crate::overpass;
use crate::provider::query_points;
use crate::school::{SchoolStretch, school_stretches, whole_zones};
use crate::tolls::{OwnToll, TollPlaza, plazas_along, toll_points_query, with_own_prices};
use crate::way_match::{ON_WAY_M, along_way, geometry_of};
use crate::xml::clean_name;

/// Roads and zones read from one answer.
const MAX_ELEMENTS: usize = 5_000;
/// Stretches kept of each kind.
const MAX_STRETCHES: usize = 1_000;
/// Zones measured against the route.
pub(crate) const MAX_ZONES: usize = 30;
/// Zones asked for around the route, most of which it may not enter.
pub(crate) const MAX_ZONES_ASKED: usize = 300;
/// Corners of the boundary of one zone.
const MAX_ZONE_CORNERS: usize = 50_000;
/// A shorter run along a road is where the route only meets it.
const SHORTEST_M: f64 = 30.0;
/// A route that leaves a zone for less than this is still in it, as on a road that is its edge.
const ZONE_JOINED_M: f64 = 300.0;
/// How often the line is asked whether it is in a zone, and how many times at most.
const ZONE_STEP_M: f64 = 50.0;
const ZONE_SAMPLES: f64 = 4_000.0;

/// A stretch of the route with limits of some hours.
#[derive(Debug, Clone, PartialEq)]
pub struct TimedStretch {
    pub from: Meters,
    pub to: Meters,
    rules: Arc<[TimedRule]>,
}

impl TimedStretch {
    /// The limit on `weekday`, Monday being 0, at `minute` of the local day. Of rules that
    /// hold together, the one written last counts.
    #[must_use]
    pub fn kph_at(&self, weekday: u8, minute: u16) -> Option<u16> {
        let holding = self.rules.iter().rev().find(|r| r.holds(weekday, minute));
        holding.map(|rule| rule.kph)
    }
}

/// A stretch of the route inside a low emission zone.
#[derive(Debug, Clone, PartialEq)]
pub struct ZoneStretch {
    pub from: Meters,
    pub to: Meters,
    pub name: Option<Arc<str>>,
    /// The boundary in the map, the same on every route through the zone.
    pub zone: u64,
}

/// What [`read_road_rules`] found along a route.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct RoadRules {
    /// In route order, and not overlapping.
    pub timed: Vec<TimedStretch>,
    /// In route order of where they are entered.
    pub low_emission: Vec<ZoneStretch>,
    /// In route order.
    pub tolls: Vec<TollPlaza>,
    /// In route order.
    pub carpool: Vec<CarpoolStretch>,
    /// In route order.
    pub schools: Vec<SchoolStretch>,
}

/// The query for the roads beside `line` with limits of some hours, the toll points on it, and
/// the low emission zones around it: those whose boundary is near, and those the route starts inside.
#[must_use]
pub fn road_rules_query(line: &Polyline) -> String {
    let (points, tolerance) = query_points(line);
    let reach = ON_WAY_M + tolerance;
    let mut around = String::new();
    for point in &points {
        // Writing to a `String` cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    format!(
        "[out:json][timeout:25];{}\
         way(around:{reach:.0}{around})[highway][~\"^(maxspeed(:forward|:backward)?:conditional|hov(:lanes)?(:forward|:backward)?|hazard)$\"\
         ~\"@|designated|lane|^school_zone$\"];\
         out geom {MAX_ELEMENTS};{}",
        zones_part(line.points()),
        toll_points_query(&around, tolerance)
    )
}

/// The part of a query for the low emission zones in the box around `points`, and those the
/// first of them is inside.
pub(crate) fn zones_part(points: &[LatLng]) -> String {
    let [south, west, north, east] = points.iter().fold(
        [90.0_f64, 180.0, -90.0, -180.0],
        |[south, west, north, east], point| {
            [
                south.min(point.lat()),
                west.min(point.lng()),
                north.max(point.lat()),
                east.max(point.lng()),
            ]
        },
    );
    // Over the antimeridian the box goes the short way round, from its west side to its east.
    let (west, east) = if east - west > 180.0 {
        let lngs = || points.iter().map(|point| point.lng());
        (
            lngs().filter(|lng| *lng >= 0.0).fold(180.0, f64::min),
            lngs().filter(|lng| *lng < 0.0).fold(-180.0, f64::max),
        )
    } else {
        (west, east)
    };
    let Some(start) = points.first() else {
        return String::new();
    };
    format!(
        "is_in({:.5},{:.5})->.start;area.start[boundary=low_emission_zone]->.zones;\
         (rel(pivot.zones);way(pivot.zones););out geom;\
         (rel[boundary=low_emission_zone]({south:.5},{west:.5},{north:.5},{east:.5});\
         way[boundary=low_emission_zone]({south:.5},{west:.5},{north:.5},{east:.5}););\
         out geom {MAX_ZONES_ASKED};",
        start.lat(),
        start.lng(),
    )
}

impl RoadRules {
    /// Puts what the driver paid in place of the prices of the map.
    pub fn price_tolls(&mut self, own: &[OwnToll]) {
        with_own_prices(&mut self.tolls, own);
    }
}

/// Reads the answer to [`road_rules_query`] for the same line.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, and the size errors of any file.
pub fn read_road_rules(answer: &[u8], line: &Polyline) -> Result<RoadRules, RouteError> {
    let elements = &overpass::elements(answer)?;
    let index = SegmentIndex::build(line);
    let mut timed = Vec::new();
    let mut zones = Vec::new();
    let mut carpool = Vec::new();
    let mut schools = Vec::new();
    let mut seen = HashSet::new();
    let samples = samples_of(line);
    let mut zones_left = MAX_ZONES;
    for element in elements.iter().take(MAX_ZONES_ASKED + MAX_ELEMENTS) {
        let kind = element.get("type").and_then(Value::as_str);
        let id = element.get("id").and_then(Value::as_u64);
        // A zone the route starts in is listed by both halves of the query.
        if !seen.insert((kind, id)) {
            continue;
        }
        let tag = |key: &str| element.get("tags")?.get(key)?.as_str();
        if tag("boundary") == Some("low_emission_zone") {
            if zones_left > 0 {
                let name = tag("name").and_then(clean_name);
                let zone = id.unwrap_or_default();
                // One the route never enters takes no place from another.
                if zone_stretches(element, zone, name.as_deref(), &samples, &mut zones) {
                    zones_left -= 1;
                }
            }
        } else if kind == Some("way")
            && timed.len().max(carpool.len()).max(schools.len()) < MAX_STRETCHES
        {
            timed_stretches(element, line, &index, &mut timed);
            carpool_stretches(element, line, &index, &mut carpool);
            school_stretches(element, line, &index, &mut schools);
        }
    }
    zones.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    zones.truncate(MAX_STRETCHES);
    let mut tolls = plazas_along(elements, line, &index);
    tolls.truncate(MAX_STRETCHES);
    Ok(RoadRules {
        timed: apart(timed),
        low_emission: zones,
        tolls,
        carpool: joined(carpool),
        schools: whole_zones(schools),
    })
}

/// Cuts each stretch to start where the one before ends: two roads of the map side by side
/// must not both speak for one place.
fn apart(mut stretches: Vec<TimedStretch>) -> Vec<TimedStretch> {
    stretches.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut end = 0.0_f64;
    stretches.retain_mut(|stretch| {
        stretch.from = Meters::new(stretch.from.get().max(end));
        let left = stretch.to.get() > stretch.from.get();
        end = end.max(stretch.to.get());
        left
    });
    stretches.truncate(MAX_STRETCHES);
    stretches
}

/// The stretches along one road, with the rules of the way it is driven.
fn timed_stretches(
    way: &Value,
    line: &Polyline,
    index: &SegmentIndex,
    found: &mut Vec<TimedStretch>,
) {
    let tag = |key: &str| way.get("tags")?.get(key)?.as_str();
    let Some(points) = geometry_of(way) else {
        return;
    };
    let rules =
        |key| -> Option<Arc<[TimedRule]>> { tag(key).and_then(timed_rules).map(Into::into) };
    let both = rules("maxspeed:conditional");
    let forward = rules("maxspeed:forward:conditional").or_else(|| both.clone());
    let backward = rules("maxspeed:backward:conditional").or(both);
    let one_way = tag("oneway") == Some("yes");
    for stretch in along_way(line, index, &points, SHORTEST_M) {
        // Against a one way road is beside it: on another one, such as a service lane.
        let rules = match stretch.forward {
            true => &forward,
            false if one_way => continue,
            false => &backward,
        };
        if let Some(rules) = rules {
            found.push(TimedStretch {
                from: Meters::new(stretch.from),
                to: Meters::new(stretch.to),
                rules: Arc::clone(rules),
            });
        }
    }
}

/// The sides of the boundary of an area, in no order, and the box around them.
pub(crate) struct Boundary {
    sides: Vec<(LatLng, LatLng)>,
    /// South, west, north and east.
    bounds: [f64; 4],
}

impl Boundary {
    fn new(sides: Vec<(LatLng, LatLng)>) -> Self {
        let bounds = sides.iter().fold(
            [90.0_f64, 180.0, -90.0, -180.0],
            |[south, west, north, east], (at, _)| {
                [
                    south.min(at.lat()),
                    west.min(at.lng()),
                    north.max(at.lat()),
                    east.max(at.lng()),
                ]
            },
        );
        Self { sides, bounds }
    }

    /// That of one closed ring.
    pub(crate) fn of_ring(ring: &[LatLng]) -> Self {
        Self::new(sides_along(ring).collect())
    }

    /// That of a whole zone, its holes included. None unless every corner is where two sides
    /// meet: a boundary with a gap says nothing of what is inside.
    pub(crate) fn of_zone(zone: &Value) -> Option<Self> {
        let rings: Vec<Vec<LatLng>> = match zone.get("members").and_then(Value::as_array) {
            Some(members) => members
                .iter()
                .filter(|member| member.get("type").and_then(Value::as_str) == Some("way"))
                .map(geometry_of)
                .collect::<Option<_>>()?,
            None => vec![geometry_of(zone)?],
        };
        let corners: usize = rings.iter().map(Vec::len).sum();
        if corners > MAX_ZONE_CORNERS {
            return None;
        }
        let sides: Vec<(LatLng, LatLng)> =
            rings.iter().flat_map(|ring| sides_along(ring)).collect();
        let mut ends: HashMap<(u64, u64), u32> = HashMap::new();
        for end in sides.iter().flat_map(|&(a, b)| [a, b]) {
            let key = (end.lat().to_bits(), end.lng().to_bits());
            *ends.entry(key).or_default() += 1;
        }
        let closed = !sides.is_empty() && ends.values().all(|count| count % 2 == 0);
        closed.then(|| Self::new(sides))
    }

    /// Whether a ray to the east from `at` crosses the boundary an odd number of times.
    pub(crate) fn holds(&self, at: LatLng) -> bool {
        let [south, west, north, east] = self.bounds;
        if !(south..=north).contains(&at.lat()) || !(west..=east).contains(&at.lng()) {
            return false;
        }
        let crossed = self.sides.iter().filter(|(a, b)| {
            (a.lat() > at.lat()) != (b.lat() > at.lat()) && {
                let share = (at.lat() - a.lat()) / (b.lat() - a.lat());
                at.lng() < a.lng() + share * (b.lng() - a.lng())
            }
        });
        crossed.count() % 2 == 1
    }
}

fn sides_along(ring: &[LatLng]) -> impl Iterator<Item = (LatLng, LatLng)> {
    ring.iter().copied().zip(ring.iter().copied().skip(1))
}

/// Places along the line, from its start to its end, that are looked up in every zone.
pub(crate) fn samples_of(line: &Polyline) -> Vec<(f64, LatLng)> {
    let length = line.length().get();
    let step = (length / ZONE_SAMPLES).max(ZONE_STEP_M);
    let mut samples = Vec::new();
    let mut along = 0.0;
    while along < length {
        samples.push((along, line.point_at(Meters::new(along))));
        along += step;
    }
    samples.push((length, line.point_at(Meters::new(length))));
    samples
}

/// The stretches of the line inside one zone. False when it has none.
pub(crate) fn zone_stretches(
    element: &Value,
    zone: u64,
    name: Option<&str>,
    samples: &[(f64, LatLng)],
    found: &mut Vec<ZoneStretch>,
) -> bool {
    let Some(boundary) = Boundary::of_zone(element) else {
        return false;
    };
    let mut runs: Vec<(f64, f64)> = Vec::new();
    let mut was_in = false;
    for &(along, at) in samples {
        let is_in = boundary.holds(at);
        match runs.last_mut() {
            // Left somewhere between the place before and this one.
            Some(last) if was_in => last.1 = along,
            Some(last) if is_in && along - last.1 <= ZONE_JOINED_M => last.1 = along,
            _ if is_in => runs.push((along, along)),
            _ => {}
        }
        was_in = is_in;
    }
    let name: Option<Arc<str>> = name.map(Arc::from);
    found.extend(
        runs.iter()
            .filter(|(from, to)| to > from)
            .map(|&(from, to)| ZoneStretch {
                from: Meters::new(from),
                to: Meters::new(to),
                name: name.clone(),
                zone,
            }),
    );
    !runs.is_empty()
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    const DEGREE_M: f64 = 111_195.0;

    fn at(east_m: f64, north_m: f64) -> LatLng {
        LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
    }

    /// 2 km due east.
    fn road() -> Polyline {
        Polyline::new(vec![at(0.0, 0.0), at(2_000.0, 0.0)]).unwrap()
    }

    fn geometry(points: &[(f64, f64)]) -> Value {
        let points = points.iter().map(|&(east, north)| at(east, north));
        points
            .map(|p| json!({"lat": p.lat(), "lon": p.lng()}))
            .collect()
    }

    fn way(id: u64, points: &[(f64, f64)], tags: &Value) -> Value {
        json!({"type": "way", "id": id, "tags": tags, "geometry": geometry(points)})
    }

    fn read(elements: &[Value]) -> RoadRules {
        let answer = json!({ "elements": elements }).to_string();
        read_road_rules(answer.as_bytes(), &road()).unwrap()
    }

    fn school(value: &str) -> Value {
        json!({"highway": "residential", "maxspeed:conditional": value})
    }

    #[test]
    fn a_limit_of_some_hours_is_on_the_stretch_of_its_road_and_at_its_time() {
        let tags = school("30 @ (Mo-Fr 07:00-17:00)");
        let rules = read(&[way(1, &[(500.0, 3.0), (900.0, 3.0)], &tags)]);

        let [stretch] = rules.timed.as_slice() else {
            panic!("{:?}", rules.timed)
        };
        assert!((stretch.from.get() - 500.0).abs() < 25.0, "{stretch:?}");
        assert!((stretch.to.get() - 900.0).abs() < 25.0, "{stretch:?}");
        assert_eq!(stretch.kph_at(0, 8 * 60), Some(30));
        assert_eq!(stretch.kph_at(0, 18 * 60), None);
        assert_eq!(stretch.kph_at(6, 8 * 60), None);
    }

    #[test]
    fn a_road_that_crosses_or_runs_beside_or_cannot_be_read_gives_nothing() {
        let tags = school("30 @ (07:00-17:00)");
        let crossing = way(1, &[(500.0, -200.0), (500.0, 200.0)], &tags);
        let beside = way(2, &[(500.0, 40.0), (900.0, 40.0)], &tags);
        let unread = way(3, &[(500.0, 0.0), (900.0, 0.0)], &school("30 @ (SH off)"));
        assert_eq!(read(&[crossing, beside, unread]), RoadRules::default());
    }

    #[test]
    fn each_way_of_a_road_has_its_own_limit_and_a_one_way_road_none_against_it() {
        let west = [(900.0, 0.0), (500.0, 0.0)];
        let tags = json!({"maxspeed:forward:conditional": "30 @ (07:00-17:00)",
            "maxspeed:backward:conditional": "40 @ (07:00-17:00)"});
        let rules = read(&[way(1, &west, &tags)]);
        assert_eq!(rules.timed[0].kph_at(0, 600), Some(40));

        let one_way = json!({"oneway": "yes", "maxspeed:conditional": "30 @ (07:00-17:00)"});
        assert_eq!(read(&[way(2, &west, &one_way)]).timed, []);
    }

    #[test]
    fn the_tolls_of_the_route_come_with_the_same_answer() {
        assert!(road_rules_query(&road()).contains("toll_booth|toll_gantry"));
        let booth = json!({"type": "node", "id": 5, "lat": 0.0, "lon": at(1_200.0, 0.0).lng(),
            "timestamp": "2026-03-14T10:00:00Z",
            "tags": {"barrier": "toll_booth", "charge": "14.50 BRL"}});
        let rules = read(&[booth]);
        let [toll] = rules.tolls.as_slice() else {
            panic!("{:?}", rules.tolls)
        };
        assert!((toll.along.get() - 1_200.0).abs() < 1.0);
        assert_eq!(toll.as_of.as_deref(), Some("2026-03"));
        assert!(toll.price.is_some());
    }

    fn zone(points: &[(f64, f64)]) -> Value {
        json!({"type": "relation", "id": 9,
        "tags": {"boundary": "low_emission_zone", "name": "Centre"},
        "members": [
            {"type": "way", "role": "outer", "geometry": geometry(&points[..3])},
            {"type": "way", "role": "outer", "geometry": geometry(&points[2..])},
        ]})
    }

    const SQUARE: [(f64, f64); 5] = [
        (1_000.0, -300.0),
        (1_600.0, -300.0),
        (1_600.0, 300.0),
        (1_000.0, 300.0),
        (1_000.0, -300.0),
    ];

    #[test]
    fn a_low_emission_zone_is_the_stretch_of_the_route_inside_its_boundary() {
        // Listed by both halves of the query, and counted once.
        let rules = read(&[zone(&SQUARE), zone(&SQUARE)]);
        let [stretch] = rules.low_emission.as_slice() else {
            panic!("{:?}", rules.low_emission)
        };
        assert_eq!(stretch.name.as_deref(), Some("Centre"));
        assert!((stretch.from.get() - 1_000.0).abs() <= ZONE_STEP_M);
        assert!((stretch.to.get() - 1_600.0).abs() <= ZONE_STEP_M);
    }

    #[test]
    fn a_route_that_starts_or_ends_inside_a_zone_is_in_it_from_or_to_its_end() {
        let around = |west: f64, east: f64| {
            let points = [
                (west, -50.0),
                (east, -50.0),
                (east, 50.0),
                (west, 50.0),
                (west, -50.0),
            ];
            read(&[zone(&points)]).low_emission
        };
        assert_eq!(around(-100.0, 300.0)[0].from, Meters::ZERO);
        let end = around(1_800.0, 2_500.0);
        assert!((end[0].to.get() - road().length().get()).abs() < 1.0);
    }

    #[test]
    fn a_route_along_the_edge_of_a_zone_is_in_it_once() {
        // Out of it for 200 m in the middle, as where the edge road bends.
        let edge = [
            (400.0, 100.0),
            (400.0, -100.0),
            (800.0, -100.0),
            (800.0, 50.0),
            (1_000.0, 50.0),
            (1_000.0, -100.0),
            (1_400.0, -100.0),
            (1_400.0, 100.0),
            (400.0, 100.0),
        ];
        let rules = read(&[zone(&edge)]);
        assert_eq!(rules.low_emission.len(), 1, "{:?}", rules.low_emission);
        assert!(rules.low_emission[0].to.get() >= 1_350.0);
    }

    #[test]
    fn zones_the_route_never_enters_take_no_place_from_the_one_it_does() {
        let mut elements: Vec<Value> = (0..100)
            .map(|n| {
                let mut far = zone(&SQUARE.map(|(east, north)| (east, north + 5_000.0)));
                far["id"] = json!(100 + n);
                far
            })
            .collect();
        elements.push(zone(&SQUARE));
        assert_eq!(read(&elements).low_emission.len(), 1);
    }

    #[test]
    fn a_route_over_the_antimeridian_asks_for_the_short_way_round() {
        let over = [(0.0, 179.9), (0.0, 179.99), (0.0, -179.9)];
        let points = over.map(|(lat, lng)| LatLng::new(lat, lng).unwrap());
        let query = road_rules_query(&Polyline::new(points.to_vec()).unwrap());
        assert!(
            query.contains("(0.00000,179.90000,0.00000,-179.90000)"),
            "{query}"
        );
    }

    #[test]
    fn a_boundary_with_a_gap_says_nothing() {
        assert_eq!(read(&[zone(&SQUARE[..4])]).low_emission, []);
    }

    #[test]
    fn what_is_not_a_whole_answer_is_refused() {
        let line = road();
        let read = |bytes: &[u8]| read_road_rules(bytes, &line);
        assert!(matches!(read(b"{"), Err(RouteError::Json(_))));
        assert!(matches!(read(b"{}"), Err(RouteError::UnknownFormat)));
        let cut = br#"{"elements":[],"remark":"runtime error: Query timed out"}"#;
        assert!(matches!(read(cut), Err(RouteError::UnknownFormat)));
    }

    #[test]
    fn the_query_asks_for_both_along_the_route() {
        let query = road_rules_query(&road());
        assert!(query.contains("maxspeed(:forward|:backward)?:conditional"));
        assert!(query.contains("boundary=low_emission_zone"));
        assert!(query.contains("is_in(0.00000,0.00000)"));
    }
}
