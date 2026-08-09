package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AuthenticationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.transport.Json;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * OIDC / OAuth 2.0 authentication by <b>bearer-token verification</b> (spec §10): the client presents an
 * identity-provider-issued JWT (in the credential's password field) and this strategy verifies it
 * <em>offline</em> — no per-login call to the IdP — then takes the principal from a token claim. It implements
 * the same {@link AuthenticationStrategy} SPI as the in-memory and LDAP defaults, so the server is unaware which
 * is wired in, and unlike LDAP it never handles the user's password: the token was minted by the IdP after its
 * own login.
 *
 * <p>Verification, in order (any failure ⇒ {@link AuthenticationException}, i.e. HTTP 401):
 * <ol>
 *   <li>the token is three dot-separated base64url segments;</li>
 *   <li>the header names a supported RSA signature algorithm ({@code RS256}/{@code RS384}/{@code RS512}) — the
 *       unsigned {@code none} alg and everything else are rejected;</li>
 *   <li>the header's {@code kid} resolves through the {@link JwkSource} to a public key, and the signature over
 *       {@code header.payload} verifies under it;</li>
 *   <li>the {@code iss} claim equals the configured issuer, the {@code aud} claim (a string or array) contains
 *       the configured audience, and the current time is within {@code exp} (and {@code nbf} if present),
 *       allowing a small clock-skew leeway;</li>
 *   <li>the principal is the configured username claim (default {@code preferred_username}), falling back to
 *       {@code sub}.</li>
 * </ol>
 *
 * <p><b>Scope:</b> the RSA (PKCS&nbsp;#1 v1.5, {@code RS256}/{@code RS384}/{@code RS512}), ECDSA
 * ({@code ES256}/{@code ES384}/{@code ES512}), and EdDSA ({@code Ed25519}) signature families — those OIDC
 * providers use. JOSE encodes an ECDSA signature as a raw {@code R||S} concatenation, which the JDK verifies
 * directly through its {@code …inP1363Format} signature algorithms; an EdDSA signature is the raw 64-byte
 * Ed25519 signature the JDK verifies directly — so no DER transcoding is needed for either. Only tokens are read
 * — no {@code aud}-less introspection, no refresh — so a leaked token is bounded by its own {@code exp} (and
 * Vellum's own session TTL on top).
 */
public final class JwtBearerAuthenticationStrategy implements AuthenticationStrategy {

    /**
     * JOSE {@code alg} → JCA signature algorithm. RSA (PKCS#1 v1.5), ECDSA, and EdDSA; the ECDSA entries use the
     * {@code inP1363Format} variants so the JDK verifies JOSE's raw {@code R||S} signature bytes directly, and
     * {@code EdDSA} maps to {@code Ed25519} whose raw signature is likewise JOSE's on-the-wire form.
     */
    private static final Map<String, String> ALGS = Map.of(
            "RS256", "SHA256withRSA", "RS384", "SHA384withRSA", "RS512", "SHA512withRSA",
            "ES256", "SHA256withECDSAinP1363Format",
            "ES384", "SHA384withECDSAinP1363Format",
            "ES512", "SHA512withECDSAinP1363Format",
            "EdDSA", "Ed25519");

    private final String issuer;
    private final String audience;
    private final String usernameClaim;
    private final JwkSource jwks;
    private final LongSupplier clockMillis;
    private final long clockSkewMillis;

    /**
     * @param issuer          the expected {@code iss} claim (the IdP's issuer URL)
     * @param audience        the expected {@code aud} value (this resource server's identifier)
     * @param usernameClaim   the claim used as the principal; blank ⇒ {@code preferred_username}
     * @param jwks            the signing-key lookup ({@link HttpJwkSource} in production)
     * @param clockMillis     the wall clock (injected so expiry is deterministically testable)
     * @param clockSkewMillis leeway applied to {@code exp}/{@code nbf} for clock drift between hosts
     */
    public JwtBearerAuthenticationStrategy(String issuer, String audience, String usernameClaim, JwkSource jwks,
                                           LongSupplier clockMillis, long clockSkewMillis) {
        this.issuer = Objects.requireNonNull(issuer, "issuer");
        this.audience = Objects.requireNonNull(audience, "audience");
        this.usernameClaim = usernameClaim == null || usernameClaim.isBlank() ? "preferred_username" : usernameClaim;
        this.jwks = Objects.requireNonNull(jwks, "jwks");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        this.clockSkewMillis = clockSkewMillis;
    }

    @Override
    public String authenticate(Credentials credentials) {
        String token = credentials.password();
        if (token == null || token.isBlank()) {
            throw new AuthenticationException("no bearer token presented");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3) {
            throw new AuthenticationException("malformed JWT (expected three dot-separated segments)");
        }

        Map<String, Object> header = decodeSegment(parts[0], "header");
        String alg = asString(header.get("alg"));
        String jca = ALGS.get(alg);
        if (jca == null) {
            throw new AuthenticationException(
                    "unsupported JWT alg '" + alg + "' (supported: " + ALGS.keySet() + ")");
        }
        String kid = asString(header.get("kid"));
        PublicKey key = jwks.findKey(kid == null ? "" : kid);
        if (key == null) {
            throw new AuthenticationException("no signing key for kid '" + kid + "'");
        }
        verifySignature(jca, key, parts[0] + '.' + parts[1], parts[2]);

        Map<String, Object> claims = decodeSegment(parts[1], "payload");
        requireIssuer(claims);
        requireAudience(claims);
        requireUnexpired(claims);

        String principal = asString(claims.get(usernameClaim));
        if (principal == null || principal.isBlank()) {
            principal = asString(claims.get("sub"));
        }
        if (principal == null || principal.isBlank()) {
            throw new AuthenticationException("token carries no '" + usernameClaim + "' or 'sub' claim");
        }
        return principal;
    }

    private void verifySignature(String jca, PublicKey key, String signingInput, String signatureSegment) {
        try {
            Signature verifier = Signature.getInstance(jca);
            verifier.initVerify(key);
            verifier.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(Base64.getUrlDecoder().decode(signatureSegment))) {
                throw new AuthenticationException("JWT signature verification failed");
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new AuthenticationException("JWT signature could not be verified: " + e.getMessage());
        }
    }

    private void requireIssuer(Map<String, Object> claims) {
        if (!issuer.equals(asString(claims.get("iss")))) {
            throw new AuthenticationException("JWT issuer mismatch (expected " + issuer + ")");
        }
    }

    private void requireAudience(Map<String, Object> claims) {
        Object aud = claims.get("aud");
        boolean ok = aud instanceof String s ? audience.equals(s)
                : aud instanceof List<?> l && l.contains(audience);
        if (!ok) {
            throw new AuthenticationException("JWT audience does not include " + audience);
        }
    }

    private void requireUnexpired(Map<String, Object> claims) {
        long now = clockMillis.getAsLong();
        Long expMillis = epochMillis(claims.get("exp"));
        if (expMillis == null) {
            throw new AuthenticationException("JWT has no exp claim");
        }
        if (now > expMillis + clockSkewMillis) {
            throw new AuthenticationException("JWT has expired");
        }
        Long nbfMillis = epochMillis(claims.get("nbf"));
        if (nbfMillis != null && now < nbfMillis - clockSkewMillis) {
            throw new AuthenticationException("JWT is not yet valid (nbf)");
        }
    }

    private static Map<String, Object> decodeSegment(String segment, String what) {
        try {
            String json = new String(Base64.getUrlDecoder().decode(segment), StandardCharsets.UTF_8);
            return Json.parseObject(json);
        } catch (IllegalArgumentException e) {
            throw new AuthenticationException("JWT " + what + " is not valid base64url JSON");
        }
    }

    /** A JWT numeric-date claim ({@code exp}/{@code nbf}, epoch seconds) as epoch millis, or null if absent. */
    private static Long epochMillis(Object claim) {
        return claim instanceof Number n ? n.longValue() * 1000L : null;
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }
}
