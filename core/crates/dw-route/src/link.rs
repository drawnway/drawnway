//! A route carried whole in a link, so that sharing one needs no server. It sits in the
//! fragment, after the `#`, which no browser sends to the site of a link.
//!
//! The fragment is a version mark and then base64url of: flags, the name, the stops, the
//! line, and a checksum. Positions are kept to five decimals, about a meter, each as its
//! difference from the one before.

use dw_geo::{LatLng, Meters, Polyline};
use flate2::Crc;

use crate::line_notes::without_notes;
use crate::nearby::is_road_route;
use crate::road::{
    MAX_FILE_STOPS, MAX_STOPS, route_stops, waypoint_stops, with_stop_points, with_stops,
};
use crate::xml::{MAX_NAME_CHARS, check_length, clean_name};
use crate::{DrawnFile, DrawnLine, NamedPoint, RouteError};

/// Where a link points. No domain is settled, so the app's own scheme opens it.
pub const LINK_BASE: &str = "drawnway://route#";
/// The longest link written. Chat apps carry this much in one message.
pub const MAX_LINK_CHARS: usize = 8_000;
/// Room for a longer base address than the one written today.
const MAX_READ_CHARS: usize = MAX_LINK_CHARS + 500;
const VERSION: char = '1';
const ROAD_ROUTE: u8 = 1;
/// Tried in order until the link fits. The last bounds how far the shared line may be from
/// the one drawn, apart from the meter of rounding.
const TOLERANCES_M: [f64; 6] = [0.0, 2.0, 4.0, 8.0, 16.0, 25.0];
const SCALE: f64 = 100_000.0;
const MAX_NAME_BYTES: usize = MAX_NAME_CHARS * 4;
/// How near a marked stop its named point is.
const SAME_PLACE_M: f64 = 2.0;
const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

#[derive(Debug, thiserror::Error)]
pub enum LinkError {
    #[error("the route does not fit in a link")]
    TooLong,
    #[error("this is not a route link")]
    NotRouteLink,
    #[error("the link was made by a newer version")]
    UnknownVersion,
    #[error("the link is damaged or incomplete")]
    Damaged,
    #[error(transparent)]
    File(#[from] RouteError),
}

/// What a link holds, as a route file to open like any other.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SharedRoute {
    pub name: Option<String>,
    pub gpx: String,
}

struct Stop {
    along: Meters,
    position: LatLng,
    name: Option<String>,
}

/// The link for the route in a file, under `name` or else the name the file gives it.
///
/// # Errors
/// [`LinkError::File`] for a file that holds no route, and [`LinkError::TooLong`] when the
/// line cannot be simplified enough to fit.
pub fn route_link(bytes: &[u8], name: Option<&str>) -> Result<String, LinkError> {
    let mut file = DrawnFile::from_bytes(bytes)?;
    // A link has no room for notes, and one is no stop.
    without_notes(&mut file, bytes);
    let drawn = file.lines.first().ok_or(RouteError::NoLine)?;
    let line = &drawn.line;
    let name = name.and_then(clean_name).or_else(|| drawn.name.clone());
    let stops = stops_of(bytes, line, &file.waypoints);

    let mut head = vec![if is_road_route(bytes) { ROAD_ROUTE } else { 0 }];
    put_name(&mut head, name.as_deref());
    // Bounded by the most stops read, far below a byte.
    head.push(u8::try_from(stops.len()).map_err(|_| LinkError::TooLong)?);
    let mut previous = (0, 0);
    for stop in &stops {
        put_point(&mut head, &mut previous, quantized(stop.position));
        put_name(&mut head, stop.name.as_deref());
    }

    TOLERANCES_M
        .iter()
        .find_map(|&tolerance| written(&head, &shortened(line, &stops, tolerance)))
        .ok_or(LinkError::TooLong)
}

/// The stops of the file, each moved onto the line so that simplifying around it keeps it.
fn stops_of(bytes: &[u8], line: &Polyline, waypoints: &[NamedPoint]) -> Vec<Stop> {
    let stop = |along: Meters, named: LatLng| Stop {
        along,
        position: line.point_at(along),
        name: waypoints
            .iter()
            .find(|place| place.position.distance_to(named).get() <= SAME_PLACE_M)
            .and_then(|place| place.name.clone()),
    };
    let marked = route_stops(bytes);
    if marked.is_empty() {
        let positions: Vec<LatLng> = waypoints.iter().map(|place| place.position).collect();
        waypoint_stops(line, &positions)
            .into_iter()
            .map(|(along, position)| stop(along, position))
            .collect()
    } else {
        with_stops(Vec::new(), line, &marked)
            .into_iter()
            .map(|maneuver| stop(maneuver.at, line.point_at(maneuver.at)))
            .collect()
    }
}

/// The points of the line simplified between one stop and the next, so that each stop stays
/// a point of the line, which reading the stops relies on.
fn shortened(line: &Polyline, stops: &[Stop], tolerance: f64) -> Vec<LatLng> {
    let mut points = Vec::new();
    let mut from = Meters::ZERO;
    for to in stops
        .iter()
        .map(|stop| stop.along)
        .chain(std::iter::once(line.length()))
    {
        if let Ok(piece) = line.slice(from, to) {
            if tolerance > 0.0 {
                points.extend(piece.simplified(Meters::new(tolerance)));
            } else {
                points.extend_from_slice(piece.points());
            }
            from = to;
        }
    }
    points
}

#[expect(
    clippy::cast_possible_truncation,
    reason = "a coordinate times the scale is far inside the range"
)]
fn quantized(point: LatLng) -> (i64, i64) {
    (
        (point.lat() * SCALE).round() as i64,
        (point.lng() * SCALE).round() as i64,
    )
}

fn put_number(out: &mut Vec<u8>, mut value: u64) {
    while value >= 0x80 {
        out.push(value.to_le_bytes()[0] | 0x80);
        value >>= 7;
    }
    out.push(value.to_le_bytes()[0]);
}

fn put_name(out: &mut Vec<u8>, name: Option<&str>) {
    let bytes = name.map_or(&[][..], str::as_bytes);
    let bytes = if bytes.len() > MAX_NAME_BYTES {
        &[]
    } else {
        bytes
    };
    put_number(out, bytes.len() as u64);
    out.extend_from_slice(bytes);
}

fn put_point(out: &mut Vec<u8>, previous: &mut (i64, i64), point: (i64, i64)) {
    for delta in [point.0 - previous.0, point.1 - previous.1] {
        // Zigzag: small steps either way are small numbers.
        put_number(out, ((delta << 1) ^ (delta >> 63)).cast_unsigned());
    }
    *previous = point;
}

/// The whole link, or None when it would be too long.
fn written(head: &[u8], points: &[LatLng]) -> Option<String> {
    let mut quantized: Vec<(i64, i64)> = points.iter().copied().map(quantized).collect();
    quantized.dedup();
    // Each point takes two bytes at least, so a line with more can be refused unwritten.
    if quantized.len() > MAX_LINK_CHARS / 2 {
        return None;
    }
    let mut data = head.to_vec();
    put_number(&mut data, quantized.len() as u64);
    let mut previous = (0, 0);
    for point in quantized {
        put_point(&mut data, &mut previous, point);
    }
    let link = sealed(data);
    (link.len() <= MAX_LINK_CHARS).then_some(link)
}

fn sealed(mut data: Vec<u8>) -> String {
    let checksum = checksum(&data);
    data.extend_from_slice(&checksum.to_le_bytes());
    let mut link = format!("{LINK_BASE}{VERSION}");
    encode_base64(&data, &mut link);
    link
}

fn checksum(data: &[u8]) -> u32 {
    let mut crc = Crc::new();
    crc.update(data);
    crc.sum()
}

/// Base64 in the letters a link may hold, with no padding.
pub(crate) fn encode_base64(data: &[u8], out: &mut String) {
    for chunk in data.chunks(3) {
        let mut group = [0; 4];
        for (slot, &byte) in group.iter_mut().skip(1).zip(chunk) {
            *slot = byte;
        }
        let bits = u32::from_be_bytes(group);
        for index in 0..=chunk.len() {
            let six = (bits >> (18 - 6 * index)) & 63;
            if let Some(&character) = ALPHABET.get(six as usize) {
                out.push(char::from(character));
            }
        }
    }
}

/// What [`encode_base64`] wrote. `None` for anything else.
pub(crate) fn decode_base64(text: &str) -> Option<Vec<u8>> {
    let mut data = Vec::with_capacity(text.len() / 4 * 3 + 3);
    for chunk in text.as_bytes().chunks(4) {
        if chunk.len() == 1 {
            return None;
        }
        let mut bits = 0_u32;
        for (index, byte) in chunk.iter().enumerate() {
            let six = ALPHABET.iter().position(|known| known == byte)?;
            bits |= u32::try_from(six).ok()? << (18 - 6 * index);
        }
        data.extend(bits.to_be_bytes().into_iter().skip(1).take(chunk.len() - 1));
    }
    Some(data)
}

/// What is left to read of the data of a link.
struct Reader<'a> {
    rest: &'a [u8],
}

impl<'a> Reader<'a> {
    fn bytes(&mut self, count: usize) -> Result<&'a [u8], LinkError> {
        let (taken, rest) = self
            .rest
            .split_at_checked(count)
            .ok_or(LinkError::Damaged)?;
        self.rest = rest;
        Ok(taken)
    }

    fn byte(&mut self) -> Result<u8, LinkError> {
        self.bytes(1)?.first().copied().ok_or(LinkError::Damaged)
    }

    /// No number of a link needs more than five bytes.
    fn number(&mut self) -> Result<u64, LinkError> {
        let mut value = 0;
        for shift in (0..35).step_by(7) {
            let byte = self.byte()?;
            value |= u64::from(byte & 0x7f) << shift;
            if byte < 0x80 {
                return Ok(value);
            }
        }
        Err(LinkError::Damaged)
    }

    fn count(&mut self, most: usize) -> Result<usize, LinkError> {
        usize::try_from(self.number()?)
            .ok()
            .filter(|&count| count <= most)
            .ok_or(LinkError::Damaged)
    }

    fn name(&mut self) -> Result<Option<String>, LinkError> {
        let length = self.count(MAX_NAME_BYTES)?;
        let text = std::str::from_utf8(self.bytes(length)?).map_err(|_| LinkError::Damaged)?;
        Ok(clean_name(text))
    }

    fn point(&mut self, previous: &mut (i64, i64)) -> Result<LatLng, LinkError> {
        for coordinate in [&mut previous.0, &mut previous.1] {
            let zigzag = self.number()?;
            let delta = (zigzag >> 1).cast_signed() ^ -(zigzag & 1).cast_signed();
            *coordinate = coordinate.checked_add(delta).ok_or(LinkError::Damaged)?;
        }
        let degrees = |value: i64| {
            i32::try_from(value)
                .map(|value| f64::from(value) / SCALE)
                .map_err(|_| LinkError::Damaged)
        };
        LatLng::new(degrees(previous.0)?, degrees(previous.1)?).map_err(|_| LinkError::Damaged)
    }
}

/// The data of a link with its checksum proven and removed.
fn opened(link: &str) -> Result<Vec<u8>, LinkError> {
    if link.len() > MAX_READ_CHARS {
        return Err(LinkError::Damaged);
    }
    let (_, fragment) = link.trim().split_once('#').ok_or(LinkError::NotRouteLink)?;
    let mut characters = fragment.chars();
    match characters.next() {
        Some(VERSION) => {}
        Some(other) if other.is_ascii_digit() => return Err(LinkError::UnknownVersion),
        _ => return Err(LinkError::NotRouteLink),
    }
    let mut data = decode_base64(characters.as_str()).ok_or(LinkError::Damaged)?;
    let body = data.len().checked_sub(4).ok_or(LinkError::Damaged)?;
    let told = data.split_off(body);
    if told != checksum(&data).to_le_bytes() {
        return Err(LinkError::Damaged);
    }
    Ok(data)
}

/// The route of a link, whatever its base address.
///
/// # Errors
/// [`LinkError::NotRouteLink`], [`LinkError::UnknownVersion`] and [`LinkError::Damaged`] for
/// a link that cannot be read, and [`LinkError::File`] for a line no vehicle could drive.
pub fn read_route_link(link: &str) -> Result<SharedRoute, LinkError> {
    let data = opened(link)?;
    let mut reader = Reader { rest: &data };
    // Whoever calculated it, it is a line to follow for the one who gets it.
    let _flags = reader.byte()?;
    let name = reader.name()?;
    let mut previous = (0, 0);
    let stops = (0..reader.count(MAX_FILE_STOPS)?)
        .map(|_| {
            let position = reader.point(&mut previous)?;
            Ok(NamedPoint {
                position,
                name: reader.name()?,
            })
        })
        .collect::<Result<Vec<_>, LinkError>>()?;
    let count = reader.count(MAX_LINK_CHARS / 2)?;
    let mut previous = (0, 0);
    let points = (0..count)
        .map(|_| reader.point(&mut previous))
        .collect::<Result<Vec<_>, _>>()?;
    if !reader.rest.is_empty() {
        return Err(LinkError::Damaged);
    }
    let path = Polyline::new(points).map_err(|_| LinkError::Damaged)?;
    check_length(&path)?;
    let gpx = route_file(name.clone(), path, stops);
    Ok(SharedRoute { name, gpx })
}

/// Stops are marked as a calculated route marks them. More than can be marked stay as named
/// points on the line, which are read as stops too.
fn route_file(name: Option<String>, line: Polyline, stops: Vec<NamedPoint>) -> String {
    let marked = stops.len() <= MAX_STOPS;
    let (waypoints, stops) = if marked {
        (Vec::new(), stops)
    } else {
        (stops, Vec::new())
    };
    let file = DrawnFile {
        lines: vec![DrawnLine { name, line }],
        waypoints,
    };
    with_stop_points(file.to_gpx(), &stops)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::nearby::road_route_gpx;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    fn file(points: Vec<LatLng>, waypoints: Vec<NamedPoint>) -> DrawnFile {
        DrawnFile {
            lines: vec![DrawnLine {
                name: Some("Morning <ride> & back".to_owned()),
                line: Polyline::new(points).unwrap(),
            }],
            waypoints,
        }
    }

    fn corner() -> Vec<LatLng> {
        vec![at(10.0, 20.0), at(10.001, 20.0), at(10.001, 20.002)]
    }

    /// Weaves a few meters around a straight road, too long to fit point by point.
    fn weaving(count: u32, swing: f64) -> Vec<LatLng> {
        (0..count)
            .map(|index| {
                let side = if index % 2 == 0 { swing } else { -swing };
                at(10.0 + f64::from(index) * 0.0001, 20.0 + side)
            })
            .collect()
    }

    fn line_of(shared: &SharedRoute) -> Polyline {
        let read = DrawnFile::from_gpx(shared.gpx.as_bytes()).unwrap();
        read.lines.into_iter().next().unwrap().line
    }

    #[test]
    fn a_link_gives_back_the_name_the_line_and_the_stops() {
        let stop = NamedPoint {
            name: Some("Bakery".to_owned()),
            position: at(10.001, 20.0),
        };
        let gpx = file(corner(), vec![stop.clone()]).to_gpx();
        let link = route_link(gpx.as_bytes(), None).unwrap();
        assert!(link.starts_with("drawnway://route#1"));

        let shared = read_route_link(&link).unwrap();
        assert_eq!(shared.name.as_deref(), Some("Morning <ride> & back"));
        assert_eq!(line_of(&shared).points(), corner());
        assert_eq!(route_stops(shared.gpx.as_bytes()), [stop.position]);
        let read = DrawnFile::from_gpx(shared.gpx.as_bytes()).unwrap();
        assert_eq!(read.waypoints, [stop]);
        assert!(!is_road_route(shared.gpx.as_bytes()));
    }

    #[test]
    fn a_calculated_route_is_a_drawn_line_to_who_gets_it_and_takes_the_saved_name() {
        let gpx = road_route_gpx(&file(corner(), Vec::new()));
        let link = route_link(gpx.as_bytes(), Some(" Home run ")).unwrap();
        let shared = read_route_link(&link).unwrap();
        assert_eq!(shared.name.as_deref(), Some("Home run"));
        assert!(!is_road_route(shared.gpx.as_bytes()));
    }

    #[test]
    fn a_long_line_is_simplified_within_the_stated_bound() {
        // Some 33 km of 3,000 points, each about 5 m to a side.
        let drawn = Polyline::new(weaving(3_000, 0.000_05)).unwrap();
        let gpx = file(drawn.points().to_vec(), Vec::new()).to_gpx();
        let link = route_link(gpx.as_bytes(), None).unwrap();
        assert!(link.len() <= MAX_LINK_CHARS, "{}", link.len());

        let shared = line_of(&read_route_link(&link).unwrap());
        let farthest = drawn
            .points()
            .iter()
            .map(|&point| shared.project(point).lateral.get())
            .fold(0.0, f64::max);
        assert!(farthest <= 26.5, "{farthest}");
    }

    #[test]
    fn a_line_that_cannot_fit_says_so() {
        // Some 100 m to a side: every point matters at any tolerance allowed.
        let gpx = file(weaving(3_000, 0.001), Vec::new()).to_gpx();
        assert!(matches!(
            route_link(gpx.as_bytes(), None),
            Err(LinkError::TooLong)
        ));
    }

    #[test]
    fn says_what_is_wrong_with_a_link() {
        assert!(matches!(
            read_route_link("https://example.org/"),
            Err(LinkError::NotRouteLink)
        ));
        assert!(matches!(
            read_route_link("drawnway://route#2AAAA"),
            Err(LinkError::UnknownVersion)
        ));
        assert!(matches!(
            read_route_link("drawnway://route#1A"),
            Err(LinkError::Damaged)
        ));
        let huge = format!("{LINK_BASE}1{}", "A".repeat(MAX_READ_CHARS));
        assert!(matches!(read_route_link(&huge), Err(LinkError::Damaged)));
    }

    #[test]
    fn a_damaged_link_is_refused_and_never_panics() {
        let gpx = file(corner(), Vec::new()).to_gpx();
        let link = route_link(gpx.as_bytes(), None).unwrap();
        for cut in 0..link.len() {
            assert!(read_route_link(&link[..cut]).is_err(), "{cut}");
        }
        // The last character can hold unused bits, so it is left alone.
        for index in LINK_BASE.len()..link.len() - 1 {
            let mut changed = link.clone().into_bytes();
            changed[index] = if changed[index] == b'A' { b'B' } else { b'A' };
            let changed = String::from_utf8(changed).unwrap();
            assert!(read_route_link(&changed).is_err(), "{index}");
        }
    }

    #[test]
    fn noise_with_a_true_checksum_is_refused_or_read_within_bounds() {
        let mut state = 0x2545_f491_u32;
        let mut next = move || {
            state ^= state << 13;
            state ^= state >> 17;
            state ^= state << 5;
            state.to_le_bytes()[0]
        };
        for length in 0..600 {
            let data: Vec<u8> = (0..length).map(|_| next()).collect();
            if let Ok(shared) = read_route_link(&sealed(data)) {
                assert!(line_of(&shared).points().len() <= MAX_LINK_CHARS / 2);
            }
        }
    }
}
