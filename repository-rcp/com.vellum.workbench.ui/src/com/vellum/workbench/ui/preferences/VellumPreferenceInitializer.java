package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.IPreferenceStore;

/**
 * Seeds the default {@link VellumPreferences} into {@code DefaultScope} (registered via
 * {@code org.eclipse.core.runtime.preferences}). Every setting the workbench reads has a default here, so a read
 * always resolves and <em>Restore&nbsp;Defaults</em> returns to these values. Defaults preserve the workbench's
 * historical hardcoded behaviour: a localhost:8080 plaintext {@code admin} connection (the bundled Local Vellum),
 * realtime updates on and applied immediately, and the change-tree tuning that used to be literals in the widgets.
 */
public final class VellumPreferenceInitializer extends org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer {

    @Override
    public void initializeDefaultPreferences() {
        IPreferenceStore store = VellumPreferences.store();

        // Connection
        store.setDefault(VellumPreferences.SERVER_HOST, "localhost");
        store.setDefault(VellumPreferences.SERVER_PORT, 8080);
        store.setDefault(VellumPreferences.SERVER_TLS, false);
        store.setDefault(VellumPreferences.SERVER_USER, "admin");
        store.setDefault(VellumPreferences.CONNECT_TIMEOUT_MS, 10_000);
        store.setDefault(VellumPreferences.AUTO_RECONNECT, false);
        store.setDefault(VellumPreferences.REMEMBER_PASSWORD, false);

        // Real-time & Sync
        store.setDefault(VellumPreferences.REALTIME_ENABLED, true);
        store.setDefault(VellumPreferences.REALTIME_ADMISSION, VellumPreferences.ADMISSION_IMMEDIATE);
        store.setDefault(VellumPreferences.PRESENCE_ENABLED, true);
        store.setDefault(VellumPreferences.PRESENCE_HEARTBEAT_SEC, 20); // matches the kit transport's historical default
        store.setDefault(VellumPreferences.AUTO_UPDATE_DEBOUNCE_MS, 400);
        store.setDefault(VellumPreferences.AUTO_DRAIN_ON_CONNECT, true);

        // Change views
        store.setDefault(VellumPreferences.CHANGE_AUTO_EXPAND_LIMIT, 200); // was ChangeTree.AUTO_EXPAND_LIMIT
        store.setDefault(VellumPreferences.CHANGE_LAZY_THRESHOLD, 1_000);
        store.setDefault(VellumPreferences.CHANGE_SHOW_TYPE_ICONS, true);
        store.setDefault(VellumPreferences.CHANGE_NAME_DISPLAY, VellumPreferences.NAME_DISPLAY_NAME);
        store.setDefault(VellumPreferences.CHANGE_REMEMBER_FILTER, false);

        // Attachments
        store.setDefault(VellumPreferences.BLOB_OPEN_EXTERNAL, true);
        store.setDefault(VellumPreferences.BLOB_CACHE_MAX_MB, 256);

        // Local Vellum (embedded server) — jdk preserves the lean Local-Vellum default the launcher used
        store.setDefault(VellumPreferences.LOCAL_HTTP_PROVIDER, VellumPreferences.PROVIDER_JDK);
        store.setDefault(VellumPreferences.LOCAL_PORT, 0); // 0 = launcher default
        store.setDefault(VellumPreferences.LOCAL_AUTO_START, false);
        store.setDefault(VellumPreferences.LOCAL_DATA_DIR, "");

        // Diagnostics
        store.setDefault(VellumPreferences.DIAG_TRACE_ENABLED, false);

        // Appearance
        store.setDefault(VellumPreferences.DATE_FORMAT, VellumPreferences.DATE_RELATIVE);
    }
}
