/*
 * Copyright (c) 2017-2020. Nitrite author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.dizitart.no2.spatial;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.util.GeometricShapeFactory;

/**
 * Spatial filter for finding geometries near a geographic point,
 * using geodesic distance on Earth's surface (WGS84 ellipsoid).
 * 
 * <p>This filter is specifically designed for geographic coordinates (lat/long).
 * It always uses geodesic distance calculations, eliminating the ambiguity
 * of {@link NearFilter}'s auto-detection.</p>
 * 
 * <p><strong>Usage Example:</strong></p>
 * <pre>{@code
 * GeoPoint center = new GeoPoint(45.0, -93.2650); // Minneapolis
 * collection.find(where("location").geoNear(center, 5000.0)); // 5km radius
 * }</pre>
 * 
 * <p><strong>Distance Units:</strong> The distance parameter must be in meters.</p>
 * 
 * <p>Point values are matched by WGS84 geodesic distance after the R-tree search.
 * Other geometries retain the approximate circle containment check.</p>
 * 
 * @since 4.3.3
 * @author Anindya Chatterjee
 * @see GeoPoint
 * @see NearFilter
 */
class GeoNearFilter extends WithinFilter {
    // On WGS84, both the meridional scale and the equatorial longitude scale exceed 110 km per degree.
    private static final double MIN_METERS_PER_DEGREE = 110_000.0;
    private final Coordinate center;
    private final double distanceMeters;
    
    /**
     * Creates a filter to find geometries near a GeoPoint.
     * 
     * @param field the field to filter on
     * @param point the geographic point to check proximity to
     * @param distanceMeters the maximum distance in meters
     */
    GeoNearFilter(String field, GeoPoint point, Double distanceMeters) {
        this(field, new Coordinate(point.getLongitude(), point.getLatitude()), distanceMeters);
    }
    
    /**
     * Creates a filter to find geometries near a coordinate.
     * The coordinate is validated to ensure it represents a valid geographic point.
     * 
     * @param field the field to filter on
     * @param point the coordinate to check proximity to (x=longitude, y=latitude)
     * @param distanceMeters the maximum distance in meters
     * @throws IllegalArgumentException if coordinates are not valid geographic coordinates
     */
    GeoNearFilter(String field, Coordinate point, Double distanceMeters) {
        super(field, createGeodesicCircle(point, distanceMeters));
        this.center = point.copy();
        this.distanceMeters = distanceMeters;
    }
    
    Envelope candidateEnvelope() {
        double latitudeDelta = distanceMeters / MIN_METERS_PER_DEGREE;
        double south = Math.max(-90.0, center.getY() - latitudeDelta);
        double north = Math.min(90.0, center.getY() + latitudeDelta);
        double highestLatitude = Math.max(-south, north);
        double west = -180.0;
        double east = 180.0;
        if (highestLatitude < 90.0) {
            // The shortest path stays inside the latitude band. Use its smallest longitude scale.
            double longitudeScale = MIN_METERS_PER_DEGREE * Math.cos(Math.toRadians(highestLatitude));
            double longitudeDelta = distanceMeters / longitudeScale;
            double localWest = center.getX() - longitudeDelta;
            double localEast = center.getX() + longitudeDelta;
            if (localWest > -180.0 && localEast < 180.0) {
                west = localWest;
                east = localEast;
            }
        }
        Envelope envelope = new Envelope(west, east, south, north);
        envelope.expandToInclude(getValue().getEnvelopeInternal());
        return envelope;
    }

    boolean matches(Point point) {
        Coordinate coordinate = point.getCoordinate();
        return coordinate != null && GeodesicUtils.isGeographic(coordinate)
            && GeodesicUtils.distanceMeters(center, coordinate) <= distanceMeters;
    }
    
    private static Geometry createGeodesicCircle(Coordinate center, double radiusMeters) {
        if (!GeodesicUtils.isGeographic(center)) {
            throw new IllegalArgumentException("GeoNearFilter requires valid geographic coordinates: " + center);
        }
        if (!Double.isFinite(radiusMeters) || radiusMeters < 0.0) {
            throw new IllegalArgumentException("GeoNearFilter requires a finite, non-negative distance: " + radiusMeters);
        }
        GeometricShapeFactory shapeFactory = new GeometricShapeFactory();
        shapeFactory.setNumPoints(64);
        shapeFactory.setCentre(center);
        
        // Always use geodesic calculations for GeoNearFilter
        double radiusInDegrees = GeodesicUtils.metersToDegreesRadius(center, radiusMeters);
        shapeFactory.setSize(radiusInDegrees * 2);
        return shapeFactory.createCircle();
    }

    @Override
    public String toString() {
        return "(" + getField() + " geoNear " + getValue() + ")";
    }
}
