use dw_geo::Meters;

/// How strictly a route is followed. A drawn route is never replaced, so it tolerates more
/// distance before the driver is told they left it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum RouteKind {
    /// A line the user drew or recorded.
    Drawn,
    /// A route calculated by a routing engine.
    Calculated,
    /// A straight line to a place no road is known to reach. It is not a way to drive: the
    /// driver finds the way, and the trip says how far the place is and in which direction.
    /// Nobody is told they left such a line or follow it backwards.
    Direct,
}

/// Every threshold of the engine, in one place. The defaults are starting values, to be tuned
/// on recorded drives.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct NavConfig {
    /// On a trip straight to a place, the distances at which the driver is told how far the
    /// place is and on which side, from the nearest mark up. Round numbers in the units the
    /// driver hears.
    pub place_marks_m: [f64; 5],
    /// A fix less accurate than this is ignored.
    pub max_accuracy_m: f64,
    /// A fix that implies a higher speed than this from the last good one is ignored.
    pub max_speed_mps: f64,
    /// After this many ignored fixes in a row the next one is trusted again.
    pub gate_reset_after: u32,
    /// Candidates are searched within this distance, or twice the accuracy if larger.
    pub search_radius_m: f64,
    /// Below this speed the reported direction of travel is not used.
    pub min_heading_speed_mps: f64,
    /// Cost in meters of one degree between the direction of travel and the route.
    pub heading_cost_m_per_degree: f64,
    /// Cost in meters of one meter away from where the driver was expected to be.
    pub continuity_cost: f64,
    /// A heading of the receiver farther than this from the way its positions move is not used.
    pub heading_course_degrees: f64,
    /// A candidate farther than this from the expected position is a jump, or twice the
    /// distance covered since the last fix if larger.
    pub jump_m: f64,
    /// A jump is accepted after this many fixes in a row agree with it.
    pub jump_confirmations: u32,
    /// On the first match, candidates this close to the best are equal and the earliest wins.
    pub first_match_tie_m: f64,
    /// A far stretch of the route that fits the position and the heading this much better
    /// than the one the driver was expected on is where the driver is, once confirmed: the
    /// other side of a road driven both ways.
    pub wrong_stretch_margin_m: f64,
    /// A vehicle standing still is kept where it was while its positions stay this close:
    /// they are the receiver drifting. Never less than the accuracy of the position.
    pub standstill_hold_m: f64,
    /// A maneuver is behind a vehicle standing still only once it is this far behind.
    pub passed_standing_m: f64,
    /// The direction shown is the one of the route across this much to each side.
    pub bearing_half_m: f64,
    /// The most a poor accuracy widens the distance at which a drawn route is left.
    pub drawn_off_route_max_m: f64,
    pub drawn_off_route_m: f64,
    pub drawn_back_on_route_m: f64,
    pub calculated_off_route_m: f64,
    pub calculated_back_on_route_m: f64,
    /// The driver is off route after being beyond the threshold for this many fixes in a row.
    pub off_route_fixes: u32,
    /// A vehicle that goes another way than the route has left it sooner, at this distance: the
    /// one across from it is then not a poor position but a road taken. A drawn line may itself
    /// run a block away from the road, so there it is little sooner.
    pub drawn_turned_away_m: f64,
    pub calculated_turned_away_m: f64,
    /// How far its direction is from that of the route to be another way.
    pub turned_away_degrees: f64,
    /// It is off route after this many fixes in a row that also take it further away.
    pub turned_away_fixes: u32,
    /// Coming back on route needs a direction of travel within this angle of the route.
    pub back_on_route_heading_degrees: f64,
    /// Travelling backwards along the route for this long is reported.
    pub wrong_way_after_ms: u64,
    pub wrong_way_min_speed_mps: f64,
    /// A maneuver is announced early at this distance, when the stretch is long enough.
    pub far_m: f64,
    /// The driver is told to get ready at this distance, or this many seconds ahead if farther.
    pub prepare_m: f64,
    pub prepare_seconds: f64,
    /// The driver is told to act at this distance, or this many seconds ahead if farther.
    pub now_m: f64,
    pub now_seconds: f64,
    /// Where how long that sentence takes is known, it starts early enough to end this many
    /// seconds before the maneuver.
    pub say_margin_s: f64,
    /// A maneuver this soon after another is told together with it.
    pub then_m: f64,
    pub then_seconds: f64,
    /// Maneuvers no farther than this from one another are one run, and are shown together.
    pub run_gap_m: f64,
    /// Nothing farther than this past the first maneuver is a part of its run.
    pub run_m: f64,
    /// The driver has arrived within this distance of the end.
    pub arrival_m: f64,
    /// Arrival also needs this much progress along the route, so a loop cannot end at its start.
    pub arrival_min_progress_m: f64,
    /// How much of each new speed reading goes into the speed shown, from 0 to 1. A reading
    /// from a phone jumps by a few km/h from one second to the next.
    pub speed_smoothing: f64,
    /// The pace the time left is worked out with before the driver has shown their own.
    pub pace_start_mps: f64,
    /// How much of each moving second goes into the driver's pace, from 0 to 1.
    pub pace_smoothing: f64,
    /// Below this speed the driver is waiting, which says nothing about their pace.
    pub pace_min_speed_mps: f64,
    /// While no position comes, the vehicle is taken to go on along the route at a speed that
    /// falls to about a third in this many seconds. A tunnel is driven at a steady speed, a
    /// queue inside one is not, and the estimate must not run far ahead of a vehicle that stopped.
    pub coast_decay_s: f64,
    /// The estimate stops moving once its speed has fallen below this.
    pub coast_min_speed_mps: f64,
    /// The time left is worked out again this often. Between two times it only counts down,
    /// so the arrival time on the screen does not flicker.
    pub time_left_hold_ms: u64,
}

impl Default for NavConfig {
    fn default() -> Self {
        Self {
            place_marks_m: [200.0, 500.0, 1_000.0, 2_000.0, 5_000.0],
            max_accuracy_m: 50.0,
            max_speed_mps: 70.0,
            gate_reset_after: 2,
            search_radius_m: 40.0,
            min_heading_speed_mps: 2.0,
            heading_cost_m_per_degree: 0.5,
            continuity_cost: 0.05,
            heading_course_degrees: 60.0,
            jump_m: 100.0,
            jump_confirmations: 3,
            first_match_tie_m: 15.0,
            wrong_stretch_margin_m: 45.0,
            standstill_hold_m: 5.0,
            passed_standing_m: 20.0,
            bearing_half_m: 8.0,
            drawn_off_route_max_m: 100.0,
            drawn_off_route_m: 50.0,
            drawn_back_on_route_m: 30.0,
            calculated_off_route_m: 35.0,
            calculated_back_on_route_m: 20.0,
            off_route_fixes: 3,
            drawn_turned_away_m: 45.0,
            calculated_turned_away_m: 15.0,
            turned_away_degrees: 45.0,
            turned_away_fixes: 2,
            back_on_route_heading_degrees: 60.0,
            wrong_way_after_ms: 5_000,
            wrong_way_min_speed_mps: 3.0,
            far_m: 1_000.0,
            prepare_m: 300.0,
            prepare_seconds: 20.0,
            now_m: 40.0,
            now_seconds: 5.0,
            say_margin_s: 3.0,
            then_m: 60.0,
            then_seconds: 8.0,
            run_gap_m: 120.0,
            run_m: 180.0,
            arrival_m: 30.0,
            arrival_min_progress_m: 50.0,
            speed_smoothing: 0.4,
            pace_start_mps: 11.0,
            pace_smoothing: 0.02,
            pace_min_speed_mps: 1.5,
            coast_decay_s: 30.0,
            coast_min_speed_mps: 1.0,
            time_left_hold_ms: 30_000,
        }
    }
}

impl NavConfig {
    /// Whether a position with this accuracy is good enough to be used at all.
    #[must_use]
    pub const fn believes(&self, accuracy: Meters) -> bool {
        accuracy.get().is_finite() && accuracy.get() <= self.max_accuracy_m
    }

    /// Distances at which the driver leaves and rejoins a route of this kind.
    #[must_use]
    pub fn off_route_thresholds(&self, kind: RouteKind, accuracy_m: f64) -> (f64, f64) {
        match kind {
            // A drawn line is not held to a road, so the distance is wide. A receiver that
            // says it is unsure widens it more: two bad positions between tall buildings are
            // not a driver leaving the route.
            RouteKind::Drawn => (
                self.drawn_off_route_m
                    .max(2.0 * accuracy_m)
                    .min(self.drawn_off_route_max_m.max(self.drawn_off_route_m)),
                self.drawn_back_on_route_m,
            ),
            RouteKind::Calculated => (
                self.calculated_off_route_m.max(2.0 * accuracy_m),
                self.calculated_back_on_route_m,
            ),
            // No distance from a straight line is far enough to have left it.
            RouteKind::Direct => (f64::INFINITY, f64::INFINITY),
        }
    }

    /// The distance at which a vehicle that goes another way than the route is leaving it.
    /// Never one that the poor accuracy of a position could make up.
    #[must_use]
    pub fn turned_away_m(&self, kind: RouteKind, accuracy_m: f64) -> f64 {
        let at_best = match kind {
            RouteKind::Drawn => self.drawn_turned_away_m,
            RouteKind::Calculated => self.calculated_turned_away_m,
            RouteKind::Direct => f64::INFINITY,
        };
        at_best.max(1.5 * accuracy_m)
    }
}
