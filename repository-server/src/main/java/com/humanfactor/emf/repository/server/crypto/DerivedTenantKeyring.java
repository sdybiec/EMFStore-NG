package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.AesGcmCipherSuite;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.CipherSuite;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.TenantKeyring;

import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link TenantKeyring} whose per-tenant data keys are <b>derived</b> from a master secret and a per-tenant
 * salt, so they survive a restart, and <b>shreddable</b>, because destroying the salt makes the key
 * underivable by anyone — including the holder of the master secret (production-readiness PROD-10).
 *
 * <pre>
 *   key(tenant) = HKDF-SHA256(ikm = master, salt = salts.saltFor(tenant), info = "vellum:tenant-key:" + tenant)
 * </pre>
 *
 * <h2>Why this exists</h2>
 * PROD-10 ships crypto-shred delete as its headline: Vellum's history is append-only, so a tenant is erased by
 * destroying its keys rather than by rewriting the log. That argument only holds if the keys are (a) the only
 * way to read the data and (b) genuinely destructible. Every keyring in this repository before this one held
 * its keys in a {@code ConcurrentHashMap}, which fails both halves at once:
 *
 * <ul>
 *   <li>a restart destroyed <em>every</em> tenant's key, so encryption at rest could not be switched on over a
 *       durable store without losing the store — and so it never was;</li>
 *   <li>a shred therefore erased nothing that a restart would not have erased anyway, and a
 *       {@code TenantLifecycle.delete} was a status change with an audit record attached.</li>
 * </ul>
 *
 * <p>Deriving from the master secret alone would fix durability and quietly break the shred: the "destroyed"
 * key stays reconstructible from a secret the operator still holds, which is exactly the property a regulator
 * asking about erasure is asking about. The salt is what makes destruction real, and it is why the salt store
 * is a first-class durable thing rather than a cache.
 *
 * <h2>What it does not do</h2>
 * <b>No key rotation, and therefore one generation per tenant.</b> {@code InMemoryTenantKeyring} carries
 * generations, revocation and escrow; this carries none of them, because rotation over a derived key means
 * versioning the salt and re-encoding history, and shipping half of that would be worse than shipping none.
 * A deployment needing rotation supplies its own {@link TenantKeyring} over a KMS. Escrow is likewise absent
 * and unnecessary here: the recovery inputs are the master secret and the salt, and escrowing a wrapped copy
 * of a derived key would re-introduce exactly the recovery path a shred is meant to remove.
 */
public final class DerivedTenantKeyring implements TenantKeyring {

    private static final String HMAC = "HmacSHA256";
    private static final int HASH_LENGTH = 32;
    private static final String INFO_PREFIX = "vellum:tenant-key:";

    private final byte[] master;
    private final TenantKeySalts salts;
    private final CipherSuite suite;

    /** Cached derived keys. Purely a cost optimisation — {@link #shred} evicts, and a miss re-derives. */
    private final Map<String, SecretKey> derived = new ConcurrentHashMap<>();

    public DerivedTenantKeyring(byte[] master, TenantKeySalts salts) {
        this(master, salts, new AesGcmCipherSuite());
    }

    public DerivedTenantKeyring(byte[] master, TenantKeySalts salts, CipherSuite suite) {
        if (master == null || master.length == 0) {
            throw new IllegalArgumentException("a master secret is required to derive tenant keys");
        }
        this.master = master.clone();
        this.salts = salts;
        this.suite = suite;
    }

    @Override
    public PayloadCipher cipherFor(String tenant) {
        return suite.newCipher(derived.computeIfAbsent(tenant, this::derive));
    }

    /**
     * Crypto-shreds {@code tenant} by destroying its salt. The cached key is evicted in the same call, so this
     * node stops being able to read the tenant immediately rather than at its next restart; and because the
     * salt is gone from durable storage, no node — and no holder of the master secret — can derive it again.
     */
    @Override
    public void shred(String tenant) {
        salts.destroy(tenant);
        derived.remove(tenant);
    }

    /** Whether {@code tenant} still has a derivable key. False after a shred, permanently. */
    public boolean hasKey(String tenant) {
        return salts.exists(tenant);
    }

    private SecretKey derive(String tenant) {
        byte[] salt = salts.saltFor(tenant); // throws ShreddedTenantException for a destroyed tenant
        byte[] info = (INFO_PREFIX + tenant).getBytes(StandardCharsets.UTF_8);
        byte[] key = hkdf(master, salt, info, 32);
        try {
            return new SecretKeySpec(key, "AES");
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    // ---- HKDF-SHA256 (RFC 5869) --------------------------------------------------------------------------
    // Hand-rolled because the JDK exposes no KDF API before 21 and this build targets 17. It is the whole of
    // RFC 5869 for the one-block case this needs, kept explicit rather than approximated with a bare
    // HMAC(master, tenant): extract-then-expand is what makes the master's entropy usable when it is a
    // human-supplied passphrase rather than a uniformly random key.

    static byte[] hkdf(byte[] ikm, byte[] salt, byte[] info, int length) {
        return expand(extract(salt, ikm), info, length);
    }

    private static byte[] extract(byte[] salt, byte[] ikm) {
        return hmac(salt.length == 0 ? new byte[HASH_LENGTH] : salt, ikm);
    }

    private static byte[] expand(byte[] prk, byte[] info, int length) {
        if (length > 255 * HASH_LENGTH) {
            throw new IllegalArgumentException("HKDF output too long: " + length);
        }
        byte[] out = new byte[length];
        byte[] block = new byte[0];
        int written = 0;
        for (int counter = 1; written < length; counter++) {
            byte[] input = new byte[block.length + info.length + 1];
            System.arraycopy(block, 0, input, 0, block.length);
            System.arraycopy(info, 0, input, block.length, info.length);
            input[input.length - 1] = (byte) counter;
            block = hmac(prk, input);
            int take = Math.min(block.length, length - written);
            System.arraycopy(block, 0, out, written, take);
            written += take;
        }
        return out;
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(key, HMAC));
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new CipherException("HKDF", e);
        }
    }
}
