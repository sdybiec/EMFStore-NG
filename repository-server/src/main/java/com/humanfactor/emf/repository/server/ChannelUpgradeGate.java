package com.humanfactor.emf.repository.server;

import java.util.Objects;
import java.util.Set;

/**
 * The two checks every WebSocket upgrade in this server makes before anything else: which project the path names, and
 * whether the browser {@code Origin} is allowed to upgrade at all.
 *
 * <h2>Why this is one class and not a copy per channel</h2>
 * The origin check is anti-CSWSH, so it is security logic, and it was written once for the presence socket. When the
 * speculation socket arrived it needed the identical rule — and a security rule in two places is a rule that diverges:
 * the next correction lands on one copy, both keep passing their own tests, and the channel nobody was looking at
 * becomes the way in. Sharing it means one place to correct and one place to falsify.
 *
 * <p>Deliberately channel-neutral and dependency-free: it takes the strings a servlet already has, so it is unit
 * testable without a container and holds no knowledge of presence, speculation, or whatever comes next.
 */
public final class ChannelUpgradeGate {

    private ChannelUpgradeGate() {
    }

    /**
     * The project id in {@code <prefix>{projectId}}, or {@code null} if {@code path} is not that shape — in which case
     * the servlet must refuse the upgrade rather than guess.
     */
    public static String projectIdFrom(String path, String prefix) {
        Objects.requireNonNull(prefix, "prefix");
        if (path == null || !path.startsWith(prefix)) {
            return null;
        }
        String rest = path.substring(prefix.length());
        return rest.isEmpty() ? null : rest;
    }

    /**
     * Whether an upgrade carrying this {@code origin} may proceed.
     *
     * <p>A browser always sends {@code Origin} on a WebSocket upgrade, so the absence of the header identifies a
     * non-browser client (the RCP/CLI over {@code java.net.http}), which cannot be the victim of a cross-site forgery
     * and is always allowed. A <em>same-origin</em> upgrade — the {@code Origin}'s authority equals the request
     * {@code Host}, so it targets this very server — is inherently safe and allowed even with an empty allowlist; that
     * is the desktop / server-serves-the-SPA case. Any other origin must be allow-listed explicitly.
     */
    public static boolean originAllowed(String origin, String host, Set<String> allowedOrigins) {
        Objects.requireNonNull(allowedOrigins, "allowedOrigins");
        if (origin == null) {
            return true; // not a browser
        }
        return isSameOrigin(origin, host) || allowedOrigins.contains(origin);
    }

    /** True when {@code origin} targets this very server — its authority (host:port) equals the request {@code Host}. */
    private static boolean isSameOrigin(String origin, String host) {
        if (host == null || origin == null) {
            return false;
        }
        int schemeEnd = origin.indexOf("://");
        return schemeEnd >= 0 && origin.substring(schemeEnd + 3).equals(host);
    }
}
