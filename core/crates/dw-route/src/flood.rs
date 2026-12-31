//! Places that flood in heavy rain, read from files published for the app, and which of them a
//! route goes through while it rains hard there. A file is of one source, as each has a licence of
//! its own: `{"name","site","date","lines":[[[lat,lon],..],..],"areas":[..]}`.

use std::collections::{BTreeSet, HashSet};

use dw_geo::{LatLng, Meters, Polygon, Polyline, SegmentIndex};
use serde_json::{Value, json};

use crate::RouteError;
use crate::avoid_street::END_CLEAR_M;
use crate::keep_off::{MAX_PERIMETER_M, MAX_RING_POINTS, can_go_around, excluded, positions, ring};
use crate::provider::{MAX_TILES, RoadTile};
use crate::request::MAX_EXCLUDED;
use crate::warnings::OfficialWarning;
use crate::way_match::along_way;
use crate::weather::{WeatherAhead, WeatherKind};
use crate::xml::{check_size, clean_name};

/// Driven for less than this inside, a place is only crossed, as by a bridge over a stream.
const LEAST_INSIDE_M: f64 = 30.0;
/// Two stretches this close are one to the driver.
const JOINED_M: f64 = 300.0;
/// Places are looked for in cells of this size: 2.2 km to the north, and less to the east the
/// farther from the equator.
const CELL_DEG: f64 = 0.02;
/// Places at least this far to each side of the wet part of the way are among those found. On a
/// drive with no route it is how far the driver goes before the next look, and is warned ahead.
const SIDE_M: f64 = 2_000.0;
/// At a pole a cell has no width, and no number of them would do.
const MOST_CELLS_EAST: f64 = 20.0;
const METERS_PER_DEGREE: f64 = 111_000.0;
/// Cells from the meridian of Greenwich to the one opposite, where east meets west.
const CELLS_HALF_AROUND: i32 = 9_000;
/// The way is looked at for its cells at least this often.
const CELL_STEP_M: f64 = 1_000.0;
/// A way around takes at most so many times as long as the quickest one, and this much more.
const DETOUR_TIMES: f64 = 1.5;
const DETOUR_MORE_S: f64 = 300.0;
/// And floods for less than this share of what the first one does.
const WORTH_SHARE: f64 = 0.5;
/// Two points to keep off this close are on the same piece of road.
const TWICE_M: f64 = 10.0;
/// Points of the way through a place are no farther apart than this.
const DRIVEN_STEP_M: f64 = 80.0;
/// Places read of one set of files. A tile of the densest cities has a few thousand.
const MAX_PLACES: usize = 50_000;
/// Places drawn and handed over. More than this around one way is no longer looked at.
const MAX_SHOWN: usize = 2_000;
/// Points read of one place.
const MAX_POINTS: usize = 2_000;

/// Who tells of a place that floods.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FloodSource {
    pub name: String,
    pub site: String,
    /// The day of the data, as the source writes it.
    pub date: String,
}

#[derive(Debug, Clone, PartialEq)]
pub enum FloodShape {
    /// A road that floods, by its points.
    Road(Vec<LatLng>),
    /// An area that floods, by its corners.
    Area(Vec<LatLng>),
}

/// A place that floods, near the wet part of a way.
#[derive(Debug, Clone, PartialEq)]
pub struct FloodPlace {
    pub shape: FloodShape,
    /// Its place among [`Floods::sources`].
    pub source: usize,
    /// Points of the way inside it. None for a place the way does not go through.
    pub driven: Vec<LatLng>,
}

/// A stretch of the way through places that flood.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct FloodStretch {
    pub from: Meters,
    pub to: Meters,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct Floods {
    /// In the order they are met, apart from one another.
    pub ahead: Vec<FloodStretch>,
    /// How far the way goes through them, without the dry parts between those told as one.
    pub flooded: Meters,
    /// Where the way enters each of `ahead`: a street is often many roads on the map, and one
    /// sign tells of them all.
    pub entered: Vec<LatLng>,
    pub places: Vec<FloodPlace>,
    pub sources: Vec<FloodSource>,
}

/// Where along a way it rains hard enough for a street to flood, or an official warning of
/// flooding holds.
#[must_use]
pub fn wet_stretches(weather: &[WeatherAhead], warnings: &[OfficialWarning]) -> Vec<FloodStretch> {
    let rain = weather
        .iter()
        .filter(|ahead| matches!(ahead.kind, WeatherKind::HeavyRain | WeatherKind::Storm))
        .map(|ahead| (ahead.from, ahead.to));
    let warned = warnings
        .iter()
        .filter(|warning| warning.floods)
        .map(|warning| (warning.from, warning.to));
    joined(rain.chain(warned).collect(), 0.0)
}

fn joined(mut found: Vec<(Meters, Meters)>, within_m: f64) -> Vec<FloodStretch> {
    found.sort_by(|a, b| a.0.get().total_cmp(&b.0.get()));
    let mut apart: Vec<FloodStretch> = Vec::new();
    for (from, to) in found {
        match apart.last_mut() {
            Some(last) if from.get() - last.to.get() <= within_m => {
                last.to = Meters::new(last.to.get().max(to.get()));
            }
            _ => apart.push(FloodStretch { from, to }),
        }
    }
    apart
}

type Cell = (i32, i32);

fn cell(at: LatLng) -> Cell {
    #[expect(
        clippy::cast_possible_truncation,
        reason = "a latitude or longitude over the cell size is far inside an i32"
    )]
    let index = |degrees: f64| (degrees / CELL_DEG).floor() as i32;
    (index(at.lat()), around(index(at.lng())))
}

/// A column of cells, counted on from the other side when it is past where east meets west.
fn around(east: i32) -> i32 {
    (east + CELLS_HALF_AROUND).rem_euclid(2 * CELLS_HALF_AROUND) - CELLS_HALF_AROUND
}

/// How many cells to the east and to the west cover [`SIDE_M`] at the latitude of `at`.
fn cells_east(at: LatLng) -> i32 {
    let farthest = (at.lat().abs() + 2.0 * CELL_DEG).min(90.0);
    let wide = SIDE_M / (CELL_DEG * METERS_PER_DEGREE);
    #[expect(
        clippy::cast_possible_truncation,
        reason = "a whole number from 1 to the most cells"
    )]
    let cells = (wide / farthest.to_radians().cos())
        .ceil()
        .clamp(1.0, MOST_CELLS_EAST) as i32;
    cells
}

/// The cells of the wet parts of the way, and those beside them.
fn cells_of(line: &Polyline, wet: &[FloodStretch]) -> HashSet<Cell> {
    let mut near = HashSet::new();
    for part in wet {
        let Ok(part) = line
            .slice(part.from, part.to)
            .and_then(|part| part.densified(Meters::new(CELL_STEP_M)))
        else {
            continue;
        };
        for point in part.points() {
            let (lat, lng) = cell(*point);
            let east = cells_east(*point);
            for north in -1..=1 {
                near.extend((-east..=east).map(|east| (lat + north, around(lng + east))));
            }
        }
    }
    near
}

/// The tiles of the files with what floods beside the `wet` parts of a line, in a steady order:
/// those of all the cells [`floods_along`] looks in.
#[must_use]
pub fn flood_tiles(line: &Polyline, wet: &[FloodStretch]) -> Vec<RoadTile> {
    let edges = |index: i32| [index, index + 1].map(|edge| f64::from(edge) * CELL_DEG);
    let tiles: BTreeSet<RoadTile> = cells_of(line, wet)
        .into_iter()
        .flat_map(|(lat, lng)| {
            edges(lat).into_iter().flat_map(move |lat| {
                edges(lng)
                    .into_iter()
                    .map(move |lng| RoadTile::of(lat, lng))
            })
        })
        .collect();
    tiles.into_iter().take(MAX_TILES).collect()
}

/// Whether the box around a place touches one of the cells.
fn touches(near: &HashSet<Cell>, points: &[LatLng]) -> bool {
    let Some(first) = points.first().map(|first| cell(*first)) else {
        return false;
    };
    // Counted from its first point, a place where east meets west is as small as it is.
    let from_first = |at: Cell| (at.0 - first.0, around(at.1 - first.1));
    let (low, high) = points.iter().fold(((0, 0), (0, 0)), |(low, high), point| {
        let at = from_first(cell(*point));
        (
            (low.0.min(at.0), low.1.min(at.1)),
            (high.0.max(at.0), high.1.max(at.1)),
        )
    });
    near.iter()
        .map(|at| from_first(*at))
        .any(|at| (low.0..=high.0).contains(&at.0) && (low.1..=high.1).contains(&at.1))
}

fn points_of(shape: &Value) -> Option<Vec<LatLng>> {
    let point = |pair: &Value| LatLng::new(pair.get(0)?.as_f64()?, pair.get(1)?.as_f64()?).ok();
    let points = shape.as_array()?;
    (points.len() <= MAX_POINTS)
        .then(|| points.iter().map(point).collect())
        .flatten()
}

fn source_of(file: &Value) -> Result<FloodSource, RouteError> {
    let text = |key: &str| file.get(key).and_then(Value::as_str).and_then(clean_name);
    let site = text("site").filter(|site| site.starts_with("https://"));
    match (text("name"), site, text("date")) {
        (Some(name), Some(site), Some(date)) => Ok(FloodSource { name, site, date }),
        _ => Err(RouteError::UnknownFormat),
    }
}

/// The places of `files` that flood near the `wet` parts of `line`, and where it goes through
/// them there. Nothing is wet, nothing is told: a street that floods is like any other then.
///
/// # Errors
/// [`RouteError::Json`] and [`RouteError::UnknownFormat`] for a file that is not one of places
/// that flood, and the size errors of any file.
pub fn floods_along(
    files: &[&[u8]],
    line: &Polyline,
    wet: &[FloodStretch],
) -> Result<Floods, RouteError> {
    let near = cells_of(line, wet);
    let index = SegmentIndex::build(line);
    let mut floods = Floods::default();
    let mut met: Vec<(Meters, Meters)> = Vec::new();
    let mut left = MAX_PLACES;
    let mut beside = 0;
    // A road that crosses into another tile is in the files of both.
    let mut seen = HashSet::new();
    for bytes in files {
        check_size(bytes)?;
        let file: Value =
            serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))?;
        let told = source_of(&file)?;
        let source = floods
            .sources
            .iter()
            .position(|known| *known == told)
            .unwrap_or_else(|| {
                floods.sources.push(told);
                floods.sources.len() - 1
            });
        let list = |key: &str| file.get(key).and_then(Value::as_array);
        let (roads, areas) = (list("lines"), list("areas"));
        if roads.is_none() && areas.is_none() {
            return Err(RouteError::UnknownFormat);
        }
        let roads = roads.into_iter().flatten().map(|road| (road, true));
        let areas = areas.into_iter().flatten().map(|area| (area, false));
        for (shape, is_road) in roads.chain(areas) {
            if left == 0 {
                break;
            }
            left -= 1;
            let Some(points) = points_of(shape).filter(|points| touches(&near, points)) else {
                continue;
            };
            let twice = points
                .iter()
                .map(|point| (point.lat().to_bits(), point.lng().to_bits()));
            // A road around a square is not the square.
            if !seen.insert((is_road, twice.collect::<Vec<_>>())) {
                continue;
            }
            let Some((shape, inside)) = laid(line, &index, points, is_road) else {
                continue;
            };
            let inside: Vec<_> = inside
                .into_iter()
                .flat_map(|(from, to)| wet.iter().map(move |wet| within(wet, from, to)))
                .flatten()
                .collect();
            // Those only shown give way, never one the way goes through.
            if inside.is_empty() {
                if beside >= MAX_SHOWN {
                    continue;
                }
                beside += 1;
            }
            floods.places.push(FloodPlace {
                shape,
                source,
                driven: driven(line, &inside),
            });
            met.extend(inside);
        }
    }
    let apart = joined(met.clone(), 0.0);
    floods.flooded = Meters::new(
        apart
            .iter()
            .map(|part| part.to.get() - part.from.get())
            .sum(),
    );
    floods.ahead = joined(met, JOINED_M);
    let ahead = floods.ahead.iter();
    floods.entered = ahead.map(|part| line.point_at(part.from)).collect();
    Ok(floods)
}

/// The part of a stretch that is wet.
fn within(wet: &FloodStretch, from: Meters, to: Meters) -> Option<(Meters, Meters)> {
    let from = if wet.from > from { wet.from } else { from };
    let to = if wet.to < to { wet.to } else { to };
    (from < to).then_some((from, to))
}

/// A place, and the stretches of the line through it. None for points that make none.
fn laid(
    line: &Polyline,
    index: &SegmentIndex,
    points: Vec<LatLng>,
    is_road: bool,
) -> Option<(FloodShape, Vec<(Meters, Meters)>)> {
    if is_road {
        let along = along_way(line, index, &points, LEAST_INSIDE_M);
        let inside = along
            .iter()
            .map(|part| (Meters::new(part.from), Meters::new(part.to)))
            .collect();
        return (points.len() > 1).then_some((FloodShape::Road(points), inside));
    }
    let area = Polygon::zone(points).ok()?;
    let inside = area
        .stretches(line)
        .into_iter()
        .filter(|(from, to)| to.get() - from.get() >= LEAST_INSIDE_M)
        .collect();
    Some((FloodShape::Area(area.corners().to_vec()), inside))
}

fn driven(line: &Polyline, inside: &[(Meters, Meters)]) -> Vec<LatLng> {
    inside
        .iter()
        .flat_map(|&(from, to)| {
            let middle = Meters::new(f64::midpoint(from.get(), to.get()));
            // The ends are left out: a road that only touches the place there is not in it.
            let edge = (to.get() - from.get()).min(2.0 * DRIVEN_STEP_M) / 4.0;
            let (from, to) = (Meters::new(from.get() + edge), Meters::new(to.get() - edge));
            line.slice(from, to)
                .and_then(|part| part.densified(Meters::new(DRIVEN_STEP_M)))
                .map_or_else(
                    |_| vec![line.point_at(middle)],
                    |part| part.points().to_vec(),
                )
        })
        .take(MAX_EXCLUDED)
        .collect()
}

/// The body of a route request that keeps off the `places` a way went through, as far as the
/// service takes them: an area whole, and where it does not fit, the roads the way took in it.
/// A place that holds an end or a stop of the route is left as it is: the driver goes there.
///
/// None when there is nothing to keep off.
#[must_use]
pub fn off_floods(body: &str, places: &[FloodPlace]) -> Option<String> {
    let mut request: Value = serde_json::from_str(body).ok()?;
    let way = positions(request.get("locations")?);
    let list = |key: &str| {
        let list = request.get(key).and_then(Value::as_array);
        list.cloned().unwrap_or_default()
    };
    let (mut points, mut rings) = (list("exclude_locations"), list("exclude_polygons"));
    let before = (points.len(), rings.len());
    let (mut perimeter, mut corners) = rings.iter().fold((0.0, 0), |(length, count), ring| {
        let corners = corners_of(ring);
        let sides = corners.iter().zip(corners.iter().skip(1));
        let sides: f64 = sides.map(|(a, b)| a.distance_to(*b).get()).sum();
        (length + sides, count + corners.len())
    });
    let mut roads: Vec<Vec<LatLng>> = Vec::new();
    for place in places.iter().filter(|place| !place.driven.is_empty()) {
        let area = match &place.shape {
            FloodShape::Area(corners) => Polygon::zone(corners.clone()).ok(),
            FloodShape::Road(_) => None,
        };
        if let Some(area) = &area {
            if way.iter().any(|&end| area.contains(end)) {
                continue;
            }
            let all = perimeter + area.perimeter().get();
            let count = corners + area.corners().len() + 1;
            if can_go_around(area) && all <= MAX_PERIMETER_M && count <= MAX_RING_POINTS {
                (perimeter, corners) = (all, count);
                rings.push(ring(area));
                continue;
            }
        }
        let clear = place.driven.iter().copied().filter(|point| {
            way.iter()
                .all(|end| end.distance_to(*point).get() > END_CLEAR_M)
        });
        roads.push(clear.collect());
    }
    let room = MAX_EXCLUDED.saturating_sub(points.len());
    let shared = shared_out(&roads, room);
    points.extend(shared.into_iter().map(|point| excluded((point, None))));
    if (points.len(), rings.len()) == before {
        return None;
    }
    let asked = request.as_object_mut()?;
    for (key, list) in [("exclude_locations", points), ("exclude_polygons", rings)] {
        if !list.is_empty() {
            asked.insert(key.to_owned(), json!(list));
        }
    }
    Some(request.to_string())
}

/// At most `room` points, one of each place in turn: a long place leaves some to the short ones.
fn shared_out(places: &[Vec<LatLng>], room: usize) -> Vec<LatLng> {
    let longest = places.iter().map(Vec::len).max().unwrap_or(0);
    let mut taken: Vec<LatLng> = Vec::new();
    for turn in 0..longest {
        for point in places.iter().filter_map(|place| place.get(turn)) {
            if taken.len() >= room {
                return taken;
            }
            // Two sources tell of the same street.
            if taken
                .iter()
                .all(|at| at.distance_to(*point).get() > TWICE_M)
            {
                taken.push(*point);
            }
        }
    }
    taken
}

/// Which of some ways between the same places to offer first, each given by how long it takes, in
/// seconds, and by how far it goes through places that flood. The first one, unless it floods and
/// another floods for less than half as far and is no unreasonable detour: then the driest of
/// those. A detour is measured against the quickest, so asking again in another order allows no more.
#[must_use]
pub fn driest(ways: &[(f64, Meters)]) -> usize {
    let Some((_, first)) = ways.first() else {
        return 0;
    };
    let quickest = ways.iter().map(|way| way.0).fold(f64::INFINITY, f64::min);
    let longest = quickest * DETOUR_TIMES + DETOUR_MORE_S;
    let wettest = first.get() * WORTH_SHARE;
    let better = ways.iter().enumerate().skip(1);
    better
        .filter(|(_, way)| way.0 <= longest && way.1.get() < wettest)
        .min_by(|a, b| a.1.1.get().total_cmp(&b.1.1.get()))
        .map_or(0, |(index, _)| index)
}

/// The corners of a ring of a request, which writes the longitude first.
fn corners_of(ring: &Value) -> Vec<LatLng> {
    let corner = |pair: &Value| LatLng::new(pair.get(1)?.as_f64()?, pair.get(0)?.as_f64()?).ok();
    let corners = ring.as_array().into_iter().flatten();
    corners.filter_map(corner).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::warnings::{WarningLevel, WarningSource};

    const DEGREE_M: f64 = 111_195.0;

    fn at(east_m: f64, north_m: f64) -> LatLng {
        LatLng::new(north_m / DEGREE_M, east_m / DEGREE_M).unwrap()
    }

    /// Ten kilometers east along the equator.
    fn line() -> Polyline {
        Polyline::new(vec![at(0.0, 0.0), at(10_000.0, 0.0)]).unwrap()
    }

    fn stretch(from: f64, to: f64) -> FloodStretch {
        FloodStretch {
            from: Meters::new(from),
            to: Meters::new(to),
        }
    }

    fn shape(corners: &[(f64, f64)]) -> Value {
        corners
            .iter()
            .map(|&(east, north)| {
                let at = at(east, north);
                json!([at.lat(), at.lng()])
            })
            .collect()
    }

    fn square(west: f64, east: f64) -> Value {
        shape(&[(west, -50.0), (east, -50.0), (east, 50.0), (west, 50.0)])
    }

    fn file(lines: &[Value], areas: &[Value]) -> Vec<u8> {
        json!({"name": "City", "site": "https://city.example", "licence": "L", "date": "2026-11-27",
            "lines": lines, "areas": areas})
        .to_string()
        .into_bytes()
    }

    fn found(file: &[u8], wet: &[FloodStretch]) -> Floods {
        floods_along(&[file], &line(), wet).unwrap()
    }

    fn rounded(floods: &Floods) -> Vec<(f64, f64)> {
        let ten = |at: Meters| (at.get() / 10.0).round() * 10.0;
        let ahead = floods.ahead.iter();
        ahead.map(|part| (ten(part.from), ten(part.to))).collect()
    }

    #[test]
    fn a_place_that_floods_is_told_only_where_it_is_wet() {
        let file = file(&[], &[square(1_000.0, 1_200.0), square(8_000.0, 8_200.0)]);
        assert_eq!(
            found(&file, &[]),
            Floods {
                sources: found(&file, &[]).sources,
                ..Floods::default()
            }
        );
        let wet = found(&file, &[stretch(0.0, 3_000.0)]);
        assert_eq!(rounded(&wet), [(1_000.0, 1_200.0)]);
        // The other one is kilometers from the rain, so it is not drawn either.
        assert_eq!(wet.places.len(), 1);
        assert_eq!(wet.sources[0].name, "City");
        assert_eq!(wet.sources[0].date, "2026-11-27");
    }

    #[test]
    fn a_place_beside_the_way_is_drawn_and_not_told() {
        let beside = shape(&[(500.0, 200.0), (700.0, 200.0), (700.0, 400.0)]);
        let floods = found(&file(&[], &[beside]), &[stretch(0.0, 3_000.0)]);
        assert_eq!(floods.ahead, []);
        assert_eq!(floods.places.len(), 1);
        assert_eq!(floods.places[0].driven, []);
    }

    #[test]
    fn a_place_two_kilometers_beside_the_way_is_found_at_any_latitude() {
        for lat in [0.0, 45.0, 70.0, -70.0] {
            // From the edge of a cell, where the cells reach the least.
            let from = LatLng::new(lat, 0.0199).unwrap();
            let go = |at: LatLng, degrees, meters| {
                at.destination(dw_geo::Bearing::new(degrees), Meters::new(meters))
            };
            let line = Polyline::new(vec![from, go(from, 180.0, 100.0)]).unwrap();
            for side in [90.0, 270.0] {
                let near = go(from, side, 1_950.0);
                let road = [near, go(near, 0.0, 50.0)].map(|at| json!([at.lat(), at.lng()]));
                let file = file(&[json!(road)], &[]);
                let floods = floods_along(&[&file], &line, &[stretch(0.0, 100.0)]).unwrap();
                assert_eq!(floods.places.len(), 1, "{lat} {side}");
            }
        }
    }

    #[test]
    fn a_place_is_found_across_the_line_where_east_meets_west() {
        let on = |lng| LatLng::new(0.0, lng).unwrap();
        let line = Polyline::new(vec![on(179.99), on(179.999)]).unwrap();
        let file = file(&[json!([[0.0, -179.999], [0.0, -179.995]])], &[]);
        let wet = [stretch(0.0, 900.0)];
        let floods = floods_along(&[&file], &line, &wet).unwrap();
        assert_eq!(floods.places.len(), 1);
        let columns: Vec<_> = flood_tiles(&line, &wet).iter().map(|tile| tile.x).collect();
        assert_eq!(columns, [0, 0, 127, 127]);
        // Far from there, what ends on that line is not around the globe.
        let far = Polyline::new(vec![on(177.2), on(177.21)]).unwrap();
        for lngs in [[179.99, 180.0], [179.99, -179.99]] {
            let file = self::file(&[json!(lngs.map(|lng| [0.0, lng]))], &[]);
            let floods = floods_along(&[&file], &far, &wet).unwrap();
            assert_eq!(floods.places, [], "{lngs:?}");
        }
    }

    #[test]
    fn a_file_the_way_only_passes_beside_is_asked_for_where_it_is_wet() {
        // From 30 km south of the equator, where two rows of tiles meet, to 1 km south of it.
        let line = Polyline::new(vec![at(100_000.0, -30_000.0), at(100_000.0, -1_000.0)]).unwrap();
        let rows = |wet| {
            let tiles = flood_tiles(&line, &[wet]);
            tiles.iter().map(|tile| tile.y).collect::<Vec<_>>()
        };
        assert_eq!(rows(stretch(0.0, 20_000.0)), [64]);
        assert_eq!(rows(stretch(0.0, 29_000.0)), [63, 64]);
    }

    #[test]
    fn a_stream_under_a_bridge_is_no_flood_on_the_way() {
        let floods = found(
            &file(&[], &[square(1_000.0, 1_020.0)]),
            &[stretch(0.0, 3_000.0)],
        );
        assert_eq!(floods.ahead, []);
    }

    #[test]
    fn a_road_that_floods_is_told_when_driven_along_and_not_when_crossed() {
        let along = shape(&[(2_000.0, 0.0), (2_400.0, 0.0)]);
        let across = shape(&[(5_000.0, -300.0), (5_000.0, 300.0)]);
        let floods = found(&file(&[along, across], &[]), &[stretch(0.0, 10_000.0)]);
        assert_eq!(rounded(&floods), [(2_000.0, 2_400.0)]);
    }

    #[test]
    fn places_close_together_are_one_stretch() {
        let areas = [
            square(1_000.0, 1_200.0),
            square(1_400.0, 1_500.0),
            square(2_500.0, 2_600.0),
        ];
        let floods = found(&file(&[], &areas), &[stretch(0.0, 5_000.0)]);
        assert_eq!(rounded(&floods), [(1_000.0, 1_500.0), (2_500.0, 2_600.0)]);
    }

    #[test]
    fn a_road_in_the_files_of_two_tiles_is_one_place() {
        let bytes = file(&[shape(&[(2_000.0, 0.0), (2_400.0, 0.0)])], &[]);
        let floods = floods_along(&[&bytes, &bytes], &line(), &[stretch(0.0, 9_000.0)]).unwrap();
        assert_eq!((floods.places.len(), floods.sources.len()), (1, 1));
    }

    #[test]
    fn what_is_no_file_of_floods_is_refused() {
        let wet = [stretch(0.0, 1_000.0)];
        for bytes in [
            &b"<html>"[..],
            br#"{"elements":[]}"#,
            br#"{"name":"A","site":"javascript:x","date":"2026","areas":[]}"#,
        ] {
            assert!(floods_along(&[bytes], &line(), &wet).is_err());
        }
        // One shape that is none is left out, and the others are still told.
        let bytes = file(&[], &[json!([[1.0]]), square(100.0, 300.0)]);
        assert_eq!(found(&bytes, &wet).places.len(), 1);
    }

    #[test]
    fn only_heavy_rain_and_warnings_of_floods_make_it_wet() {
        let rain = |kind, from, to| WeatherAhead {
            kind,
            from: Meters::new(from),
            certain: Meters::new(from),
            to: Meters::new(to),
            at_unix: 0,
        };
        let warning = |floods, from, to| OfficialWarning {
            source: WarningSource::Inmet,
            level: WarningLevel::Severe,
            title: String::new(),
            floods,
            from: Meters::new(from),
            to: Meters::new(to),
            until_unix: 0,
        };
        let wet = wet_stretches(
            &[
                rain(WeatherKind::Rain, 0.0, 9_000.0),
                rain(WeatherKind::HeavyRain, 100.0, 200.0),
                rain(WeatherKind::Storm, 150.0, 300.0),
                rain(WeatherKind::Fog, 0.0, 9_000.0),
            ],
            &[warning(false, 0.0, 9_000.0), warning(true, 500.0, 600.0)],
        );
        assert_eq!(wet, [stretch(100.0, 300.0), stretch(500.0, 600.0)]);
    }

    #[test]
    fn only_the_wet_part_of_a_long_place_is_told_and_measured() {
        let road = shape(&[(1_000.0, 0.0), (7_000.0, 0.0)]);
        let puddle = shape(&[(7_200.0, 0.0), (7_260.0, 0.0)]);
        let file = file(&[road, puddle], &[]);
        let found = floods_along(&[&file], &line(), &[stretch(6_000.0, 9_000.0)]).unwrap();
        assert_eq!(found.ahead.len(), 1);
        assert!((found.ahead[0].from.get() - 6_000.0).abs() < 1.0);
        assert_eq!(found.entered.len(), 1);
        assert!(found.entered[0].distance_to(at(6_000.0, 0.0)).get() < 1.0);
        assert!((found.ahead[0].to.get() - 7_260.0).abs() < 30.0);
        // Without the 200 m between the two.
        assert!((found.flooded.get() - 1_060.0).abs() < 60.0);
        let west = found.places[0].driven.iter().map(|at| at.lng());
        assert!(west.fold(f64::MAX, f64::min) * DEGREE_M > 5_990.0);
    }

    #[test]
    fn a_place_on_the_way_is_found_after_more_beside_it_than_are_shown() {
        let beside = |n: usize| {
            let north = 500.0 + f64::from(u32::try_from(n).unwrap());
            shape(&[(5_000.0, north), (5_100.0, north)])
        };
        let mut roads: Vec<_> = (0..MAX_SHOWN + 10).map(beside).collect();
        roads.push(shape(&[(2_000.0, 0.0), (2_300.0, 0.0)]));
        let found = floods_along(&[&file(&roads, &[])], &line(), &[stretch(0.0, 10_000.0)]);
        let found = found.unwrap();
        assert_eq!(found.ahead.len(), 1);
        assert_eq!(found.places.len(), MAX_SHOWN + 1);
    }

    #[test]
    fn an_area_with_the_corners_of_a_road_is_read_too() {
        let around = square(2_000.0, 3_000.0);
        let file = file(std::slice::from_ref(&around), std::slice::from_ref(&around));
        let found = floods_along(&[&file], &line(), &[stretch(0.0, 10_000.0)]).unwrap();
        assert_eq!(found.places.len(), 2);
        assert!((found.flooded.get() - 1_000.0).abs() < 1.0);
    }

    #[test]
    fn a_long_place_leaves_points_to_keep_off_for_a_short_one() {
        let place = |driven: Vec<LatLng>| FloodPlace {
            shape: FloodShape::Road(driven.clone()),
            source: 0,
            driven,
        };
        let points = |from: f64, count: u32| -> Vec<LatLng> {
            (0..count)
                .map(|n| at(from + f64::from(n) * 80.0, 0.0))
                .collect()
        };
        let (long, short) = (place(points(1_000.0, 50)), place(points(8_000.0, 2)));
        let body = body(&[(0.0, 0.0), (10_000.0, 0.0)]);
        // The same street from another source takes no room.
        let asked = off_floods(&body, &[long.clone(), long, short]).unwrap();
        let asked: Value = serde_json::from_str(&asked).unwrap();
        let points = positions(&asked["exclude_locations"]);
        assert_eq!(points.len(), MAX_EXCLUDED);
        let far = points.iter().filter(|at| at.lng() * DEGREE_M > 7_900.0);
        assert_eq!(far.count(), 2);
    }

    #[test]
    fn a_drier_way_goes_first_when_the_detour_is_reasonable() {
        for (ways, first) in [
            (vec![], 0),
            // A dry first way stays, whatever the others are like.
            (vec![(600.0, 0.0), (500.0, 0.0)], 0),
            (vec![(600.0, 400.0), (1_200.0, 0.0)], 1),
            // Half as long again and five minutes more is too far around.
            (vec![(600.0, 400.0), (1_201.0, 0.0)], 0),
            // One put first for being drier does not make a longer detour reasonable.
            (vec![(1_100.0, 180.0), (600.0, 400.0), (1_700.0, 0.0)], 0),
            // Hardly better is not better, and of two the driest goes first.
            (vec![(600.0, 400.0), (600.0, 300.0)], 0),
            (
                vec![(600.0, 400.0), (600.0, 100.0), (700.0, 0.0), (650.0, 0.0)],
                2,
            ),
        ] {
            let ways: Vec<_> = ways
                .into_iter()
                .map(|(seconds, wet)| (seconds, Meters::new(wet)))
                .collect();
            assert_eq!(driest(&ways), first, "{ways:?}");
        }
    }

    fn body(ends: &[(f64, f64)]) -> String {
        let places = ends.iter().map(|&(east, north)| {
            let at = at(east, north);
            json!({"lat": at.lat(), "lon": at.lng()})
        });
        json!({"locations": places.collect::<Value>()}).to_string()
    }

    fn asked(body: &str, floods: &Floods) -> (usize, usize) {
        let asked = off_floods(body, &floods.places).unwrap();
        let asked: Value = serde_json::from_str(&asked).unwrap();
        let count = |key: &str| asked.get(key).and_then(Value::as_array).map_or(0, Vec::len);
        (count("exclude_polygons"), count("exclude_locations"))
    }

    #[test]
    fn a_small_area_is_kept_off_whole_and_a_large_one_by_the_roads_taken_in_it() {
        let wet = [stretch(0.0, 10_000.0)];
        let ends = body(&[(0.0, 0.0), (10_000.0, 0.0)]);
        let small = found(&file(&[], &[square(1_000.0, 1_200.0)]), &wet);
        assert_eq!(asked(&ends, &small), (1, 0));
        let large = found(&file(&[], &[square(1_000.0, 7_000.0)]), &wet);
        let (rings, points) = asked(&ends, &large);
        assert_eq!(rings, 0);
        assert!((10..=MAX_EXCLUDED).contains(&points), "{points}");
    }

    #[test]
    fn a_place_the_driver_goes_to_is_not_kept_off() {
        let floods = found(
            &file(&[], &[square(9_000.0, 11_000.0)]),
            &[stretch(0.0, 10_000.0)],
        );
        assert_ne!(floods.ahead, []);
        let ends = body(&[(0.0, 0.0), (10_000.0, 0.0)]);
        assert_eq!(off_floods(&ends, &floods.places), None);
    }

    #[test]
    fn what_a_request_leaves_out_already_stays_and_counts() {
        let wet = [stretch(0.0, 10_000.0)];
        let mut first: Value = serde_json::from_str(&body(&[(0.0, 0.0), (10_000.0, 0.0)])).unwrap();
        let known = found(&file(&[], &[square(2_000.0, 6_800.0)]), &wet);
        let FloodShape::Area(corners) = &known.places[0].shape else {
            panic!("an area")
        };
        let known = Polygon::zone(corners.clone()).unwrap();
        first["exclude_polygons"] = json!([ring(&known)]);
        let floods = found(&file(&[], &[square(1_000.0, 1_200.0)]), &wet);
        // The first one leaves no room for the sides of another.
        let (rings, points) = asked(&first.to_string(), &floods);
        assert_eq!(rings, 1);
        assert!(points > 0);
    }
}
