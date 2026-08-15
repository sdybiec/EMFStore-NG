package com.vellum.workbench.ui.session;

import java.net.URI;

/**
 * Resolves the operator <b>admin</b> base URI for a repository connection. Vellum serves its admin control surface
 * ({@code /admin/*}, spec §13) on a <em>separate</em> port from the client-facing repository endpoint — the
 * {@link com.vellum.workbench.ui.session.RepositorySession}'s {@code baseUri} is the repository port, so an
 * {@code AdminHttpClient} built against it cannot reach {@code /admin/*} (the request 404s with "no route").
 *
 * <p>The embedded Local Vellum picks a random admin port, which the app layer publishes here as it launches the child
 * ({@link #setEmbedded}); a remote server's admin port is a deployment choice the operator supplies at sign-in,
 * defaulting to the standard {@link #DEFAULT_ADMIN_PORT}.
 */
public final class OperatorEndpoints {

    /** The standalone {@code vellum.admin.port} default — the fallback guess for a server we did not launch. */
    public static final int DEFAULT_ADMIN_PORT = 8081;

    private static volatile URI embeddedRepositoryBase;
    private static volatile URI embeddedAdminBase;

    private OperatorEndpoints() {
    }

    /** Publishes the embedded Local Vellum's admin endpoint (its random admin port is otherwise unknowable to the UI). */
    public static void setEmbedded(URI repositoryBase, URI adminBase) {
        embeddedRepositoryBase = repositoryBase;
        embeddedAdminBase = adminBase;
    }

    /** Clears the embedded mapping when the local server is torn down. */
    public static void clearEmbedded() {
        embeddedRepositoryBase = null;
        embeddedAdminBase = null;
    }

    /**
     * The best-known admin base URI for a connection whose repository base is {@code repositoryBase}: the published
     * embedded endpoint when it matches, otherwise the same host with {@link #DEFAULT_ADMIN_PORT} — a guess the
     * operator can correct at sign-in.
     */
    public static URI adminBaseFor(URI repositoryBase) {
        URI embeddedRepo = embeddedRepositoryBase;
        URI embeddedAdmin = embeddedAdminBase;
        if (embeddedAdmin != null && embeddedRepo != null && embeddedRepo.equals(repositoryBase)) {
            return embeddedAdmin;
        }
        String scheme = repositoryBase.getScheme() == null ? "http" : repositoryBase.getScheme();
        String host = repositoryBase.getHost() == null ? "localhost" : repositoryBase.getHost();
        return URI.create(scheme + "://" + host + ":" + DEFAULT_ADMIN_PORT);
    }
}
