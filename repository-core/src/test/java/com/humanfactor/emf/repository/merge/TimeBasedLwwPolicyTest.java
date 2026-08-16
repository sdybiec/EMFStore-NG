package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Tier-B {@link TimeBasedLwwPolicy}: converge a declared last-writer-wins register by commit time, delegate the rest. */
class TimeBasedLwwPolicyTest {

    private final ModelElementId doc = ModelElementId.fromString("doc");
    private static final Instant EARLY = Instant.parse("2026-08-16T10:00:00Z");
    private static final Instant LATE = Instant.parse("2026-08-16T12:00:00Z");

    private static final HeadlessMergePolicy FAIL =
            d -> fail("fallback must not be consulted for a resolvable LWW register decision");

    private AttributeOperation set(String feature, Object oldV, Object newV) {
        return new AttributeOperation(doc, feature, oldV, newV);
    }

    private Decision register(Object localValue, Object incomingValue, Instant localTime, Instant incomingTime) {
        return new Decision(List.of(set("status", "draft", localValue)),
                List.of(set("status", "draft", incomingValue)), localTime, incomingTime);
    }

    private TimeBasedLwwPolicy policy(HeadlessMergePolicy fallback) {
        return new TimeBasedLwwPolicy(LwwFeatures.builder().feature("status").build(), fallback);
    }

    @Test
    void keepsTheLaterWriterByCommitTime() {
        // incoming committed later -> keep incoming
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy(FAIL).decide(register("A", "B", EARLY, LATE)));
        // local committed later -> keep local
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy(FAIL).decide(register("A", "B", LATE, EARLY)));
    }

    @Test
    void equalTimestampsBreakToTheConfiguredSide() {
        LwwFeatures lww = LwwFeatures.builder().feature("status").build();
        Decision tie = register("A", "B", EARLY, EARLY);

        assertEquals(MergeChoice.ACCEPT_INCOMING, new TimeBasedLwwPolicy(lww, FAIL).decide(tie)); // default
        assertEquals(MergeChoice.ACCEPT_LOCAL, new TimeBasedLwwPolicy(
                lww, FAIL, TimeBasedLwwPolicy.Tiebreak.PREFER_LOCAL, TimeBasedLwwPolicy.UnavailableListener.NONE)
                .decide(tie));
    }

    @Test
    void delegatesaFeatureThatIsNotLastWriterWins() {
        boolean[] seen = {false};
        HeadlessMergePolicy fallback = d -> {
            seen[0] = true;
            return MergeChoice.ACCEPT_LOCAL;
        };
        // "title" is not declared LWW, so even with timestamps present the policy delegates.
        Decision other = new Decision(List.of(set("title", "a", "b")), List.of(set("title", "a", "c")), EARLY, LATE);
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy(fallback).decide(other));
        assertTrue(seen[0]);
    }

    @Test
    void reportsAndDelegatesWhenCommitMetadataIsMissing() {
        String[] reported = {null};
        TimeBasedLwwPolicy.UnavailableListener listener = feature -> reported[0] = feature;
        HeadlessMergePolicy fallback = d -> MergeChoice.ACCEPT_LOCAL;
        TimeBasedLwwPolicy policy = new TimeBasedLwwPolicy(
                LwwFeatures.builder().feature("status").build(), fallback,
                TimeBasedLwwPolicy.Tiebreak.PREFER_INCOMING, listener);

        // a declared-LWW register, but the decision carries no commit times (nulls).
        Decision noTimes = new Decision(List.of(set("status", "draft", "A")), List.of(set("status", "draft", "B")));
        assertEquals(MergeChoice.ACCEPT_LOCAL, policy.decide(noTimes), "delegated safely");
        assertEquals("status", reported[0], "the inert LWW declaration is surfaced");
    }

    @Test
    void delegatesaMultiOperationDecision() {
        Decision multi = new Decision(
                List.of(set("status", "draft", "A"), set("other", null, "x")),
                List.of(set("status", "draft", "B")), EARLY, LATE);
        assertEquals(MergeChoice.ACCEPT_INCOMING, policy(d -> MergeChoice.ACCEPT_INCOMING).decide(multi));
    }

    // --- end to end through the Merger, and composed with Tier A ------------------------------------------------

    @Test
    void theLaterWriterWinsThroughTheMerger() {
        TimeBasedLwwPolicy policy = policy(FAIL); // fallback must never run

        InMemoryProject ws = new InMemoryProject();
        ModelElement d = ModelElement.create(doc, "Doc");
        d.setAttribute("status", "draft");
        ws.addElement(d);

        List<AbstractOperation> local = List.of(set("status", "draft", "mine"));
        List<AbstractOperation> incoming = List.of(set("status", "draft", "theirs"));
        local.get(0).apply(ws); // workspace = base + local (status == "mine")

        // incoming committed LATE, local edited EARLY -> incoming is the later writer -> keep "theirs".
        MergeResult r = new Merger().merge(ws, local, incoming, policy, EARLY, LATE);

        assertTrue(r.isMerged());
        assertEquals("theirs", ws.element(doc).getAttribute("status"), "converged to the later writer, no prompt");
        assertEquals(1, r.decisions().size());
    }

    @Test
    void tierAThenTierBCompose() {
        // rank is a Tier-A max join; status is a Tier-B LWW feature; the two policies chain.
        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        LwwFeatures lww = LwwFeatures.builder().feature("status").build();
        HeadlessMergePolicy chain = new JoinMergePolicy(joins, new TimeBasedLwwPolicy(lww, FAIL));

        // Tier A resolves the max register without reaching Tier B or the fallback.
        assertEquals(MergeChoice.ACCEPT_INCOMING,
                chain.decide(new Decision(List.of(set("rank", 2, 5)), List.of(set("rank", 2, 9)), LATE, EARLY)));
        // Tier B resolves the LWW register (Tier A delegates it — no join declared for "status").
        assertEquals(MergeChoice.ACCEPT_INCOMING,
                chain.decide(register("A", "B", EARLY, LATE)));
    }
}
