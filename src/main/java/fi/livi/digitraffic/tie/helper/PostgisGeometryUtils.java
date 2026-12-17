package fi.livi.digitraffic.tie.helper;

import static fi.livi.digitraffic.tie.helper.GeometryConstants.COORDINATE_SCALE_6_DIGITS_JTS_PRECISION_MODEL;
import static fi.livi.digitraffic.tie.helper.GeometryConstants.COORDINATE_SCALE_6_DIGITS_POSTGIS;
import static fi.livi.digitraffic.tie.helper.GeometryConstants.JTS_GEOMETRY_FACTORY;
import static fi.livi.digitraffic.tie.helper.GeometryConstants.SIMPLIFY_DOUGLAS_PEUCKER_TOLERANCE;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.MultiLineString;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.geom.util.GeometryFixer;
import org.locationtech.jts.io.ParseException;
import org.locationtech.jts.io.WKBReader;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.io.geojson.GeoJsonReader;
import org.locationtech.jts.io.geojson.GeoJsonWriter;
import org.locationtech.jts.precision.GeometryPrecisionReducer;
import org.locationtech.jts.simplify.DouglasPeuckerSimplifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

import fi.livi.digitraffic.tie.metadata.geojson.compact.CompactLineString;
import fi.livi.digitraffic.tie.metadata.geojson.compact.FlatCoordinateList;
import fi.livi.digitraffic.tie.metadata.geojson.converter.CoordinateConverter;

/**
 * Uses 6 digits precision for coordinates. That gives about 5 cm accuracy at Finland (lat 60°)
 * @see <a href="https://en.wikipedia.org/wiki/Wikipedia:WikiProject_Geographical_coordinates#Precision">Wikipedia:WikiProject Geographical coordinates - Precision</a>
 */
public class PostgisGeometryUtils {

    private static final Logger log = LoggerFactory.getLogger(PostgisGeometryUtils.class);

    private static final ThreadLocal<GeoJsonWriter> geoJsonWriter =
            ThreadLocal.withInitial(() -> {
                final GeoJsonWriter writer = new GeoJsonWriter(GeometryConstants.COORDINATE_SCALE_6_DIGITS);
                writer.setEncodeCRS(false); // We use always EPSG:4326 = WGS84 - World Geodetic System 1984
                writer.setForceCCW(false); // GeoJSON should be output following counter-clockwise orientation aka Right Hand Rule
                return writer;
            });

    private static final ThreadLocal<GeoJsonReader> geoJsonReader =
            ThreadLocal.withInitial(() -> new GeoJsonReader(JTS_GEOMETRY_FACTORY));

    private static final ThreadLocal<WKTReader> wktGeometryReader =
            ThreadLocal.withInitial(() -> new WKTReader(JTS_GEOMETRY_FACTORY));

    private static final ThreadLocal<WKBReader> wkbReader =
            ThreadLocal.withInitial(() -> new WKBReader(JTS_GEOMETRY_FACTORY));

    /**
     * Converts WKB (PostGIS ST_AsBinary) directly to GeoJSON DTO geometry without the intermediate GeoJSON string.
     * Supports Point, LineString and MultiLineString.
     */
    public static <T extends fi.livi.digitraffic.tie.metadata.geojson.Geometry<?>> T convertWkbToGeoJSONGeometry(final byte[] wkb) {
        try {
            return convertJtsToGeoJSONGeometry(wkbReader.get().read(wkb));
        } catch (final ParseException e) {
            throw new IllegalArgumentException("Failed to read WKB geometry", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends fi.livi.digitraffic.tie.metadata.geojson.Geometry<?>> T convertJtsToGeoJSONGeometry(final Geometry geometry) {
        if (geometry instanceof final Point point) {
            if (point.isEmpty()) {
                return (T) new fi.livi.digitraffic.tie.metadata.geojson.Point(new ArrayList<>());
            }
            final Coordinate coordinate = point.getCoordinate();
            FlatCoordinateList.requireValidValue(coordinate.getX());
            FlatCoordinateList.requireValidValue(coordinate.getY());
            if (!Double.isNaN(coordinate.getZ())) {
                FlatCoordinateList.requireValidValue(coordinate.getZ());
            }
            return (T) new fi.livi.digitraffic.tie.metadata.geojson.Point(coordinate.getX(), coordinate.getY(),
                                                                          Double.isNaN(coordinate.getZ()) ? null : coordinate.getZ());
        } else if (geometry instanceof final LineString lineString) {
            return (T) toCompactLineString(lineString);
        } else if (geometry instanceof final MultiLineString multiLineString) {
            final List<List<List<Double>>> lineStrings = new ArrayList<>(multiLineString.getNumGeometries());
            for (int i = 0; i < multiLineString.getNumGeometries(); i++) {
                lineStrings.add(toCoordinateLists((LineString) multiLineString.getGeometryN(i)));
            }
            return (T) new fi.livi.digitraffic.tie.metadata.geojson.MultiLineString(lineStrings);
        }
        throw new IllegalArgumentException("Unsupported geometry type " + geometry.getGeometryType());
    }

    private static CompactLineString toCompactLineString(final LineString lineString) {
        final int dimensions = lineString.getCoordinateSequence().hasZ() ? 3 : 2;
        final Coordinate[] coordinates = lineString.getCoordinates();
        final double[] values = new double[coordinates.length * dimensions];
        int valueIndex = 0;
        for (final Coordinate coordinate : coordinates) {
            values[valueIndex++] = coordinate.getX();
            values[valueIndex++] = coordinate.getY();
            if (dimensions == 3) {
                values[valueIndex++] = Double.isNaN(coordinate.getZ()) ? 0.0 : coordinate.getZ();
            }
        }
        return new CompactLineString(values, dimensions);
    }

    private static List<List<Double>> toCoordinateLists(final LineString lineString) {
        final Coordinate[] coordinates = lineString.getCoordinates();
        final List<List<Double>> result = new ArrayList<>(coordinates.length);
        for (final Coordinate coordinate : coordinates) {
            result.add(Double.isNaN(coordinate.getZ()) ?
                       Arrays.asList(coordinate.getX(), coordinate.getY()) :
                       Arrays.asList(coordinate.getX(), coordinate.getY(), coordinate.getZ()));
        }
        return result;
    }

    private static final ObjectReader dtGeoJsonReader = JsonMapper.builder().build().readerFor(fi.livi.digitraffic.tie.metadata.geojson.Geometry.class);

    public static Coordinate createCoordinateWithZ(final double x, final double y, final Double z) {
        // PostGIS PointZ can't have null Z-coordinate
        return new Coordinate(x, y, z != null ? z : 0);
    }

    public static Coordinate createCoordinateWithZFromETRS89ToWGS84(final double x, final double y, final Double z) {
        final fi.livi.digitraffic.tie.metadata.geojson.Point wgs84 =
                CoordinateConverter.convertFromETRS89ToWGS84(new fi.livi.digitraffic.tie.metadata.geojson.Point(x, y, z));
        return createCoordinateWithZ(wgs84.getLongitude(), wgs84.getLatitude(), wgs84.getAltitude());
    }


    public static LineString createLineStringWithZ(final List<Coordinate> lineStringCoordinates) {
        if (lineStringCoordinates.size() < 2) {
            throw new IllegalArgumentException("LineString need at least two points, was " + lineStringCoordinates.size());
        }
        lineStringCoordinates.forEach(c -> {
            if (!Double.isFinite(c.getZ())) {
                c.setZ(0.0);
            }
        });
        return JTS_GEOMETRY_FACTORY.createLineString(lineStringCoordinates.toArray(new Coordinate[0]));
    }

    public static Point createPointWithZ(final Coordinate coordinate) {
        return JTS_GEOMETRY_FACTORY.createPoint(coordinate);
    }

    public static Polygon createSquarePolygonFromMinMax(final double xMin, final double xMax,
                                                        final double yMin, final double yMax) {
        final Coordinate[] coordinates = new Coordinate[] {
                new Coordinate(xMin, yMin, 0), new Coordinate(xMin, yMax, 0),
                new Coordinate(xMax, yMax, 0), new Coordinate(xMax, yMin, 0),
                new Coordinate(xMin, yMin, 0)
        };

        return JTS_GEOMETRY_FACTORY.createPolygon(coordinates);
    }

    public static LineString combineToLinestringWithZ(final Geometry firstGeometry, final Geometry secondGeometry) {
        final Coordinate[] coordinates = ArrayUtils.addAll(firstGeometry.getCoordinates(), secondGeometry.getCoordinates());
        return createLineStringWithZ(Arrays.asList(coordinates));
    }

    public static fi.livi.digitraffic.tie.metadata.geojson.LineString convertToGeoJSONLineString(final Geometry geometry)
            throws IllegalArgumentException {
        if (geometry.getGeometryType().equals(Geometry.TYPENAME_LINESTRING)) {
            return convertGeometryToGeoJSONGeometry(geometry);
        }
        throw new IllegalArgumentException("Geometry must be LineString, but was " + geometry.getGeometryType() + ". Had coordinate count of " + geometry.getNumPoints());
    }

    public static <T extends fi.livi.digitraffic.tie.metadata.geojson.Geometry<?>> T convertGeometryToGeoJSONGeometry(final org.locationtech.jts.geom.Geometry geometry) {
        final String geoJson = geoJsonWriter.get().write(geometry);
        return convertGeoJSONStringToGeoJSON(geoJson);
    }

    public static <T extends fi.livi.digitraffic.tie.metadata.geojson.Geometry<?>> T convertGeoJSONStringToGeoJSON(final String geoJsonString) {
        try {
            return dtGeoJsonReader.readValue(geoJsonString);
        } catch (final JacksonException e) {
            log.error(MessageFormat.format("method=convertFromGeoJSONStringToGeoJSON Failed to convert {0} to GeoJSON", geoJsonString), e);
            throw new RuntimeException(e);
        }
    }

    /**
     * Returns the distance between this and given GeoJSON point in kilometers. Doesn't take in account altitude.
     * Based on the following Stack Overflow question:
     * <a href="http://stackoverflow.com/questions/27928/calculate-distance-between-two-latitude-longitude-points-haversine-formula">
     * Stackoverflow: Calculate distance between two latitude-longitude points? (Haversine formula)</a>,
     * which is based on <a href="https://en.wikipedia.org/wiki/Haversine_formula">Wikipedia: Haversine formula</a> (error rate: ~0.55%).
     */
    public static double distanceBetweenWGS84PointsInKm(final Point from, final Point to) {
        return distanceBetweenWGS84PointsInKm(from.getX(), from.getY(), to.getX(), to.getY());
    }

    public static double distanceBetweenWGS84PointsInKm(final Coordinate from, final Coordinate to) {
        return distanceBetweenWGS84PointsInKm(from.getX(), from.getY(), to.getX(), to.getY());
    }

    public static double distanceBetweenWGS84PointsInKm(final double fromXLon, final double fromYLat, final double toXLon, final double toYLat) {

        final double diffLat = Math.toRadians(toYLat - fromYLat);
        final double diffLon = Math.toRadians(toXLon - fromXLon);

        final double a =
                Math.sin(diffLat / 2) * Math.sin(diffLat / 2) +
                        Math.cos(Math.toRadians(fromYLat)) * Math.cos(Math.toRadians(toYLat)) *
                                Math.sin(diffLon / 2) * Math.sin(diffLon / 2);
        final double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return GeometryConstants.EARTH_RADIUS_KM * c;
    }

    public static double speedBetweenWGS84PointsInKmH(final Point from, final Point to, final long diffInSeconds) {
        final double distanceKm = distanceBetweenWGS84PointsInKm(from, to);
        final double hours = diffInSeconds / 60.0 / 60.0;
        return distanceKm / hours;
    }

    private static final double BUFFER_DISTANCE = 0.0003; // 0.0001 decimal degrees was too small 0.0003 works just and just
    private static final int MITRE_LIMIT = -10;
    // Tested with geometries from https://tie.digitraffic.fi/api/traffic-message/v1/messages/GUID50439056?includeAreaGeometry=true&latest=true

    /**
     * Makes union of given geometries. Should return always a valid geometry. Returns newer GeometryCollection.
     * @param geometries geometries to merge
     * @return Valid union geometry.
     */
    public static Geometry union(final List<Geometry> geometries) {
        // Add buffer around geometry edges to fill small gaps between joined geometries and form united geometry.
        // And then remove the added extra at the end.
        // This results in a loss of some meters in accuracy around corners and close or small shapes but that is acceptable.
        final Geometry geometry = JTS_GEOMETRY_FACTORY
                .buildGeometry(geometries)
                .buffer(BUFFER_DISTANCE, MITRE_LIMIT)
                .union()
                .buffer(-1 * BUFFER_DISTANCE, MITRE_LIMIT);

//        This makes quite nice result, but has some bugs in result ie. small extra geometries
//        final Geometry geometry =
//                GeometrySnapper.snapToSelf(
//                        JTS_GEOMETRY_FACTORY.buildGeometry(geometryCollection).union(),
//                        0.001,
//                        false);

        // Return fixed geometry if union produced invalid geometry
        final Geometry result = geometry.isValid() ? geometry : GeometryFixer.fix(geometry);
        // If geometry is not GeometryCollection we can return it
        if (!Geometry.TYPENAME_GEOMETRYCOLLECTION.equals(result.getGeometryType())) {
            return result;
        }

        // Now we have GeometryCollection in result and that is not supported in many cases so convert it to Polygon or MultiPolygon
        return fixGeometryCollectionToPolygonal((GeometryCollection)result);

        // This makes also holes in result
        //        Geometry union = JTS_GEOMETRY_FACTORY.buildGeometry(geometryCollection).union();
        //        if (!union.isValid()) {
        //            union = GeometryFixer.fix(union);
        //        }
        //        return CoverageUnion.union(union);
    }

    /**
     * Converts a GeometryCollection to a polygonal geometry (Polygon or MultiPolygon).
     * Non-polygonal geometries are ignored. Nested GeometryCollections are recursively processed.
     *
     * @param geometry the GeometryCollection to fix
     * @return a Polygon, MultiPolygon, or null if no polygonal geometries exist
     */
    private static Geometry fixGeometryCollectionToPolygonal(final GeometryCollection geometry) {
        if (geometry == null || geometry.isEmpty()) {
            return null;
        }

        final List<Polygon> polygons = collectPolygons(geometry);

        if (polygons.isEmpty()) {
            log.error("method=fixGeometryCollectionToPolygonal No polygons in GeometryCollection: {}", geometry);
            return null;
        } else if (polygons.size() == 1) {
            return polygons.getFirst();
        } else {
            return JTS_GEOMETRY_FACTORY.createMultiPolygon(polygons.toArray(new Polygon[0]));
        }
    }

    /**
     * Recursively collects all polygons from a geometry, including nested GeometryCollections.
     *
     * @param geometry the geometry to process
     * @return The list of polygons found within the geometry
     */
    private static List<Polygon> collectPolygons(final Geometry geometry) {
        final List<Polygon> polygons = new ArrayList<>();

        if (geometry instanceof Polygon) {
            polygons.add((Polygon) geometry);
        } else if (geometry instanceof MultiPolygon) {
            for (int i = 0; i < geometry.getNumGeometries(); i++) {
                polygons.add((Polygon) geometry.getGeometryN(i));
            }
        } else if (geometry instanceof GeometryCollection) {
            for (int i = 0; i < geometry.getNumGeometries(); i++) {
                polygons.addAll(collectPolygons(geometry.getGeometryN(i)));
            }
        }
        // Points, LineStrings, LinearRings, etc. are ignored as they are not useful in area definition
        return polygons;
    }

    public static Geometry convertGeoJsonGeometryToGeometry(final String geometryJson) throws ParseException {
        try {
            return geoJsonReader.get().read(geometryJson);
        } catch (final ParseException e) {
            log.error("Failed to parse geometry: " + geometryJson, e);
            throw e;
        }

    }

    public static Geometry fixGeometry(final Geometry geometry) {
        // This fixes some issues but not all (ie. if there is linestring with two identical points)
        final Geometry g = DouglasPeuckerSimplifier.simplify(geometry, SIMPLIFY_DOUGLAS_PEUCKER_TOLERANCE);
        if (!g.isValid()) {
            // First try keeping collapsed geometries
            final GeometryFixer fixer = new GeometryFixer(g);
            fixer.setKeepCollapsed(true);
            fixer.setKeepMulti(false);

            final Geometry fixed = fixer.getResult();
            if ( fixed.getGeometryType().equals(Geometry.TYPENAME_GEOMETRYCOLLECTION) ) {
                // GeometryCollection is not supported
                return GeometryFixer.fix(g, false); // This should not produce collection as collapsed are not reserved
            }
            return fixed;
        }
        return g;
    }

    public static Geometry simplify(final Geometry geometry) {
        final Geometry result = DouglasPeuckerSimplifier.simplify(geometry, SIMPLIFY_DOUGLAS_PEUCKER_TOLERANCE);

        // Check if LineString is actually ~ point
        if (isLineString(result) && result.getNumPoints() == 2) {
            final LineString ls = ((LineString) result);
            final Point start = ls.getStartPoint();
            final Point end = ls.getEndPoint();

            if (Math.abs(start.getX()-end.getX()) <= COORDINATE_SCALE_6_DIGITS_POSTGIS &&
                    Math.abs(start.getY()-end.getY()) <= COORDINATE_SCALE_6_DIGITS_POSTGIS) {
                return ls.getStartPoint();
            }
        }
        return result;
    }

    public static String convertGeometryToGeoJsonString(final Geometry geometry) {
        return geoJsonWriter.get().write(geometry);
    }

    public static String convertBoundsCoordinatesToWktPolygon(final Double xMin, final Double xMax, final Double yMin, final Double yMax) {
        if( xMin != null &&
                xMax != null &&
                yMin != null &&
                yMax != null) {

            final String[] names  = new String[] { "xMin", "xMax", "yMin", "yMax" };
            final String[] values = new String[] { xMin.toString(), xMax.toString(), yMin.toString(), yMax.toString() };

            return StringUtils.replaceEach("POLYGON((xMin yMin, xMax yMin, xMax yMax, xMin yMax, xMin yMin))", names, values);
        }

        return null;
    }

    public static Geometry convertWktToGeomety(final String wktGeometry) throws ParseException {
        return wktGeometryReader.get().read(wktGeometry);
    }

    public static boolean isPoint(final Geometry geometry) {
        return Geometry.TYPENAME_POINT.equals(geometry.getGeometryType());
    }

    public static boolean isLineString(final Geometry geometry) {
        return Geometry.TYPENAME_LINESTRING.equals(geometry.getGeometryType());
    }

    /**
     * @param geometry Must be either Point or LineString
     * @return Point itself or LineString's last point
     * @throws IllegalArgumentException if parameter is not Point or LineString
     */

    public static Point getEndPoint(final Geometry geometry) {
        if (isPoint(geometry)) {
            return (Point)geometry;
        } else if (isLineString(geometry)) {
            return ((LineString)geometry).getEndPoint();
        }
        throw new IllegalArgumentException("Only point and LineString are supported");
    }

    /**
     * @param geometry Must be either Point or LineString
     * @return Point itself or LineString's first point
     */
    public static Point getStartPoint(final Geometry geometry) {
        if (isPoint(geometry)) {
            return (Point)geometry;
        } else if (isLineString(geometry)) {
            return ((LineString)geometry).getStartPoint();
        }
        throw new IllegalArgumentException(String.format("Only point and LineString are supported was %s", geometry.getGeometryType()));
    }

    /**
     * Snaps geometry to 6 digits precision
     * @param geometry to be snapped
     * @return snapped geometry
     */
    public static Geometry snapToGrid(final Geometry geometry) {
        final Geometry result = snapToGridInternal(geometry);
        // Can be empty LINESTRING EMPTY
        if (isLineString(result) && result.getNumPoints() < 2) { // Invalid LineString (only one point or empty)
            if (result.getNumPoints() == 1) {
                return ((LineString)result).getStartPoint();
            } else if (isLineString(geometry)) {
                // source was a linestring and was snapped to empty linestring (points are closer than precision)
                // -> take only the start point and snap it
                final Point start = ((LineString) geometry).getStartPoint();
                return snapToGrid(start);
            }
            log.error("method=snapToGrid Failed to snapToGrid geometry {} fall back to original", geometry);
            return geometry; // failed
        }
        return result;
    }

    /**
     *
     * @param geometry which type to check
     * @param allowedResultTypes allowed geometry types. If value is empty array, check will allow any geometry type.
     * @return original geometry
     *
     * @throws IllegalArgumentException if geometry is not in given geometry types
     */
    public static Geometry checkTypeInAndReturn(final Geometry geometry, final GeometryType...allowedResultTypes) throws IllegalArgumentException {
        if (allowedResultTypes == null || Arrays.stream(allowedResultTypes).anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Parameter allowedResultTypes or elements cannot be null");
        }
        if (allowedResultTypes.length == 0) {
            return geometry;
        }
        Arrays.stream(allowedResultTypes)
                .filter(t -> t.typename.equals(geometry.getGeometryType()))
                .findAny()
                .orElseThrow(() -> new IllegalArgumentException("Geometry " + geometry.getGeometryType() + " type not in given types " +
                        Arrays.stream(allowedResultTypes).collect(Collectors.toSet())) );
        return geometry;
    }

    /**
     *
     * @param geometry Point or Linestring
     * @return geometry snapped to {@link GeometryConstants#COORDINATE_SCALE_6_DIGITS_JTS_PRECISION_MODEL}
     */
    private static Geometry snapToGridInternal(final Geometry geometry) {
        final PrecisionModel precisionModel = new PrecisionModel(COORDINATE_SCALE_6_DIGITS_JTS_PRECISION_MODEL);
        final GeometryPrecisionReducer reducer = new GeometryPrecisionReducer(precisionModel);
        reducer.setPointwise(false); // Can reduce number of points
        reducer.setChangePrecisionModel(true); // Change PrecisionModel to given model
        reducer.setRemoveCollapsedComponents(true); // Removes duplicate points, can cause empty linestring
        return reducer.reduce(geometry);
    }

    public enum GeometryType {
        GEOMETRYCOLLECTION(Geometry.TYPENAME_GEOMETRYCOLLECTION),
        LINEARRING(Geometry.TYPENAME_LINEARRING),
        LINESTRING(Geometry.TYPENAME_LINESTRING),
        MULTILINESTRING(Geometry.TYPENAME_MULTILINESTRING),
        MULTIPOINT(Geometry.TYPENAME_MULTIPOINT),
        MULTIPOLYGON(Geometry.TYPENAME_MULTIPOLYGON),
        POINT(Geometry.TYPENAME_POINT),
        POLYGON(Geometry.TYPENAME_POLYGON);

        private final String typename;

        GeometryType(final String typename) {
            this.typename = typename;
        }

        @Override
        public String toString() {
            return typename;
        }
    }
}
