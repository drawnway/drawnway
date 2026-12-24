//! Where to come into a line somebody else made, for a driver who is not at its start.

use dw_geo::{LatLng, Meters, Polyline};

/// Two passes of a line are as near as each other within this: the first one is taken, so a
/// loop is not cut off unseen.
const AS_NEAR_M: f64 = 50.0;
/// Closer than this to the start there is nothing to skip, and to the end nothing left to
/// follow.
const SHORTEST_PART_M: f64 = 300.0;
/// Less than this left of a leg is its end.
const LEG_END_M: f64 = 1.0;

/// The place where a line is joined on the way.
#[derive(Debug, Clone, PartialEq)]
pub struct LineJoin {
    /// The leg joined, by its place in the line.
    pub leg: usize,
    /// What is left of that leg, from the place joined on.
    pub rest: Vec<LatLng>,
    /// How much of the line comes before.
    pub skipped: Meters,
}

struct Near {
    leg: usize,
    along: f64,
    away: f64,
}

/// The point nearest to `from` of a line made of `legs`, the first time the line passes
/// there. None where that is its start or its end, or for a line that is none.
#[must_use]
pub fn join_line(legs: &[Vec<LatLng>], from: LatLng) -> Option<LineJoin> {
    let lines: Vec<Option<Polyline>> = legs
        .iter()
        .map(|leg| Polyline::new(leg.clone()).ok())
        .collect();
    let near = first_near(&lines, from)?;
    let length = |line: &Option<Polyline>| line.as_ref().map_or(0.0, |line| line.length().get());
    let before: f64 = lines.iter().take(near.leg).map(length).sum();
    let whole: f64 = lines.iter().map(length).sum();
    let skipped = before + near.along;
    if skipped < SHORTEST_PART_M || whole - skipped < SHORTEST_PART_M {
        return None;
    }
    let line = lines.get(near.leg)?.as_ref()?;
    let end = line.length();
    let (leg, rest) = if end.get() - near.along < LEG_END_M {
        // A leg between the two can have no length.
        let mut after = lines.iter().enumerate().skip(near.leg + 1);
        let (next, _) = after.find(|(_, line)| line.is_some())?;
        (next, legs.get(next)?.clone())
    } else {
        let rest = line.slice(Meters::new(near.along), end).ok()?;
        (near.leg, rest.points().to_vec())
    };
    Some(LineJoin {
        leg,
        rest,
        skipped: Meters::new(skipped),
    })
}

fn first_near(lines: &[Option<Polyline>], from: LatLng) -> Option<Near> {
    let nearest = every_segment(lines, from)
        .map(|near| near.away)
        .min_by(f64::total_cmp)?;
    every_segment(lines, from)
        .skip_while(|near| near.away > nearest + AS_NEAR_M)
        .take_while(|near| near.away <= nearest + AS_NEAR_M)
        .min_by(|one, other| one.away.total_cmp(&other.away))
}

/// The nearest point of each segment, in the order driven.
fn every_segment(lines: &[Option<Polyline>], from: LatLng) -> impl Iterator<Item = Near> + '_ {
    lines
        .iter()
        .enumerate()
        .filter_map(|(leg, line)| Some((leg, line.as_ref()?)))
        .flat_map(move |(leg, line)| {
            let segments = u32::try_from(line.segment_count()).unwrap_or(u32::MAX);
            (0..segments).filter_map(move |segment| {
                let along = line.project_on_segment(segment, from)?.along;
                Some(Near {
                    leg,
                    along: along.get(),
                    away: line.point_at(along).distance_to(from).get(),
                })
            })
        })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Meters north and east of a corner on the equator.
    fn p(north: f64, east: f64) -> LatLng {
        const DEGREE_M: f64 = 111_195.0;
        LatLng::new(north / DEGREE_M, east / DEGREE_M).unwrap()
    }

    #[test]
    fn the_line_is_joined_at_its_nearest_point_and_the_rest_is_as_it_came() {
        let line = vec![p(0.0, 0.0), p(0.0, 4_000.0), p(1_000.0, 5_000.0)];
        let join = join_line(std::slice::from_ref(&line), p(800.0, 2_000.0)).unwrap();
        assert!((join.skipped.get() - 2_000.0).abs() < 5.0);
        assert!(join.rest[0].distance_to(p(0.0, 2_000.0)).get() < 5.0);
        assert_eq!(join.rest[1..], line[1..]);
    }

    #[test]
    fn at_the_start_or_the_end_there_is_nothing_to_choose() {
        let line = [vec![p(0.0, 0.0), p(0.0, 4_000.0)]];
        assert_eq!(join_line(&line, p(50.0, -9_000.0)), None);
        assert_eq!(join_line(&line, p(50.0, 9_000.0)), None);
        assert_eq!(join_line(&[], p(0.0, 0.0)), None);
        assert_eq!(join_line(&[vec![p(0.0, 0.0)]], p(0.0, 0.0)), None);
    }

    #[test]
    fn a_line_that_passes_twice_is_joined_the_first_time() {
        // Out along one side of a street and back along the other, a little nearer.
        let line = [vec![
            p(0.0, 0.0),
            p(0.0, 5_000.0),
            p(20.0, 5_000.0),
            p(20.0, 0.0),
        ]];
        let join = join_line(&line, p(200.0, 1_000.0)).unwrap();
        assert!((join.skipped.get() - 1_000.0).abs() < 5.0);
    }

    #[test]
    fn a_leg_further_on_is_cut_and_told_by_its_place() {
        let legs = [
            vec![p(0.0, 0.0), p(0.0, 1_000.0)],
            vec![p(0.0, 1_000.0), p(0.0, 3_000.0)],
            vec![p(0.0, 3_000.0), p(0.0, 5_000.0)],
        ];
        let join = join_line(&legs, p(500.0, 2_000.0)).unwrap();
        assert_eq!(join.leg, 1);
        assert_eq!(join.rest.last(), Some(&p(0.0, 3_000.0)));

        // On the corner of two legs, all of the second is left.
        let corner = join_line(&legs, p(500.0, 3_000.0)).unwrap();
        assert_eq!((corner.leg, corner.rest), (2, legs[2].clone()));

        let gap = [legs[0].clone(), vec![], legs[1].clone(), legs[2].clone()];
        let past = join_line(&gap, p(500.0, 1_000.0)).unwrap();
        assert_eq!((past.leg, past.rest), (2, legs[1].clone()));
    }
}
