package com.vellum.workbench.ui.session;

import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The persisted registry of {@link SavedServer} definitions (P3 saved-servers registry; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.3). Backs the Model Repositories tree's roots so a server
 * stays listed after Disconnect and across restarts, and can be re-connected from its stored coordinates. Persistence
 * is the workbench's plain preference store (no secrets — see {@link SavedServer}); the encoding is one
 * tab-delimited line per server, so it round-trips through a single preference string.
 *
 * <p>Mutations fire {@link #addListener registered listeners} (e.g. the view rebinds) so a save or removal shows up
 * without a reconnect. Static, workbench-wide state — there is one registry per workbench, like the session registry.
 */
public final class SavedServerRegistry {

    private static final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private SavedServerRegistry() {
    }

    /** Every saved server, in insertion order. */
    public static List<SavedServer> all() {
        List<SavedServer> servers = new ArrayList<>();
        String raw = VellumPreferences.getSavedServersCsv();
        if (raw == null || raw.isBlank()) {
            return servers;
        }
        for (String line : raw.split("\n")) {
            SavedServer server = decode(line);
            if (server != null) {
                servers.add(server);
            }
        }
        return servers;
    }

    /** The saved server with this {@code host:port}, or {@code null} if none is registered. */
    public static SavedServer find(String host, int port) {
        String key = host + ":" + port;
        for (SavedServer server : all()) {
            if (server.key().equals(key)) {
                return server;
            }
        }
        return null;
    }

    /** Adds {@code server}, or replaces the existing definition with the same {@code host:port}. Persists and notifies. */
    public static void upsert(SavedServer server) {
        List<SavedServer> servers = all();
        servers.removeIf(s -> s.key().equals(server.key()));
        servers.add(server);
        store(servers);
    }

    /** Removes the saved server with this {@code host:port}, if present. Persists and notifies. */
    public static void remove(String host, int port) {
        String key = host + ":" + port;
        List<SavedServer> servers = all();
        if (servers.removeIf(s -> s.key().equals(key))) {
            store(servers);
        }
    }

    /** Registers a listener fired whenever the registry changes (so the view can rebind). */
    public static void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private static void store(List<SavedServer> servers) {
        StringBuilder raw = new StringBuilder();
        for (SavedServer server : servers) {
            if (raw.length() > 0) {
                raw.append('\n');
            }
            raw.append(encode(server));
        }
        VellumPreferences.setSavedServersCsv(raw.toString());
        for (Runnable listener : listeners) {
            listener.run();
        }
    }

    private static String encode(SavedServer server) {
        // host \t port \t tls \t user — host and user cannot contain a tab or newline (they are addresses/usernames).
        return server.host() + '\t' + server.port() + '\t' + server.tls() + '\t'
                + (server.user() == null ? "" : server.user());
    }

    private static SavedServer decode(String line) {
        String[] parts = line.split("\t", -1);
        if (parts.length < 4) {
            return null;
        }
        try {
            return new SavedServer(parts[0], Integer.parseInt(parts[1]), Boolean.parseBoolean(parts[2]), parts[3]);
        } catch (NumberFormatException malformed) {
            return null;
        }
    }
}
