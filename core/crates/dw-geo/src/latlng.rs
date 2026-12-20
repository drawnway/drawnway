use crate::{Bearing, GeoError, Meters};

/// Mean Earth radius in meters (IUGG).
pub(crate) const EARTH_RADIUS_M: f64 = 6_371_008.8;

/// A WGS84 coordinate. It can only hold finite values inside the valid ranges.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct LatLng {
    lat: f64,
    lng: f64,
}

impl LatLng {
    /// # Errors
    /// Returns [`GeoError::InvalidCoordinate`] when a value is not finite, the latitude is
    /// outside `-90..=90` or the longitude is outside `-180..=180`.
    pub fn new(lat: f64, lng: f64) -> Result<Self, GeoError> {
        let valid = lat.is_finite()
            && lng.is_finite()
            && (-90.0..=90.0).contains(&lat)
            && (-180.0..=180.0).contains(&lng);
        if valid {
            Ok(Self { lat, lng })
        } else {
            Err(GeoError::InvalidCoordinate { lat, lng })
        }
    }

    #[must_use]
    pub const fn lat(self) -> f64 {
        self.lat
    }

    #[must_use]
    pub const fn lng(self) -> f64 {
        self.lng
    }

    /// Great-circle distance to `other` (haversine).
    #[must_use]
    pub fn distance_to(self, other: Self) -> Meters {
        let lat1 = self.lat.to_radians();
        let lat2 = other.lat.to_radians();
        let d_lat = lat2 - lat1;
        let d_lng = (other.lng - self.lng).to_radians();
        let a = (d_lat / 2.0).sin().powi(2) + lat1.cos() * lat2.cos() * (d_lng / 2.0).sin().powi(2);
        // Rounding can push `a` a hair outside 0..=1, which would make asin return NaN.
        let c = 2.0 * a.clamp(0.0, 1.0).sqrt().asin();
        Meters::new(EARTH_RADIUS_M * c)
    }

    /// Initial bearing of the great circle towards `other`. North when the points coincide.
    #[must_use]
    pub fn bearing_to(self, other: Self) -> Bearing {
        let lat1 = self.lat.to_radians();
        let lat2 = other.lat.to_radians();
        let d_lng = (other.lng - self.lng).to_radians();
        let y = d_lng.sin() * lat2.cos();
        let x = lat1.cos() * lat2.sin() - lat1.sin() * lat2.cos() * d_lng.cos();
        Bearing::new(y.atan2(x).to_degrees())
    }

    /// The point reached by travelling `distance` along a great circle from here, starting in
    /// the direction `bearing`.
    #[must_use]
    pub fn destination(self, bearing: Bearing, distance: Meters) -> Self {
        let angular = distance.get() / EARTH_RADIUS_M;
        if !angular.is_finite() {
            return self;
        }
        let heading = bearing.degrees().to_radians();
        let lat1 = self.lat.to_radians();
        let lat2 = (lat1.sin() * angular.cos() + lat1.cos() * angular.sin() * heading.cos())
            .clamp(-1.0, 1.0)
            .asin();
        let d_lng = (heading.sin() * angular.sin() * lat1.cos())
            .atan2(angular.cos() - lat1.sin() * lat2.sin());
        // Bring the longitude back into -180..=180 after crossing the antimeridian.
        let lng = (self.lng + d_lng.to_degrees() + 540.0).rem_euclid(360.0) - 180.0;
        Self {
            lat: lat2.to_degrees().clamp(-90.0, 90.0),
            lng,
        }
    }

    /// The point a fraction `t` of the way to `other`, on a straight line in degrees.
    /// Accurate for the short spans of a road segment. `t` is clamped to `0.0..=1.0`.
    #[must_use]
    pub fn lerp(self, other: Self, t: f64) -> Self {
        let t = if t.is_finite() {
            t.clamp(0.0, 1.0)
        } else {
            0.0
        };
        // The short way round, so a line across the antimeridian does not go around the globe.
        let lng = self.lng + self.lng_to(other) * t;
        let lng = if lng > 180.0 {
            lng - 360.0
        } else if lng < -180.0 {
            lng + 360.0
        } else {
            lng
        };
        Self {
            lat: self.lat + (other.lat - self.lat) * t,
            lng,
        }
    }

    /// The change in longitude from here to `other` the short way round, in degrees within
    /// `-180.0..=180.0`. Exact when the two are less than half a turn apart.
    #[must_use]
    pub fn lng_to(self, other: Self) -> f64 {
        let delta = other.lng - self.lng;
        if delta > 180.0 {
            delta - 360.0
        } else if delta < -180.0 {
            delta + 360.0
        } else {
            delta
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn p(lat: f64, lng: f64) -> LatLng {
        LatLng::new(lat, lng).unwrap()
    }

    #[test]
    fn rejects_values_out_of_range() {
        assert!(LatLng::new(90.1, 0.0).is_err());
        assert!(LatLng::new(0.0, -180.1).is_err());
        assert!(LatLng::new(f64::NAN, 0.0).is_err());
        assert!(LatLng::new(0.0, f64::INFINITY).is_err());
        assert!(LatLng::new(-90.0, 180.0).is_ok());
    }

    #[test]
    fn one_degree_of_latitude_is_about_111_km() {
        let d = p(0.0, 0.0).distance_to(p(1.0, 0.0)).get();
        assert!((d - 111_195.0).abs() < 10.0, "{d}");
    }

    #[test]
    fn distance_is_zero_to_itself_and_symmetric() {
        let a = p(-23.55, -46.63);
        let b = p(-22.9, -43.2);
        assert_eq!(a.distance_to(a), Meters::ZERO);
        assert!((a.distance_to(b).get() - b.distance_to(a).get()).abs() < 1e-6);
    }

    #[test]
    fn bearings_follow_the_compass() {
        let o = p(0.0, 0.0);
        assert!(o.bearing_to(p(1.0, 0.0)).degrees().abs() < 1e-9);
        assert!((o.bearing_to(p(0.0, 1.0)).degrees() - 90.0).abs() < 1e-9);
        assert!((o.bearing_to(p(-1.0, 0.0)).degrees() - 180.0).abs() < 1e-9);
        assert!((o.bearing_to(p(0.0, -1.0)).degrees() - 270.0).abs() < 1e-9);
    }

    #[test]
    fn destination_moves_the_asked_distance_and_direction() {
        let start = p(-23.55, -46.63);
        let end = start.destination(Bearing::new(90.0), Meters::new(1_000.0));
        assert!((start.distance_to(end).get() - 1_000.0).abs() < 0.01);
        assert!((start.bearing_to(end).degrees() - 90.0).abs() < 0.01);
        assert_eq!(
            start.destination(Bearing::new(10.0), Meters::new(f64::NAN)),
            start
        );
        let across = p(0.0, 179.999).destination(Bearing::new(90.0), Meters::new(1_000.0));
        assert!(across.lng() < -179.9, "{across:?}");
    }

    #[test]
    fn lerp_clamps_and_ignores_nan() {
        let a = p(0.0, 0.0);
        let b = p(2.0, 4.0);
        assert_eq!(a.lerp(b, 0.5), p(1.0, 2.0));
        assert_eq!(a.lerp(b, 7.0), b);
        assert_eq!(a.lerp(b, f64::NAN), a);
    }
}
