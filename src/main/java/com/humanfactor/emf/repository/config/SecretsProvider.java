package com.humanfactor.emf.repository.config;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Resolves secrets — DB passwords, TLS keystore passwords, the keyring master — by logical name, kept
 * <b>out of config files and images</b> (production-readiness PROD-06). The default binding reads injected
 * environment ({@code VELLUM_SECRET_<NAME>}); a Vault/KMS binding implements the same one-method seam. Values
 * are returned as {@code char[]} so a caller can wipe them after use, and are never logged.
 */
public interface SecretsProvider {

    /** The secret for {@code name}, or empty if this provider does not hold it. */
    Optional<char[]> find(String name);

    /** The secret for {@code name}, or a {@link ConfigException} if absent. Returns a fresh copy each call. */
    default char[] require(String name) {
        return find(name).map(char[]::clone)
                .orElseThrow(() -> new ConfigException("missing required secret: " + name));
    }

    /** Reads injected environment: secret {@code db.password} → {@code VELLUM_SECRET_DB_PASSWORD}. */
    static SecretsProvider env() {
        return env(System.getenv());
    }

    /** As {@link #env()}, over an explicit environment map (for tests). */
    static SecretsProvider env(Map<String, String> env) {
        return name -> Optional.ofNullable(env.get(envVar(name))).map(String::toCharArray);
    }

    /** An in-memory provider (for tests / programmatic wiring). */
    static SecretsProvider map(Map<String, char[]> secrets) {
        return name -> Optional.ofNullable(secrets.get(name)).map(char[]::clone);
    }

    /** A provider that holds nothing — every {@code require} fails (a safe default before wiring). */
    static SecretsProvider none() {
        return name -> Optional.empty();
    }

    /** The env var for a secret name: a leading {@code vellum.} is dropped, so {@code vellum.db.password}
     * → {@code VELLUM_SECRET_DB_PASSWORD}. */
    static String envVar(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.startsWith("vellum.")) {
            n = n.substring("vellum.".length());
        }
        return "VELLUM_SECRET_" + n.toUpperCase(Locale.ROOT).replace('.', '_').replace('-', '_');
    }
}
