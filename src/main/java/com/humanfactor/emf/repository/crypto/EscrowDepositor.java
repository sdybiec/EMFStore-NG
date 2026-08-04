package com.humanfactor.emf.repository.crypto;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import java.security.PublicKey;

/**
 * The deposit half of key escrow (spec §14.5): wraps a tenant data key under the escrow <em>public</em>
 * key so it can be parked in an {@link EscrowVault}. Holding only the public key, the deposit side —
 * which runs wherever data keys are minted — can seal a key into escrow but can never open one back out;
 * that power rests solely with the {@link EscrowRecoveryAgent} custodian who holds the private key.
 *
 * <p>Uses RSA-OAEP (SHA-256) key wrapping, JCE-only.
 */
public final class EscrowDepositor {

    static final String TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding";

    private final PublicKey escrowKey;

    public EscrowDepositor(PublicKey escrowKey) {
        this.escrowKey = escrowKey;
    }

    /** Wraps {@code dataKey} under the escrow public key for deposit into a vault. */
    public byte[] wrap(SecretKey dataKey) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.WRAP_MODE, escrowKey);
            return cipher.wrap(dataKey);
        } catch (Exception e) {
            throw new CipherException("wrap data key for escrow", e);
        }
    }
}
