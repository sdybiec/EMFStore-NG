package com.humanfactor.emf.repository.server.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.crypto.EscrowVault;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The behaviour every {@link EscrowVault} must share, run against the in-heap vault and the database-backed one.
 *
 * <p>There was no shared contract while there was only one implementation, which is how the durability gap stayed
 * invisible: the one vault passed its own tests, and nothing could ask whether a second would behave the same or
 * whether one existed. The cases below are the seam's own promises — deposits are per generation, a read returns
 * what was deposited, and {@code destroy} leaves no recovery path — stated in a form both vaults must satisfy.
 */
public abstract class EscrowVaultContract {

    private static final byte[] GEN1 = "wrapped-generation-1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] GEN2 = "wrapped-generation-2".getBytes(StandardCharsets.UTF_8);

    /** A vault for this implementation. Each call may return a new handle onto the same backing. */
    protected abstract EscrowVault vault();

    @Test
    void aDepositedKeyIsReadBackAsDeposited() {
        EscrowVault vault = vault();

        vault.deposit("acme", 1, GEN1);

        assertArrayEquals(GEN1, vault.deposited("acme").get(1),
                "escrow is a recovery path; a copy that comes back altered is not one");
    }

    @Test
    void generationsAreHeldSideBySide() {
        EscrowVault vault = vault();

        vault.deposit("acme", 1, GEN1);
        vault.deposit("acme", 2, GEN2);

        assertEquals(Set.of(1, 2), vault.deposited("acme").keySet());
        assertArrayEquals(GEN1, vault.deposited("acme").get(1));
        assertArrayEquals(GEN2, vault.deposited("acme").get(2));
    }

    /**
     * Re-depositing a generation replaces it. A custodian repeating a step must not leave the superseded
     * ciphertext behind: that would be a recovery path the depositor believes it has replaced.
     */
    @Test
    void reDepositingAGenerationReplacesIt() {
        EscrowVault vault = vault();
        vault.deposit("acme", 1, GEN1);

        vault.deposit("acme", 1, GEN2);

        assertEquals(1, vault.deposited("acme").size());
        assertArrayEquals(GEN2, vault.deposited("acme").get(1));
    }

    @Test
    void tenantsCannotSeeEachOthersEscrow() {
        EscrowVault vault = vault();

        vault.deposit("acme", 1, GEN1);
        vault.deposit("other", 1, GEN2);

        assertArrayEquals(GEN1, vault.deposited("acme").get(1));
        assertArrayEquals(GEN2, vault.deposited("other").get(1));
    }

    @Test
    void aTenantWithNoEscrowReadsEmptyRatherThanFailing() {
        assertTrue(vault().deposited("never-escrowed").isEmpty());
    }

    /** PROD-10's escrow half: after a shred there is nothing left to recover from, for any generation. */
    @Test
    void destroyRemovesEveryGenerationAndLeavesTheOtherTenantsAlone() {
        EscrowVault vault = vault();
        vault.deposit("acme", 1, GEN1);
        vault.deposit("acme", 2, GEN2);
        vault.deposit("other", 1, GEN1);

        vault.destroy("acme");

        assertEquals(Map.of(), vault.deposited("acme"),
                "an escrowed key that survives the shred means the tenant is recoverable, so not deleted");
        assertArrayEquals(GEN1, vault.deposited("other").get(1), "a shred is scoped to its tenant");
    }

    @Test
    void destroyingATenantWithNoEscrowIsANoOp() {
        vault().destroy("never-escrowed");
    }
}
