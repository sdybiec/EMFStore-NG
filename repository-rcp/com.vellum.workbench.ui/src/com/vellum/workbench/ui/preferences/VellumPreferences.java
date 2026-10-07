package com.vellum.workbench.ui.preferences;

import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.ui.preferences.ScopedPreferenceStore;

/**
 * The Vellum Workbench's persisted preferences (drill-down {@code vellum-rcp-preferences.md}). A single instance-scoped
 * ({@link InstanceScope}, i.e. per-workspace) store keyed on this bundle, so values survive restarts; defaults live in
 * {@link org.eclipse.core.runtime.preferences.DefaultScope} (seeded by {@link VellumPreferenceInitializer}) so
 * <em>Restore&nbsp;Defaults</em> works and every read falls back cleanly. The typed {@code getX()}/{@code setX()}
 * accessors are the single way the rest of the workbench reads or writes a setting: no code outside this class and
 * {@link VellumPreferenceInitializer} (which must seed defaults through the store itself) pairs {@link #store()} with
 * a key constant. {@code VellumPreferencesRawKeyAccessTest} enforces that.
 *
 * <p>It is a test rather than a sentence because the sentence was here, as a claim, while six raw-key reads were live.
 * Two of them were the only readers of their setting, which left {@link #isRealtimeEnabled()} and {@link #getAdmission()}
 * with no callers at all — and that is how the drift surfaced: a sweep for public methods nothing calls. An orphaned
 * accessor is what a bypassed one looks like from outside.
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
    /**
     * What to do when a connect would send the password in cleartext — i.e. non-TLS to a non-loopback host (spec §13):
     * {@link #PLAINTEXT_SILENT} allow without comment, {@link #PLAINTEXT_WARN} confirm first (the default),
     * {@link #PLAINTEXT_REFUSE} block it. A loopback host (Local Vellum) and any TLS connection are always allowed.
     */
    public static final String CONNECT_PLAINTEXT_POLICY = "vellum.connect.plaintextPolicy";
    public static final String PLAINTEXT_SILENT = "silent";
    public static final String PLAINTEXT_WARN = "warn";
    public static final String PLAINTEXT_REFUSE = "refuse";
    /**
     * Internal state (no page): the persisted saved-servers registry (P3), one tab-delimited server per line. Written
     * only through {@link com.vellum.workbench.ui.session.SavedServerRegistry}; carries no secret (see SavedServer).
     */
    public static final String SAVED_SERVERS = "vellum.servers.saved";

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
    /**
     * Participate in speculative previews (offline-client spec §10.6): see peers' uncommitted edits forming, and
     * show them yours.
     *
     * <p><b>Defaults to off, unlike presence.</b> Presence publishes a pointer — who you are and which element you
     * are on. This publishes your <em>uncommitted operations</em>: your work-in-progress, to everyone holding READ on
     * the project, before you have decided it is worth committing. A default that shared a user's drafts without
     * their having chosen to would be the wrong default however useful the feature is.
     *
     * <p>It is one flag for both directions on purpose. A receive-only setting would let someone watch everyone
     * else's drafts while publishing none of their own, which is not a thing to be able to turn on quietly.
     */
    public static final String SPECULATION_ENABLED = "vellum.speculation.enabled";

    // ---- Change views (Commit / Update / Compare) ----
    public static final String CHANGE_AUTO_EXPAND_LIMIT = "vellum.changes.autoExpandLimit";
    public static final String CHANGE_SHOW_TYPE_ICONS = "vellum.changes.showTypeIcons";
    /** How an affected element is labelled: {@link #NAME_DISPLAY_NAME}, {@link #NAME_DISPLAY_ID}, or {@link #NAME_DISPLAY_BOTH}. */
    public static final String CHANGE_NAME_DISPLAY = "vellum.changes.nameDisplay";
    public static final String NAME_DISPLAY_NAME = "name";
    public static final String NAME_DISPLAY_ID = "id";
    public static final String NAME_DISPLAY_BOTH = "nameAndId";
    public static final String CHANGE_REMEMBER_FILTER = "vellum.changes.rememberFilter";
    /** Internal state (no page): the last filter text, persisted only while {@link #CHANGE_REMEMBER_FILTER} is on. */
    public static final String CHANGE_LAST_FILTER = "vellum.changes.lastFilter";

    // ---- Editing (model editors) ----
    /**
     * What an undo does to the rest of the undo history when an edit has been recorded on top of the entry it is
     * undoing — which happens when something edits the model outside the editor's commands.
     * {@link #UNDO_DISCARD_HISTORY} (the default) stops offering undos it can no longer honour as a removal;
     * {@link #UNDO_KEEP_COMPENSATING} keeps them and records a reversing edit each time instead.
     *
     * <p>Written through to {@code CommandStackChangeRecorder.undoAfterDivergence}, which is where the trade-off
     * is documented: the default keeps inverse pairs out of the pending change set, the alternative keeps the
     * user's history. Neither is free, which is why this is a setting and not a decision.
     */
    public static final String UNDO_AFTER_DIVERGENCE = "vellum.editing.undoAfterDivergence";
    public static final String UNDO_DISCARD_HISTORY = "discardHistory";
    public static final String UNDO_KEEP_COMPENSATING = "keepCompensating";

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

    // ---- typed accessors: the only way callers read or write settings ----

    public static String getHost() { return STORE.getString(SERVER_HOST); }

    public static int getPort() { return STORE.getInt(SERVER_PORT); }

    public static boolean isTls() { return STORE.getBoolean(SERVER_TLS); }

    public static String getUser() { return STORE.getString(SERVER_USER); }

    /**
     * Persists the connection a successful Connect used, so the next one prefills it. Never the password — that goes
     * to the platform's encrypted secure storage, and only when {@link #REMEMBER_PASSWORD} is on.
     */
    public static void setConnection(String host, int port, boolean tls, String user) {
        STORE.setValue(SERVER_HOST, host == null ? "" : host);
        STORE.setValue(SERVER_PORT, port);
        STORE.setValue(SERVER_TLS, tls);
        STORE.setValue(SERVER_USER, user == null ? "" : user);
    }

    public static int getConnectTimeoutMs() { return STORE.getInt(CONNECT_TIMEOUT_MS); }

    public static boolean isAutoReconnect() { return STORE.getBoolean(AUTO_RECONNECT); }

    public static boolean isRememberPassword() { return STORE.getBoolean(REMEMBER_PASSWORD); }

    /** The cleartext-password policy: {@link #PLAINTEXT_SILENT}, {@link #PLAINTEXT_WARN}, or {@link #PLAINTEXT_REFUSE}. */
    public static String getPlaintextPolicy() { return STORE.getString(CONNECT_PLAINTEXT_POLICY); }

    public static boolean isRealtimeEnabled() { return STORE.getBoolean(REALTIME_ENABLED); }

    /** Persists the realtime toggle, so the choice survives a restart (reconciled at {@code postStartup}). */
    public static void setRealtimeEnabled(boolean enabled) { STORE.setValue(REALTIME_ENABLED, enabled); }

    public static String getAdmission() { return STORE.getString(REALTIME_ADMISSION); }

    public static boolean isPresenceEnabled() { return STORE.getBoolean(PRESENCE_ENABLED); }

    public static int getPresenceHeartbeatSeconds() { return STORE.getInt(PRESENCE_HEARTBEAT_SEC); }

    /** Whether the user participates in speculative previews — see {@link #SPECULATION_ENABLED} for why it is one flag. */
    public static boolean isSpeculationEnabled() { return STORE.getBoolean(SPECULATION_ENABLED); }

    public static int getChangeAutoExpandLimit() { return STORE.getInt(CHANGE_AUTO_EXPAND_LIMIT); }

    public static boolean isChangeShowTypeIcons() { return STORE.getBoolean(CHANGE_SHOW_TYPE_ICONS); }

    public static String getChangeNameDisplay() { return STORE.getString(CHANGE_NAME_DISPLAY); }

    public static boolean isChangeRememberFilter() { return STORE.getBoolean(CHANGE_REMEMBER_FILTER); }

    /** The remembered filter text (empty when {@link #CHANGE_REMEMBER_FILTER} is off or nothing is stored). */
    public static String getChangeLastFilter() {
        return isChangeRememberFilter() ? STORE.getString(CHANGE_LAST_FILTER) : "";
    }

    /** Persist the last filter text, but only while the user asked us to remember it. */
    public static void setChangeLastFilter(String text) {
        if (isChangeRememberFilter()) {
            STORE.setValue(CHANGE_LAST_FILTER, text == null ? "" : text);
        }
    }

    /** The raw encoded saved-servers registry; parsed by {@code SavedServerRegistry}. Empty when none are saved. */
    public static String getSavedServersCsv() { return STORE.getString(SAVED_SERVERS); }

    /** Persists the raw encoded saved-servers registry (written only by {@code SavedServerRegistry}). */
    public static void setSavedServersCsv(String encoded) { STORE.setValue(SAVED_SERVERS, encoded == null ? "" : encoded); }

    /**
     * The undo-after-divergence policy: {@link #UNDO_DISCARD_HISTORY} or {@link #UNDO_KEEP_COMPENSATING}.
     *
     * <p>Returns the stored string rather than the recorder's enum on purpose: this bundle is the workbench UI and
     * knows nothing about {@code repository-clientkit-emf}, which is where that enum lives. The mapping happens in
     * {@code com.vellum.workbench.emf}, which depends on both.
     */
    public static String getUndoAfterDivergence() { return STORE.getString(UNDO_AFTER_DIVERGENCE); }

    /**
     * Persists the undo-after-divergence policy.
     *
     * <p>The preference page writes it through its field editor, which is why the workbench has no other caller;
     * this exists so that anything else needing to set it — the UI test that drives the setting end to end —
     * does not have to pair {@link #store()} with the key, which is the one thing this class exists to prevent.
     * An unrecognised value is stored as given and read back as {@link #UNDO_DISCARD_HISTORY} by the consumer,
     * which is the safe direction.
     */
    public static void setUndoAfterDivergence(String policy) {
        STORE.setValue(UNDO_AFTER_DIVERGENCE, policy == null ? UNDO_DISCARD_HISTORY : policy);
    }

    public static String getLocalHttpProvider() { return STORE.getString(LOCAL_HTTP_PROVIDER); }

    public static int getLocalPort() { return STORE.getInt(LOCAL_PORT); }

    public static boolean isLocalAutoStart() { return STORE.getBoolean(LOCAL_AUTO_START); }

    public static String getLocalDataDir() { return STORE.getString(LOCAL_DATA_DIR); }
}
