package com.vellum.workbench.ui.preferences;

import com.humanfactor.emf.repository.clientkit.host.KeyValueStore;
import java.util.Arrays;
import java.util.List;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.osgi.service.prefs.BackingStoreException;

/**
 * The workbench binding of the SDK's {@link KeyValueStore} over an instance-scoped {@link IEclipsePreferences} node —
 * the one place the conflict-policy manager's persistence touches Eclipse preferences (ADR&nbsp;0011 phase 2). Every
 * write is best-effort: the backing-store failure is swallowed here (the manager's in-memory choice always stands this
 * session), and an unreadable node reports no keys.
 */
public final class EclipsePreferenceStore implements KeyValueStore {

    private final IEclipsePreferences node;

    public EclipsePreferenceStore(IEclipsePreferences node) {
        this.node = node;
    }

    @Override
    public String get(String key, String defaultValue) {
        return node.get(key, defaultValue);
    }

    @Override
    public void put(String key, String value) {
        try {
            node.put(key, value);
        } catch (RuntimeException cannotStore) {
            // e.g. an odd id the backing store rejects — the in-memory choice still stands
        }
    }

    @Override
    public void remove(String key) {
        try {
            node.remove(key);
        } catch (RuntimeException cannotRemove) {
            // best-effort
        }
    }

    @Override
    public List<String> keys() {
        try {
            return Arrays.asList(node.keys());
        } catch (BackingStoreException | RuntimeException cannotEnumerate) {
            return List.of(); // unreadable — start from the default; choices are recreated as the user sets them
        }
    }

    @Override
    public void clear() {
        try {
            node.clear();
        } catch (BackingStoreException | RuntimeException cannotClear) {
            // best-effort
        }
    }

    @Override
    public void flush() {
        try {
            node.flush();
        } catch (BackingStoreException | RuntimeException cannotPersist) {
            // the in-memory choice still stands for this session; it just may not survive a restart
        }
    }
}
