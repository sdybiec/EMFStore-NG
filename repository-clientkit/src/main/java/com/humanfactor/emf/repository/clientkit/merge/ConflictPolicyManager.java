package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.clientkit.host.KeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.Logger;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.humanfactor.emf.repository.merge.JoinMergePolicy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * The headless per-project {@linkplain ConflictPolicy conflict-resolution policy} manager (ADR&nbsp;0006 Phase&nbsp;4;
 * ADR&nbsp;0011). It wraps the in-memory {@link ConflictPolicyStore} with persistence to an injected
 * {@link KeyValueStore} (so a project keeps its choice across restarts) and owns the client-side
 * {@link InMemoryMergeAuditLog} — the trail every automatic resolution appends to. The feature-join declarations
 * (ADR&nbsp;0009 Tier&nbsp;A) are persisted to a second store, and a mis-declared join is surfaced through an injected
 * {@link Logger}. Both seams are toolkit-free: a host binds them to its settings store and platform log, a headless
 * embedder to in-memory / no-op defaults.
 *
 * <p>The default is {@link ConflictPolicy#ASK}: nothing is ever resolved silently unless a project was opted into an
 * automatic policy. {@link #resolve} is the single entry the auto-drain and realtime auto-update call to apply a
 * project's policy to a conflicted sync.
 */
public final class ConflictPolicyManager {

    /** Reserved key holding the workspace default policy. */
    private static final String DEFAULT_KEY = "__default__";

    private final KeyValueStore policies;
    private final KeyValueStore joins;
    private final Logger log;

    private final ConflictPolicyStore store;
    private final InMemoryMergeAuditLog auditLog = new InMemoryMergeAuditLog();

    // The declared register joins (feature → kind), and the FeatureJoins built from them (ADR 0009 Tier A). Empty by
    // default — behaviour is unchanged until the user declares a feature; a declared feature then converges by its
    // semilattice ahead of the project's fixed policy side. Guarded by `this` on write; featureJoins read via volatile.
    private final Map<String, RegisterJoin> joinDeclarations = new LinkedHashMap<>();
    private volatile FeatureJoins featureJoins = FeatureJoins.none();

    // A declared join that throws (a mis-declared kind for the feature's value type) is delegated safely; this surfaces
    // it so the broken declaration is discoverable. Dedupes per (feature, cause-type) so a merge storm can't spam.
    private final Set<String> loggedJoinMisfires = ConcurrentHashMap.newKeySet();
    private final JoinMisfireLog joinMisfires = new JoinMisfireLog();
    private final List<Runnable> misfireListeners = new CopyOnWriteArrayList<>();
    private final JoinMergePolicy.MisfireListener joinMisfireListener;

    public ConflictPolicyManager(KeyValueStore policies, KeyValueStore joins, Logger log) {
        this.policies = Objects.requireNonNull(policies, "policies");
        this.joins = Objects.requireNonNull(joins, "joins");
        this.log = Objects.requireNonNull(log, "log");
        this.joinMisfireListener = (feature, localValue, incomingValue, cause) -> {
            joinMisfires.record(feature, localValue, incomingValue, cause);   // for the Join Diagnostics view
            misfireListeners.forEach(Runnable::run);                          // notified off the UI thread; listeners marshal
            if (loggedJoinMisfires.add(feature + "|" + cause.getClass().getName())) {
                this.log.warn("Feature-join declaration for \"" + feature + "\" misfired and was skipped; the conflict "
                                + "fell back to the configured policy. Values of type " + typeName(localValue) + " and "
                                + typeName(incomingValue) + " are not compatible with the declared convergence: " + cause,
                        cause);
            }
        };

        ConflictPolicy loadedDefault = parse(policies.get(DEFAULT_KEY, ConflictPolicy.ASK.name()), ConflictPolicy.ASK);
        this.store = new ConflictPolicyStore(loadedDefault);
        for (String key : policies.keys()) {
            if (!DEFAULT_KEY.equals(key)) {
                store.setPolicy(key, parse(policies.get(key, loadedDefault.name()), loadedDefault));
            }
        }
        loadFeatureJoins();
    }

    /** Loads the persisted feature-join declarations and builds the {@link FeatureJoins}; tolerant of unknown kinds. */
    private void loadFeatureJoins() {
        for (String feature : joins.keys()) {
            RegisterJoin kind = RegisterJoin.parse(joins.get(feature, null));
            if (kind != null) {
                joinDeclarations.put(feature, kind);
            }
        }
        rebuildFeatureJoins();
    }

    private void rebuildFeatureJoins() {
        this.featureJoins = RegisterJoin.toFeatureJoins(joinDeclarations);
    }

    /** The underlying store, for a view that wants to subscribe to policy changes (the properties dialog). */
    public ConflictPolicyStore store() {
        return store;
    }

    /** The client-side merge audit trail every automatic resolution appends to. */
    public InMemoryMergeAuditLog auditLog() {
        return auditLog;
    }

    /** The {@link FeatureJoins} built from the current declarations, applied ahead of any policy (ADR 0009 Tier A). */
    public FeatureJoins featureJoins() {
        return featureJoins;
    }

    /** A snapshot of the declared feature&nbsp;→&nbsp;join-kind map (the source the preference page edits). */
    public synchronized Map<String, RegisterJoin> featureJoinDeclarations() {
        return new LinkedHashMap<>(joinDeclarations);
    }

    /**
     * Replaces every feature-join declaration with {@code declarations}, rebuilds the {@link FeatureJoins} applied to
     * automatic resolution, and persists the set. A declaration whose feature name is blank is ignored; persistence is
     * best-effort (the in-memory set always takes effect this session).
     */
    public synchronized void applyFeatureJoinDeclarations(Map<String, RegisterJoin> declarations) {
        joinDeclarations.clear();
        declarations.forEach((feature, kind) -> {
            if (feature != null && !feature.isBlank() && kind != null) {
                joinDeclarations.put(feature.trim(), kind);
            }
        });
        rebuildFeatureJoins();
        persistFeatureJoins();
    }

    /** Best-effort persist of the whole declaration set: clear the store, then write each feature → kind. */
    private void persistFeatureJoins() {
        joins.clear();
        joinDeclarations.forEach((feature, kind) -> joins.put(feature, kind.name()));
        joins.flush();
    }

    /** The effective policy for a project (its override, else the workspace default). */
    public ConflictPolicy policyFor(String projectId) {
        return store.policyFor(projectId);
    }

    public ConflictPolicy defaultPolicy() {
        return store.defaultPolicy();
    }

    /** Sets a project's policy and persists it. */
    public void setPolicy(String projectId, ConflictPolicy policy) {
        store.setPolicy(projectId, policy); // the in-memory choice always takes effect; persistence is best-effort
        persist(projectId, policy.name());
    }

    /** Reverts a project to the workspace default and forgets its persisted override. */
    public void clearOverride(String projectId) {
        store.clearOverride(projectId);
        policies.remove(projectId);
        policies.flush();
    }

    /** Changes the workspace default and persists it. */
    public void setDefaultPolicy(ConflictPolicy policy) {
        store.setDefaultPolicy(policy);
        persist(DEFAULT_KEY, policy.name());
    }

    /** Subscribe to effective-policy changes (projectId, newPolicy); a {@code null} projectId means the default moved. */
    public AutoCloseable addListener(BiConsumer<String, ConflictPolicy> listener) {
        return store.addListener(listener);
    }

    /**
     * Apply {@code projectId}'s policy to a conflicted {@code gateway}, recording the outcome in the audit trail.
     * Returns {@link PolicyMerge.Result#isDeferred() DEFERRED} for an {@link ConflictPolicy#ASK} project — the caller
     * then opens the interactive merge UI. {@code fromVersion} is the base the sync started from, for the audit range.
     */
    public PolicyMerge.Result resolve(SyncGateway gateway, String projectId, String fromVersion) {
        java.util.Optional<ProjectSettings> settings = gateway.projectSettings();
        // A project with settings uses its own joins, which the Merger applies from the settings at the head being
        // merged; this installation's workspace-wide joins are the fallback for a project without them, and laying
        // both on one merge would let a local declaration decide a feature the project has said nothing about.
        FeatureJoins joins = settings.isPresent() ? FeatureJoins.none() : featureJoins;
        return new PolicyMerge(auditLog, joins, joinMisfireListener)
                .resolve(gateway, effectivePolicy(projectId, settings), fromVersion);
    }

    /**
     * The policy an automatic resolution of {@code projectId} uses (docs/design/reserved-settings-model.md, "Who
     * reads them"), in order: the policy committed in the project's own settings; this installation's choice for
     * the project or its default, kept for projects whose settings name no policy and for projects with none; and
     * {@link ConflictPolicy#ASK}, which that default already is unless someone changed it.
     *
     * <p>So two people resolving the same project's conflicts resolve them the same way once its settings name a
     * policy — the divergence the settings model exists to end — and a user who never shares settings sees no
     * change. A committed policy this client does not know (a newer client's) is passed over rather than guessed at.
     */
    public ConflictPolicy effectivePolicy(String projectId, java.util.Optional<ProjectSettings> settings) {
        return settings.flatMap(ProjectSettings::policy)
                .map(name -> parse(name, null))
                .orElseGet(() -> policyFor(projectId));
    }

    /** The mis-declared joins recorded so far (ADR 0009), for the Join Diagnostics view; aggregated per feature. */
    public List<JoinMisfireLog.Entry> joinMisfires() {
        return joinMisfires.entries();
    }

    /** Forgets every recorded misfire (e.g. after the user corrects the declarations) and notifies observers. */
    public void clearJoinMisfires() {
        joinMisfires.clear();
        misfireListeners.forEach(Runnable::run);
    }

    /**
     * Subscribe to misfire changes (a new misfire recorded, or the log cleared). The listener may be invoked off the UI
     * thread — a view that touches widgets must marshal onto its display. Close the returned handle to unsubscribe.
     */
    public AutoCloseable addMisfireListener(Runnable listener) {
        misfireListeners.add(listener);
        return () -> misfireListeners.remove(listener);
    }

    /** Best-effort persist of one key. */
    private void persist(String key, String value) {
        policies.put(key, value);
        policies.flush();
    }

    /** The simple type name of a value for a diagnostic, without dumping the value itself. */
    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static ConflictPolicy parse(String name, ConflictPolicy fallback) {
        try {
            return ConflictPolicy.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException unknown) {
            return fallback;
        }
    }
}
