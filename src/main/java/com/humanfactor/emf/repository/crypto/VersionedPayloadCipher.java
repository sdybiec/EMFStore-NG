package com.humanfactor.emf.repository.crypto;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;

/**
 * A {@link PayloadCipher} that supports key rotation (spec §14.5): it holds one single-key cipher per
 * <em>key generation</em> and always seals under the <em>current</em> generation, stamping that
 * generation into a small header on the sealed blob. {@link #open(byte[])} reads the header and
 * dispatches to the generation that sealed the blob — so a payload written before a rotation still
 * opens afterwards, as long as its generation's key is still on the ring.
 *
 * <p>Immutable: a {@link TenantKeyring} rebuilds one of these from its current key set on every
 * {@code cipherFor}, so rotation (add a generation, advance current), retirement (drop old generations)
 * and <em>revocation</em> (block a compromised generation) are the keyring's job, and each seal/open
 * sees the latest set. A revoked generation whose key is still present is refused anyway — failing
 * closed with {@link KeyRevokedException}.
 */
public final class VersionedPayloadCipher implements PayloadCipher {

    private static final int HEADER_BYTES = 4; // big-endian int key-generation stamp

    private final Map<Integer, PayloadCipher> byGeneration;
    private final int current;
    private final Set<Integer> revoked;

    public VersionedPayloadCipher(Map<Integer, PayloadCipher> byGeneration, int current, Set<Integer> revoked) {
        if (!byGeneration.containsKey(current)) {
            throw new IllegalArgumentException("current generation " + current + " has no key");
        }
        if (revoked.contains(current)) {
            throw new IllegalArgumentException("current generation " + current + " is revoked");
        }
        this.byGeneration = Map.copyOf(byGeneration);
        this.current = current;
        this.revoked = Set.copyOf(revoked);
    }

    public VersionedPayloadCipher(Map<Integer, PayloadCipher> byGeneration, int current) {
        this(byGeneration, current, Set.of());
    }

    @Override
    public byte[] seal(byte[] plaintext) {
        byte[] body = byGeneration.get(current).seal(plaintext);
        byte[] sealed = new byte[HEADER_BYTES + body.length];
        writeGeneration(sealed, current);
        System.arraycopy(body, 0, sealed, HEADER_BYTES, body.length);
        return sealed;
    }

    @Override
    public byte[] open(byte[] sealed) {
        if (sealed.length < HEADER_BYTES) {
            throw new CipherException("sealed payload too short", null);
        }
        int generation = readGeneration(sealed);
        if (revoked.contains(generation)) {
            // The key that sealed this blob is compromised: refuse it even though it may still be present.
            throw new KeyRevokedException("key generation " + generation + " is revoked");
        }
        PayloadCipher cipher = byGeneration.get(generation);
        if (cipher == null) {
            // The key that sealed this blob has been retired without re-encrypting it first.
            throw new CipherException("no key for retired generation: " + generation, null);
        }
        return cipher.open(Arrays.copyOfRange(sealed, HEADER_BYTES, sealed.length));
    }

    private static void writeGeneration(byte[] target, int generation) {
        target[0] = (byte) (generation >>> 24);
        target[1] = (byte) (generation >>> 16);
        target[2] = (byte) (generation >>> 8);
        target[3] = (byte) generation;
    }

    private static int readGeneration(byte[] sealed) {
        return ((sealed[0] & 0xFF) << 24) | ((sealed[1] & 0xFF) << 16)
                | ((sealed[2] & 0xFF) << 8) | (sealed[3] & 0xFF);
    }
}
