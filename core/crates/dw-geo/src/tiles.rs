//! Map tile arithmetic: how many tiles an area needs, and how to cut the surroundings of a line
//! into areas that each stay under a tile budget.
//!
//! Tiles follow the usual web scheme: at zoom `z` the world is `2^z` tiles wide and high, on a
//! Mercator projection that ends near 85 degrees of latitude.

use crate::{LatLng, Meters};

/// The projection has no tiles beyond this latitude.
const MAX_LATITUDE: f64 = 85.051_128_779_806_59;

/// Zooms above this are not counted: `2^z` tiles per side must fit the arithmetic used here.
const MAX_ZOOM: u8 = 22;

/// A line is walked in steps no longer than this, so one long stretch between two points is
/// still cut where the budget ends.
const STEP_M: f64 = 1_000.0;

/// A line is cut into at most this many areas. A longer one is covered up to there.
const MAX_AREAS: usize = 200;

const METERS_PER_DEGREE: f64 = 111_320.0;

/// A box on the map. It may cross the 180th meridian, where `west` is greater than `east`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Area {
    pub south: f64,
    pub west: f64,
    pub north: f64,
    pub east: f64,
}

impl Area {
    /// The box around one point, `margin` away on every side.
    #[must_use]
    pub fn around(point: LatLng, margin: Meters) -> Self {
        let lat = margin.get().max(0.0) / METERS_PER_DEGREE;
        // A degree of longitude shrinks toward the poles. Near them the margin is the whole way round.
        let shrink = point.lat().to_radians().cos().max(0.01);
        let lng = (lat / shrink).min(180.0);
        Self {
            south: (point.lat() - lat).max(-90.0),
            north: (point.lat() + lat).min(90.0),
            west: wrap(point.lng() - lng),
            east: wrap(point.lng() + lng),
        }
    }

    /// This box grown to hold `other` too. Both are taken as close to each other, as two
    /// places on the same line are: the box grows the short way round.
    #[must_use]
    pub fn joined(self, other: Self) -> Self {
        // Measured from this box's west edge, so the 180th meridian needs no special case.
        let width = turn_east(self.west, self.east);
        let other_west = turn_east(self.west, other.west);
        let other_east = turn_east(self.west, other.east);
        // An edge more than half a turn east of the west edge is really to the west of it.
        let signed = |east: f64| if east > 180.0 { east - 360.0 } else { east };
        let low = signed(other_west).min(signed(other_east)).min(0.0);
        let high = signed(other_west).max(signed(other_east)).max(width);
        Self {
            south: self.south.min(other.south),
            north: self.north.max(other.north),
            west: wrap(self.west + low),
            east: wrap(self.west + high),
        }
    }

    /// How many tiles cover this box at the zooms from `min_zoom` to `max_zoom`.
    #[must_use]
    pub fn tile_count(&self, min_zoom: u8, max_zoom: u8) -> u64 {
        (min_zoom..=max_zoom.min(MAX_ZOOM))
            .map(|zoom| self.tiles_at(zoom))
            .fold(0, u64::saturating_add)
    }

    fn tiles_at(&self, zoom: u8) -> u64 {
        let side = 1_u64 << zoom;
        let (west, east) = (column(self.west, side), column(self.east, side));
        let columns = if self.west <= self.east {
            east.saturating_sub(west) + 1
        } else {
            // Across the 180th meridian: to the east edge of the world, then on from its west edge.
            side.saturating_sub(west) + east + 1
        };
        let (top, bottom) = (row(self.north, side), row(self.south, side));
        columns.saturating_mul(bottom.saturating_sub(top) + 1)
    }
}

/// The surroundings of a line, `margin` to each side, cut into boxes in the order the line is
/// driven. Each box needs at most `max_tiles` tiles at the zooms from `min_zoom` to `max_zoom`,
/// unless the margin alone already needs more, which leaves that box over the budget.
///
/// The work and the answer are bounded: a line too long for [`MAX_AREAS`] boxes is covered from
/// its start as far as they reach.
#[must_use]
pub fn corridor_areas(
    line: &[LatLng],
    margin: Meters,
    min_zoom: u8,
    max_zoom: u8,
    max_tiles: u64,
) -> Vec<Area> {
    let mut areas = Vec::new();
    let mut current: Option<Area> = None;
    for point in steps(line) {
        let here = Area::around(point, margin);
        let grown = current.map_or(here, |area| area.joined(here));
        match current {
            Some(area) if grown.tile_count(min_zoom, max_zoom) > max_tiles => {
                areas.push(area);
                if areas.len() >= MAX_AREAS {
                    return areas;
                }
                current = Some(here);
            }
            _ => current = Some(grown),
        }
    }
    areas.extend(current);
    areas
}

/// The points of a line with points added between them, so no two are far apart.
fn steps(line: &[LatLng]) -> impl Iterator<Item = LatLng> + '_ {
    let first = line.first().copied();
    let between = line.iter().zip(line.iter().skip(1)).flat_map(|(&a, &b)| {
        let parts = (a.distance_to(b).get() / STEP_M)
            .ceil()
            .clamp(1.0, 100_000.0);
        // The count is small and whole by the clamp above.
        #[expect(
            clippy::cast_possible_truncation,
            clippy::cast_sign_loss,
            reason = "clamped to 1..=100000 just above"
        )]
        let count = parts as u32;
        (1..=count).map(move |part| a.lerp(b, f64::from(part) / parts))
    });
    first.into_iter().chain(between)
}

/// A longitude brought into -180 to 180.
fn wrap(lng: f64) -> f64 {
    (lng + 180.0).rem_euclid(360.0) - 180.0
}

/// How far east of `from` the longitude `to` is, from 0 up to a full turn.
fn turn_east(from: f64, to: f64) -> f64 {
    (to - from).rem_euclid(360.0)
}

fn column(lng: f64, side: u64) -> u64 {
    index((wrap(lng) + 180.0) / 360.0, side)
}

fn row(lat: f64, side: u64) -> u64 {
    let lat = lat.clamp(-MAX_LATITUDE, MAX_LATITUDE).to_radians();
    index(
        (1.0 - (lat.tan() + 1.0 / lat.cos()).ln() / std::f64::consts::PI) / 2.0,
        side,
    )
}

/// The tile a share of the world's width or height falls in.
fn index(share: f64, side: u64) -> u64 {
    // At most 2^22 tiles per side, which a float holds exactly.
    #[expect(
        clippy::cast_precision_loss,
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "the side is at most 2^22 and the share is clamped to 0..1"
    )]
    let tile = (share.clamp(0.0, 1.0) * side as f64).floor() as u64;
    tile.min(side.saturating_sub(1))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn the_whole_world_is_one_tile_then_four_then_sixteen() {
        // The east edge at 180 would wrap onto the west one, so the box stops just short of it.
        let world = Area {
            south: -90.0,
            west: -180.0,
            north: 90.0,
            east: 179.999,
        };
        assert_eq!(world.tile_count(0, 0), 1);
        assert_eq!(world.tile_count(1, 1), 4);
        assert_eq!(world.tile_count(0, 2), 1 + 4 + 16);
    }

    #[test]
    fn a_small_box_needs_one_tile_per_zoom_until_it_spans_two() {
        // A few hundred meters in the middle of a tile at zoom 10.
        let block = Area {
            south: 10.001,
            west: 10.001,
            north: 10.003,
            east: 10.003,
        };
        assert_eq!(block.tile_count(0, 10), 11);
        // On the equator and the prime meridian, four tiles meet at every zoom above zero.
        let corner = Area {
            south: -0.001,
            west: -0.001,
            north: 0.001,
            east: 0.001,
        };
        assert_eq!(corner.tile_count(0, 3), 1 + 4 + 4 + 4);
    }

    #[test]
    fn a_box_across_the_180th_meridian_counts_both_sides() {
        let across = Area {
            south: -1.0,
            west: 179.0,
            north: 1.0,
            east: -179.0,
        };
        // Two columns at the edges of the world and two rows around the equator.
        assert_eq!(across.tile_count(3, 3), 4);
        let joined = Area::around(at(0.0, 179.9), Meters::new(1_000.0))
            .joined(Area::around(at(0.0, -179.9), Meters::new(1_000.0)));
        assert!(joined.west > 179.0 && joined.east < -179.0, "{joined:?}");
    }

    #[test]
    fn a_long_line_is_cut_into_boxes_that_each_fit_the_budget() {
        // 700 km north-east from the equator, with a 2 km margin: the box around a slanted line
        // is mostly land beside it, so it fills the budget long before a level one would.
        let line = [at(0.0, 0.0), at(4.5, 4.5)];
        let areas = corridor_areas(&line, Meters::new(2_000.0), 0, 14, 3_000);
        assert!(areas.len() > 1, "{}", areas.len());
        for area in &areas {
            assert!(area.tile_count(0, 14) <= 3_000, "{area:?}");
        }
        // The boxes follow the line in order and leave no gap between them.
        assert!(areas.first().unwrap().west < 0.0);
        assert!(areas.last().unwrap().east > 4.5);
        for pair in areas.windows(2) {
            assert!(pair[1].west <= pair[0].east, "{pair:?}");
        }
    }

    #[test]
    fn a_short_line_is_one_box_and_no_line_is_none() {
        let line = [at(48.85, 2.35), at(48.86, 2.36)];
        let areas = corridor_areas(&line, Meters::new(2_000.0), 0, 14, 3_000);
        assert_eq!(areas.len(), 1);
        assert!(areas[0].south < 48.85 && areas[0].north > 48.86);
        assert_eq!(
            corridor_areas(&[], Meters::new(2_000.0), 0, 14, 3_000),
            Vec::new()
        );
    }

    #[test]
    fn a_line_too_long_for_the_boxes_allowed_stops_there() {
        // A budget of one tile at zoom 14 makes every step its own box.
        let line = [at(0.0, 0.0), at(0.0, 20.0)];
        let areas = corridor_areas(&line, Meters::new(10.0), 14, 14, 1);
        assert_eq!(areas.len(), MAX_AREAS);
    }
}
