//! The notices of the drive the driver closed. One stays closed for as long as it is of the
//! same thing: the next camera, bump or toll is shown as any other.

use dw_geo::Meters;

use crate::alerts::{CameraKind, HazardKind};
use crate::view::DriveView;

/// What is this much farther than the closed notice came is another one. The position's error
/// and the last meters past a point are why it is not zero.
const ANOTHER_M: f64 = 30.0;
/// The low sun comes and goes with the bends of a road: it is the same sun until it has been
/// gone this long.
const SAME_SUN_MS: u64 = 60_000;

/// A notice of the drive that can be closed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Notice {
    Camera,
    /// A bump, a level crossing or a rough stretch.
    Hazard,
    /// The average speed zone the vehicle is in.
    AverageZone,
    LowEmission,
    School,
    Carpool,
    LowSun,
    Toll,
}

/// What a notice is of, as far as tells it from another of its place on the screen.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Subject {
    Camera(CameraKind, bool),
    Hazard(HazardKind),
    Only,
}

fn shown(view: &DriveView, notice: Notice) -> Option<(Subject, Option<f64>)> {
    match notice {
        Notice::Camera => view.camera.map(|camera| {
            let subject = Subject::Camera(camera.kind, camera.near);
            (subject, camera.distance.map(Meters::get))
        }),
        Notice::Hazard => view
            .hazard
            .map(|hazard| (Subject::Hazard(hazard.kind), Some(hazard.distance.get()))),
        Notice::AverageZone => view.zone.map(|_| (Subject::Only, None)),
        Notice::LowEmission => view
            .low_emission
            .as_ref()
            .map(|zone| (Subject::Only, Some(zone.distance.get()))),
        Notice::School => view
            .school
            .map(|distance| (Subject::Only, Some(distance.get()))),
        Notice::Carpool => view.carpool.map(|_| (Subject::Only, None)),
        Notice::LowSun => view.sun_glare.then_some((Subject::Only, None)),
        Notice::Toll => view
            .toll
            .as_ref()
            .map(|toll| (Subject::Only, Some(toll.distance.get()))),
    }
}

#[derive(Debug, Clone, Copy)]
struct Record {
    notice: Notice,
    subject: Subject,
    /// The nearest it came.
    closest: Option<f64>,
    seen_ms: u64,
}

impl Record {
    fn is_of(&self, subject: Subject, distance: Option<f64>) -> bool {
        let farther = distance
            .zip(self.closest)
            .is_some_and(|(now, closest)| now > closest + ANOTHER_M);
        subject == self.subject && !farther
    }
}

/// At most one record for each notice.
#[derive(Debug, Default)]
pub(crate) struct Closed(Vec<Record>);

impl Closed {
    pub(crate) fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    /// Closes what `notice` shows in `view`. Nothing when it shows nothing.
    pub(crate) fn close(&mut self, notice: Notice, view: &DriveView, now_ms: u64) {
        let Some((subject, closest)) = shown(view, notice) else {
            return;
        };
        self.0.retain(|record| record.notice != notice);
        self.0.push(Record {
            notice,
            subject,
            closest,
            seen_ms: now_ms,
        });
    }

    /// Shows `notice` again: what it is of now is another thing.
    pub(crate) fn forget(&mut self, notice: Notice) {
        self.0.retain(|record| record.notice != notice);
    }

    /// Forgets what is over, by what the drive shows now with nothing left out.
    pub(crate) fn follow(&mut self, view: &DriveView, now_ms: u64) {
        self.0.retain_mut(|record| {
            let Some((subject, distance)) = shown(view, record.notice) else {
                // Off the route nothing is told, which says nothing of what was passed.
                let gone_ms = now_ms.saturating_sub(record.seen_ms);
                return view.off_route
                    || (record.notice == Notice::LowSun && gone_ms < SAME_SUN_MS);
            };
            if !record.is_of(subject, distance) {
                return false;
            }
            record.closest = distance
                .zip(record.closest)
                .map(|(now, closest)| now.min(closest));
            record.seen_ms = now_ms;
            true
        });
    }

    /// Leaves the closed notices out of `view`.
    pub(crate) fn hide(&self, view: &mut DriveView) {
        for record in &self.0 {
            let same = shown(view, record.notice)
                .is_some_and(|(subject, distance)| record.is_of(subject, distance));
            if !same {
                continue;
            }
            match record.notice {
                Notice::Camera => view.camera = None,
                Notice::Hazard => view.hazard = None,
                Notice::AverageZone => view.zone = None,
                Notice::LowEmission => view.low_emission = None,
                Notice::School => view.school = None,
                Notice::Carpool => view.carpool = None,
                Notice::LowSun => view.sun_glare = false,
                Notice::Toll => view.toll = None,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::{Bearing, Kph, LatLng};

    use super::*;
    use crate::alerts::HazardAhead;
    use crate::assist::TollAhead;

    fn view(bump_m: Option<f64>, sun_glare: bool) -> DriveView {
        DriveView {
            position: LatLng::new(48.0, 2.0).unwrap(),
            bearing: Bearing::new(0.0),
            speed: Kph::ZERO,
            remaining: Meters::ZERO,
            time_left: None,
            next: None,
            off_route: false,
            off_route_by: None,
            speeding: false,
            stops_left: 0,
            confident: true,
            turn_toward: None,
            camera: None,
            hazard: bump_m.map(|meters| HazardAhead {
                kind: HazardKind::SpeedBump,
                distance: Meters::new(meters),
                length: None,
            }),
            zone: None,
            road_limit: None,
            low_emission: None,
            school: None,
            toll: None,
            carpool: None,
            sun_glare,
            in_tunnel: false,
            sign_style: None,
            ahead: None,
        }
    }

    fn still_shown(closed: &mut Closed, mut now: DriveView, at_ms: u64) -> DriveView {
        closed.follow(&now, at_ms);
        closed.hide(&mut now);
        now
    }

    #[test]
    fn a_closed_notice_stays_closed_until_it_is_of_the_next_point() {
        let mut closed = Closed::default();
        closed.close(Notice::Hazard, &view(Some(150.0), false), 0);

        for (second, meters) in [120.0, 40.0, 2.0, 15.0].into_iter().enumerate() {
            let at_ms = 1_000 * u64::try_from(second).unwrap();
            let shown = still_shown(&mut closed, view(Some(meters), false), at_ms);
            assert_eq!(shown.hazard, None, "{meters}");
        }
        let next = still_shown(&mut closed, view(Some(180.0), false), 10_000);
        assert!(next.hazard.is_some());
        assert!(closed.is_empty());
    }

    #[test]
    fn a_closed_toll_stays_closed_on_the_way_to_it_and_the_next_one_is_shown() {
        let toll = |along: f64, meters: f64| DriveView {
            toll: Some(TollAhead {
                along: Meters::new(along),
                distance: Meters::new(meters),
                price: None,
                as_of: None,
                own: false,
            }),
            ..view(None, false)
        };
        let mut closed = Closed::default();
        assert!(
            still_shown(&mut closed, toll(2_000.0, 400.0), 0)
                .toll
                .is_some()
        );
        closed.close(Notice::Toll, &toll(2_000.0, 400.0), 0);

        for meters in [380.0, 10.0] {
            let now = still_shown(&mut closed, toll(2_000.0, meters), 1_000);
            assert_eq!(now.toll, None, "{meters}");
        }
        // Nothing was seen between the two.
        let next = still_shown(&mut closed, toll(2_300.0, 300.0), 2_000);
        assert!(next.toll.is_some());
    }

    #[test]
    fn what_is_gone_from_the_view_is_forgotten_and_the_low_sun_only_after_a_while() {
        let mut closed = Closed::default();
        closed.close(Notice::Hazard, &view(Some(50.0), false), 0);
        closed.close(Notice::LowSun, &view(None, true), 0);

        assert!(!still_shown(&mut closed, view(None, false), 1_000).sun_glare);
        assert!(!still_shown(&mut closed, view(Some(50.0), true), 30_000).sun_glare);
        assert!(
            still_shown(&mut closed, view(Some(50.0), true), 30_000)
                .hazard
                .is_some()
        );
        closed.follow(&view(None, false), 100_000);
        assert!(closed.is_empty());
    }
}
