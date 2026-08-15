package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.client.workspace.credential.CredentialStore;
import com.humanfactor.emf.repository.client.workspace.credential.Secret;
import java.util.Optional;
import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;

/**
 * The workbench's {@link CredentialStore} binding: the client SDK's credential SPI backed by the platform's encrypted
 * Equinox secure storage. Implementing the SPI (rather than a parallel ad-hoc mechanism) puts the workbench's
 * "remember my password" on the <em>same seam</em> as the SDK's keychain and encrypted-file stores — one credential
 * abstraction, one set of semantics — so the workbench and a headless SDK client store secrets the same way.
 *
 * <p>Passwords are only kept here when the user opts in via
 * {@link com.vellum.workbench.ui.preferences.VellumPreferences#REMEMBER_PASSWORD}; they are encrypted at rest by
 * Equinox and never written to the plain preference store. Keyed by {@code (serverId, username)} per the SPI, where the
 * workbench's {@code serverId} is {@code host:port} ({@link #serverId}). Every operation is best-effort — a
 * secure-storage failure must never block or break a connect.
 */
public final class EquinoxSecureCredentialStore implements CredentialStore {

    // Same node + key shape the workbench used before this became an SPI binding, so already-remembered passwords
    // keep resolving: key = "host:port|user" under this node.
    private static final String NODE = "com.vellum.workbench.ui/servers";

    private static final EquinoxSecureCredentialStore INSTANCE = new EquinoxSecureCredentialStore();

    public static EquinoxSecureCredentialStore get() {
        return INSTANCE;
    }

    private EquinoxSecureCredentialStore() {
    }

    /** The workbench's opaque server identity for the SPI: {@code host:port}. */
    public static String serverId(String host, int port) {
        return host + ":" + port;
    }

    private static String key(String serverId, String username) {
        return serverId + "|" + username;
    }

    // ---- CredentialStore SPI ----

    @Override
    public void store(String serverId, String username, Secret secret) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null || secret == null) {
            return;
        }
        try {
            root.node(NODE).put(key(serverId, username), new String(secret.value()), true); // true ⇒ encrypt at rest
            root.flush();
        } catch (StorageException | java.io.IOException | RuntimeException ignored) {
            // best-effort: never fail a connect over secure storage
        }
    }

    @Override
    public Optional<Secret> load(String serverId, String username) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null) {
            return Optional.empty();
        }
        try {
            String stored = root.node(NODE).get(key(serverId, username), null);
            return stored == null ? Optional.empty() : Optional.of(new Secret(stored.toCharArray()));
        } catch (StorageException | RuntimeException failed) {
            return Optional.empty();
        }
    }

    @Override
    public void delete(String serverId, String username) {
        ISecurePreferences root = SecurePreferencesFactory.getDefault();
        if (root == null) {
            return;
        }
        try {
            root.node(NODE).remove(key(serverId, username));
        } catch (RuntimeException ignored) {
            // best-effort
        }
    }

    // ---- workbench-friendly wrappers (keep Secret/serverId handling out of the UI call sites) ----

    /** The remembered password for {@code host:port} / {@code user}, or {@code null} if none is stored. */
    public String loadPassword(String host, int port, String user) {
        return load(serverId(host, port), user).map(secret -> new String(secret.value())).orElse(null);
    }

    /** Remember {@code password} for {@code host:port} / {@code user} (encrypted). */
    public void rememberPassword(String host, int port, String user, String password) {
        store(serverId(host, port), user, new Secret(password.toCharArray()));
    }

    /** Forget any remembered password for {@code host:port} / {@code user}. */
    public void forgetPassword(String host, int port, String user) {
        delete(serverId(host, port), user);
    }
}
