//! Which kinds of road alert are said aloud. One kept quiet is still shown.

use dw_voice::{Prompt, Status};

/// A kind of road alert with a sound of its own to turn off.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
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

impl AlertSound {
    /// The kind a sentence is of. None for what is no road alert, which this never keeps back.
    fn of(prompt: &Prompt) -> Option<Self> {
        let status = match prompt {
            Prompt::Camera { .. } => return Some(Self::Cameras),
            Prompt::AverageZone { .. } => return Some(Self::AverageZones),
            Prompt::TollPrice(_) => return Some(Self::Tolls),
            Prompt::Stretch { status, .. } | Prompt::Status(status) => status,
            Prompt::Maneuver { .. } | Prompt::Place { .. } | Prompt::Weather { .. } => return None,
        };
        match status {
            Status::CameraNear | Status::DangerZone => Some(Self::Cameras),
            Status::RedLight => Some(Self::RedLights),
            Status::AverageZone | Status::AverageZoneEnd => Some(Self::AverageZones),
            Status::SpeedBump | Status::HoleAhead => Some(Self::SpeedBumps),
            Status::LevelCrossing => Some(Self::LevelCrossings),
            Status::Unpaved | Status::RoughPaving => Some(Self::RoughRoads),
            Status::LowEmissionZone => Some(Self::LowEmissionZones),
            Status::SchoolZone => Some(Self::SchoolZones),
            Status::Toll => Some(Self::Tolls),
            Status::SunGlare => Some(Self::SunGlare),
            Status::ClosedRoad => Some(Self::ClosedRoads),
            Status::FloodProne => Some(Self::Floods),
            _ => None,
        }
    }

    const fn bit(self) -> u16 {
        1 << self as u16
    }
}

/// The kinds the driver wants shown and not said. None by default.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct QuietAlerts(u16);

impl QuietAlerts {
    pub(crate) fn set(&mut self, kind: AlertSound, said: bool) {
        if said {
            self.0 &= !kind.bit();
        } else {
            self.0 |= kind.bit();
        }
    }

    pub(crate) fn keep_back(self, prompt: &Prompt) -> bool {
        AlertSound::of(prompt).is_some_and(|kind| self.0 & kind.bit() != 0)
    }
}
