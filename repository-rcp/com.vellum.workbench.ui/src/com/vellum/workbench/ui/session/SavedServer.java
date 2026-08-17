package com.vellum.workbench.ui.session;

/**
 * A persisted server definition (P3 saved-servers registry; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.3): the coordinates of a server the user has connected to,
 * kept across disconnect and restart so its root stays in the Model Repositories tree — connected or not — and can be
 * re-connected without re-typing the address. Carries <b>no secret</b>: the username is a convenience default, and a
 * password (when remembered) lives only in the platform's encrypted secure storage, never with this definition.
 *
 * @param host the server host
 * @param port the server port
 * @param tls  whether the connection uses TLS
 * @param user the last username used (a prefill convenience, not a credential)
 */
public record SavedServer(String host, int port, boolean tls, String user) {

    /** The stable identity of a saved server — {@code host:port} — used to match a live session to its definition. */
    public String key() {
        return host + ":" + port;
    }

    /** The display label for the server root: {@code host:port}. */
    public String label() {
        return key();
    }
}
