//! Plate driving restrictions across the interface. The rules file is fetched by the shell and
//! handed in with every question, so the core keeps no copy that could grow old.

use dw_geo::{LatLng, Polygon};
use dw_route::{
    RestrictedVehicle, RestrictionRules, RestrictionsError, expected_duration_ms, off_zones,
    plate_last_digit,
};

use crate::{Core, Point, VehicleKind, VehicleSize, chain};

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum RestrictionError {
    #[error("no route is loaded")]
    NoRoute,
    /// The file as a whole cannot be used. The shell should download it again.
    #[error("the restriction rules could not be read: {reason}")]
    BadRules { reason: String },
}

impl From<RestrictionsError> for RestrictionError {
    fn from(error: RestrictionsError) -> Self {
        Self::BadRules {
            reason: chain(&error),
        }
    }
}

/// A zone the route is inside of while the plate is restricted there.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RestrictedZone {
    pub zone_id: String,
    pub name: String,
    /// Where along the route the vehicle is first inside and restricted.
    pub along_m: f64,
    /// The hours of the window in minutes of the zone's local day. An `end_min` not above
    /// `start_min` is on the day after.
    pub start_min: u16,
    pub end_min: u16,
    /// When that window is over, in milliseconds since 1970 UTC.
    pub ends_unix_ms: i64,
    /// The boundary is a rough drawing, so the warning should not sound exact.
    pub approximate: bool,
    /// The boundary, for [`keep_off_zones`]. Empty when no way around it can be asked for.
    pub outline: Vec<Point>,
}

/// The body of a route request kept out of whole zones, however large. Only for the engine on
/// the device: the public service does not take areas of this size. Absent when a place of the
/// request is inside a zone, or a zone is not one the core gave.
#[uniffi::export]
#[must_use]
pub fn keep_off_zones(body: &str, zones: Vec<Vec<Point>>) -> Option<String> {
    let area = |outline: Vec<Point>| {
        let corners: Option<Vec<LatLng>> = outline
            .into_iter()
            .map(|corner| LatLng::new(corner.lat, corner.lng).ok())
            .collect();
        Polygon::zone(corners?).ok()
    };
    let zones: Option<Vec<Polygon>> = zones.into_iter().map(area).collect();
    off_zones(body, &zones?)
}

/// A zone on the route whose rule ran out: the screen says it does not know, not that it is free.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct UnknownZone {
    pub zone_id: String,
    pub name: String,
    pub along_m: f64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Restrictions {
    /// In the order the route meets them. Empty also for a plate with no digit.
    pub zones: Vec<RestrictedZone>,
    pub out_of_date: Vec<UnknownZone>,
    /// Download the file again from this moment on. Absent for a file with no zones.
    pub rules_expire_unix_ms: Option<i64>,
}

/// From when a rules file is out of date, in milliseconds since 1970 UTC. It needs no route, so
/// the shell can ask when it starts.
///
/// # Errors
/// [`RestrictionError::BadRules`] when the file cannot be used.
#[uniffi::export]
pub fn restriction_rules_expire_at(rules: &[u8]) -> Result<Option<i64>, RestrictionError> {
    Ok(RestrictionRules::from_bytes(rules)?.expires_unix_ms())
}

/// What the zones of a rules file are called, for the screen to say what is covered.
///
/// # Errors
/// [`RestrictionError::BadRules`] when the file cannot be used.
#[uniffi::export]
pub fn restriction_rules_names(rules: &[u8]) -> Result<Vec<String>, RestrictionError> {
    let rules = RestrictionRules::from_bytes(rules)?;
    Ok(rules.names().into_iter().map(str::to_owned).collect())
}

#[uniffi::export]
impl Core {
    /// What the plate restricts on a drive of the loaded route that starts at `unix_ms`,
    /// milliseconds since 1970 UTC and not the monotonic clock of the trip calls. The drive is
    /// taken to go at city pace over the whole line, so ask before the trip starts. Call it
    /// from a background thread. `vehicle_kind` and `vehicle` are what a road route is asked
    /// with, and decide which rules hold.
    ///
    /// # Errors
    /// [`RestrictionError::NoRoute`] with no route loaded, and
    /// [`RestrictionError::BadRules`] when the file cannot be used.
    pub fn restrictions(
        &self,
        rules: &[u8],
        plate: &str,
        vehicle_kind: VehicleKind,
        vehicle: Option<VehicleSize>,
        unix_ms: i64,
    ) -> Result<Restrictions, RestrictionError> {
        let rules = RestrictionRules::from_bytes(rules)?;
        // The lock is released before the geometry work, so position updates are not held up.
        let route = self.lock().route.clone().ok_or(RestrictionError::NoRoute)?;
        let line = route.line();
        let found = rules.check(
            plate_last_digit(plate),
            RestrictedVehicle::of(vehicle_kind.into(), vehicle.and_then(VehicleSize::checked)),
            line,
            unix_ms,
            expected_duration_ms(line.length()),
        );
        Ok(Restrictions {
            zones: found
                .hits
                .into_iter()
                .map(|hit| RestrictedZone {
                    zone_id: hit.zone_id,
                    name: hit.name,
                    along_m: hit.along.get(),
                    start_min: hit.start_min,
                    end_min: hit.end_min,
                    ends_unix_ms: hit.ends_unix_ms,
                    approximate: hit.coarse,
                    outline: Polygon::zone(hit.outline)
                        .map(|zone| zone.corners().iter().copied().map(Into::into).collect())
                        .unwrap_or_default(),
                })
                .collect(),
            out_of_date: found
                .out_of_date
                .into_iter()
                .map(|zone| UnknownZone {
                    zone_id: zone.zone_id,
                    name: zone.name,
                    along_m: zone.along.get(),
                })
                .collect(),
            rules_expire_unix_ms: rules.expires_unix_ms(),
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A ring of 64 corners about 17 km across, as large as the one of a big city.
    fn city_zone() -> Vec<Point> {
        (0..64)
            .map(|step| {
                let turn = f64::from(step) * std::f64::consts::TAU / 64.0;
                Point {
                    lat: 0.08 * turn.sin(),
                    lng: 0.5 + 0.08 * turn.cos(),
                }
            })
            .collect()
    }

    #[test]
    fn the_zone_of_a_whole_city_can_be_gone_around() {
        let body = r#"{"locations":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":1.0}]}"#;
        let asked = keep_off_zones(body, vec![city_zone()]).unwrap();
        assert!(asked.contains("exclude_polygons"));

        let inside = r#"{"locations":[{"lat":0.0,"lon":0.0},{"lat":0.0,"lon":0.5}]}"#;
        assert_eq!(keep_off_zones(inside, vec![city_zone()]), None);
    }

    const RULES: &[u8] = br#"{"version":1,"zones":[{
        "id":"xx-test","name":"Test zone","country":"BR","source":"https://example.org",
        "valid_from":"2020-01-01","valid_until":"2027-12-31","utc_offset_min":0,
        "precision":"coarse",
        "polygon":[[-0.1,-0.1],[-0.1,0.1],[0.1,0.1],[0.1,-0.1]],
        "windows":[{"weekday":"thu","start_min":0,"end_min":1440}],
        "digits":{"thu":[3]},"suspended":[],"holidays":[]}]}"#;

    const GPX: &[u8] = br#"<gpx><trk><trkseg>
        <trkpt lat="0.0" lon="0.0"/><trkpt lat="0.0" lon="0.05"/>
        </trkseg></trk></gpx>"#;

    #[test]
    fn a_loaded_route_is_checked_against_the_plate() {
        let core = Core::new("en").unwrap();
        assert!(matches!(
            core.restrictions(RULES, "ABC1D23", VehicleKind::Car, None, 0),
            Err(RestrictionError::NoRoute)
        ));
        core.load_route(GPX, false).unwrap();
        // Noon of Thursday, 2026-12-17.
        let thursday = 1_797_508_800_000;
        let found = core
            .restrictions(RULES, "ABC1D23", VehicleKind::Car, None, thursday)
            .unwrap();
        assert_eq!(found.zones[0].zone_id, "xx-test");
        assert!(found.zones[0].approximate);
        assert_eq!(
            found.rules_expire_unix_ms,
            restriction_rules_expire_at(RULES).unwrap()
        );
        assert_eq!(
            core.restrictions(RULES, "ABC1D24", VehicleKind::Car, None, thursday)
                .unwrap()
                .zones,
            []
        );
        assert!(matches!(
            core.restrictions(b"nothing", "ABC1D23", VehicleKind::Car, None, 0),
            Err(RestrictionError::BadRules { .. })
        ));
    }
}
