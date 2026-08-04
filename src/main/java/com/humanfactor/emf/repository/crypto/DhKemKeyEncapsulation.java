package com.humanfactor.emf.repository.crypto;

import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;

/**
 * A Diffie-Hellman {@link KeyEncapsulation} (spec §14.5) over an XDH curve (X25519 or X448), JCE-only — the
 * classical KEM construction (a "DHKEM", as in HPKE/RFC 9180). {@link #encapsulate} generates an ephemeral
 * key pair, agrees a raw secret with the recipient's public key, and returns the ephemeral public key as the
 * ciphertext; {@link #decapsulate} agrees the same raw secret from that ephemeral key and the recipient's
 * private key. The raw agreement is run through an HKDF-style HMAC to a 256-bit AES key.
 */
public final class DhKemKeyEncapsulation implements KeyEncapsulation {

    private final String curve; // "X25519" or "X448"

    public DhKemKeyEncapsulation(String curve) {
        this.curve = curve;
    }

    @Override
    public String id() {
        return "DHKEM-" + curve;
    }

    @Override
    public KeyPair generateKeyPair() {
        try {
            return KeyPairGenerator.getInstance(curve).generateKeyPair();
        } catch (Exception e) {
            throw new CipherException("generate " + curve + " key pair", e);
        }
    }

    @Override
    public Encapsulation encapsulate(PublicKey recipientPublic) {
        try {
            KeyPair ephemeral = KeyPairGenerator.getInstance(curve).generateKeyPair();
            SecretKey secret = deriveSecret(agree(ephemeral.getPrivate(), recipientPublic));
            return new Encapsulation(ephemeral.getPublic().getEncoded(), secret);
        } catch (Exception e) {
            throw new CipherException("encapsulate under " + id(), e);
        }
    }

    @Override
    public SecretKey decapsulate(PrivateKey recipientPrivate, byte[] ciphertext) {
        try {
            PublicKey ephemeral = KeyFactory.getInstance("XDH")
                    .generatePublic(new X509EncodedKeySpec(ciphertext));
            return deriveSecret(agree(recipientPrivate, ephemeral));
        } catch (Exception e) {
            throw new CipherException("decapsulate under " + id(), e);
        }
    }

    private byte[] agree(PrivateKey local, PublicKey remote) throws Exception {
        KeyAgreement agreement = KeyAgreement.getInstance(curve);
        agreement.init(local);
        agreement.doPhase(remote, true);
        return agreement.generateSecret();
    }

    private SecretKey deriveSecret(byte[] rawAgreement) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(id().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return new SecretKeySpec(mac.doFinal(rawAgreement), "AES");
    }
}
