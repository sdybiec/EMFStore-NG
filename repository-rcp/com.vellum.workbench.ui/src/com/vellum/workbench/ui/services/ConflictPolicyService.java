package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.clientkit.host.Logger;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyManager;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyStore;
import com.humanfactor.emf.repository.clientkit.merge.JoinMisfireLog;
import com.humanfactor.emf.repository.clientkit.merge.PolicyMerge;
import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.preferences.EclipsePreferenceStore;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.eclipse.core.runtime.preferences.InstanceScope;

/**
 * The running workbench's binding of the SDK's {@link ConflictPolicyManager} (ADR&nbsp;0006 Phase&nbsp;4;
 * ADR&nbsp;0011 phase 2). The policy logic — the per-project {@link ConflictPolicyStore}, the feature joins, the merge
 * audit trail, and the {@link #resolve} entry the auto-drain ({@link SyncEngineService}) and realtime auto-update
 * ({@link AutoUpdateService}) call — lives in the kit; this class binds the manager's persistence seams to
 * instance-scoped Eclipse preferences ({@link EclipsePreferenceStore}) and its logger seam to the platform log
 * ({@link PlatformLog}), and delegates. The default stays {@link ConflictPolicy#ASK}: nothing is resolved silently
 * unless a user opted a project into an automatic policy.
 */
public final class ConflictPolicyService {

    /** Preference sub-node holding the conflict policies; a reserved key stores the workspace default. */
    private static final String NODE_PATH = VellumPreferences.PLUGIN_ID + "/conflict";

    /** Preference sub-node holding the feature-join declarations (ADR 0009 Tier A): key = feature name, value = kind. */
    private static final String JOINS_NODE_PATH = VellumPreferences.PLUGIN_ID + "/conflict.joins";

    private static final PlatformLog LOG = PlatformLog.forClass(ConflictPolicyService.class);

    private static final ConflictPolicyService INSTANCE = new ConflictPolicyService();

    public static ConflictPolicyService get() {
        return INSTANCE;
    }

    private final ConflictPolicyManager manager;

    private ConflictPolicyService() {
        Logger logger = LOG::warn;
        this.manager = new ConflictPolicyManager(
                new EclipsePreferenceStore(InstanceScope.INSTANCE.getNode(NODE_PATH)),
                new EclipsePreferenceStore(InstanceScope.INSTANCE.getNode(JOINS_NODE_PATH)),
                logger);
    }

    /** The underlying store, for a view that wants to subscribe to policy changes (the properties dialog). */
    public ConflictPolicyStore store() {
        return manager.store();
    }

    /** The client-side merge audit trail every automatic resolution appends to. */
    public InMemoryMergeAuditLog auditLog() {
        return manager.auditLog();
    }

    /** The {@link FeatureJoins} built from the current declarations, applied ahead of any policy (ADR 0009 Tier A). */
    public FeatureJoins featureJoins() {
        return manager.featureJoins();
    }

    /** A snapshot of the declared feature&nbsp;→&nbsp;join-kind map (the source the preference page edits). */
    public Map<String, RegisterJoin> featureJoinDeclarations() {
        return manager.featureJoinDeclarations();
    }

    /** Replaces every feature-join declaration, rebuilds the {@link FeatureJoins}, and persists the set. */
    public void applyFeatureJoinDeclarations(Map<String, RegisterJoin> declarations) {
        manager.applyFeatureJoinDeclarations(declarations);
    }

    /** The effective policy for a project (its override, else the workspace default). */
    public ConflictPolicy policyFor(String projectId) {
        return manager.policyFor(projectId);
    }

    public ConflictPolicy defaultPolicy() {
        return manager.defaultPolicy();
    }

    /** Sets a project's policy and persists it. */
    public void setPolicy(String projectId, ConflictPolicy policy) {
        manager.setPolicy(projectId, policy);
    }

    /** Reverts a project to the workspace default and forgets its persisted override. */
    public void clearOverride(String projectId) {
        manager.clearOverride(projectId);
    }

    /** Changes the workspace default and persists it. */
    public void setDefaultPolicy(ConflictPolicy policy) {
        manager.setDefaultPolicy(policy);
    }

    /** Subscribe to effective-policy changes (projectId, newPolicy); a {@code null} projectId means the default moved. */
    public AutoCloseable addListener(BiConsumer<String, ConflictPolicy> listener) {
        return manager.addListener(listener);
    }

    /** Apply {@code projectId}'s policy to a conflicted {@code gateway}, recording the outcome in the audit trail. */
    public PolicyMerge.Result resolve(SyncGateway gateway, String projectId, String fromVersion) {
        return manager.resolve(gateway, projectId, fromVersion);
    }

    /** The mis-declared joins recorded so far (ADR 0009), for the Join Diagnostics view; aggregated per feature. */
    public List<JoinMisfireLog.Entry> joinMisfires() {
        return manager.joinMisfires();
    }

    /** Forgets every recorded misfire (e.g. after the user corrects the declarations) and notifies observers. */
    public void clearJoinMisfires() {
        manager.clearJoinMisfires();
    }

    /** Subscribe to misfire changes (a new misfire recorded, or the log cleared); close the handle to unsubscribe. */
    public AutoCloseable addMisfireListener(Runnable listener) {
        return manager.addMisfireListener(listener);
    }
}
