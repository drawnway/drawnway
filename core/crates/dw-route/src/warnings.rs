//! Official weather warnings along a route, from the services of the countries it goes through.
//!
//! Only services that are free, need no key and say where a warning holds are read. A country
//! without one has no warnings here, and [`Warnings::complete`] is false for a route through it.

use std::iter::successors;

use dw_geo::{LatLng, Meters, Polyline};
use serde_json::Value;

use crate::RouteError;
use crate::weather::{LEAST_STEP_M, reached, spots};
use crate::xml::check_size;

/// The most warnings read from one answer.
const MOST_WARNINGS: usize = 1_000;
/// The most corners read from one answer, in all its areas: each is looked at along the whole way.
const MOST_CORNERS: usize = 100_000;
/// A longer title is cut: it comes from outside.
const LONGEST_TITLE: usize = 80;
/// How often the way is looked at for the area of a warning. Such areas are as large as states,
/// and one touched for less than this may be missed.
const LOOK_EVERY_M: f64 = 1_000.0;
/// On a very long way the looks are further apart.
const MOST_LOOKS: f64 = 1_000.0;
/// Brazil's service writes the time of Brasília.
const BRASILIA_S: i64 = -3 * 3_600;
const MINUTE_S: i64 = 60;
const HOUR_S: i64 = 3_600;
const DAY_S: i64 = 86_400;

/// South, west, north and east of where each service answers.
const UNITED_STATES: [[f64; 4]; 5] = [
    [24.4, -125.0, 49.4, -66.9],
    [51.0, -180.0, 71.5, -129.9],
    [18.5, -161.0, 22.5, -154.0],
    [17.6, -67.4, 18.6, -64.5],
    [13.0, 144.0, 15.5, 146.0],
];
const BRAZIL: [[f64; 4]; 1] = [[-33.8, -74.0, 5.3, -34.7]];

/// Brazil, drawn a little inside its land borders and out over the sea. A place outside it may be
/// in another country, about which no warning tells nothing.
const INSIDE_BRAZIL: [(f64, f64); 72] = [
    (5.3, -50.0),
    (4.0, -51.3),
    (3.5, -51.7),
    (2.2, -52.4),
    (2.0, -54.0),
    (1.7, -55.9),
    (1.6, -57.0),
    (1.2, -58.5),
    (1.2, -59.5),
    (3.3, -60.1),
    (4.4, -60.4),
    (4.3, -61.0),
    (3.9, -61.6),
    (3.3, -62.6),
    (2.2, -63.0),
    (1.7, -63.9),
    (0.5, -65.2),
    (0.4, -66.2),
    (0.9, -67.2),
    (0.9, -69.0),
    (0.0, -69.4),
    (-1.0, -69.2),
    (-4.0, -69.5),
    (-4.7, -70.3),
    (-5.4, -72.4),
    (-6.6, -73.0),
    (-7.6, -73.5),
    (-9.2, -72.7),
    (-9.2, -70.8),
    (-10.6, -70.3),
    (-10.7, -69.5),
    (-10.7, -68.7),
    (-10.5, -68.0),
    (-10.0, -67.2),
    (-9.6, -66.5),
    (-9.4, -65.4),
    (-9.6, -65.1),
    (-10.8, -65.1),
    (-11.8, -64.8),
    (-12.2, -64.0),
    (-12.4, -63.0),
    (-13.2, -61.5),
    (-13.4, -60.2),
    (-16.0, -59.9),
    (-16.1, -58.3),
    (-17.3, -58.2),
    (-17.9, -57.4),
    (-19.0, -57.5),
    (-20.1, -57.9),
    (-22.0, -57.7),
    (-21.9, -56.6),
    (-22.4, -55.6),
    (-23.8, -55.2),
    (-23.7, -54.4),
    (-24.2, -54.1),
    (-25.5, -54.4),
    (-25.4, -53.8),
    (-26.2, -53.5),
    (-27.0, -53.6),
    (-27.9, -54.7),
    (-28.6, -55.7),
    (-29.7, -56.8),
    (-30.0, -57.2),
    (-30.2, -56.4),
    (-30.6, -55.6),
    (-31.2, -54.3),
    (-32.3, -53.3),
    (-33.3, -53.2),
    (-33.8, -52.5),
    (-30.0, -47.0),
    (-23.0, -34.0),
    (0.0, -32.0),
];

/// Warnings for the beach, for crops and for health, which change nothing on the road.
const NOT_FOR_DRIVERS: [&str; 14] = [
    "surf",
    "rip current",
    "beach",
    "air quality",
    "heat",
    "freeze w",
    "frost adv",
    "cold w",
    "fire weather",
    "umidade",
    "calor",
    "temperatura",
    "onda de frio",
    "friagem",
];

/// Who gives a warning.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum WarningSource {
    /// The National Weather Service of the United States.
    Nws,
    /// The Instituto Nacional de Meteorologia of Brazil.
    Inmet,
}

impl WarningSource {
    fn covers(self, at: LatLng) -> bool {
        let boxes: &[[f64; 4]] = match self {
            Self::Nws => &UNITED_STATES,
            Self::Inmet => &BRAZIL,
        };
        boxes.iter().any(|&[south, west, north, east]| {
            (south..=north).contains(&at.lat()) && (west..=east).contains(&at.lng())
        })
    }
}

/// How bad it may get. The lowest step of a service, which asks for nothing, is left out.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum WarningLevel {
    Moderate,
    Severe,
    Extreme,
}

/// One thing to ask a service.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WarningQuestion {
    pub source: WarningSource,
    /// The place asked about, rounded to about 11 km. None when the service gives all its
    /// warnings at once and learns no place.
    pub place: Option<String>,
}

/// What a service answered to a question.
#[derive(Debug, Clone, Copy)]
pub struct WarningAnswer<'a> {
    pub question: &'a WarningQuestion,
    pub bytes: &'a [u8],
}

/// A warning in force where and when the driver goes through.
#[derive(Debug, Clone, PartialEq)]
pub struct OfficialWarning {
    pub source: WarningSource,
    pub level: WarningLevel,
    /// As the service wrote it, in its language.
    pub title: String,
    /// It is of flooding, and more than the lowest step the service gives to rain.
    pub floods: bool,
    pub from: Meters,
    pub to: Meters,
    /// When it ends, in seconds since 1970.
    pub until_unix: i64,
}

/// The warnings for one trip.
#[derive(Debug, Clone, PartialEq)]
pub struct Warnings {
    /// By where they begin, the worst first.
    pub ahead: Vec<OfficialWarning>,
    /// The whole way is known: near every part of it a service was asked, and all it said was read.
    pub complete: bool,
    /// Which of the answers could not be read, by their place among those given.
    pub unread: Vec<usize>,
}

/// A warning written in a way not known here: that it is missing has to be said.
struct Unreadable;

/// A warning before it is laid on the route.
#[derive(Clone)]
struct Told {
    level: WarningLevel,
    title: String,
    floods: bool,
    starts: i64,
    ends: i64,
}

fn rounded(at: LatLng) -> String {
    format!("{:.1},{:.1}", at.lat(), at.lng())
}

/// What to ask for a route. Empty where no service is known.
#[must_use]
pub fn warning_questions(line: &Polyline) -> Vec<WarningQuestion> {
    let mut questions: Vec<WarningQuestion> = Vec::new();
    for along in spots(line) {
        let at = line.point_at(Meters::new(along));
        for source in [WarningSource::Nws, WarningSource::Inmet] {
            let question = WarningQuestion {
                source,
                place: (source == WarningSource::Nws).then(|| rounded(at)),
            };
            // At most a dozen of them.
            if source.covers(at) && !questions.contains(&question) {
                questions.push(question);
            }
        }
    }
    questions
}

/// The warnings a driver meets who leaves at `leaves_unix` and takes `seconds`, when that is
/// known. A question with no answer is left out of `answers`, and one that cannot be read counts
/// as none: both make the result not [`Warnings::complete`].
#[must_use]
pub fn warnings_along(
    answers: &[WarningAnswer<'_>],
    line: &Polyline,
    leaves_unix: i64,
    seconds: Option<f64>,
) -> Warnings {
    let when = reached(line, leaves_unix, seconds);
    let spots: Vec<(f64, LatLng)> = spots(line)
        .into_iter()
        .map(|along| (along, line.point_at(Meters::new(along))))
        .collect();
    let looks = looks(line);
    let mut found = Vec::new();
    let mut answered: Vec<&WarningQuestion> = Vec::new();
    let mut unread = Vec::new();
    for (at, answer) in answers.iter().enumerate() {
        let read = match answer.question.source {
            WarningSource::Nws => read_nws(answer, &spots),
            WarningSource::Inmet => read_inmet(answer.bytes, &looks),
        };
        let Ok((warnings, whole)) = read else {
            unread.push(at);
            continue;
        };
        if whole {
            answered.push(answer.question);
        }
        let in_force = warnings.into_iter().filter(|(told, from, to)| {
            told.starts <= when(to.get()) && told.ends >= when(from.get())
        });
        found.extend(in_force.map(|(told, from, to)| OfficialWarning {
            source: answer.question.source,
            level: told.level,
            title: told.title,
            floods: told.floods,
            from,
            to,
            until_unix: told.ends,
        }));
    }
    let by_country = answered.iter().any(|one| one.place.is_none())
        && looks.iter().all(|&(_, at)| inside(&INSIDE_BRAZIL, at));
    // Between places far apart there is room for a county and its warning.
    let near = spots
        .iter()
        .zip(spots.iter().skip(1))
        .all(|(a, b)| b.0 - a.0 < LEAST_STEP_M + 1.0);
    let by_place = near
        && spots.iter().all(|&(_, at)| {
            let place = rounded(at);
            answered
                .iter()
                .any(|one| one.place.as_ref() == Some(&place))
        });
    Warnings {
        ahead: joined(found),
        complete: by_country || by_place,
        unread,
    }
}

/// The same warning from two offices, or for two areas side by side, is one to the driver.
fn joined(mut found: Vec<OfficialWarning>) -> Vec<OfficialWarning> {
    found.sort_by(|a, b| {
        a.from
            .get()
            .total_cmp(&b.from.get())
            .then(b.level.cmp(&a.level))
    });
    let mut joined: Vec<OfficialWarning> = Vec::new();
    for warning in found {
        let same = joined.iter_mut().find(|before| {
            before.source == warning.source
                && before.level == warning.level
                && before.title == warning.title
                && before.floods == warning.floods
                && before.until_unix == warning.until_unix
                && warning.from.get() <= before.to.get()
        });
        if let Some(before) = same {
            before.to = Meters::new(before.to.get().max(warning.to.get()));
        } else {
            joined.push(warning);
        }
    }
    // Inside one of its kind that is as bad and lasts as long, a warning tells nothing more.
    let all = joined.clone();
    joined.retain(|warning| {
        !all.iter().any(|wider| {
            wider != warning
                && wider.level >= warning.level
                && wider.source == warning.source
                && wider.title == warning.title
                && wider.floods >= warning.floods
                && wider.from.get() <= warning.from.get()
                && wider.to.get() >= warning.to.get()
                && wider.until_unix >= warning.until_unix
        })
    });
    joined
}

/// The warnings of an answer with where each holds, and whether all of them could be read.
type Read = Result<(Vec<(Told, Meters, Meters)>, bool), RouteError>;

fn json(bytes: &[u8]) -> Result<Value, RouteError> {
    check_size(bytes)?;
    serde_json::from_slice(bytes).map_err(|error| RouteError::Json(Box::new(error)))
}

/// The active warnings at one place. It stands for the way from the place before to the one after.
fn read_nws(answer: &WarningAnswer<'_>, spots: &[(f64, LatLng)]) -> Read {
    let json = json(answer.bytes)?;
    let features = json
        .get("features")
        .and_then(Value::as_array)
        .ok_or(RouteError::UnknownFormat)?;
    let mut whole = features.len() <= MOST_WARNINGS;
    let mut told = Vec::new();
    for feature in features.iter().take(MOST_WARNINGS) {
        match feature
            .get("properties")
            .ok_or(Unreadable)
            .and_then(nws_warning)
        {
            Ok(warning) => told.extend(warning),
            Err(Unreadable) => whole = false,
        }
    }
    let mut found = Vec::new();
    for (index, &(along, at)) in spots.iter().enumerate() {
        if answer.question.place.as_ref() != Some(&rounded(at)) {
            continue;
        }
        let near = |index: Option<usize>| {
            let spot = index.and_then(|index| spots.get(index));
            Meters::new(spot.map_or(along, |spot| spot.0))
        };
        let (from, to) = (near(index.checked_sub(1)), near(index.checked_add(1)));
        found.extend(told.iter().cloned().map(|told| (told, from, to)));
    }
    Ok((found, whole))
}

/// None for a warning that changes nothing on the road.
fn nws_warning(warning: &Value) -> Result<Option<Told>, Unreadable> {
    let text = |name: &str| warning.get(name).and_then(Value::as_str);
    let time = |name: &str| text(name).and_then(|text| unix_of(text, 0));
    // Tests and drills are sent the same way.
    if text("status").ok_or(Unreadable)? != "Actual" || text("messageType") == Some("Cancel") {
        return Ok(None);
    }
    let Some(title) = title_of(text("event").ok_or(Unreadable)?) else {
        return Ok(None);
    };
    Ok(Some(Told {
        floods: title.to_lowercase().contains("flood"),
        level: match text("severity").ok_or(Unreadable)? {
            "Moderate" => WarningLevel::Moderate,
            "Severe" => WarningLevel::Severe,
            "Extreme" => WarningLevel::Extreme,
            "Minor" | "Unknown" => return Ok(None),
            _ => return Err(Unreadable),
        },
        title,
        starts: time("onset")
            .or_else(|| time("effective"))
            .ok_or(Unreadable)?,
        ends: time("ends").or_else(|| time("expires")).ok_or(Unreadable)?,
    }))
}

/// All the warnings of the country, each with its area.
fn read_inmet(bytes: &[u8], looks: &[(f64, LatLng)]) -> Read {
    let json = json(bytes)?;
    let lists = ["hoje", "futuro"].map(|name| json.get(name).and_then(Value::as_array));
    if lists.iter().all(Option::is_none) {
        return Err(RouteError::UnknownFormat);
    }
    let mut found = Vec::new();
    let mut corners = 0;
    let mut whole = lists.iter().flatten().map(|list| list.len()).sum::<usize>() <= MOST_WARNINGS;
    let warnings = lists.into_iter().flatten().flatten().take(MOST_WARNINGS);
    for warning in warnings {
        if warning.get("encerrado").and_then(Value::as_bool) == Some(true) {
            continue;
        }
        let Some(areas) = areas_of(warning) else {
            whole = false;
            continue;
        };
        corners += areas.iter().map(|area| area.corners.len()).sum::<usize>();
        if corners > MOST_CORNERS {
            return Ok((found, false));
        }
        let stretches: Vec<_> = areas
            .iter()
            .flat_map(|area| area.stretches(looks))
            .collect();
        if stretches.is_empty() {
            continue;
        }
        if found.len() + stretches.len() > MOST_WARNINGS {
            return Ok((found, false));
        }
        match inmet_warning(warning) {
            Ok(None) => {}
            Ok(Some(told)) => {
                found.extend(
                    stretches
                        .into_iter()
                        .map(|(from, to)| (told.clone(), from, to)),
                );
            }
            Err(Unreadable) => whole = false,
        }
    }
    Ok((found, whole))
}

/// None for a warning that changes nothing on the road.
fn inmet_warning(warning: &Value) -> Result<Option<Told>, Unreadable> {
    let text = |name: &str| warning.get(name).and_then(Value::as_str).ok_or(Unreadable);
    let time = |name: &str| unix_of(text(name)?, BRASILIA_S).ok_or(Unreadable);
    let Some(title) = title_of(text("descricao")?) else {
        return Ok(None);
    };
    let level = match text("severidade")? {
        "Perigo Potencial" => WarningLevel::Moderate,
        "Perigo" => WarningLevel::Severe,
        "Grande Perigo" => WarningLevel::Extreme,
        _ => return Err(Unreadable),
    };
    Ok(Some(Told {
        level,
        // The lowest step is in force on most days of a rainy season, and calls the risk low.
        floods: level > WarningLevel::Moderate && tells_of_floods(warning.get("riscos")),
        title,
        starts: time("inicio")?,
        ends: time("fim")?,
    }))
}

/// What may come of the weather: a text, or a list of them.
fn tells_of_floods(risks: Option<&Value>) -> bool {
    let floods = |text: &str| {
        let text = text.to_lowercase();
        ["alagamento", "inundaç", "enchente", "enxurrada"]
            .iter()
            .any(|word| text.contains(word))
    };
    match risks {
        Some(Value::String(text)) => floods(text),
        Some(Value::Array(list)) => list.iter().filter_map(Value::as_str).any(floods),
        _ => false,
    }
}

/// The areas of a warning, written as `GeoJSON` inside a text. None when one cannot be read.
fn areas_of(warning: &Value) -> Option<Vec<Area>> {
    let shape: Value = serde_json::from_str(warning.get("poligono")?.as_str()?).ok()?;
    let coordinates = shape.get("coordinates")?;
    // The first ring is the outside. A hole would only make a warning come where none is.
    let outsides: Vec<&Value> = match shape.get("type")?.as_str()? {
        "Polygon" => vec![coordinates.get(0)?],
        "MultiPolygon" => coordinates
            .as_array()?
            .iter()
            .map(|area| area.get(0))
            .collect::<Option<_>>()?,
        _ => return None,
    };
    outsides.into_iter().map(area_of).collect()
}

/// An area as large and as tangled as its service draws it.
struct Area {
    corners: Vec<(f64, f64)>,
    /// Its south, west, north and east, to pass by most of the way without a look at the corners.
    bounds: [f64; 4],
}

fn area_of(ring: &Value) -> Option<Area> {
    let corner = |pair: &Value| {
        let (lng, lat) = (pair.get(0)?.as_f64()?, pair.get(1)?.as_f64()?);
        LatLng::new(lat, lng).ok().map(|at| (at.lat(), at.lng()))
    };
    let corners: Vec<_> = ring.as_array()?.iter().map(corner).collect::<Option<_>>()?;
    let bounds = corners.iter().fold(
        [f64::MAX, f64::MAX, f64::MIN, f64::MIN],
        |[south, west, north, east], &(lat, lng)| {
            [south.min(lat), west.min(lng), north.max(lat), east.max(lng)]
        },
    );
    (corners.len() > 2).then_some(Area { corners, bounds })
}

/// Whether a way from `at` to the east goes over an odd number of sides. No area read here goes
/// over the 180th meridian.
fn inside(corners: &[(f64, f64)], at: LatLng) -> bool {
    let next = corners.iter().skip(1).chain(corners.first());
    let crossed = corners.iter().zip(next).filter(|&(a, b)| {
        (a.0 > at.lat()) != (b.0 > at.lat())
            && at.lng() < a.1 + (at.lat() - a.0) / (b.0 - a.0) * (b.1 - a.1)
    });
    crossed.count() % 2 == 1
}

impl Area {
    fn contains(&self, at: LatLng) -> bool {
        let [south, west, north, east] = self.bounds;
        (south..=north).contains(&at.lat())
            && (west..=east).contains(&at.lng())
            && inside(&self.corners, at)
    }

    /// Where the way is inside, from the look before to the look after: early and never late.
    fn stretches(&self, looks: &[(f64, LatLng)]) -> Vec<(Meters, Meters)> {
        let mut found = Vec::new();
        let mut before = 0.0;
        let mut entered = None;
        for &(along, at) in looks {
            if self.contains(at) {
                entered.get_or_insert(before);
            } else if let Some(from) = entered.take() {
                found.push((Meters::new(from), Meters::new(along)));
            }
            before = along;
        }
        found.extend(entered.map(|from| (Meters::new(from), Meters::new(before))));
        found
    }
}

/// Places along the way with how far along they are, its ends with them.
fn looks(line: &Polyline) -> Vec<(f64, LatLng)> {
    let length = line.length().get();
    let step = (length / MOST_LOOKS).max(LOOK_EVERY_M);
    successors(Some(0.0), |along| Some(along + step))
        .take_while(|&along| along < length)
        .chain([length])
        .map(|along| (along, line.point_at(Meters::new(along))))
        .collect()
}

/// A title that is short, on one line and matters to a driver.
fn title_of(text: &str) -> Option<String> {
    let title: String = text
        .chars()
        .filter(|letter| !letter.is_control())
        .take(LONGEST_TITLE)
        .collect();
    let title = title.trim();
    let low = title.to_lowercase();
    let told = !title.is_empty() && !NOT_FOR_DRIVERS.iter().any(|word| low.contains(word));
    told.then(|| title.to_owned())
}

/// `2026-12-25T22:00:00-08:00` or `2026-12-25 22:00`, the second in a zone `usual_s` from UTC.
fn unix_of(text: &str, usual_s: i64) -> Option<i64> {
    let number = |from: usize, to: usize| -> Option<i64> {
        let digits = text.get(from..to)?;
        let plain = digits.bytes().all(|digit| digit.is_ascii_digit());
        plain.then(|| digits.parse().ok())?
    };
    let (year, month, day) = (number(0, 4)?, number(5, 7)?, number(8, 10)?);
    let (hour, minute) = (number(11, 13)?, number(14, 16)?);
    let second = number(17, 19).unwrap_or(0);
    let fits = (1..=12).contains(&month) && (1..=31).contains(&day) && hour < 24 && minute < 60;
    if !fits {
        return None;
    }
    let offset = match text.get(19..20) {
        Some("Z") => 0,
        Some(sign @ ("+" | "-")) => {
            let away = number(20, 22)? * HOUR_S + number(23, 25)? * MINUTE_S;
            if sign == "-" { -away } else { away }
        }
        _ => usual_s,
    };
    // Days since 1970, in years that begin in March so that a leap day comes last.
    let year = if month <= 2 { year - 1 } else { year };
    let day_of_year = (153 * ((month + 9) % 12) + 2) / 5 + day - 1;
    let days = year * 365 + year / 4 - year / 100 + year / 400 + day_of_year - 719_468;
    Some(days * DAY_S + hour * HOUR_S + minute * MINUTE_S + second - offset)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 2026-12-25 12:00 UTC.
    const NOON: i64 = 1_798_200_000;

    fn line(from: (f64, f64), to: (f64, f64)) -> Polyline {
        let at = |(lat, lng)| LatLng::new(lat, lng).unwrap();
        Polyline::new(vec![at(from), at(to)]).unwrap()
    }

    /// From the MASP 60 km to the west, all in Brazil.
    fn brazil() -> Polyline {
        line((-23.56, -46.65), (-23.56, -47.24))
    }

    fn inmet(name: &str, level: &str, west: f64, times: (&str, &str)) -> String {
        let east = west + 0.2;
        format!(
            r#"{{"encerrado":false,"descricao":"{name}","severidade":"{level}","inicio":"{}","fim":"{}",
            "poligono":"{{\"type\":\"Polygon\",\"coordinates\":[[[{west},-24],[{east},-24],[{east},-23],[{west},-23],[{west},-24]]]}}"}}"#,
            times.0, times.1
        )
    }

    fn told(line: &Polyline, answers: &[&str]) -> Warnings {
        let questions = warning_questions(line);
        let answers: Vec<_> = questions
            .iter()
            .zip(answers)
            .map(|(question, answer)| WarningAnswer {
                question,
                bytes: answer.as_bytes(),
            })
            .collect();
        warnings_along(&answers, line, NOON, Some(3_600.0))
    }

    const TODAY: (&str, &str) = ("2026-12-25 00:00", "2026-12-25 23:59");

    #[test]
    fn a_warning_is_told_where_the_route_enters_its_area() {
        let storm = inmet("Tempestade", "Perigo", -47.0, TODAY);
        let found = told(
            &brazil(),
            &[&format!(r#"{{"hoje":[{storm}],"futuro":[]}}"#)],
        );
        assert!(found.complete);
        let [storm] = found.ahead.as_slice() else {
            panic!("{found:?}")
        };
        assert_eq!(
            (storm.level, storm.title.as_str()),
            (WarningLevel::Severe, "Tempestade")
        );
        // 0.15 degrees of longitude from the start.
        assert!(
            (14_200.0..15_300.0).contains(&storm.from.get()),
            "{storm:?}"
        );
        // 23:59 in Brasília.
        assert_eq!(storm.until_unix, NOON + 14 * HOUR_S + 59 * MINUTE_S);
    }

    #[test]
    fn a_warning_that_is_over_ends_early_or_is_for_the_beach_is_not_told() {
        let past = inmet(
            "Tempestade",
            "Perigo",
            -47.0,
            ("2026-12-25 00:00", "2026-12-25 08:00"),
        );
        let later = inmet(
            "Tempestade",
            "Perigo",
            -47.0,
            ("2026-12-26 00:00", "2026-12-26 08:00"),
        );
        let dry = inmet("Baixa Umidade", "Perigo", -47.0, TODAY);
        let closed = inmet("Tempestade", "Perigo", -47.0, TODAY).replace("false", "true");
        let all = format!(r#"{{"hoje":[{past},{dry},{closed}],"futuro":[{later}]}}"#);
        let found = told(&brazil(), &[&all]);
        assert_eq!((found.ahead.len(), found.complete), (0, true), "{found:?}");
    }

    #[test]
    fn only_a_warning_worse_than_the_lowest_step_is_of_floods() {
        let floods = |level: &str, risks: &str| {
            let risks = format!(r#"{{"riscos":{risks},"encerrado""#);
            let warning = inmet("Chuvas Intensas", level, -47.0, TODAY);
            let warning = warning.replacen(r#"{"encerrado""#, &risks, 1);
            let found = told(&brazil(), &[&format!(r#"{{"hoje":[{warning}]}}"#)]);
            found.ahead.first().unwrap().floods
        };
        assert!(floods(
            "Perigo",
            r#"["Risco de queda de árvores e de Alagamentos."]"#
        ));
        assert!(floods("Grande Perigo", r#""Risco de inundações""#));
        assert!(!floods("Perigo", r#"["Risco de queda de árvores."]"#));
        // This one says the risk is low, and is in force on most days.
        assert!(!floods(
            "Perigo Potencial",
            r#"["Baixo risco de alagamentos."]"#
        ));
    }

    #[test]
    fn areas_side_by_side_with_the_same_warning_are_one() {
        let (near, far) = (
            inmet("Tempestade", "Perigo", -46.9, TODAY),
            inmet("Tempestade", "Perigo", -47.0, TODAY),
        );
        let found = told(&brazil(), &[&format!(r#"{{"hoje":[{far},{near}]}}"#)]);
        assert_eq!(found.ahead.len(), 1, "{found:?}");
    }

    #[test]
    fn a_milder_warning_inside_a_worse_one_of_the_same_kind_is_not_told() {
        let mild = inmet("Tempestade", "Perigo Potencial", -47.0, TODAY);
        let rain = inmet("Chuvas Intensas", "Perigo Potencial", -47.0, TODAY);
        let worse = inmet("Tempestade", "Perigo", -47.0, TODAY);
        let brief = inmet(
            "Tempestade",
            "Perigo",
            -47.0,
            ("2026-12-25 00:00", "2026-12-25 12:00"),
        );
        let levels = |warnings: [&str; 3]| {
            let all = format!(r#"{{"hoje":[{}]}}"#, warnings.join(","));
            let found = told(&brazil(), &[&all]);
            found.ahead.iter().map(|one| one.level).collect::<Vec<_>>()
        };
        let (moderate, severe) = (WarningLevel::Moderate, WarningLevel::Severe);
        assert_eq!(levels([&mild, &rain, &worse]), [severe, moderate]);
        // The worse one ends before: the milder one still holds after it.
        assert_eq!(levels([&mild, &mild, &brief]), [severe, moderate]);
    }

    #[test]
    fn what_the_service_does_not_cover_is_never_said_to_be_clear() {
        let clear = [r#"{"hoje":[],"futuro":[]}"#];
        let around = |(lat, lng): (f64, f64)| line((lat, lng), (lat + 0.01, lng));
        // Brasília, Foz do Iguaçu's east, Corumbá's east, Manaus, Oiapoque's south, Porto Alegre.
        for home in [
            (-15.8, -47.9),
            (-25.45, -54.2),
            (-19.1, -57.3),
            (-3.1, -60.0),
            (2.5, -51.0),
            (-30.0, -51.2),
        ] {
            assert!(told(&around(home), &clear).complete, "{home:?}");
        }
        // Asunción, Santa Cruz de la Sierra, La Paz, Ciudad del Este, Posadas, Iquitos, Letícia.
        for abroad in [
            (-25.3, -57.6),
            (-17.8, -63.2),
            (-16.5, -68.1),
            (-25.5, -54.65),
            (-27.4, -55.9),
            (-3.7, -73.2),
            (-4.2, -69.95),
        ] {
            assert!(!told(&around(abroad), &clear).complete, "{abroad:?}");
        }
    }

    #[test]
    fn a_long_way_asked_at_far_places_is_not_said_to_be_whole() {
        let calm = r#"{"features":[]}"#;
        let whole = |east: f64| {
            let line = line((40.0, -105.0), (40.0, east));
            told(&line, &[calm; 12]).complete
        };
        assert!(whole(-103.5));
        assert!(!whole(-98.0));
    }

    #[test]
    fn a_warning_that_cannot_be_read_is_said_to_be_missing() {
        let storm = inmet("Tempestade", "Perigo", -47.0, TODAY);
        for broken in [
            storm.replace("2026-12-25 23:59", "amanhã"),
            storm.replace("Perigo", "Vermelho"),
            storm.replace("descricao", "nome"),
        ] {
            let found = told(&brazil(), &[&format!(r#"{{"hoje":[{broken}]}}"#)]);
            assert_eq!((found.ahead.len(), found.complete), (0, false), "{broken}");
        }
        let line = line((40.0, -105.0), (40.0, -105.05));
        let wind = nws("High Wind Warning", "Severe", "Actual");
        for broken in [
            wind.replace("expires", "over"),
            wind.replace("Severe", "Purple"),
        ] {
            let found = told(&line, &[&broken, &broken]);
            assert_eq!((found.ahead.len(), found.complete), (0, false), "{broken}");
        }
    }

    #[test]
    fn an_answer_that_cannot_be_read_is_named_and_one_that_says_nothing_is_not() {
        assert_eq!(told(&brazil(), &["{}"]).unread, [0]);
        assert_eq!(told(&brazil(), &["not json"]).unread, [0]);
        assert_eq!(
            told(&brazil(), &[r#"{"hoje":[],"futuro":[]}"#]).unread,
            [0_usize; 0]
        );
    }

    #[test]
    fn an_answer_too_large_to_read_whole_is_said_to_be_incomplete() {
        let far = inmet("Tempestade", "Perigo", -40.0, TODAY);
        let many = vec![far.as_str(); MOST_WARNINGS + 1].join(",");
        assert!(!told(&brazil(), &[&format!(r#"{{"hoje":[{many}]}}"#)]).complete);

        let ring = vec!["[-40,-10]"; MOST_CORNERS + 1].join(",");
        let huge = format!(
            r#"{{"descricao":"Tempestade","severidade":"Perigo","inicio":"{}","fim":"{}",
            "poligono":"{{\"type\":\"Polygon\",\"coordinates\":[[{ring}]]}}"}}"#,
            TODAY.0, TODAY.1
        );
        assert!(!told(&brazil(), &[&format!(r#"{{"hoje":[{huge}]}}"#)]).complete);
    }

    #[test]
    fn the_same_warning_with_another_end_keeps_its_own() {
        let near = inmet(
            "Tempestade",
            "Perigo",
            -46.8,
            ("2026-12-25 00:00", "2026-12-25 13:00"),
        );
        let far = inmet("Tempestade", "Perigo", -46.95, TODAY);
        let found = told(&brazil(), &[&format!(r#"{{"hoje":[{far},{near}]}}"#)]);
        let ends: Vec<_> = found.ahead.iter().map(|one| one.until_unix).collect();
        assert_eq!(
            ends,
            [NOON + 4 * HOUR_S, NOON + 14 * HOUR_S + 59 * MINUTE_S]
        );
    }

    #[test]
    fn an_area_that_cannot_be_read_or_no_answer_is_said_to_be_incomplete() {
        let broken = r#"{"hoje":[{"descricao":"Tempestade","poligono":"{}"}]}"#;
        for answers in [&[broken][..], &["<html>"], &[]] {
            let found = told(&brazil(), answers);
            assert_eq!((found.ahead.len(), found.complete), (0, false));
        }
    }

    fn nws(event: &str, severity: &str, status: &str) -> String {
        format!(
            r#"{{"features":[{{"properties":{{"status":"{status}","messageType":"Alert","severity":"{severity}","event":"{event}",
            "onset":"2026-12-25T04:00:00-08:00","ends":null,"expires":"2026-12-25T06:00:00-08:00"}}}}]}}"#
        )
    }

    #[test]
    fn places_in_the_united_states_are_asked_one_by_one_and_rounded() {
        let line = line((40.0, -105.0), (40.0, -105.34));
        let places: Vec<_> = warning_questions(&line)
            .into_iter()
            .map(|question| question.place.unwrap())
            .collect();
        assert_eq!(places, ["40.0,-105.0", "40.0,-105.2", "40.0,-105.3"]);

        let wind = nws("High Wind Warning", "Severe", "Actual");
        let calm = r#"{"features":[]}"#;
        let found = told(&line, &[&wind, &wind, calm]);
        assert!(found.complete);
        let [wind] = found.ahead.as_slice() else {
            panic!("{found:?}")
        };
        assert_eq!(wind.until_unix, NOON + 2 * HOUR_S);
        assert!(
            (wind.to.get() - line.length().get()).abs() < 1.0,
            "{wind:?}"
        );
        assert!(!told(&line, &[calm]).complete);
    }

    #[test]
    fn drills_and_small_warnings_are_not_told() {
        let line = line((40.0, -105.0), (40.0, -105.05));
        for quiet in [
            nws("High Wind Warning", "Severe", "Test"),
            nws("Flood Advisory", "Minor", "Actual"),
            nws("Rip Current Statement", "Moderate", "Actual"),
        ] {
            assert_eq!(told(&line, &[&quiet, &quiet]).ahead, [], "{quiet}");
        }
    }

    #[test]
    fn a_country_with_no_known_service_is_asked_nothing() {
        let line = line((40.41, -3.70), (40.45, -3.69));
        assert_eq!(warning_questions(&line), []);
        assert!(!told(&line, &[]).complete);
    }

    #[test]
    fn times_are_read_with_their_zone_and_leap_days() {
        assert_eq!(unix_of("1970-01-01T00:00:00Z", 0), Some(0));
        assert_eq!(unix_of("2024-02-29T23:59:00+01:00", 0), Some(1_709_247_540));
        assert_eq!(unix_of("2026-12-25 09:00", BRASILIA_S), Some(NOON));
        assert_eq!(unix_of("2026-12-25T12:00:59Z", 0), Some(NOON + 59));
        for wrong in [
            "",
            "2026-13-01 00:00",
            "2026-1-01 00:00",
            "2026-12-25",
            "+026-12-25 09:00",
            "ééééééééééééé",
        ] {
            assert_eq!(unix_of(wrong, 0), None, "{wrong}");
        }
    }
}
