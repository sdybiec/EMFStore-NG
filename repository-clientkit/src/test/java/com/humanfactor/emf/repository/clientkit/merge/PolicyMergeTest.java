package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.humanfactor.emf.repository.merge.JoinMergePolicy;
import com.humanfactor.emf.repository.merge.JoinSemilattice;
import com.humanfactor.emf.repository.merge.JoinSemilattices;
import com.humanfactor.emf.repository.merge.MergeAuditEvent;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import org.junit.jupiter.api.Test;

class PolicyMergeTest {

    @Test
    void askDefersAndRecordsNothing() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(MergeOps.decision("a", "b")), List.of());
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit).resolve(gateway, ConflictPolicy.ASK, "v1");

        assertTrue(result.isDeferred());
        assertNull(result.update());
        assertNull(result.audit());
        assertFalse(gateway.resolved); // the wizard, not us, would resolve it
        assertTrue(audit.events().isEmpty());
    }

    @Test
    void keepMineResolvesAcceptLocalOnEveryDecisionAndRecordsIt() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(
                List.of(MergeOps.decision("localA", "theirA"), MergeOps.decision("localB", "theirB")), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v9"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit, () -> 1_000L)
                .resolve(gateway, ConflictPolicy.KEEP_MINE, "v7");

        assertTrue(result.isResolved());
        assertEquals(List.of(MergeChoice.ACCEPT_LOCAL, MergeChoice.ACCEPT_LOCAL), gateway.choices);

        assertEquals(1, audit.events().size());
        MergeAuditEvent event = audit.events().get(0);
        assertEquals("merged", event.outcome());
        assertEquals(1_000L, event.timestamp());
        assertEquals("v7", event.fromVersion());
        assertEquals("v9", event.toVersion());
        assertEquals(2, event.conflicts().size());
        MergeAuditEvent.ConflictRecord first = event.conflicts().get(0);
        assertEquals(List.of("localA"), first.localElements());
        assertEquals(List.of("theirA"), first.incomingElements());
        assertEquals("ACCEPT_LOCAL", first.choice());
    }

    @Test
    void aJoinMergedRegisterConvergesByJoinAheadOfTheFixedPolicySide() {
        // KEEP_MINE would take local on every decision. But a max-register feature converges to the greater side —
        // overriding the policy where the join applies — while a non-joinable decision still follows KEEP_MINE.
        ModelElementId book = ModelElementId.fromString("book");
        Decision register = new Decision(
                List.of(new AttributeOperation(book, "rank", 2, 5)),
                List.of(new AttributeOperation(book, "rank", 2, 9))); // max(5, 9) == 9 == incoming
        Decision plain = MergeOps.decision("mineX", "theirX");        // Leaf ops — not joinable → policy side (local)

        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(register, plain), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v9"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        FeatureJoins joins = FeatureJoins.builder().join("rank", JoinSemilattices.<Integer>max()).build();
        PolicyMerge.Result result = new PolicyMerge(audit, joins, () -> 1L)
                .resolve(gateway, ConflictPolicy.KEEP_MINE, "v7");

        assertTrue(result.isResolved());
        // The register took the greater (incoming) side; the plain decision followed KEEP_MINE (local).
        assertEquals(List.of(MergeChoice.ACCEPT_INCOMING, MergeChoice.ACCEPT_LOCAL), gateway.choices);
        // ...and the audit records the side each decision actually kept — the join override captured truthfully.
        assertEquals("ACCEPT_INCOMING", audit.events().get(0).conflicts().get(0).choice());
        assertEquals("ACCEPT_LOCAL", audit.events().get(0).conflicts().get(1).choice());
    }

    @Test
    void aMisfiringDeclaredJoinIsSurfacedAndTheConflictStillResolves() {
        // A max join declared on a feature that ends up holding Integer vs String: the join throws, the misfire is
        // reported to the diagnostic sink, and the conflict falls back to the policy (KEEP_MINE) — no abort.
        ModelElementId book = ModelElementId.fromString("book");
        Decision incompatible = new Decision(
                List.of(new AttributeOperation(book, "rank", 2, 5)),
                List.of(new AttributeOperation(book, "rank", 2, "nine")));
        JoinSemilattice<Object> naturalMax = (a, b) -> ((Comparable<Object>) a).compareTo(b) >= 0 ? a : b;

        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(incompatible), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v2"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        String[] reported = {null};
        JoinMergePolicy.MisfireListener sink = (feature, l, i, cause) -> reported[0] = feature;
        FeatureJoins joins = FeatureJoins.builder().join("rank", naturalMax).build();

        PolicyMerge.Result result = new PolicyMerge(audit, joins, sink).resolve(gateway, ConflictPolicy.KEEP_MINE, "v1");

        assertTrue(result.isResolved());
        assertEquals(List.of(MergeChoice.ACCEPT_LOCAL), gateway.choices); // fell back to KEEP_MINE
        assertEquals("rank", reported[0], "the misfire was surfaced to the diagnostic sink");
    }

    @Test
    void keepTheirsResolvesAcceptIncoming() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(MergeOps.decision("mine", "theirs")), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v2"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit).resolve(gateway, ConflictPolicy.KEEP_THEIRS, "v1");

        assertTrue(result.isResolved());
        assertEquals(List.of(MergeChoice.ACCEPT_INCOMING), gateway.choices);
        assertEquals("ACCEPT_INCOMING", audit.events().get(0).conflicts().get(0).choice());
    }

    @Test
    void lastWriteWinsKeepsTheLocalSide() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(MergeOps.decision("mine", "theirs")), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.MERGED, VersionId.of("v2"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit).resolve(gateway, ConflictPolicy.LAST_WRITE_WINS, "v1");

        assertTrue(result.isResolved());
        assertEquals(List.of(MergeChoice.ACCEPT_LOCAL), gateway.choices);
    }

    @Test
    void aResolveThatComesBackConflictedIsRecordedAsAbortedConflict() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(MergeOps.decision("mine", "theirs")), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.CONFLICT, VersionId.of("head"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit).resolve(gateway, ConflictPolicy.KEEP_MINE, "base");

        assertEquals(PolicyMerge.Outcome.ABORTED, result.outcome());
        assertFalse(result.isResolved());
        MergeAuditEvent event = audit.events().get(0);
        assertEquals("conflict", event.outcome());
        assertTrue(event.aborted());
        // With no landing version, the range degrades to base→base rather than inventing one.
        assertEquals("head", event.toVersion());
    }

    @Test
    void withNoDecisionsTheEventRecordsAnEmptyConflictList() {
        RecordingSyncGateway gateway = new RecordingSyncGateway();
        gateway.inbox = new ConflictInbox(List.of(), List.of());
        gateway.resolveResult = new UpdateResult(UpdateResult.Status.UPDATED, VersionId.of("v3"));
        InMemoryMergeAuditLog audit = new InMemoryMergeAuditLog();

        PolicyMerge.Result result = new PolicyMerge(audit).resolve(gateway, ConflictPolicy.KEEP_THEIRS, "v2");

        assertTrue(result.isResolved());
        assertEquals("updated", audit.events().get(0).outcome());
        assertTrue(audit.events().get(0).conflicts().isEmpty());
    }
}
