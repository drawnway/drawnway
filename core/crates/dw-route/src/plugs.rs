//! The kinds of plug of a charging station, and whether a car can use one.

use serde_json::{Map, Value};

use crate::electric::{Charger, power};
use crate::nearby::NearbyPlace;

/// A kind of plug.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Plug {
    Type1,
    Type2,
    Ccs1,
    Ccs2,
    Chademo,
    Nacs,
    GbAc,
    GbDc,
}

/// A plug a station has, and the most power it gives where the map says.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PlugPower {
    pub plug: Plug,
    pub kw: Option<f64>,
}

/// What a car needs of a charger. Nothing chosen means anything does.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct ChargerNeeds {
    pub plugs: Vec<Plug>,
    pub least_kw: Option<f64>,
}

/// The names the map gives each plug after `socket:`.
const KEYS: [(&str, Plug); 13] = [
    ("type1", Plug::Type1),
    ("type1_combo", Plug::Ccs1),
    ("type2", Plug::Type2),
    ("type2_cable", Plug::Type2),
    ("type2_combo", Plug::Ccs2),
    ("tesla_supercharger_ccs", Plug::Ccs2),
    ("chademo", Plug::Chademo),
    ("nacs", Plug::Nacs),
    ("tesla_supercharger", Plug::Nacs),
    ("tesla_destination", Plug::Nacs),
    ("gb_ac", Plug::GbAc),
    ("gb_dc", Plug::GbDc),
    ("gbt_dc", Plug::GbDc),
];

/// The plugs of the tags of a station, and whether the map says anything of its sockets.
pub(crate) fn plugs_of(tags: &Map<String, Value>) -> (Vec<PlugPower>, bool) {
    let present = |value: &Value| !matches!(value.as_str(), Some("no" | "0") | None);
    let mapped = tags.iter().any(|(key, value)| {
        key.strip_prefix("socket:")
            .is_some_and(|name| !name.contains(':') && present(value))
    });
    let mut plugs: Vec<PlugPower> = Vec::new();
    for (name, plug) in KEYS {
        if !tags.get(&format!("socket:{name}")).is_some_and(present) {
            continue;
        }
        let kw = tags
            .get(&format!("socket:{name}:output"))
            .and_then(Value::as_str)
            .and_then(power);
        match plugs.iter_mut().find(|known| known.plug == plug) {
            Some(known) => known.kw = [known.kw, kw].into_iter().flatten().reduce(f64::max),
            None => plugs.push(PlugPower { plug, kw }),
        }
    }
    (plugs, mapped)
}

/// The charger as this car would use it, with the power of the plug it would take. None when it
/// cannot use it. What the map does not say is not held against it.
#[must_use]
pub fn fitting(charger: &Charger, needs: &ChargerNeeds) -> Option<Charger> {
    let kw = if needs.plugs.is_empty() || !charger.mapped {
        charger.kw
    } else {
        let mut matching = charger
            .plugs
            .iter()
            .filter(|plug| needs.plugs.contains(&plug.plug))
            .peekable();
        matching.peek()?;
        matching.filter_map(|plug| plug.kw).reduce(f64::max)
    };
    let weak = kw.zip(needs.least_kw).is_some_and(|(kw, least)| kw < least);
    (!weak).then(|| Charger {
        kw,
        ..charger.clone()
    })
}

/// The chargers of `places` this car can use.
#[must_use]
pub fn usable(places: &[NearbyPlace], needs: &ChargerNeeds) -> Vec<NearbyPlace> {
    places
        .iter()
        .filter_map(|place| {
            let charger = match &place.charger {
                Some(charger) => Some(fitting(charger, needs)?),
                None => None,
            };
            Some(NearbyPlace {
                charger,
                ..place.clone()
            })
        })
        .collect()
}

/// Whether the map says which plugs a station has.
pub(crate) fn plug_known(place: &NearbyPlace) -> bool {
    place.charger.as_ref().is_some_and(|charger| charger.mapped)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn charger(tags: &str) -> Charger {
        let tags: Map<String, Value> = serde_json::from_str(tags).unwrap();
        let (plugs, mapped) = plugs_of(&tags);
        Charger {
            kw: None,
            operator: None,
            plugs,
            mapped,
        }
    }

    #[test]
    fn a_charger_with_another_plug_is_not_offered_and_an_unmapped_one_is() {
        let needs = ChargerNeeds {
            plugs: vec![Plug::Ccs2],
            least_kw: None,
        };
        let other = charger(r#"{"socket:chademo":"1"}"#);
        assert_eq!(fitting(&other, &needs), None);
        let household = charger(r#"{"socket:schuko":"2"}"#);
        assert_eq!(fitting(&household, &needs), None);
        let unknown = charger("{}");
        assert!(!fitting(&unknown, &needs).unwrap().mapped);
        let right = charger(
            r#"{"socket:type2_combo":"2","socket:type2_combo:output":"150 kW","socket:chademo":"no"}"#,
        );
        assert_eq!(fitting(&right, &needs).unwrap().kw, Some(150.0));
    }

    #[test]
    fn a_weak_plug_is_not_offered_when_more_is_asked_for() {
        let needs = ChargerNeeds {
            plugs: vec![Plug::Type2],
            least_kw: Some(20.0),
        };
        let slow = charger(r#"{"socket:type2":"1","socket:type2:output":"7 kW"}"#);
        assert_eq!(fitting(&slow, &needs), None);
        let unsaid = charger(r#"{"socket:type2":"1"}"#);
        assert!(fitting(&unsaid, &needs).is_some());
    }
}
