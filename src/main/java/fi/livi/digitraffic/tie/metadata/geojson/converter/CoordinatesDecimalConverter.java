package fi.livi.digitraffic.tie.metadata.geojson.converter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

import fi.livi.digitraffic.tie.metadata.geojson.compact.FlatCoordinateList;

/**
 * Copy of {@link tools.jackson.databind.ser.impl.IndexedListSerializer}
 */
public final class CoordinatesDecimalConverter
    extends ValueSerializer<List<?>> {

    private static final DecimalFormatSymbols dfs = DecimalFormatSymbols.getInstance(Locale.ROOT);

    @Override
    public void serialize(final List<?> value, final JsonGenerator gen, final SerializationContext provider) {
        if (value instanceof final FlatCoordinateList flatCoordinates) {
            serializeFlat(flatCoordinates, gen);
            return;
        }
        gen.writeStartArray(value);
        this.serializeContents(value, gen, provider);
        gen.writeEndArray();
    }

    private static void serializeFlat(final FlatCoordinateList coordinates, final JsonGenerator gen) {
        final int dimensions = coordinates.getDimensions();
        gen.writeStartArray();
        for (int start = 0; start < coordinates.getValueCount(); start += dimensions) {
            gen.writeStartArray();
            for (int i = start; i < start + dimensions; i++) {
                gen.writeRawValue(formatWithSixDecimals(coordinates.getValue(i)));
            }
            gen.writeEndArray();
        }
        gen.writeEndArray();
    }

    /**
     * Rounds to six decimals without creating a BigDecimal. Values exactly at a rounding tie
     * can differ by one unit of the sixth decimal (about 11 cm) from BigDecimal HALF_UP.
     * Value must be less than {@link FlatCoordinateList#MAX_ABSOLUTE_VALUE}, FlatCoordinateList checks that.
     */
    static String formatWithSixDecimals(final double value) {
        final double absolute = Math.abs(value);
        final double scaledDouble = absolute * 1_000_000d;
        final long scaled = Math.round(scaledDouble);
        final StringBuilder builder = new StringBuilder(16);
        if (value < 0 && scaled != 0) {
            builder.append('-');
        }
        builder.append(scaled / 1_000_000L).append('.');
        final String fraction = Long.toString(scaled % 1_000_000L);
        builder.append("0".repeat(6 - fraction.length())).append(fraction);
        return builder.toString();
    }

    private void serializeContents(final List<?> value, final JsonGenerator gen, final SerializationContext provider) {
        if (isEmpty(provider, value)) {
            return;
        } else {
            for (final Object element : value) {
                if (element instanceof List) {
                    this.serialize((List<?>) element, gen, provider);
                } else {
                    serializeDouble((Double) element, gen, provider);
                }
            }
        }
    }

    synchronized private void serializeDouble(final Double value, final JsonGenerator gen, final SerializationContext provider) {
        gen.writePOJO(BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP));
    }

    private DecimalFormat getNewDecimalFormat() {
        final DecimalFormat df = new DecimalFormat("0.000000", dfs);
        df.setRoundingMode(RoundingMode.HALF_UP);
        return df;
    }

    @Override
    public boolean isEmpty(final SerializationContext provider, final List<?> value) {
        return value.isEmpty();
    }
}
