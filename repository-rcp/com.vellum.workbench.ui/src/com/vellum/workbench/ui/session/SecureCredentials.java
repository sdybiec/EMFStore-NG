package com.vellum.workbench.ui.session;

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;

/**
 * Stores connection passwords in the platform's <b>encrypted secure storage</b> (Equinox {@code secure-storage}),
 * never in the plain {@link com.vellum.workbench.ui.preferences.VellumPreferences preference store} (drill-down
 * {@code vellum-rcp-preferences.md}). Only used when the user opts in via
 * {@link com.vellum.workbench.ui.preferences.VellumPreferences#REMEMBER_PASSWORD}. Keyed by {@code host:port|user}, so
 * different accounts and servers do not collide. Every operation is best-effort — a secure-storage failure (locked,
 * unavailable) must never block or break a connect.
 */
public final class SecureCredentials {

    private static final String NODE = "com.vellum.workbench.ui/servers";

    private SecureCredentials() {
    }

    private static String key(String host, int port, String user) {
        return host + ":" + port + "|" + user;
    }

    /** Remember {@code password} for this server/account (encrypted). No-op if secure storage is unavailable. */
    public static void store(String host, int port, String user, String password) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null) {
            return;
        }
        try {
            root.node(NODE).put(key(host, port, user), password, true); // true ⇒ encrypt at rest
            root.flush();
        } catch (StorageException | java.io.IOException | RuntimeException ignored) {
            // best-effort: never fail a connect over secure storage
        }
    }

    /** The remembered password for this server/account, or {@code null} if none is stored or storage is unavailable. */
    public static String load(String host, int port, String user) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null) {
            return null;
        }
        try {
            return root.node(NODE).get(key(host, port, user), null);
        } catch (StorageException | RuntimeException failed) {
            return null;
        }
    }

    /** Forget any remembered password for this server/account (called when the user turns remembering off). */
    public static void clear(String host, int port, String user) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null) {
            return;
        }
        try {
            root.node(NODE).remove(key(host, port, user));
        } catch (RuntimeException ignored) {
            // best-effort
        }
    }
}
