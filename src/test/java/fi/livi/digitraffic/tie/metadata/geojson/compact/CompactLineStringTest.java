package fi.livi.digitraffic.tie.metadata.geojson.compact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import fi.livi.digitraffic.tie.metadata.geojson.LineString;

public class CompactLineStringTest {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private static LineString regular(final double[][] points) {
        return new LineString(Stream.of(points).map(point -> java.util.Arrays.stream(point).boxed().toList()).toList());
    }

    private static CompactLineString compact(final double[][] points) {
        final int dimensions = points[0].length;
        final double[] values = Stream.of(points).flatMapToDouble(java.util.Arrays::stream).toArray();
        return new CompactLineString(values, dimensions);
    }

    private static void assertSameJsonAndEquals(final double[][] points) {
        final LineString regular = regular(points);
        final CompactLineString compact = compact(points);
        assertEquals(MAPPER.writeValueAsString(regular), MAPPER.writeValueAsString(compact));
        assertEquals(regular, compact);
        assertEquals(regular.getCoordinates(), compact.getCoordinates());
    }

    @Test
    void sameJsonWith3dCoordinates() {
        assertSameJsonAndEquals(new double[][] { { 22.875714, 60.86236, 0.0 }, { 22.875839, 60.861668, 12.5 }, { 29.1, 62.0, 0.0 } });
    }

    @Test
    void sameJsonWith2dCoordinates() {
        assertSameJsonAndEquals(new double[][] { { 22.875714, 60.86236 }, { 22.875839, 60.861668 } });
    }

    @Test
    void sameJsonWithNegativeSmallAndRoundedValues() {
        assertSameJsonAndEquals(new double[][] {
            { -0.0000004, 0.0000005, 0.0 }, { -0.0000006, 0.0000015, -1.25 }, { 1.2345675, 1.2345674, 99999.9999995 }, { -22.8757144, 60.8623605, 3.0 } });
    }

    @Test
    void invalidValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CompactLineString(new double[] { 7123456.12, 385123.99 }, 2));
        assertThrows(IllegalArgumentException.class, () -> new CompactLineString(new double[] { 25.0, Double.NaN }, 2));
        assertThrows(IllegalArgumentException.class, () -> new CompactLineString(new double[] { 25.0, 60.0, -100000.0 }, 3));
    }

    @Test
    void coordinatesAreReadableAsLists() {
        final CompactLineString lineString = new CompactLineString(new double[] { 1, 2, 3, 4, 5, 6 }, 3);
        assertEquals(List.of(List.of(1.0, 2.0, 3.0), List.of(4.0, 5.0, 6.0)), lineString.getCoordinates());
    }

    @Test
    void indexOutOfRangeIsRejected() {
        final List<List<Double>> coordinates = new CompactLineString(new double[] { 1, 2, 3, 4, 5, 6 }, 3).getCoordinates();
        assertThrows(IndexOutOfBoundsException.class, () -> coordinates.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> coordinates.get(-1));
        // index * dimensions overflows to a valid array position
        assertThrows(IndexOutOfBoundsException.class, () -> coordinates.get(1_431_655_766));
    }
}
