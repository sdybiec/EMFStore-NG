package com.humanfactor.emf.repository.server.persistence;

/**
 * Thrown when the database schema cannot be brought to the version this build expects
 * (production-readiness PROD-02): a migration failed, or the store is at a version <em>newer</em> than this
 * build knows (an older node must not run against a schema a newer node migrated). A server should fail fast
 * on this rather than run against a schema it does not understand.
 */
public class SchemaMigrationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public SchemaMigrationException(String message) {
        super(message);
    }

    public SchemaMigrationException(String message, Throwable cause) {
        super(message, cause);
    }
}
