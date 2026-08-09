package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.transport.Json;

import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The production {@link JwkSource}: fetches and caches an identity provider's JWKS (JSON Web Key Set) over HTTP,
 * building a {@link PublicKey} for each RSA key so {@link JwtBearerAuthenticationStrategy} can verify token
 * signatures without a per-login round trip. No external dependency — {@code java.net.http} and
 * {@code java.security} ship with the JRE, and the JSON is parsed by the transport's dependency-free
 * {@link Json} reader.
 *
 * <p><b>Caching &amp; rotation.</b> The key set is cached for a TTL (default five minutes). A lookup for a
 * {@code kid} not in the cache forces one refresh — the standard way to pick up a key the IdP has rotated in —
 * but that forced refresh is coalesced by a short minimum interval so a flood of tokens bearing an unknown
 * {@code kid} cannot turn into a fetch storm against the IdP. Refreshes are single-flighted under a lock; the
 * hot read path is a volatile snapshot with no locking.
 *
 * <p>RSA ({@code "kty":"RSA"}), EC ({@code "kty":"EC"}, curves P-256/P-384/P-521), and Ed25519
 * ({@code "kty":"OKP"}, {@code "crv":"Ed25519"}) keys are materialized, matching the signature families the
 * strategy verifies; other key types or curves in the set are skipped rather than failing the whole fetch. A
 * non-200 response or a transport error surfaces as an {@link IllegalStateException} (an infrastructure failure,
 * never a silent empty key set that would reject every token as unauthenticated). Point it at an {@code https://}
 * JWKS URI.
 */
public final class HttpJwkSource implements JwkSource {

    private static final long DEFAULT_TTL_MILLIS = 300_000;      // 5 minutes
    private static final long DEFAULT_MIN_REFETCH_MILLIS = 10_000; // coalesce unknown-kid refreshes
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    private final URI jwksUri;
    private final HttpClient http;
    private final long ttlMillis;
    private final long minRefetchMillis;
    private final LongSupplier clockMillis;

    private volatile Map<String, PublicKey> cache = Map.of();
    private volatile long lastFetchMillis = Long.MIN_VALUE;

    /** Production: a JDK HTTP client with a five-minute key TTL and the system clock. */
    public HttpJwkSource(URI jwksUri) {
        this(jwksUri, HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build(),
                DEFAULT_TTL_MILLIS, DEFAULT_MIN_REFETCH_MILLIS, System::currentTimeMillis);
    }

    /** Testable core: an injected client, TTL, minimum refetch interval, and clock. */
    HttpJwkSource(URI jwksUri, HttpClient http, long ttlMillis, long minRefetchMillis, LongSupplier clockMillis) {
        this.jwksUri = jwksUri;
        this.http = http;
        this.ttlMillis = ttlMillis;
        this.minRefetchMillis = minRefetchMillis;
        this.clockMillis = clockMillis;
    }

    @Override
    public PublicKey findKey(String kid) {
        Map<String, PublicKey> keys = fresh() ? cache : refresh(false);
        PublicKey key = keys.get(kid);
        if (key == null) {
            keys = refresh(true); // unknown kid — the IdP may have rotated; try once more (rate-limited)
            key = keys.get(kid);
        }
        return key;
    }

    private boolean fresh() {
        return lastFetchMillis != Long.MIN_VALUE && clockMillis.getAsLong() - lastFetchMillis < ttlMillis;
    }

    /**
     * Returns a current key set, fetching if needed. {@code forced} handles the unknown-{@code kid} retry: it
     * refetches even within the TTL, but not more often than {@code minRefetchMillis}, so an unknown-kid flood
     * coalesces into at most one fetch per interval.
     */
    private synchronized Map<String, PublicKey> refresh(boolean forced) {
        long now = clockMillis.getAsLong();
        boolean cold = lastFetchMillis == Long.MIN_VALUE;
        boolean stale = cold || now - lastFetchMillis >= ttlMillis;
        boolean allowedForced = forced && !cold && now - lastFetchMillis >= minRefetchMillis;
        if (!stale && !allowedForced) {
            return cache; // another thread refreshed, or the forced retry is rate-limited
        }
        Map<String, PublicKey> parsed = fetchAndParse();
        cache = parsed;
        lastFetchMillis = now;
        return parsed;
    }

    private Map<String, PublicKey> fetchAndParse() {
        String body;
        try {
            HttpResponse<String> response = http.send(
                    HttpRequest.newBuilder(jwksUri).GET().timeout(HTTP_TIMEOUT).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("JWKS fetch " + jwksUri + " returned HTTP " + response.statusCode());
            }
            body = response.body();
        } catch (IOException e) {
            throw new IllegalStateException("JWKS fetch failed: " + jwksUri, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("JWKS fetch interrupted: " + jwksUri, e);
        }
        return parseKeys(body);
    }

    private static Map<String, PublicKey> parseKeys(String json) {
        Map<String, Object> root = Json.parseObject(json);
        if (!(root.get("keys") instanceof List<?> keys)) {
            throw new IllegalStateException("JWKS response has no 'keys' array");
        }
        Map<String, PublicKey> out = new HashMap<>();
        for (Object entry : keys) {
            if (!(entry instanceof Map<?, ?> jwk)) {
                continue;
            }
            String kid = jwk.get("kid") instanceof String s ? s : "";
            try {
                PublicKey key = buildKey(jwk);
                if (key != null) {
                    out.put(kid, key);
                }
            } catch (RuntimeException | GeneralSecurityException malformed) {
                // Skip a single malformed key rather than reject the whole key set.
            }
        }
        return Map.copyOf(out);
    }

    /** The fixed X.509 SubjectPublicKeyInfo prefix for a raw 32-byte Ed25519 public key (OID 1.3.101.112). */
    private static final byte[] ED25519_SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    /** Materializes a supported JWK (RSA, EC on a named curve, or Ed25519 OKP), or {@code null} if unsupported. */
    private static PublicKey buildKey(Map<?, ?> jwk) throws GeneralSecurityException {
        String kty = jwk.get("kty") instanceof String s ? s : "";
        return switch (kty) {
            case "RSA" -> KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                    base64UrlUint((String) jwk.get("n")), base64UrlUint((String) jwk.get("e"))));
            case "EC" -> ecKey(jwk);
            case "OKP" -> okpKey(jwk);
            default -> null; // skip an unsupported key type rather than fail the set
        };
    }

    private static PublicKey okpKey(Map<?, ?> jwk) throws GeneralSecurityException {
        if (!"Ed25519".equals(jwk.get("crv") instanceof String s ? s : "")) {
            return null; // only the Ed25519 curve is supported
        }
        byte[] raw = Base64.getUrlDecoder().decode((String) jwk.get("x"));
        if (raw.length != 32) {
            return null; // not a well-formed Ed25519 public key
        }
        byte[] spki = new byte[ED25519_SPKI_PREFIX.length + raw.length];
        System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
        System.arraycopy(raw, 0, spki, ED25519_SPKI_PREFIX.length, raw.length);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
    }

    private static PublicKey ecKey(Map<?, ?> jwk) throws GeneralSecurityException {
        String stdCurve = switch (jwk.get("crv") instanceof String s ? s : "") {
            case "P-256" -> "secp256r1";
            case "P-384" -> "secp384r1";
            case "P-521" -> "secp521r1";
            default -> null;
        };
        if (stdCurve == null) {
            return null; // skip an unsupported curve
        }
        AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec(stdCurve));
        ECParameterSpec ecSpec = params.getParameterSpec(ECParameterSpec.class);
        ECPoint w = new ECPoint(base64UrlUint((String) jwk.get("x")), base64UrlUint((String) jwk.get("y")));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, ecSpec));
    }

    /** Decodes a base64url big-endian unsigned integer (a JWK {@code n}/{@code e}/{@code x}/{@code y} member). */
    private static BigInteger base64UrlUint(String value) {
        return new BigInteger(1, Base64.getUrlDecoder().decode(value));
    }
}
