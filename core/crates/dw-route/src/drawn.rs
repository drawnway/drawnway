use dw_geo::{LatLng, Polyline};

/// A line a user drew or recorded, before it becomes a navigable route.
#[derive(Debug, Clone, PartialEq)]
pub struct DrawnLine {
    pub name: Option<String>,
    pub line: Polyline,
}

/// A named place stored next to the lines in a route file.
#[derive(Debug, Clone, PartialEq)]
pub struct NamedPoint {
    pub name: Option<String>,
    pub position: LatLng,
}

/// Everything read from one route file.
#[derive(Debug, Clone, PartialEq)]
pub struct DrawnFile {
    /// At least one line, in file order.
    pub lines: Vec<DrawnLine>,
    pub waypoints: Vec<NamedPoint>,
}
