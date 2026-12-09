package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * Where a {@link ProjectSpace} writes its new <b>base snapshot</b> before it moves its pending log to a new base
 * version, so the snapshot, the log and the version they share change together.
 *
 * <h2>Why the snapshot has to be written before the log, not after</h2>
 * A space's durable state is three things in two places: the base snapshot (the store's) and the pending batch with
 * its base version (the log's). Until 2026-12-08 the snapshot was written <em>after</em> the log, by the SDK once a
 * sync had returned, so a power loss in between left the log naming the new version and the snapshot holding the old
 * one. The space reopened labelled with the new version and holding the old content; every later update started
 * from the new label, so the changes in between never arrived, and the local replica diverged from the server with
 * nothing to say so. Measured, not argued: {@code ASyncCutBeforeTheSnapshotDoesNotDivergeTheReplicaTest}.
 *
 * <p>So the store {@link #stage stages} the new snapshot beside the current one, durably, <em>before</em> the log's
 * commit point; the space moves the log; and then the store {@link #promote promotes} the staged snapshot. A reboot
 * promotes a staged snapshot only when the log names its version, and drops it otherwise. That is the browser's
 * {@code WorkspaceHost.flush} protocol, for the same reason.
 *
 * <h2>Why the stage also carries the batch's digest and the commit token</h2>
 * A staged snapshot is the one durable copy of what the log's base-version stamp says, written before the stamp is.
 * When the stamp is damaged, the stage is what repairs it — but only if the stage belongs to the log on disk, which
 * the batch digest establishes, and only if it can restore the token too, which a commit needs to deduplicate. See
 * {@code FilesystemWorkspaceStore.open}.
 *
 * <p>Browser-safe on purpose: this file is in the transpile closure with {@link ProjectSpace}, so the digest lives
 * with the filesystem store that records and checks it, not here.
 */
public interface BaseSnapshotStaging {

    /**
     * Durably writes {@code base} as the base of {@code version}, beside the current snapshot, before the log moves.
     * {@code batch} is the pending batch the log will hold at {@code version}; {@code commitToken} may be null.
     */
    void stage(VersionId version, Project base, List<AbstractOperation> batch, String commitToken);

    /** The log now names {@code version}: make what was staged for it current. */
    void promote(VersionId version);

    /**
     * Stages the move from {@code from} to {@code to} as {@code baseDelta}, the operations that take one base to the
     * other, instead of as a copy of the new base — or returns {@code false}, and the space stages the copy instead.
     *
     * <h2>Why a delta</h2>
     * Staging a copy costs the size of the model on every sync, and the copy is model work: on a 628,146-element live
     * model that was about 1.1 s of a frozen window and a 124 MB write per commit or update (design ledger,
     * 2026-12-09). The delta costs what the sync changed. It is exact rather than reconstructed: for a commit it is
     * the batch the server applied, and for an update the span the merge or fast-forward applied.
     *
     * <p>The default journals nothing. A store returns {@code false} too whenever it cannot chain the delta onto what
     * it holds — {@code from} is not the base it last recorded — since a gap in the chain is a base nobody can rebuild.
     */
    default boolean stageDelta(VersionId from, VersionId to, List<AbstractOperation> baseDelta,
                               List<AbstractOperation> batch, String commitToken) {
        return false;
    }
}
