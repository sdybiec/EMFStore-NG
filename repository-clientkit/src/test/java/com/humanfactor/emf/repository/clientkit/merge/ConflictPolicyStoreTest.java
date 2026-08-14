package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.merge.MergeChoice;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConflictPolicyStoreTest {

    @Test
    void aProjectWithNoOverrideInheritsTheDefault() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        assertEquals(ConflictPolicy.ASK, store.defaultPolicy());
        assertEquals(ConflictPolicy.ASK, store.policyFor("P"));
        assertFalse(store.hasOverride("P"));
    }

    @Test
    void anOverrideWinsOverTheDefault() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        store.setPolicy("P", ConflictPolicy.KEEP_MINE);
        assertTrue(store.hasOverride("P"));
        assertEquals(ConflictPolicy.KEEP_MINE, store.policyFor("P"));
        assertEquals(ConflictPolicy.ASK, store.policyFor("Q")); // unaffected
    }

    @Test
    void setPolicyFiresOnlyWhenTheEffectivePolicyChanges() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        List<Map.Entry<String, ConflictPolicy>> fired = new ArrayList<>();
        store.addListener((id, policy) -> fired.add(Map.entry(String.valueOf(id), policy)));

        store.setPolicy("P", ConflictPolicy.KEEP_THEIRS); // ASK -> KEEP_THEIRS: change
        store.setPolicy("P", ConflictPolicy.KEEP_THEIRS); // no-op: same value

        assertEquals(1, fired.size());
        assertEquals(Map.entry("P", ConflictPolicy.KEEP_THEIRS), fired.get(0));
    }

    @Test
    void clearingAnOverrideRevertsToTheDefaultAndFires() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        List<ConflictPolicy> fired = new ArrayList<>();
        store.setPolicy("P", ConflictPolicy.KEEP_MINE);
        store.addListener((id, policy) -> fired.add(policy));

        store.clearOverride("P");

        assertFalse(store.hasOverride("P"));
        assertEquals(ConflictPolicy.ASK, store.policyFor("P"));
        assertEquals(List.of(ConflictPolicy.ASK), fired); // reverted to the default
    }

    @Test
    void clearingANonOverrideDoesNotFire() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        List<ConflictPolicy> fired = new ArrayList<>();
        store.addListener((id, policy) -> fired.add(policy));

        store.clearOverride("never-set");

        assertTrue(fired.isEmpty());
    }

    @Test
    void changingTheDefaultFiresOnceWithANullProject() {
        ConflictPolicyStore store = new ConflictPolicyStore();
        List<String> fired = new ArrayList<>();
        store.addListener((id, policy) -> fired.add(id == null ? "<default>" : id));

        store.setDefaultPolicy(ConflictPolicy.LAST_WRITE_WINS);
        store.setDefaultPolicy(ConflictPolicy.LAST_WRITE_WINS); // no-op

        assertEquals(List.of("<default>"), fired);
        assertEquals(ConflictPolicy.LAST_WRITE_WINS, store.policyFor("any-inheriting-project"));
    }

    @Test
    void overridesSnapshotExcludesTheDefault() {
        ConflictPolicyStore store = new ConflictPolicyStore(ConflictPolicy.KEEP_MINE);
        store.setPolicy("P", ConflictPolicy.KEEP_THEIRS);
        assertEquals(Map.of("P", ConflictPolicy.KEEP_THEIRS), store.overrides());
    }

    @Test
    void aClosedListenerStopsReceivingEvents() throws Exception {
        ConflictPolicyStore store = new ConflictPolicyStore();
        List<ConflictPolicy> fired = new ArrayList<>();
        AutoCloseable handle = store.addListener((id, policy) -> fired.add(policy));

        store.setPolicy("P", ConflictPolicy.KEEP_MINE);
        handle.close();
        store.setPolicy("P", ConflictPolicy.KEEP_THEIRS);

        assertEquals(List.of(ConflictPolicy.KEEP_MINE), fired);
    }

    @Test
    void everyAutomaticPolicyMapsToAFixedChoiceAndAskDoesNot() {
        assertFalse(ConflictPolicy.ASK.isAutomatic());
        assertTrue(ConflictPolicy.ASK.automaticChoice().isEmpty());
        assertTrue(ConflictPolicy.ASK.automaticPrompt().isEmpty());

        assertSame(MergeChoice.ACCEPT_LOCAL, ConflictPolicy.KEEP_MINE.automaticChoice().orElseThrow());
        assertSame(MergeChoice.ACCEPT_INCOMING, ConflictPolicy.KEEP_THEIRS.automaticChoice().orElseThrow());
        // Side-preference LWW keeps the local (reconnecting) side — the honest partial until ops carry timestamps.
        assertSame(MergeChoice.ACCEPT_LOCAL, ConflictPolicy.LAST_WRITE_WINS.automaticChoice().orElseThrow());

        for (ConflictPolicy policy : List.of(ConflictPolicy.KEEP_MINE, ConflictPolicy.KEEP_THEIRS,
                ConflictPolicy.LAST_WRITE_WINS)) {
            assertTrue(policy.isAutomatic());
            // The prompt answers every decision with the policy's fixed choice.
            MergeChoice viaPrompt = policy.automaticPrompt().orElseThrow()
                    .choose(MergeOps.decision("a", "b"));
            assertSame(policy.automaticChoice().orElseThrow(), viaPrompt);
        }
    }
}
