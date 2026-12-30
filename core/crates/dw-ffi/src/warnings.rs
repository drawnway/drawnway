//! Official weather warnings along a route, for the platform that asks their services.

use dw_geo::Meters;
use dw_route::WarningAnswer;

use crate::electric::whole;
use crate::{CoreError, Point};

/// Who gives a warning.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WarningSource {
    /// The National Weather Service of the United States.
    Nws,
    /// The Instituto Nacional de Meteorologia of Brazil.
    Inmet,
}

impl From<dw_route::WarningSource> for WarningSource {
    fn from(source: dw_route::WarningSource) -> Self {
        match source {
            dw_route::WarningSource::Nws => Self::Nws,
            dw_route::WarningSource::Inmet => Self::Inmet,
        }
    }
}

impl From<WarningSource> for dw_route::WarningSource {
    fn from(source: WarningSource) -> Self {
        match source {
            WarningSource::Nws => Self::Nws,
            WarningSource::Inmet => Self::Inmet,
        }
    }
}

/// How bad it may get.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WarningLevel {
    Moderate,
    Severe,
    Extreme,
}

impl From<dw_route::WarningLevel> for WarningLevel {
    fn from(level: dw_route::WarningLevel) -> Self {
        match level {
            dw_route::WarningLevel::Moderate => Self::Moderate,
            dw_route::WarningLevel::Severe => Self::Severe,
            dw_route::WarningLevel::Extreme => Self::Extreme,
        }
    }
}

/// One thing to ask a service.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WarningQuestion {
    pub source: WarningSource,
    /// The place asked about, rounded to about 11 km. None when the service gives all its
    /// warnings at once and learns no place.
    pub place: Option<String>,
}

/// What a service answered to a question.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct WarningReply {
    pub question: WarningQuestion,
    pub bytes: Vec<u8>,
}

/// A warning in force where and when the driver goes through, in meters along the line.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OfficialWarning {
    pub source: WarningSource,
    pub level: WarningLevel,
    /// As the service wrote it, in its language.
    pub title: String,
    /// It is of flooding, and worse than the lowest step of the service.
    pub floods: bool,
    pub from_m: f64,
    pub to_m: f64,
    /// When it ends, in seconds since 1970.
    pub until_unix: i64,
}

impl From<OfficialWarning> for dw_route::OfficialWarning {
    fn from(warning: OfficialWarning) -> Self {
        Self {
            source: warning.source.into(),
            level: match warning.level {
                WarningLevel::Moderate => dw_route::WarningLevel::Moderate,
                WarningLevel::Severe => dw_route::WarningLevel::Severe,
                WarningLevel::Extreme => dw_route::WarningLevel::Extreme,
            },
            title: warning.title,
            floods: warning.floods,
            from: Meters::new(warning.from_m),
            to: Meters::new(warning.to_m),
            until_unix: warning.until_unix,
        }
    }
}

/// The warnings for one trip.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct Warnings {
    pub ahead: Vec<OfficialWarning>,
    /// Every place of the route was asked about and answered.
    pub complete: bool,
    /// Which of the replies could not be read, by their place among those given.
    #[uniffi(default = [])]
    pub unread: Vec<u32>,
}

/// What to ask for a line. Empty where no service is known.
///
/// # Errors
/// [`CoreError::BadPlace`] or a route error for points that make no line.
#[uniffi::export]
pub fn warning_questions(line: Vec<Point>) -> Result<Vec<WarningQuestion>, CoreError> {
    let questions = dw_route::warning_questions(&whole(line)?);
    Ok(questions
        .into_iter()
        .map(|question| WarningQuestion {
            source: question.source.into(),
            place: question.place,
        })
        .collect())
}

/// The warnings met by a driver who leaves at `leaves_unix` and takes `seconds`. A question with
/// no answer is left out of `replies`.
///
/// # Errors
/// [`CoreError::BadPlace`] or a route error for points that make no line.
#[uniffi::export]
pub fn warnings_along(
    replies: Vec<WarningReply>,
    line: Vec<Point>,
    leaves_unix: i64,
    seconds: Option<f64>,
) -> Result<Warnings, CoreError> {
    let replies: Vec<(dw_route::WarningQuestion, Vec<u8>)> = replies
        .into_iter()
        .map(|reply| {
            let question = dw_route::WarningQuestion {
                source: reply.question.source.into(),
                place: reply.question.place,
            };
            (question, reply.bytes)
        })
        .collect();
    let answers: Vec<_> = replies
        .iter()
        .map(|(question, bytes)| WarningAnswer { question, bytes })
        .collect();
    let found = dw_route::warnings_along(&answers, &whole(line)?, leaves_unix, seconds);
    let ahead = found
        .ahead
        .into_iter()
        .map(|warning| OfficialWarning {
            source: warning.source.into(),
            level: warning.level.into(),
            title: warning.title,
            floods: warning.floods,
            from_m: Meters::get(warning.from),
            to_m: Meters::get(warning.to),
            until_unix: warning.until_unix,
        })
        .collect();
    Ok(Warnings {
        ahead,
        complete: found.complete,
        unread: found
            .unread
            .into_iter()
            .filter_map(|at| u32::try_from(at).ok())
            .collect(),
    })
}
