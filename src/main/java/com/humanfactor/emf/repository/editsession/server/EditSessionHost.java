package com.humanfactor.emf.repository.editsession.server;

import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.editsession.EditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.editsession.SessionEvent;
import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.protocol.LoadShedder;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Hosts many <b>server-side</b> {@link EditSession}s in one JVM — the Tier B multiplex (spec §3.2; design note
 * {@code docs/design/tier-b-buildout.md}, step 1). Each session is an independent Client Core SDK instance
 * checked out for one client; the host owns their lifecycle: <b>open</b> (checkout + a fresh SDK instance
 * ({@code ProjectSpace}/{@code ApiChangeRecorder}) from the {@link EditSessionSdkFactory}), <b>reattach</b> (a
 * returning client gets its session back
 * with pending edits intact), <b>close</b>, and idle <b>eviction</b>. Sessions are <b>isolated</b> (no shared
 * mutable SDK state — each owns its own model copy and pending list) and <b>bounded</b> ({@code maxSessions}
 * per node), the memory-and-concurrency cap the tier needs.
 *
 * <p>This is the headless core of Tier B, deliberately built and proven <i>before</i> any push channel or
 * browser view: drive it programmatically to validate isolation, bounding, and eviction under concurrency.
 * The request-level concurrency gate ({@code protocol/LoadShedder}) still guards individual calls; this cap
 * bounds the far scarcer resource — long-lived, model-holding sessions.
 */
public final class EditSessionHost {

    private static final long DEFAULT_IDLE_TIMEOUT_MILLIS = 30 * 60 * 1000L; // 30 minutes

    private final EditSessionSdkFactory sdkFactory;
    private final SecuredRepositoryService server;
    private final int maxSessions;
    private final long idleTimeoutMillis;
    private final HeadlessMergePolicy mergePolicy;
    private final LongSupplier clock;

    private final Map<String, EditSession> sessions = new ConcurrentHashMap<>();
    private final Set<String> subscribedProjects = ConcurrentHashMap.newKeySet();
    private final LoadShedder admission; // the per-node session cap + backpressure metrics
    private volatile NotificationTransport notifications; // null ⇒ no remote-commit hints
    private volatile NodeHealth health;                   // null ⇒ no drain integration

    public EditSessionHost(EditSessionSdkFactory sdkFactory, SecuredRepositoryService server, int maxSessions) {
        this(sdkFactory, server, maxSessions, DEFAULT_IDLE_TIMEOUT_MILLIS, new AbortOnHardConflictPolicy(),
                System::currentTimeMillis);
    }

    public EditSessionHost(EditSessionSdkFactory sdkFactory, SecuredRepositoryService server, int maxSessions,
                           long idleTimeoutMillis, HeadlessMergePolicy mergePolicy, LongSupplier clock) {
        if (maxSessions < 1) {
            throw new IllegalArgumentException("maxSessions must be >= 1: " + maxSessions);
        }
        this.sdkFactory = sdkFactory;
        this.server = server;
        this.maxSessions = maxSessions;
        this.idleTimeoutMillis = idleTimeoutMillis;
        this.mergePolicy = mergePolicy;
        this.clock = clock;
        this.admission = new LoadShedder(maxSessions); // sessions are the scarce, model-holding resource
    }

    /**
     * Wires the server→client push (spec §14.5): pass the same {@link NotificationTransport} the underlying
     * {@code RepositoryService} publishes to, so a peer's commit reaches every session on that project as a
     * {@link SessionEvent.Kind#REMOTE_ADVANCED} hint. Optional — absent it, sessions still emit their own
     * {@code EDITED}/{@code COMMITTED}/{@code UPDATED} events; they just aren't told when a peer moves the head.
     */
    public EditSessionHost withNotifications(NotificationTransport notifications) {
        this.notifications = notifications;
        return this;
    }

    /**
     * Folds this host into the node's drain lifecycle (spec §14.7, PROD-04). Once {@link NodeHealth#beginDrain}
     * is called the host <b>refuses new sessions</b> (so the load balancer routes new clients to another node)
     * while letting current clients keep working; when drain completes it hints every open session's view to
     * {@link SessionEvent.Kind#RELOCATING} — reconnect elsewhere and replay uncommitted edits. Existing sessions
     * hold no durable state (no offline), so a fully-drained node discards only work the view can replay.
     */
    public EditSessionHost withHealth(NodeHealth health) {
        this.health = health;
        if (health != null) {
            health.onDrain(this::onDrainComplete); // fires once, at completeDrain()
        }
        return this;
    }

    /** Opens (or reattaches) a session on the default branch. */
    public EditSession open(String key, SessionId auth, String projectId) {
        return open(key, auth, projectId, Branch.DEFAULT);
    }

    /**
     * Opens a new session for {@code key}, or reattaches the existing one (returning it with its pending edits
     * intact). A new session checks the project out under {@code auth} — so it carries that identity's
     * authorization, exactly as a Tier A client would. At capacity the host first evicts idle sessions; if none
     * are idle it throws {@link EditSessionUnavailableException} (backpressure).
     */
    public synchronized EditSession open(String key, SessionId auth, String projectId, String branch) {
        EditSession existing = sessions.get(key);
        if (existing != null) {
            existing.touch();
            return existing; // reattach — a returning client resumes its session, even while draining
        }
        if (health != null && health.draining()) {
            throw new EditSessionUnavailableException(maxSessions, "node is draining");
        }
        if (admission.inFlight() >= maxSessions) {
            evictExpired(); // free slots held by idle sessions before admitting a new one
        }
        if (!admission.tryAcquire()) {
            throw new EditSessionUnavailableException(maxSessions);
        }
        try {
            CheckoutResult checkout = server.checkout(auth, projectId, branch);
            EditSessionSdkFactory.Sdk sdk = sdkFactory.open(projectId, checkout.project(), checkout.version());
            EditSession session = new EditSession(key, auth, projectId, branch, server, sdk,
                    new Merger(), mergePolicy, clock);
            sessions.put(key, session);
            subscribeToProject(projectId);
            return session;
        } catch (RuntimeException failedCheckout) {
            admission.release(); // give the slot back on a checkout/authorization failure
            throw failedCheckout;
        }
    }

    /** Subscribes the host to a project's version events once (idempotent); fans them to that project's sessions. */
    private void subscribeToProject(String projectId) {
        NotificationTransport transport = notifications;
        if (transport != null && subscribedProjects.add(projectId)) {
            transport.subscribe(projectId, this::onVersionEvent);
        }
    }

    /** A peer advanced the branch — hint every open session on that project/branch (except the committer). */
    private void onVersionEvent(VersionEvent event) {
        for (EditSession session : sessions.values()) {
            if (session.projectId().equals(event.projectId()) && session.branch().equals(event.branch())) {
                session.noteRemoteHead(event.version());
            }
        }
    }

    /** The open session for {@code key} (touching it), or {@code null} if none. */
    public EditSession get(String key) {
        EditSession session = sessions.get(key);
        if (session != null) {
            session.touch();
        }
        return session;
    }

    /** Closes and disposes a session, discarding any uncommitted edits. Returns whether one was open. */
    public synchronized boolean close(String key) {
        EditSession session = sessions.remove(key);
        if (session != null) {
            session.dispose();
            admission.release(); // free the session slot
            return true;
        }
        return false;
    }

    /** Evicts every session idle longer than the idle timeout; returns how many were closed. */
    public synchronized int evictExpired() {
        long cutoff = clock.getAsLong() - idleTimeoutMillis;
        int evicted = 0;
        for (Iterator<Map.Entry<String, EditSession>> it = sessions.entrySet().iterator(); it.hasNext(); ) {
            EditSession session = it.next().getValue();
            if (session.lastAccess() < cutoff) {
                session.dispose();
                it.remove();
                admission.release();
                evicted++;
            }
        }
        return evicted;
    }

    /** Drain completed: tell every open session's view to reconnect to another node and replay its edits. */
    private void onDrainComplete() {
        for (EditSession session : sessions.values()) {
            session.signalRelocating();
        }
    }

    /** The number of open sessions. */
    public int openSessions() {
        return sessions.size();
    }

    /** The per-node session cap. */
    public int maxSessions() {
        return maxSessions;
    }

    /** Fraction of the session cap in use, {@code [0,1]} — the backpressure signal for the deploy/LB. */
    public double saturation() {
        return admission.saturation();
    }

    /** How many session opens have been admitted over this host's life. */
    public long admittedSessions() {
        return admission.admitted();
    }

    /** How many session opens have been shed (refused at capacity) over this host's life. */
    public long sheddedSessions() {
        return admission.shed();
    }

    /** A snapshot of the open session keys. */
    public Set<String> keys() {
        return Set.copyOf(sessions.keySet());
    }
}
