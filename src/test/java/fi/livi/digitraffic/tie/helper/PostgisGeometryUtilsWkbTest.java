package fi.livi.digitraffic.tie.helper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.io.WKBWriter;

import fi.livi.digitraffic.tie.metadata.geojson.LineString;
import fi.livi.digitraffic.tie.metadata.geojson.MultiLineString;
import fi.livi.digitraffic.tie.metadata.geojson.Point;

public class PostgisGeometryUtilsWkbTest {

    private static byte[] toWkb(final Geometry geometry, final int dimension) {
        return new WKBWriter(dimension).write(geometry);
    }

    @Test
    void pointWithAltitude() {
        final org.locationtech.jts.geom.Point jtsPoint = PostgisGeometryUtils.createPointWithZ(new Coordinate(25.123456, 60.654321, 12.5));

        final Point point = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(jtsPoint, 3));

        assertEquals(25.123456, point.getLongitude());
        assertEquals(60.654321, point.getLatitude());
        assertEquals(12.5, point.getAltitude());
    }

    @Test
    void pointWithoutAltitude() {
        final org.locationtech.jts.geom.Point jtsPoint = GeometryConstants.JTS_GEOMETRY_FACTORY.createPoint(new Coordinate(25.1, 60.6));

        final Point point = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(jtsPoint, 2));

        assertEquals(2, point.getCoordinates().size());
    }

    @Test
    void emptyPointHasNoCoordinates() {
        final org.locationtech.jts.geom.Point jtsPoint = GeometryConstants.JTS_GEOMETRY_FACTORY.createPoint();

        final Point point = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(jtsPoint, 2));

        assertEquals(0, point.getCoordinates().size());
    }

    @Test
    void lineStringIsSameAsViaGeoJsonString() {
        final org.locationtech.jts.geom.LineString jtsLineString = PostgisGeometryUtils.createLineStringWithZ(
            new java.util.ArrayList<>(java.util.List.of(new Coordinate(25.1, 60.1, 1.0), new Coordinate(25.2, 60.2, 2.0), new Coordinate(25.3, 60.3, 3.0))));

        final LineString viaWkb = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(jtsLineString, 3));
        final LineString viaString = PostgisGeometryUtils.convertGeometryToGeoJSONGeometry(jtsLineString);

        assertEquals(viaString, viaWkb);
    }

    @Test
    void lineStringWithNaNAltitudeGetsZeroAltitude() {
        final org.locationtech.jts.geom.LineString jtsLineString = GeometryConstants.JTS_GEOMETRY_FACTORY.createLineString(
            new Coordinate[] { new Coordinate(25.1, 60.1, 1.0), new Coordinate(25.2, 60.2, Double.NaN) });

        final LineString lineString = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(jtsLineString, 3));

        assertEquals(java.util.List.of(java.util.List.of(25.1, 60.1, 1.0), java.util.List.of(25.2, 60.2, 0.0)), lineString.getCoordinates());
    }

    @Test
    void multiLineString() {
        final org.locationtech.jts.geom.LineString first = PostgisGeometryUtils.createLineStringWithZ(
            new java.util.ArrayList<>(java.util.List.of(new Coordinate(25.1, 60.1, 1.0), new Coordinate(25.2, 60.2, 2.0))));
        final org.locationtech.jts.geom.LineString second = PostgisGeometryUtils.createLineStringWithZ(
            new java.util.ArrayList<>(java.util.List.of(new Coordinate(26.1, 61.1, 1.0), new Coordinate(26.2, 61.2, 2.0))));
        final org.locationtech.jts.geom.MultiLineString multi = GeometryConstants.JTS_GEOMETRY_FACTORY.createMultiLineString(
            new org.locationtech.jts.geom.LineString[] { first, second });

        final MultiLineString viaWkb = PostgisGeometryUtils.convertWkbToGeoJSONGeometry(toWkb(multi, 3));
        final MultiLineString viaString = PostgisGeometryUtils.convertGeometryToGeoJSONGeometry(multi);

        assertEquals(viaString, viaWkb);
    }

    @Test
    void unsupportedGeometryThrows() {
        final Geometry polygon = PostgisGeometryUtils.createSquarePolygonFromMinMax(25, 26, 60, 61);
        final byte[] wkb = toWkb(polygon, 2);

        assertThrows(IllegalArgumentException.class, () -> PostgisGeometryUtils.convertWkbToGeoJSONGeometry(wkb));
    }
}
