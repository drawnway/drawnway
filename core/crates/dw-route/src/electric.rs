//! How far an electric vehicle gets on a route, and where to charge on the way.

use std::fmt::Write as _;

use dw_geo::{LatLng, Meters, Polyline, SegmentIndex};
use serde_json::Value;

use crate::energy::{Ahead, Ground, Profile, Use, meters};
use crate::nearby::{NearbyKind, NearbyPlace, SAME_PASS_M, read_elements};
use crate::plugs::{PlugPower, plug_known, plugs_of};
use crate::provider::query_points;
use crate::{RouteError, xml::clean_name};

/// How far from the route a charger may be.
const BESIDE_M: f64 = 1_000.0;
/// The charge to arrive with, in percent, when the driver chose none.
pub const RESERVE: f64 = 10.0;
/// What is charged over the need, for wind, traffic and what the estimate misses.
const MARGIN: f64 = 5.0;
/// Above this a battery charges slowly, so one leaves here when another charger is within reach.
const QUICK_UP_TO: f64 = 80.0;
/// A charger nearer than this to the one before is no progress.
const LEAST_HOP_M: f64 = 1_000.0;
/// The power taken for a charger the map gives none for.
const UNKNOWN_KW: f64 = 11.0;
/// What of the power reaches the battery over a whole charge.
const EFFICIENCY: f64 = 0.9;
/// More than this is a mistake in the map.
const MAX_KW: f64 = 1_000.0;
/// The most chargers asked for. An answer this full may lack some, and a plan made without them
/// would be wrong.
const MAX_CHARGERS: usize = 5_000;
/// The most stops one plan has.
const MAX_CHARGES: usize = 30;

/// What is known of a charging station beside its place.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct Charger {
    /// The most power of its sockets, in kilowatts.
    pub kw: Option<f64>,
    pub operator: Option<String>,
    /// The plugs the map names, of the kinds known here.
    pub plugs: Vec<PlugPower>,
    /// Whether the map says anything of its sockets.
    pub mapped: bool,
}

/// The battery of the vehicle and what it has in it.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Battery {
    pub kwh: f64,
    pub kwh_per_100_km: f64,
    /// The most power it takes.
    pub max_kw: f64,
    pub now_percent: f64,
    /// The charge never to go below, in percent.
    pub reserve_percent: f64,
    /// How cold or hot it is outside.
    pub temperature_c: f64,
    /// Real use over estimated use, as learned from this car.
    pub factor: f64,
}

impl Battery {
    pub(crate) fn consumption(&self) -> Use {
        Use {
            kwh: self.kwh,
            kwh_per_100_km: self.kwh_per_100_km,
            temperature_c: self.temperature_c,
            factor: self.factor,
        }
    }

    pub(crate) fn profile(&self, line: &Polyline, ground: &Ground<'_>) -> Profile {
        Profile::new(meters(line.length()), self.consumption(), ground)
    }
}

/// A halt to charge at.
#[derive(Debug, Clone, PartialEq)]
pub struct ChargeStop {
    pub place: NearbyPlace,
    /// Where the driver leaves the route for it.
    pub on_route: LatLng,
    pub arrive_percent: f64,
    pub leave_percent: f64,
    pub minutes: f64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ChargePlan {
    pub stops: Vec<ChargeStop>,
    /// What is left at the destination. `None` when it is not reached with the chargers known.
    pub arrive_percent: Option<f64>,
    /// How far along the route the vehicle gets, down to the reserve.
    pub reach: Meters,
}

/// Reads the tags of a charging station.
pub(crate) fn charger_of(tags: &Value) -> Charger {
    let powers = tags
        .as_object()
        .into_iter()
        .flatten()
        .filter_map(|(key, value)| {
            let output = key == "charging_station:output"
                || (key.starts_with("socket:") && key.ends_with(":output"));
            output.then(|| power(value.as_str()?)).flatten()
        });
    let (plugs, mapped) = tags.as_object().map(plugs_of).unwrap_or_default();
    Charger {
        plugs,
        mapped,
        kw: powers.max_by(f64::total_cmp),
        operator: tags
            .get("operator")
            .and_then(Value::as_str)
            .and_then(clean_name),
    }
}

/// The largest power of a text such as `22 kW`, `11;22 kW` or `50000 W`, in kilowatts.
pub(crate) fn power(text: &str) -> Option<f64> {
    let watts = !text.to_ascii_lowercase().contains('k');
    text.split(|c: char| !c.is_ascii_digit() && c != '.')
        .filter_map(|number| number.parse::<f64>().ok())
        // A bare small number is meant in kilowatts.
        .map(|number| {
            if watts && number > MAX_KW {
                number / 1_000.0
            } else {
                number
            }
        })
        .filter(|kw| *kw > 0.0 && *kw <= MAX_KW)
        .max_by(f64::total_cmp)
}

/// The query for the chargers beside the whole of `line`.
#[must_use]
pub fn chargers_query(line: &Polyline) -> String {
    let (points, tolerance) = query_points(line);
    let mut around = String::new();
    for point in points {
        // Writing to a String cannot fail.
        let _ = write!(around, ",{:.5},{:.5}", point.lat(), point.lng());
    }
    format!(
        "[out:json][timeout:25];nwr(around:{:.0}{around})[amenity=charging_station]\
         [access!~\"^(private|no)$\"];out center {MAX_CHARGERS};",
        BESIDE_M + tolerance
    )
}

/// Reads the answer to [`chargers_query`], in the order the route comes by them. One that the
/// route comes by again, as on the way back, is there each time.
///
/// # Errors
/// As [`places_along`](crate::places_along), and [`RouteError::UnknownFormat`] for an answer cut short.
pub fn chargers_along(answer: &[u8], line: &Polyline) -> Result<Vec<NearbyPlace>, RouteError> {
    let index = SegmentIndex::build(line);
    let (known, sent) = read_elements(answer, NearbyKind::Charging, MAX_CHARGERS)?;
    if sent >= MAX_CHARGERS {
        return Err(RouteError::UnknownFormat);
    }
    let mut found: Vec<NearbyPlace> = Vec::new();
    for place in known {
        let hits = index.within(line, place.position, Meters::new(BESIDE_M));
        let passes = hits.chunk_by(|a, b| b.along.get() - a.along.get() <= SAME_PASS_M);
        found.extend(passes.filter_map(|pass| {
            let hit = pass
                .iter()
                .min_by(|a, b| a.lateral.get().total_cmp(&b.lateral.get()))?;
            Some(NearbyPlace {
                distance: hit.along,
                off: hit.lateral,
                ..place.clone()
            })
        }));
    }
    found.sort_by(|a, b| a.distance.get().total_cmp(&b.distance.get()));
    Ok(found)
}

/// Where to charge to get to the end of `line`. The `chargers` are those of [`chargers_along`]
/// that the car can use. With none the plan tells how far the charge there is goes. The climbs,
/// descents and speeds of `ground` count.
#[must_use]
pub fn charge_plan(
    line: &Polyline,
    battery: Battery,
    chargers: &[NearbyPlace],
    ground: &Ground<'_>,
) -> ChargePlan {
    let length = meters(line.length());
    let profile = battery.profile(line, ground);
    let reserve = battery.reserve_percent;
    let off_per_m = profile.flat_per_m;
    let (mut at, mut charge) = (0.0, battery.now_percent);
    let mut stops: Vec<ChargeStop> = Vec::new();
    loop {
        let budget = charge - reserve;
        let ahead = profile.ahead(at, 100.0 - charge);
        let reach = ahead.reach(budget);
        if reach >= length {
            return ChargePlan {
                stops,
                arrive_percent: Some((charge - ahead.used()).min(100.0)),
                reach: line.length(),
            };
        }
        // The first may be right at the start.
        let from = if stops.is_empty() {
            0.0
        } else {
            at + LEAST_HOP_M
        };
        let next = best_charger(
            chargers.iter(),
            from,
            at.midpoint(reach),
            budget,
            &ahead,
            off_per_m,
        )
        .filter(|_| stops.len() < MAX_CHARGES);
        let Some(place) = next else {
            // Nothing within reach: the last battery is filled up, slow as that is.
            match stops.last_mut().filter(|stop| stop.leave_percent < 100.0) {
                Some(stop) => {
                    stop.leave_percent = 100.0;
                    stop.minutes = minutes(battery, stop);
                    charge = 100.0 - stop.place.off.get() * profile.flat_per_m;
                    continue;
                }
                None => {
                    return ChargePlan {
                        stops,
                        arrive_percent: None,
                        reach: Meters::new(reach),
                    };
                }
            }
        };
        let (along, off) = (place.distance.get(), place.off.get());
        let off_cost = off * profile.flat_per_m;
        let arrive = charge - ahead.used_to(along) - off_cost;
        // How full it leaves is not known yet, so here it takes all a way down gives.
        let need = profile.ahead(along, 100.0).need() + off_cost + reserve + MARGIN;
        let mut stop = ChargeStop {
            on_route: line.point_at(place.distance),
            place: place.clone(),
            arrive_percent: arrive.min(100.0),
            leave_percent: need.min(QUICK_UP_TO).max(arrive).min(100.0),
            minutes: 0.0,
        };
        stop.minutes = minutes(battery, &stop);
        at = along;
        charge = stop.leave_percent - off_cost;
        stops.push(stop);
    }
}

/// The charger to halt at past `from` that `budget` percent get to: one that is past `late` if
/// there is, one whose plugs are known first, then the quickest kind, and of these the farthest
/// on. The way off the line to it takes `off_per_m` and must be within the budget too.
pub(crate) fn best_charger<'a>(
    chargers: impl Iterator<Item = &'a NearbyPlace>,
    from: f64,
    late: f64,
    budget: f64,
    ahead: &Ahead,
    off_per_m: f64,
) -> Option<&'a NearbyPlace> {
    chargers
        .filter(|place| within(place, from, budget, ahead, off_per_m))
        .max_by(|a, b| {
            let rank = |place: &NearbyPlace| {
                (
                    place.distance.get() >= late,
                    plug_known(place),
                    speed(place),
                )
            };
            rank(a)
                .cmp(&rank(b))
                .then(a.distance.get().total_cmp(&b.distance.get()))
        })
}

/// Whether a charger is past `from` and `budget` percent get to it, off the line too.
pub(crate) fn within(
    place: &NearbyPlace,
    from: f64,
    budget: f64,
    ahead: &Ahead,
    off_per_m: f64,
) -> bool {
    let along = place.distance.get();
    // A hill on the way is behind by the time the line is left.
    along >= from
        && ahead.need_to(along) <= budget
        && ahead.used_to(along) + place.off.get() * off_per_m <= budget
}

fn kw_of(place: &NearbyPlace) -> f64 {
    place
        .charger
        .as_ref()
        .and_then(|charger| charger.kw)
        .unwrap_or(UNKNOWN_KW)
}

/// Slow, middling or fast.
fn speed(place: &NearbyPlace) -> u8 {
    match kw_of(place) {
        kw if kw >= 50.0 => 2,
        kw if kw >= 20.0 => 1,
        _ => 0,
    }
}

fn minutes(battery: Battery, stop: &ChargeStop) -> f64 {
    let kwh = (stop.leave_percent - stop.arrive_percent) / 100.0 * battery.kwh;
    kwh / (kw_of(&stop.place).min(battery.max_kw) * EFFICIENCY) * 60.0
}

#[cfg(test)]
mod tests {
    use super::*;

    const DEGREE: f64 = 111_195.0;

    /// 400 km east along the equator.
    fn road() -> Polyline {
        let end = LatLng::new(0.0, 400_000.0 / DEGREE).unwrap();
        Polyline::new(vec![LatLng::new(0.0, 0.0).unwrap(), end]).unwrap()
    }

    /// 200 km on a full battery.
    fn battery(now_percent: f64) -> Battery {
        Battery {
            kwh: 40.0,
            kwh_per_100_km: 20.0,
            max_kw: 100.0,
            now_percent,
            reserve_percent: RESERVE,
            temperature_c: 20.0,
            factor: 1.0,
        }
    }

    fn station(km: f64, tags: &str) -> String {
        let lng = km * 1_000.0 / DEGREE;
        format!(
            r#"{{"type":"node","lat":0.001,"lon":{lng},"tags":{{"amenity":"charging_station"{tags}}}}}"#
        )
    }

    fn chargers(stations: &[String]) -> Vec<NearbyPlace> {
        let answer = format!(r#"{{"elements":[{}]}}"#, stations.join(","));
        chargers_along(answer.as_bytes(), &road()).unwrap()
    }

    const FAST: &str = r#","socket:type2_combo:output":"50 kW""#;

    #[test]
    fn a_route_within_reach_needs_no_stop_and_tells_what_is_left() {
        let near = road().slice(Meters::ZERO, Meters::new(100_000.0)).unwrap();
        let plan = charge_plan(&near, battery(90.0), &[], &Ground::default());
        assert_eq!(plan.stops, []);
        assert!((plan.arrive_percent.unwrap() - 40.0).abs() < 0.1);
    }

    #[test]
    fn a_trip_longer_than_the_range_gets_stops_with_the_time_to_charge() {
        let known = chargers(&[
            station(60.0, FAST),
            station(130.0, FAST),
            station(150.0, ""),
            station(250.0, FAST),
            station(360.0, FAST),
        ]);
        let plan = charge_plan(&road(), battery(90.0), &known, &Ground::default());
        let km: Vec<f64> = plan
            .stops
            .iter()
            .map(|stop| (stop.place.distance.get() / 1_000.0).round())
            .collect();
        // The fast one before the slow one farther on.
        assert_eq!(km, [130.0, 250.0, 360.0]);
        for stop in &plan.stops {
            assert!(stop.arrive_percent >= RESERVE - 0.1);
            assert!(stop.leave_percent <= QUICK_UP_TO);
            assert!(stop.minutes > 0.0);
        }
        // From 25 to 80 percent of 40 kWh at 45 kW.
        assert!((plan.stops[0].minutes - 29.4).abs() < 0.5);
        assert!(plan.arrive_percent.unwrap() >= RESERVE);
    }

    #[test]
    fn the_battery_is_filled_up_only_where_the_next_charger_is_far() {
        let known = chargers(&[station(120.0, FAST), station(290.0, FAST)]);
        let plan = charge_plan(&road(), battery(90.0), &known, &Ground::default());
        assert!((plan.stops[0].leave_percent - 100.0).abs() < 1e-9);
        assert_eq!(plan.stops.len(), 2);
        assert!(plan.arrive_percent.is_some());
    }

    #[test]
    fn a_stretch_with_no_charger_is_told_with_how_far_one_gets() {
        let plan = charge_plan(&road(), battery(60.0), &[], &Ground::default());
        assert_eq!((plan.stops.len(), plan.arrive_percent), (0, None));
        assert!((plan.reach.get() - 100_000.0).abs() < 1.0);
        let empty = charge_plan(
            &road(),
            battery(5.0),
            &chargers(&[station(5.0, FAST)]),
            &Ground::default(),
        );
        assert_eq!((empty.stops.len(), empty.arrive_percent), (0, None));
        // Many chargers at one place do not make a plan without end.
        let crowd: Vec<String> = (0..50).map(|_| station(50.0, FAST)).collect();
        let stuck = charge_plan(
            &road(),
            battery(60.0),
            &chargers(&crowd),
            &Ground::default(),
        );
        assert_eq!((stuck.stops.len(), stuck.arrive_percent), (1, None));
    }

    #[test]
    fn a_charger_right_after_the_start_helps_a_low_battery() {
        let plan = charge_plan(
            &road(),
            battery(13.0),
            &chargers(&[station(0.5, FAST)]),
            &Ground::default(),
        );
        assert_eq!(plan.stops.len(), 1);
        assert!(plan.reach.get() > 170_000.0);
    }

    #[test]
    fn a_charger_passed_again_on_the_way_back_is_used_there() {
        let at = |km: f64| LatLng::new(0.0, km * 1_000.0 / DEGREE).unwrap();
        let there_and_back = Polyline::new(vec![at(0.0), at(150.0), at(0.0)]).unwrap();
        let answer = format!(r#"{{"elements":[{}]}}"#, station(130.0, FAST));
        let known = chargers_along(answer.as_bytes(), &there_and_back).unwrap();
        let km: Vec<f64> = known
            .iter()
            .map(|place| (place.distance.get() / 1_000.0).round())
            .collect();
        assert_eq!(km, [130.0, 170.0]);
        // 200 km would end 100 km short: the second pass is within reach and nearer the end.
        let plan = charge_plan(&there_and_back, battery(100.0), &known, &Ground::default());
        assert!((plan.stops[0].place.distance.get() - 170_000.0).abs() < 100.0);
        assert!(plan.arrive_percent.is_some());
    }

    #[test]
    fn an_answer_with_as_many_chargers_as_were_asked_for_is_not_trusted() {
        let mut many: Vec<String> = (1..MAX_CHARGERS).map(|_| station(50.0, "")).collect();
        // One that cannot be read was still one of those sent.
        many.push(r#"{"type":"node","id":1}"#.to_owned());
        let answer = format!(r#"{{"elements":[{}]}}"#, many.join(","));
        assert!(chargers_along(answer.as_bytes(), &road()).is_err());
    }

    #[test]
    fn the_power_and_the_operator_are_read_from_the_map() {
        let kw = |text| power(text);
        assert_eq!(kw("22 kW"), Some(22.0));
        assert_eq!(kw("11;22 kW"), Some(22.0));
        assert_eq!(kw("50000 W"), Some(50.0));
        assert_eq!(kw("7.4"), Some(7.4));
        assert_eq!(kw("yes"), None);
        let place = &chargers(&[station(
            10.0,
            r#","operator":"Grid","socket:type2:output":"22 kW","socket:chademo:output":"50 kW""#,
        )])[0];
        let charger = place.charger.clone().unwrap();
        assert_eq!(charger.kw, Some(50.0));
        assert_eq!(charger.operator.as_deref(), Some("Grid"));
    }

    #[test]
    fn chargers_are_asked_for_along_the_whole_route() {
        let query = chargers_query(&road());
        assert!(query.contains("[amenity=charging_station][access!~\"^(private|no)$\"]"));
        assert!(query.contains("3.59728"), "{query}");
    }
}
