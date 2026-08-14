package com.vellum.workbench.ui.preferences;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.jface.preference.IPreferenceStore;

/**
 * Seeds the default {@link VellumPreferences} (registered via {@code org.eclipse.core.runtime.preferences}): a
 * localhost:8080 plaintext {@code admin} connection (matching the bundled Local Vellum) and realtime updates on.
 */
public final class VellumPreferenceInitializer extends AbstractPreferenceInitializer {

    @Override
    public void initializeDefaultPreferences() {
        IPreferenceStore store = VellumPreferences.store();
        store.setDefault(VellumPreferences.SERVER_HOST, "localhost");
        store.setDefault(VellumPreferences.SERVER_PORT, 8080);
        store.setDefault(VellumPreferences.SERVER_TLS, false);
        store.setDefault(VellumPreferences.SERVER_USER, "admin");
        store.setDefault(VellumPreferences.REALTIME_ENABLED, true);
        store.setDefault(VellumPreferences.REALTIME_ADMISSION, "immediate"); // preserve apply-on-arrival by default
    }
}
