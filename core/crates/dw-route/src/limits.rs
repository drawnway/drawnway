//! The speed limit a country sets where no sign says otherwise, from a table built into the
//! library. It is an estimate: never one to warn a driver from.

use std::sync::LazyLock;

use dw_geo::Kph;

use crate::{SpeedLimit, SpeedLimitSource};

const TABLE: &str = include_str!("../data/default-limits.csv");
/// The table is a few rows a country. Rows past this are not read.
const MAX_ROWS: usize = 1_000;
pub(crate) const KPH_PER_MPH: f64 = 1.609_344;

/// Where a road runs, as far as default limits tell roads apart.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum RoadContext {
    Urban,
    Rural,
    Motorway,
}

#[derive(Debug, Clone, Copy)]
struct Row {
    country: [u8; 2],
    context: RoadContext,
    kph: f64,
}

static ROWS: LazyLock<Vec<Row>> = LazyLock::new(|| {
    TABLE
        .lines()
        .filter(|line| !line.starts_with('#'))
        .take(MAX_ROWS)
        .filter_map(row)
        .collect()
});

fn row(line: &str) -> Option<Row> {
    let mut fields = line.split(',');
    let country = fields.next()?.as_bytes().try_into().ok()?;
    let context = match fields.next()? {
        "urban" => RoadContext::Urban,
        "rural" => RoadContext::Rural,
        "motorway" => RoadContext::Motorway,
        _ => return None,
    };
    let limit = f64::from(fields.next()?.parse::<u16>().ok()?);
    let kph = match fields.next()? {
        "kmh" => limit,
        "mph" => limit * KPH_PER_MPH,
        _ => return None,
    };
    Some(Row {
        country,
        context,
        kph,
    })
}

/// The default limit of a country, named by its two-letter code, for a road of a context.
/// None where the table has no national value.
#[must_use]
pub fn default_limit(country: &str, context: RoadContext) -> Option<SpeedLimit> {
    ROWS.iter()
        .find(|row| row.context == context && row.country.eq_ignore_ascii_case(country.as_bytes()))
        .map(|row| SpeedLimit {
            limit: Kph::new(row.kph),
            source: SpeedLimitSource::Default,
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn kph(country: &str, context: RoadContext) -> Option<f64> {
        default_limit(country, context).map(|found| found.limit.get())
    }

    #[test]
    fn a_known_country_gives_an_estimate() {
        let found = default_limit("br", RoadContext::Motorway).unwrap();
        assert_eq!(found.source, SpeedLimitSource::Default);
        assert!((found.limit.get() - 110.0).abs() < 1e-9);
    }

    #[test]
    fn a_country_or_road_with_no_national_value_gives_none() {
        assert_eq!(kph("ZZ", RoadContext::Urban), None);
        assert_eq!(kph("US", RoadContext::Urban), None);
        assert_eq!(kph("DE", RoadContext::Motorway), None);
        assert_eq!(kph("", RoadContext::Rural), None);
    }

    #[test]
    fn a_country_that_signs_miles_is_turned_into_kilometers() {
        let kph = kph("GB", RoadContext::Urban).unwrap();
        assert!((kph - 48.280_32).abs() < 1e-6);
    }

    #[test]
    fn every_row_of_the_table_is_read() {
        let rows = TABLE.lines().filter(|line| !line.starts_with('#')).count();
        assert_eq!(ROWS.len(), rows);
    }
}
