package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.host.InMemoryKeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.KeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.Logger;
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

    @Test
    void misfireListenerFiresAndClears() {
        ConflictPolicyManager m = manager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore());
        int[] fired = {0};
        AutoCloseable handle = m.addMisfireListener(() -> fired[0]++);
        m.clearJoinMisfires(); // notifies observers
        assertTrue(fired[0] >= 1);
        assertTrue(m.joinMisfires().isEmpty());
    }
}
