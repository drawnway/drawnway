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

    /// The region a point is in, when it is in one.
    #[must_use]
    pub fn at(&self, point: Point) -> Option<String> {
        let at = LatLng::new(point.lat, point.lng).ok()?;
        self.regions
            .iter()
            .find(|region| region.holds(at))
            .map(|region| region.id.clone())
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
