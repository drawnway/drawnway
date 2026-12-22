//! A route shared as a link, and a link opened as a route file.

use dw_route::LinkError;

#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum RouteLinkError {
    #[error("the route does not fit in a link")]
    TooLong,
    #[error("the link was made by a newer version")]
    NewerVersion,
    /// Cut short, changed, or not a route link at all.
    #[error("the link cannot be read")]
    Unreadable,
}

impl From<LinkError> for RouteLinkError {
    fn from(error: LinkError) -> Self {
        match error {
            LinkError::TooLong => Self::TooLong,
            LinkError::UnknownVersion => Self::NewerVersion,
            LinkError::NotRouteLink | LinkError::Damaged | LinkError::File(_) => Self::Unreadable,
        }
    }
}

/// The route of a link.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct LinkedRoute {
    pub name: Option<String>,
    /// The route file to open, as any other is.
    pub gpx: Vec<u8>,
}

/// The link that carries the route of a file, under `name` or else the name in the file.
///
/// # Errors
/// [`RouteLinkError::TooLong`] when the line does not fit, [`RouteLinkError::Unreadable`] for
/// a file that holds no route.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "the foreign side hands over an owned string"
)]
pub fn route_link(bytes: &[u8], name: Option<String>) -> Result<String, RouteLinkError> {
    Ok(dw_route::route_link(bytes, name.as_deref())?)
}

/// Reads a link someone sent. It is untrusted.
///
/// # Errors
/// [`RouteLinkError::NewerVersion`] or [`RouteLinkError::Unreadable`].
#[uniffi::export]
pub fn read_route_link(link: &str) -> Result<LinkedRoute, RouteLinkError> {
    let shared = dw_route::read_route_link(link)?;
    Ok(LinkedRoute {
        name: shared.name,
        gpx: shared.gpx.into_bytes(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_shared_file_comes_back_as_a_route_file() {
        let file = br#"<gpx><trk><name>Loop</name><trkseg><trkpt lat="10" lon="20"/><trkpt lat="10.001" lon="20"/></trkseg></trk></gpx>"#;
        let link = route_link(file, None).unwrap();
        let shared = read_route_link(&link).unwrap();
        assert_eq!(shared.name.as_deref(), Some("Loop"));
        assert!(dw_route::DrawnFile::from_gpx(&shared.gpx).is_ok());
        assert_eq!(
            read_route_link("drawnway://route#9"),
            Err(RouteLinkError::NewerVersion)
        );
        assert_eq!(route_link(b"", None), Err(RouteLinkError::Unreadable));
    }
}
