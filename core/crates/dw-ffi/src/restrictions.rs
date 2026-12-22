//! Plate driving restrictions across the interface. The rules file is fetched by the shell and
//! handed in with every question, so the core keeps no copy that could grow old.

use dw_route::{
    RestrictedVehicle, RestrictionRules, RestrictionsError, expected_duration_ms, plate_last_digit,
};

use crate::{Core, VehicleKind, VehicleSize, chain};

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
