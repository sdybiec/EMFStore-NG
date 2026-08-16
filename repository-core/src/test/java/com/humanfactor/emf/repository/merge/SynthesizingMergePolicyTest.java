package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** Tier-C {@link SynthesizingMergePolicy}: merge concurrent register writes into a third value by a CRDT join. */
class SynthesizingMergePolicyTest {

    private final ModelElementId doc = ModelElementId.fromString("doc");

    private static final HeadlessMergePolicy FAIL =
            d -> fail("fallback must not be consulted for a synthesizable register decision");

    /** An OR-set-style union over comma-separated tag sets — commutative/associative/idempotent, so a lawful join. */
    private static final JoinSemilattice<Object> TAG_UNION = (a, b) -> {
        TreeSet<String> union = new TreeSet<>();
        for (String s : ((String) a).split(",")) {
            union.add(s);
        }
        for (String s : ((String) b).split(",")) {
            union.add(s);
        }
        return String.join(",", union);
    };

    private AttributeOperation set(String feature, Object oldV, Object newV) {
        return new AttributeOperation(doc, feature, oldV, newV);
    }

    private Decision register(String feature, Object localValue, Object incomingValue) {
        return new Decision(List.of(set(feature, "seed", localValue)), List.of(set(feature, "seed", incomingValue)));
    }

    private SynthesizingMergePolicy policy(HeadlessMergePolicy fallback) {
        FeatureJoins joins = FeatureJoins.builder().join("tags", TAG_UNION).build();
        return new SynthesizingMergePolicy(joins, fallback);
    }

    @Test
    void synthesizesTheJoinWhenItIsaThirdValue() {
        MergeResolution resolution = policy(FAIL).resolve(register("tags", "a,b", "b,c"));

        assertTrue(resolution.isSynthesized(), "union(a,b ; b,c) = a,b,c is neither side -> synthesized");
        assertEquals(MergeChoice.ACCEPT_INCOMING, resolution.choice(), "the local side is rejected");
        AttributeOperation synth = (AttributeOperation) resolution.synthesizedOperations().get(0);
        assertEquals("tags", synth.featureName());
        assertEquals("b,c", synth.oldValue(), "it moves the incoming value...");
        assertEquals("a,b,c", synth.newValue(), "...to the union");
    }

    @Test
    void delegatesWhenTheJoinSelectsaSide() {
        // union(a,b ; a) = a,b == local -> a side-selecting outcome is Tier A's job, not synthesis.
        boolean[] seen = {false};
        HeadlessMergePolicy fallback = d -> {
            seen[0] = true;
            return MergeChoice.ACCEPT_LOCAL;
        };
        MergeResolution resolution = policy(fallback).resolve(register("tags", "a,b", "a"));

        assertFalse(resolution.isSynthesized());
        assertEquals(MergeChoice.ACCEPT_LOCAL, resolution.choice());
        assertTrue(seen[0], "delegated to the fallback");
    }

    @Test
    void delegatesaNonJoinFeatureAndaMultiOperationDecision() {
        HeadlessMergePolicy fallback = d -> MergeChoice.ACCEPT_LOCAL;
        // "title" has no declared join.
        assertFalse(policy(fallback).resolve(register("title", "a", "b")).isSynthesized());
        // two local ops -> not a clean register.
        Decision multi = new Decision(List.of(set("tags", "seed", "a,b"), set("x", null, "1")),
                List.of(set("tags", "seed", "b,c")));
        assertFalse(policy(fallback).resolve(multi).isSynthesized());
    }

    @Test
    void aMisfiringJoinIsSurfacedAndDelegated() {
        JoinSemilattice<Object> badUnion = (a, b) -> ((String) a).length() + ((String) b); // ClassCastException on non-String
        FeatureJoins joins = FeatureJoins.builder().join("tags", badUnion).build();
        Object[] misfire = new Object[4];
        JoinMergePolicy.MisfireListener listener = (feature, lv, iv, cause) -> {
            misfire[0] = feature;
            misfire[3] = cause;
        };
        SynthesizingMergePolicy policy = new SynthesizingMergePolicy(joins, d -> MergeChoice.ACCEPT_INCOMING, listener);

        MergeResolution resolution = policy.resolve(
                new Decision(List.of(set("tags", "seed", 5)), List.of(set("tags", "seed", "x"))));
        assertFalse(resolution.isSynthesized(), "the throwing join delegates, never aborts");
        assertEquals("tags", misfire[0]);
        assertTrue(misfire[3] instanceof ClassCastException);
    }

    // --- end to end through the Merger ----------------------------------------------------------------------------

    @Test
    void twoConcurrentWritesConvergeToTheUnionThroughTheMerger() {
        SynthesizingMergePolicy policy = policy(FAIL);

        InMemoryProject ws = new InMemoryProject();
        ModelElement d = ModelElement.create(doc, "Doc");
        d.setAttribute("tags", "a");
        ws.addElement(d);

        List<AbstractOperation> local = List.of(set("tags", "a", "a,b"));
        List<AbstractOperation> incoming = List.of(set("tags", "a", "a,c"));
        local.get(0).apply(ws); // workspace = base + local (tags == "a,b")

        MergeResult r = new Merger().merge(ws, local, incoming, policy);

        assertTrue(r.isMerged());
        assertEquals("a,b,c", ws.element(doc).getAttribute("tags"), "converged to union(a,b ; a,c) with no prompt");
        assertEquals(1, r.mergedPending().size(), "the synthesized merge op is the new pending delta");
        assertTrue(r.mergedPending().get(0) instanceof AttributeOperation);
    }

    @Test
    void tierAThenCComposeOverTheSameRegistry() {
        // "rank" selects a side (max); "tags" synthesizes (union). Both declared in one FeatureJoins.
        FeatureJoins joins = FeatureJoins.builder()
                .join("rank", JoinSemilattices.<Integer>max())
                .join("tags", TAG_UNION)
                .build();
        HeadlessMergePolicy chain = new JoinMergePolicy(joins, new SynthesizingMergePolicy(joins, FAIL));

        // Tier A resolves the max register (a side), reaching neither Tier C nor the fallback.
        assertEquals(MergeChoice.ACCEPT_INCOMING, chain.decide(register("rank", 5, 9)));
        // Tier C synthesizes the union register (Tier A delegates a third value).
        MergeResolution tagsResolution = chain.resolve(register("tags", "a,b", "b,c"));
        assertTrue(tagsResolution.isSynthesized());
        assertEquals("a,b,c", ((AttributeOperation) tagsResolution.synthesizedOperations().get(0)).newValue());
    }
}
