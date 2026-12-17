package fi.livi.digitraffic.tie.metadata.geojson.compact;

import java.io.Serializable;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;

/**
 * List of coordinates [[x, y, (z)], ...] backed by one flat double array. Avoids boxing every coordinate value
 * and allocating a list for every point. The point lists are created only when someone asks for them.
 */
public final class FlatCoordinateList extends AbstractList<List<Double>> implements RandomAccess, Serializable {

    /** Coordinates are WGS84 degrees and meters. Larger values are invalid data and are rejected. */
    public static final double MAX_ABSOLUTE_VALUE = 1e5;

    private final double[] values;
    private final int dimensions;

    /**
     * @param values coordinates one after another: x, y, [z], x, y, [z] ...
     * @param dimensions number of values per point: 2 (x, y) or 3 (x, y, z)
     */
    public FlatCoordinateList(final double[] values, final int dimensions) {
        if (dimensions != 2 && dimensions != 3) {
            throw new IllegalArgumentException("Dimensions must be 2 or 3, was " + dimensions);
        }
        if (values.length % dimensions != 0) {
            throw new IllegalArgumentException("Values length " + values.length + " is not divisible by dimensions " + dimensions);
        }
        for (final double value : values) {
            requireValidValue(value);
        }
        this.values = values;
        this.dimensions = dimensions;
    }

    /** @throws IllegalArgumentException if the value is NaN, infinite or too large to be a coordinate */
    public static void requireValidValue(final double value) {
        if (!(Math.abs(value) < MAX_ABSOLUTE_VALUE)) {
            throw new IllegalArgumentException("Coordinate value " + value + " is not valid, absolute value must be less than " + MAX_ABSOLUTE_VALUE);
        }
    }

    @Override
    public List<Double> get(final int index) {
        Objects.checkIndex(index, size());
        final int start = index * dimensions;
        return dimensions == 3 ?
               Arrays.asList(values[start], values[start + 1], values[start + 2]) :
               Arrays.asList(values[start], values[start + 1]);
    }

    @Override
    public int size() {
        return values.length / dimensions;
    }

    public int getDimensions() {
        return dimensions;
    }

    public double getValue(final int index) {
        return values[index];
    }

    public int getValueCount() {
        return values.length;
    }
}
