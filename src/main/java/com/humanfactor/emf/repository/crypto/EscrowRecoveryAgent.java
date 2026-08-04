package com.humanfactor.emf.repository.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.security.PrivateKey;
import java.util.Map;

/**
 * The recovery half of key escrow (spec §14.5): the custodian holding the escrow <em>private</em> key,
 * used to rebuild a tenant's data keys when the operational keyring is lost. It unwraps the keys an
 * {@link EscrowDepositor} parked in an {@link EscrowVault} and reconstructs an
 * {@link InMemoryTenantKeyring} — every generation restored — so the encrypted-at-rest history reads
 * again. Because only this agent holds the private key, recovery is a deliberate, custodian-gated act.
 */
public final class EscrowRecoveryAgent {

    private final PrivateKey recoveryKey;

    public EscrowRecoveryAgent(PrivateKey recoveryKey) {
        this.recoveryKey = recoveryKey;
    }

    /** Unwraps a single escrowed data key; throws {@link CipherException} without the matching private key. */
    public SecretKey unwrap(byte[] wrappedKey) {
        try {
            Cipher cipher = Cipher.getInstance(EscrowDepositor.TRANSFORMATION);
            cipher.init(Cipher.UNWRAP_MODE, recoveryKey);
            return (SecretKey) cipher.unwrap(wrappedKey, "AES", Cipher.SECRET_KEY);
        } catch (Exception e) {
            throw new CipherException("unwrap escrowed data key", e);
        }
    }

    /** Restores every escrowed generation of {@code tenant} into {@code into}, returning it for chaining. */
    public InMemoryTenantKeyring recoverInto(EscrowVault vault, String tenant, InMemoryTenantKeyring into) {
        Map<Integer, byte[]> deposited = vault.deposited(tenant);
        if (deposited.isEmpty()) {
            throw new CipherException("nothing escrowed for tenant: " + tenant, null);
        }
        deposited.forEach((generation, wrapped) -> into.restoreGeneration(tenant, generation, unwrap(wrapped)));
        return into;
    }

    /** Recovers {@code tenant} into a fresh keyring. */
    public InMemoryTenantKeyring recover(EscrowVault vault, String tenant) {
        return recoverInto(vault, tenant, new InMemoryTenantKeyring());
    }
}
