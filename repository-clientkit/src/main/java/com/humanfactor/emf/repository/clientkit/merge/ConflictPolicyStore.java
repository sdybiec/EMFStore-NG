package com.humanfactor.emf.repository.clientkit.merge;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * The per-project {@link ConflictPolicy} registry (ADR&nbsp;0006, Phase&nbsp;4). Each project may override the
 * workspace {@linkplain #defaultPolicy() default}; a project with no override inherits it. Changes fire listeners so
 * a status badge or a properties dialog reflects the choice immediately.
 *
 * <p>SWT-free and thread-safe: the RCP layer holds one instance (persisting overrides to the preference store) and
 * the sync engine reads it on the drain thread while the UI writes it on the UI thread. Listeners fire only when a
 * project's <em>effective</em> policy actually changes.
 */
public final class ConflictPolicyStore {

    private final Map<String, ConflictPolicy> overrides = new ConcurrentHashMap<>();
    private volatile ConflictPolicy defaultPolicy;
    private final CopyOnWriteArrayList<BiConsumer<String, ConflictPolicy>> listeners = new CopyOnWriteArrayList<>();

    /** A store defaulting every project to {@link ConflictPolicy#ASK} — never resolve silently without opt-in. */
    public ConflictPolicyStore() {
        this(ConflictPolicy.ASK);
    }

    public ConflictPolicyStore(ConflictPolicy defaultPolicy) {
        this.defaultPolicy = Objects.requireNonNull(defaultPolicy, "defaultPolicy");
    }

    /** The effective policy for a project: its override if set, otherwise the workspace default. */
    public ConflictPolicy policyFor(String projectId) {
        Objects.requireNonNull(projectId, "projectId");
        return overrides.getOrDefault(projectId, defaultPolicy);
    }

    /** True when the project carries an explicit override (vs. inheriting the default). */
    public boolean hasOverride(String projectId) {
        return overrides.containsKey(Objects.requireNonNull(projectId, "projectId"));
    }

    /** Sets a project's override, firing listeners if its effective policy changed. */
    public void setPolicy(String projectId, ConflictPolicy policy) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(policy, "policy");
        ConflictPolicy before = policyFor(projectId);
        overrides.put(projectId, policy);
        if (before != policy) {
            fire(projectId, policy);
        }
    }

    /** Removes a project's override so it inherits the default again, firing listeners if that changes it. */
    public void clearOverride(String projectId) {
        Objects.requireNonNull(projectId, "projectId");
        ConflictPolicy before = policyFor(projectId);
        overrides.remove(projectId);
        ConflictPolicy after = policyFor(projectId);
        if (before != after) {
            fire(projectId, after);
        }
    }

    public ConflictPolicy defaultPolicy() {
        return defaultPolicy;
    }

    /**
     * Changes the workspace default. Fires a listener notification for every project that inherits the default (has
     * no override) and whose effective policy therefore just changed — a {@code null} projectId marks the default
     * itself as the thing that moved, so a listener can refresh everything.
     */
    public void setDefaultPolicy(ConflictPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        if (this.defaultPolicy == policy) {
            return;
        }
        this.defaultPolicy = policy;
        fire(null, policy); // "the default changed" — every inheriting project's effective policy moved with it
    }

    /** A snapshot of the explicit overrides (project → policy); the default is not included. */
    public Map<String, ConflictPolicy> overrides() {
        return Map.copyOf(overrides);
    }

    /**
     * Subscribes to effective-policy changes. The callback receives the projectId and its new effective policy, or a
     * {@code null} projectId when the workspace default moved. Returns a handle that unsubscribes on close.
     */
    public AutoCloseable addListener(BiConsumer<String, ConflictPolicy> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void fire(String projectId, ConflictPolicy policy) {
        for (BiConsumer<String, ConflictPolicy> listener : listeners) {
            listener.accept(projectId, policy);
        }
    }
}
