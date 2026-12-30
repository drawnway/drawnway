//! The navigation engine.
//!
//! It turns a stream of position fixes into a position along a route and a stream of facts:
//! a maneuver was passed, the driver left the route, the driver arrived. It does no I/O and
//! reads no clock: every time it needs comes from the fixes.

mod arrival;
mod arrival_side;
mod config;
mod engine;
mod event;
mod fix;
mod junction;
mod matcher;
mod missed;
mod road_under;
#[cfg(test)]
mod simulated_drive;
#[cfg(test)]
mod tests;
mod trip;
mod walk;
mod way_back;

pub use arrival_side::arrival_side;
pub use config::{NavConfig, RouteKind};
pub use engine::{COURSE_STEP_M, NavEngine};
pub use event::{NavEvent, Side, Stage};
pub use fix::Fix;
pub use junction::{
    JunctionBranch, JunctionView, classify_junction, junction_show_from, junction_view,
};
pub use missed::MAX_MISSED_TURNS;
pub use road_under::{NamedRoad, road_under};
pub use trip::{Confidence, Cursor, Deviation, Estimate, Trip};
pub use walk::{Walk, walk};
pub use way_back::{WayBackAsk, WayBackNext, rejoin_along, spares_a_loop};
