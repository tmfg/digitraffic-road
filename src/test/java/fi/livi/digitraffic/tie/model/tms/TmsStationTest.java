package fi.livi.digitraffic.tie.model.tms;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import fi.livi.digitraffic.tie.TestUtils;

public class TmsStationTest {

    @Test
    public void makeObsoleteSetsRoadStationObsoleteOnlyOnce() {
        final TmsStation station = TestUtils.generateDummyTmsStation();

        assertTrue(station.makeObsolete());
        assertNotNull(station.getRoadStation().getObsoleteDate());
        assertFalse(station.makeObsolete());
    }

    @Test
    public void makeObsoleteWithNullRoadStationDoesNotFail() {
        final TmsStation station = new TmsStation();

        assertFalse(station.makeObsolete());
    }
}
