package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.host.InMemoryKeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.KeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.Logger;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The relocated conflict-policy manager (ADR 0011 phase 2) runs headless over the SDK's persistence + logger seams —
 * no Eclipse preferences, no platform log. Drives policy overrides, the default, and feature-join declarations, and
 * proves they survive across a fresh manager over the same stores (the persistence round-trip).
 */
class ConflictPolicyManagerTest {

    private static ConflictPolicyManager manager(KeyValueStore policies, KeyValueStore joins) {
        return new ConflictPolicyManager(policies, joins, Logger.noop());
    }

    @Test
    void policyOverridesAndDefaultTakeEffect() {
        ConflictPolicyManager m = manager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore());
        assertEquals(ConflictPolicy.ASK, m.defaultPolicy());      // the safe default
        assertEquals(ConflictPolicy.ASK, m.policyFor("proj"));

        m.setDefaultPolicy(ConflictPolicy.KEEP_THEIRS);
        m.setPolicy("proj", ConflictPolicy.KEEP_MINE);
        assertEquals(ConflictPolicy.KEEP_MINE, m.policyFor("proj"));  // override wins
        assertEquals(ConflictPolicy.KEEP_THEIRS, m.policyFor("other")); // else the default

        m.clearOverride("proj");
        assertEquals(ConflictPolicy.KEEP_THEIRS, m.policyFor("proj")); // reverts to the default
    }

    @Test
    void policiesSurviveAFreshManagerOverTheSameStore() {
        KeyValueStore policies = new InMemoryKeyValueStore();
        KeyValueStore joins = new InMemoryKeyValueStore();
        ConflictPolicyManager first = manager(policies, joins);
        first.setDefaultPolicy(ConflictPolicy.LAST_WRITE_WINS);
        first.setPolicy("proj", ConflictPolicy.KEEP_MINE);

        ConflictPolicyManager reopened = manager(policies, joins); // as if restarted, same persisted store
        assertEquals(ConflictPolicy.LAST_WRITE_WINS, reopened.defaultPolicy());
        assertEquals(ConflictPolicy.KEEP_MINE, reopened.policyFor("proj"));
    }

    @Test
    void featureJoinDeclarationsPersistAndRebuild() {
        KeyValueStore policies = new InMemoryKeyValueStore();
        KeyValueStore joins = new InMemoryKeyValueStore();
        ConflictPolicyManager m = manager(policies, joins);
        m.applyFeatureJoinDeclarations(Map.of("priority", RegisterJoin.MAX, "enabled", RegisterJoin.OR));

        assertEquals(RegisterJoin.MAX, m.featureJoinDeclarations().get("priority"));
        assertEquals(RegisterJoin.OR, m.featureJoinDeclarations().get("enabled"));

        ConflictPolicyManager reopened = manager(policies, joins);
        assertEquals(2, reopened.featureJoinDeclarations().size());
        assertEquals(RegisterJoin.MAX, reopened.featureJoinDeclarations().get("priority"));
    }

    @Test
    void rejectsNullSeams() {
        KeyValueStore store = new InMemoryKeyValueStore();
        assertThrows(NullPointerException.class, () -> new ConflictPolicyManager(null, store, Logger.noop()));
        assertThrows(NullPointerException.class, () -> new ConflictPolicyManager(store, null, Logger.noop()));
        assertThrows(NullPointerException.class, () -> new ConflictPolicyManager(store, store, null));
    }

    /**
     * The wiring the Join Diagnostics view depends on: {@code resolve} installs the manager's own misfire listener,
     * so a mis-declared join recorded during a merge lands in {@link ConflictPolicyManager#joinMisfires()} and
     * notifies observers. {@code PolicyMergeTest} proves the misfire reaches a sink and {@code JoinMisfireLogTest}
     * proves the log aggregates; this is the join between them, and the empty→non-empty transition that
     * {@code JoinDiagnosticsAutoReveal} watches.
     */
    @Test
    void aMisfiringDeclaredJoinLandsInTheDiagnosticsLogAndNotifiesObservers() {
        ConflictPolicyManager m = manager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore());
        m.setDefaultPolicy(ConflictPolicy.KEEP_MINE); // an automatic policy, so the merge is not deferred
        // MAX declared on a feature that ends up holding Integer vs String: the join throws at merge time.
        m.applyFeatureJoinDeclarations(Map.of("rank", RegisterJoin.MAX));

        int[] fired = {0};
        m.addMisfireListener(() -> fired[0]++);

        ModelElementId book = ModelElementId.fromString("book");
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(new Decision(
                List.of(new AttributeOperation(book, "rank", 2, 5)),
                List.of(new AttributeOperation(book, "rank", 2, "nine")))), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v2"));

        PolicyMerge.Result result = m.resolve(gateway, "proj", "v1");

        assertTrue(result.isResolved());                          // the misfire degrades, it does not abort
        assertEquals(List.of(MergeChoice.ACCEPT_LOCAL), gateway.choices); // fell back to KEEP_MINE
        assertEquals(1, m.joinMisfires().size(), "the misfire reached the manager's diagnostics log");
        assertEquals("rank", m.joinMisfires().get(0).feature());
        assertTrue(fired[0] >= 1, "observers were notified when the misfire was recorded");
    }

    @Test
    void clearingForgetsARecordedMisfireAndNotifiesObservers() {
        ConflictPolicyManager m = manager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore());
        misfireOnce(m);
        assertFalse(m.joinMisfires().isEmpty(), "precondition: there is something to clear");

        int[] fired = {0};
        AutoCloseable handle = m.addMisfireListener(() -> fired[0]++);
        m.clearJoinMisfires();

        assertTrue(fired[0] >= 1);
        assertTrue(m.joinMisfires().isEmpty(), "the recorded misfire was forgotten");

        // Unsubscribing stops the notifications: a second clear does not reach a closed listener.
        assertDoesNotThrow(handle::close);
        int afterClose = fired[0];
        misfireOnce(m);
        m.clearJoinMisfires();
        assertEquals(afterClose, fired[0], "a closed listener is not notified");
    }

    /** Drives one mis-declared join through {@code resolve} so the manager records a misfire. */
    private static void misfireOnce(ConflictPolicyManager m) {
        m.setDefaultPolicy(ConflictPolicy.KEEP_MINE);
        m.applyFeatureJoinDeclarations(Map.of("rank", RegisterJoin.MAX));
        ModelElementId book = ModelElementId.fromString("book");
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(new Decision(
                List.of(new AttributeOperation(book, "rank", 2, 5)),
                List.of(new AttributeOperation(book, "rank", 2, "nine")))), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v2"));
        m.resolve(gateway, "proj", "v1");
    }
}
