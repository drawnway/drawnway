//! Turns the driver has missed before. They are told of from farther away the next time, on
//! whatever route comes by the same place.

use std::sync::Arc;

use dw_geo::{LatLng, Meters};
use dw_route::{Maneuver, ManeuverKind};

use crate::{NavEngine, Stage, Trip};

/// The most places kept. The oldest go first.
pub const MAX_MISSED_TURNS: usize = 200;

/// A turn within this of a missed one is the same turn. Two lines are drawn through a junction
/// a few meters apart, and a wide avenue has its corners farther from one another.
const SAME_PLACE_M: f64 = 40.0;

/// A driver found off the route left it at a turn no farther ahead than this, or at none.
const LEFT_BEFORE_M: f64 = 80.0;

/// Nor farther behind than between these. How far depends on how much the route bends there.
const LEFT_PAST_M: (f64, f64) = (8.0, 150.0);

/// How far to the side of the line a driver may be and still be taken as on it.
const BESIDE_M: f64 = 50.0;

/// The bend of a turn is that between the ways this far before and after it.
const BEND_HALF_M: f64 = 15.0;

/// How much farther away a missed turn is told of.
const EARLIER: f64 = 1.5;

/// The missed turns, as one trip knows them.
#[derive(Debug, Clone, Default)]
pub(crate) struct Missed {
    places: Arc<[LatLng]>,
    /// Which maneuvers of the route are at one of them, in order.
    maneuvers: Vec<usize>,
}

/// Whether a driver can miss it: there is no way to miss a start, an end or a halt.
fn can_be_missed(maneuver: &Maneuver) -> bool {
    !matches!(
        maneuver.kind,
        ManeuverKind::Depart | ManeuverKind::Arrive | ManeuverKind::Stop
    )
}

impl Trip {
    /// The turns missed on earlier trips. Cheap when they are those already known.
    pub fn know_missed(&mut self, places: &Arc<[LatLng]>) {
        if !Arc::ptr_eq(&self.missed.places, places) {
            self.missed.places = Arc::clone(places);
            self.find_missed();
        }
    }

    /// Looks for the missed turns among the maneuvers of the route, as when they change.
    pub(crate) fn find_missed(&mut self) {
        let line = self.route.line();
        let places = &self.missed.places;
        self.missed.maneuvers = if places.is_empty() {
            Vec::new()
        } else {
            self.route
                .maneuvers()
                .iter()
                .enumerate()
                .filter(|(_, maneuver)| can_be_missed(maneuver))
                .filter(|(_, maneuver)| {
                    let at = line.point_at(maneuver.at);
                    places
                        .iter()
                        .any(|place| place.distance_to(at).get() <= SAME_PLACE_M)
                })
                .map(|(index, _)| index)
                .collect()
        };
    }

    /// The turn a driver found off the route did not take, when there is one. `rejoin_at` is the
    /// nearest place of the route by then: past a shallow fork that is well down the branch, so
    /// the turn is looked for around the last place they were on the line.
    #[must_use]
    pub fn turn_missed_at(&self, rejoin_at: Meters) -> Option<LatLng> {
        let left_at = self.followed_to.unwrap_or_else(|| rejoin_at.get());
        let away = |maneuver: &Maneuver| (maneuver.at.get() - left_at).abs();
        let near = |maneuver: &Maneuver| {
            let past = left_at - maneuver.at.get();
            if past > 0.0 {
                past <= self.farthest_past(maneuver)
            } else {
                -past <= LEFT_BEFORE_M
            }
        };
        self.route
            .maneuvers()
            .iter()
            .filter(|maneuver| can_be_missed(maneuver) && near(maneuver))
            .min_by(|a, b| away(a).total_cmp(&away(b)))
            .map(|maneuver| self.route.line().point_at(maneuver.at))
    }

    /// How far down the line a driver who went straight on at a turn can still seem to be on
    /// it. At a sharp one the line falls away at once, so a driver on it past there took the turn.
    fn farthest_past(&self, maneuver: &Maneuver) -> f64 {
        let (line, at) = (self.route.line(), maneuver.at.get());
        let before = line.bearing_at(Meters::new(at - BEND_HALF_M));
        let bend = line
            .bearing_at(Meters::new(at + BEND_HALF_M))
            .difference(before);
        let (least, most) = LEFT_PAST_M;
        if bend >= 90.0 {
            least
        } else {
            (BESIDE_M / bend.to_radians().tan()).clamp(least, most)
        }
    }
}

impl NavEngine {
    /// The announcement due this far ahead of a maneuver of the route. The one to act now is
    /// never early: it names no distance.
    pub(crate) fn stage_on_route(
        &self,
        trip: &Trip,
        maneuver: usize,
        distance: f64,
        speed_mps: f64,
    ) -> Option<Stage> {
        let said_from = trip
            .sentence
            .filter(|&(timed, _)| timed == maneuver)
            .map(|(_, seconds)| speed_mps * (seconds + self.config().say_margin_s));
        if said_from.is_some_and(|from| distance <= from) {
            return Some(Stage::Now);
        }
        let stage = self.stage_at(distance, speed_mps);
        if stage == Some(Stage::Now) || trip.missed.maneuvers.binary_search(&maneuver).is_err() {
            return stage;
        }
        // Between two early ones there is a gap where the usual one may still be due, for a
        // driver who joins the route in it.
        self.stage_at(distance / EARLIER, speed_mps)
            .map(|stage| stage.min(Stage::Prepare))
            .or(stage)
    }
}
