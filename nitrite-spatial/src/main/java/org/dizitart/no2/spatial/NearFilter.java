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
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.util.GeometricShapeFactory;

/**
 * A spatial filter that finds geometries near a point within a specified distance.
 * 
 * <p>Points with Web Mercator SRID (EPSG:3857) use planar distance in coordinate units.
 * For unlabelled coordinates the filter infers the distance units from the coordinate range:</p>
 * <ul>
 *   <li><strong>Geographic coordinates</strong> (within ±90° lat, ±180° lon): Uses geodesic distance
 *       on Earth's WGS84 ellipsoid, with distance specified in meters.</li>
 *   <li><strong>Cartesian coordinates</strong> (outside those bounds): Uses simple Euclidean distance,
 *       with distance in the same units as the coordinates.</li>
 * </ul>
 * 
 * <p><strong>Recommendation:</strong> For new code, use {@link GeoPoint} and {@link GeoNearFilter} 
 * for explicit geographic coordinate handling with better type safety and no auto-detection ambiguity.</p>
 * 
 * <p><strong>Note:</strong> Combined with two-pass query execution in {@link SpatialIndex}, 
 * this filter provides accurate results by eliminating false positives from bounding box approximation.</p>
 * 
 * @since 4.0
 * @author Anindya Chatterjee
 */
class NearFilter extends WithinFilter {
    private static final int WEB_MERCATOR = 3857;

    NearFilter(String field, Coordinate point, Double distance) {
        super(field, createCircle(point, distance, GeodesicUtils.isGeographic(point)));
    }

    NearFilter(String field, Point point, Double distance) {
        super(field, createCircle(point.getCoordinate(), distance,
            point.getSRID() != WEB_MERCATOR && GeodesicUtils.isGeographic(point.getCoordinate())));
    }

    private static Geometry createCircle(Coordinate center, double distance, boolean geographic) {
        GeometricShapeFactory shapeFactory = new GeometricShapeFactory();
        shapeFactory.setNumPoints(64);
        shapeFactory.setCentre(center);
        
        double radius = geographic ? GeodesicUtils.metersToDegreesRadius(center, distance) : distance;
        shapeFactory.setSize(radius * 2);
        return shapeFactory.createCircle();
    }

    @Override
    public String toString() {
        return "(" + getField() + " nears " + getValue() + ")";
    }
}
