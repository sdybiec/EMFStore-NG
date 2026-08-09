package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.transport.Json;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Test-only helpers for the OIDC bearer-token path: generate an RSA key pair, mint a signed JWT, and render the
 * matching JWKS document — all with the JDK, so tests exercise the real signature and key-decoding paths.
 */
public final class TestJwts {

    private TestJwts() {
    }

    public static KeyPair rsaKeyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** Mints an {@code RS256} JWT with the given {@code kid} over the claims, signed by {@code key}. */
    public static String mint(String kid, PrivateKey key, Map<String, Object> claims) {
        return mint(kid, "RS256", key, claims);
    }

    /** As {@link #mint(String, PrivateKey, Map)} but with an explicit header {@code alg} (always RSA-signed). */
    public static String mint(String kid, String alg, PrivateKey key, Map<String, Object> claims) {
        String header = b64(Json.write(Json.obj("alg", alg, "typ", "JWT", "kid", kid)));
        String payload = b64(Json.write(claims));
        String signingInput = header + "." + payload;
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(key);
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
            return signingInput + "." + signature;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Renders a JWKS document exposing the key pair's public RSA key under {@code kid}. */
    public static String jwksJson(String kid, KeyPair keyPair) {
        RSAPublicKey pub = (RSAPublicKey) keyPair.getPublic();
        return Json.write(Json.obj("keys", List.of(Json.obj(
                "kty", "RSA", "use", "sig", "alg", "RS256", "kid", kid,
                "n", b64(pub.getModulus()), "e", b64(pub.getPublicExponent())))));
    }

    private static String b64(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64(BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            bytes = Arrays.copyOfRange(bytes, 1, bytes.length); // drop the sign byte for a JWK uint
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
