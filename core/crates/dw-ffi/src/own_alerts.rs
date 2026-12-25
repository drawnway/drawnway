//! The holes, bumps and cameras the driver marked, as other languages hand them over.

use dw_app::Input;
use dw_geo::{Bearing, LatLng};

use crate::{Core, Update, advance};

/// What the driver marked.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OwnAlertKind {
    Hole,
    Bump,
    Camera,
}

/// One mark of the driver's.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OwnAlert {
    pub id: u64,
    pub kind: OwnAlertKind,
    pub lat: f64,
    pub lng: f64,
    /// The way the vehicle went when it was marked, in degrees from north.
    pub course_deg: f64,
    /// The street it was made on, when the caller knew it. Only for the list of marks.
    #[uniffi(default = None)]
    pub street: Option<String>,
    /// The day it was made, in days since 1970-01-01, as the caller counts it.
    #[uniffi(default = None)]
    pub made_day: Option<i64>,
}

/// The mark coming up, for the screen.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct OwnAlertAhead {
    /// The id of the mark, to tell it from another of the same kind.
    pub id: u64,
    pub kind: OwnAlertKind,
    pub distance_m: f64,
}

impl From<dw_app::OwnAlertAhead> for OwnAlertAhead {
    fn from(ahead: dw_app::OwnAlertAhead) -> Self {
        Self {
            id: ahead.id,
            kind: match ahead.kind {
                dw_app::OwnAlertKind::Hole => OwnAlertKind::Hole,
                dw_app::OwnAlertKind::Bump => OwnAlertKind::Bump,
                dw_app::OwnAlertKind::Camera => OwnAlertKind::Camera,
            },
            distance_m: ahead.distance.get(),
        }
    }
}

/// None for a mark at no place on Earth.
fn taken(alert: &OwnAlert) -> Option<dw_app::OwnAlert> {
    Some(dw_app::OwnAlert {
        id: alert.id,
        kind: match alert.kind {
            OwnAlertKind::Hole => dw_app::OwnAlertKind::Hole,
            OwnAlertKind::Bump => dw_app::OwnAlertKind::Bump,
            OwnAlertKind::Camera => dw_app::OwnAlertKind::Camera,
        },
        position: LatLng::new(alert.lat, alert.lng).ok()?,
        course: Bearing::new(alert.course_deg),
    })
}

#[uniffi::export]
impl Core {
    /// The marks to tell the driver of, all of them. An empty list tells of none.
    pub fn set_own_alerts(&self, alerts: Vec<OwnAlert>, now_ms: u64) -> Update {
        let alerts = alerts
            .into_iter()
            .filter_map(|alert| taken(&alert))
            .collect();
        advance(&mut self.lock(), Input::SetOwnAlerts(alerts), now_ms)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_street_and_the_day_change_nothing_of_what_the_core_matches() {
        let bare = OwnAlert {
            id: 1,
            kind: OwnAlertKind::Hole,
            lat: 48.8584,
            lng: 2.2945,
            course_deg: 90.0,
            street: None,
            made_day: None,
        };
        let named = OwnAlert {
            street: Some("Example Street".to_owned()),
            made_day: Some(20_000),
            ..bare.clone()
        };

        assert!(taken(&bare).is_some());
        assert_eq!(taken(&bare), taken(&named));
    }
}
