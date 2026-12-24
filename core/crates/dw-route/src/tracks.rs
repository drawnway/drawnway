//! A route file that holds several lines: which there are, and one of them, or all of them
//! joined, as a file of its own.

use dw_geo::{Meters, Polyline};

use crate::{DrawnFile, DrawnLine, RouteError};

/// The most lines of a file offered to choose among. One with more is not a set of routes.
pub const MAX_TRACKS: usize = 50;

/// One line of a file, to choose among.
#[derive(Debug, Clone, PartialEq)]
pub struct Track {
    pub name: Option<String>,
    pub length: Meters,
}

/// The lines of a file, in its order, when it holds more than one. Empty for a file with one
/// line, which there is nothing to ask about.
#[must_use]
pub fn tracks(file: &DrawnFile) -> Vec<Track> {
    if file.lines.len() < 2 {
        return Vec::new();
    }
    file.lines
        .iter()
        .take(MAX_TRACKS)
        .map(|drawn| Track {
            name: drawn.name.clone(),
            length: drawn.line.length(),
        })
        .collect()
}

/// The file with only the line at `index`. The named places all stay: which line one belongs
/// to is not written anywhere.
///
/// # Errors
/// [`RouteError::NoLine`] when the file has no such line.
pub fn one_track(mut file: DrawnFile, index: usize) -> Result<DrawnFile, RouteError> {
    if index >= file.lines.len() {
        return Err(RouteError::NoLine);
    }
    file.lines = vec![file.lines.swap_remove(index)];
    Ok(file)
}

/// The file with all its lines as one, end to start in the order of the file. Between two that
/// do not touch it goes straight.
///
/// # Errors
/// [`RouteError::NoLine`] for a file with no line, and [`RouteError::Geometry`] when they make
/// no line together.
pub fn joined_tracks(mut file: DrawnFile) -> Result<DrawnFile, RouteError> {
    let name = file.lines.first().ok_or(RouteError::NoLine)?.name.clone();
    let mut points = Vec::new();
    for point in file.lines.iter().flat_map(|drawn| drawn.line.points()) {
        // Where one line ends and the next begins is one point, not a step of no length.
        if points.last() != Some(point) {
            points.push(*point);
        }
    }
    let line = Polyline::new(points).map_err(RouteError::Geometry)?;
    file.lines = vec![DrawnLine { name, line }];
    Ok(file)
}

#[cfg(test)]
mod tests {
    use super::*;

    const THREE: &str = r#"<gpx version="1.1"><wpt lat="1" lon="1"><name>Gate</name></wpt>
<trk><name>One</name><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg></trk>
<trk><name>Two</name><trkseg><trkpt lat="0" lon="0.01"/><trkpt lat="0" lon="0.03"/></trkseg></trk>
<trk><trkseg><trkpt lat="0" lon="0.04"/><trkpt lat="0" lon="0.05"/></trkseg></trk></gpx>"#;

    fn file() -> DrawnFile {
        DrawnFile::from_bytes(THREE.as_bytes()).unwrap()
    }

    #[test]
    fn a_file_with_three_lines_tells_of_all_three() {
        let found = tracks(&file());
        let names: Vec<_> = found.iter().map(|track| track.name.as_deref()).collect();
        assert_eq!(names, [Some("One"), Some("Two"), None]);
        assert!((found[1].length.get() - 2.0 * found[0].length.get()).abs() < 1.0);
    }

    #[test]
    fn a_file_with_one_line_has_nothing_to_choose() {
        assert_eq!(tracks(&one_track(file(), 0).unwrap()), []);
    }

    #[test]
    fn the_line_chosen_is_kept_as_it_was_with_the_places() {
        let whole = file();
        let chosen = one_track(file(), 1).unwrap();
        assert_eq!(chosen.lines, [whole.lines[1].clone()]);
        assert_eq!(chosen.waypoints, whole.waypoints);
        assert!(matches!(one_track(file(), 3), Err(RouteError::NoLine)));
    }

    #[test]
    fn joined_lines_keep_every_point_once_and_in_order() {
        let joined = joined_tracks(file()).unwrap();
        let east: Vec<f64> = joined.lines[0]
            .line
            .points()
            .iter()
            .map(|p| p.lng())
            .collect();
        assert_eq!(east, [0.0, 0.01, 0.03, 0.04, 0.05]);
        assert_eq!(joined.lines[0].name.as_deref(), Some("One"));
    }
}
