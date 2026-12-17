package fi.livi.digitraffic.tie.metadata.geojson.compact;

import fi.livi.digitraffic.tie.metadata.geojson.LineString;

/**
 * LineString that keeps its coordinates in a flat double array. Behaves and serializes like {@link LineString}.
 */
public class CompactLineString extends LineString {

    public CompactLineString(final double[] values, final int dimensions) {
        super(new FlatCoordinateList(values, dimensions));
    }
}
