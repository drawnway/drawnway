//! The envelope of every answer of the map service (Overpass). What is inside is read by the
//! module that asked.

use serde_json::Value;

use crate::RouteError;
use crate::xml::check_size;

/// The elements of a whole answer.
///
/// # Errors
/// [`RouteError::Json`] for broken JSON, [`RouteError::UnknownFormat`] when it is not such an
/// answer or is only part of one, and the size errors of any file.
pub(crate) fn elements(answer: &[u8]) -> Result<Vec<Value>, RouteError> {
    check_size(answer)?;
    let mut answer: Value =
        serde_json::from_slice(answer).map_err(|error| RouteError::Json(Box::new(error)))?;
    // The service says in a remark that it gave up part way. Such an answer is never used: what
    // is missing from it would be taken for what is not there.
    if answer.get("remark").is_some() {
        return Err(RouteError::UnknownFormat);
    }
    match answer.get_mut("elements").map(Value::take) {
        Some(Value::Array(elements)) => Ok(elements),
        _ => Err(RouteError::UnknownFormat),
    }
}
