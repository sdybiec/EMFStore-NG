package com.humanfactor.emf.repository.server.persistence;

import java.util.List;

/**
 * The Vellum database schema as an ordered list of {@link Migration}s (production-readiness PROD-02) — the
 * single source of truth run by {@link SchemaMigrator}, replacing the per-store {@code CREATE TABLE IF NOT
 * EXISTS}. V1 is the baseline (every table the {@code Jdbc*} stores use); later versions are <b>additive</b>
 * so a rolling upgrade stays zero-downtime — old nodes ignore new columns, new nodes populate them.
 */
public final class VellumSchema {

    private VellumSchema() {
    }

    private static final String QUOTA_COLS =
            "(subject VARCHAR PRIMARY KEY, committed_commits BIGINT, committed_ops BIGINT, "
                    + "reserved_commits BIGINT, reserved_ops BIGINT)";

    /** Names of the keyed-quota tables (one per scope), all sharing the same shape. */
    private static final List<String> QUOTA_TABLES = List.of(
            "identity_quota", "tenant_quota", "project_quota", "branch_quota",
            "role_quota", "op_type_quota", "metamodel_type_quota");

    /** Every table a fully-migrated schema contains. */
    public static final List<String> TABLES = List.of(
            "projects", "versions", "branches", "commit_latch", "locks", "commit_tokens", "sessions",
            "windowed_quota", "identity_quota", "tenant_quota", "project_quota", "branch_quota",
            "role_quota", "op_type_quota", "metamodel_type_quota", "tenant_key_salts");

    public static final List<Migration> MIGRATIONS = List.of(
            baselineV1(),
            // V2: the additive column the history/audit projection (PROD-09) tails by; nullable, so this is a
            // zero-downtime add — old nodes ignore it, new nodes can populate and index it.
            Migration.sql(2, "add nullable versions.seq for the history projection",
                    "ALTER TABLE versions ADD COLUMN IF NOT EXISTS seq BIGINT"),
            Migration.sql(3, "add nullable projects.metamodel for the per-project metamodel id (ADR 0008)",
                    "ALTER TABLE projects ADD COLUMN IF NOT EXISTS metamodel VARCHAR"),
            // V4: the per-tenant key salt a data key is derived from (PROD-10). Additive, so a rolling upgrade
            // is unaffected: an older node ignores the table, a newer one uses it only when encryption at rest
            // is enabled. `shredded_at` non-null is the crypto-shred tombstone -- the row survives the shred on
            // purpose, so a destroyed tenant can never be handed a fresh salt and quietly become readable again.
            Migration.sql(4, "add tenant_key_salts for derived, shreddable tenant data keys",
                    "CREATE TABLE IF NOT EXISTS tenant_key_salts ("
                            + "tenant VARCHAR PRIMARY KEY, salt BLOB, shredded_at BIGINT)"));

    private static Migration baselineV1() {
        List<String> stmts = new java.util.ArrayList<>(List.of(
                "CREATE TABLE IF NOT EXISTS projects (id VARCHAR PRIMARY KEY)",
                "CREATE TABLE IF NOT EXISTS versions (project VARCHAR, id VARCHAR, data BLOB, "
                        + "PRIMARY KEY (project, id))",
                "CREATE TABLE IF NOT EXISTS branches (project VARCHAR, name VARCHAR, head VARCHAR, "
                        + "PRIMARY KEY (project, name))",
                "CREATE TABLE IF NOT EXISTS commit_latch (project VARCHAR PRIMARY KEY)",
                "CREATE TABLE IF NOT EXISTS locks (project VARCHAR PRIMARY KEY, owner VARCHAR, "
                        + "expires_at BIGINT, token_id BIGINT)",
                "CREATE TABLE IF NOT EXISTS commit_tokens (project VARCHAR, token VARCHAR, "
                        + "version_data BLOB, PRIMARY KEY (project, token))",
                "CREATE TABLE IF NOT EXISTS sessions (id VARCHAR PRIMARY KEY, username VARCHAR, "
                        + "issued_at BIGINT, expires_at BIGINT)",
                "CREATE TABLE IF NOT EXISTS windowed_quota (subject VARCHAR PRIMARY KEY, window_start BIGINT, "
                        + "committed_commits BIGINT, committed_ops BIGINT, reserved_commits BIGINT, "
                        + "reserved_ops BIGINT)"));
        for (String table : QUOTA_TABLES) {
            stmts.add("CREATE TABLE IF NOT EXISTS " + table + " " + QUOTA_COLS);
        }
        return Migration.sql(1, "baseline schema", stmts.toArray(new String[0]));
    }
}
