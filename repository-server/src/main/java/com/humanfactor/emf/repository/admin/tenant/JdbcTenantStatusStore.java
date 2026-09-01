package com.humanfactor.emf.repository.admin.tenant;

import com.humanfactor.emf.repository.api.admin.TenantStatus;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * The durable, fleet-shared {@link TenantStatusStore}: one row per tenant in {@code tenant_status}.
 *
 * <p>Makes a suspension mean what an operator takes it to mean — it survives a restart, and every node in the
 * fleet sees it. With the previous in-heap map, a suspend applied to whichever node served the admin call and
 * lapsed the next time that node bounced, while every other node kept accepting writes throughout.
 */
public final class JdbcTenantStatusStore implements TenantStatusStore {

    private final DataSource dataSource;

    public JdbcTenantStatusStore(DataSource dataSource) {
        this.dataSource = dataSource;
        VellumSchema.ensure(dataSource, "tenant_status");
    }

    @Override
    public TenantStatus status(String tenant) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT status FROM tenant_status WHERE tenant = ?")) {
            ps.setString(1, tenant);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? TenantStatus.valueOf(rs.getString(1)) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading tenant status failed for " + tenant, e);
        }
    }

    @Override
    public void put(String tenant, TenantStatus value) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE tenant_status SET status = ?, updated_at = ? WHERE tenant = ?")) {
            ps.setString(1, value.name());
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, tenant);
            if (ps.executeUpdate() == 0) {
                insert(c, tenant, value);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("writing tenant status failed for " + tenant, e);
        }
    }

    /**
     * Insert-or-read, so two nodes racing to provision the same tenant converge on one answer: the loser's
     * insert violates the primary key and it reads the winner's row, exactly as the salt store does.
     */
    @Override
    public TenantStatus putIfAbsent(String tenant, TenantStatus value) {
        TenantStatus existing = status(tenant);
        if (existing != null) {
            return existing;
        }
        try (Connection c = dataSource.getConnection()) {
            insert(c, tenant, value);
            return null;
        } catch (SQLException raced) {
            TenantStatus winner = status(tenant);
            if (winner == null) {
                throw new IllegalStateException("tenant status insert failed for " + tenant, raced);
            }
            return winner;
        }
    }

    private static void insert(Connection c, String tenant, TenantStatus value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO tenant_status (tenant, status, updated_at) VALUES (?, ?, ?)")) {
            ps.setString(1, tenant);
            ps.setString(2, value.name());
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }
}
