package com.humanfactor.emf.repository.config;

/**
 * A declared configuration key (production-readiness PROD-06): its name, whether it is required, a default,
 * whether it is a {@link SecretsProvider secret}, whether it is <b>mutable at runtime</b> (retunable through
 * the operator control surface without a restart), and a one-line description. A {@link ConfigSchema} of these
 * drives boot validation and is the source of truth for the documented config reference.
 */
public record ConfigKey(String key, boolean required, String defaultValue, boolean secret, boolean mutable,
                        String description) {

    /** A required non-secret key with no default — boot fails if it is absent. */
    public static ConfigKey required(String key, String description) {
        return new ConfigKey(key, true, null, false, false, description);
    }

    /** An optional non-secret key with a default (may be {@code null} for "unset is fine"). */
    public static ConfigKey optional(String key, String defaultValue, String description) {
        return new ConfigKey(key, false, defaultValue, false, false, description);
    }

    /**
     * An optional non-secret key that can also be <b>retuned at runtime</b> through the operator control
     * surface ({@code AdminControlApi.setConfig}), applied live without a restart. Boot-only keys use
     * {@link #optional}; a runtime change to one of those is rejected.
     */
    public static ConfigKey mutableOptional(String key, String defaultValue, String description) {
        return new ConfigKey(key, false, defaultValue, false, true, description);
    }

    /** A required secret, resolved via the {@link SecretsProvider}, never from a config source. */
    public static ConfigKey secret(String key, String description) {
        return new ConfigKey(key, true, null, true, false, description);
    }

    /**
     * An optional secret — resolved via the {@link SecretsProvider} when present, but not required at boot
     * (for a feature that may be off, e.g. a TLS keystore password only needed when that port serves HTTPS).
     */
    public static ConfigKey optionalSecret(String key, String description) {
        return new ConfigKey(key, false, null, true, false, description);
    }
}
