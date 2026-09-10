package com.humanfactor.emf.repository.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.client.SyncLeaseExpiredException;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * One vocabulary for a refusal, whichever shape it arrived in.
 *
 * <p>The pairs below are the point: the <em>same</em> condition reaches a caller as a thrown
 * {@link LockUnavailableException} from {@code acquireLock} and as a returned {@code REJECTED}
 * {@link CommitResult} from {@code commit}, and an application that wants to say "someone else is saving" should
 * not have to know which verb produces which.
 */
class SyncRefusalTest {

    private static CommitResult rejected(CommitRejectedException.Reason reason) {
        return new CommitResult(CommitResult.Status.REJECTED, null, List.of(), reason);
    }

    /** A held lock reads the same whether it was thrown at acquire or returned from a commit. */
    @Test
    void aHeldLockClassifiesTheSameFromEitherShape() {
        SyncRefusal thrown = SyncRefusal.of(new LockUnavailableException("p", "bob", 28_000)).orElseThrow();
        SyncRefusal returned = SyncRefusal.of(rejected(CommitRejectedException.Reason.LOCKED)).orElseThrow();

        assertEquals(SyncRefusal.Kind.LOCKED, thrown.kind());
        assertEquals(SyncRefusal.Kind.LOCKED, returned.kind(),
                "the same condition must not read as two different kinds depending on which verb refused it — "
                        + "that split is the reason this type exists");
        assertTrue(thrown.clearsOnItsOwn(), "a held lock is the one refusal that waiting alone can clear");
    }

    /**
     * The acquire-side shape carries the remaining lease; the commit-side one does not, and says so.
     *
     * <p>Asserted rather than papered over, because the honest answer to "how long might this last" differs by
     * path, and a caller that plans around a ceiling must be able to tell "28 seconds" from "no idea".
     */
    @Test
    void onlyTheShapeThatKnowsTheLeaseReportsOne() {
        assertEquals(Optional.of(Duration.ofMillis(28_000)),
                SyncRefusal.of(new LockUnavailableException("p", "bob", 28_000)).orElseThrow().retryAfter());
        assertEquals(Optional.empty(),
                SyncRefusal.of(rejected(CommitRejectedException.Reason.LOCKED)).orElseThrow().retryAfter(),
                "a commit-side refusal does not carry a lease, and must report that rather than inventing one");
    }

    /** A stale base and a lost lease are different kinds, because they need different work redone. */
    @Test
    void staleBaseAndLostLeaseAreNotTheSameKind() {
        assertEquals(SyncRefusal.Kind.STALE_BASE,
                SyncRefusal.of(rejected(CommitRejectedException.Reason.STALE_BASE)).orElseThrow().kind());

        SyncRefusal lost = SyncRefusal.of(
                new SyncLeaseExpiredException("p", Duration.ofMillis(600), null)).orElseThrow();
        assertEquals(SyncRefusal.Kind.LEASE_EXPIRED, lost.kind(),
                "a lost lease needs the whole sync redone — the merge was computed against a project this client "
                        + "no longer owned — while a stale base only needs an update and a resend");
        assertFalse(lost.clearsOnItsOwn(), "waiting does not give a lost lease back");
        assertTrue(lost.detail().contains("600"), "the overrun is what sizes the lease: " + lost.detail());
    }

    /** A failed conformance gate carries what to fix, and is not contention. */
    @Test
    void anInvalidCommitCarriesItsViolations() {
        Violation v = Violation.element("TITLE_REQUIRED", "doc-1", "a title is required");
        SyncRefusal refusal = SyncRefusal.of(
                new CommitResult(CommitResult.Status.INVALID, null, List.of(v), null)).orElseThrow();

        assertEquals(SyncRefusal.Kind.INVALID, refusal.kind());
        assertEquals(List.of(v), refusal.violations(), "the caller needs what to repair, not just that it failed");
        assertFalse(refusal.clearsOnItsOwn(), "no amount of waiting makes a non-conformant model conform");
    }

    /**
     * Outcomes that are not refusals stay empty — including the ones it would be tempting to absorb.
     *
     * <p>{@code NOTHING_TO_COMMIT} is the server agreeing there was nothing to do, and a transport fault is an
     * outage. Folding either into a contention story is exactly the mislabelling this whole area has been about:
     * a datastore that has stopped answering must not reach a user as "someone else is saving".
     */
    @Test
    void whatIsNotARefusalIsNotClassifiedAsOne() {
        assertEquals(Optional.empty(),
                SyncRefusal.of(new CommitResult(CommitResult.Status.COMMITTED, VersionId.of("v2"))));
        assertEquals(Optional.empty(),
                SyncRefusal.of(new CommitResult(CommitResult.Status.NOTHING_TO_COMMIT, VersionId.of("v1"))),
                "nothing to commit is agreement, not refusal");
        assertEquals(Optional.empty(),
                SyncRefusal.of(new TransportException("server error 500: jdbc commit coordinator failed")),
                "an outage must propagate as an outage — reporting it as contention sends a retry loop at a "
                        + "database that is not answering");
    }
}
