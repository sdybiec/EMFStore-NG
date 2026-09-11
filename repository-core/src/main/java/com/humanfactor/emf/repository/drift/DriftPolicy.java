package com.humanfactor.emf.repository.drift;

import java.util.function.Consumer;

/**
 * What to do when a local replica's state does not digest to what the server says it should — <b>option C</b>'s
 * policy seam from {@code docs/design/detecting-model-drift.md} §7.
 *
 * <p>Installed on a {@code SynchronizationController}; absent by default. That default is the design's own
 * recommendation and worth restating, because "off by default" usually needs an excuse and here it is the
 * argument: a state digest is a <b>detector, not a preventer</b>, and its value is highest exactly where
 * confidence is lowest — a new binding, a new client tier, a new metamodel family. Something opt-in and cheap
 * beats something universal and expensive, and the cost of verification is paid only by callers who ask for it.
 *
 * <p>A policy is consulted on mismatch only. It is never told about agreement, so it cannot be used as a progress
 * meter — and a deployment that wants to know verification is <em>running</em> should assert that rather than
 * infer it from silence, which is the same shape as every other check in this tree that had to learn the
 * difference.
 */
@FunctionalInterface
public interface DriftPolicy {

    /** What to do about this mismatch. Called on the thread that was updating; must not block indefinitely. */
    DriftAction onDrift(DriftReport report);

    /**
     * Report to {@code sink} and carry on.
     *
     * <p>Takes a sink rather than logging directly because this module has no logger and should not acquire one
     * for this: the caller knows where its diagnostics go, and a drift report that lands somewhere nobody watches
     * is the failure this feature exists to end, reproduced one layer up.
     */
    static DriftPolicy log(Consumer<String> sink) {
        return report -> {
            sink.accept(report.detail());
            return DriftAction.LOG;
        };
    }

    /** Refuse to proceed: the update fails with {@link DriftDetectedException} carrying the report. */
    static DriftPolicy refuse() {
        return report -> DriftAction.REFUSE;
    }

    /** Rebuild the base from the server and replay pending edits over it. */
    static DriftPolicy repair() {
        return report -> DriftAction.REPAIR;
    }

    /** Report to {@code sink}, then rebuild — the posture for a deployment that wants both the fix and the record. */
    static DriftPolicy repairAndLog(Consumer<String> sink) {
        return report -> {
            sink.accept(report.detail());
            return DriftAction.REPAIR;
        };
    }
}
