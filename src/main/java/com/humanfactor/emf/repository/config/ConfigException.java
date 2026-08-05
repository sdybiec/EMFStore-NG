package com.humanfactor.emf.repository.config;

/**
 * Thrown when configuration is missing, malformed, or fails boot validation (production-readiness PROD-06).
 * The message names the offending key(s); a server should fail fast on this rather than start half-configured.
 */
public class ConfigException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ConfigException(String message) {
        super(message);
    }

    public ConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
