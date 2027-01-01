//! What the driver refuses to drive, as other languages ask for it: the kept list, requests
//! that stay off it, a route corrected around it, and a part of a street found on the map.

use dw_geo::{LatLng, Meters, Polygon, PolygonError, Polyline};
use dw_route::{CorrectionAnswer, DrawnFile, Refused, RouteError, StreetMap};

use crate::check::{RouteProblem, driven, file_with, problems_on};
use crate::{CoreError, Point, RouteOptions};

/// Why a list or an entry of it is not taken.
#[derive(Debug, thiserror::Error, Clone, Copy, PartialEq, Eq, uniffi::Error)]
pub enum RefusedError {
    #[error("the list can hold at most {max} spots")]
    TooManySpots { max: u32 },
    #[error("the list can hold at most {max} streets")]
    TooManyStreets { max: u32 },
    #[error("the list can hold at most {max} areas")]
    TooManyAreas { max: u32 },
    #[error("an area needs at least {min} corners")]
    TooFewCorners { min: u32 },
    #[error("an area can have at most {max} corners")]
    TooManyCorners { max: u32 },
    #[error("the sides of the area cross")]
    CrossesItself,
    #[error("the area is too large")]
    AreaTooLarge,
    #[error("a street needs a name and at least one point")]
    BadStreet,
    #[error("the days or hours of an entry make no sense")]
    BadHours,
    #[error("a place is not on Earth")]
    BadPlace,
    #[error("two entries have the same id")]
    SameId,
    #[error("what was kept is damaged or of another version")]
    Damaged,
}

/// The limits are small constants.
fn count(limit: usize) -> u32 {
    u32::try_from(limit).unwrap_or(u32::MAX)
}

impl From<PolygonError> for RefusedError {
    fn from(error: PolygonError) -> Self {
        match error {
            PolygonError::TooFewCorners { min, .. } => Self::TooFewCorners { min: count(min) },
            PolygonError::TooManyCorners { max, .. } => Self::TooManyCorners { max: count(max) },
            PolygonError::CrossesItself => Self::CrossesItself,
            PolygonError::TooLarge => Self::AreaTooLarge,
        }
    }
}

impl From<dw_route::RefusedError> for RefusedError {
    fn from(error: dw_route::RefusedError) -> Self {
        use dw_route::RefusedError as Core;
        match error {
            Core::TooManySpots { max } => Self::TooManySpots { max: count(max) },
            Core::TooManyStreets { max } => Self::TooManyStreets { max: count(max) },
            Core::TooManyAreas { max } => Self::TooManyAreas { max: count(max) },
            Core::BadStreet => Self::BadStreet,
            Core::BadHours => Self::BadHours,
            Core::BadArea(area) => area.into(),
            Core::SameId => Self::SameId,
            Core::Damaged => Self::Damaged,
        }
    }
}

/// What an entry of the list refuses.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum RefusedPlace {
    Spot {
        point: Point,
    },
    Street {
        /// A point on each known stretch of the street, or of the other carriageway of the
        /// part refused.
        points: Vec<Point>,
        /// The part refused, as its line. The whole street when absent.
        stretch: Option<Vec<Point>>,
        /// Refused only in the direction of `stretch`.
        one_way: bool,
    },
    Area {
        corners: Vec<Point>,
    },
}

/// One entry of the list of refused places.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RefusedEntry {
    /// Zero for a new entry: [`write_refused`] gives it one.
    pub id: u32,
    pub name: Option<String>,
    pub enabled: bool,
    pub place: RefusedPlace,
    /// When it holds. At any time without it.
    #[uniffi(default = None)]
    pub hours: Option<RefusedHours>,
}

/// The days and hours an entry holds, by the clock where the driver is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct RefusedHours {
    /// A bit for each day, the lowest for Monday.
    pub days: u8,
    /// Minutes after midnight.
    pub from: u16,
    /// At or before `from`, it is on the day after.
    pub until: u16,
}

impl TryFrom<RefusedHours> for dw_route::RefusedHours {
    type Error = RefusedError;

    fn try_from(hours: RefusedHours) -> Result<Self, RefusedError> {
        Ok(Self::new(hours.days, hours.from, hours.until)?)
    }
}

impl From<dw_route::RefusedHours> for RefusedHours {
    fn from(hours: dw_route::RefusedHours) -> Self {
        Self {
            days: hours.days(),
            from: hours.from(),
            until: hours.until(),
        }
    }
}

/// Whether an entry with these `hours` holds at the local `weekday`, zero being Monday, and
/// the `minute` of that day.
///
/// # Errors
/// [`RefusedError::BadHours`] when they make no sense.
#[uniffi::export]
pub fn refused_holds(hours: RefusedHours, weekday: u8, minute: u16) -> Result<bool, RefusedError> {
    let hours = dw_route::RefusedHours::try_from(hours)?;
    Ok(hours.holds_at(dw_route::WeekTime { weekday, minute }))
}

/// A request that replaces one stretch of a route.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteCorrection {
    pub from_m: f64,
    pub to_m: f64,
    /// The body to send to the route service.
    pub request: String,
    /// The body to send when `request` is answered with no way, its status 442: the refused
    /// streets are left open near both ends. Absent when it would be the same.
    pub partial_request: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteCorrections {
    /// In route order, at most [`dw_route::MAX_CORRECTIONS`].
    pub asked: Vec<RouteCorrection>,
    /// There are more stretches than are asked about.
    pub too_many: bool,
}

/// The answer to a [`RouteCorrection`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RouteCorrectionAnswer {
    pub from_m: f64,
    pub to_m: f64,
    /// Absent when the service says there is no way, which is its status 442.
    pub answer: Option<Vec<u8>>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct CorrectedRoute {
    /// A new route file. The one it was made of is not changed.
    pub gpx: Vec<u8>,
    /// How many stretches were replaced. With none there is nothing worth keeping.
    pub replaced: u32,
    /// The problems with no way around them, on the route as it was.
    pub no_way_around: Vec<RouteProblem>,
    /// The problems beyond the most that are asked about, on the route as it was.
    pub not_asked: Vec<RouteProblem>,
}

/// A house number of a street.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct HouseNumber {
    pub number: u32,
    pub point: Point,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct StreetNumbers {
    /// The lowest first.
    pub numbers: Vec<HouseNumber>,
    /// False when the map knows too few to ask the driver for a number.
    pub enough: bool,
}

fn place(point: Point) -> Result<LatLng, RefusedError> {
    LatLng::new(point.lat, point.lng).map_err(|_| RefusedError::BadPlace)
}

fn places(points: Vec<Point>) -> Result<Vec<LatLng>, RefusedError> {
    points.into_iter().map(place).collect()
}

fn points(places: &[LatLng]) -> Vec<Point> {
    places.iter().copied().map(Point::from).collect()
}

/// What an entry refuses, for the core.
pub(crate) fn place_of(refused: RefusedPlace) -> Result<dw_route::RefusedPlace, RefusedError> {
    Ok(match refused {
        RefusedPlace::Spot { point } => dw_route::RefusedPlace::Spot(place(point)?),
        RefusedPlace::Area { corners } => {
            dw_route::RefusedPlace::Area(Polygon::zone(places(corners)?)?)
        }
        RefusedPlace::Street {
            points,
            stretch,
            one_way,
        } => {
            let stretch = stretch
                .map(|line| Polyline::new(places(line)?).map_err(|_| RefusedError::BadStreet))
                .transpose()?;
            dw_route::RefusedPlace::Street(dw_route::RefusedStreet {
                points: places(points)?,
                stretch,
                one_way,
            })
        }
    })
}

/// One entry for the core.
pub(crate) fn entry_of(entry: RefusedEntry) -> Result<dw_route::RefusedEntry, RefusedError> {
    Ok(dw_route::RefusedEntry {
        id: entry.id,
        name: entry.name,
        enabled: entry.enabled,
        place: place_of(entry.place)?,
        hours: entry.hours.map(TryInto::try_into).transpose()?,
    })
}

/// The list of the core made of these entries.
pub(crate) fn list_of(entries: Vec<RefusedEntry>) -> Result<Refused, RefusedError> {
    let entries = entries
        .into_iter()
        .map(entry_of)
        .collect::<Result<_, RefusedError>>()?;
    Ok(Refused::new(entries)?)
}

fn street_place(street: &dw_route::RefusedStreet) -> RefusedPlace {
    RefusedPlace::Street {
        points: points(&street.points),
        stretch: street.stretch.as_ref().map(|line| points(line.points())),
        one_way: street.one_way,
    }
}

fn entries_of(list: &Refused) -> Vec<RefusedEntry> {
    list.entries()
        .iter()
        .map(|entry| RefusedEntry {
            id: entry.id,
            name: entry.name.clone(),
            enabled: entry.enabled,
            place: match &entry.place {
                dw_route::RefusedPlace::Spot(point) => RefusedPlace::Spot {
                    point: (*point).into(),
                },
                dw_route::RefusedPlace::Area(area) => RefusedPlace::Area {
                    corners: points(area.corners()),
                },
                dw_route::RefusedPlace::Street(street) => street_place(street),
            },
            hours: entry.hours.map(Into::into),
        })
        .collect()
}

/// Reads the list [`write_refused`] wrote.
///
/// # Errors
/// [`RefusedError::Damaged`] when it is not one. The bytes are then to be left as they are.
#[uniffi::export]
pub fn read_refused(kept: &[u8]) -> Result<Vec<RefusedEntry>, RefusedError> {
    Ok(entries_of(&Refused::from_bytes(kept)?))
}

/// What to keep of the list. New entries, with the id zero, are given one: read it back for
/// them.
///
/// # Errors
/// [`RefusedError`] when the list is over a limit or an entry makes no sense.
#[uniffi::export]
pub fn write_refused(entries: Vec<RefusedEntry>) -> Result<Vec<u8>, RefusedError> {
    for entry in &entries {
        if let RefusedPlace::Area { corners } = &entry.place {
            // What is kept was drawn by hand. Only the list of a trip holds zones with more corners.
            let _drawn = Polygon::new(places(corners.clone())?)?;
        }
    }
    Ok(list_of(entries)?.to_bytes())
}

/// The list made of the spots and streets the app kept before there was one, in their text
/// forms.
///
/// # Errors
/// [`RefusedError::Damaged`] when something was kept and none of it can be read.
#[uniffi::export]
pub fn refused_from_old(spots: &str, streets: &str) -> Result<Vec<RefusedEntry>, RefusedError> {
    Ok(entries_of(&Refused::from_old(spots, streets)?))
}

/// Checks that these corners are an area, asked while the driver draws it. False when no way
/// around it can be asked for: a route through it is only told.
///
/// # Errors
/// [`RefusedError`] with what is wrong with it.
#[uniffi::export]
pub fn check_area(corners: Vec<Point>) -> Result<bool, RefusedError> {
    Ok(dw_route::can_go_around(&Polygon::new(places(corners)?)?))
}

/// The body of any route request of this core with what the driver refuses left out of the
/// route, as far as the service takes it. The answer is to be checked with
/// [`route_check_kept`](crate::check::route_check_kept) all the same.
///
/// # Errors
/// [`RefusedError`] when the list is not one the core gave.
#[uniffi::export]
pub fn keep_off_refused(body: &str, refused: Vec<RefusedEntry>) -> Result<String, RefusedError> {
    Ok(dw_route::off_refused(body, &list_of(refused)?))
}

/// The body of a route request again, with the roads its `answer` took past the refused spots left
/// out too: the service closes only the road nearest a spot, which can be the other carriageway
/// of an avenue. None when there is nothing more to leave out.
///
/// # Errors
/// [`RefusedError`] when the list is not one the core gave.
#[uniffi::export]
pub fn keep_off_passed(
    body: &str,
    answer: &[u8],
    refused: Vec<RefusedEntry>,
) -> Result<Option<String>, RefusedError> {
    Ok(dw_route::off_passed(body, answer, &list_of(refused)?))
}

/// The requests that correct a route: one for each stretch with one of the `problems`.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file cannot be read, [`CoreError::BadPlace`] when the
/// list or a problem is not one the core gave.
#[uniffi::export]
pub fn route_corrections(
    bytes: &[u8],
    reversed: bool,
    problems: Vec<RouteProblem>,
    options: RouteOptions,
    refused: Vec<RefusedEntry>,
) -> Result<RouteCorrections, CoreError> {
    let line = driven(bytes, reversed)?.1;
    let refused = list_of(refused).map_err(|_| CoreError::BadPlace)?;
    let asked = dw_route::corrections(&line, &told(problems)?, options.into(), &refused);
    Ok(RouteCorrections {
        asked: asked
            .asked
            .into_iter()
            .map(|one| RouteCorrection {
                from_m: one.from.get(),
                to_m: one.to.get(),
                request: one.request,
                partial_request: one.partial_request,
            })
            .collect(),
        too_many: asked.too_many,
    })
}

/// A new route named `name` with the stretches replaced by the ways in the answers to
/// [`route_corrections`], for the same file, problems and list. All else stays as drawn.
///
/// # Errors
/// [`CoreError::BadRouteFile`] when the file or an answer cannot be read, and
/// [`CoreError::BadPlace`] when the list or a problem is not one the core gave.
#[uniffi::export]
pub fn corrected_route(
    bytes: &[u8],
    reversed: bool,
    problems: Vec<RouteProblem>,
    answers: Vec<RouteCorrectionAnswer>,
    refused: Vec<RefusedEntry>,
    name: &str,
) -> Result<CorrectedRoute, CoreError> {
    let (file, line) = driven(bytes, reversed)?;
    let refused = list_of(refused).map_err(|_| CoreError::BadPlace)?;
    let answers = answers
        .into_iter()
        .map(|one| {
            let way = one.answer.map(|answer| way_in(&answer)).transpose()?;
            Ok(CorrectionAnswer {
                from: Meters::new(one.from_m),
                to: Meters::new(one.to_m),
                way,
            })
        })
        .collect::<Result<_, CoreError>>()?;
    let corrected = dw_route::corrected_line(&line, &told(problems)?, answers, &refused)?;
    Ok(CorrectedRoute {
        no_way_around: problems_on(&line, corrected.no_way_around)?,
        not_asked: problems_on(&line, corrected.not_asked)?,
        replaced: count(corrected.replaced),
        gpx: file_with(file, corrected.line, bytes, reversed, name)?,
    })
}

fn way_in(answer: &[u8]) -> Result<Vec<LatLng>, CoreError> {
    let way = DrawnFile::from_road_route(answer, None)?;
    let way = way.lines.first().ok_or(RouteError::NoLine)?;
    Ok(way.line.points().to_vec())
}

fn told(problems: Vec<RouteProblem>) -> Result<Vec<dw_route::RouteProblem>, CoreError> {
    problems
        .into_iter()
        .map(|problem| {
            if !(problem.from_m.is_finite() && problem.to_m.is_finite()) {
                return Err(CoreError::BadPlace);
            }
            Ok(dw_route::RouteProblem {
                kind: problem.kind.into(),
                from: Meters::new(problem.from_m),
                to: Meters::new(problem.to_m),
                at: LatLng::new(problem.at.lat, problem.at.lng).map_err(|_| CoreError::BadPlace)?,
                road: problem.road,
                refused: problem.refused,
            })
        })
        .collect()
}

/// What to ask the map service for the line and the house numbers of the street called `name`
/// near `near`. The answer serves the three functions below, for the same name and point.
///
/// # Errors
/// [`CoreError::BadPlace`] when `near` is not on Earth or the name is empty.
#[uniffi::export]
pub fn street_query(name: &str, near: Point) -> Result<String, CoreError> {
    let near = LatLng::new(near.lat, near.lng).map_err(|_| CoreError::BadPlace)?;
    dw_route::street_query(name, near).ok_or(CoreError::BadPlace)
}

fn street_in(answer: &[u8], name: &str, near: Point) -> Result<Option<StreetMap>, CoreError> {
    let near = LatLng::new(near.lat, near.lng).map_err(|_| CoreError::BadPlace)?;
    Ok(dw_route::street_map(answer, name, near)?)
}

/// The house numbers known of a street. Absent when the map has no such street there.
///
/// # Errors
/// [`CoreError::BadPlace`] when `near` is not on Earth, [`CoreError::BadRouteFile`] when the
/// answer is not one to [`street_query`].
#[uniffi::export]
pub fn street_numbers(
    answer: &[u8],
    name: &str,
    near: Point,
) -> Result<Option<StreetNumbers>, CoreError> {
    let street = street_in(answer, name, near)?;
    Ok(street.map(|street| StreetNumbers {
        numbers: street
            .numbers()
            .iter()
            .map(|house| HouseNumber {
                number: house.number,
                point: house.at.into(),
            })
            .collect(),
        enough: street.has_enough_numbers(),
    }))
}

/// Where a house number of a street is, also one between two that are known. Absent when it is
/// not between known ones.
///
/// # Errors
/// As [`street_numbers`].
#[uniffi::export]
pub fn street_number_place(
    answer: &[u8],
    name: &str,
    near: Point,
    number: u32,
) -> Result<Option<Point>, CoreError> {
    let street = street_in(answer, name, near)?;
    Ok(street
        .and_then(|street| street.place_of(number))
        .map(Point::from))
}

/// Where a house of a street is.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct HousePlace {
    pub point: Point,
    /// The map has that very house. When not, the place is worked out from the others.
    pub is_known: bool,
}

/// Where to look for the house `number` of a street, as well as the map can tell. Absent when it
/// knows no number of that street.
///
/// # Errors
/// As [`street_numbers`].
#[uniffi::export]
pub fn house_place(
    answer: &[u8],
    name: &str,
    near: Point,
    number: &str,
) -> Result<Option<HousePlace>, CoreError> {
    let street = street_in(answer, name, near)?;
    Ok(street
        .and_then(|street| street.house(number))
        .map(|house| HousePlace {
            point: house.at.into(),
            is_known: house.is_known,
        }))
}

/// The part of a street between two points, as the place of a new [`RefusedEntry`]. With
/// `one_way` it is refused only when driven from the first to the second. Absent when the
/// points are not on one street.
///
/// # Errors
/// As [`street_numbers`], also when `from` or `to` is not on Earth.
#[uniffi::export]
pub fn street_part(
    answer: &[u8],
    name: &str,
    near: Point,
    from: Point,
    to: Point,
    one_way: bool,
) -> Result<Option<RefusedPlace>, CoreError> {
    let street = street_in(answer, name, near)?;
    let on_earth = |at: Point| LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace);
    let (from, to) = (on_earth(from)?, on_earth(to)?);
    Ok(street
        .and_then(|street| street.part(from, to, one_way))
        .map(|part| street_place(&part)))
}

/// The part of a road between two points put on the map, out of the answers for the way by road
/// from `from` to `to` and from `to` to `from`. Either may be missing. Absent when neither goes
/// from one to the other without going round.
///
/// # Errors
/// [`CoreError::BadPlace`] when a point is not on Earth.
#[uniffi::export]
#[expect(
    clippy::needless_pass_by_value,
    reason = "an optional value crosses the boundary owned"
)]
pub fn road_part(
    there: Option<Vec<u8>>,
    back: Option<Vec<u8>>,
    from: Point,
    to: Point,
    one_way: bool,
) -> Result<Option<RefusedPlace>, CoreError> {
    let on_earth = |at: Point| LatLng::new(at.lat, at.lng).map_err(|_| CoreError::BadPlace);
    let part = dw_route::road_part(
        there.as_deref(),
        back.as_deref(),
        on_earth(from)?,
        on_earth(to)?,
        one_way,
    );
    Ok(part.map(|part| street_place(&part)))
}

#[cfg(test)]
mod tests {
    use dw_route::{is_road_route, route_stops};

    use super::*;
    use crate::check::{ProblemKind, route_check_kept};
    use crate::{RouteStyle, VehicleKind, route_info};

    /// About 1.1 km eastwards on the equator.
    const ROUTE: &[u8] = br#"<gpx version="1.1"><trk><name>Test</name><trkseg>
<trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.01"/></trkseg></trk></gpx>"#;

    fn at(lat: f64, lng: f64) -> Point {
        Point { lat, lng }
    }

    fn entry(id: u32, name: &str, place: RefusedPlace) -> RefusedEntry {
        RefusedEntry {
            id,
            name: Some(name.to_owned()),
            enabled: true,
            place,
            hours: None,
        }
    }

    fn area() -> RefusedEntry {
        let corners = vec![
            at(-0.0002, 0.005),
            at(-0.0002, 0.0052),
            at(0.0002, 0.0052),
            at(0.0002, 0.005),
        ];
        entry(3, "Area", RefusedPlace::Area { corners })
    }

    #[test]
    fn the_list_is_read_back_and_new_entries_have_an_id() {
        let street = RefusedPlace::Street {
            points: vec![at(1.0, 2.0)],
            stretch: Some(vec![at(1.0, 2.0), at(1.0, 2.01)]),
            one_way: true,
        };
        let list = vec![
            area(),
            entry(0, "Street", street),
            entry(
                0,
                "Spot",
                RefusedPlace::Spot {
                    point: at(1.0, 2.0),
                },
            ),
        ];

        let read = read_refused(&write_refused(list.clone()).unwrap()).unwrap();

        let ids: Vec<u32> = read.iter().map(|entry| entry.id).collect();
        assert_eq!(ids, [3, 4, 5]);
        assert_eq!(read[1].place, list[1].place);
        assert_eq!(read_refused(b"other"), Err(RefusedError::Damaged));
    }

    #[test]
    fn an_area_that_is_none_says_why() {
        let corners = vec![
            at(0.0, 0.0),
            at(0.001, 0.001),
            at(0.0, 0.001),
            at(0.001, 0.0),
        ];
        assert_eq!(check_area(corners), Err(RefusedError::CrossesItself));
        let square = |side| vec![at(0.0, 0.0), at(0.0, side), at(side, side), at(side, 0.0)];
        assert_eq!(check_area(square(0.01)), Ok(true));
        assert_eq!(check_area(square(0.03)), Ok(false));
        assert_eq!(
            check_area(vec![at(0.0, 0.0), at(0.001, 0.001)]),
            Err(RefusedError::TooFewCorners { min: 3 })
        );
        assert_eq!(check_area(vec![at(91.0, 0.0)]), Err(RefusedError::BadPlace));
    }

    #[test]
    fn a_route_through_an_area_is_corrected_or_said_to_have_no_way_around() {
        let options = RouteOptions {
            style: RouteStyle::Comfortable,
            avoid_highways: false,
            avoid_tolls: false,
            avoid_ferries: false,
            avoid_unpaved: false,
            vehicle_kind: VehicleKind::Car,
            vehicle: None,
            curves: None,
            aboard: 1,
        };
        let problems = route_check_kept(ROUTE, false, None, vec![area()])
            .unwrap()
            .problems;
        assert_eq!(problems.len(), 1);
        assert_eq!(problems[0].kind, ProblemKind::RefusedArea);

        let asked =
            route_corrections(ROUTE, false, problems.clone(), options, vec![area()]).unwrap();
        assert_eq!(asked.asked.len(), 1);
        assert!(asked.asked[0].request.contains("exclude_polygons"));

        let none = RouteCorrectionAnswer {
            from_m: asked.asked[0].from_m,
            to_m: asked.asked[0].to_m,
            answer: None,
        };
        let same = corrected_route(
            ROUTE,
            false,
            problems.clone(),
            vec![none],
            vec![area()],
            "Test (fixed)",
        )
        .unwrap();
        assert_eq!((same.replaced, same.no_way_around), (0, problems));
        assert_eq!(same.not_asked, []);
        let info = route_info(&same.gpx).unwrap();
        assert_eq!(info.name.as_deref(), Some("Test (fixed)"));
    }

    #[test]
    fn a_corrected_route_keeps_its_stops_and_that_it_is_a_road_route() {
        let original = br#"<gpx version="1.1" creator="Drawnway road route">
<wpt lat="0" lon="0.002"><name>First</name><type>dw-stop</type></wpt>
<wpt lat="0" lon="0.004"><name>Second</name><type>dw-stop</type></wpt>
<trk><trkseg><trkpt lat="0" lon="0"/><trkpt lat="0" lon="0.2"/></trkseg></trk></gpx>"#;
        // A way from (0, 0) north and back down, in the encoding of the service.
        let way = br#"{"trip":{"legs":[{"shape":"??_ibE_ibE~hbE_ibE"}]}}"#;
        let corrected = |reversed| {
            let answer = RouteCorrectionAnswer {
                from_m: 0.0,
                to_m: 22_263.0,
                answer: Some(way.to_vec()),
            };
            corrected_route(
                original,
                reversed,
                Vec::new(),
                vec![answer],
                Vec::new(),
                "Fixed",
            )
            .unwrap()
        };

        let fixed = corrected(false);
        assert_eq!(fixed.replaced, 1);
        assert!(is_road_route(&fixed.gpx));
        assert_eq!(route_stops(&fixed.gpx), route_stops(original));
        let info = route_info(&fixed.gpx).unwrap();
        assert!(info.length_m > route_info(original).unwrap().length_m);

        let turned = corrected(true);
        assert!(!is_road_route(&turned.gpx));
        let mut backwards = route_stops(original);
        backwards.reverse();
        assert_eq!(route_stops(&turned.gpx), backwards);
    }

    #[test]
    fn a_zone_with_many_corners_serves_a_trip_and_is_never_kept() {
        let corners = (0..120)
            .map(|step| {
                let turn = f64::from(step) * std::f64::consts::TAU / 120.0;
                Point {
                    lat: 0.08 * turn.sin(),
                    lng: 0.5 + 0.08 * turn.cos(),
                }
            })
            .collect();
        let zone = RefusedEntry {
            id: 4_000_000_000,
            name: None,
            enabled: true,
            place: RefusedPlace::Area { corners },
            hours: None,
        };
        assert!(list_of(vec![zone.clone()]).is_ok());
        assert_eq!(
            write_refused(vec![zone]),
            Err(RefusedError::TooManyCorners { max: 50 })
        );
    }
}
