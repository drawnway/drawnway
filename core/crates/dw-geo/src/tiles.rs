//! Map tile arithmetic: how many tiles an area needs, and how to cut the surroundings of a line
//! into areas that each stay under a tile budget.
//!
//! Tiles follow the usual web scheme: at zoom `z` the world is `2^z` tiles wide and high, on a
//! Mercator projection that ends near 85 degrees of latitude.

use std::f64::consts::PI;

use crate::{LatLng, Meters};

/// The Web Mercator projection ends at this latitude.
pub(crate) const MAX_LATITUDE: f64 = 85.051_128_779_806_59;

/// Zooms above this are refused: `2^z` tiles per side must fit the arithmetic used here.
const MAX_ZOOM: u8 = 22;

/// A line is walked in steps no longer than this, so one long stretch between two points is
/// still cut where the budget ends.
const STEP_M: f64 = 1_000.0;

/// A line is walked for at most this many steps, which bounds the work on any input.
const MAX_STEPS: usize = 200_000;

/// A line is cut into at most this many areas.
const MAX_AREAS: usize = 200;

const METERS_PER_DEGREE: f64 = 111_320.0;
const FULL_TURN: f64 = 360.0;
const HALF_TURN: f64 = 180.0;

/// A box on the map. `west` greater than `east` means it crosses the 180th meridian. From
/// -180 to 180 it goes the whole way round.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Area {
    pub south: f64,
    pub west: f64,
    pub north: f64,
    pub east: f64,
}

impl Area {
    /// A box from its edges, or `None` when they are not places on Earth or the south edge is
    /// north of the north one.
    #[must_use]
    pub fn new(south: f64, west: f64, north: f64, east: f64) -> Option<Self> {
        let on_earth = (-90.0..=90.0).contains(&south)
            && (-90.0..=90.0).contains(&north)
            && (-HALF_TURN..=HALF_TURN).contains(&west)
            && (-HALF_TURN..=HALF_TURN).contains(&east);
        (on_earth && south <= north).then_some(Self {
            south,
            west,
            north,
            east,
        })
    }

    /// The box around one point, `margin` away on every side.
    #[must_use]
    pub fn around(point: LatLng, margin: Meters) -> Self {
        let lat = margin.get().max(0.0) / METERS_PER_DEGREE;
        // A degree of longitude shrinks toward the poles.
        let shrink = point.lat().to_radians().cos().max(0.01);
        Self::spanning(
            (point.lat() - lat).max(-90.0),
            (point.lat() + lat).min(90.0),
            point.lng() - lat / shrink,
            2.0 * lat / shrink,
        )
    }

    /// A box from its west edge and its width in degrees, which may be anywhere on the number
    /// line. A width of a full turn or more is the whole way round.
    fn spanning(south: f64, north: f64, west: f64, width: f64) -> Self {
        let (west, east) = if width >= FULL_TURN {
            (-HALF_TURN, HALF_TURN)
        } else {
            let east = wrap(west + width);
            // An east edge on the 180th meridian is written as 180, so it is not read as a
            // west edge there.
            let east = if east <= -HALF_TURN && width > 0.0 {
                HALF_TURN
            } else {
                east
            };
            (wrap(west), east)
        };
        Self {
            south,
            west,
            north,
            east,
        }
    }

    /// Whether a point lies in the box, its edges included.
    #[must_use]
    pub fn contains(&self, point: LatLng) -> bool {
        let across = if self.west <= self.east {
            (self.west..=self.east).contains(&point.lng())
        } else {
            point.lng() >= self.west || point.lng() <= self.east
        };
        across && (self.south..=self.north).contains(&point.lat())
    }

    /// How wide the box is, in degrees of longitude.
    fn width(&self) -> f64 {
        if self.west <= self.east {
            self.east - self.west
        } else {
            self.east - self.west + FULL_TURN
        }
    }

    /// This box grown to hold `other` too. When there are two ways round to reach it, the box
    /// grows the short way, as for two places on the same line.
    #[must_use]
    pub fn joined(self, other: Self) -> Self {
        let (width, other_width) = (self.width(), other.width());
        // Where the other box starts, counted east from this one's west edge. Its middle is
        // taken as within half a turn of this one's middle.
        let between_middles = wrap((other.west + other_width / 2.0) - (self.west + width / 2.0));
        let other_west = width / 2.0 + between_middles - other_width / 2.0;
        let low = other_west.min(0.0);
        let high = (other_west + other_width).max(width);
        Self::spanning(
            self.south.min(other.south),
            self.north.max(other.north),
            self.west + low,
            high - low,
        )
    }

    /// The box as boxes that do not cross the 180th meridian: itself, or its two sides.
    fn uncrossed(self) -> (Self, Option<Self>) {
        if self.west <= self.east {
            return (self, None);
        }
        let before = Self {
            east: HALF_TURN,
            ..self
        };
        let after = Self {
            west: -HALF_TURN,
            ..self
        };
        (before, Some(after))
    }

    /// How many tiles cover this box at the zooms from `min_zoom` to `max_zoom`.
    ///
    /// A range that is empty or goes past the zooms counted here answers `u64::MAX`: the count
    /// guards a download, and a guard that cannot count must not let it through.
    #[must_use]
    pub fn tile_count(&self, min_zoom: u8, max_zoom: u8) -> u64 {
        if min_zoom > max_zoom || max_zoom > MAX_ZOOM {
            return u64::MAX;
        }
        (min_zoom..=max_zoom)
            .map(|zoom| self.tiles_at(zoom))
            .fold(0, u64::saturating_add)
    }

    /// The tiles a screen filled by this box draws, none closer than `max_zoom`. The zoom is the
    /// one at which the box is one or two tiles wide. Empty for a box taller than any screen.
    #[must_use]
    pub fn view_tiles(&self, max_zoom: u8) -> Vec<Tile> {
        let zoom = (0..=max_zoom.min(MAX_ZOOM))
            .take_while(|&zoom| self.width() * 2_f64.powi(i32::from(zoom)) <= FULL_TURN)
            .last()
            .unwrap_or(0);
        if self.tiles_at(zoom) > MAX_VIEW_TILES {
            return Vec::new();
        }
        let side = 1_u64 << zoom;
        let (one, other) = self.uncrossed();
        [Some(one), other]
            .into_iter()
            .flatten()
            .flat_map(|part| {
                let rows = row(part.north, side)..=row(part.south, side);
                let (west, east) = (column(part.west, side), column(part.east, side));
                rows.flat_map(move |row| (west..=east).map(move |column| (column, row)))
            })
            .filter_map(|(column, row)| {
                Some(Tile {
                    zoom,
                    column: u32::try_from(column).ok()?,
                    row: u32::try_from(row).ok()?,
                })
            })
            .collect()
    }

    fn tiles_at(&self, zoom: u8) -> u64 {
        let side = 1_u64 << zoom;
        let (west, east) = (column(self.west, side), column(self.east, side));
        let columns = if self.west <= self.east {
            east.saturating_sub(west) + 1
        } else {
            // Across the 180th meridian: to the east edge of the world, then on from its west
            // edge. Never more than the world has.
            (side.saturating_sub(west) + east + 1).min(side)
        };
        let (top, bottom) = (row(self.north, side), row(self.south, side));
        columns.saturating_mul(bottom.saturating_sub(top) + 1)
    }
}

/// One square of the map.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Tile {
    pub zoom: u8,
    pub column: u32,
    pub row: u32,
}

/// More tiles than any screen shows at once.
const MAX_VIEW_TILES: u64 = 64;

/// The surroundings of a line, cut into boxes.
#[derive(Debug, Clone, PartialEq)]
pub struct Corridor {
    /// The boxes, in the order the line is driven. None crosses the 180th meridian: a box
    /// that would is given as its two sides.
    pub areas: Vec<Area>,
    /// Whether the boxes reach the end of the line. A line too long for the boxes or the steps
    /// allowed is covered from its start as far as they go.
    pub complete: bool,
}

/// The surroundings of a line, `margin` to each side, cut into boxes in the order the line is
/// driven. Each box needs at most `max_tiles` tiles at the zooms from `min_zoom` to `max_zoom`,
/// unless the margin around one point, or around two points a step apart, already needs more.
/// Such a box is left over the budget, so the boxes never leave a stretch of the line out.
///
/// The work and the answer are bounded whatever the line. A zoom range [`Area::tile_count`]
/// cannot count gives no boxes.
#[must_use]
pub fn corridor_areas(
    line: &[LatLng],
    margin: Meters,
    min_zoom: u8,
    max_zoom: u8,
    max_tiles: u64,
) -> Corridor {
    let mut corridor = Corridor {
        areas: Vec::new(),
        complete: false,
    };
    if min_zoom > max_zoom || max_zoom > MAX_ZOOM {
        return corridor;
    }
    let fits = |area: &Area| area.tile_count(min_zoom, max_zoom) <= max_tiles;
    let mut current: Option<Area> = None;
    let mut previous: Option<Area> = None;
    for (step, point) in steps(line).enumerate() {
        if step >= MAX_STEPS {
            corridor.push(current);
            return corridor;
        }
        let here = Area::around(point, margin);
        current = match current {
            None => Some(here),
            Some(area) => {
                let grown = area.joined(here);
                if fits(&grown) {
                    Some(grown)
                } else {
                    corridor.push(Some(area));
                    if corridor.areas.len() >= MAX_AREAS {
                        return corridor;
                    }
                    // The next box starts back at the last point, so the stretch between the
                    // two is covered with any margin. A budget too small for two points a
                    // step apart leaves that box over it: a line with a hole in its map is
                    // worse than a box the caller can see is too large.
                    Some(previous.map_or(here, |last| last.joined(here)))
                }
            }
        };
        previous = Some(here);
    }
    corridor.push(current);
    corridor.complete = true;
    corridor
}

impl Corridor {
    fn push(&mut self, area: Option<Area>) {
        let Some(area) = area else {
            return;
        };
        let (first, second) = area.uncrossed();
        self.areas.push(first);
        self.areas.extend(second);
    }
}

/// How much of a line runs through the areas, wherever along it. A map kept in parts is
/// reported with it, so the driver is told how far it goes and not only that some is missing.
///
/// Counted over the same steps the corridor is cut with: a step counts when both its ends are
/// in an area, so the answer is good to about one step at each edge of what is covered.
#[must_use]
pub fn covered_length(line: &[LatLng], areas: &[Area]) -> Meters {
    let inside = |point: LatLng| areas.iter().any(|area| area.contains(point));
    let mut previous: Option<(LatLng, bool)> = None;
    let mut covered = 0.0;
    for point in steps(line).take(MAX_STEPS) {
        let here = inside(point);
        if let Some((last, was)) = previous
            && was
            && here
        {
            covered += last.distance_to(point).get();
        }
        previous = Some((point, here));
    }
    Meters::new(covered)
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

/// A longitude brought into -180 up to, but not counting, 180.
fn wrap(lng: f64) -> f64 {
    (lng + HALF_TURN).rem_euclid(FULL_TURN) - HALF_TURN
}

/// The column a longitude falls in. The 180th meridian is the east edge of the last one.
fn column(lng: f64, side: u64) -> u64 {
    index(
        (lng.clamp(-HALF_TURN, HALF_TURN) + HALF_TURN) / FULL_TURN,
        side,
    )
}

fn row(lat: f64, side: u64) -> u64 {
    let lat = lat.clamp(-MAX_LATITUDE, MAX_LATITUDE).to_radians();
    index((1.0 - (lat.tan() + 1.0 / lat.cos()).ln() / PI) / 2.0, side)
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

    #[test]
    fn a_view_is_drawn_from_the_tiles_under_it() {
        let shown = Area::new(0.1, 0.1, 0.3, 0.2).unwrap().view_tiles(14);
        assert!((1..=8).contains(&shown.len()), "{shown:?}");
        assert!(shown.iter().all(|tile| tile.zoom == 11));
        let close = Area::new(0.1, 0.1, 0.1001, 0.1001).unwrap().view_tiles(14);
        assert!(close.iter().all(|tile| tile.zoom == 14));
        let across = Area::new(0.1, 179.9, 0.2, -179.9).unwrap().view_tiles(14);
        assert!(across.iter().any(|tile| tile.column == 0));
        assert!(across.iter().any(|tile| tile.column > 0));
        // A strip from pole to pole is no screen.
        let strip = Area::new(-80.0, 0.0, 80.0, 0.01).unwrap();
        assert_eq!(strip.view_tiles(14), []);
    }

    fn at(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn the_whole_world_is_one_tile_then_four_then_sixteen() {
        let world = Area::new(-90.0, -180.0, 90.0, 180.0).unwrap();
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
        let corridor = corridor_areas(&line, Meters::new(2_000.0), 0, 14, 3_000);
        assert!(corridor.complete);
        let areas = corridor.areas;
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
        let areas = corridor_areas(&line, Meters::new(2_000.0), 0, 14, 3_000).areas;
        assert_eq!(areas.len(), 1);
        assert!(areas[0].south < 48.85 && areas[0].north > 48.86);
        assert_eq!(
            corridor_areas(&[], Meters::new(2_000.0), 0, 14, 3_000).areas,
            Vec::new()
        );
    }

    #[test]
    fn a_line_too_long_for_the_boxes_allowed_stops_there() {
        // A budget of one tile at zoom 14 makes every step its own box.
        let line = [at(0.0, 0.0), at(0.0, 20.0)];
        let corridor = corridor_areas(&line, Meters::new(10.0), 14, 14, 1);
        assert_eq!(corridor.areas.len(), MAX_AREAS);
        assert!(!corridor.complete);
    }

    #[test]
    fn half_the_world_and_the_whole_of_it_are_counted_as_wide_as_they_are() {
        let half = Area::new(-1.0, 0.0, 1.0, 180.0).unwrap();
        // Two rows around the equator, and the four eastern columns of eight.
        assert_eq!(half.tile_count(3, 3), 8);
        let band = Area::new(-1.0, -180.0, 1.0, 180.0).unwrap();
        assert_eq!(band.tile_count(3, 3), 16);
        // Across the meridian a box never has more columns than the world.
        let across = Area::new(-1.0, 10.0, 1.0, 5.0).unwrap();
        assert_eq!(across.tile_count(0, 0), 1);
    }

    #[test]
    fn a_margin_wider_than_the_world_is_the_whole_way_round_and_not_a_sliver() {
        let all = Area::around(at(0.0, 30.0), Meters::new(30_000_000.0));
        assert_eq!((all.west, all.east), (-180.0, 180.0));
        assert_eq!(all.tile_count(2, 2), 16);
        // Near a pole a modest margin already goes all the way round.
        let polar = Area::around(at(89.9, 30.0), Meters::new(300_000.0));
        assert_eq!((polar.west, polar.east), (-180.0, 180.0));
    }

    #[test]
    fn joining_a_wide_box_with_itself_or_with_what_it_holds_changes_nothing() {
        let wide = Area::new(-10.0, -100.0, 10.0, 100.0).unwrap();
        assert_eq!(wide.joined(wide), wide);
        let inside = Area::new(-1.0, -5.0, 1.0, 5.0).unwrap();
        assert_eq!(wide.joined(inside), wide);
        // Two wide boxes that together go round the world are all of it.
        let other = Area::new(-10.0, 90.0, 10.0, -90.0).unwrap();
        let both = wide.joined(other);
        assert_eq!((both.west, both.east), (-180.0, 180.0));
    }

    #[test]
    fn a_zoom_range_that_cannot_be_counted_lets_nothing_through() {
        let block = Area::new(10.0, 10.0, 10.1, 10.1).unwrap();
        assert_eq!(block.tile_count(5, 4), u64::MAX);
        assert_eq!(block.tile_count(0, 23), u64::MAX);
        let line = [at(0.0, 0.0), at(0.0, 1.0)];
        let corridor = corridor_areas(&line, Meters::new(2_000.0), 5, 4, 3_000);
        assert_eq!(corridor.areas, Vec::new());
        assert!(!corridor.complete);
    }

    #[test]
    fn boxes_that_are_not_on_earth_are_not_boxes() {
        assert!(Area::new(f64::NAN, 0.0, 1.0, 1.0).is_none());
        assert!(Area::new(2.0, 0.0, 1.0, 1.0).is_none());
        assert!(Area::new(0.0, -190.0, 1.0, -170.0).is_none());
        assert!(Area::new(0.0, 179.0, 1.0, -179.0).is_some());
    }

    #[test]
    fn a_line_across_the_180th_meridian_gives_boxes_on_each_side_of_it() {
        let line = [at(-17.0, 179.5), at(-17.0, -179.5)];
        let corridor = corridor_areas(&line, Meters::new(2_000.0), 0, 14, 3_000);
        assert!(corridor.complete);
        assert!(corridor.areas.len() >= 2, "{:?}", corridor.areas);
        for area in &corridor.areas {
            assert!(area.west <= area.east, "{area:?}");
            assert!(area.tile_count(0, 14) <= 3_000, "{area:?}");
        }
        assert!(corridor.areas.iter().any(|area| area.east >= 180.0));
        assert!(corridor.areas.iter().any(|area| area.west <= -180.0));
    }

    #[test]
    fn with_no_margin_the_boxes_still_leave_no_gap_along_the_line() {
        let line = [at(0.0, 0.0), at(0.0, 0.5)];
        // Three tiles at zoom 14 per box: a few kilometers each.
        let areas = corridor_areas(&line, Meters::new(0.0), 14, 14, 3).areas;
        assert!(areas.len() > 2);
        // Edges are sums of degrees, so they meet to within rounding.
        for pair in areas.windows(2) {
            assert!(pair[1].west <= pair[0].east + 1e-9, "{pair:?}");
        }
    }

    #[test]
    fn a_budget_too_small_for_two_points_a_step_apart_still_leaves_no_gap() {
        let line = [at(0.0, 0.0), at(0.0, 0.01)];
        // One tile at zoom 22 is a few meters: no two points of the line share one.
        let corridor = corridor_areas(&line, Meters::new(0.0), 22, 22, 1);
        assert!(corridor.complete);
        assert!(corridor.areas.len() > 2);
        for pair in corridor.areas.windows(2) {
            assert!(pair[1].west <= pair[0].east + 1e-9, "{pair:?}");
        }
        let (first, last) = (
            corridor.areas.first().unwrap(),
            corridor.areas.last().unwrap(),
        );
        assert!(first.west <= 1e-9 && last.east >= 0.01 - 1e-9);
    }

    #[test]
    fn the_covered_length_is_the_part_of_the_line_inside_the_areas() {
        // About 111 km along the equator.
        let line = [at(0.0, 0.0), at(0.0, 1.0)];
        let west_half = Area::new(-0.1, -0.1, 0.1, 0.5).unwrap();
        let east_half = Area::new(-0.1, 0.5, 0.1, 1.1).unwrap();
        let all = line[0].distance_to(line[1]).get();
        assert_eq!(covered_length(&line, &[]), Meters::ZERO);
        assert_eq!(covered_length(&[], &[west_half]), Meters::ZERO);
        let half = covered_length(&line, &[west_half]).get();
        assert!((half - all / 2.0).abs() < STEP_M * 1.5, "{half}");
        let both = covered_length(&line, &[west_half, east_half]).get();
        assert!((both - all).abs() < STEP_M * 1.5, "{both}");
        // Overlapping areas are not counted twice.
        let twice = covered_length(&line, &[west_half, west_half]).get();
        assert!((twice - half).abs() < 1e-6, "{twice}");
    }

    #[test]
    fn the_boxes_of_a_long_route_cover_all_of_it_and_fewer_boxes_less() {
        let line = [at(0.0, 0.0), at(4.5, 4.5)];
        let boxes = corridor_areas(&line, Meters::new(500.0), 0, 14, 100).areas;
        let whole = covered_length(&line, &boxes).get();
        let all = line[0].distance_to(line[1]).get();
        assert!((whole - all).abs() < all / 100.0, "{whole} of {all}");
        let some = covered_length(&line, &boxes[..boxes.len() / 2]).get();
        assert!(some > all / 4.0 && some < all * 0.75, "{some} of {all}");
    }

    #[test]
    fn covered_length_holds_across_the_180th_meridian_and_beside_a_pole() {
        for line in [
            [at(-17.0, 179.8), at(-17.0, -179.8)],
            [at(89.9, 0.0), at(89.9, 90.0)],
        ] {
            let boxes = corridor_areas(&line, Meters::new(500.0), 0, 14, 100).areas;
            let covered = covered_length(&line, &boxes).get();
            assert!(covered.is_finite() && covered > 0.0, "{covered}");
            assert!(boxes.iter().all(|area| area.tile_count(0, 14) < u64::MAX));
        }
        let crossed = Area::new(-1.0, 179.0, 1.0, -179.0).unwrap();
        assert!(crossed.contains(at(0.0, 179.5)) && crossed.contains(at(0.0, -179.5)));
        assert!(!crossed.contains(at(0.0, 0.0)));
    }
}
