//! The holes, bumps and cameras the driver marked. The map knows none of them, so they are
//! matched against where the vehicle is and the way it goes, with a route or with none.

use dw_geo::{Bearing, Kph, LatLng, Meters};
use dw_voice::{Prompt, Status, Units, Verbosity, alert_prompt, camera_prompt};

use crate::alerts::{CameraRule, HazardKind, PASSED_M, WARN_RANGE_M, WARN_SECONDS};

/// The most marks held. More are dropped.
const MAX_OWN_ALERTS: usize = 2_000;
/// A mark is told of only to a vehicle that goes within this of the course it was made on.
const SAME_WAY_DEG: f64 = 60.0;
/// A mark farther than this to the side of the way ahead is on another street. A little wider
/// than for the map's points: a phone placed this one, with its error.
const SIDE_M: f64 = 20.0;
/// A mark this close ahead is being passed, not coming.
const BEHIND_M: f64 = 5.0;
/// Marks of one kind closer than this are one place marked twice.
const SAME_MARK_M: f64 = 25.0;
/// A mark that appears this close to the vehicle was just made here: nothing is said of it.
const JUST_MADE_M: f64 = 60.0;
/// A mark left behind by this much is forgotten, so that the next pass tells of it again.
const FORGET_BEHIND_M: f64 = 300.0;
/// Forgotten this far away whichever way the vehicle heads.
const FORGET_FAR_M: f64 = 2_500.0;
/// Under the meters of a degree of latitude, so a band in degrees is never too narrow.
const METERS_PER_DEGREE: f64 = 111_000.0;

/// What the driver marked.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum OwnAlertKind {
    Hole,
    Bump,
    Camera,
}

/// One mark of the driver's.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct OwnAlert {
    pub id: u64,
    pub kind: OwnAlertKind,
    pub position: LatLng,
    /// The way the vehicle went when it was marked.
    pub course: Bearing,
}

/// The mark coming up, for the screen.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct OwnAlertAhead {
    /// Which mark it is, as another of the same kind may take its place at once.
    pub id: u64,
    pub kind: OwnAlertKind,
    pub distance: Meters,
}

/// The driver's marks, and which of them they were told of on this pass.
#[derive(Debug, Default)]
pub(crate) struct OwnAlerts {
    /// By latitude, so that only the band around the vehicle is looked at.
    points: Vec<OwnAlert>,
    told: Vec<OwnAlert>,
    shown: Option<OwnAlert>,
    /// The voice refused the sentence for the mark shown, so it is asked again.
    owed: bool,
    last: Option<LatLng>,
}

impl OwnAlerts {
    /// Replaces the marks. What was told of stays told of.
    pub(crate) fn set(&mut self, mut points: Vec<OwnAlert>) {
        points.truncate(MAX_OWN_ALERTS);
        points.sort_by(|a, b| a.position.lat().total_cmp(&b.position.lat()));
        let mut before: Vec<u64> = self.points.iter().map(|point| point.id).collect();
        before.sort_unstable();
        let mut kept: Vec<u64> = points.iter().map(|point| point.id).collect();
        kept.sort_unstable();
        self.told
            .retain(|told| kept.binary_search(&told.id).is_ok());
        self.shown = self
            .shown
            .filter(|shown| kept.binary_search(&shown.id).is_ok());
        if let Some(here) = self.last {
            let just_made = points.iter().filter(|point| {
                before.binary_search(&point.id).is_err()
                    && here.distance_to(point.position).get() <= JUST_MADE_M
            });
            self.told.extend(just_made.copied());
        }
        self.points = points;
    }

    /// A trip begins: nothing has been told of on it.
    pub(crate) fn restart(&mut self) {
        self.told.clear();
        self.shown = None;
        self.owed = false;
        self.last = None;
    }

    /// Moves on to where the vehicle is. The mark to tell of now, once for each pass.
    pub(crate) fn advance(
        &mut self,
        position: LatLng,
        course: Bearing,
        speed: Kph,
        rule: CameraRule,
    ) -> Option<OwnAlertAhead> {
        self.last = Some(position);
        self.told.retain(|told| {
            let (distance, along, _) = offset(position, course, told.position);
            let left_behind = along < -PASSED_M && distance > FORGET_BEHIND_M;
            !left_behind && distance <= FORGET_FAR_M
        });
        self.shown = self.shown.filter(|shown| {
            let (distance, along, _) = offset(position, course, shown.position);
            along > -PASSED_M && distance <= WARN_RANGE_M.1
        });

        let band = WARN_RANGE_M.1 / METERS_PER_DEGREE;
        let from = self
            .points
            .partition_point(|point| point.position.lat() < position.lat() - band);
        let (next, distance) = self
            .points
            .get(from..)
            .unwrap_or_default()
            .iter()
            .take_while(|point| point.position.lat() <= position.lat() + band)
            .filter(|point| point.kind != OwnAlertKind::Camera || rule == CameraRule::Exact)
            .filter(|point| point.course.difference(course) <= SAME_WAY_DEG)
            .filter(|point| self.told.iter().all(|told| told.id != point.id))
            .filter_map(|point| {
                let (distance, along, side) = offset(position, course, point.position);
                let near =
                    along > BEHIND_M && side <= SIDE_M && distance <= notice(point.kind, speed);
                near.then_some((*point, distance))
            })
            .min_by(|a, b| a.1.total_cmp(&b.1))?;
        let twice = self.told.iter().any(|told| {
            told.kind == next.kind
                && told.course.difference(course) <= SAME_WAY_DEG
                && told.position.distance_to(next.position).get() <= SAME_MARK_M
        });
        self.told.push(next);
        if twice {
            return None;
        }
        self.shown = Some(next);
        Some(OwnAlertAhead {
            id: next.id,
            kind: next.kind,
            distance: Meters::new(distance),
        })
    }

    /// The mark whose sentence the voice refused, while it is still ahead.
    pub(crate) fn owed(&self, position: LatLng, course: Bearing) -> Option<OwnAlertAhead> {
        let shown = self.shown.filter(|_| self.owed)?;
        let (distance, along, _) = offset(position, course, shown.position);
        (along > 0.0).then_some(OwnAlertAhead {
            id: shown.id,
            kind: shown.kind,
            distance: Meters::new(distance),
        })
    }

    /// Whether the voice took the sentence for the mark shown.
    pub(crate) fn answered(&mut self, taken: bool) {
        self.owed = !taken;
    }

    /// The mark told of and not yet passed.
    pub(crate) fn ahead(&self) -> Option<OwnAlertAhead> {
        let (shown, here) = self.shown.zip(self.last)?;
        Some(OwnAlertAhead {
            id: shown.id,
            kind: shown.kind,
            distance: here.distance_to(shown.position),
        })
    }
}

/// The sentence for a mark coming up.
pub(crate) fn own_prompt(
    ahead: OwnAlertAhead,
    verbosity: Verbosity,
    units: Units,
) -> Option<Prompt> {
    match ahead.kind {
        OwnAlertKind::Hole => alert_prompt(Status::HoleAhead, verbosity),
        OwnAlertKind::Bump => alert_prompt(Status::SpeedBump, verbosity),
        OwnAlertKind::Camera => camera_prompt(Some(ahead.distance), verbosity, units),
    }
}

/// The same notice as for the map's bumps and cameras.
fn notice(kind: OwnAlertKind, speed: Kph) -> f64 {
    match kind {
        OwnAlertKind::Hole | OwnAlertKind::Bump => HazardKind::SpeedBump.warn_distance(speed),
        OwnAlertKind::Camera => {
            let (least, most) = WARN_RANGE_M;
            (speed.meters_per_second() * WARN_SECONDS).clamp(least, most)
        }
    }
}

/// How far `to` is, how much of that is ahead and how much to the side, in meters.
fn offset(from: LatLng, course: Bearing, to: LatLng) -> (f64, f64, f64) {
    let distance = from.distance_to(to).get();
    let turn = (from.bearing_to(to).degrees() - course.degrees()).to_radians();
    (
        distance,
        distance * turn.cos(),
        (distance * turn.sin()).abs(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    const SPEED: Kph = Kph::ZERO;
    const EAST: f64 = 90.0;

    /// Meters east of a point of Avenida Paulista.
    fn at(east: f64) -> LatLng {
        LatLng::new(-23.5614, -46.6559)
            .unwrap()
            .destination(Bearing::new(EAST), Meters::new(east))
    }

    fn mark(id: u64, kind: OwnAlertKind, east: f64) -> OwnAlert {
        OwnAlert {
            id,
            kind,
            position: at(east),
            course: Bearing::new(EAST),
        }
    }

    fn with(points: Vec<OwnAlert>) -> OwnAlerts {
        let mut own = OwnAlerts::default();
        own.set(points);
        own
    }

    /// Drives from `from` to `to` meters east and answers with what was told.
    fn drive(own: &mut OwnAlerts, from: f64, to: f64, rule: CameraRule) -> Vec<OwnAlertKind> {
        let course = Bearing::new(if to >= from { EAST } else { EAST + 180.0 });
        let steps = (0_u16..)
            .map(|step| f64::from(step) * 10.0)
            .take_while(|step| *step <= (to - from).abs());
        steps
            .filter_map(|step| {
                let east = from + (to - from).signum() * step;
                own.advance(at(east), course, SPEED, rule)
            })
            .map(|told| told.kind)
            .collect()
    }

    #[test]
    fn a_mark_is_told_once_to_a_vehicle_going_the_same_way() {
        let mut own = with(vec![mark(1, OwnAlertKind::Hole, 500.0)]);
        let told = drive(&mut own, 0.0, 480.0, CameraRule::Exact);
        assert_eq!(told, [OwnAlertKind::Hole]);
        assert!(own.ahead().is_some());
    }

    #[test]
    fn a_mark_that_takes_the_place_of_one_like_it_is_told_apart() {
        let kind = OwnAlertKind::Camera;
        let mut own = with(vec![mark(1, kind, 500.0), mark(2, kind, 530.0)]);
        let mut shown = Vec::new();
        for east in (0_u16..55).map(|step| f64::from(step) * 10.0) {
            own.advance(at(east), Bearing::new(EAST), SPEED, CameraRule::Exact);
            shown.extend(own.ahead().map(|ahead| ahead.id));
        }
        shown.dedup();
        assert_eq!(shown, [1, 2]);
    }

    #[test]
    fn a_mark_is_not_told_the_other_way() {
        let mut own = with(vec![mark(1, OwnAlertKind::Bump, 500.0)]);
        assert_eq!(drive(&mut own, 900.0, 0.0, CameraRule::Exact), []);
    }

    #[test]
    fn a_mark_is_told_again_on_the_next_pass() {
        let mut own = with(vec![mark(1, OwnAlertKind::Hole, 500.0)]);
        assert_eq!(drive(&mut own, 0.0, 900.0, CameraRule::Exact).len(), 1);
        assert_eq!(drive(&mut own, 0.0, 480.0, CameraRule::Exact).len(), 1);
    }

    #[test]
    fn an_own_camera_is_not_told_where_the_law_forbids_or_allows_only_a_stretch() {
        for rule in [CameraRule::Silent, CameraRule::Zone] {
            let mut own = with(vec![mark(1, OwnAlertKind::Camera, 500.0)]);
            assert_eq!(drive(&mut own, 0.0, 480.0, rule), []);
        }
        let mut own = with(vec![mark(1, OwnAlertKind::Camera, 500.0)]);
        assert_eq!(drive(&mut own, 0.0, 480.0, CameraRule::Exact).len(), 1);
    }

    #[test]
    fn a_mark_made_where_the_vehicle_is_is_not_told_at_once() {
        let mut own = OwnAlerts::default();
        assert_eq!(drive(&mut own, 0.0, 100.0, CameraRule::Exact), []);
        own.set(vec![mark(1, OwnAlertKind::Hole, 130.0)]);
        assert_eq!(drive(&mut own, 100.0, 200.0, CameraRule::Exact), []);
    }

    #[test]
    fn marks_past_the_most_held_are_dropped() {
        let many = (0..2_100).map(|id| mark(id, OwnAlertKind::Hole, 500.0));
        assert_eq!(with(many.collect()).points.len(), MAX_OWN_ALERTS);
    }
}
