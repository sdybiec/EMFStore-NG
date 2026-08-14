package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeAuditEvent;
import com.humanfactor.emf.repository.merge.MergeAuditEvent.ConflictRecord;
import com.humanfactor.emf.repository.merge.MergeAuditLog;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Resolves a conflicted sync headlessly according to a {@link ConflictPolicy} and records what it did to a
 * {@link MergeAuditLog} (ADR&nbsp;0006, Phase&nbsp;4). This is the seam that turns a policy into an applied merge: it
 * reads the {@link SyncGateway}'s conflict inbox, applies the policy's fixed choice to every decision through
 * {@code resolveWith(...)}, and appends one {@link MergeAuditEvent} capturing which side each collision kept — the
 * provenance signal, since an automatic policy silently discards one side of every hard conflict.
 *
 * <p>An {@link ConflictPolicy#ASK} policy is never resolved here: {@link #resolve} returns {@link Outcome#DEFERRED}
 * and records nothing, leaving the caller to open the Merge Wizard. Everything about this class is SWT-free and
 * headless-testable over a fake gateway and an in-memory audit log.
 */
public final class PolicyMerge {

    /** What {@link #resolve} did. */
    public enum Outcome {
        /** An automatic policy applied and the update landed (merged or updated). */
        RESOLVED,
        /** The policy is {@link ConflictPolicy#ASK}; the caller must open the Merge Wizard. Nothing was recorded. */
        DEFERRED,
        /** The resolve came back still-conflicted (the workspace is untouched). Recorded as {@code "conflict"}. */
        ABORTED
    }

    /** The outcome plus the {@link UpdateResult} it produced and the audit event it recorded (both nullable). */
    public record Result(Outcome outcome, UpdateResult update, MergeAuditEvent audit) {

        public boolean isResolved() {
            return outcome == Outcome.RESOLVED;
        }

        public boolean isDeferred() {
            return outcome == Outcome.DEFERRED;
        }
    }

    private final MergeAuditLog auditLog;
    private final LongSupplier clock;

    /** Records to {@code auditLog}, timestamping events with the wall clock. */
    public PolicyMerge(MergeAuditLog auditLog) {
        this(auditLog, System::currentTimeMillis);
    }

    /** Records to {@code auditLog}, timestamping events with an injectable {@code clock} (tests pin it). */
    public PolicyMerge(MergeAuditLog auditLog, LongSupplier clock) {
        this.auditLog = Objects.requireNonNull(auditLog, "auditLog");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Applies {@code policy} to the gateway's current conflict inbox and records the outcome. {@code fromVersion} is
     * the base version the sync started from, used for the audit event's from→to range.
     */
    public Result resolve(SyncGateway gateway, ConflictPolicy policy, String fromVersion) {
        Objects.requireNonNull(gateway, "gateway");
        Objects.requireNonNull(policy, "policy");
        Optional<InteractiveMergePolicy.MergeChoicePrompt> prompt = policy.automaticPrompt();
        if (prompt.isEmpty()) {
            return new Result(Outcome.DEFERRED, null, null); // ASK — hand off to the wizard, record nothing
        }

        ConflictInbox inbox = gateway.conflicts();
        List<Decision> decisions = inbox.decisions();
        MergeChoice choice = policy.automaticChoice().orElseThrow(); // present for every automatic policy
        UpdateResult result = gateway.resolveWith(prompt.get());

        String toVersion = result.version() != null ? result.version().value() : fromVersion;
        MergeAuditEvent event = new MergeAuditEvent(
                outcomeLabel(result), clock.getAsLong(), fromVersion, toVersion,
                decisions.stream().map(decision -> record(decision, choice)).toList(),
                List.of()); // rewritten resources are not known at this seam
        auditLog.record(event);

        Outcome outcome = result.isConflict() ? Outcome.ABORTED : Outcome.RESOLVED;
        return new Result(outcome, result, event);
    }

    private static ConflictRecord record(Decision decision, MergeChoice choice) {
        return new ConflictRecord(ids(decision.localOperations()), ids(decision.incomingOperations()), choice.name());
    }

    /** The distinct involved element ids of a side's operations, for the audit record. */
    private static List<String> ids(List<AbstractOperation> operations) {
        return operations.stream()
                .flatMap(op -> op.involvedModelElements().stream())
                .map(ModelElementId::value)
                .distinct()
                .toList();
    }

    private static String outcomeLabel(UpdateResult result) {
        return switch (result.status()) {
            case MERGED -> "merged";
            case UPDATED -> "updated";
            case UP_TO_DATE -> "up-to-date";
            case CONFLICT -> "conflict"; // resolve still conflicted → aborted, workspace untouched
        };
    }
}
