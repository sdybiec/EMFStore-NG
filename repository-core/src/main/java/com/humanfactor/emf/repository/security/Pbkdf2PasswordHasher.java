package com.humanfactor.emf.repository.security;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * The default {@link PasswordHasher}: PBKDF2-HMAC-SHA256, which the JDK ships with no third-party dependency
 * (ADR&nbsp;0003). Each verifier is a self-describing string
 * <pre>$pbkdf2-sha256$i=&lt;iterations&gt;$&lt;salt&gt;$&lt;hash&gt;</pre>
 * with a fresh 16-byte random salt and a 256-bit derived key (salt and hash base64url, no padding). Embedding the
 * algorithm and iteration count is what makes {@link #needsRehash} and rehash-on-login work: raising the work
 * factor later upgrades each verifier on the owner's next successful login rather than by mass reset.
 *
 * <p>An optional <b>pepper</b> — a server-wide secret supplied out of band (never stored beside the verifier) —
 * is folded in by HMAC-SHA256 over the derived key, so a stolen database without the pepper cannot be attacked
 * offline. With no pepper the derived key is stored directly. Verification is constant-time
 * ({@link MessageDigest#isEqual}) and never throws on a bad or foreign verifier, so callers cannot distinguish a
 * wrong password from an unparseable one.
 */
public final class Pbkdf2PasswordHasher implements PasswordHasher {

    private static final String ID = "pbkdf2-sha256";
    private static final String PBKDF2 = "PBKDF2WithHmacSHA256";
    private static final String HMAC = "HmacSHA256";
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final Base64.Encoder B64E = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private final int iterations;
    private final byte[] pepper; // empty ⇒ no pepper
    private final SecureRandom random = new SecureRandom();

    /**
     * @param iterations the PBKDF2 iteration count (the work factor); OWASP's current PBKDF2-HMAC-SHA256 floor is
     *                   ~600,000
     * @param pepper     an optional server-wide secret HMAC'd into every hash; {@code null} or empty ⇒ no pepper
     */
    public Pbkdf2PasswordHasher(int iterations, byte[] pepper) {
        if (iterations < 1) {
            throw new IllegalArgumentException("iterations must be positive: " + iterations);
        }
        this.iterations = iterations;
        this.pepper = pepper == null ? new byte[0] : pepper.clone();
    }

    @Override
    public String hash(char[] password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] key = derive(password, salt, iterations);
        try {
            return "$" + ID + "$i=" + iterations + "$" + B64E.encodeToString(salt) + "$" + B64E.encodeToString(key);
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    @Override
    public boolean verify(char[] password, String verifier) {
        Parsed parsed = parse(verifier);
        if (parsed == null) {
            return false;
        }
        byte[] actual = derive(password, parsed.salt(), parsed.iterations());
        try {
            return MessageDigest.isEqual(parsed.hash(), actual);
        } finally {
            Arrays.fill(actual, (byte) 0);
        }
    }

    @Override
    public boolean needsRehash(String verifier) {
        Parsed parsed = parse(verifier);
        return parsed == null || parsed.iterations() < iterations;
    }

    private byte[] derive(char[] password, byte[] salt, int iters) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iters, KEY_BITS);
        try {
            byte[] dk = SecretKeyFactory.getInstance(PBKDF2).generateSecret(spec).getEncoded();
            if (pepper.length == 0) {
                return dk;
            }
            try {
                Mac mac = Mac.getInstance(HMAC);
                mac.init(new SecretKeySpec(pepper, HMAC));
                return mac.doFinal(dk);
            } finally {
                Arrays.fill(dk, (byte) 0);
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 hashing failed", e);
        } finally {
            spec.clearPassword();
        }
    }

    private static Parsed parse(String verifier) {
        if (verifier == null) {
            return null;
        }
        String[] parts = verifier.split("\\$"); // ["", ID, "i=<n>", "<salt>", "<hash>"]
        if (parts.length != 5 || !ID.equals(parts[1]) || !parts[2].startsWith("i=")) {
            return null;
        }
        try {
            return new Parsed(Integer.parseInt(parts[2].substring(2)), B64D.decode(parts[3]), B64D.decode(parts[4]));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private record Parsed(int iterations, byte[] salt, byte[] hash) {
    }
}
