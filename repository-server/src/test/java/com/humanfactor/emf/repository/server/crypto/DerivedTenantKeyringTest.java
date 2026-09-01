package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two cryptographic properties {@link DerivedTenantKeyring} exists to hold together, tested where they can
 * be isolated from everything downstream of them.
 *
 * <p><b>Why these are here and not only in the end-to-end shred test.</b> The integration test asserts that a
 * shredded tenant's history is unreadable — and it passes for two quite different reasons, only one of which is
 * the one being claimed. The salt store refuses to hand out a salt for a shredded tenant, so the read fails at
 * the store; and, separately, the key genuinely depends on the salt, so even a caller who got past that refusal
 * could not derive it. Removing the salt from the derivation entirely leaves the first mechanism intact, and
 * the integration test stays green — which is exactly what a falsification probe found it doing.
 *
 * <p>That distinction is the whole security argument. "Unreadable because the store said no" is an access
 * control, and access controls are things an attacker with the database and the master secret goes around.
 * "Unreadable because the key cannot be computed" is the erasure PROD-10 claims.
 * {@link #adifferentSaltYieldsAKeyThatCannotOpenTheOthersCiphertext} is the test that says which one is true.
 */
class DerivedTenantKeyringTest {

    private static final byte[] MASTER = "master-secret-for-tests".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PLAINTEXT = "tenant data".getBytes(StandardCharsets.UTF_8);

    /** A salt store pinned to one fixed salt, so a test controls the derivation input directly. */
    private static final class FixedSalts implements TenantKeySalts {
        private final byte[] salt;
        private boolean destroyed;

        FixedSalts(String salt) {
            this.salt = salt.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] saltFor(String tenant) {
            if (destroyed) {
                throw new ShreddedTenantException(tenant);
            }
            return salt;
        }

        @Override
        public boolean exists(String tenant) {
            return !destroyed;
        }

        @Override
        public boolean shredded(String tenant) {
            return destroyed;
        }

        @Override
        public void destroy(String tenant) {
            destroyed = true;
        }

        // This fake pins one salt for every tenant on purpose, so it has no row set to export or import. The
        // methods are implemented rather than inherited from a default because a `default` here would let a
        // real store silently ship without archivable key material — the failure mode PROD-05 was in.
        @Override
        public java.util.List<SaltRecord> exportAll() {
            throw new UnsupportedOperationException("FixedSalts is a derivation fixture, not a store");
        }

        @Override
        public void importAll(java.util.List<SaltRecord> records) {
            throw new UnsupportedOperationException("FixedSalts is a derivation fixture, not a store");
        }
    }

    /**
     * The durability half: the same master and the same salt derive the same key, so a restart can still read
     * what the previous process sealed. Every keyring that came before held its keys in a map and failed this.
     */
    @Test
    void theSameMasterAndSaltDeriveAKeyThatOpensTheOthersCiphertext() {
        byte[] sealed = new DerivedTenantKeyring(MASTER, new FixedSalts("salt-a"))
                .cipherFor("acme").seal(PLAINTEXT);

        PayloadCipher afterRestart = new DerivedTenantKeyring(MASTER, new FixedSalts("salt-a")).cipherFor("acme");
        assertArrayEquals(PLAINTEXT, afterRestart.open(sealed),
                "a fresh keyring with the same master and salt could not open the ciphertext, so encryption at "
                        + "rest would lose the store on every restart");
    }

    /**
     * <b>The destruction half.</b> Change only the salt and the ciphertext becomes unopenable, which is what
     * makes destroying the salt an erasure rather than a bookkeeping entry. Fails if the salt is dropped from
     * the derivation — at which point the master secret alone would be enough to recover a "shredded" tenant.
     */
    @Test
    void adifferentSaltYieldsAKeyThatCannotOpenTheOthersCiphertext() {
        byte[] sealed = new DerivedTenantKeyring(MASTER, new FixedSalts("salt-a"))
                .cipherFor("acme").seal(PLAINTEXT);

        PayloadCipher withAnotherSalt =
                new DerivedTenantKeyring(MASTER, new FixedSalts("salt-b")).cipherFor("acme");
        assertThrows(CipherException.class, () -> withAnotherSalt.open(sealed),
                "the same master secret opened the ciphertext under a different salt: the salt is not part of "
                        + "the derivation, so destroying it destroys nothing and the shred is a fiction");
    }

    /** Two tenants under one master and one salt still get different keys — the info string separates them. */
    @Test
    void twoTenantsDoNotShareAKey() {
        DerivedTenantKeyring keyring = new DerivedTenantKeyring(MASTER, new FixedSalts("salt-a"));
        byte[] sealed = keyring.cipherFor("acme").seal(PLAINTEXT);
        assertThrows(CipherException.class, () -> keyring.cipherFor("euCo").open(sealed),
                "one tenant's key opened another's ciphertext");
    }

    /** A different master does not open it either — the obvious half, asserted so nothing silently ignores it. */
    @Test
    void aDifferentMasterCannotOpenIt() {
        byte[] sealed = new DerivedTenantKeyring(MASTER, new FixedSalts("salt-a"))
                .cipherFor("acme").seal(PLAINTEXT);
        PayloadCipher other = new DerivedTenantKeyring(
                "a-different-master".getBytes(StandardCharsets.UTF_8), new FixedSalts("salt-a")).cipherFor("acme");
        assertThrows(CipherException.class, () -> other.open(sealed));
    }

    /** After a shred the keyring refuses, and says the tenant has no key, rather than minting a fresh one. */
    @Test
    void aShredLeavesNoDerivableKey() {
        FixedSalts salts = new FixedSalts("salt-a");
        DerivedTenantKeyring keyring = new DerivedTenantKeyring(MASTER, salts);
        keyring.cipherFor("acme").seal(PLAINTEXT); // derive and cache

        keyring.shred("acme");

        assertFalse(keyring.hasKey("acme"), "the keyring still reports a key for a shredded tenant");
        assertThrows(ShreddedTenantException.class, () -> keyring.cipherFor("acme"),
                "the cached key survived the shred, so this node can still read a deleted tenant");
    }

    /** An empty master is refused at construction rather than deriving keys from nothing. */
    @Test
    void anEmptyMasterIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new DerivedTenantKeyring(new byte[0], new FixedSalts("salt-a")));
    }

    /**
     * HKDF-SHA256 against RFC 5869 test case 1, so the hand-rolled derivation is checked against the standard
     * rather than only against itself. A KDF that is merely self-consistent is a KDF nobody has verified.
     */
    @Test
    void hkdfMatchesTheRfc5869TestVector() {
        byte[] ikm = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b");
        byte[] salt = hex("000102030405060708090a0b0c");
        byte[] info = hex("f0f1f2f3f4f5f6f7f8f9");
        byte[] expected = hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865");

        assertArrayEquals(expected, DerivedTenantKeyring.hkdf(ikm, salt, info, 42));
    }

    /** The expansion loop runs more than one block, which the 42-byte vector above does not exercise alone. */
    @Test
    void hkdfExpandsBeyondASingleHashBlock() {
        byte[] long1 = DerivedTenantKeyring.hkdf(MASTER, "s".getBytes(StandardCharsets.UTF_8),
                "i".getBytes(StandardCharsets.UTF_8), 100);
        byte[] long2 = DerivedTenantKeyring.hkdf(MASTER, "s".getBytes(StandardCharsets.UTF_8),
                "i".getBytes(StandardCharsets.UTF_8), 100);
        assertArrayEquals(long1, long2);
        assertTrue(long1.length == 100 && !Arrays.equals(
                        Arrays.copyOfRange(long1, 0, 32), Arrays.copyOfRange(long1, 32, 64)),
                "blocks two and one are identical, so the counter is not advancing");
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
