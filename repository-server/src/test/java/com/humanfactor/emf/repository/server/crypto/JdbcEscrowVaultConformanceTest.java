package com.humanfactor.emf.repository.server.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.crypto.EscrowVault;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link JdbcEscrowVault} against the shared contract, plus the two properties that are the whole reason it
 * exists: a deposit outlives the process that made it, and a shred outlives it too.
 *
 * <p>Both are asserted through a <em>second</em> vault over the same datasource, which is what a restart looks
 * like from here. The second is the one that would be easy to get wrong in the reassuring direction: a
 * {@code destroy} that only cleared a cache would leave the wrapped keys on disk, and every in-process assertion
 * would still report the tenant unrecoverable.
 */
class JdbcEscrowVaultConformanceTest extends EscrowVaultContract {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final byte[] WRAPPED = "wrapped-data-key".getBytes(StandardCharsets.UTF_8);

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:escrow-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Override
    protected EscrowVault vault() {
        return new JdbcEscrowVault(ds);
    }

    @Test
    void anEscrowedKeyOutlivesTheProcessThatWrappedIt() {
        new JdbcEscrowVault(ds).deposit("acme", 1, WRAPPED);

        assertArrayEquals(WRAPPED, new JdbcEscrowVault(ds).deposited("acme").get(1),
                "escrow is used when the operational keyring cannot produce the key — later than the deposit, "
                        + "and usually after a restart. A copy that does not survive one is not a recovery path");
    }

    @Test
    void aShreddedTenantStaysShreddedAcrossARestart() {
        JdbcEscrowVault vault = new JdbcEscrowVault(ds);
        vault.deposit("acme", 1, WRAPPED);
        vault.deposit("acme", 2, WRAPPED);

        vault.destroy("acme");

        assertEquals(Map.of(), new JdbcEscrowVault(ds).deposited("acme"),
                "a destroy that only cleared memory would leave the wrapped keys on disk, and every in-process "
                        + "check would still report the tenant unrecoverable");
    }
}
