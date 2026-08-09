package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.transport.Json;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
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

    /** An EC key pair on a JWK named curve ({@code P-256}/{@code P-384}/{@code P-521}). */
    public static KeyPair ecKeyPair(String jwkCurve) throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec(stdCurve(jwkCurve)));
        return generator.generateKeyPair();
    }

    /** An Ed25519 (EdDSA) key pair. */
    public static KeyPair ed25519KeyPair() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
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

    /** Mints an {@code ES*} JWT (raw {@code R||S} JOSE signature) over the claims, signed by an EC key. */
    public static String mintEc(String kid, String alg, PrivateKey key, Map<String, Object> claims) {
        String header = b64(Json.write(Json.obj("alg", alg, "typ", "JWT", "kid", kid)));
        String payload = b64(Json.write(claims));
        String signingInput = header + "." + payload;
        try {
            Signature signer = Signature.getInstance(p1363(alg));
            signer.initSign(key);
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
            return signingInput + "." + signature;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Mints an {@code EdDSA} JWT (raw 64-byte Ed25519 signature) over the claims, signed by an Ed25519 key. */
    public static String mintEdDsa(String kid, PrivateKey key, Map<String, Object> claims) {
        String header = b64(Json.write(Json.obj("alg", "EdDSA", "typ", "JWT", "kid", kid)));
        String payload = b64(Json.write(claims));
        String signingInput = header + "." + payload;
        try {
            Signature signer = Signature.getInstance("Ed25519");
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

    /** Renders a JWKS document exposing the key pair's public EC key (curve {@code jwkCurve}) under {@code kid}. */
    public static String ecJwksJson(String kid, String jwkCurve, KeyPair keyPair) {
        ECPublicKey pub = (ECPublicKey) keyPair.getPublic();
        int fieldBytes = switch (jwkCurve) {
            case "P-256" -> 32;
            case "P-384" -> 48;
            case "P-521" -> 66;
            default -> throw new IllegalArgumentException(jwkCurve);
        };
        return Json.write(Json.obj("keys", List.of(Json.obj(
                "kty", "EC", "use", "sig", "crv", jwkCurve, "kid", kid,
                "x", b64Fixed(pub.getW().getAffineX(), fieldBytes),
                "y", b64Fixed(pub.getW().getAffineY(), fieldBytes)))));
    }

    /** Renders a JWKS document exposing the key pair's public Ed25519 (OKP) key under {@code kid}. */
    public static String okpJwksJson(String kid, KeyPair keyPair) {
        byte[] encoded = keyPair.getPublic().getEncoded(); // X.509 SPKI; the raw key is its trailing 32 bytes
        byte[] raw = Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        return Json.write(Json.obj("keys", List.of(Json.obj(
                "kty", "OKP", "use", "sig", "crv", "Ed25519", "kid", kid,
                "x", Base64.getUrlEncoder().withoutPadding().encodeToString(raw)))));
    }

    private static String stdCurve(String jwkCurve) {
        return switch (jwkCurve) {
            case "P-256" -> "secp256r1";
            case "P-384" -> "secp384r1";
            case "P-521" -> "secp521r1";
            default -> throw new IllegalArgumentException(jwkCurve);
        };
    }

    private static String p1363(String alg) {
        return switch (alg) {
            case "ES256" -> "SHA256withECDSAinP1363Format";
            case "ES384" -> "SHA384withECDSAinP1363Format";
            case "ES512" -> "SHA512withECDSAinP1363Format";
            default -> throw new IllegalArgumentException("not an ES* alg: " + alg);
        };
    }

    /** Base64url-encodes an EC coordinate as a fixed {@code length}-byte big-endian field element. */
    private static String b64Fixed(BigInteger value, int length) {
        byte[] raw = value.toByteArray();
        byte[] fixed = new byte[length];
        if (raw.length >= length) {
            System.arraycopy(raw, raw.length - length, fixed, 0, length); // drop any leading sign/zero bytes
        } else {
            System.arraycopy(raw, 0, fixed, length - raw.length, raw.length); // left-pad with zeros
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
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
