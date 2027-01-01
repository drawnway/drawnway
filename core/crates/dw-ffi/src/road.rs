//! Road routes with their choices and stops, as other languages ask for them.
use dw_app::Input;
use dw_route::notes_moved_to;

use crate::avoid_street::{AvoidedStreet, StreetStretch, known, stretches};
use crate::check::{RouteProblem, problems_on};
use crate::refused::{RefusedEntry, list_of};
use crate::{Core, CoreError, Place, Point, RouteOptions, Update, advance};

/// One way to drive to the destination, to choose among before the drive.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RoadChoice {
    /// The route file to open when this one is chosen.
    pub gpx: Vec<u8>,
    /// The line to draw, without the points a screen cannot show.
    pub line: Vec<Point>,
    /// The driving time the service estimates, in seconds. Zero when it gave none.
    pub time_s: f64,
    pub length_m: f64,
    pub has_toll: bool,
    pub has_highway: bool,
    /// Where it runs along a street it was asked to stay off.
    pub still_along: Vec<StreetStretch>,
    #[uniffi(default = false)]
    pub has_ferry: bool,
    /// How many times the driver has something to do on the way.
    #[uniffi(default = 0)]
    pub turns: u32,
    /// The road to tell it by from the others offered, when the answer names any.
    #[uniffi(default = None)]
    pub via: Option<String>,
    /// How much of it runs along bends, in meters. Absent unless a curvy route was asked for.
    #[uniffi(default = None)]
    pub bends_m: Option<f64>,
    /// How much of it runs straight on, from 0 to 1.
    #[uniffi(default = None)]
    pub straight: Option<f64>,
    /// The roads it runs longest on, the longest first, for [`telling_names`].
    #[uniffi(default = [])]
    pub main_roads: Vec<String>,
    /// Where it runs along a part of a street of the list it was asked to be held against.
    #[uniffi(default = [])]
    pub refused_parts: Vec<RouteProblem>,
}

/// How far the line shown for a choice may be from the route.
const PREVIEW_TOLERANCE_M: f64 = 10.0;

/// The routes in the answer of the route service, the preferred one first, each as a route
/// file named `name` that is kept and followed like any other. `stops` are the stops asked
/// for, whose names go into the files, `streets` the ones to stay off, and `options` those the
/// answer was asked with. Each is held against the parts of streets in `refused`, the list of
/// the driver.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the answer holds no route, and [`CoreError::BadPlace`] when
/// `refused` is not a list the core gave.
#[uniffi::export(default(refused = []))]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_choices(
    answer: &[u8],
    name: &str,
    stops: Vec<Place>,
    streets: Vec<AvoidedStreet>,
    options: RouteOptions,
    refused: Vec<RefusedEntry>,
) -> Result<Vec<RoadChoice>, CoreError> {
    let streets = known(streets)?;
    let refused = list_of(refused).map_err(|_| CoreError::BadPlace)?;
    let names: Vec<Option<String>> = stops.iter().map(|stop| stop.name.clone()).collect();
    dw_route::road_choices(answer, Some(name), &names, options.into())?
        .into_iter()
        .map(|choice| {
            Ok(RoadChoice {
                refused_parts: problems_on(&choice.line, refused.parts_on(&choice))?,
                line: choice
                    .line
                    .simplified(dw_geo::Meters::new(PREVIEW_TOLERANCE_M))
                    .into_iter()
                    .map(Point::from)
                    .collect(),
                time_s: choice.time.get(),
                length_m: choice.line.length().get(),
                has_toll: choice.has_toll,
                has_highway: choice.has_highway,
                still_along: stretches(&choice.roads, &streets),
                has_ferry: choice.has_ferry,
                turns: choice.turns,
                via: choice.via,
                bends_m: choice.bends.map(dw_geo::Meters::get),
                straight: choice.straight,
                main_roads: choice.main_roads,
                gpx: choice.gpx.into_bytes(),
            })
        })
        .collect()
}

/// What sets one route apart from all the others offered with it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ChoiceReason {
    NoFerry,
    NoToll,
    /// The most lanes in the way driven.
    Widest,
    Fastest,
    Shortest,
    Straightest,
    /// The fewest crossings and turns without a traffic light.
    FewestUnlit,
    FewestTurns,
    NoHighway,
    Curviest,
}

impl From<ChoiceReason> for dw_route::ChoiceReason {
    fn from(reason: ChoiceReason) -> Self {
        match reason {
            ChoiceReason::NoFerry => Self::NoFerry,
            ChoiceReason::NoToll => Self::NoToll,
            ChoiceReason::Widest => Self::Widest,
            ChoiceReason::Straightest => Self::Straightest,
            ChoiceReason::Fastest => Self::Fastest,
            ChoiceReason::Shortest => Self::Shortest,
            ChoiceReason::FewestUnlit => Self::FewestUnlit,
            ChoiceReason::FewestTurns => Self::FewestTurns,
            ChoiceReason::NoHighway => Self::NoHighway,
            ChoiceReason::Curviest => Self::Curviest,
        }
    }
}

impl From<dw_route::ChoiceReason> for ChoiceReason {
    fn from(reason: dw_route::ChoiceReason) -> Self {
        match reason {
            dw_route::ChoiceReason::NoFerry => Self::NoFerry,
            dw_route::ChoiceReason::NoToll => Self::NoToll,
            dw_route::ChoiceReason::Widest => Self::Widest,
            dw_route::ChoiceReason::Straightest => Self::Straightest,
            dw_route::ChoiceReason::Fastest => Self::Fastest,
            dw_route::ChoiceReason::Shortest => Self::Shortest,
            dw_route::ChoiceReason::FewestUnlit => Self::FewestUnlit,
            dw_route::ChoiceReason::FewestTurns => Self::FewestTurns,
            dw_route::ChoiceReason::NoHighway => Self::NoHighway,
            dw_route::ChoiceReason::Curviest => Self::Curviest,
        }
    }
}

/// What the reason of a route is worked out from. The same as in [`RoadChoice`], with the
/// crossings without a light when they are known.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct ChoiceFacts {
    pub time_s: f64,
    pub length_m: f64,
    pub turns: u32,
    pub has_highway: bool,
    pub has_toll: bool,
    pub has_ferry: bool,
    pub unlit: Option<u32>,
    #[uniffi(default = None)]
    pub bends_m: Option<f64>,
    /// The mean lanes in the way driven, when they are known.
    #[uniffi(default = None)]
    pub lanes: Option<f64>,
    #[uniffi(default = None)]
    pub straight: Option<f64>,
}

impl From<&ChoiceFacts> for dw_route::ChoiceFacts {
    fn from(choice: &ChoiceFacts) -> Self {
        Self {
            time: dw_geo::Seconds::new(choice.time_s),
            length: dw_geo::Meters::new(choice.length_m),
            turns: choice.turns,
            has_highway: choice.has_highway,
            has_toll: choice.has_toll,
            has_ferry: choice.has_ferry,
            unlit: choice.unlit,
            bends: choice.bends_m.map(dw_geo::Meters::new),
            lanes: choice.lanes,
            straight: choice.straight,
        }
    }
}

/// The places in the list of the routes from the most comfortable to the least: wide roads
/// first, then straight ones. All of them are there.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn comfort_order(choices: Vec<ChoiceFacts>) -> Vec<u32> {
    let facts: Vec<dw_route::ChoiceFacts> = choices.iter().map(Into::into).collect();
    places(&dw_route::comfort_order(&facts))
}

pub(crate) fn places(order: &[usize]) -> Vec<u32> {
    order
        .iter()
        .filter_map(|&at| u32::try_from(at).ok())
        .collect()
}

/// The road to tell each route by from the others, from the `main_roads` of each.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn telling_names(main_roads: Vec<Vec<String>>) -> Vec<Option<String>> {
    dw_route::telling_roads(&main_roads)
}

/// Why a driver would take each of the routes offered, in order. No two have the same reason.
/// Null for one that nothing sets apart.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn choice_reasons(choices: Vec<ChoiceFacts>) -> Vec<Option<ChoiceReason>> {
    let facts: Vec<dw_route::ChoiceFacts> = choices.iter().map(Into::into).collect();
    dw_route::choice_reasons(&facts)
        .into_iter()
        .map(|reason| reason.map(ChoiceReason::from))
        .collect()
}

/// The place in the list of the route of the kind the driver usually takes, given the reasons of the
/// routes `offered` and of those `taken` before, the latest last. `None` while there is no habit.
#[uniffi::export]
#[must_use]
pub fn usual_choice(offered: Vec<Option<ChoiceReason>>, taken: Vec<ChoiceReason>) -> Option<u32> {
    let offered: Vec<_> = offered.into_iter().map(|one| one.map(Into::into)).collect();
    let taken: Vec<_> = taken.into_iter().map(Into::into).collect();
    dw_route::usual_choice(&offered, &taken).and_then(|index| u32::try_from(index).ok())
}

/// How many of the routes taken are worth keeping for [`usual_choice`].
#[uniffi::export]
#[must_use]
pub fn taken_kept() -> u32 {
    u32::try_from(dw_route::TAKEN_KEPT).unwrap_or(u32::MAX)
}

/// The order the route service found best for `stops` stops, each as the place it had in the
/// order asked for. Empty when the answer gives no such order.
#[uniffi::export]
#[must_use]
pub fn road_stop_order(answer: &[u8], stops: u32) -> Vec<u32> {
    let order = usize::try_from(stops)
        .ok()
        .and_then(|stops| dw_route::stop_order(answer, stops))
        .unwrap_or_default();
    order
        .into_iter()
        .filter_map(|stop| u32::try_from(stop).ok())
        .collect()
}

#[uniffi::export]
impl Core {
    /// Takes the trip under way onto the route just loaded, keeping what was driven. With
    /// no trip it does nothing. `rerouted` says that the driver left the route before and this one
    /// was asked for because of it.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] when no route was loaded.
    pub fn follow_loaded_route(&self, now_ms: u64, rerouted: bool) -> Result<Update, CoreError> {
        let mut state = self.lock();
        let route = state.route.clone().ok_or(CoreError::NoRoute)?;
        let kind = state.kind;
        // A calculated answer has no notes of its own: those still ahead go on with the driver.
        if state.notes.is_empty() {
            state.notes = notes_moved_to(route.line(), state.model.notes_left());
        }
        let changed = advance(
            &mut state,
            Input::ChangeRoute {
                route,
                kind,
                rerouted,
            },
            now_ms,
        );
        state.between(now_ms, |state| {
            state.follow_limits(now_ms);
            state.follow_rules(now_ms);
            state.follow_kept(now_ms);
            state.follow_notes(now_ms);
        });
        Ok(changed)
    }
}
