//! The speed limits along a route, as stretches of its line: the limit the map has for each
//! road, or an estimate from the default of the country where it has none.
//!
//! The service matches points taken along the line to its roads, in one request:
//! <https://valhalla.github.io/valhalla/api/map-matching/api-reference/>

use std::fmt::Write as _;

use dw_geo::{Meters, Polyline};
use serde_json::Value;

use crate::check::{ACCURACY_M, MAX_CHECK_M, MAX_EDGES, OFF_M, SPACING_M, request_shape, samples};
use crate::xml::check_size;
use crate::{RoadContext, RouteError, SpeedLimitSource, default_limit};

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
/// The first field of the kept form. It changes when the form does.
const KEPT_FORM: &str = "dwlimits1";
/// How far the length of the line may be from the one the limits were kept for.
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
    /// The length of the line they are of.
    length: Meters,
}

/// The body of the one request that asks for the limits along the line. A line longer than
/// the service takes is asked about as far as that.
#[must_use]
pub fn road_limits_request(line: &Polyline) -> String {
    let mut body = request_shape(line);
    // Writing to a `String` cannot fail. Kilometers make the service answer limits in km/h.
    let _ = write!(
        body,
        concat!(
            r#","costing":"auto","costing_options":{{"auto":{{"ignore_oneways":true}}}},"#,
            r#""shape_match":"map_snap","units":"kilometers","#,
            r#""trace_options":{{"search_radius":{radius},"gps_accuracy":{accuracy}}},"#,
            r#""filters":{{"action":"include","attributes":["edge.speed_limit","edge.road_class","#,
            r#""edge.density","edge.use","node.admin_index","admin.country_code","matched.type","#,
            r#""matched.edge_index","matched.distance_from_trace_point"]}}}}"#,
        ),
        radius = OFF_M,
        accuracy = ACCURACY_M,
    );
    body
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

/// The limit at one point of the line.
fn limit_at(point: &Value, edges: &[Option<Limit>]) -> Option<Limit> {
    let far = point
        .get("distance_from_trace_point")
        .and_then(Value::as_f64)
        .is_some_and(|away| away > OFF_M);
    if far || point.get("type").and_then(Value::as_str) == Some("unmatched") {
        return None;
    }
    let index = point.get("edge_index").and_then(Value::as_u64)?;
    *edges.get(usize::try_from(index).ok()?)?
}

/// Joins a stretch to the one before it when they say the same and are close.
fn push_joined(stretches: &mut Vec<LimitStretch>, next: LimitStretch) {
    match stretches.last_mut() {
        Some(last)
            if (last.kph, last.source) == (next.kph, next.source)
                && next.from.get() - last.to.get() <= MERGE_GAP_M =>
        {
            last.to = next.to;
        }
        _ => stretches.push(next),
    }
}

/// The stretches of the limits found at the points `along` the line.
fn stretches_of(points: impl Iterator<Item = (f64, Option<Limit>)>, end: f64) -> Vec<LimitStretch> {
    let mut runs: Vec<LimitStretch> = Vec::new();
    for (along, limit) in points {
        let Some((kph, source)) = limit else {
            continue;
        };
        // Each point stands for the line half a step to either side of it.
        let from = Meters::new((along - SPACING_M / 2.0).max(0.0));
        let to = Meters::new((along + SPACING_M / 2.0).min(end));
        match runs.last_mut() {
            Some(run)
                if (run.kph, run.source) == (kph, source)
                    && from.get() - run.to.get() < SPACING_M / 2.0 =>
            {
                run.to = to;
            }
            _ => runs.push(LimitStretch {
                from,
                to,
                kph,
                source,
            }),
        }
    }
    // Joined before the short ones go: a road matched at every other point is many short runs
    // of one limit, and is one long stretch.
    let mut joined = Vec::new();
    for run in runs {
        push_joined(&mut joined, run);
    }
    let mut stretches = Vec::new();
    for run in joined {
        if run.to.get() - run.from.get() >= MIN_STRETCH_M {
            push_joined(&mut stretches, run);
        }
    }
    stretches.truncate(MAX_STRETCHES);
    stretches
}

/// Reads the answer to [`road_limits_request`] for the same line.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not the answer
/// for this line, and [`RouteError::TooLarge`] or [`RouteError::TooComplex`] for an answer too
/// big to be one.
pub fn read_road_limits(answer: &[u8], line: &Polyline) -> Result<RoadLimits, RouteError> {
    check_size(answer)?;
    let answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    let list = |key: &str| answer.get(key).and_then(Value::as_array);
    let edges = list("edges").ok_or(RouteError::UnknownFormat)?;
    if edges.len() > MAX_EDGES {
        return Err(RouteError::TooComplex { limit: MAX_EDGES });
    }
    let admins = list("admins").map_or(&[][..], Vec::as_slice);
    let edges: Vec<Option<Limit>> = edges.iter().map(|edge| limit_of(edge, admins)).collect();
    let matched = list("matched_points").ok_or(RouteError::UnknownFormat)?;
    let along = samples(line);
    if matched.len() != along.len() {
        return Err(RouteError::UnknownFormat);
    }
    let points = along
        .into_iter()
        .zip(matched)
        .map(|(along, point)| (along, limit_at(point, &edges)));
    Ok(RoadLimits {
        stretches: stretches_of(points, line.length().get().min(MAX_CHECK_M)),
        length: line.length(),
    })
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

impl RoadLimits {
    /// In route order.
    #[must_use]
    pub fn stretches(&self) -> &[LimitStretch] {
        &self.stretches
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
        let mut text = format!("{KEPT_FORM},{:.0}\n", self.length.get());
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
        let length = rows
            .next()
            .and_then(|header| header.strip_prefix(KEPT_FORM)?.strip_prefix(','))
            .and_then(|length| length.parse::<f64>().ok())
            .filter(|length| (length - line.length().get()).abs() <= SAME_LENGTH_M)
            .ok_or(RouteError::UnknownFormat)?;
        let mut stretches: Vec<LimitStretch> = Vec::new();
        for row in rows {
            let previous_end = stretches.last().map_or(0.0, |last| last.to.get());
            let stretch = kept_stretch(row)
                .filter(|_| stretches.len() < MAX_STRETCHES)
                .filter(|stretch| {
                    stretch.from.get() >= previous_end
                        && stretch.to.get() > stretch.from.get()
                        && stretch.to.get() <= length + SAME_LENGTH_M
                })
                .ok_or(RouteError::UnknownFormat)?;
            stretches.push(stretch);
        }
        Ok(Self {
            stretches,
            length: line.length(),
        })
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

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
        let body: Value = serde_json::from_str(&road_limits_request(&east(0.001))).unwrap();

        assert_eq!(body["shape"].as_array().unwrap().len(), 7);
        assert_eq!(body["units"], "kilometers");
        let asked = body["filters"]["attributes"].as_array().unwrap();
        assert!(asked.iter().any(|name| name == "admin.country_code"));
        assert!(asked.iter().any(|name| name == "node.admin_index"));
    }
}
