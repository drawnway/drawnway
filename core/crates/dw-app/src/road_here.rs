//! The limit of the road a vehicle with no route is on. The last positions are matched to the
//! roads kept on the device, again each time the vehicle has moved on or turned.

use dw_geo::{Bearing, LatLng};
use dw_route::SpeedLimitSource;

use crate::view::RoadLimit;

/// Positions closer than this to the one before add nothing to which road it is.
const STEP_M: f64 = 10.0;
/// Enough to tell a road from the one beside it, and few enough to be matched in no time.
const POSITIONS: usize = 6;
/// With fewer, the way driven is not known yet.
const FEWEST: usize = 3;
/// The limit is asked for again this far from where it was last asked for.
const ASK_AGAIN_M: f64 = 100.0;
/// And once the vehicle has turned this much since: it may be on another road.
const TURNED_DEGREES: f64 = 40.0;
/// A limit found this far back is not shown any more: the questions since were not answered
/// yet. An answer that knows no limit takes the last one off at once.
const HOLDS_M: f64 = 400.0;

#[derive(Debug, Default)]
pub struct RoadHere {
    /// The latest last.
    trail: Vec<LatLng>,
    heading: Option<Bearing>,
    /// Where the last question was asked, and the way the vehicle was heading.
    asked: Option<(LatLng, Bearing)>,
    /// The answer, and where the vehicle was when it was asked for.
    found: Option<(u16, SpeedLimitSource, LatLng)>,
}

impl RoadHere {
    /// Takes a position of a vehicle that moves the way `heading` says.
    pub fn moved(&mut self, position: LatLng, heading: Bearing) {
        self.heading = Some(heading);
        let near = |last: &LatLng| last.distance_to(position).get() < STEP_M;
        if self.trail.last().is_some_and(near) {
            return;
        }
        if self.trail.len() == POSITIONS {
            self.trail.remove(0);
        }
        self.trail.push(position);
    }

    /// The positions to match now. None while the last answer serves.
    pub fn ask(&mut self) -> Option<&[LatLng]> {
        let (position, heading) = (*self.trail.last()?, self.heading?);
        let serves = self.asked.is_some_and(|(at, way)| {
            at.distance_to(position).get() < ASK_AGAIN_M
                && way.difference(heading) <= TURNED_DEGREES
        });
        if serves || self.trail.len() < FEWEST {
            return None;
        }
        self.asked = Some((position, heading));
        Some(&self.trail)
    }

    /// Takes the answer to the last question.
    pub fn take(&mut self, limit: Option<(u16, SpeedLimitSource)>) {
        self.found = self
            .asked
            .zip(limit)
            .map(|((at, _), (kph, source))| (kph, source, at));
    }

    pub fn limit(&self, position: LatLng, with_estimates: bool) -> Option<RoadLimit> {
        let (kph, source, at) = self.found?;
        let estimated = source == SpeedLimitSource::Default;
        (at.distance_to(position).get() <= HOLDS_M && (with_estimates || !estimated))
            .then_some(RoadLimit { kph, estimated })
    }
}
