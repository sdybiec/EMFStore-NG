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
        store.setDefault(VellumPreferences.CONNECT_PLAINTEXT_POLICY, VellumPreferences.PLAINTEXT_WARN);

        // Real-time & Sync
        store.setDefault(VellumPreferences.REALTIME_ENABLED, true);
        store.setDefault(VellumPreferences.REALTIME_ADMISSION, VellumPreferences.ADMISSION_IMMEDIATE);
        store.setDefault(VellumPreferences.PRESENCE_ENABLED, true);
        // Off, unlike presence: this one publishes the user's uncommitted operations, not a pointer to where they
        // are. Sharing somebody's drafts is a choice they make, not a default they discover.
        store.setDefault(VellumPreferences.SPECULATION_ENABLED, false);
        store.setDefault(VellumPreferences.PRESENCE_HEARTBEAT_SEC, 20); // matches the kit transport's historical default

        // Change views
        store.setDefault(VellumPreferences.CHANGE_AUTO_EXPAND_LIMIT, 200); // was ChangeTree.AUTO_EXPAND_LIMIT
        store.setDefault(VellumPreferences.CHANGE_SHOW_TYPE_ICONS, true);
        store.setDefault(VellumPreferences.CHANGE_NAME_DISPLAY, VellumPreferences.NAME_DISPLAY_NAME);
        store.setDefault(VellumPreferences.CHANGE_REMEMBER_FILTER, false);

        // Editing — the recorder's own default, so the preference changes nothing until a user changes it
        store.setDefault(VellumPreferences.UNDO_AFTER_DIVERGENCE, VellumPreferences.UNDO_DISCARD_HISTORY);

        // Local Vellum (embedded server) — jdk preserves the lean Local-Vellum default the launcher used
        store.setDefault(VellumPreferences.LOCAL_HTTP_PROVIDER, VellumPreferences.PROVIDER_JDK);
        store.setDefault(VellumPreferences.LOCAL_PORT, 0); // 0 = launcher default
        store.setDefault(VellumPreferences.LOCAL_AUTO_START, false);
        store.setDefault(VellumPreferences.LOCAL_DATA_DIR, "");
    }
}
