package com.vellum.workbench.ui.preferences;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.ui.preferences.ScopedPreferenceStore;

/**
 * The Vellum Workbench's persisted preferences (drill-down {@code vellum-rcp-preferences.md}). A single instance-scoped
 * ({@link InstanceScope}, i.e. per-workspace) store keyed on this bundle, so values survive restarts; defaults live in
 * {@link org.eclipse.core.runtime.preferences.DefaultScope} (seeded by {@link VellumPreferenceInitializer}) so
 * <em>Restore&nbsp;Defaults</em> works and every read falls back cleanly. The typed {@code getX()} accessors are the
 * single way the rest of the workbench reads a setting — no code reads the store by raw key.
 *
 * <p>Never stored here: secrets. The default {@link #SERVER_USER username} is a convenience, but a password is only
 * ever kept (when the user opts in via {@link #REMEMBER_PASSWORD}) in the platform's encrypted secure storage, never in
 * this plain preference file. Settings that are really SDK/kit knobs (presence heartbeat, blob cache, the embedded
 * server) are surfaced here only as a UI front-end and written through to the kit at use time, so the headless CLI and
 * the workbench never disagree about a value.
 */
public final class VellumPreferences {

    /** Instance-scope node for the preferences (the bundle symbolic name). */
    public static final String PLUGIN_ID = "com.vellum.workbench.ui";

    // ---- Connection (root page) ----
    public static final String SERVER_HOST = "vellum.server.host";
    public static final String SERVER_PORT = "vellum.server.port";
    public static final String SERVER_TLS = "vellum.server.tls";
    public static final String SERVER_USER = "vellum.server.user";
    public static final String CONNECT_TIMEOUT_MS = "vellum.connect.timeoutMs";
    public static final String AUTO_RECONNECT = "vellum.connect.autoReconnectOnStartup";
    /** Opt-in to remember the connection password in the platform's encrypted secure storage (never this store). */
    public static final String REMEMBER_PASSWORD = "vellum.connect.rememberPassword";

    // ---- Real-time & Sync ----
    /** Whether realtime auto-update is on; the persisted source of truth for the toggle and {@code AutoUpdateService}. */
    public static final String REALTIME_ENABLED = "vellum.realtime.enabled";
    /**
     * When a realtime update may land (ADR 0006 §10.4): {@link #ADMISSION_IMMEDIATE} applies a peer's commit at once
     * (the default); {@link #ADMISSION_DEFER} holds it back while the local project has uncommitted edits and
     * re-attempts after the next commit/revert, so an incoming change never lands mid-edit.
     */
    public static final String REALTIME_ADMISSION = "vellum.realtime.admission";
    public static final String ADMISSION_IMMEDIATE = "immediate";
    public static final String ADMISSION_DEFER = "defer";
    public static final String PRESENCE_ENABLED = "vellum.presence.enabled";
    public static final String PRESENCE_HEARTBEAT_SEC = "vellum.presence.heartbeatSeconds";
    public static final String AUTO_UPDATE_DEBOUNCE_MS = "vellum.realtime.debounceMs";
    public static final String AUTO_DRAIN_ON_CONNECT = "vellum.sync.autoDrainOnConnect";

    // ---- Change views (Commit / Update / Compare) ----
    public static final String CHANGE_AUTO_EXPAND_LIMIT = "vellum.changes.autoExpandLimit";
    public static final String CHANGE_LAZY_THRESHOLD = "vellum.changes.lazyThreshold";
    public static final String CHANGE_SHOW_TYPE_ICONS = "vellum.changes.showTypeIcons";
    /** How an affected element is labelled: {@link #NAME_DISPLAY_NAME}, {@link #NAME_DISPLAY_ID}, or {@link #NAME_DISPLAY_BOTH}. */
    public static final String CHANGE_NAME_DISPLAY = "vellum.changes.nameDisplay";
    public static final String NAME_DISPLAY_NAME = "name";
    public static final String NAME_DISPLAY_ID = "id";
    public static final String NAME_DISPLAY_BOTH = "nameAndId";
    public static final String CHANGE_REMEMBER_FILTER = "vellum.changes.rememberFilter";

    // ---- Attachments ----
    public static final String BLOB_OPEN_EXTERNAL = "vellum.blobs.openExternal";
    public static final String BLOB_CACHE_MAX_MB = "vellum.blobs.cacheMaxMb";

    // ---- Local Vellum (embedded server) ----
    /** {@code auto} | {@code jdk} | {@code jetty}; written through to the child-process launcher. */
    public static final String LOCAL_HTTP_PROVIDER = "vellum.local.httpProvider";
    public static final String PROVIDER_AUTO = "auto";
    public static final String PROVIDER_JDK = "jdk";
    public static final String PROVIDER_JETTY = "jetty";
    /** Embedded-server port; {@code 0} means "let the launcher choose its default". */
    public static final String LOCAL_PORT = "vellum.local.port";
    public static final String LOCAL_AUTO_START = "vellum.local.autoStart";
    /** Embedded-server data directory; empty means the managed default location. */
    public static final String LOCAL_DATA_DIR = "vellum.local.dataDir";

    // ---- Diagnostics ----
    public static final String DIAG_TRACE_ENABLED = "vellum.diag.traceEnabled";

    // ---- Appearance ----
    /** Timestamp rendering: {@link #DATE_RELATIVE}, {@link #DATE_ABSOLUTE}, or {@link #DATE_ISO}. */
    public static final String DATE_FORMAT = "vellum.ui.dateFormat";
    public static final String DATE_RELATIVE = "relative";
    public static final String DATE_ABSOLUTE = "absolute";
    public static final String DATE_ISO = "iso";

    private static final ScopedPreferenceStore STORE = new ScopedPreferenceStore(InstanceScope.INSTANCE, PLUGIN_ID);

    private VellumPreferences() {
    }

    /** The backing store — used by the field-editor pages and to register {@link #addListener listeners}. */
    public static IPreferenceStore store() {
        return STORE;
    }

    /** Observe live preference changes (e.g. to re-render open change trees without a restart). */
    public static void addListener(IPropertyChangeListener listener) {
        STORE.addPropertyChangeListener(listener);
    }

    public static void removeListener(IPropertyChangeListener listener) {
        STORE.removePropertyChangeListener(listener);
    }

    // ---- typed accessors: the only way callers read settings ----

    public static String getHost() { return STORE.getString(SERVER_HOST); }

    public static int getPort() { return STORE.getInt(SERVER_PORT); }

    public static boolean isTls() { return STORE.getBoolean(SERVER_TLS); }

    public static String getUser() { return STORE.getString(SERVER_USER); }

    public static int getConnectTimeoutMs() { return STORE.getInt(CONNECT_TIMEOUT_MS); }

    public static boolean isAutoReconnect() { return STORE.getBoolean(AUTO_RECONNECT); }

    public static boolean isRememberPassword() { return STORE.getBoolean(REMEMBER_PASSWORD); }

    public static boolean isRealtimeEnabled() { return STORE.getBoolean(REALTIME_ENABLED); }

    public static String getAdmission() { return STORE.getString(REALTIME_ADMISSION); }

    public static boolean isPresenceEnabled() { return STORE.getBoolean(PRESENCE_ENABLED); }

    public static int getPresenceHeartbeatSeconds() { return STORE.getInt(PRESENCE_HEARTBEAT_SEC); }

    public static int getAutoUpdateDebounceMs() { return STORE.getInt(AUTO_UPDATE_DEBOUNCE_MS); }

    public static boolean isAutoDrainOnConnect() { return STORE.getBoolean(AUTO_DRAIN_ON_CONNECT); }

    public static int getChangeAutoExpandLimit() { return STORE.getInt(CHANGE_AUTO_EXPAND_LIMIT); }

    public static int getChangeLazyThreshold() { return STORE.getInt(CHANGE_LAZY_THRESHOLD); }

    public static boolean isChangeShowTypeIcons() { return STORE.getBoolean(CHANGE_SHOW_TYPE_ICONS); }

    public static String getChangeNameDisplay() { return STORE.getString(CHANGE_NAME_DISPLAY); }

    public static boolean isChangeRememberFilter() { return STORE.getBoolean(CHANGE_REMEMBER_FILTER); }

    public static boolean isBlobOpenExternal() { return STORE.getBoolean(BLOB_OPEN_EXTERNAL); }

    public static int getBlobCacheMaxMb() { return STORE.getInt(BLOB_CACHE_MAX_MB); }

    public static String getLocalHttpProvider() { return STORE.getString(LOCAL_HTTP_PROVIDER); }

    public static int getLocalPort() { return STORE.getInt(LOCAL_PORT); }

    public static boolean isLocalAutoStart() { return STORE.getBoolean(LOCAL_AUTO_START); }

    public static String getLocalDataDir() { return STORE.getString(LOCAL_DATA_DIR); }

    public static boolean isDiagTraceEnabled() { return STORE.getBoolean(DIAG_TRACE_ENABLED); }

    public static String getDateFormat() { return STORE.getString(DATE_FORMAT); }
}
