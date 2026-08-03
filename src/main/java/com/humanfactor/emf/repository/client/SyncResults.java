package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.version.VersionId;

/** Result value types for the synchronization protocols (spec §7). */
public final class SyncResults {

    private SyncResults() {
    }

    /** Outcome of a commit (spec §7.1). */
    public record CommitResult(Status status, VersionId newVersion) {
        public enum Status { COMMITTED, REJECTED, NOTHING_TO_COMMIT }

        public boolean isCommitted() {
            return status == Status.COMMITTED;
        }

        public boolean isRejected() {
            return status == Status.REJECTED;
        }

        static CommitResult committed(VersionId v) {
            return new CommitResult(Status.COMMITTED, v);
        }

        static CommitResult rejected() {
            return new CommitResult(Status.REJECTED, null);
        }

        static CommitResult nothingToCommit(VersionId base) {
            return new CommitResult(Status.NOTHING_TO_COMMIT, base);
        }
    }

    /** Outcome of an update (spec §7.2). {@code MERGED} = integrated via a merge (§9). */
    public record UpdateResult(Status status, VersionId version) {
        public enum Status { UP_TO_DATE, UPDATED, MERGED, CONFLICT }

        public boolean isConflict() {
            return status == Status.CONFLICT;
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
        public enum Status { SYNCED, CONFLICT }

        public boolean isConflict() {
            return status == Status.CONFLICT;
        }

        static SyncResult synced(VersionId at) {
            return new SyncResult(Status.SYNCED, at);
        }

        static SyncResult conflict(VersionId head) {
            return new SyncResult(Status.CONFLICT, head);
        }
    }
}
