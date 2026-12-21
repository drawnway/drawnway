//! What the XML route file readers share, and the limits every reader keeps. Files are untrusted: size, node count and every number
//! are checked, and document type definitions are refused, so entities cannot be expanded.

use dw_geo::{GeoError, LatLng, Polyline};
use roxmltree::{Document, Node, ParsingOptions};

use crate::{DrawnLine, RouteError};

/// Longest line accepted, two and a half times around the Earth.
const MAX_LINE_KM: u32 = 100_000;
/// Largest file accepted. Reading takes about six times the file size in memory at its peak
/// (245 MB measured for 32 MiB), which a phone may not give. 16 MiB still holds some 270,000
/// points with elevation: days of driving recorded once a second.
pub(crate) const MAX_BYTES: usize = 16 * 1024 * 1024;
/// Largest number of XML nodes accepted.
const MAX_NODES: u32 = 4_000_000;
/// Names longer than this are cut. They are shown in lists, not stored as documents.
pub(crate) const MAX_NAME_CHARS: usize = 120;
/// Parses the bytes within the limits and hands the document to `read`.
pub(crate) fn with_document<T>(
    bytes: &[u8],
    read: impl FnOnce(&Document<'_>) -> Result<T, RouteError>,
) -> Result<T, RouteError> {
    check_size(bytes)?;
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

pub(crate) fn check_size(bytes: &[u8]) -> Result<(), RouteError> {
    if bytes.len() > MAX_BYTES {
        return Err(RouteError::TooLarge {
            size: bytes.len(),
            limit: MAX_BYTES,
        });
    }
    Ok(())
}

/// Adds the line when it has something to follow. A line with a single place is not an error
/// in the file, only nothing to follow.
pub(crate) fn push_line(
    lines: &mut Vec<DrawnLine>,
    name: Option<String>,
    positions: Vec<LatLng>,
) -> Result<(), RouteError> {
    match Polyline::new(positions) {
        Ok(line) => {
            check_length(&line)?;
            lines.push(DrawnLine { name, line });
            Ok(())
        }
        Err(GeoError::TooFewPoints(_)) => Ok(()),
        // Anything else is a real line this crate refuses, not a missing one.
        Err(error) => Err(RouteError::Geometry(error)),
    }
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

/// The text of the first child called `element`, cleaned for a list.
pub(crate) fn text_of(node: Node<'_, '_>, element: &str) -> Option<String> {
    let holder = elements(node).find(|child| child.has_tag_name_local(element))?;
    clean_name(&own_text(holder))
}

/// The text directly inside an element, in one piece. A comment or a CDATA section splits it
/// into several nodes, and a comment has text of its own that is not part of the value.
pub(crate) fn own_text(node: Node<'_, '_>) -> String {
    node.children()
        .filter(Node::is_text)
        .filter_map(|child| child.text())
        .collect()
}

pub(crate) fn name_of(node: Node<'_, '_>) -> Option<String> {
    text_of(node, "name")
}

/// A name fit for a list: trimmed, without control characters, bounded.
pub(crate) fn clean_name(text: &str) -> Option<String> {
    let text = text.trim();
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
