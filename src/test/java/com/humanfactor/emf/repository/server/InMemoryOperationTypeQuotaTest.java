package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryOperationTypeQuota;
import com.humanfactor.emf.repository.server.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The in-memory per-operation-type quota (spec §4.2, §13.2, §14.7): an aggregate budget per
 * operation-type key over the reserve/confirm/cancel contract, throwing the type-specific
 * {@link OperationTypeQuotaExceededException}. Each type accumulates independently.
 */
class InMemoryOperationTypeQuotaTest {

    @Test
    void distinctTypesAccrueIndependently() {
        InMemoryOperationTypeQuota quota = InMemoryOperationTypeQuota.ofMaxOperations(10);
        quota.reserve("AttributeOperation", 3).confirm();
        quota.reserve("CreateDeleteOperation", 4).confirm();

        assertEquals(new QuotaUsage(1, 3), quota.usage("AttributeOperation"));
        assertEquals(new QuotaUsage(1, 4), quota.usage("CreateDeleteOperation"));
    }

    @Test
    void anOverBudgetReservationThrowsTheTypedException() {
        InMemoryOperationTypeQuota quota = InMemoryOperationTypeQuota.ofMaxOperations(5);
        quota.reserve("CreateDeleteOperation", 4).confirm();

        OperationTypeQuotaExceededException ex = assertThrows(OperationTypeQuotaExceededException.class,
                () -> quota.reserve("CreateDeleteOperation", 2));
        assertTrue(ex.getMessage().contains("operation type 'CreateDeleteOperation'"), ex.getMessage());
    }

    @Test
    void aCancelledReservationRefunds() {
        InMemoryOperationTypeQuota quota = InMemoryOperationTypeQuota.ofMaxOperations(5);
        CommitQuota.Reservation held = quota.reserve("AttributeOperation", 5);
        assertThrows(OperationTypeQuotaExceededException.class, () -> quota.reserve("AttributeOperation", 1));
        held.cancel();

        quota.reserve("AttributeOperation", 5).confirm();
        assertEquals(new QuotaUsage(1, 5), quota.usage("AttributeOperation"));
    }
}
