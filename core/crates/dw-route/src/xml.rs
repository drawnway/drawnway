//! What the route file readers share. Files are untrusted: size, node count and every number
//! are checked, and document type definitions are refused, so entities cannot be expanded.

use dw_geo::{LatLng, Polyline};
use roxmltree::{Document, Node, ParsingOptions};

use crate::{DrawnFile, DrawnLine, RouteError, gpx, kml};

/// Longest line accepted, two and a half times around the Earth.
const MAX_LINE_KM: u32 = 100_000;
/// Largest file accepted. Reading takes about six times the file size in memory at its peak
/// (245 MB measured for 32 MiB), which a phone may not give. 16 MiB still holds some 270,000
/// points with elevation: days of driving recorded once a second.
const MAX_BYTES: usize = 16 * 1024 * 1024;
/// Largest number of XML nodes accepted.
const MAX_NODES: u32 = 4_000_000;
/// Names longer than this are cut. They are shown in lists, not stored as documents.
pub(crate) const MAX_NAME_CHARS: usize = 120;
/// How a zip archive starts. A KMZ file is one.
const ZIP_MAGIC: &[u8] = b"PK\x03\x04";

impl DrawnFile {
    /// Reads a route file of any kind this crate knows, told apart by its root element: GPX
    /// or KML.
    ///
    /// # Errors
    /// Those of [`DrawnFile::from_gpx`] and [`DrawnFile::from_kml`],
    /// [`RouteError::Compressed`] for a KMZ archive, and [`RouteError::UnknownFormat`] for
    /// XML that is neither.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, RouteError> {
        with_document(bytes, |document| {
            let root = document.root_element();
            match root.tag_name().name() {
                "gpx" => gpx::read(root),
                "kml" => kml::read(root),
                _ => Err(RouteError::UnknownFormat),
            }
        })
    }
}

/// Parses the bytes within the limits and hands the document to `read`.
pub(crate) fn with_document<T>(
    bytes: &[u8],
    read: impl FnOnce(&Document<'_>) -> Result<T, RouteError>,
) -> Result<T, RouteError> {
    if bytes.len() > MAX_BYTES {
        return Err(RouteError::TooLarge {
            size: bytes.len(),
            limit: MAX_BYTES,
        });
    }
    if bytes.starts_with(ZIP_MAGIC) {
        return Err(RouteError::Compressed);
    }
    let text = std::str::from_utf8(bytes).map_err(RouteError::NotText)?;
    let options = ParsingOptions {
        allow_dtd: false,
        nodes_limit: MAX_NODES,
        ..ParsingOptions::default()
    };
    let document = Document::parse_with_options(text, options)
        .map_err(|error| RouteError::Xml(Box::new(error)))?;
    read(&document)
}

/// Adds the line when it has something to follow. A line with a single place is not an error
/// in the file, only nothing to follow.
pub(crate) fn push_line(
    lines: &mut Vec<DrawnLine>,
    name: Option<String>,
    positions: Vec<LatLng>,
) -> Result<(), RouteError> {
    if let Ok(line) = Polyline::new(positions) {
        check_length(&line)?;
        lines.push(DrawnLine { name, line });
    }
    Ok(())
}

/// Refuses a line no vehicle could drive. Everything done with a line afterwards costs time in
/// proportion to its length, so an absurd one must not get that far.
pub(crate) fn check_length(line: &Polyline) -> Result<(), RouteError> {
    if line.length().get() > f64::from(MAX_LINE_KM) * 1_000.0 {
        return Err(RouteError::TooLong {
            limit_km: MAX_LINE_KM,
        });
    }
    Ok(())
}

pub(crate) fn elements<'a, 'input: 'a>(
    node: Node<'a, 'input>,
) -> impl Iterator<Item = Node<'a, 'input>> {
    node.children().filter(Node::is_element)
}

pub(crate) trait LocalName {
    fn has_tag_name_local(&self, name: &str) -> bool;
}

impl LocalName for Node<'_, '_> {
    /// Versions of a format use different namespaces, and some writers use none.
    fn has_tag_name_local(&self, name: &str) -> bool {
        self.tag_name().name() == name
    }
}

pub(crate) fn name_of(node: Node<'_, '_>) -> Option<String> {
    let text = elements(node)
        .find(|child| child.has_tag_name_local("name"))?
        .text()?
        .trim();
    if text.is_empty() {
        return None;
    }
    Some(
        text.chars()
            .filter(|c| !c.is_control())
            .take(MAX_NAME_CHARS)
            .collect(),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    const LINE: &str =
        "<trk><trkseg><trkpt lat=\"0\" lon=\"0\"/><trkpt lat=\"0\" lon=\"1\"/></trkseg></trk>";

    #[test]
    fn tells_the_formats_apart_by_the_root_element() {
        let gpx = format!("<gpx>{LINE}</gpx>");
        assert_eq!(
            DrawnFile::from_bytes(gpx.as_bytes()).unwrap().lines.len(),
            1
        );
        let kml = "<kml><Placemark><LineString><coordinates>0,0 1,0</coordinates></LineString></Placemark></kml>";
        assert_eq!(
            DrawnFile::from_bytes(kml.as_bytes()).unwrap().lines.len(),
            1
        );
    }

    #[test]
    fn other_xml_and_archives_get_their_own_errors() {
        assert!(matches!(
            DrawnFile::from_bytes(b"<html/>"),
            Err(RouteError::UnknownFormat)
        ));
        assert!(matches!(
            DrawnFile::from_bytes(b"PK\x03\x04rest of a kmz"),
            Err(RouteError::Compressed)
        ));
    }
}
