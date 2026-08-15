package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyStore;
import com.humanfactor.emf.repository.clientkit.merge.PolicyMerge;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.vellum.workbench.ui.preferences.VellumPreferences;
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

    private final IEclipsePreferences node = InstanceScope.INSTANCE.getNode(NODE_PATH);
    private final ConflictPolicyStore store;
    private final InMemoryMergeAuditLog auditLog = new InMemoryMergeAuditLog();

    // The join-merged register features (ADR 0009 Tier A). Default none() — behaviour is unchanged until a caller
    // registers joins; a joinable feature then converges by its semilattice ahead of the project's fixed policy side.
    private volatile FeatureJoins featureJoins = FeatureJoins.none();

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
    }

    /** The underlying store, for a view that wants to subscribe to policy changes (the properties dialog). */
    public ConflictPolicyStore store() {
        return store;
    }

    /** The client-side merge audit trail every automatic resolution appends to. */
    public InMemoryMergeAuditLog auditLog() {
        return auditLog;
    }

    /** The register features converged by a semilattice join ahead of any policy (ADR 0009 Tier A); default none(). */
    public FeatureJoins featureJoins() {
        return featureJoins;
    }

    /** Registers the join-merged features applied to every automatic resolution. Pass {@link FeatureJoins#none()} to clear. */
    public void setFeatureJoins(FeatureJoins featureJoins) {
        this.featureJoins = java.util.Objects.requireNonNull(featureJoins, "featureJoins");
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
        return new PolicyMerge(auditLog, featureJoins).resolve(gateway, policyFor(projectId), fromVersion);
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
