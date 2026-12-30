//! Lanes, road signs, limits of some hours, low emission zones, the low sun and street
//! lights, as other languages ask for them.

use std::sync::Arc;

use dw_app::{AlertSound as AppAlertSound, Assist, Input, Notice};
use dw_geo::{LatLng, Meters, is_night};
use dw_route::{
    DrawnFile, LitShare as RouteLitShare, RoadRules, read_road_rules, read_zones_entered,
    road_rules_query, zones_entered_query,
};

use crate::tolls::{OwnToll, Tolls, own_prices};
use crate::{Core, CoreError, Point, State, Update, advance};

/// An arrow painted on a lane.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum LaneArrow {
    Through,
    SharpLeft,
    Left,
    SlightLeft,
    SlightRight,
    Right,
    SharpRight,
    UTurn,
    MergeLeft,
    MergeRight,
}

impl From<dw_route::LaneArrow> for LaneArrow {
    fn from(arrow: dw_route::LaneArrow) -> Self {
        match arrow {
            dw_route::LaneArrow::Through => Self::Through,
            dw_route::LaneArrow::SharpLeft => Self::SharpLeft,
            dw_route::LaneArrow::Left => Self::Left,
            dw_route::LaneArrow::SlightLeft => Self::SlightLeft,
            dw_route::LaneArrow::SlightRight => Self::SlightRight,
            dw_route::LaneArrow::Right => Self::Right,
            dw_route::LaneArrow::SharpRight => Self::SharpRight,
            dw_route::LaneArrow::UTurn => Self::UTurn,
            dw_route::LaneArrow::MergeLeft => Self::MergeLeft,
            dw_route::LaneArrow::MergeRight => Self::MergeRight,
        }
    }
}

/// One lane before the next maneuver.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Lane {
    /// Empty for a lane with no arrow.
    pub arrows: Vec<LaneArrow>,
    /// The arrow to follow from this lane. None for a lane that does not serve the maneuver.
    pub use_arrow: Option<LaneArrow>,
    /// The lane needs no further change after the maneuver.
    pub preferred: bool,
}

pub(crate) fn lanes(lanes: Option<&[dw_route::Lane]>) -> Vec<Lane> {
    lanes
        .unwrap_or_default()
        .iter()
        .map(|lane| Lane {
            arrows: lane.arrows().map(LaneArrow::from).collect(),
            use_arrow: lane.take.map(LaneArrow::from),
            preferred: lane.preferred,
        })
        .collect()
}

/// A kind of road alert with a sound of its own to turn off.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AlertSound {
    Cameras,
    RedLights,
    AverageZones,
    SpeedBumps,
    LevelCrossings,
    RoughRoads,
    LowEmissionZones,
    Tolls,
    SunGlare,
    SchoolZones,
    ClosedRoads,
    Floods,
}

impl From<AlertSound> for AppAlertSound {
    fn from(kind: AlertSound) -> Self {
        match kind {
            AlertSound::Cameras => Self::Cameras,
            AlertSound::RedLights => Self::RedLights,
            AlertSound::AverageZones => Self::AverageZones,
            AlertSound::SpeedBumps => Self::SpeedBumps,
            AlertSound::LevelCrossings => Self::LevelCrossings,
            AlertSound::RoughRoads => Self::RoughRoads,
            AlertSound::LowEmissionZones => Self::LowEmissionZones,
            AlertSound::Tolls => Self::Tolls,
            AlertSound::SunGlare => Self::SunGlare,
            AlertSound::SchoolZones => Self::SchoolZones,
            AlertSound::ClosedRoads => Self::ClosedRoads,
            AlertSound::Floods => Self::Floods,
        }
    }
}

/// The family of road signs of a country.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum SignStyle {
    /// A number in a red ring.
    Vienna,
    /// A white rectangle with words over the number.
    Mutcd,
}

impl From<dw_route::SignStyle> for SignStyle {
    fn from(style: dw_route::SignStyle) -> Self {
        match style {
            dw_route::SignStyle::Vienna => Self::Vienna,
            dw_route::SignStyle::Mutcd => Self::Mutcd,
        }
    }
}

/// The signs of the country of a two-letter code. None for what is no code.
#[must_use]
#[uniffi::export]
pub fn sign_style(country_code: &str) -> Option<SignStyle> {
    dw_route::SignStyle::of(country_code).map(SignStyle::from)
}

/// The low emission zone coming up, or the one the vehicle is in.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LowEmission {
    /// To where it starts, in meters. Zero inside it.
    pub distance_m: f64,
    pub name: Option<String>,
}

/// A low emission zone on the loaded route, by how far along it.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ZoneOnRoute {
    pub from_m: f64,
    pub to_m: f64,
    pub name: Option<String>,
}

fn line_of(gpx: &[u8]) -> Result<dw_geo::Polyline, CoreError> {
    let file = DrawnFile::from_bytes(gpx)?;
    let drawn = file.lines.into_iter().next();
    Ok(drawn.ok_or(dw_route::RouteError::NoLine)?.line)
}

/// What to ask the map service about the street lights of a route file. None for a route too
/// long to ask about. To be asked only at night.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file holds no line.
#[uniffi::export]
pub fn lit_query(gpx: &[u8]) -> Result<Option<String>, CoreError> {
    Ok(dw_route::lit_query(&line_of(gpx)?))
}

/// How much of a route has street lights, by what the map says.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct LitShare {
    /// From 0 to 1, of the length of the route.
    pub lit: f64,
    /// The share the map says either way.
    pub told: f64,
}

/// Reads the answer to [`lit_query`] for the same route file.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file holds no line or the answer is not one of the map
/// service.
#[uniffi::export]
pub fn lit_share(gpx: &[u8], answer: &[u8]) -> Result<LitShare, CoreError> {
    let share = dw_route::read_lit(answer, &line_of(gpx)?)?;
    Ok(LitShare {
        lit: share.lit,
        told: share.told,
    })
}

/// A low emission zone that at least one of the routes offered enters.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct EmissionZone {
    /// Its boundaries, for [`crate::keep_off_zones`]. Empty when no way around it can be asked for.
    pub outlines: Vec<Vec<Point>>,
    /// The routes that enter it, by their place in the list asked about.
    pub routes: Vec<u32>,
    /// They enter a part of it that holds no place of the trip, so another way could stay out.
    pub avoidable: bool,
}

fn lines_of(routes: &[Vec<u8>]) -> Result<Vec<dw_geo::Polyline>, CoreError> {
    routes.iter().map(|gpx| line_of(gpx)).collect()
}

/// What to ask the map service about the low emission zones around the route files offered. None
/// for no route.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when a file holds no line.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn emission_zones_query(routes: Vec<Vec<u8>>) -> Result<Option<String>, CoreError> {
    Ok(zones_entered_query(&lines_of(&routes)?))
}

/// Reads the answer to [`emission_zones_query`] for the same route files, or for others between
/// the same `places`, which are all those of the trip.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when a file holds no line or the answer is not one of the map
/// service.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn emission_zones(
    routes: Vec<Vec<u8>>,
    answer: &[u8],
    places: Vec<Point>,
) -> Result<Vec<EmissionZone>, CoreError> {
    let zones = read_zones_entered(answer, &lines_of(&routes)?, &crate::places(places)?)?;
    let point = |at: &LatLng| Point {
        lat: at.lat(),
        lng: at.lng(),
    };
    Ok(zones
        .into_iter()
        .map(|zone| EmissionZone {
            outlines: zone
                .areas
                .iter()
                .map(|area| area.corners().iter().map(point).collect())
                .collect(),
            routes: zone
                .routes
                .into_iter()
                .filter_map(|index| u32::try_from(index).ok())
                .collect(),
            avoidable: zone.avoidable,
        })
        .collect())
}

/// Which of the routes offered to suggest for its lights, by its place in `shares`, the first
/// being the preferred one. None by day at `from`, and when none is clearly better lit. It is
/// only a suggestion: the driver chooses.
#[must_use]
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn better_lit_route(shares: Vec<LitShare>, from: Point, unix_ms: i64) -> Option<u32> {
    let from = LatLng::new(from.lat, from.lng).ok()?;
    if !is_night(from, unix_ms) {
        return None;
    }
    let shares: Vec<RouteLitShare> = shares
        .iter()
        .map(|share| RouteLitShare {
            lit: share.lit,
            told: share.told,
        })
        .collect();
    dw_route::better_lit(&shares).and_then(|index| u32::try_from(index).ok())
}

impl State {
    /// Hands the rules of the loaded route to a trip that follows that route.
    pub(crate) fn follow_rules(&mut self, now_ms: u64) {
        let driving = self.is_on_loaded_route();
        if let Some(rules) = self.rules.clone().filter(|_| driving) {
            self.take(Input::SetRoadRules(rules), now_ms);
        }
    }
}

fn zones_of(rules: &RoadRules) -> Vec<ZoneOnRoute> {
    rules
        .low_emission
        .iter()
        .map(|zone| ZoneOnRoute {
            from_m: Meters::get(zone.from),
            to_m: Meters::get(zone.to),
            name: zone.name.as_deref().map(str::to_owned),
        })
        .collect()
}

/// What the rules along a route have to tell before it is driven.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RulesOnRoute {
    pub zones: Vec<ZoneOnRoute>,
    pub tolls: Tolls,
}

#[uniffi::export]
impl Core {
    /// The date and time, as milliseconds since 1970 UTC, and the offset of the local clock
    /// from UTC in minutes. To be told when a trip starts and when the zone or the clock
    /// changes. Until then no limit of some hours holds and the sun dazzles nobody.
    pub fn set_clock(&self, unix_ms: i64, utc_offset_min: i16, now_ms: u64) -> Update {
        let input = Input::SetClock {
            unix_ms,
            utc_offset_min,
        };
        advance(&mut self.lock(), input, now_ms)
    }

    /// What to ask the map service for the limits of some hours, the low emission zones and the tolls of
    /// the route of a `load`. Absent when it is not the loaded one.
    #[must_use]
    pub fn road_rules_query(&self, load: u64) -> Option<String> {
        let route = self.route_of(load).ok()?;
        Some(road_rules_query(route.line()))
    }

    /// Takes the answer to [`Self::road_rules_query`], also on a trip under way, with what the
    /// driver paid at tolls before. Answers with what of it there is to tell before the drive.
    ///
    /// # Errors
    /// [`CoreError::NoRoute`] with no route loaded, [`CoreError::OtherRoute`] when another was
    /// loaded since, and [`CoreError::BadRouteFile`] when the answer is not one of the map
    /// service.
    pub fn set_road_rules(
        &self,
        load: u64,
        answer: &[u8],
        own: Vec<OwnToll>,
        now_ms: u64,
    ) -> Result<RulesOnRoute, CoreError> {
        let route = self.route_of(load)?;
        // Read with the core free: a position must not wait for it.
        let mut rules = read_road_rules(answer, route.line())?;
        rules.price_tolls(&own_prices(own));
        let told = RulesOnRoute {
            zones: zones_of(&rules),
            tolls: dw_route::Tolls::of(rules.tolls.clone()).into(),
        };
        let rules = Arc::new(rules);
        let mut state = self.lock();
        if state.load != load {
            return Err(CoreError::OtherRoute);
        }
        state.rules = Some(rules);
        state.between(now_ms, |state| state.follow_rules(now_ms));
        drop(state);
        Ok(told)
    }

    /// Whether speed cameras near the route, not on it, are told of.
    pub fn set_nearby_camera_alerts(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::NearbyCameras, on, now_ms)
    }

    /// Whether a speed camera is said only to a driver over its limit. It is shown either way.
    pub fn set_cameras_only_over(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::CamerasOnlyOver, on, now_ms)
    }

    /// Whether the limits of some hours or days take the place of the usual one.
    pub fn set_timed_limits(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::TimedLimits, on, now_ms)
    }

    /// Whether the driver is warned of school zones.
    pub fn set_school_alerts(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::SchoolZones, on, now_ms)
    }

    /// Whether the driver is warned of low emission zones.
    pub fn set_low_emission_alerts(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::LowEmissionZones, on, now_ms)
    }

    /// Whether the driver is told of a toll ahead.
    pub fn set_toll_alerts(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::Tolls, on, now_ms)
    }

    /// Whether the price of a toll is said too, where it is known.
    pub fn set_toll_prices_said(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::TollPrices, on, now_ms)
    }

    /// Whether a kind of road alert is said, and not only shown.
    pub fn set_alert_sound(&self, kind: AlertSound, said: bool, now_ms: u64) -> Update {
        let input = Input::SetAlertSound(kind.into(), said);
        advance(&mut self.lock(), input, now_ms)
    }

    /// Whether leaving the route and coming back to it is said. The screen shows it either way.
    pub fn set_leaving_said(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::LeavingSaid, on, now_ms)
    }

    /// Whether the driver is told of the low sun ahead.
    pub fn set_sun_glare_alerts(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::SunGlare, on, now_ms)
    }

    /// Whether street names are said only by a voice of the language of the country.
    pub fn set_local_names(&self, on: bool, now_ms: u64) -> Update {
        self.set_assist(Assist::LocalNames, on, now_ms)
    }

    /// Closes a notice of the drive: it is not shown again while it lasts.
    pub fn close_notice(&self, notice: DriveNotice, now_ms: u64) -> Update {
        let notice = match notice {
            DriveNotice::Camera => Notice::Camera,
            DriveNotice::Hazard => Notice::Hazard,
            DriveNotice::AverageZone => Notice::AverageZone,
            DriveNotice::LowEmission => Notice::LowEmission,
            DriveNotice::School => Notice::School,
            DriveNotice::Carpool => Notice::Carpool,
            DriveNotice::LowSun => Notice::LowSun,
            DriveNotice::Toll => Notice::Toll,
        };
        advance(&mut self.lock(), Input::CloseNotice(notice), now_ms)
    }
}

/// A notice of the drive that can be closed.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum DriveNotice {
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

impl Core {
    fn set_assist(&self, assist: Assist, on: bool, now_ms: u64) -> Update {
        advance(&mut self.lock(), Input::SetAssist(assist, on), now_ms)
    }
}

/// The side of the road a destination is on, as seen arriving.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ArrivalSide {
    Left,
    Right,
}

/// The side `destination` stands on at the end of a route, given the last points of its line.
/// Absent when it cannot be told.
#[uniffi::export]
#[must_use]
pub fn arrival_side(line_end: Vec<Point>, destination: Point) -> Option<ArrivalSide> {
    let line: Option<Vec<dw_geo::LatLng>> = line_end
        .into_iter()
        .map(|point| dw_geo::LatLng::new(point.lat, point.lng).ok())
        .collect();
    let destination = dw_geo::LatLng::new(destination.lat, destination.lng).ok()?;
    match dw_nav::arrival_side(&line?, destination)? {
        dw_nav::Side::Left => Some(ArrivalSide::Left),
        dw_nav::Side::Right => Some(ArrivalSide::Right),
        dw_nav::Side::Ahead | dw_nav::Side::Behind => None,
    }
}

/// The last piece of a trip, on foot. An estimate: no path was looked up.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct Walk {
    /// In a straight line.
    pub distance_m: f64,
    pub seconds: f64,
    /// Which way it is, in eighths of a turn from north: 2 is east.
    pub eighth: u8,
}

/// The walk between two points. Absent for a place already reached or too far to walk to.
#[uniffi::export]
#[must_use]
pub fn walk_to(from: Point, to: Point) -> Option<Walk> {
    let from = dw_geo::LatLng::new(from.lat, from.lng).ok()?;
    let to = dw_geo::LatLng::new(to.lat, to.lng).ok()?;
    dw_nav::walk(from, to).map(|walk| Walk {
        distance_m: walk.distance_m,
        seconds: walk.seconds,
        eighth: walk.eighth,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{CoreEvent, LocationFix};

    /// About 1.1 km east from the MASP, written as the app writes a road route.
    fn route_file() -> Vec<u8> {
        let shape = dw_geo::encode(
            &[
                LatLng::new(-23.561_4, -46.655_9).unwrap(),
                LatLng::new(-23.561_4, -46.650_9).unwrap(),
                LatLng::new(-23.558_4, -46.650_9).unwrap(),
            ],
            6,
        )
        .unwrap();
        let answer = format!(
            r#"{{"trip":{{"legs":[{{"shape":"{shape}","maneuvers":[{{"type":15,"begin_shape_index":1,"lanes":[{{"directions":8,"active":8}},{{"directions":2}}]}}]}}]}}}}"#
        );
        let choices = dw_route::road_choices(
            answer.as_bytes(),
            None,
            &[],
            dw_route::RouteOptions::default(),
        )
        .unwrap();
        choices[0].gpx.clone().into_bytes()
    }

    fn fix(lng: f64, time_ms: u64) -> LocationFix {
        LocationFix {
            lat: -23.561_4,
            lng,
            accuracy_m: 5.0,
            speed_mps: Some(10.0),
            bearing_deg: Some(90.0),
            time_ms,
        }
    }

    #[test]
    fn the_lanes_and_the_low_emission_zone_of_a_route_reach_the_screen() {
        let core = Core::new("en").unwrap();
        let load = core.load_route(&route_file(), false).unwrap().load;
        assert!(
            core.road_rules_query(load)
                .unwrap()
                .contains("low_emission_zone")
        );
        assert_eq!(core.road_rules_query(load + 1), None);
        // A boundary around the start of the route.
        let zone = r#"{"elements":[{"type":"way","id":1,"tags":{"boundary":"low_emission_zone","name":"Centro"},"geometry":[
            {"lat":-23.57,"lon":-46.66},{"lat":-23.57,"lon":-46.654},{"lat":-23.55,"lon":-46.654},
            {"lat":-23.55,"lon":-46.66},{"lat":-23.57,"lon":-46.66}]}]}"#;
        let zones = core
            .set_road_rules(load, zone.as_bytes(), Vec::new(), 0)
            .unwrap()
            .zones;
        assert_eq!(zones[0].name.as_deref(), Some("Centro"));
        assert!(matches!(
            core.set_road_rules(load + 1, zone.as_bytes(), Vec::new(), 0),
            Err(CoreError::OtherRoute)
        ));
        assert!(matches!(
            core.set_road_rules(load, b"{}", Vec::new(), 0),
            Err(CoreError::BadRouteFile { .. })
        ));

        core.start_trip(0).unwrap();
        let update = core.location(fix(-46.655_5, 1_000), 1_000);

        assert!(update.events.contains(&CoreEvent::LowEmissionAhead));
        let drive = update.drive.unwrap();
        assert_eq!(drive.low_emission.unwrap().distance_m, 0.0);
        let lanes = drive.next.unwrap().lanes;
        assert_eq!(lanes.len(), 2);
        assert_eq!(lanes[0].use_arrow, Some(LaneArrow::Left));
        assert!(lanes[0].preferred);
        assert_eq!(lanes[1].arrows, [LaneArrow::Through]);
    }

    #[test]
    fn rules_that_came_before_the_trip_took_the_new_route_reach_it() {
        let core = Core::new("en").unwrap();
        core.load_route(&route_file(), false).unwrap();
        core.start_trip(0).unwrap();
        let load = core.load_route(&route_file(), false).unwrap().load;
        let zone = r#"{"elements":[{"type":"way","id":1,"tags":{"boundary":"low_emission_zone"},"geometry":[
            {"lat":-23.57,"lon":-46.66},{"lat":-23.57,"lon":-46.654},{"lat":-23.55,"lon":-46.654},
            {"lat":-23.55,"lon":-46.66},{"lat":-23.57,"lon":-46.66}]}]}"#;
        core.set_road_rules(load, zone.as_bytes(), Vec::new(), 0)
            .unwrap();
        core.follow_loaded_route(500, true).unwrap();
        let update = core.location(fix(-46.655_5, 1_000), 1_000);
        assert!(update.drive.unwrap().low_emission.is_some());
    }

    #[test]
    fn a_better_lit_route_is_suggested_at_night_only() {
        let share = |lit| LitShare { lit, told: 0.9 };
        let from = Point {
            lat: -23.561_4,
            lng: -46.655_9,
        };
        // 2026-12-24 at 03:00 and at 15:00 UTC: night and day in São Paulo.
        let night = 1_798_081_200_000;
        let day = night + 12 * 3_600_000;
        let shares = vec![share(0.2), share(0.8)];
        assert_eq!(better_lit_route(shares.clone(), from, night), Some(1));
        assert_eq!(better_lit_route(shares, from, day), None);
    }

    #[test]
    fn a_file_with_no_line_and_a_code_of_no_country_are_refused() {
        assert!(lit_query(b"nothing").is_err());
        assert!(lit_query(&route_file()).unwrap().unwrap().contains("[lit]"));
        assert!(lit_share(&route_file(), b"{}").is_err());
        assert_eq!(sign_style("us"), Some(SignStyle::Mutcd));
        assert_eq!(sign_style("??"), None);
    }
}
