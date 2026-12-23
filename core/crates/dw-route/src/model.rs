use dw_geo::{Kph, LatLng, Meters, Nearby, Polyline, Projection, SegmentIndex};

use crate::decisions::{Decision, with_decisions};
use crate::{RoadLimits, RouteError};

/// What happens at a point of the route.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ManeuverKind {
    Depart,
    Continue,
    Turn,
    Fork,
    Merge,
    OnRamp,
    OffRamp,
    /// Leave the roundabout at this exit, counted from the entry. Zero when unknown.
    Roundabout {
        exit: u8,
    },
    Arrive,
    /// A place on the way to halt at, before the drive goes on.
    Stop,
}

/// The direction of a maneuver.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Modifier {
    UTurn,
    SharpLeft,
    Left,
    SlightLeft,
    Straight,
    SlightRight,
    Right,
    SharpRight,
}

/// How a street is called and signed. Never a sentence.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct StreetName {
    pub name: Option<String>,
    /// The road number on signs, such as "BR-116".
    pub reference: Option<String>,
    /// What the sign of a motorway exit says, where the maneuver is one.
    pub exit: Option<ExitSign>,
}

/// The sign of a motorway exit.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Default)]
pub struct ExitSign {
    /// Such as "91B".
    pub number: Option<String>,
    /// The places or roads it leads to.
    pub toward: Option<String>,
}

/// One instruction point, anchored at a distance along the route line.
#[derive(Debug, Clone, PartialEq)]
pub struct Maneuver {
    pub at: Meters,
    pub kind: ManeuverKind,
    pub modifier: Option<Modifier>,
    /// The street the maneuver leads onto.
    pub street: Option<StreetName>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum RoadClass {
    Motorway,
    Trunk,
    Primary,
    Secondary,
    Tertiary,
    Residential,
    Service,
    Unpaved,
}

/// Where a speed limit value comes from.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum SpeedLimitSource {
    /// Tagged on the road in the map data.
    Signed,
    /// The default for the country and road class. Shown as an estimate.
    Default,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SpeedLimit {
    pub limit: Kph,
    pub source: SpeedLimitSource,
}

/// What is known about a stretch of the route. Everything is optional: a line drawn by hand
/// starts with no attributes at all.
#[derive(Debug, Clone, Copy, PartialEq, Default)]
pub struct SegmentAttrs {
    pub speed_limit: Option<SpeedLimit>,
    pub free_flow: Option<Kph>,
    pub typical: Option<Kph>,
    pub road_class: Option<RoadClass>,
    pub toll: bool,
    pub tunnel: bool,
}

/// Attributes over distance ranges of the route, ordered and not overlapping. Gaps are allowed.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct SegmentTable {
    ranges: Vec<(f64, f64, SegmentAttrs)>,
}

impl SegmentTable {
    /// # Errors
    /// [`RouteError::BadAttributeRange`] when a range is empty, not finite, out of order or
    /// overlaps the one before it.
    pub fn new(ranges: Vec<(Meters, Meters, SegmentAttrs)>) -> Result<Self, RouteError> {
        let mut previous_end = 0.0;
        let mut checked = Vec::with_capacity(ranges.len());
        for (index, (from, to, attrs)) in ranges.into_iter().enumerate() {
            let (from, to) = (from.get(), to.get());
            let valid = from.is_finite() && to.is_finite() && from >= previous_end && to > from;
            if !valid {
                return Err(RouteError::BadAttributeRange { index });
            }
            previous_end = to;
            checked.push((from, to, attrs));
        }
        Ok(Self { ranges: checked })
    }

    /// The attributes at a distance along the route, if any are known there. A range holds its
    /// start and not its end.
    #[must_use]
    pub fn at(&self, along: Meters) -> Option<&SegmentAttrs> {
        let along = along.get();
        let after = self.ranges.partition_point(|&(from, _, _)| from <= along);
        let (_, to, attrs) = self.ranges.get(after.checked_sub(1)?)?;
        (along < *to).then_some(attrs)
    }
}

/// A route to follow: one line, with maneuvers and attributes anchored along it.
#[derive(Debug, Clone)]
pub struct Route {
    line: Polyline,
    index: SegmentIndex,
    maneuvers: Vec<Maneuver>,
    /// The maneuvers the route came with, once junctions of the map were added to them.
    came_with: Option<Vec<Maneuver>>,
    attrs: SegmentTable,
}

impl Route {
    /// Builds a route and its spatial index. This is the expensive step: do it once, off the
    /// path that handles position updates.
    ///
    /// # Errors
    /// [`RouteError::ManeuverOutOfOrder`] when maneuvers are not ordered along the line or lie
    /// outside it.
    pub fn new(
        line: Polyline,
        maneuvers: Vec<Maneuver>,
        attrs: SegmentTable,
    ) -> Result<Self, RouteError> {
        let length = line.length().get();
        let mut previous = 0.0;
        for (index, maneuver) in maneuvers.iter().enumerate() {
            let at = maneuver.at.get();
            // Half a meter of slack for an arrival computed with a different rounding.
            if !at.is_finite() || at < previous || at > length + 0.5 {
                return Err(RouteError::ManeuverOutOfOrder { index });
            }
            previous = at;
        }
        let index = SegmentIndex::build(&line);
        Ok(Self {
            line,
            index,
            maneuvers,
            came_with: None,
            attrs,
        })
    }

    /// The same route with what the junctions of the map ask of the driver added to the
    /// maneuvers it came with. Those of an earlier call are replaced.
    #[must_use]
    pub fn with_decisions(&self, decisions: &[Decision]) -> Self {
        let came_with = self.came_with.as_ref().unwrap_or(&self.maneuvers);
        let length = self.line.length().get();
        let on_line = decisions.partition_point(|decision| decision.at.get() < length);
        let on_line = decisions.get(..on_line).unwrap_or_default();
        Self {
            line: self.line.clone(),
            index: self.index.clone(),
            maneuvers: with_decisions(came_with, on_line),
            came_with: Some(came_with.clone()),
            attrs: self.attrs.clone(),
        }
    }

    /// The same route with everything the map tells of its junctions: what to decide at them,
    /// the streets they lead onto, exit signs and roundabout exits. Those of an earlier call
    /// are replaced.
    #[must_use]
    pub fn with_road_facts(&self, limits: &RoadLimits) -> Self {
        let mut told = self.with_decisions(limits.decisions());
        if let Some(signs) = limits.signs() {
            told.maneuvers = signs.applied(told.maneuvers);
        }
        told
    }

    /// How many places along the route ask something of the driver: leaving, arriving and
    /// stopping are not counted, and two maneuvers of one place are one.
    #[must_use]
    pub fn turn_count(&self) -> usize {
        let mut places: Vec<f64> = self
            .maneuvers
            .iter()
            .filter(|maneuver| {
                !matches!(
                    maneuver.kind,
                    ManeuverKind::Depart | ManeuverKind::Arrive | ManeuverKind::Stop
                )
            })
            .map(|maneuver| maneuver.at.get())
            .collect();
        places.dedup_by(|a, b| a.total_cmp(b).is_eq());
        places.len()
    }

    /// A bare line with no turns, searched by scanning it: the straight way to a place, which
    /// can be long and is never looked up the way a drawn route is.
    #[must_use]
    pub fn bare(line: Polyline) -> Self {
        Self {
            line,
            index: SegmentIndex::scanning(),
            maneuvers: Vec::new(),
            came_with: None,
            attrs: SegmentTable::default(),
        }
    }

    #[must_use]
    pub fn line(&self) -> &Polyline {
        &self.line
    }

    /// Leaves in `nearby.hits` the places on the line within `radius` of `position`, in route
    /// order. When none is that close the nearest one is given, which still tells how far the
    /// route is and where to rejoin it, so there is always at least one.
    pub fn near(&self, position: LatLng, radius: Meters, nearby: &mut Nearby) {
        self.within(position, radius, nearby);
        if nearby.hits.is_empty() {
            nearby.hits.push(self.line.project(position));
        }
    }

    /// As [`Self::near`], but with nothing left when no place is that close, so a miss costs
    /// no look at the whole line.
    pub fn within(&self, position: LatLng, radius: Meters, nearby: &mut Nearby) {
        self.index.find(&self.line, position, radius, nearby);
    }

    /// The closest place of the line to `position`, when it is within `radius`. On a tie the
    /// earliest one wins.
    #[must_use]
    pub fn nearest_within(
        &self,
        position: LatLng,
        radius: Meters,
        nearby: &mut Nearby,
    ) -> Option<Projection> {
        self.index.nearest(&self.line, position, radius, nearby)
    }

    #[must_use]
    pub fn maneuvers(&self) -> &[Maneuver] {
        &self.maneuvers
    }

    #[must_use]
    pub fn attrs(&self) -> &SegmentTable {
        &self.attrs
    }

    /// The first maneuver at or after a distance along the route, with its position in the list.
    #[must_use]
    pub fn next_maneuver(&self, along: Meters) -> Option<(usize, &Maneuver)> {
        let position = self.maneuvers.partition_point(|m| m.at.get() < along.get());
        self.maneuvers
            .get(position)
            .map(|maneuver| (position, maneuver))
    }
}

#[cfg(test)]
mod tests {
    use dw_geo::LatLng;

    use super::*;

    fn line() -> Polyline {
        let p = |lat, lng| LatLng::new(lat, lng).unwrap();
        Polyline::new(vec![p(0.0, 0.0), p(0.0, 0.01), p(0.01, 0.01)]).unwrap()
    }

    fn maneuver(at: f64, kind: ManeuverKind) -> Maneuver {
        Maneuver {
            at: Meters::new(at),
            kind,
            modifier: None,
            street: None,
        }
    }

    fn limit(kph: f64) -> SegmentAttrs {
        let speed_limit = SpeedLimit {
            limit: Kph::new(kph),
            source: SpeedLimitSource::Signed,
        };
        SegmentAttrs {
            speed_limit: Some(speed_limit),
            ..SegmentAttrs::default()
        }
    }

    #[test]
    fn table_finds_the_range_and_respects_gaps() {
        let table = SegmentTable::new(vec![
            (Meters::new(0.0), Meters::new(100.0), limit(50.0)),
            (Meters::new(300.0), Meters::new(400.0), limit(80.0)),
        ])
        .unwrap();
        assert_eq!(table.at(Meters::new(0.0)), Some(&limit(50.0)));
        assert_eq!(table.at(Meters::new(99.9)), Some(&limit(50.0)));
        assert_eq!(table.at(Meters::new(100.0)), None);
        assert_eq!(table.at(Meters::new(350.0)), Some(&limit(80.0)));
        assert_eq!(table.at(Meters::new(400.0)), None);
        assert_eq!(table.at(Meters::new(-1.0)), None);
        assert_eq!(SegmentTable::default().at(Meters::new(5.0)), None);
    }

    #[test]
    fn table_rejects_bad_ranges() {
        let overlap = vec![
            (Meters::new(0.0), Meters::new(100.0), limit(50.0)),
            (Meters::new(50.0), Meters::new(150.0), limit(50.0)),
        ];
        assert!(matches!(
            SegmentTable::new(overlap),
            Err(RouteError::BadAttributeRange { index: 1 })
        ));
        let empty = vec![(Meters::new(10.0), Meters::new(10.0), limit(50.0))];
        assert!(matches!(
            SegmentTable::new(empty),
            Err(RouteError::BadAttributeRange { index: 0 })
        ));
        let nan = vec![(Meters::new(f64::NAN), Meters::new(10.0), limit(50.0))];
        assert!(SegmentTable::new(nan).is_err());
    }

    #[test]
    fn route_rejects_maneuvers_out_of_order_or_off_the_line() {
        let ordered = vec![
            maneuver(0.0, ManeuverKind::Depart),
            maneuver(1_112.0, ManeuverKind::Turn),
        ];
        assert!(Route::new(line(), ordered, SegmentTable::default()).is_ok());
        let swapped = vec![
            maneuver(500.0, ManeuverKind::Turn),
            maneuver(100.0, ManeuverKind::Turn),
        ];
        assert!(matches!(
            Route::new(line(), swapped, SegmentTable::default()),
            Err(RouteError::ManeuverOutOfOrder { index: 1 })
        ));
        let beyond = vec![maneuver(9_999.0, ManeuverKind::Arrive)];
        assert!(Route::new(line(), beyond, SegmentTable::default()).is_err());
    }

    #[test]
    fn within_is_near_without_the_places_that_are_too_far() {
        let route = Route::new(line(), Vec::new(), SegmentTable::default()).unwrap();
        let (mut near, mut within) = (Nearby::default(), Nearby::default());
        for step in 0..40 {
            let position = LatLng::new(f64::from(step) * 0.000_1, 0.005).unwrap();
            for radius in [5.0, 30.0, 200.0] {
                let radius = Meters::new(radius);
                route.near(position, radius, &mut near);
                route.within(position, radius, &mut within);
                near.hits.retain(|hit| hit.lateral <= radius);
                assert_eq!(within.hits, near.hits);
            }
        }
    }

    #[test]
    fn next_maneuver_looks_ahead() {
        let maneuvers = vec![
            maneuver(0.0, ManeuverKind::Depart),
            maneuver(1_112.0, ManeuverKind::Turn),
            maneuver(2_223.0, ManeuverKind::Arrive),
        ];
        let route = Route::new(line(), maneuvers, SegmentTable::default()).unwrap();
        assert_eq!(
            route.next_maneuver(Meters::new(0.0)).map(|(i, _)| i),
            Some(0)
        );
        assert_eq!(
            route.next_maneuver(Meters::new(1.0)).map(|(i, _)| i),
            Some(1)
        );
        assert_eq!(
            route.next_maneuver(Meters::new(1_112.0)).map(|(i, _)| i),
            Some(1)
        );
        assert_eq!(route.next_maneuver(Meters::new(2_300.0)), None);
    }
}
