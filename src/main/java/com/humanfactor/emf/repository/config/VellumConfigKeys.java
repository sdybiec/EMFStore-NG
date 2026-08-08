package com.humanfactor.emf.repository.config;

import java.util.List;

/**
 * The registry of Vellum server configuration keys (production-readiness PROD-06) — the single source of
 * truth for boot validation ({@link #SCHEMA}) and the documented config reference
 * ({@code docs/config-reference.md}, generated from {@link ConfigSchema#toMarkdown()}). Secrets (DB password,
 * TLS keystore password, keyring master) are declared here but resolved through the {@link SecretsProvider},
 * never stored in a config source.
 */
public final class VellumConfigKeys {

    private VellumConfigKeys() {
    }

    // Store.
    public static final String DB_URL = "vellum.db.url";
    public static final String DB_USER = "vellum.db.user";
    public static final String DB_PASSWORD = "vellum.db.password";               // secret

    // Transport / TLS.
    public static final String HTTP_PORT = "vellum.http.port";
    public static final String TLS_KEYSTORE_PATH = "vellum.tls.keystore.path";
    public static final String TLS_KEYSTORE_PASSWORD = "vellum.tls.keystore.password"; // secret
    public static final String REQUEST_TIMEOUT = "vellum.request.timeout";

    // Engine.
    public static final String SNAPSHOT_INTERVAL = "vellum.snapshot.interval";

    // Snapshot cache (the store↔engine middle tier; docs/snapshot-cache.md).
    public static final String CACHE_ENABLED = "vellum.cache.enabled";
    public static final String CACHE_BUDGET = "vellum.cache.budget";
    public static final String CACHE_DISABLED_TENANTS = "vellum.cache.disabled-tenants";
    public static final String CACHE_REUSE_PROFILER_SAMPLE_RATE = "vellum.cache.reuse-profiler.sample-rate";

    // Crypto.
    public static final String KEYRING_MASTER = "vellum.keyring.master";         // secret

    /** The full schema — validate against this on boot; render this into the config reference doc. */
    public static final ConfigSchema SCHEMA = new ConfigSchema(List.of(
            ConfigKey.required(DB_URL, "JDBC URL of the shared store"),
            ConfigKey.optional(DB_USER, "sa", "Database username"),
            ConfigKey.secret(DB_PASSWORD, "Database password"),
            ConfigKey.optional(HTTP_PORT, "8443", "HTTPS listen port"),
            ConfigKey.optional(TLS_KEYSTORE_PATH, null, "Path to the server TLS keystore (PKCS#12)"),
            ConfigKey.secret(TLS_KEYSTORE_PASSWORD, "TLS keystore password"),
            ConfigKey.optional(REQUEST_TIMEOUT, "30s", "Per-request timeout (e.g. 30s, 2m)"),
            ConfigKey.optional(SNAPSHOT_INTERVAL, "5", "Versions between full snapshots"),
            ConfigKey.optional(CACHE_ENABLED, "true", "Wrap the store with the snapshot cache (docs/snapshot-cache.md)"),
            ConfigKey.optional(CACHE_BUDGET, "256MB", "Snapshot-cache byte budget; hot-reloadable at runtime"),
            ConfigKey.optional(CACHE_DISABLED_TENANTS, null, "Tenants whose projects bypass the cache (plaintext opt-out)"),
            ConfigKey.optional(CACHE_REUSE_PROFILER_SAMPLE_RATE, "0", "Reuse-distance diagnostic sampling (0 = off, N = 1-in-N)"),
            ConfigKey.secret(KEYRING_MASTER, "Master key protecting the tenant keyring")));
}
