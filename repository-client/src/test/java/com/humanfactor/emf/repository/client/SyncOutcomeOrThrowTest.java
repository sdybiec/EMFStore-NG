package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The throwing fast path on the sync outcomes (golden-paths note §Option 4). */
class SyncOutcomeOrThrowTest {

    private static final VersionId V = VersionId.of("v1");

    @Test void commitOrThrowReturnsVersionOnHappyOutcomes() {
        assertSame(V, new CommitResult(CommitResult.Status.COMMITTED, V).orThrow());
        assertSame(V, new CommitResult(CommitResult.Status.NOTHING_TO_COMMIT, V).orThrow());
    }

    @Test void commitOrThrowThrowsOnRejected() {
        assertThrows(SyncOutcomeException.class,
                () -> new CommitResult(CommitResult.Status.REJECTED, null).orThrow());
    }

    @Test void commitOrThrowCarriesViolationsOnInvalid() {
        List<Violation> violations = List.of(Violation.element("BLANK", "book-1", "title must not be blank"));
        SyncOutcomeException ex = assertThrows(SyncOutcomeException.class,
                () -> new CommitResult(CommitResult.Status.INVALID, null, violations).orThrow());
        assertEquals(violations, ex.violations());
    }

    @Test void updateOrThrowReturnsVersionElseThrows() {
        assertSame(V, new UpdateResult(UpdateResult.Status.UPDATED, V).orThrow());
        assertSame(V, new UpdateResult(UpdateResult.Status.UP_TO_DATE, V).orThrow());
        assertTrue(assertThrows(SyncOutcomeException.class,
                () -> new UpdateResult(UpdateResult.Status.CONFLICT, V).orThrow()).getMessage().contains("conflict"));
    }

    @Test void syncOrThrowReturnsVersionElseThrows() {
        assertSame(V, new SyncResult(SyncResult.Status.SYNCED, V).orThrow());
        assertThrows(SyncOutcomeException.class,
                () -> new SyncResult(SyncResult.Status.CONFLICT, V).orThrow());
    }
}
