package com.vellum.workbench.ui.preferences;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.ui.preferences.ScopedPreferenceStore;

/**
 * The workbench's persisted preferences (drill-down {@code vellum-rcp-scaffolding-and-shell.md}): the default server
 * connection the Connect dialog prefills, and the realtime-updates toggle. Backed by an instance-scoped store keyed on
 * this bundle, so the values survive restarts. Defaults are seeded by {@link VellumPreferenceInitializer} and edited
 * on the {@link VellumPreferencePage}.
 */
public final class VellumPreferences {

    /** Instance-scope node for the preferences (the bundle symbolic name). */
    public static final String PLUGIN_ID = "com.vellum.workbench.ui";

    public static final String SERVER_HOST = "vellum.server.host";
    public static final String SERVER_PORT = "vellum.server.port";
    public static final String SERVER_TLS = "vellum.server.tls";
    public static final String SERVER_USER = "vellum.server.user";
    /** Whether realtime auto-update is on; the persisted source of truth for the toggle and {@code AutoUpdateService}. */
    public static final String REALTIME_ENABLED = "vellum.realtime.enabled";
    /**
     * When a realtime update may land (ADR 0006 §10.4): {@code "immediate"} applies a peer's commit at once (the
     * default); {@code "defer"} holds it back while the local project has uncommitted edits and re-attempts after the
     * next commit/revert, so an incoming change never lands mid-edit.
     */
    public static final String REALTIME_ADMISSION = "vellum.realtime.admission";

    private static final ScopedPreferenceStore STORE = new ScopedPreferenceStore(InstanceScope.INSTANCE, PLUGIN_ID);

    private VellumPreferences() {
    }

    public static IPreferenceStore store() {
        return STORE;
    }
}
