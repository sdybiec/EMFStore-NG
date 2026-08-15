package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Tier-A {@link JoinMergePolicy}: converge register features by a {@link JoinSemilattice}, delegate everything else. */
class JoinMergePolicyTest {

    private final ModelElementId book = ModelElementId.fromString("book");

    private static final HeadlessMergePolicy FAIL =
            d -> fail("fallback must not be consulted for a joinable register decision");

    private AttributeOperation set(String feature, Object oldV, Object newV) {
        return new AttributeOperation(book, feature, oldV, newV);
    }

    private Decision decision(AbstractOperation local, AbstractOperation incoming) {
        return new Decision(List.of(local), List.of(incoming));
    }

    // --- the semilattice laws, over sampled values --------------------------------------------------------------

    @Test
    void maxObeysTheSemilatticeLaws() {
        JoinSemilattice<Integer> max = JoinSemilattices.<Integer>max();
        for (int a = -3; a <= 3; a++) {
            for (int b = -3; b <= 3; b++) {
                assertEquals(max.join(a, b), max.join(b, a), "commutative");
                assertEquals(a == b ? a : Math.max(a, b), max.join(a, b));
                for (int c = -3; c <= 3; c++) {
                    assertEquals(max.join(a, max.join(b, c)), max.join(max.join(a, b), c), "associative");
                }
            }
            assertEquals(a, max.join(a, a), "idempotent");
        }
    }

    @Test
    void booleanOrObeysTheSemilatticeLaws() {
        JoinSemilattice<Boolean> or = JoinSemilattices.booleanOr();
        for (boolean a : new boolean[] {false, true}) {
            for (boolean b : new boolean[] {false, true}) {
                assertEquals(or.join(a, b), or.join(b, a), "commutative");
                assertEquals(a || b, or.join(a, b));
            }
            assertEquals(a, or.join(a, a), "idempotent");
        }
    }

    // --- the policy resolves a register decision by the join (no fallback) --------------------------------------

    @Test
    void resolvesaMaxRegisterByTakingTheGreaterSide() {
        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        JoinMergePolicy policy = new JoinMergePolicy(joins, FAIL);

        // max(5, 9) == 9 == incoming
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(decision(set("rank", 2, 5), set("rank", 2, 9))));
        // max(9, 5) == 9 == local
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy.decide(decision(set("rank", 2, 9), set("rank", 2, 5))));
    }

    @Test
    void resolvesaBooleanOrRegister() {
        FeatureJoins joins = FeatureJoins.builder().join("done", JoinSemilattices.booleanOr()).build();
        JoinMergePolicy policy = new JoinMergePolicy(joins, FAIL);

        // true wins over false, regardless of which side holds it
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy.decide(decision(set("done", false, true), set("done", false, false))));
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(decision(set("done", false, false), set("done", false, true))));
    }

    // --- the policy delegates everything it cannot resolve exactly ----------------------------------------------

    @Test
    void delegatesaNonJoinableFeature() {
        boolean[] seen = {false};
        HeadlessMergePolicy fallback = d -> {
            seen[0] = true;
            return MergeChoice.ACCEPT_LOCAL;
        };
        JoinMergePolicy policy = new JoinMergePolicy(FeatureJoins.none(), fallback);

        assertEquals(MergeChoice.ACCEPT_LOCAL, policy.decide(decision(set("title", "a", "b"), set("title", "a", "c"))));
        assertEquals(true, seen[0]);
    }

    @Test
    void delegatesaMultiOperationDecision() {
        // Two local ops in the cluster — not a clean 1:1 register write, so the join cannot claim it.
        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        HeadlessMergePolicy fallback = d -> MergeChoice.ACCEPT_INCOMING;
        JoinMergePolicy policy = new JoinMergePolicy(joins, fallback);

        Decision multi = new Decision(List.of(set("rank", 2, 5), set("other", null, "x")), List.of(set("rank", 2, 9)));
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(multi));
    }

    @Test
    void delegatesWhenTheJoinIsaThirdValue() {
        // A (deliberately non-selecting) join: its result is neither operand, so Tier A cannot express it → delegate.
        JoinSemilattice<Object> synthesizing = (a, b) -> "MERGED";
        FeatureJoins joins = FeatureJoins.builder().join("tags", synthesizing).build();
        HeadlessMergePolicy fallback = d -> MergeChoice.ACCEPT_INCOMING;
        JoinMergePolicy policy = new JoinMergePolicy(joins, fallback);

        assertEquals(MergeChoice.ACCEPT_INCOMING, policy.decide(decision(set("tags", "a", "x"), set("tags", "a", "y"))));
    }

    @Test
    void delegatesWhenTheJoinThrowsOnIncomparableValues() {
        // A max register declared on a feature that ends up holding mutually-incomparable values (Integer vs String):
        // the natural-order compare throws, and the policy must delegate — never let it abort the merge.
        JoinSemilattice<Object> naturalMax = (a, b) -> ((Comparable<Object>) a).compareTo(b) >= 0 ? a : b;
        FeatureJoins joins = FeatureJoins.builder().join("rank", naturalMax).build();
        boolean[] seen = {false};
        HeadlessMergePolicy fallback = d -> {
            seen[0] = true;
            return MergeChoice.ACCEPT_LOCAL;
        };
        JoinMergePolicy policy = new JoinMergePolicy(joins, fallback);

        MergeChoice choice = policy.decide(decision(set("rank", 2, 5), set("rank", 2, "nine"))); // Integer vs String
        assertEquals(MergeChoice.ACCEPT_LOCAL, choice);
        assertEquals(true, seen[0], "the merge must fall through to the fallback, not throw");
    }

    @Test
    void aMisfiringJoinIsSurfacedToTheListenerAndStillDelegates() {
        JoinSemilattice<Object> naturalMax = (a, b) -> ((Comparable<Object>) a).compareTo(b) >= 0 ? a : b;
        FeatureJoins joins = FeatureJoins.builder().join("rank", naturalMax).build();
        Object[] misfire = new Object[4];
        JoinMergePolicy.MisfireListener listener =
                (feature, localValue, incomingValue, cause) -> {
                    misfire[0] = feature;
                    misfire[1] = localValue;
                    misfire[2] = incomingValue;
                    misfire[3] = cause;
                };
        JoinMergePolicy policy = new JoinMergePolicy(joins, d -> MergeChoice.ACCEPT_INCOMING, listener);

        MergeChoice choice = policy.decide(decision(set("rank", 2, 5), set("rank", 2, "nine")));

        assertEquals(MergeChoice.ACCEPT_INCOMING, choice, "still delegated safely");
        assertEquals("rank", misfire[0], "the offending feature is reported");
        assertEquals(5, misfire[1]);
        assertEquals("nine", misfire[2]);
        assertTrue(misfire[3] instanceof ClassCastException, "the cause is the join's own exception");
    }

    @Test
    void delegatesWhenaSideClearsTheValue() {
        // A null newValue is a clear, not a register write — a join needs two values, so delegate.
        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        boolean[] seen = {false};
        HeadlessMergePolicy fallback = d -> {
            seen[0] = true;
            return MergeChoice.ACCEPT_LOCAL;
        };
        JoinMergePolicy policy = new JoinMergePolicy(joins, fallback);

        policy.decide(decision(set("rank", 2, null), set("rank", 2, 9)));
        assertEquals(true, seen[0]);
    }

    // --- end to end through the Merger: the register converges, no decision reaches the user --------------------

    @Test
    void twoConcurrentWritesToaMaxFeatureConvergeThroughTheMerger() {
        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        JoinMergePolicy policy = new JoinMergePolicy(joins, FAIL); // fallback must never run

        InMemoryProject ws = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("rank", 2);
        ws.addElement(b);

        List<AbstractOperation> local = List.of(set("rank", 2, 5));
        List<AbstractOperation> incoming = List.of(set("rank", 2, 9));
        local.get(0).apply(ws); // workspace = base + local (rank == 5)

        MergeResult r = new Merger().merge(ws, local, incoming, policy);

        assertTrue(r.isMerged(), "the merge completed (no abort)");
        assertEquals(9, ws.element(book).getAttribute("rank"), "converged to max(5, 9) with no prompt");
        assertEquals(1, r.decisions().size(), "the write collision was a hard decision the policy resolved");
    }
}
