//! The unlit crossings and turns of the alternatives of one calculation.

use dw_geo::Polyline;
use dw_route::DrawnFile;

/// The line of each route file, or none of them: the counts are only asked about together.
fn lines(gpx: &[Vec<u8>]) -> Option<Vec<Polyline>> {
    gpx.iter()
        .map(|file| {
            let file = DrawnFile::from_gpx(file).ok()?;
            Some(file.lines.into_iter().next()?.line)
        })
        .collect()
}

/// The one request about all the route files of `gpx`. Absent when it cannot be asked, and
/// their counts are then unknown.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_crossings_request(gpx: Vec<Vec<u8>>) -> Option<String> {
    dw_route::crossing_count_request(&lines(&gpx)?)
}

/// The count of each route file of `gpx` in the answer to [`road_crossings_request`] for the
/// same files. A count is absent where it cannot be told, which is not zero.
#[uniffi::export]
#[must_use]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned list"
)]
pub fn road_crossing_counts(answer: &[u8], gpx: Vec<Vec<u8>>) -> Vec<Option<u32>> {
    lines(&gpx).map_or_else(
        || vec![None; gpx.len()],
        |lines| dw_route::crossing_counts(answer, &lines),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_that_cannot_be_read_have_unknown_counts() {
        let files = vec![b"not a route".to_vec(), Vec::new()];
        assert_eq!(road_crossings_request(files.clone()), None);
        assert_eq!(road_crossing_counts(b"{}", files), [None, None]);
    }
}
