package com.humanfactor.emf.repository.editsession.server;

import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.EditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.EditSessionSpace;
import com.humanfactor.emf.repository.editsession.SessionEditor;
import com.humanfactor.emf.repository.editsession.SessionEvent;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * One <b>server-hosted</b> editing session for a Tier B client (spec §3.2): the same Client Core SDK a Tier A
 * client runs locally — a {@link EditSessionSpace} (checked-out model + pending list + base version, backed by
 * the client SDK's {@code ProjectSpace}), a {@link SessionEditor} ({@code ApiChangeRecorder}) installed into it,
 * and a {@link Merger} — but hosted next to the versioning engine
 * and owned by the {@link EditSessionHost}. The browser is a view; edits arrive through {@link #editor()}, and
 * {@link #commit}/{@link #update} drive the same secured service a Tier A client would call remotely.
 *
 * <p><b>No offline.</b> Unlike a Tier A client, a server-hosted session has no durable pending log — its
 * uncommitted edits live only in this object, so an {@linkplain EditSessionHost#close eviction or crash} drops
 * them (spec §7.4: offline is a Tier A property). Everything committed is durable in the repository as usual.
 */
public final class EditSession {

    /** The result of an {@link #update()}: how the session was reconciled with the branch head. */
    public enum UpdateOutcome {
        /** The session was already at the branch head — nothing to do. */
        UP_TO_DATE,
        /** No local edits: incoming changes were applied straight onto the base. */
        FAST_FORWARDED,
        /** Local edits were merged against the incoming changes and re-recorded onto the new base. */
        MERGED,
        /** A hard conflict aborted the merge; local edits are untouched and the session stays on its old base. */
        ABORTED
    }

    private final String key;
    private final SessionId auth;
    private final String projectId;
    private final String branch;
    private final SecuredRepositoryService server;
    private final EditSessionSdkFactory.Sdk sdk;
    private final EditSessionSpace projectSpace;
    private final SessionEditor recorder;
    private final Merger merger;
    private final HeadlessMergePolicy mergePolicy;
    private final LongSupplier clock;

    private final List<Consumer<SessionEvent>> viewListeners = new CopyOnWriteArrayList<>();
    private volatile long lastAccess;
    private volatile boolean committing;       // suppresses the self-hint from our own commit's VersionEvent
    private volatile boolean applyingRemote;   // suppresses EDITED while an update re-records merged operations

    EditSession(String key, SessionId auth, String projectId, String branch, SecuredRepositoryService server,
                EditSessionSdkFactory.Sdk sdk, Merger merger,
                HeadlessMergePolicy mergePolicy, LongSupplier clock) {
        this.key = key;
        this.auth = auth;
        this.projectId = projectId;
        this.branch = branch;
        this.server = server;
        this.sdk = sdk;
        this.projectSpace = sdk.space();
        this.recorder = sdk.editor();
        this.merger = merger;
        this.mergePolicy = mergePolicy;
        this.clock = clock;
        this.lastAccess = clock.getAsLong();
        this.projectSpace.onChange(this::onLocalChange); // recorded edits become EDITED view hints
    }

    /** A subscription to a session's view stream; {@link #close()} stops delivery. */
    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Subscribes a view to this session's push hints (spec §3.2): local edits ({@code EDITED}), the session's
     * own {@code COMMITTED}/{@code UPDATED} transitions, and {@code REMOTE_ADVANCED} when a peer moves the
     * branch head past this session's base. Best-effort — a listener that throws does not affect others. The
     * returned {@link Subscription} unsubscribes.
     */
    public Subscription subscribe(Consumer<SessionEvent> listener) {
        viewListeners.add(listener);
        return () -> viewListeners.remove(listener);
    }

    /** The host-assigned session key (the reattach handle). */
    public String key() {
        return key;
    }

    public String projectId() {
        return projectId;
    }

    public String branch() {
        return branch;
    }

    /** The current local model — the projection a view renders. Edit through {@link #editor()}, not this. */
    public Project project() {
        return projectSpace.project();
    }

    /** The editing API: create/set/delete calls mutate the model and record the matching operations. */
    public SessionEditor editor() {
        touch();
        return recorder;
    }

    public boolean hasPendingOperations() {
        return projectSpace.hasPendingOperations();
    }

    public VersionId baseVersion() {
        return projectSpace.baseVersion();
    }

    /**
     * Commits the session's pending edits, returning the new version. Throws {@link CommitRejectedException} if
     * the branch head has moved since checkout — the client must {@link #update()} and retry. A no-op commit
     * (nothing pending) returns the current base.
     */
    public synchronized VersionId commit(LogMessage log) {
        touch();
        if (!projectSpace.hasPendingOperations()) {
            return projectSpace.baseVersion();
        }
        ChangePackage cp = new ChangePackage(projectSpace.pendingOperations(), log);
        committing = true; // the server publishes our VersionEvent synchronously — don't hint ourselves
        Version committed;
        try {
            committed = server.commit(auth, projectId, branch, projectSpace.baseVersion(), cp, log);
            projectSpace.setBaseVersion(committed.id());
            projectSpace.clearPending();
        } finally {
            committing = false;
        }
        emit(SessionEvent.Kind.COMMITTED, committed.id());
        return committed.id();
    }

    /**
     * Reconciles the session with the current branch head (spec §7.2): fast-forwards when there are no local
     * edits, otherwise merges the incoming changes against the pending edits under this session's
     * {@link HeadlessMergePolicy} and re-records the survivors onto the new base.
     */
    public synchronized UpdateOutcome update() {
        touch();
        // One call, so one READ check: the two-call form authorized headOf and getChanges separately, and a
        // session whose grant was revoked between them saw half an update.
        UpdateSpan span = server.update(auth, projectId, branch, projectSpace.baseVersion());
        VersionId head = span.head();
        if (head.equals(projectSpace.baseVersion())) {
            return UpdateOutcome.UP_TO_DATE;
        }
        List<AbstractOperation> incoming = span.operations();
        applyingRemote = true; // re-recording merged operations must not masquerade as fresh local EDITs
        try {
            if (!projectSpace.hasPendingOperations()) {
                incoming.forEach(op -> op.apply(projectSpace.project()));
                projectSpace.setBaseVersion(head);
                emit(SessionEvent.Kind.UPDATED, head);
                return UpdateOutcome.FAST_FORWARDED;
            }
            MergeResult result = merger.merge(projectSpace.project(), projectSpace.pendingOperations(), incoming, mergePolicy);
            if (result.isAborted()) {
                return UpdateOutcome.ABORTED;
            }
            projectSpace.clearPending();
            result.mergedPending().forEach(projectSpace::record);
            projectSpace.setBaseVersion(head);
        } finally {
            applyingRemote = false;
        }
        emit(SessionEvent.Kind.UPDATED, head);
        return UpdateOutcome.MERGED;
    }

    // ---- push channel ----------------------------------------------------------

    /**
     * Called by the host when a {@code VersionEvent} lands for this session's project/branch. Emits a
     * {@link SessionEvent.Kind#REMOTE_ADVANCED} hint when a peer moved the head past this session's base;
     * suppressed while this session is itself committing (its own event is not news to it).
     */
    void noteRemoteHead(VersionId head) {
        if (committing || head.equals(projectSpace.baseVersion())) {
            return;
        }
        emit(SessionEvent.Kind.REMOTE_ADVANCED, head);
    }

    private void onLocalChange() {
        if (!applyingRemote) {
            emit(SessionEvent.Kind.EDITED, projectSpace.baseVersion());
        }
    }

    /** Hints the view that this node is draining — reconnect elsewhere and replay uncommitted edits. */
    void signalRelocating() {
        emit(SessionEvent.Kind.RELOCATING, projectSpace.baseVersion());
    }

    private void emit(SessionEvent.Kind kind, VersionId head) {
        SessionEvent event = new SessionEvent(key, kind, head);
        for (Consumer<SessionEvent> listener : viewListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // best-effort: a failing view must not break delivery to others
            }
        }
    }

    // ---- host-facing lifecycle -------------------------------------------------

    long lastAccess() {
        return lastAccess;
    }

    void touch() {
        lastAccess = clock.getAsLong();
    }

    /** Releases the session's SDK resources; uncommitted edits are discarded (no offline). */
    void dispose() {
        sdk.dispose();
        viewListeners.clear();
    }
}
