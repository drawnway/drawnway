//! The speed limits along a route, as stretches of its line: the limit the map has for each
//! road, or an estimate from the default of the country where it has none. With them, the
//! stretches where the surface is rough, and the junctions where a wrong road is easily taken.
//!
//! The service matches points taken along the line to its roads, in one request:
//! <https://valhalla.github.io/valhalla/api/map-matching/api-reference/>

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;

use crate::check::{
    ACCURACY_M, DrivenRoads, MAX_CHECK_M, MAX_EDGES, OFF_M, SPACING_M, driven_roads,
    request_shapes, samples,
};
use crate::decisions::{
    Decision, Junctions, MAX_DECISIONS, decisions, is_decision, kept_choice, kept_decision,
    tells_junctions,
};
use crate::returns::{
    KEPT_RETURN, Return, keep_return, kept_return, no_way_on, returns, returns_filled,
};
use crate::road_surface::{
    MAX_ROUGH, RoughStretch, SurfaceKind, kept_letter, kept_rough, rough_filled, rough_stretches,
    surface_of,
};
use crate::signs::{RoadSigns, road_signs};
use crate::xml::check_size;
use crate::{RoadContext, RouteError, SpeedLimitSource, default_limit};

/// Fewer points than two in a row off any road are a slip of the matching, not a gap.
const MIN_GAP_M: f64 = 1.5 * SPACING_M;
/// The densest a road can be and still be rural, on the service's scale of 0 to 15. The
/// service splits its own default speeds here: `kMaxRuralDensity` in its
/// `speed_assigner.h`.
const MAX_RURAL_DENSITY: u64 = 8;
/// A shorter stretch is noise: a point snapped to a side road at a junction.
const MIN_STRETCH_M: f64 = 40.0;
/// Stretches of one limit closer than this are one, so the sign does not blink.
const MERGE_GAP_M: f64 = 50.0;
/// More than a route of the longest length asked about can change its limit.
const MAX_STRETCHES: usize = 5_000;
/// A number outside this is not a limit of a road.
const MAX_LIMIT_KPH: f64 = 300.0;
/// A shorter tunnel is an underpass, driven through before the eyes change.
const MIN_TUNNEL_M: f64 = 300.0;
/// Tunnels closer than this are one: the light between them is too short to matter.
const TUNNELS_APART_M: f64 = 100.0;
/// Begins each kept line of the tunnels. Alone, it says that they were asked about.
const KEPT_TUNNEL: &str = "v";
/// The first field of the kept form. It changes when the form does.
const KEPT_FORM: &str = "dwlimits5";
/// The same with the surfaces not told by the service, so that these are asked about again.
const NO_SURFACES_FORM: &str = "dwlimits6";
/// The forms from before street names and signs were kept. They are still read, without them.
const NO_SIGNS_FORM: &str = "dwlimits3";
const NO_SIGNS_NO_SURFACES_FORM: &str = "dwlimits4";
/// The form from before junctions were kept. It is still read, without them.
const NO_JUNCTIONS_FORM: &str = "dwlimits2";
/// The form from before surfaces were kept. It is still read, as limits alone.
const LIMITS_ONLY_FORM: &str = "dwlimits1";
/// How far the length of the line may be from the one the limits were kept for.
/// How far along a line a version before this one asked. What it kept of a longer one says
/// nothing of the rest.
const ONCE_ASKED_M: f64 = 190_000.0;
/// Written after the length of such a line when all of it was asked about.
const ALL_ASKED: &str = ",all";
const SAME_LENGTH_M: f64 = 1.0;

/// One stretch of the line with one limit.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LimitStretch {
    pub from: Meters,
    pub to: Meters,
    pub kph: u16,
    pub source: SpeedLimitSource,
}

/// The limits along one line, in route order and not overlapping.
#[derive(Debug, Clone, PartialEq)]
pub struct RoadLimits {
    stretches: Vec<LimitStretch>,
    /// In route order and not overlapping.
    rough: Vec<RoughStretch>,
    /// False for what was kept before surfaces were asked about.
    surfaces_known: bool,
    /// Where the answer told no surface, in route order. Not kept: it only says what of an
    /// earlier answer still holds.
    surface_gaps: Vec<(Meters, Meters)>,
    /// Where the line was not found on a road, down to a single point, in route order. Not kept,
    /// for the same reason.
    limit_gaps: Vec<(Meters, Meters)>,
    /// The junctions read that have no way on ahead. Not kept, for the same reason.
    no_way_on: Vec<Meters>,
    /// In route order.
    decisions: Vec<Decision>,
    /// Where the line was not found on a road, so its junctions are not known, in route order.
    gaps: Vec<(Meters, Meters)>,
    /// False for what was kept before junctions were asked about.
    junctions_known: bool,
    /// None for what was kept before they were asked about, and where junctions are not told.
    signs: Option<RoadSigns>,
    /// None for what was kept before the route was checked with the same question.
    roads: Option<DrivenRoads>,
    /// The long tunnels, in route order. None for what was kept before they were asked about.
    tunnels: Option<Vec<(Meters, Meters)>>,
    /// Where the line turns back along its road. None for what was kept before they were asked about.
    returns: Option<Vec<Return>>,
    /// The length of the line they are of.
    length: Meters,
}

/// The bodies of the requests, in route order, that ask for the limits along the line, and for what
/// [`route_check_requests`](crate::route_check_requests) asks.
#[must_use]
pub fn road_limits_requests(line: &Polyline) -> Vec<String> {
    let mut bodies = request_shapes(line);
    for body in &mut bodies {
        ask_of_limits(body);
    }
    bodies
}

/// The body of the request that asks for the limit of the road a vehicle with no route is on,
/// from its last positions, the latest last. [`read_road_here`] reads the answer.
#[must_use]
pub fn road_here_request(trail: &[LatLng]) -> String {
    let points: Vec<String> = trail
        .iter()
        .map(|at| format!(r#"{{"lat":{:.6},"lon":{:.6}}}"#, at.lat(), at.lng()))
        .collect();
    let mut body = format!(r#"{{"shape":[{}]"#, points.join(","));
    ask_of_limits(&mut body);
    body
}

/// The limit of the road the last position lies on, and where it comes from. None when no road
/// was found there, when its limit is not known, and for an answer that cannot be read.
#[must_use]
pub fn read_road_here(answer: &[u8]) -> Option<(u16, SpeedLimitSource)> {
    check_size(answer).ok()?;
    let answer: Value = serde_json::from_slice(answer).ok()?;
    let list = |key: &str| answer.get(key).and_then(Value::as_array);
    let point = list("matched_points")?.last()?;
    let edge = list("edges")?.get(edge_of(point)?)?;
    limit_of(edge, list("admins").map_or(&[][..], Vec::as_slice))
}

fn ask_of_limits(body: &mut String) {
    // Writing to a `String` cannot fail. Kilometers make the service answer limits in km/h.
    let _ = write!(
        body,
        concat!(
            r#","costing":"auto","costing_options":{{"auto":{{"ignore_oneways":true}}}},"#,
            r#""shape_match":"map_snap","units":"kilometers","#,
            r#""trace_options":{{"search_radius":{radius},"gps_accuracy":{accuracy}}},"#,
            r#""filters":{{"action":"include","attributes":["edge.speed_limit","edge.road_class","#,
            r#""edge.density","edge.use","edge.surface","node.admin_index","admin.country_code","matched.type","#,
            r#""matched.edge_index","matched.distance_from_trace_point","matched.distance_along_edge","#,
            r#""edge.names","edge.sign.exit_number","edge.sign.exit_branch","#,
            r#""edge.sign.exit_toward","edge.sign.exit_name","#,
            r#""edge.length","edge.source_percent_along","edge.target_percent_along","edge.begin_heading","edge.end_heading","edge.roundabout","#,
            r#""node.intersecting_edge.begin_heading","node.intersecting_edge.driveability","#,
            r#""node.intersecting_edge.use","node.intersecting_edge.road_class","#,
            r#""edge.traversability","edge.forward","edge.tunnel"]}}}}"#,
        ),
        radius = OFF_M,
        accuracy = ACCURACY_M,
    );
}

type Limit = (u16, SpeedLimitSource);

#[expect(
    clippy::cast_possible_truncation,
    clippy::cast_sign_loss,
    reason = "the range is checked first"
)]
fn whole_kph(kph: f64) -> Option<u16> {
    (1.0..=MAX_LIMIT_KPH)
        .contains(&kph)
        .then(|| kph.round() as u16)
}

/// The country of the node a road ends at, from the list of countries of the answer.
fn country_of<'a>(edge: &Value, admins: &'a [Value]) -> Option<&'a str> {
    let index = edge.get("end_node")?.get("admin_index")?.as_u64()?;
    admins
        .get(usize::try_from(index).ok()?)?
        .get("country_code")?
        .as_str()
}

/// The default for the country and the kind of road. Only a plain road gets one: a ramp, a
/// service road, a living street or a ferry has rules the table does not hold.
fn estimate(edge: &Value, admins: &[Value]) -> Option<u16> {
    if edge.get("use").and_then(Value::as_str) != Some("road") {
        return None;
    }
    let context = if edge.get("road_class").and_then(Value::as_str) == Some("motorway") {
        RoadContext::Motorway
    } else if edge.get("density").and_then(Value::as_u64)? > MAX_RURAL_DENSITY {
        RoadContext::Urban
    } else {
        RoadContext::Rural
    };
    whole_kph(
        default_limit(country_of(edge, admins)?, context)?
            .limit
            .get(),
    )
}

/// The limit of one road. A road the map says has no limit, told as the word `unlimited`,
/// gives none: a default would claim one where there is none.
fn limit_of(edge: &Value, admins: &[Value]) -> Option<Limit> {
    match edge.get("speed_limit") {
        None => estimate(edge, admins).map(|kph| (kph, SpeedLimitSource::Default)),
        Some(signed) => signed
            .as_f64()
            .and_then(whole_kph)
            .map(|kph| (kph, SpeedLimitSource::Signed)),
    }
}

/// What is wanted of one road of the answer.
#[derive(Debug, Clone, Copy)]
struct Edge {
    limit: Option<Limit>,
    surface: Option<SurfaceKind>,
    /// A surface was told, rough or not.
    surface_told: bool,
    tunnel: bool,
}

/// The place, in the list of roads, of the one a point lies on.
fn edge_of(point: &Value) -> Option<usize> {
    let far = point
        .get("distance_from_trace_point")
        .and_then(Value::as_f64)
        .is_some_and(|away| away > OFF_M);
    if far || point.get("type").and_then(Value::as_str) == Some("unmatched") {
        return None;
    }
    let index = point.get("edge_index").and_then(Value::as_u64)?;
    usize::try_from(index).ok()
}

/// The road one point of the line lies on.
fn edge_at(point: &Value, edges: &[Edge]) -> Option<Edge> {
    edges.get(edge_of(point)?).copied()
}

/// A run of the line where one thing holds.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Span<T> {
    pub(crate) from: Meters,
    pub(crate) to: Meters,
    pub(crate) of: T,
}

/// Joins a span to the one before it when they say the same and are within `gap`.
fn push_joined<T: Copy + PartialEq>(spans: &mut Vec<Span<T>>, next: Span<T>, gap: f64) {
    match spans.last_mut() {
        Some(last) if last.of == next.of && next.from.get() - last.to.get() <= gap => {
            last.to = next.to;
        }
        _ => spans.push(next),
    }
}

/// The spans of what was found at the points `along` the line. Those closer than `rejoin`
/// meters are one, those under `shortest` meters are then dropped, and what is left is joined
/// again.
pub(crate) fn spans_of<T: Copy + PartialEq>(
    points: impl Iterator<Item = (f64, Option<T>)>,
    end: f64,
    shortest: f64,
    rejoin: f64,
) -> Vec<Span<T>> {
    let mut runs: Vec<Span<T>> = Vec::new();
    for (along, found) in points {
        let Some(of) = found else {
            continue;
        };
        // Each point stands for the line half a step to either side of it.
        let from = Meters::new((along - SPACING_M / 2.0).max(0.0));
        let to = Meters::new((along + SPACING_M / 2.0).min(end));
        match runs.last_mut() {
            Some(run) if run.of == of && from.get() - run.to.get() < SPACING_M / 2.0 => {
                run.to = to;
            }
            _ => runs.push(Span { from, to, of }),
        }
    }
    // Joined before the short ones go: a road matched at every other point is many short runs
    // of one thing, and is one long stretch.
    let mut joined = Vec::new();
    for run in runs {
        push_joined(&mut joined, run, rejoin);
    }
    let mut spans = Vec::new();
    for run in joined {
        if run.to.get() - run.from.get() >= shortest {
            push_joined(&mut spans, run, rejoin);
        }
    }
    spans
}

/// Two ends of stretches this close are the same place.
const TOUCHING_M: f64 = 1.0;

/// The spans `told` by an answer, with those known from `before` where the answer has a gap.
/// Only pieces that touch become one: between two apart there is a road the answer tells of.
/// Each list is in route order and does not overlap. What a gap cuts out of a span is kept when
/// it is no shorter than a stretch with a limit: the whole of it was long enough to be told.
pub(crate) fn filled_from<T: Copy + PartialEq>(
    told: Vec<Span<T>>,
    before: &[Span<T>],
    gaps: &[(Meters, Meters)],
) -> Vec<Span<T>> {
    let mut next_gap = 0;
    let mut all = told;
    for span in before {
        // Those that end before this span are of no use to the ones after it either.
        let passed = |gap: &(Meters, Meters)| gap.1.get() <= span.from.get();
        next_gap += gaps
            .iter()
            .skip(next_gap)
            .take_while(|gap| passed(gap))
            .count();
        let within = gaps
            .iter()
            .skip(next_gap)
            .take_while(|gap| gap.0.get() < span.to.get());
        all.extend(within.map(|&(from, to)| Span {
            from: Meters::new(from.get().max(span.from.get())),
            to: Meters::new(to.get().min(span.to.get())),
            of: span.of,
        }));
    }
    all.sort_by(|a, b| a.from.get().total_cmp(&b.from.get()));
    let mut filled: Vec<Span<T>> = Vec::with_capacity(all.len());
    for mut span in all {
        if let Some(last) = filled.last_mut() {
            if last.of == span.of && span.from.get() - last.to.get() <= TOUCHING_M {
                last.to = Meters::new(last.to.get().max(span.to.get()));
                continue;
            }
            span.from = Meters::new(span.from.get().max(last.to.get()));
        }
        if span.from.get() < span.to.get() {
            filled.push(span);
        }
    }
    filled.retain(|span| span.to.get() - span.from.get() >= MIN_STRETCH_M);
    filled
}

/// The limits `told` by an answer, with those known from `before` where the answer has a gap.
fn limits_filled(
    told: &[LimitStretch],
    before: &[LimitStretch],
    gaps: &[(Meters, Meters)],
) -> Vec<LimitStretch> {
    let spans = |stretches: &[LimitStretch]| -> Vec<Span<Limit>> {
        let span = |stretch: &LimitStretch| Span {
            from: stretch.from,
            to: stretch.to,
            of: (stretch.kph, stretch.source),
        };
        stretches.iter().map(span).collect()
    };
    filled_from(spans(told), &spans(before), gaps)
        .into_iter()
        .take(MAX_STRETCHES)
        .map(stretch_of)
        .collect()
}

const fn stretch_of(span: Span<Limit>) -> LimitStretch {
    LimitStretch {
        from: span.from,
        to: span.to,
        kph: span.of.0,
        source: span.of.1,
    }
}

/// The stretches of the limits found at the points `along` the line.
fn stretches_of(points: impl Iterator<Item = (f64, Option<Limit>)>, end: f64) -> Vec<LimitStretch> {
    spans_of(points, end, MIN_STRETCH_M, MERGE_GAP_M)
        .into_iter()
        .take(MAX_STRETCHES)
        .map(stretch_of)
        .collect()
}

/// Where nothing is known of the junctions: off the roads, and around the junctions told
/// without their directions.
fn joined_gaps(off_road: Vec<Span<()>>, unknown: Vec<(f64, f64)>) -> Vec<(Meters, Meters)> {
    let mut gaps: Vec<(f64, f64)> = off_road
        .into_iter()
        .map(|gap| (gap.from.get(), gap.to.get()))
        .chain(unknown)
        .collect();
    gaps.sort_by(|a, b| a.0.total_cmp(&b.0));
    let mut joined: Vec<(f64, f64)> = Vec::new();
    for (from, to) in gaps {
        match joined.last_mut() {
            Some(last) if from <= last.1 => last.1 = last.1.max(to),
            _ => joined.push((from, to)),
        }
    }
    joined
        .into_iter()
        .take(MAX_STRETCHES)
        .map(|(from, to)| (Meters::new(from), Meters::new(to)))
        .collect()
}

/// Reads the answer to [`road_limits_requests`] for the same line.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not the answer
/// for this line, and [`RouteError::TooLarge`] or [`RouteError::TooComplex`] for an answer too
/// big to be one.
pub fn read_road_limits(answer: &[u8], line: &Polyline) -> Result<RoadLimits, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    let driven = driven_roads(&answer, line)?;
    let list = |key: &str| answer.get(key).and_then(Value::as_array);
    let edges = list("edges").ok_or(RouteError::UnknownFormat)?;
    if edges.len() > MAX_EDGES {
        return Err(RouteError::TooComplex { limit: MAX_EDGES });
    }
    let admins = list("admins").map_or(&[][..], Vec::as_slice);
    // A service that tells no surface at all was not heard on them: no rough stretch found
    // there is not a road known to be smooth, and the route is asked about again.
    let told_surface = |edge: &Value| edge.get("surface").is_some_and(Value::is_string);
    let surfaces_known = edges.is_empty() || edges.iter().any(told_surface);
    let junctions_known = tells_junctions(edges);
    let roads = edges;
    let edges: Vec<Edge> = roads
        .iter()
        .map(|edge| Edge {
            limit: limit_of(edge, admins),
            surface: surface_of(edge),
            surface_told: told_surface(edge),
            tunnel: edge.get("tunnel").and_then(Value::as_bool) == Some(true),
        })
        .collect();
    let matched = list("matched_points").ok_or(RouteError::UnknownFormat)?;
    let along = samples(line);
    if matched.len() != along.len() {
        return Err(RouteError::UnknownFormat);
    }
    let end = line.length().get().min(MAX_CHECK_M);
    let on_road = |point: &Value| edge_at(point, &edges);
    let seen: Vec<(f64, &Value)> = along
        .iter()
        .copied()
        .zip(matched)
        .filter(|(_, point)| on_road(point).is_some())
        .collect();
    let Junctions { decisions, unknown } = decisions(roads, &seen, end);
    let returns = junctions_known.then(|| returns(roads, &seen, end));
    let signs = junctions_known.then(|| road_signs(roads, &seen, end));
    let points: Vec<(f64, Option<Edge>)> = along
        .into_iter()
        .zip(matched)
        .map(|(along, point)| (along, on_road(point)))
        .collect();
    let limits = points
        .iter()
        .map(|&(along, edge)| (along, edge.and_then(|edge| edge.limit)));
    let tunnels = points
        .iter()
        .map(|&(along, edge)| (along, edge.filter(|edge| edge.tunnel).map(|_| ())));
    let tunnels = spans_of(tunnels, end, MIN_TUNNEL_M, TUNNELS_APART_M)
        .into_iter()
        .take(MAX_STRETCHES)
        .map(|tunnel| (tunnel.from, tunnel.to))
        .collect();
    let surfaces = points
        .iter()
        .map(|&(along, edge)| (along, edge.and_then(|edge| edge.surface)));
    let untold = points.iter().map(|&(along, edge)| {
        (
            along,
            (!edge.is_some_and(|edge| edge.surface_told)).then_some(()),
        )
    });
    let surface_gaps = spans_of(untold, end, 0.0, 0.0)
        .into_iter()
        .map(|gap| (gap.from, gap.to))
        .collect();
    let off_road = points
        .iter()
        .map(|&(along, edge)| (along, edge.is_none().then_some(())));
    let limit_gaps = spans_of(off_road.clone(), end, 0.0, 0.0)
        .into_iter()
        .map(|gap| (gap.from, gap.to))
        .collect();
    let off_road = spans_of(off_road, end, MIN_GAP_M, SPACING_M);
    let gaps = if junctions_known {
        joined_gaps(off_road, unknown)
    } else {
        Vec::new()
    };
    Ok(RoadLimits {
        stretches: stretches_of(limits, end),
        rough: rough_stretches(surfaces, end),
        surfaces_known,
        surface_gaps,
        limit_gaps,
        no_way_on: no_way_on(roads, &seen),
        decisions,
        gaps,
        junctions_known,
        signs,
        roads: Some(driven),
        tunnels: Some(tunnels),
        returns,
        length: line.length(),
    })
}

/// Whether surfaces, junctions and signs were asked about in a kept form. None for no such form.
fn known_in(form: &str) -> Option<(bool, bool, bool)> {
    match form {
        KEPT_FORM => Some((true, true, true)),
        NO_SURFACES_FORM => Some((false, true, true)),
        NO_SIGNS_FORM => Some((true, true, false)),
        NO_SIGNS_NO_SURFACES_FORM => Some((false, true, false)),
        NO_JUNCTIONS_FORM => Some((true, false, false)),
        LIMITS_ONLY_FORM => Some((false, false, false)),
        _ => None,
    }
}

/// One line of the kept form: `from,to,kph,s` or `e`, in whole meters.
fn kept_stretch(row: &str) -> Option<LimitStretch> {
    let mut fields = row.split(',');
    let mut number = || fields.next()?.parse::<u32>().ok();
    let (from, to, kph) = (number()?, number()?, number()?);
    let source = match fields.next()? {
        "s" => SpeedLimitSource::Signed,
        "e" => SpeedLimitSource::Default,
        _ => return None,
    };
    Some(LimitStretch {
        from: Meters::new(f64::from(from)),
        to: Meters::new(f64::from(to)),
        kph: whole_kph(f64::from(kph))?,
        source,
    })
}

/// One line of the kept form for a gap: `x,from,to`, in whole meters.
fn kept_gap(row: &str) -> Option<(Meters, Meters)> {
    let (from, to) = row.strip_prefix("x,")?.split_once(',')?;
    let meters = |text: &str| {
        text.parse::<u32>()
            .ok()
            .map(|meters| Meters::new(f64::from(meters)))
    };
    Some((meters(from)?, meters(to)?))
}

/// One line of the kept form for a tunnel: `v,from,to`, in whole meters, or `v` alone.
fn keep_tunnel(
    tunnels: &mut Option<Vec<(Meters, Meters)>>,
    row: &str,
    length: f64,
) -> Option<Result<(), RouteError>> {
    if row == KEPT_TUNNEL {
        tunnels.get_or_insert_default();
        return Some(Ok(()));
    }
    let (from, to) = row
        .strip_prefix(KEPT_TUNNEL)?
        .strip_prefix(',')?
        .split_once(',')?;
    let meters = |text: &str| Some(Meters::new(f64::from(text.parse::<u32>().ok()?)));
    let taken = meters(from).zip(meters(to)).and_then(|(from, to)| {
        let kept = tunnels.as_mut()?;
        let previous = kept.last().map(|&(_, to)| to);
        let fits = kept.len() < MAX_STRETCHES && in_order(from, to, previous, length);
        fits.then(|| kept.push((from, to)))
    });
    Some(taken.ok_or(RouteError::UnknownFormat))
}

/// Whether a kept stretch comes after the one before and ends on the line.
fn in_order(from: Meters, to: Meters, previous_end: Option<Meters>, length: f64) -> bool {
    from.get() >= previous_end.map_or(0.0, Meters::get)
        && to.get() > from.get()
        && to.get() <= length + SAME_LENGTH_M
}

impl RoadLimits {
    /// In route order.
    #[must_use]
    pub fn stretches(&self) -> &[LimitStretch] {
        &self.stretches
    }

    /// The rough stretches, in route order.
    #[must_use]
    pub fn rough(&self) -> &[RoughStretch] {
        &self.rough
    }

    /// The first rough stretch that starts past a distance along the line.
    #[must_use]
    pub fn next_rough(&self, along: Meters) -> Option<RoughStretch> {
        let after = self
            .rough
            .partition_point(|stretch| stretch.from.get() <= along.get());
        self.rough.get(after).copied()
    }

    /// Whether a distance along the line is inside a long tunnel.
    #[must_use]
    pub fn in_tunnel(&self, along: Meters) -> bool {
        let tunnels = self.tunnels.as_deref().unwrap_or_default();
        let next = tunnels.partition_point(|(_, to)| to.get() < along.get());
        tunnels
            .get(next)
            .is_some_and(|(from, _)| from.get() <= along.get())
    }

    /// False for limits kept by a version that did not ask about surfaces.
    #[must_use]
    pub const fn surfaces_known(&self) -> bool {
        self.surfaces_known
    }

    /// The junctions where a wrong road is easily taken, in route order.
    #[must_use]
    pub fn decisions(&self) -> &[Decision] {
        &self.decisions
    }

    /// Where the line turns back along the road it came by, in route order.
    pub(crate) fn returns(&self) -> &[Return] {
        self.returns.as_deref().unwrap_or_default()
    }

    /// Whether the maneuver at a distance along the line is at one of [`Self::decisions`].
    /// None where the junctions are not known.
    #[must_use]
    pub fn is_decision(&self, at: Meters) -> Option<bool> {
        if !self.junctions_known || at.get() >= MAX_CHECK_M {
            return None;
        }
        let known = || {
            let next = self.gaps.partition_point(|(_, to)| to.get() < at.get());
            self.gaps
                .get(next)
                .is_none_or(|(from, _)| from.get() > at.get())
        };
        // Whatever is told of a junction holds. That nothing is, only where the roads are known.
        if is_decision(&self.decisions, at) {
            Some(true)
        } else {
            known().then_some(false)
        }
    }

    /// These, with the limits, the surfaces, the junctions and the signs known from `before` where
    /// these tell nothing of them. An answer can leave out a part, and that is no reason to lose
    /// it. Both must be of the same line.
    #[must_use]
    pub fn or_known_from(mut self, before: &Self) -> Self {
        if self.length != before.length {
            return self;
        }
        self.stretches = limits_filled(&self.stretches, &before.stretches, &self.limit_gaps);
        if before.surfaces_known {
            self.rough = rough_filled(&self.rough, &before.rough, &self.surface_gaps);
            self.surfaces_known = true;
        }
        if self.junctions_known && before.junctions_known {
            let missed = before.decisions.iter().filter(|decision| {
                let at = decision.at.get();
                let after = self.gaps.partition_point(|gap| gap.1.get() < at);
                self.gaps.get(after).is_some_and(|gap| gap.0.get() <= at)
                    && !is_decision(&self.decisions, decision.at)
            });
            let missed: Vec<Decision> = missed.copied().collect();
            self.decisions.extend(missed);
            self.decisions
                .sort_by(|a, b| a.at.get().total_cmp(&b.at.get()));
            // More than this would not be read again.
            self.decisions.truncate(MAX_DECISIONS);
        } else if !self.junctions_known && before.junctions_known {
            self.decisions.clone_from(&before.decisions);
            self.gaps.clone_from(&before.gaps);
            self.junctions_known = true;
        }
        if self.signs.is_none() {
            self.signs.clone_from(&before.signs);
        }
        if self.roads.is_none() {
            self.roads.clone_from(&before.roads);
        }
        if self.tunnels.is_none() {
            self.tunnels.clone_from(&before.tunnels);
        }
        self.returns = match (self.returns.take(), &before.returns) {
            (Some(told), Some(before)) => {
                Some(returns_filled(told, before, &self.gaps, &self.no_way_on))
            }
            (told, before) => told.or_else(|| before.clone()),
        };
        self
    }

    /// Whether the service was asked everything it is asked now. False for what a version
    /// before kept, which is still to be used until the service answers.
    #[must_use]
    pub const fn is_whole(&self) -> bool {
        self.surfaces_known
            && self.junctions_known
            && self.signs.is_some()
            && self.roads.is_some()
            && self.tunnels.is_some()
            && self.returns.is_some()
    }

    /// What is known of the roads under the line, to check the route with
    /// [`check_route`](crate::check_route). None where they were not asked about.
    #[must_use]
    pub const fn driven_roads(&self) -> Option<&DrivenRoads> {
        self.roads.as_ref()
    }

    /// The streets and signs at the junctions, where they were asked about.
    #[must_use]
    pub const fn signs(&self) -> Option<&RoadSigns> {
        self.signs.as_ref()
    }

    /// The stretch at a distance along the line. Estimates are left out unless asked for.
    #[must_use]
    pub fn at(&self, along: Meters, estimates: bool) -> Option<LimitStretch> {
        let after = self
            .stretches
            .partition_point(|stretch| stretch.from.get() <= along.get());
        self.stretches
            .get(after.checked_sub(1)?)
            .filter(|stretch| along.get() <= stretch.to.get())
            .filter(|stretch| estimates || stretch.source == SpeedLimitSource::Signed)
            .copied()
    }

    /// A short text to keep with the route, read again by [`Self::from_bytes`].
    #[must_use]
    pub fn to_bytes(&self) -> Vec<u8> {
        let form = match (
            self.surfaces_known,
            self.junctions_known,
            self.signs.is_some(),
        ) {
            (true, true, true) => KEPT_FORM,
            (false, true, true) => NO_SURFACES_FORM,
            (true, true, false) => NO_SIGNS_FORM,
            (false, true, false) => NO_SIGNS_NO_SURFACES_FORM,
            (true, false, _) => NO_JUNCTIONS_FORM,
            (false, false, _) => LIMITS_ONLY_FORM,
        };
        let all = if self.length.get() > ONCE_ASKED_M {
            ALL_ASKED
        } else {
            ""
        };
        let mut text = format!("{form},{:.0}{all}\n", self.length.get());
        for stretch in &self.stretches {
            let source = match stretch.source {
                SpeedLimitSource::Signed => 's',
                SpeedLimitSource::Default => 'e',
            };
            // Writing to a `String` cannot fail.
            let _ = writeln!(
                text,
                "{:.0},{:.0},{},{source}",
                stretch.from.get(),
                stretch.to.get(),
                stretch.kph
            );
        }
        for stretch in &self.rough {
            let _ = writeln!(
                text,
                "{:.0},{:.0},{}",
                stretch.from.get(),
                stretch.to.get(),
                kept_letter(stretch.kind)
            );
        }
        for decision in self.decisions.iter().filter(|_| self.junctions_known) {
            let _ = writeln!(
                text,
                "j,{:.0},{},{:.0}",
                decision.at.get(),
                kept_choice(decision.choice),
                decision.turn_deg
            );
        }
        for (from, to) in self.gaps.iter().filter(|_| self.junctions_known) {
            let _ = writeln!(text, "x,{:.0},{:.0}", from.get(), to.get());
        }
        if let Some(signs) = &self.signs {
            signs.keep(&mut text);
        }
        if let Some(roads) = &self.roads {
            roads.keep(&mut text);
        }
        if let Some(tunnels) = &self.tunnels {
            let _ = writeln!(text, "{KEPT_TUNNEL}");
            for (from, to) in tunnels {
                let _ = writeln!(text, "{KEPT_TUNNEL},{:.0},{:.0}", from.get(), to.get());
            }
        }
        if let Some(returns) = &self.returns {
            let _ = writeln!(text, "{KEPT_RETURN}");
            for back in returns {
                let _ = writeln!(text, "{}", kept_return(back));
            }
        }
        text.into_bytes()
    }

    /// Reads what [`Self::to_bytes`] wrote for the same line.
    ///
    /// # Errors
    /// [`RouteError::UnknownFormat`] when it is damaged or was kept for another line, and the
    /// size errors of any file.
    pub fn from_bytes(bytes: &[u8], line: &Polyline) -> Result<Self, RouteError> {
        check_size(bytes)?;
        let text = std::str::from_utf8(bytes).map_err(|_| RouteError::UnknownFormat)?;
        let mut rows = text.lines();
        let (form, length) = rows
            .next()
            .and_then(|header| header.split_once(','))
            .ok_or(RouteError::UnknownFormat)?;
        let (surfaces_known, junctions_known, signs_known) =
            known_in(form).ok_or(RouteError::UnknownFormat)?;
        let (length, all_asked) = length
            .strip_suffix(ALL_ASKED)
            .map_or((length, false), |length| (length, true));
        let mut signs = signs_known.then(RoadSigns::default);
        let mut roads: Option<DrivenRoads> = None;
        let mut tunnels = None;
        let mut returns = None;
        let length = length
            .parse::<f64>()
            .ok()
            .filter(|length| (length - line.length().get()).abs() <= SAME_LENGTH_M)
            .ok_or(RouteError::UnknownFormat)?;
        let mut stretches: Vec<LimitStretch> = Vec::new();
        let mut rough: Vec<RoughStretch> = Vec::new();
        let mut decisions: Vec<Decision> = Vec::new();
        let mut gaps: Vec<(Meters, Meters)> = Vec::new();
        for row in rows {
            if let Some(kept) = signs.as_mut().and_then(|signs| signs.read(row, length)) {
                kept?;
                continue;
            }
            if let Some(kept) = DrivenRoads::read(&mut roads, row, line) {
                kept?;
                continue;
            }
            let spans = keep_tunnel(&mut tunnels, row, length);
            if let Some(kept) = spans.or_else(|| keep_return(&mut returns, row, length)) {
                kept?;
                continue;
            }
            if let Some((from, to)) = kept_gap(row).filter(|_| junctions_known) {
                let previous = gaps.last().map(|&(_, to)| to);
                if gaps.len() >= MAX_STRETCHES || !in_order(from, to, previous, length) {
                    return Err(RouteError::UnknownFormat);
                }
                gaps.push((from, to));
                continue;
            }
            if let Some(next) = kept_decision(row).filter(|_| junctions_known) {
                let before = decisions.last().map_or(0.0, |last| last.at.get());
                let ordered = next.at.get() >= before && next.at.get() <= length + SAME_LENGTH_M;
                if decisions.len() >= MAX_DECISIONS || !ordered {
                    return Err(RouteError::UnknownFormat);
                }
                decisions.push(next);
                continue;
            }
            if let Some(next) = kept_rough(row).filter(|_| surfaces_known) {
                let previous = rough.last().map(|last| last.to);
                if rough.len() >= MAX_ROUGH || !in_order(next.from, next.to, previous, length) {
                    return Err(RouteError::UnknownFormat);
                }
                rough.push(next);
                continue;
            }
            let previous = stretches.last().map(|last| last.to);
            let stretch = kept_stretch(row)
                .filter(|_| stretches.len() < MAX_STRETCHES)
                .filter(|next| in_order(next.from, next.to, previous, length))
                .ok_or(RouteError::UnknownFormat)?;
            stretches.push(stretch);
        }
        if length > ONCE_ASKED_M && !all_asked {
            gaps.push((Meters::new(ONCE_ASKED_M), line.length()));
            signs = None;
            roads = None;
            tunnels = None;
            returns = None;
        }
        Ok(Self {
            stretches,
            rough,
            surfaces_known,
            surface_gaps: Vec::new(),
            limit_gaps: Vec::new(),
            no_way_on: Vec::new(),
            decisions,
            gaps,
            junctions_known,
            signs,
            roads,
            tunnels,
            returns,
            length: line.length(),
        })
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::{Choice, Keep, Modifier, Route};

    /// Eastwards on the equator, about 111 m for each thousandth of a degree.
    fn east(degrees: f64) -> Polyline {
        let p = |lng| LatLng::new(0.0, lng).unwrap();
        Polyline::new(vec![p(0.0), p(degrees)]).unwrap()
    }

    const SIGNED: &str = r#"{"speed_limit":60,"use":"road","end_node":{"admin_index":0}}"#;
    const TOWN: &str =
        r#"{"density":9,"use":"road","road_class":"primary","end_node":{"admin_index":0}}"#;
    const COUNTRY: &str =
        r#"{"density":8,"use":"road","road_class":"primary","end_node":{"admin_index":0}}"#;
    const MOTORWAY: &str =
        r#"{"density":15,"use":"road","road_class":"motorway","end_node":{"admin_index":0}}"#;

    /// An answer for `line`, in Brazil, whose point `index` lies on the edge `edge_of` says.
    fn answer(
        line: &Polyline,
        edges: &[&str],
        edge_of: impl Fn(usize) -> Option<usize>,
    ) -> Vec<u8> {
        let points: Vec<String> = (0..samples(line).len())
            .map(|index| match edge_of(index) {
                Some(edge) => format!(r#"{{"type":"matched","edge_index":{edge}}}"#),
                None => r#"{"type":"unmatched"}"#.to_owned(),
            })
            .collect();
        format!(
            r#"{{"admins":[{{"country_code":"BR"}}],"edges":[{}],"matched_points":[{}]}}"#,
            edges.join(","),
            points.join(",")
        )
        .into_bytes()
    }

    fn read(line: &Polyline, edges: &[&str], at: impl Fn(usize) -> Option<usize>) -> RoadLimits {
        read_road_limits(&answer(line, edges, at), line).unwrap()
    }

    fn found(limits: &RoadLimits) -> Vec<(f64, f64, u16, SpeedLimitSource)> {
        limits
            .stretches()
            .iter()
            .map(|s| (s.from.get(), s.to.get(), s.kph, s.source))
            .collect()
    }

    #[test]
    fn the_road_under_the_last_position_tells_its_limit() {
        let line = east(0.002);
        let last = samples(&line).len() - 1;
        let here = |edge: Option<usize>| {
            let told = |index| if index == last { edge } else { Some(0) };
            read_road_here(&answer(&line, &[SIGNED, TOWN], told))
        };

        assert_eq!(here(Some(0)), Some((60, SpeedLimitSource::Signed)));
        assert_eq!(here(Some(1)), Some((40, SpeedLimitSource::Default)));
        assert_eq!(here(Some(9)), None);
        assert_eq!(here(None), None);
        for broken in ["", "not json", "{}", r#"{"error":"No suitable edges"}"#] {
            assert_eq!(read_road_here(broken.as_bytes()), None, "{broken}");
        }
    }

    #[test]
    fn the_request_for_the_road_here_is_whole_json_with_the_positions_in_order() {
        let trail = [
            LatLng::new(-10.0, 20.0).unwrap(),
            LatLng::new(-10.5, 20.0).unwrap(),
        ];
        let request: Value = serde_json::from_str(&road_here_request(&trail)).unwrap();
        assert_eq!(
            request["shape"],
            json!([{"lat": -10.0, "lon": 20.0}, {"lat": -10.5, "lon": 20.0}])
        );
        assert_eq!(request["shape_match"], "map_snap");
    }

    #[test]
    fn a_signed_limit_and_an_estimate_lie_where_their_roads_are() {
        let line = east(0.005);

        let limits = read(&line, &[SIGNED, TOWN], |index| {
            Some(usize::from(index >= 10))
        });

        let end = line.length().get();
        assert_eq!(
            found(&limits),
            [
                (0.0, 190.0, 60, SpeedLimitSource::Signed),
                (190.0, end, 40, SpeedLimitSource::Default),
            ]
        );
    }

    #[test]
    fn the_estimate_goes_by_the_kind_of_road() {
        let line = east(0.002);
        let kph = |edge: &str| read(&line, &[edge], |_| Some(0)).stretches()[0].kph;

        assert_eq!(kph(TOWN), 40);
        assert_eq!(kph(COUNTRY), 100);
        assert_eq!(kph(MOTORWAY), 110);
    }

    #[test]
    fn nothing_is_estimated_where_the_table_or_the_answer_cannot_say() {
        let line = east(0.002);
        for edge in [
            r#"{"speed_limit":"unlimited","density":2,"use":"road","end_node":{"admin_index":0}}"#,
            r#"{"density":9,"use":"ramp","road_class":"motorway","end_node":{"admin_index":0}}"#,
            r#"{"use":"road","end_node":{"admin_index":0}}"#,
            r#"{"density":9,"use":"road","end_node":{"admin_index":7}}"#,
            r#"{"density":9,"use":"road"}"#,
            r#"{"speed_limit":9000,"use":"road"}"#,
        ] {
            assert_eq!(read(&line, &[edge], |_| Some(0)).stretches(), []);
        }
    }

    #[test]
    fn a_point_on_a_side_road_does_not_make_the_sign_blink() {
        let line = east(0.005);

        let limits = read(&line, &[SIGNED, TOWN], |index| {
            Some(usize::from(index == 12))
        });
        let gap = read(&line, &[SIGNED], |index| (index != 12).then_some(0));

        let whole = [(0.0, line.length().get(), 60, SpeedLimitSource::Signed)];
        assert_eq!(found(&limits), whole);
        assert_eq!(found(&gap), whole);
    }

    #[test]
    fn a_road_matched_at_every_other_point_is_one_stretch() {
        let line = east(0.005);

        let limits = read(&line, &[SIGNED], |index| (index % 2 == 0).then_some(0));

        assert_eq!(found(&limits).len(), 1);
    }

    #[test]
    fn a_long_stretch_with_no_road_has_no_limit() {
        let line = east(0.005);

        let limits = read(&line, &[SIGNED], |index| {
            (!(5..20).contains(&index)).then_some(0)
        });

        assert_eq!(limits.at(Meters::new(50.0), true).map(|s| s.kph), Some(60));
        assert_eq!(limits.at(Meters::new(200.0), true), None);
        assert_eq!(limits.at(Meters::new(500.0), true).map(|s| s.kph), Some(60));
        assert_eq!(limits.at(Meters::new(5_000.0), true), None);
    }

    #[test]
    fn an_estimate_is_left_out_when_not_asked_for() {
        let line = east(0.002);
        let limits = read(&line, &[TOWN], |_| Some(0));

        assert_eq!(limits.at(Meters::new(100.0), false), None);
        assert!(limits.at(Meters::new(100.0), true).is_some());
    }

    #[test]
    fn what_is_kept_is_read_back_for_the_same_line_only() {
        let line = east(0.005);
        let limits = read(&line, &[SIGNED, TOWN], |index| {
            Some(usize::from(index >= 10))
        });
        let kept = limits.to_bytes();

        let back = RoadLimits::from_bytes(&kept, &line).unwrap();

        assert_eq!(back.to_bytes(), kept);
        assert_eq!(back.at(Meters::new(100.0), true).map(|s| s.kph), Some(60));
        assert!(RoadLimits::from_bytes(&kept, &east(0.006)).is_err());
        for damaged in [
            "",
            "dwlimits1,x",
            "dwlimits1,556\n10,5,60,s",
            "dwlimits1,556\n0,100,60,s\n50,200,40,s",
            "dwlimits1,556\n0,100,0,s",
            "dwlimits1,556\n0,100,60,z",
            "dwlimits1,556\n0,9000,60,s",
        ] {
            assert!(
                RoadLimits::from_bytes(damaged.as_bytes(), &line).is_err(),
                "{damaged}"
            );
        }
    }

    const DIRT: &str = r#"{"surface":"dirt","use":"road"}"#;
    const COBBLES: &str = r#"{"surface":"paved_rough","use":"road"}"#;
    const SMOOTH: &str = r#"{"surface":"paved_smooth","use":"road"}"#;

    fn rough(limits: &RoadLimits) -> Vec<(f64, f64, SurfaceKind)> {
        limits
            .rough()
            .iter()
            .map(|s| (s.from.get(), s.to.get(), s.kind))
            .collect()
    }

    #[test]
    fn each_rough_surface_is_of_its_kind_and_the_others_are_none() {
        let line = east(0.005);
        let of = |surface: &str| {
            let edge = format!(r#"{{"surface":"{surface}"}}"#);
            rough(&read(&line, &[&edge], |_| Some(0)))
        };
        let end = line.length().get();

        for surface in ["compacted", "dirt", "gravel", "path"] {
            assert_eq!(of(surface), [(0.0, end, SurfaceKind::Unpaved)], "{surface}");
        }
        assert_eq!(of("paved_rough"), [(0.0, end, SurfaceKind::RoughPaving)]);
        for surface in ["paved_smooth", "paved", "impassable", "new"] {
            assert_eq!(of(surface), [], "{surface}");
        }
        assert_eq!(rough(&read(&line, &[SIGNED], |_| Some(0))), []);
    }

    #[test]
    fn rough_stretches_of_a_kind_are_joined_over_a_short_gap_and_short_ones_dropped() {
        let line = east(0.01);
        // A point every 20 m: 80 m of paved road in the dirt, then cobbles for 60 m.
        let limits = read(&line, &[DIRT, SMOOTH, COBBLES], |index| {
            Some(match index {
                0..=14 | 19..=29 => 0,
                40..=42 => 2,
                _ => 1,
            })
        });

        assert_eq!(rough(&limits), [(0.0, 590.0, SurfaceKind::Unpaved)]);
    }

    #[test]
    fn short_runs_of_dirt_either_side_of_a_bridge_are_one_stretch() {
        let line = east(0.01);
        // A point every 20 m: 90 m of dirt, 60 m of paved bridge, 90 m of dirt.
        let limits = read(&line, &[DIRT, SMOOTH], |index| {
            Some(match index {
                0..=4 | 8..=12 => 0,
                _ => 1,
            })
        });

        assert_eq!(rough(&limits), [(0.0, 250.0, SurfaceKind::Unpaved)]);
    }

    #[test]
    fn an_answer_that_tells_no_surface_at_all_leaves_them_unknown() {
        let line = east(0.01);

        assert!(!read(&line, &[SIGNED], |_| Some(0)).surfaces_known());
        assert!(read(&line, &[SIGNED, SMOOTH], |_| Some(0)).surfaces_known());
    }

    #[test]
    fn a_surface_left_out_of_a_new_answer_is_the_one_known_before() {
        let line = east(0.01);
        // A point every 20 m: dirt up to 290 m, cobbles from 590 m on.
        let place = |index: usize| match index {
            0..=14 => 0,
            30.. => 1,
            _ => 2,
        };
        let before = read(&line, &[DIRT, COBBLES, SMOOTH], |index| Some(place(index)));
        assert_eq!(rough(&before).len(), 2);

        // Nothing told of the cobbles, and the dirt was paved since.
        let after = read(&line, &[SMOOTH, SIGNED, SMOOTH], |index| Some(place(index)));
        assert!(after.surfaces_known());
        assert_eq!(rough(&after), []);
        assert_eq!(rough(&after.or_known_from(&before)), rough(&before)[1..]);

        // Told again, the same stretches come out once.
        let again = read(&line, &[DIRT, SIGNED, SMOOTH], |index| Some(place(index)));
        assert_eq!(rough(&again.or_known_from(&before)), rough(&before));
    }

    #[test]
    fn a_part_of_a_rough_stretch_left_out_of_a_new_answer_stays_rough() {
        let line = east(0.01);
        // Dirt for 300 m. Then the last 60 m of it are not told, and the rest is paved.
        let before = read(&line, &[DIRT, SMOOTH], |index| {
            Some(usize::from(index >= 15))
        });
        let after = read(&line, &[SIGNED, SMOOTH], |index| {
            Some(usize::from(!(12..15).contains(&index)))
        });

        assert_eq!(
            rough(&after.or_known_from(&before)),
            [(230.0, 290.0, SurfaceKind::Unpaved)]
        );
    }

    #[test]
    fn a_limit_is_the_one_known_before_where_a_new_answer_finds_no_road() {
        let line = east(0.01);
        let before = read(&line, &[SIGNED], |_| Some(0));
        let gap = |index: usize| (10..30).contains(&index);

        let same = read(&line, &[SIGNED], |index| (!gap(index)).then_some(0));
        assert_eq!(found(&same).len(), 2);
        assert_eq!(found(&same.or_known_from(&before)), found(&before));

        // A new limit holds where it is told, and a road told with none has none.
        let other = read(&line, &[TOWN, SMOOTH], |index| {
            (!gap(index)).then_some(usize::from(index >= 30))
        });
        assert_eq!(
            found(&other.or_known_from(&before)),
            [
                (0.0, 190.0, 40, SpeedLimitSource::Default),
                (190.0, 590.0, 60, SpeedLimitSource::Signed),
            ]
        );
    }

    #[test]
    fn a_limit_known_before_does_not_cross_a_road_now_told_with_none() {
        let line = east(0.01);
        let before = read(&line, &[SIGNED], |_| Some(0));

        let after = read(&line, &[SMOOTH], |index| (index == 20).then_some(0));
        let filled = after.or_known_from(&before);

        assert_eq!(found(&filled).len(), 2);
        assert_eq!(filled.at(Meters::new(400.0), true), None);
    }

    #[test]
    fn junctions_joined_from_two_answers_can_still_be_read_again() {
        let line = east(0.1);
        let all = |at: f64| -> Vec<Decision> {
            let one = Decision {
                at: Meters::new(at),
                choice: Choice::Turn,
                turn_deg: 0.0,
            };
            vec![one; MAX_DECISIONS]
        };
        let mut before = read(&line, &[SMOOTH], |_| Some(0));
        before.junctions_known = true;
        before.decisions = all(100.0);
        let mut after = before.clone();
        after.decisions = all(5_000.0);
        after.gaps = vec![(Meters::new(0.0), Meters::new(200.0))];

        let joined = after.or_known_from(&before);

        assert!(RoadLimits::from_bytes(&joined.to_bytes(), &line).is_ok());
    }

    #[test]
    fn the_next_rough_stretch_is_the_one_not_yet_entered() {
        let line = east(0.005);
        let limits = read(&line, &[SMOOTH, COBBLES], |index| {
            Some(usize::from(index >= 10))
        });

        let next = limits.next_rough(Meters::new(100.0)).unwrap();

        assert_eq!(next.kind, SurfaceKind::RoughPaving);
        assert_eq!(limits.next_rough(next.from), None);
    }

    #[test]
    fn rough_stretches_are_kept_and_the_older_form_still_reads() {
        let line = east(0.005);
        let limits = read(&line, &[SIGNED, DIRT], |index| {
            Some(usize::from(index >= 10))
        });
        let kept = limits.to_bytes();

        let back = RoadLimits::from_bytes(&kept, &line).unwrap();
        let old = RoadLimits::from_bytes(b"dwlimits1,556\n0,100,60,s\n", &line).unwrap();

        assert!(back.surfaces_known());
        // The kept form holds whole meters.
        let whole: Vec<_> = rough(&limits)
            .into_iter()
            .map(|(from, to, kind)| (from.round(), to.round(), kind))
            .collect();
        assert_eq!(rough(&back), whole);
        assert_eq!(back.to_bytes(), kept);
        assert!(!old.surfaces_known());
        assert_eq!(old.at(Meters::new(50.0), true).map(|s| s.kph), Some(60));
        assert_eq!(old.rough(), []);
        assert_eq!(old.to_bytes(), b"dwlimits1,556\n0,100,60,s\n");
        for damaged in [
            "dwlimits9,556\n",
            "dwlimits1,556\n0,100,u",
            "dwlimits2,556\n0,100,z",
            "dwlimits2,556\n0,100,u,1",
            "dwlimits2,556\n0,200,u\n100,300,r",
            "dwlimits2,556\n0,9000,u",
        ] {
            assert!(
                RoadLimits::from_bytes(damaged.as_bytes(), &line).is_err(),
                "{damaged}"
            );
        }
    }

    #[test]
    fn what_is_not_an_answer_for_the_line_is_refused() {
        let line = east(0.002);

        assert!(matches!(
            read_road_limits(b"{", &line),
            Err(RouteError::Json(_))
        ));
        for answer in [
            r#"{"error_code":171}"#,
            r#"{"edges":[],"matched_points":[]}"#,
        ] {
            assert!(matches!(
                read_road_limits(answer.as_bytes(), &line),
                Err(RouteError::UnknownFormat)
            ));
        }
    }

    #[test]
    fn the_request_asks_for_every_point_and_for_the_country() {
        let body: Value = serde_json::from_str(&road_limits_requests(&east(0.001))[0]).unwrap();

        assert_eq!(body["shape"].as_array().unwrap().len(), 7);
        assert_eq!(body["units"], "kilometers");
        let asked = body["filters"]["attributes"].as_array().unwrap();
        assert!(asked.iter().any(|name| name == "admin.country_code"));
        assert!(asked.iter().any(|name| name == "node.admin_index"));
    }

    #[test]
    fn the_surface_is_asked_for_in_the_same_request() {
        let body: Value = serde_json::from_str(&road_limits_requests(&east(0.001))[0]).unwrap();

        assert_eq!(
            body["filters"]["attributes"],
            json!([
                "edge.speed_limit",
                "edge.road_class",
                "edge.density",
                "edge.use",
                "edge.surface",
                "node.admin_index",
                "admin.country_code",
                "matched.type",
                "matched.edge_index",
                "matched.distance_from_trace_point",
                "matched.distance_along_edge",
                "edge.names",
                "edge.sign.exit_number",
                "edge.sign.exit_branch",
                "edge.sign.exit_toward",
                "edge.sign.exit_name",
                "edge.length",
                "edge.source_percent_along",
                "edge.target_percent_along",
                "edge.begin_heading",
                "edge.end_heading",
                "edge.roundabout",
                "node.intersecting_edge.begin_heading",
                "node.intersecting_edge.driveability",
                "node.intersecting_edge.use",
                "node.intersecting_edge.road_class",
                "edge.traversability",
                "edge.forward",
                "edge.tunnel"
            ])
        );
    }

    #[test]
    fn the_junctions_of_the_answer_are_told_and_kept() {
        let line = east(0.005);
        let count = samples(&line).len();
        let points: Vec<Value> = (0..u32::try_from(count).unwrap())
            .map(|index| {
                let second = index >= 10;
                let share = if second { 0.5 } else { f64::from(index) * 0.1 };
                json!({"edge_index": u8::from(second), "distance_along_edge": share})
            })
            .collect();
        let fork = json!([{"begin_heading": 78, "driveability": "forward", "use": "road"}]);
        let answer = json!({"matched_points": points, "edges": [
            {"length": 0.2, "begin_heading": 90, "end_heading": 90, "use": "road",
             "surface": "paved_smooth",
             "end_node": {"intersecting_edges": fork}},
            {"length": 0.356, "begin_heading": 98, "end_heading": 90, "use": "road",
             "surface": "paved_smooth"},
        ]});

        let limits = read_road_limits(answer.to_string().as_bytes(), &line).unwrap();

        let [decision] = limits.decisions() else {
            panic!("{:?}", limits.decisions());
        };
        assert_eq!(decision.choice, Choice::Fork(Keep::Right));
        assert_eq!(decision.at, Meters::new(200.0));
        assert!(limits.is_whole());
        assert_eq!(limits.is_decision(Meters::new(210.0)), Some(true));
        assert_eq!(limits.is_decision(Meters::new(400.0)), Some(false));
        let back = RoadLimits::from_bytes(&limits.to_bytes(), &line).unwrap();
        assert_eq!(back.decisions(), limits.decisions());
        assert!(back.is_whole());
        assert!(back.driven_roads().is_some());
        // Kept before the route was checked with the same question, it is asked again.
        let kept = String::from_utf8(limits.to_bytes()).unwrap();
        let unchecked = kept.split("c\t").next().unwrap();
        let unchecked = RoadLimits::from_bytes(unchecked.as_bytes(), &line).unwrap();
        assert!(!unchecked.is_whole() && unchecked.driven_roads().is_none());
        assert_eq!(unchecked.decisions(), limits.decisions());
        let old = RoadLimits::from_bytes(b"dwlimits2,556\n0,100,60,s\n", &line).unwrap();
        assert!(!old.is_whole());
        assert_eq!(old.is_decision(Meters::new(210.0)), None);
        for damaged in ["j,900,l,0\n", "j,200,l,0\nj,100,l,0\n"] {
            let kept = format!("dwlimits3,556\n{damaged}");
            assert!(RoadLimits::from_bytes(kept.as_bytes(), &line).is_err());
        }
    }

    #[test]
    fn where_the_line_lies_on_no_road_the_junctions_are_not_known() {
        let line = east(0.0036);
        let count = samples(&line).len();
        let points: Vec<Value> = (0..count)
            .map(|index| {
                let kind = if (8..12).contains(&index) {
                    "unmatched"
                } else {
                    "matched"
                };
                json!({"type": kind, "edge_index": 0, "distance_from_trace_point": 1.0})
            })
            .collect();
        let answer = json!({
            "edges": [{"begin_heading": 90, "end_heading": 90, "use": "road", "surface": "paved"}],
            "matched_points": points,
        });
        let limits = read_road_limits(answer.to_string().as_bytes(), &line).unwrap();
        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line).unwrap();

        for limits in [&limits, &kept] {
            assert_eq!(limits.is_decision(Meters::new(60.0)), Some(false));
            assert_eq!(limits.is_decision(Meters::new(200.0)), None);
            assert_eq!(limits.is_decision(Meters::new(330.0)), Some(false));
        }
    }

    /// The answer for a line of 400 m with a junction where the first road of 200 m ends.
    fn two_roads(first: &Value, share: impl Fn(f64) -> f64) -> (Polyline, Value) {
        let line = east(0.0036);
        let points: Vec<Value> = samples(&line)
            .into_iter()
            .map(|along| {
                let second = along > 200.0;
                let share = if second { 0.5 } else { share(along) };
                json!({"edge_index": u8::from(second), "distance_along_edge": share})
            })
            .collect();
        let next = json!({"length": 0.2, "begin_heading": 98, "end_heading": 90, "use": "road"});
        let answer = json!({"matched_points": points, "edges": [first, next]});
        (line, answer)
    }

    #[test]
    fn a_line_that_starts_in_the_middle_of_a_road_finds_the_junction_at_its_end() {
        // The road is 500 m long and the line has its last 200: the length told is of these,
        // the share is of the whole road.
        let first = json!({"length": 0.2, "source_percent_along": 0.6, "begin_heading": 90,
            "end_heading": 90, "use": "road", "end_node": {"intersecting_edges":
            [{"begin_heading": 78, "driveability": "forward", "use": "road"}]}});
        let (line, mut answer) = two_roads(&first, |along| 0.6 + along / 500.0);
        // Only the first point was seen on it.
        for point in answer["matched_points"].as_array_mut().unwrap() {
            if point["edge_index"] == 0 && point["distance_along_edge"] != 0.6 {
                point["type"] = json!("unmatched");
            }
        }

        let limits = read_road_limits(answer.to_string().as_bytes(), &line).unwrap();

        assert_eq!(limits.decisions().first().unwrap().at, Meters::new(200.0));
    }

    #[test]
    fn a_junction_told_without_its_directions_is_not_known_to_be_plain() {
        let unknown = json!({"length": 0.2, "begin_heading": 90, "end_heading": 90,
            "use": "road", "end_node": {"intersecting_edges":
            [{"driveability": "forward", "use": "road"}]}});
        let (line, answer) = two_roads(&unknown, |along| along / 200.0);

        let limits = read_road_limits(answer.to_string().as_bytes(), &line).unwrap();
        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line).unwrap();

        for limits in [&limits, &kept] {
            assert_eq!(limits.is_decision(Meters::new(200.0)), None);
            assert_eq!(limits.is_decision(Meters::new(100.0)), Some(false));
        }
    }

    #[test]
    fn a_junction_the_new_answer_cannot_tell_is_the_one_known_before() {
        let answer_with = |other: Value| {
            let first = json!({"length": 0.2, "begin_heading": 90, "end_heading": 90,
                "use": "road", "end_node": {"intersecting_edges": other}});
            let (line, answer) = two_roads(&first, |along| along / 200.0);
            read_road_limits(answer.to_string().as_bytes(), &line).unwrap()
        };
        let before =
            answer_with(json!([{"begin_heading": 78, "driveability": "forward", "use": "road"}]));
        assert_eq!(before.decisions().len(), 1);

        let untold = answer_with(json!("damaged")).or_known_from(&before);
        assert_eq!(untold.decisions(), before.decisions());
        // Told to be closed now, so there is nothing left to decide.
        let closed = answer_with(json!([{"driveability": "none", "use": "road"}]));
        assert_eq!(closed.or_known_from(&before).decisions(), []);
    }

    #[test]
    fn junctions_are_kept_also_where_the_service_tells_no_surface() {
        let first = json!({"length": 0.2, "begin_heading": 90, "end_heading": 90,
            "use": "road", "end_node": {"intersecting_edges":
            [{"begin_heading": 78, "driveability": "forward", "use": "road"}]}});
        let (line, answer) = two_roads(&first, |along| along / 200.0);

        let limits = read_road_limits(answer.to_string().as_bytes(), &line).unwrap();
        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line).unwrap();

        assert!(!kept.surfaces_known());
        assert_eq!(limits.decisions().len(), 1);
        assert_eq!(kept.decisions(), limits.decisions());
        assert_eq!(kept.is_decision(Meters::new(50.0)), Some(false));
    }

    const TUNNEL: &str = r#"{"tunnel":true,"use":"road"}"#;

    #[test]
    fn a_long_tunnel_is_a_stretch_of_the_line_and_an_underpass_is_not() {
        let line = east(0.01);
        // Points come every 20 m: a tunnel from 200 to 600 m, an underpass from 800 to 900 m.
        let at = |index: usize| match index {
            10..=30 | 40..=45 => Some(1),
            _ => Some(0),
        };
        let limits = read(&line, &[SIGNED, TUNNEL], at);
        let inside = |along| limits.in_tunnel(Meters::new(along));
        assert!(!inside(150.0) && inside(400.0) && !inside(650.0) && !inside(850.0));

        let kept = RoadLimits::from_bytes(&limits.to_bytes(), &line).unwrap();
        assert!(kept.in_tunnel(Meters::new(400.0)) && !kept.in_tunnel(Meters::new(650.0)));
        assert!(kept.tunnels.is_some());
    }

    #[test]
    fn what_was_kept_before_tunnels_is_asked_about_again_and_a_damaged_one_is_refused() {
        let line = east(0.01);
        let limits = read(&line, &[TUNNEL], |_| Some(0));
        let kept = String::from_utf8(limits.to_bytes()).unwrap();
        let old: Vec<&str> = kept
            .lines()
            .filter(|row| !row.starts_with(KEPT_TUNNEL))
            .collect();
        let old = old.join("\n");
        let old = RoadLimits::from_bytes(old.as_bytes(), &line).unwrap();
        assert!(!old.is_whole() && !old.in_tunnel(Meters::new(400.0)));
        assert!(old.or_known_from(&limits).in_tunnel(Meters::new(400.0)));

        for row in ["v,600,200", "v,0,9000", "v,a,b"] {
            let damaged = format!("{kept}{row}\n");
            assert!(
                RoadLimits::from_bytes(damaged.as_bytes(), &line).is_err(),
                "{row}"
            );
        }
    }

    #[test]
    fn a_return_is_kept_and_what_was_kept_before_them_is_asked_about_again() {
        let line = east(0.005);
        let count = samples(&line).len();
        let points: Vec<Value> = (0..u32::try_from(count).unwrap())
            .map(|index| {
                let second = index >= 10;
                let share = if second { 0.5 } else { f64::from(index) * 0.1 };
                json!({"edge_index": u8::from(second), "distance_along_edge": share})
            })
            .collect();
        let ahead = json!([{"begin_heading": 90, "driveability": "forward", "use": "road"}]);
        let read_with = |others: Value, begin: Value| {
            let answer = json!({"matched_points": points, "edges": [
                {"length": 0.2, "begin_heading": 90, "end_heading": 90, "use": "road",
                 "end_node": {"intersecting_edges": others}},
                {"length": 0.356, "begin_heading": begin, "end_heading": 270, "use": "road"},
            ]});
            read_road_limits(answer.to_string().as_bytes(), &line).unwrap()
        };
        let read = |others: Value| read_with(others, json!(270));
        let limits = read(ahead.clone());
        // As the driver is told, which is what the return is found for.
        let told = |limits: &RoadLimits| {
            let route = Route::new(line.clone(), Vec::new()).unwrap();
            let told = route.with_road_facts(limits);
            let told = told.maneuvers().iter();
            told.map(|maneuver| (maneuver.at.get(), maneuver.modifier))
                .collect::<Vec<_>>()
        };
        let back_there = [(200.0, Some(Modifier::UTurn))];
        assert_eq!(told(&limits), back_there);

        let kept = String::from_utf8(limits.to_bytes()).unwrap();
        let back = RoadLimits::from_bytes(kept.as_bytes(), &line).unwrap();
        assert_eq!(back.returns, limits.returns);
        assert_eq!(told(&back), back_there);

        let old: Vec<&str> = kept
            .lines()
            .filter(|row| !row.starts_with(KEPT_RETURN))
            .collect();
        let old = RoadLimits::from_bytes(old.join("\n").as_bytes(), &line).unwrap();
        assert!(!old.is_whole() && told(&old).is_empty());
        assert_eq!(told(&old.or_known_from(&limits)), back_there);

        // A later answer that cannot read the junction does not lose it. One that reads it and
        // finds no other way on does.
        assert_eq!(
            told(&read(json!("damaged")).or_known_from(&limits)),
            back_there
        );
        let none = json!([{"driveability": "none", "use": "road"}]);
        let closed = read(none.clone());
        assert_eq!(told(&closed.or_known_from(&limits)), []);
        // The road taken back is not told: what was read of the road left still counts.
        let half = read_with(ahead, Value::Null);
        assert_eq!(told(&half.or_known_from(&limits)), back_there);
        let refused = read_with(none, Value::Null);
        assert_eq!(told(&refused.or_known_from(&limits)), []);

        for row in [
            "u,300,250,l",
            "u,100,120,l",
            "u,300,9000,l",
            "u,300,320,x",
            "u,300,320",
            "u,a,b,l",
        ] {
            let damaged = format!("{kept}{row}\n");
            assert!(
                RoadLimits::from_bytes(damaged.as_bytes(), &line).is_err(),
                "{row}"
            );
        }
    }

    #[test]
    fn what_was_kept_of_the_start_of_a_long_line_is_asked_about_again() {
        let line = east(2.0);
        let whole = RoadLimits {
            length: line.length(),
            signs: Some(RoadSigns::default()),
            roads: Some(DrivenRoads {
                problems: Vec::new(),
                runs: Vec::new(),
                one_ways_checked: true,
            }),
            ..read(&east(0.01), &[], |_| None)
        };
        let kept = String::from_utf8(whole.to_bytes()).unwrap();
        let far = Meters::new(200_000.0);

        let again = RoadLimits::from_bytes(kept.as_bytes(), &line).unwrap();
        assert!(again.is_whole());

        let old = kept.replacen(",all", "", 1);
        let again = RoadLimits::from_bytes(old.as_bytes(), &line).unwrap();
        assert!(!again.is_whole());
        assert_eq!(again.is_decision(far), None);
    }
}
