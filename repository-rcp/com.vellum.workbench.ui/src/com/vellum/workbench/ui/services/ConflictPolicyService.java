package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyStore;
import com.humanfactor.emf.repository.clientkit.merge.PolicyMerge;
import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import com.humanfactor.emf.repository.clientkit.merge.JoinMisfireLog;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.humanfactor.emf.repository.merge.JoinMergePolicy;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.osgi.service.prefs.BackingStoreException;

/**
 * The running workbench's per-project {@linkplain ConflictPolicy conflict-resolution policy} (ADR&nbsp;0006,
 * Phase&nbsp;4). Wraps the kit's {@link ConflictPolicyStore} with persistence to the instance-scoped preference store
 * (so a project keeps its choice across restarts) and owns the client-side {@link InMemoryMergeAuditLog} — the trail
 * every automatic resolution appends to, so it is always answerable, after the fact, which side of a conflict the
 * workbench kept and why.
 *
 * <p>The default is {@link ConflictPolicy#ASK}: nothing is ever resolved silently unless a user opted a project into
 * an automatic policy. {@link #resolve} is the single entry the auto-drain ({@link SyncEngineService}) and realtime
 * auto-update ({@link AutoUpdateService}) call to apply a project's policy to a conflicted sync.
 */
public final class ConflictPolicyService {

    private static final ConflictPolicyService INSTANCE = new ConflictPolicyService();

    public static ConflictPolicyService get() {
        return INSTANCE;
    }

    /** Preference sub-node holding the conflict policies; a reserved key stores the workspace default. */
    private static final String NODE_PATH = VellumPreferences.PLUGIN_ID + "/conflict";
    private static final String DEFAULT_KEY = "__default__";

    /** Preference sub-node holding the feature-join declarations (ADR 0009 Tier A): key = feature name, value = kind. */
    private static final String JOINS_NODE_PATH = VellumPreferences.PLUGIN_ID + "/conflict.joins";

    private final IEclipsePreferences node = InstanceScope.INSTANCE.getNode(NODE_PATH);
    private final IEclipsePreferences joinsNode = InstanceScope.INSTANCE.getNode(JOINS_NODE_PATH);
    private final ConflictPolicyStore store;
    private final InMemoryMergeAuditLog auditLog = new InMemoryMergeAuditLog();

    // The declared register joins (feature → kind), and the FeatureJoins built from them (ADR 0009 Tier A). Empty by
    // default — behaviour is unchanged until the user declares a feature; a declared feature then converges by its
    // semilattice ahead of the project's fixed policy side. Guarded by `this` on write; featureJoins read via volatile.
    private final Map<String, RegisterJoin> joinDeclarations = new LinkedHashMap<>();
    private volatile FeatureJoins featureJoins = FeatureJoins.none();

    // A declared join that throws (a mis-declared kind for the feature's value type) is delegated safely; this surfaces
    // it so the broken declaration is discoverable. Uses System.Logger (routed to the platform log by Equinox), matching
    // the bundle's background-logging convention, and dedupes per (feature, cause-type) so a merge storm can't spam.
    private static final System.Logger LOG = System.getLogger(ConflictPolicyService.class.getName());
    private final Set<String> loggedJoinMisfires = ConcurrentHashMap.newKeySet();
    private final JoinMisfireLog joinMisfires = new JoinMisfireLog();
    private final List<Runnable> misfireListeners = new CopyOnWriteArrayList<>();
    private final JoinMergePolicy.MisfireListener joinMisfireListener = (feature, localValue, incomingValue, cause) -> {
        joinMisfires.record(feature, localValue, incomingValue, cause);   // for the Join Diagnostics view
        misfireListeners.forEach(Runnable::run);                          // notified off the UI thread; listeners marshal
        if (loggedJoinMisfires.add(feature + "|" + cause.getClass().getName())) {
            LOG.log(System.Logger.Level.WARNING,
                    "Feature-join declaration for \"" + feature + "\" misfired and was skipped; the conflict fell back "
                            + "to the configured policy. Values of type " + typeName(localValue) + " and "
                            + typeName(incomingValue) + " are not compatible with the declared convergence: " + cause,
                    cause);
        }
    };

    private ConflictPolicyService() {
        ConflictPolicy loadedDefault = parse(node.get(DEFAULT_KEY, ConflictPolicy.ASK.name()), ConflictPolicy.ASK);
        this.store = new ConflictPolicyStore(loadedDefault);
        try {
            for (String key : node.keys()) {
                if (!DEFAULT_KEY.equals(key)) {
                    store.setPolicy(key, parse(node.get(key, loadedDefault.name()), loadedDefault));
                }
            }
        } catch (BackingStoreException cannotEnumerate) {
            // No persisted overrides readable — start from the default; the choices are recreated as the user sets them.
        }
        loadFeatureJoins();
    }

    /** Loads the persisted feature-join declarations and builds the {@link FeatureJoins}; tolerant of unknown kinds. */
    private void loadFeatureJoins() {
        try {
            for (String feature : joinsNode.keys()) {
                RegisterJoin kind = RegisterJoin.parse(joinsNode.get(feature, null));
                if (kind != null) {
                    joinDeclarations.put(feature, kind);
                }
            }
        } catch (BackingStoreException cannotEnumerate) {
            // No persisted declarations readable — start with none; the user re-declares as needed.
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
     * automatic resolution, and persists the set. Called by the Conflicts preference page on OK. A declaration whose
     * feature name is blank is ignored; persistence is best-effort (the in-memory set always takes effect this session).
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

    /** Best-effort persist of the whole declaration set: clear the node, then write each feature → kind. */
    private void persistFeatureJoins() {
        try {
            joinsNode.clear();
            joinDeclarations.forEach((feature, kind) -> joinsNode.put(feature, kind.name()));
            joinsNode.flush();
        } catch (RuntimeException | BackingStoreException cannotPersist) {
            // The in-memory declarations still stand for this session; they just may not survive a restart.
        }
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
        try {
            node.remove(projectId);
            node.flush();
        } catch (RuntimeException | BackingStoreException cannotPersist) {
            // The revert still stands for this session; it just may not survive a restart.
        }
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
     * then opens the Merge Wizard. {@code fromVersion} is the base the sync started from, for the audit range.
     */
    public PolicyMerge.Result resolve(SyncGateway gateway, String projectId, String fromVersion) {
        return new PolicyMerge(auditLog, featureJoins, joinMisfireListener)
                .resolve(gateway, policyFor(projectId), fromVersion);
    }

    /** The simple type name of a value for a diagnostic, without dumping the value itself. */
    private static String typeName(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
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

    /** Best-effort persist of one key; a value the backing store rejects (e.g. an odd id) still holds in memory. */
    private void persist(String key, String value) {
        try {
            node.put(key, value);
            node.flush();
        } catch (RuntimeException | BackingStoreException cannotPersist) {
            // The in-memory choice still stands for this session; it just won't survive a restart.
        }
    }

    private static ConflictPolicy parse(String name, ConflictPolicy fallback) {
        try {
            return ConflictPolicy.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException unknown) {
            return fallback;
        }
    }
}
