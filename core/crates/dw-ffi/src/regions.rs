//! The regions that can be kept on the device whole, as the shell downloads and uses them.

use std::sync::Arc;

use dw_geo::{Area, LatLng};

use crate::{MapArea, Point, chain};

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum RegionListError {
    /// The file as a whole cannot be used. The shell keeps the one it had.
    #[error("the region list could not be read: {reason}")]
    BadList { reason: String },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RegionFileKind {
    /// What routes are calculated from.
    Roads,
    /// What the map is drawn from.
    Map,
    /// Streets and places, to search by name.
    Places,
}

/// One file to download. `path` is under the address the app downloads from.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RegionFile {
    pub kind: RegionFileKind,
    pub path: String,
    pub bytes: u64,
    pub unpacked: u64,
    /// Of the file as downloaded, in lower case.
    pub sha256: String,
}

/// What the map knows of a region. The shares are of the length of the main roads, in percent.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct RegionCoverage {
    pub limits: u8,
    pub lanes: u8,
    pub lit: u8,
    pub surface: u8,
    pub width: u8,
    pub cameras: u32,
    pub signals: u32,
    pub tolls: u32,
}

impl From<dw_route::RegionCoverage> for RegionCoverage {
    fn from(known: dw_route::RegionCoverage) -> Self {
        Self {
            limits: known.limits,
            lanes: known.lanes,
            lit: known.lit,
            surface: known.surface,
            width: known.width,
            cameras: known.cameras,
            signals: known.signals,
            tolls: known.tolls,
        }
    }
}

/// A part of the world that is kept on the device as one thing.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RegionEntry {
    pub id: String,
    /// Two letters, as in ISO 3166.
    pub country: String,
    pub name: String,
    /// The day its data was made. A later day compares greater.
    pub made: String,
    pub files: Vec<RegionFile>,
    /// None for a region made before it was counted.
    #[uniffi(default = None)]
    pub coverage: Option<RegionCoverage>,
}

/// The published list, read once and asked many times.
#[derive(Debug, uniffi::Object)]
pub struct RegionList {
    regions: Vec<dw_route::Region>,
}

#[uniffi::export]
impl RegionList {
    /// Reads the published file.
    ///
    /// # Errors
    /// [`RegionListError::BadList`] when it is not a list this app reads.
    #[uniffi::constructor]
    pub fn read(bytes: &[u8]) -> Result<Arc<Self>, RegionListError> {
        let regions = dw_route::read_regions(bytes).map_err(|error| RegionListError::BadList {
            reason: chain(&error),
        })?;
        Ok(Arc::new(Self { regions }))
    }

    #[must_use]
    pub fn entries(&self) -> Vec<RegionEntry> {
        self.regions.iter().map(entry).collect()
    }

    /// The region a point is in, when it is in one. A region may be listed with no hole for one
    /// that lies inside it, and there the inner one is meant.
    #[must_use]
    pub fn at(&self, point: Point) -> Option<String> {
        let at = LatLng::new(point.lat, point.lng).ok()?;
        self.regions
            .iter()
            .filter(|region| region.holds(at))
            .min_by(|a, b| a.extent().total_cmp(&b.extent()))
            .map(|region| region.id.clone())
    }

    /// The lines around a region, to draw it on a map. Empty for one not listed.
    #[must_use]
    pub fn outline(&self, region: &str) -> Vec<Vec<Point>> {
        let known = self.regions.iter().find(|known| known.id == region);
        let rings = known.map(dw_route::Region::outline).unwrap_or_default();
        let point = |at: &LatLng| Point {
            lat: at.lat(),
            lng: at.lng(),
        };
        rings
            .iter()
            .map(|ring| ring.iter().map(point).collect())
            .collect()
    }

    /// The region, of those `kept` on the device, whose files can answer a request to the
    /// router, as the core wrote it.
    #[must_use]
    #[expect(
        clippy::needless_pass_by_value,
        reason = "UniFFI hands lists over by value"
    )]
    pub fn answering(&self, request: &str, kept: Vec<String>) -> Option<String> {
        self.regions
            .iter()
            .find(|region| kept.contains(&region.id) && region.answers(request))
            .map(|region| region.id.clone())
    }

    /// Whether a map tile lies inside a region.
    #[must_use]
    pub fn holds_tile(&self, region: &str, zoom: u8, column: u32, row: u32) -> bool {
        self.regions
            .iter()
            .any(|known| known.id == region && known.holds_tile(zoom, column, row))
    }

    /// Whether every map tile a screen showing `area` needs lies inside a region.
    #[must_use]
    pub fn holds_view(&self, region: &str, area: MapArea) -> bool {
        Area::new(area.south, area.west, area.north, area.east).is_some_and(|area| {
            self.regions
                .iter()
                .any(|known| known.id == region && known.holds_view(&area))
        })
    }
}

fn entry(region: &dw_route::Region) -> RegionEntry {
    let file = |file: &dw_route::RegionFile| RegionFile {
        kind: match file.kind {
            dw_route::RegionFileKind::Roads => RegionFileKind::Roads,
            dw_route::RegionFileKind::Map => RegionFileKind::Map,
            dw_route::RegionFileKind::Places => RegionFileKind::Places,
        },
        path: file.path.clone(),
        bytes: file.bytes,
        unpacked: file.unpacked,
        sha256: file.sha256.clone(),
    };
    RegionEntry {
        id: region.id.clone(),
        country: region.country.clone(),
        name: region.name.clone(),
        made: region.made.clone(),
        coverage: region.coverage.map(Into::into),
        files: region.files.iter().map(file).collect(),
    }
}

/// A route request with its stops in the best order, and that order: each stop as the place it
/// had in the request before.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OrderedRequest {
    pub request: String,
    pub order: Vec<u32>,
}

/// What to ask the router first when it cannot order stops by itself. None when the request
/// has no stops to put in order.
#[uniffi::export]
#[must_use]
pub fn stop_times_request(request: &str) -> Option<String> {
    dw_route::matrix_request(request)
}

/// The request with its stops in the order that takes the least time, from the answer to
/// [`stop_times_request`].
#[uniffi::export]
#[must_use]
pub fn in_best_order(request: &str, times: &[u8]) -> Option<OrderedRequest> {
    let ordered = dw_route::best_order(request, times)?;
    Some(OrderedRequest {
        request: ordered.request,
        order: ordered
            .order
            .into_iter()
            .filter_map(|stop| u32::try_from(stop).ok())
            .collect(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_region_inside_another_is_the_one_a_point_is_in() {
        let region = |id: &str, from: u8, to: u8| {
            let hash = "0".repeat(64);
            format!(
                r#"{{"id":"{id}","country":"AA","name":"{id}","made":"2026-12-24",
                "outline":[[[{from},{from}],[{to},{from}],[{to},{to}],[{from},{to}],[{from},{from}]]],
                "files":[{{"kind":"roads","path":"r/{id}","bytes":1,"unpacked":1,"sha256":"{hash}"}}]}}"#
            )
        };
        let list = format!(
            r#"{{"format":1,"regions":[{},{}]}}"#,
            region("aa-around", 0, 9),
            region("aa-inner", 4, 5)
        );
        let list = RegionList::read(list.as_bytes()).unwrap();
        let at = |lat, lng| list.at(Point { lat, lng });
        assert_eq!(at(4.5, 4.5).as_deref(), Some("aa-inner"));
        assert_eq!(at(1.0, 1.0).as_deref(), Some("aa-around"));
        assert_eq!(at(20.0, 1.0), None);
        assert_eq!(list.outline("aa-inner").concat().len(), 4);
        assert_eq!(list.outline("aa-none").len(), 0);
    }
}
