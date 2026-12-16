package fi.livi.digitraffic.tie.service.tms;

import static fi.livi.digitraffic.tie.TestUtils.createLamAsema;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.List;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.transaction.TestTransaction;

import fi.livi.digitraffic.tie.TestUtils;
import fi.livi.digitraffic.tie.dao.tms.TmsStationRepository;
import fi.livi.digitraffic.tie.external.lotju.metadata.lam.LamAsemaVO;
import fi.livi.digitraffic.tie.model.tms.TmsStation;
import fi.livi.digitraffic.tie.service.UpdateStatus;
import fi.livi.digitraffic.tie.service.lotju.AbstractMetadataUpdateMessageHandlerIntegrationTest;
import jakarta.persistence.PersistenceException;

public class TmsStationUpdaterIntegrationTest extends AbstractMetadataUpdateMessageHandlerIntegrationTest {

    private static final long OLD_LOTJU_ID = 1L;
    private static final long NEW_LOTJU_ID = 2L;

    @Autowired
    private TmsStationUpdater tmsStationUpdater;

    @Autowired
    private TmsStationService tmsStationService;

    @Autowired
    private TmsStationRepository tmsStationRepository;

    @AfterEach
    protected void clearDb() {
        TestUtils.truncateTmsData(entityManager);
        TestUtils.commitAndEndTransactionAndStartNew();
    }

    @Test
    public void updateTmsStationsReplacesStationRemovedFromLotjuWithNewStationWithSameNaturalId() {
        final LamAsemaVO oldLam = createLamAsema(OLD_LOTJU_ID);
        assertEquals(UpdateStatus.INSERTED, tmsStationService.updateOrInsertTmsStation(oldLam));
        TestUtils.entityManagerFlushAndClear(entityManager);

        // Old station is removed from Lotju and a new one with the same natural id is added
        final LamAsemaVO newLam = createLamAsema(NEW_LOTJU_ID);
        newLam.setVanhaId(oldLam.getVanhaId());
        when(lotjuTmsStationMetadataClient.getLamAsemas()).thenReturn(List.of(newLam));

        assertTrue(tmsStationUpdater.updateTmsStations());
        TestUtils.entityManagerFlushAndClear(entityManager);

        final TmsStation oldStation = tmsStationRepository.findByLotjuId(OLD_LOTJU_ID);
        final TmsStation newStation = tmsStationRepository.findByLotjuId(NEW_LOTJU_ID);
        assertNotNull(newStation);
        assertEquals(oldStation.getNaturalId(), newStation.getNaturalId());
        assertEquals(oldStation.getRoadStationNaturalId(), newStation.getRoadStationNaturalId());
        assertTrue(oldStation.getRoadStation().isObsolete());
        assertFalse(oldStation.getRoadStation().isPublishable());
        assertTrue(newStation.getRoadStation().isPublishable());

        // Delete message for the already obsolete old station does not change anything
        assertFalse(tmsStationService.updateStationToObsoleteWithLotjuId(OLD_LOTJU_ID));
    }

    @Test
    public void newActiveStationWithSameTmsNumberIsRejected() {
        final LamAsemaVO existingLam = createLamAsema(OLD_LOTJU_ID);
        existingLam.setVanhaId(1001);
        assertEquals(UpdateStatus.INSERTED, tmsStationService.updateOrInsertTmsStation(existingLam));
        TestUtils.entityManagerFlushAndClear(entityManager);

        // Road station number 24001 gives the same TMS number 1001
        final LamAsemaVO conflictingLam = createLamAsema(NEW_LOTJU_ID);
        conflictingLam.setVanhaId(24001);

        final PersistenceException exception = assertThrows(PersistenceException.class, () -> {
            tmsStationService.updateOrInsertTmsStation(conflictingLam);
            entityManager.flush();
        });
        assertTrue(ExceptionUtils.getRootCauseMessage(exception).contains("road_station_tms_number_ui"));

        // The failed insert aborts the transaction, so roll it back before cleanup
        TestTransaction.flagForRollback();
        TestTransaction.end();
        TestTransaction.start();
    }
}
