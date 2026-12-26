//! A route the driver planned point by point, kept inside the route file it makes. The track is
//! the line as it was solved, one segment for each leg, which any app can follow. Beside it a
//! route element holds the points, so the plan can be opened again and changed leg by leg.

use std::fmt::Write as _;

use dw_geo::{LatLng, Seconds};
use roxmltree::Node;

use crate::RouteError;
use crate::gpx::write_name;
use crate::line_notes::{Mark, line_notes, openable};
use crate::xml::{self, LocalName, elements, name_of, own_text, text_of};

/// Marks the route element of a file as the points of the plan its track was made from.
const PLAN_TYPE: &str = "dw-plan";
const PLAN_NAMESPACE: &str = "https://github.com/drawnway/drawnway/plan/1";

/// Thirty days: no leg takes longer.
const MAX_LEG_S: f64 = 30.0 * 24.0 * 3_600.0;

/// The most points of a plan.
pub const MAX_PLAN_POINTS: usize = 100;

/// A point of a plan.
#[derive(Debug, Clone, PartialEq)]
pub struct PlanPoint {
    pub position: LatLng,
    pub name: Option<String>,
    /// A place to halt at. Any other point only pulls the line its way.
    pub stop: bool,
}

/// How the line goes from one point to the next.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlanLegKind {
    /// Along the roads.
    Road,
    Straight,
    /// As the finger drew it.
    ByHand,
}

impl PlanLegKind {
    const fn written(self) -> &'static str {
        match self {
            Self::Road => "road",
            Self::Straight => "straight",
            Self::ByHand => "hand",
        }
    }

    fn read(text: &str) -> Option<Self> {
        [Self::Road, Self::Straight, Self::ByHand]
            .into_iter()
            .find(|kind| kind.written() == text)
    }
}

/// The line between two points of a plan, both included.
#[derive(Debug, Clone, PartialEq)]
pub struct PlanLeg {
    pub kind: PlanLegKind,
    /// No change to the plan may touch it.
    pub locked: bool,
    pub line: Vec<LatLng>,
    /// How long it takes to drive, where a route service told.
    pub time: Option<Seconds>,
}

impl PlannedRoute {
    /// How long the whole of it takes. Absent when that of any leg is not known: a part of the
    /// time would be read as all of it.
    #[must_use]
    pub fn time(&self) -> Option<Seconds> {
        let total = self
            .legs
            .iter()
            .map(|leg| leg.time.map(Seconds::get))
            .sum::<Option<f64>>()?;
        (total > 0.0).then(|| Seconds::new(total))
    }
}

/// A planned route: one leg less than points.
#[derive(Debug, Clone, PartialEq)]
pub struct PlannedRoute {
    pub name: Option<String>,
    pub points: Vec<PlanPoint>,
    pub legs: Vec<PlanLeg>,
}

/// The file of a planned route. The notes written on the route in `before`, the file it was
/// opened from, are kept.
///
/// # Errors
/// [`RouteError::NoLine`] when the legs do not fit the points, [`RouteError::TooLarge`] when
/// the file could not be opened again.
pub fn planned_gpx(plan: &PlannedRoute, before: Option<&[u8]>) -> Result<String, RouteError> {
    let fits = (2..=MAX_PLAN_POINTS).contains(&plan.points.len())
        && plan.legs.len() + 1 == plan.points.len()
        && plan.legs.iter().all(|leg| leg.line.len() >= 2);
    if !fits {
        return Err(RouteError::NoLine);
    }
    let mut out = format!(
        "{}\n<gpx version=\"1.1\" creator=\"Drawnway\" \
         xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:dw=\"{PLAN_NAMESPACE}\">\n",
        r#"<?xml version="1.0" encoding="UTF-8"?>"#
    );
    write_waypoints(&mut out, plan, before);
    write_points(&mut out, plan);
    write_track(&mut out, plan);
    out.push_str("</gpx>\n");
    openable(out)
}

// Writing to a `String` cannot fail, so the results of the three below carry nothing.

/// The stops between the two ends, told of on the way, and the notes of the driver.
fn write_waypoints(out: &mut String, plan: &PlannedRoute, before: Option<&[u8]>) {
    let last = plan.points.len() - 1;
    let stops = plan
        .points
        .iter()
        .enumerate()
        .filter(|(index, point)| point.stop && *index > 0 && *index < last)
        .map(|(_, point)| (point.position, point.name.as_deref(), Mark::Stop));
    let notes = before.map(line_notes).unwrap_or_default();
    let notes = notes.iter().map(|note| {
        (
            note.position,
            Some(note.text.as_str()),
            Mark::Note {
                voice: note.voice.clone(),
                along: note.along,
            },
        )
    });
    for (position, name, mark) in stops.chain(notes) {
        write_position(out, "wpt", position);
        write_name(out, name);
        mark.write(out);
        out.push_str("</wpt>\n");
    }
}

fn write_points(out: &mut String, plan: &PlannedRoute) {
    out.push_str("<rte>");
    write_name(out, plan.name.as_deref());
    let _ = writeln!(out, "<type>{PLAN_TYPE}</type>");
    for (index, point) in plan.points.iter().enumerate() {
        write_position(out, "rtept", point.position);
        write_name(out, point.name.as_deref());
        let kind = if point.stop { "stop" } else { "shaping" };
        let _ = write!(out, "<type>{kind}</type>");
        if let Some(leg) = plan.legs.get(index) {
            let _ = write!(
                out,
                r#"<extensions><dw:leg kind="{}" locked="{}""#,
                leg.kind.written(),
                leg.locked
            );
            if let Some(time) = leg.time {
                let _ = write!(out, r#" seconds="{:.0}""#, time.get());
            }
            out.push_str("/></extensions>");
        }
        out.push_str("</rtept>\n");
    }
    out.push_str("</rte>\n");
}

fn write_track(out: &mut String, plan: &PlannedRoute) {
    out.push_str("<trk>");
    write_name(out, plan.name.as_deref());
    for leg in &plan.legs {
        out.push_str("<trkseg>\n");
        for point in &leg.line {
            write_position(out, "trkpt", *point);
            out.push_str("</trkpt>\n");
        }
        out.push_str("</trkseg>\n");
    }
    out.push_str("</trk>\n");
}

fn write_position(out: &mut String, element: &str, at: LatLng) {
    let _ = write!(
        out,
        r#"<{element} lat="{:.7}" lon="{:.7}">"#,
        at.lat(),
        at.lng()
    );
}

/// Whether a route element holds the points of a plan, which are not a line to follow.
pub(crate) fn is_plan(route: Node<'_, '_>) -> bool {
    elements(route).any(|child| child.has_tag_name_local("type") && own_text(child) == PLAN_TYPE)
}

/// The plan a route file was made from. `None` for a file with no plan, or whose plan no
/// longer tells how its line was made: that one is followed as any other line.
#[must_use]
pub fn planned_route(bytes: &[u8]) -> Option<PlannedRoute> {
    let mark = PLAN_TYPE.as_bytes();
    if !bytes.windows(mark.len()).any(|window| window == mark) {
        return None;
    }
    xml::with_document(bytes, |document| Ok(read(document.root_element())))
        .ok()
        .flatten()
}

fn read(root: Node<'_, '_>) -> Option<PlannedRoute> {
    let route = elements(root).find(|node| node.has_tag_name_local("rte") && is_plan(*node))?;
    let track = elements(root).find(|node| node.has_tag_name_local("trk"))?;
    let nodes: Vec<Node<'_, '_>> = elements(route)
        .filter(|node| node.has_tag_name_local("rtept"))
        .take(MAX_PLAN_POINTS + 1)
        .collect();
    let lines = elements(track)
        .filter(|node| node.has_tag_name_local("trkseg"))
        .take(MAX_PLAN_POINTS)
        .map(|segment| elements(segment).map(position).collect())
        .collect::<Option<Vec<Vec<LatLng>>>>()?;
    if !(2..=MAX_PLAN_POINTS).contains(&nodes.len())
        || lines.len() + 1 != nodes.len()
        || lines.iter().any(|line| line.len() < 2)
    {
        return None;
    }
    let legs = nodes
        .iter()
        .zip(lines)
        .map(|(node, line)| {
            let leg = node
                .descendants()
                .find(|child| child.has_tag_name_local("leg"))?;
            Some(PlanLeg {
                kind: PlanLegKind::read(leg.attribute("kind")?)?,
                locked: leg.attribute("locked") == Some("true"),
                line,
                time: leg.attribute("seconds").and_then(seconds),
            })
        })
        .collect::<Option<Vec<_>>>()?;
    let points = nodes
        .iter()
        .map(|node| {
            Some(PlanPoint {
                position: position(*node)?,
                name: name_of(*node),
                stop: text_of(*node, "type").as_deref() == Some("stop"),
            })
        })
        .collect::<Option<Vec<_>>>()?;
    Some(PlannedRoute {
        name: name_of(track),
        points,
        legs,
    })
}

/// A time to drive as a file writes it. The file may come from anyone.
fn seconds(text: &str) -> Option<Seconds> {
    let time = text.trim().parse::<f64>().ok()?;
    (time.is_finite() && (0.0..=MAX_LEG_S).contains(&time)).then(|| Seconds::new(time))
}

fn position(node: Node<'_, '_>) -> Option<LatLng> {
    let degrees = |name| node.attribute(name)?.trim().parse::<f64>().ok();
    LatLng::new(degrees("lat")?, degrees("lon")?).ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DrawnFile, route_stops, tracks, with_line_note};

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn point(position: LatLng, name: Option<&str>, stop: bool) -> PlanPoint {
        PlanPoint {
            position,
            name: name.map(str::to_owned),
            stop,
        }
    }

    fn plan() -> PlannedRoute {
        let (start, middle, end) = (at(0.0, 0.0), at(0.0, 0.01), at(0.01, 0.01));
        PlannedRoute {
            name: Some("Coast & hills".to_owned()),
            points: vec![
                point(start, None, true),
                point(middle, Some("Lunch <here>"), true),
                point(end, None, false),
            ],
            legs: vec![
                PlanLeg {
                    kind: PlanLegKind::Road,
                    locked: true,
                    line: vec![start, at(0.001, 0.005), middle],
                    time: Some(Seconds::new(90.0)),
                },
                PlanLeg {
                    kind: PlanLegKind::ByHand,
                    locked: false,
                    line: vec![middle, end],
                    time: None,
                },
            ],
        }
    }

    #[test]
    fn the_time_is_told_only_when_that_of_every_leg_is_known() {
        let mut timed = plan();
        assert_eq!(timed.time(), None);
        timed.legs[1].time = Some(Seconds::new(30.0));
        let file = planned_gpx(&timed, None).unwrap();
        let read = |file: &str| planned_route(file.as_bytes()).unwrap().time();
        assert_eq!(read(&file), Some(Seconds::new(120.0)));
        // Of a file from anyone, a time that cannot be is none.
        for wrong in ["-5", "NaN", "inf", "9e99", "soon"] {
            let changed = file.replace(r#"seconds="90""#, &format!(r#"seconds="{wrong}""#));
            assert_ne!(changed, file);
            assert_eq!(read(&changed), None, "{wrong}");
        }
    }

    #[test]
    fn a_plan_opens_again_as_it_was_and_is_written_the_same() {
        let file = planned_gpx(&plan(), None).unwrap();
        let opened = planned_route(file.as_bytes()).unwrap();
        assert_eq!(opened, plan());
        assert_eq!(planned_gpx(&opened, Some(file.as_bytes())).unwrap(), file);
    }

    #[test]
    fn the_file_is_one_line_to_follow_with_its_stop() {
        let file = planned_gpx(&plan(), None).unwrap();
        let read = DrawnFile::from_bytes(file.as_bytes()).unwrap();
        assert_eq!(tracks(&read), [], "the points are not a second line");
        assert_eq!(read.lines[0].line.points().len(), 4);
        assert_eq!(read.lines[0].name.as_deref(), Some("Coast & hills"));
        assert_eq!(route_stops(file.as_bytes()).len(), 1);
    }

    #[test]
    fn a_note_on_the_route_stays_when_the_plan_is_saved_again() {
        let file = planned_gpx(&plan(), None).unwrap();
        let noted = with_line_note(file.as_bytes(), at(0.0, 0.01), "Slow down", None, None)
            .unwrap()
            .unwrap();
        let opened = planned_route(noted.as_bytes()).unwrap();
        let saved = planned_gpx(&opened, Some(noted.as_bytes())).unwrap();
        let kept = line_notes(saved.as_bytes());
        assert_eq!(kept.len(), 1);
        assert_eq!(kept[0].text, "Slow down");
    }

    #[test]
    fn a_plan_that_does_not_match_its_line_is_only_a_line() {
        let file = planned_gpx(&plan(), None).unwrap();
        let joined = file.replacen("</trkseg>\n<trkseg>\n", "", 1);
        assert_eq!(planned_route(joined.as_bytes()), None);
        assert!(DrawnFile::from_bytes(joined.as_bytes()).is_ok());
        let unknown = file.replace(r#"kind="hand""#, r#"kind="boat""#);
        assert_eq!(planned_route(unknown.as_bytes()), None);
        let nowhere = file.replacen(r#"<rtept lat="0.0000000""#, r#"<rtept lat="95""#, 1);
        assert_eq!(planned_route(nowhere.as_bytes()), None);
        assert_eq!(planned_route(b"dw-plan, but no file"), None);
    }

    #[test]
    fn legs_that_do_not_fit_the_points_are_not_written() {
        let mut short = plan();
        short.legs.pop();
        assert!(matches!(planned_gpx(&short, None), Err(RouteError::NoLine)));
        let mut empty = plan();
        empty.legs[0].line.truncate(1);
        assert!(matches!(planned_gpx(&empty, None), Err(RouteError::NoLine)));
    }
}
