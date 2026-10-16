package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/** Result value types for the synchronization protocols (spec §7). */
public final class SyncResults {

    private SyncResults() {
    }

    /**
     * Outcome of a commit (spec §7.1). {@code INVALID} = the pre-commit conformance gate rejected the workspace before
     * it was sent (ADR 0013): {@link #violations()} carries what failed, and nothing reached the server. Distinct from
     * {@code REJECTED}, which is the server's optimistic stale-base rejection.
     */
    public record CommitResult(Status status, VersionId newVersion, List<Violation> violations,
                              CommitRejectedException.Reason rejectionReason) {
        public enum Status { COMMITTED, REJECTED, NOTHING_TO_COMMIT, INVALID }

        /**
         * Normalizes {@code violations} to an immutable, non-null list, and {@code rejectionReason} to
         * non-null exactly when the status is {@code REJECTED}.
         *
         * <p>A {@code REJECTED} built without a reason normalizes to {@link CommitRejectedException.Reason#UNKNOWN}
         * rather than staying null, so a caller reading the reason never has to distinguish "not rejected" from
         * "rejected, reason lost" by a null check — {@link #status()} already answers the first.
         */
        public CommitResult {
            violations = violations == null ? List.of() : List.copyOf(violations);
            if (status == Status.REJECTED) {
                rejectionReason = rejectionReason == null ? CommitRejectedException.Reason.UNKNOWN : rejectionReason;
            } else {
                rejectionReason = null;
            }
        }

        /** A result with no violations — every outcome except a rejected pre-commit gate. */
        public CommitResult(Status status, VersionId newVersion) {
            this(status, newVersion, List.of(), null);
        }

        /** A result carrying violations (the pre-commit gate) and no rejection reason. */
        public CommitResult(Status status, VersionId newVersion, List<Violation> violations) {
            this(status, newVersion, violations, null);
        }

        /**
         * Whether the rejection means the local project is out of date — EMFStore's
         * {@code ESUpdateRequiredException} case. Update, then retry.
         */
        public boolean isStaleBase() {
            return rejectionReason == CommitRejectedException.Reason.STALE_BASE;
        }

        /**
         * Whether the rejection means another client holds the sync lock. Wait, then retry the commit — updating
         * does not release someone else's lock.
         */
        public boolean isLockedByOther() {
            return rejectionReason == CommitRejectedException.Reason.LOCKED;
        }

        public boolean isCommitted() {
            return status == Status.COMMITTED;
        }

        public boolean isRejected() {
            return status == Status.REJECTED;
        }

        /** Whether the pre-commit conformance gate rejected this commit (see {@link #violations()}). */
        public boolean isInvalid() {
            return status == Status.INVALID;
        }

        /**
         * The throwing fast path (design note §Option 4): the committed (or already-current) {@link VersionId} on a
         * happy outcome, or a {@link SyncOutcomeException} on {@code REJECTED} (stale base — update first) or
         * {@code INVALID} (carrying the {@link #violations()}). Lets {@code p.commit(msg).orThrow()} read linearly.
         */
        public VersionId orThrow() {
            return switch (status) {
                case COMMITTED, NOTHING_TO_COMMIT -> newVersion;
                // The message says which rejection it is, because the remedies differ and this text is the whole
                // of what a caller on the throwing path gets. It used to assert "the server head moved" for every
                // rejection, which told anyone refused by another client's lock to do the one thing that cannot
                // help.
                case REJECTED -> throw new SyncOutcomeException(switch (rejectionReason) {
                    case LOCKED -> "commit rejected: another client holds the sync lock — wait and retry the "
                            + "commit (updating will not release it)";
                    case STALE_BASE -> "commit rejected: the server head moved — update before committing";
                    // Reachable only for a result a caller built or a layer other than
                    // SynchronizationController produced: that controller *throws* a skew refusal rather than
                    // returning it, because a returned rejection is retried by construction. Kept because this
                    // type is a value anyone may hold, and a switch that is exhaustive by accident is one
                    // reason away from being wrong.
                    case METAMODEL_SKEW -> "commit rejected: this build declared a metamodel the project is not "
                            + "under — neither updating nor waiting helps; the build is wrong for this library "
                            + "(upgrade the client, or migrate the project's metamodel)";
                    case UNKNOWN -> "commit rejected: the server refused it and the reason did not survive the "
                            + "transport — update, and if it is still refused, wait and retry";
                });
                case INVALID -> throw new SyncOutcomeException(
                        "commit invalid: " + violations, violations);
            };
        }

        static CommitResult committed(VersionId v) {
            return new CommitResult(Status.COMMITTED, v);
        }

        static CommitResult rejected(CommitRejectedException.Reason reason) {
            return new CommitResult(Status.REJECTED, null, List.of(), reason);
        }

        static CommitResult nothingToCommit(VersionId base) {
            return new CommitResult(Status.NOTHING_TO_COMMIT, base);
        }

        static CommitResult invalid(List<Violation> violations) {
            return new CommitResult(Status.INVALID, null, violations);
        }
    }

    /** Outcome of an update (spec §7.2). {@code MERGED} = integrated via a merge (§9). */
    public record UpdateResult(Status status, VersionId version) {
        public enum Status { UP_TO_DATE, UPDATED, MERGED, CONFLICT }

        public boolean isConflict() {
            return status == Status.CONFLICT;
        }

        /**
         * The throwing fast path (design note §Option 4): the head {@link VersionId} the working copy now sits on, or
         * a {@link SyncOutcomeException} on {@code CONFLICT} (resolve under a merge policy first).
         */
        public VersionId orThrow() {
            if (status == Status.CONFLICT) {
                throw new SyncOutcomeException("update conflicted: resolve under a merge policy before continuing");
            }
            return version;
        }

        static UpdateResult upToDate(VersionId at) {
            return new UpdateResult(Status.UP_TO_DATE, at);
        }

        static UpdateResult updated(VersionId to) {
            return new UpdateResult(Status.UPDATED, to);
        }

        static UpdateResult merged(VersionId to) {
            return new UpdateResult(Status.MERGED, to);
        }

        static UpdateResult conflict(VersionId head) {
            return new UpdateResult(Status.CONFLICT, head);
        }
    }

    /** Outcome of a sync (spec §7.3). */
    public record SyncResult(Status status, VersionId version) {
        /**
         * {@code SYNCED} = the locked update was a clean fast-forward (or a no-op at head) and the commit landed;
         * {@code MERGED} = the locked update integrated a concurrent divergence via the supplied merge policy before
         * committing (only reachable through the policy-taking {@code sync}); {@code CONFLICT} = the update could not be
         * integrated (nothing committed, the lock released).
         */
        public enum Status { SYNCED, MERGED, CONFLICT }

        public boolean isConflict() {
            return status == Status.CONFLICT;
        }

        /** True when the sync committed — either a clean {@code SYNCED} or a policy-resolved {@code MERGED}. */
        public boolean isCommitted() {
            return status != Status.CONFLICT;
        }

        /**
         * The throwing fast path (design note §Option 4): the head {@link VersionId} after a successful sync (whether
         * {@code SYNCED} or {@code MERGED}), or a {@link SyncOutcomeException} on {@code CONFLICT} (resolve under a merge
         * policy first, or pass a non-aborting policy to {@code sync}).
         */
        public VersionId orThrow() {
            if (status == Status.CONFLICT) {
                throw new SyncOutcomeException("sync conflicted: resolve under a merge policy before continuing");
            }
            return version;
        }

        static SyncResult synced(VersionId at) {
            return new SyncResult(Status.SYNCED, at);
        }

        static SyncResult merged(VersionId at) {
            return new SyncResult(Status.MERGED, at);
        }

        static SyncResult conflict(VersionId head) {
            return new SyncResult(Status.CONFLICT, head);
        }
    }
}
