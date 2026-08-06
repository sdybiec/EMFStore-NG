package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryMetamodelTypeQuota;
import com.humanfactor.emf.repository.server.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory per-metamodel-type quota (spec §4.1, §13.2, §14.7): an aggregate budget per
 * metamodel-type key over the reserve/confirm/cancel contract, throwing the type-specific
 * {@link MetamodelTypeQuotaExceededException}. Each type accumulates independently.
 */
class InMemoryMetamodelTypeQuotaTest {

    @Test
    void distinctTypesAccrueIndependently() {
        InMemoryMetamodelTypeQuota quota = InMemoryMetamodelTypeQuota.ofMaxOperations(10);
        quota.reserve("Book", 3).confirm();
        quota.reserve("Author", 4).confirm();

        assertEquals(new QuotaUsage(1, 3), quota.usage("Book"));
        assertEquals(new QuotaUsage(1, 4), quota.usage("Author"));
    }

    @Test
    void anOverBudgetReservationThrowsTheTypedException() {
        InMemoryMetamodelTypeQuota quota = InMemoryMetamodelTypeQuota.ofMaxOperations(5);
        quota.reserve("Book", 4).confirm();

        MetamodelTypeQuotaExceededException ex = assertThrows(MetamodelTypeQuotaExceededException.class,
                () -> quota.reserve("Book", 2));
        assertTrue(ex.getMessage().contains("metamodel type 'Book'"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryMetamodelTypeQuota quota = InMemoryMetamodelTypeQuota.ofMaxOperations(5);
        CommitQuota.Reservation held = quota.reserve("Book", 5);
        assertThrows(MetamodelTypeQuotaExceededException.class, () -> quota.reserve("Book", 1));
        held.cancel();

        quota.reserve("Book", 5).confirm();
        assertEquals(new QuotaUsage(1, 5), quota.usage("Book"));
    }
}
