package com.humanfactor.emf.repository.server.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * One ordered, versioned schema change (production-readiness PROD-02). Migrations apply exactly once, in
 * version order, tracked in the {@code schema_migrations} ledger by {@link SchemaMigrator}. Statements should
 * be written idempotently ({@code IF NOT EXISTS}) so a retry after a partial apply is safe.
 */
public interface Migration {

    int version();

    String description();

    void apply(Connection connection) throws SQLException;

    /** A migration that runs the given DDL/DML statements in order. */
    static Migration sql(int version, String description, String... statements) {
        List<String> stmts = List.of(statements);
        return new Migration() {
            @Override
            public int version() {
                return version;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public void apply(Connection connection) throws SQLException {
                for (String sql : stmts) {
                    try (Statement s = connection.createStatement()) {
                        // Resolved here as well as in VellumSchema.ensure, because the baseline V1 builds its
                        // statements straight out of TABLE_DDL: a placeholder left unresolved would reach the
                        // database as the literal text, and only on the migrate-only path (PROD-02), which is
                        // the deployment shape that has no store to create the table for it.
                        s.execute(VellumSchema.resolve(sql, connection));
                    }
                }
            }
        };
    }
}
