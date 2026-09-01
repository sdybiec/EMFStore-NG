package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.server.persistence.VellumSchema;
import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The durable, fleet-shared {@link TenantKeySalts}: one row per tenant in {@code tenant_key_salts}, holding the
 * salt its data key is derived from — or a tombstone recording that the salt was destroyed.
 *
 * <p><b>The tombstone is the record of the shred, and it is the point of the table's shape.</b> Deleting the row
 * outright would leave a shredded tenant indistinguishable from a tenant that never existed, so the next write
 * to it would mint a fresh salt and present a working, empty tenant where a permanently unreadable one is
 * expected — turning an irreversible compliance action into a transient one. The row therefore stays, with its
 * salt nulled and {@code shredded_at} set, and {@link #saltFor} refuses it forever after.
 *
 * <p>Fleet-safe by construction: {@link #saltFor} inserts and re-reads rather than trusting a local cache, so
 * two nodes racing to provision the same tenant converge on one salt — the loser's insert violates the primary
 * key and it reads the winner's value. A tenant whose salt disagreed between nodes would have half its history
 * unreadable on each.
 */
public final class JdbcTenantKeySalts implements TenantKeySalts {

    private static final int SALT_BYTES = 32;

    private final DataSource dataSource;
    private final SecureRandom random = new SecureRandom();

    public JdbcTenantKeySalts(DataSource dataSource) {
        this.dataSource = dataSource;
        // Idempotent, matching every other Jdbc* store; SchemaMigrator's V4 owns the canonical definition.
        VellumSchema.ensure(dataSource, "tenant_key_salts");
    }

    /** What the store holds for a tenant: a live salt, a shred tombstone, or nothing. */
    private record Row(byte[] salt, boolean shredded) { }

    @Override
    public byte[] saltFor(String tenant) {
        Row row = read(tenant);
        if (row != null && row.shredded()) {
            throw new ShreddedTenantException(tenant);
        }
        if (row != null && row.salt() != null) {
            return row.salt();
        }
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO tenant_key_salts (tenant, salt, shredded_at) VALUES (?, ?, NULL)")) {
            ps.setString(1, tenant);
            ps.setBytes(2, salt);
            ps.executeUpdate();
            return salt;
        } catch (SQLException raced) {
            // Another node inserted first (primary key). Its salt is authoritative — ours must be discarded,
            // or this node would seal with a key no other node can derive.
            Row winner = read(tenant);
            if (winner == null || winner.salt() == null) {
                throw new IllegalStateException("tenant key salt insert failed for " + tenant, raced);
            }
            return winner.salt();
        }
    }

    /**
     * Whether the tenant has a derivable key. A shredded tenant answers <b>false</b> rather than throwing:
     * "does this tenant have a key" is a question with an answer, and the answer for a shredded tenant is no.
     * Only asking for the key itself is an error, because that is the call that cannot be satisfied.
     */
    @Override
    public boolean exists(String tenant) {
        Row row = read(tenant);
        return row != null && !row.shredded() && row.salt() != null;
    }

    @Override
    public boolean shredded(String tenant) {
        Row row = read(tenant);
        return row != null && row.shredded();
    }

    @Override
    public void destroy(String tenant) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE tenant_key_salts SET salt = NULL, shredded_at = ? WHERE tenant = ?")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, tenant);
            if (ps.executeUpdate() == 0) {
                // Never provisioned on this store: still write the tombstone, so a later write cannot create
                // a fresh salt for a tenant an operator has declared deleted.
                try (PreparedStatement insert = c.prepareStatement(
                        "INSERT INTO tenant_key_salts (tenant, salt, shredded_at) VALUES (?, NULL, ?)")) {
                    insert.setString(1, tenant);
                    insert.setLong(2, System.currentTimeMillis());
                    insert.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("crypto-shred failed for tenant " + tenant, e);
        }
    }

    @Override
    public java.util.List<SaltRecord> exportAll() {
        java.util.List<SaltRecord> records = new java.util.ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT tenant, salt, shredded_at FROM tenant_key_salts ORDER BY tenant");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                // Read in order and capture wasNull() IMMEDIATELY after the column it refers to. Inlining these
                // into the constructor call put wasNull() after getBytes("salt") — so it reported on the salt,
                // every live row exported as a tombstone, and a restore made its own tenant unreadable.
                String tenant = rs.getString("tenant");
                byte[] salt = rs.getBytes("salt");
                long shreddedAt = rs.getLong("shredded_at");
                boolean live = rs.wasNull();
                records.add(new SaltRecord(tenant, salt, live ? null : shreddedAt));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("exporting tenant key salts failed", e);
        }
        return records;
    }

    @Override
    public void importAll(java.util.List<SaltRecord> records) {
        for (SaltRecord r : records) {
            Row existing = read(r.tenant());
            if (existing != null && existing.salt() != null && r.salt() != null
                    && !java.util.Arrays.equals(existing.salt(), r.salt())) {
                throw new IllegalStateException("tenant '" + r.tenant() + "' already has a different salt; "
                        + "restoring over it would make every version sealed under the current key unreadable");
            }
            write(r, existing != null);
        }
    }

    private void write(SaltRecord r, boolean present) {
        String sql = present
                ? "UPDATE tenant_key_salts SET salt = ?, shredded_at = ? WHERE tenant = ?"
                : "INSERT INTO tenant_key_salts (salt, shredded_at, tenant) VALUES (?, ?, ?)";
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setBytes(1, r.salt());
            if (r.shreddedAt() == null) {
                ps.setNull(2, java.sql.Types.BIGINT);
            } else {
                ps.setLong(2, r.shreddedAt());
            }
            ps.setString(3, r.tenant());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("importing the tenant key salt failed for " + r.tenant(), e);
        }
    }

    /** The tenant's row, or null when the store has never seen it. */
    private Row read(String tenant) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT salt, shredded_at FROM tenant_key_salts WHERE tenant = ?")) {
            ps.setString(1, tenant);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                byte[] salt = rs.getBytes("salt");
                rs.getLong("shredded_at");
                return new Row(salt, !rs.wasNull());
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading the tenant key salt failed for " + tenant, e);
        }
    }
}
