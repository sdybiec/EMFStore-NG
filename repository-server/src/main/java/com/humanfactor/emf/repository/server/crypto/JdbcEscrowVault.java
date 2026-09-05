package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.EscrowVault;
import com.humanfactor.emf.repository.server.persistence.VellumSchema;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The durable {@link EscrowVault}: one row per {@code (tenant, generation)} in {@code escrow_vault}, holding the
 * data key <em>wrapped</em> under the escrow key.
 *
 * <p><b>An escrow copy that does not outlive the process is not a recovery path.</b> Escrow exists so a tenant's
 * data can be recovered when the operational keyring cannot produce the key — a disaster, by definition later than
 * the deposit and usually after a restart. {@link com.humanfactor.emf.repository.crypto.InMemoryEscrowVault} was
 * the only vault, so the copies died with the JVM that wrapped them, while the seam's javadoc said "a database- or
 * object-store-backed vault drops in behind the same interface" and none did. That sentence is what this class
 * makes true; it is the same sentence tags carried, found by the same question.
 *
 * <p><b>This is not wired into {@code ServerLauncher}, and that is deliberate.</b> An encrypted node runs
 * {@code DerivedTenantKeyring}, whose per-tenant key is derived from the master secret and a stored salt — there
 * is no wrapped copy to escrow, so the launcher passes a null vault and {@code TenantLifecycle} has nothing to
 * destroy. That is a stated limit in the production-readiness checklist rather than an unmet claim, and wiring a
 * vault into a keyring that has nothing to put in it would be worse than the gap. This vault is for the
 * deployment the escrow API is written for: a random per-tenant keyring armed with an {@code EscrowDepositor},
 * which is what {@code KeyDisasterRecoveryDrillTest} drills.
 *
 * <p>The table lives in the ordinary operational database. The seam permits a separate lower-trust store because
 * a row is only ciphertext, and a deployment that wants that separation supplies its own {@link DataSource}.
 */
public final class JdbcEscrowVault implements EscrowVault {

    private final DataSource dataSource;

    public JdbcEscrowVault(DataSource dataSource) {
        this.dataSource = dataSource;
        VellumSchema.ensure(dataSource, "escrow_vault");
    }

    /**
     * Deposits a wrapped key for one generation, replacing any copy already held for it.
     *
     * <p>Replacing rather than refusing matches the in-memory vault, and the behaviour matters: a re-deposit is a
     * custodian repeating a step, and leaving the older ciphertext behind would keep a recovery path the depositor
     * believes it has replaced.
     */
    @Override
    public void deposit(String tenant, int generation, byte[] wrappedKey) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "UPDATE escrow_vault SET wrapped_key = ? WHERE tenant = ? AND generation = ?")) {
            ps.setBytes(1, wrappedKey.clone());
            ps.setString(2, tenant);
            ps.setInt(3, generation);
            if (ps.executeUpdate() == 0) {
                insert(c, tenant, generation, wrappedKey);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("depositing the escrow key for " + tenant + " failed", e);
        }
    }

    private static void insert(Connection c, String tenant, int generation, byte[] wrappedKey) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO escrow_vault (tenant, generation, wrapped_key) VALUES (?, ?, ?)")) {
            ps.setString(1, tenant);
            ps.setInt(2, generation);
            ps.setBytes(3, wrappedKey.clone());
            ps.executeUpdate();
        }
    }

    @Override
    public Map<Integer, byte[]> deposited(String tenant) {
        Map<Integer, byte[]> held = new LinkedHashMap<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT generation, wrapped_key FROM escrow_vault WHERE tenant = ? ORDER BY generation")) {
            ps.setString(1, tenant);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    held.put(rs.getInt(1), rs.getBytes(2));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("reading escrowed keys for " + tenant + " failed", e);
        }
        return held;
    }

    /**
     * Deletes every wrapped key held for {@code tenant} — the escrow half of the crypto-shred (PROD-10).
     *
     * <p>Deleted, not tombstoned, and the asymmetry with {@code tenant_key_salts} is the point: the salt keeps its
     * row after a shred so a destroyed tenant can never be handed a fresh salt and quietly become readable again,
     * whereas an escrow row <em>is</em> the recovery path, so what is required of it is absence. A tombstone here
     * would be a record that a way back once existed, which is not the same as there being one, but is also not
     * what "destroy" promises.
     */
    @Override
    public void destroy(String tenant) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM escrow_vault WHERE tenant = ?")) {
            ps.setString(1, tenant);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("destroying escrowed keys for " + tenant + " failed", e);
        }
    }
}
