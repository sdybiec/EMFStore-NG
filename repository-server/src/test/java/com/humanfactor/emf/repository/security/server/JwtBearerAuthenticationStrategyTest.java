package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The OIDC bearer-token verifier ({@link JwtBearerAuthenticationStrategy}): every accept/reject decision on a
 * real RS256-signed JWT, with the signing key supplied through the {@link JwkSource} seam (no network) and the
 * clock injected so expiry is deterministic.
 */
class JwtBearerAuthenticationStrategyTest {

    private static final String ISSUER = "https://idp.example.com/realms/vellum";
    private static final String AUDIENCE = "vellum";
    private static final String KID = "k1";
    private static final long NOW = 1_700_000_000_000L; // fixed wall clock (millis)
    private static final long SKEW = 60_000;

    private KeyPair keyPair;
    private JwtBearerAuthenticationStrategy strategy;

    @BeforeEach
    void setUp() throws Exception {
        keyPair = TestJwts.rsaKeyPair();
        JwkSource jwks = kid -> KID.equals(kid) ? keyPair.getPublic() : null;
        LongSupplier clock = () -> NOW;
        strategy = new JwtBearerAuthenticationStrategy(ISSUER, AUDIENCE, "preferred_username", jwks, clock, SKEW);
    }

    private Map<String, Object> claims() {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("iss", ISSUER);
        c.put("aud", AUDIENCE);
        c.put("sub", "alice-sub");
        c.put("preferred_username", "alice");
        c.put("exp", NOW / 1000 + 3600);
        return c;
    }

    private String authenticate(String token) {
        return strategy.authenticate(new Credentials("", token));
    }

    @Test
    void aValidTokenAuthenticatesToTheUsernameClaim() {
        assertEquals("alice", authenticate(TestJwts.mint(KID, keyPair.getPrivate(), claims())));
    }

    @Test
    void thePrincipalFallsBackToSubWhenTheUsernameClaimIsAbsent() {
        Map<String, Object> c = claims();
        c.remove("preferred_username");
        assertEquals("alice-sub", authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
    }

    @Test
    void aTokenSignedByTheWrongKeyIsRejected() throws Exception {
        KeyPair impostor = TestJwts.rsaKeyPair();
        String token = TestJwts.mint(KID, impostor.getPrivate(), claims()); // kid resolves to the real key
        AuthenticationException e = assertThrows(AuthenticationException.class, () -> authenticate(token));
        assertTrue(e.getMessage().contains("signature"), e.getMessage());
    }

    @Test
    void anExpiredTokenIsRejected() {
        Map<String, Object> c = claims();
        c.put("exp", NOW / 1000 - 3600);
        AuthenticationException e = assertThrows(AuthenticationException.class,
                () -> authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
        assertTrue(e.getMessage().contains("expired"), e.getMessage());
    }

    @Test
    void aNotYetValidTokenIsRejected() {
        Map<String, Object> c = claims();
        c.put("nbf", NOW / 1000 + 3600);
        AuthenticationException e = assertThrows(AuthenticationException.class,
                () -> authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
        assertTrue(e.getMessage().contains("not yet valid"), e.getMessage());
    }

    @Test
    void anIssuerMismatchIsRejected() {
        Map<String, Object> c = claims();
        c.put("iss", "https://evil.example.com");
        assertThrows(AuthenticationException.class, () -> authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
    }

    @Test
    void anAudienceMismatchIsRejected() {
        Map<String, Object> c = claims();
        c.put("aud", "some-other-service");
        assertThrows(AuthenticationException.class, () -> authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
    }

    @Test
    void anAudienceArrayContainingTheAudienceIsAccepted() {
        Map<String, Object> c = claims();
        c.put("aud", List.of("other-service", AUDIENCE));
        assertEquals("alice", authenticate(TestJwts.mint(KID, keyPair.getPrivate(), c)));
    }

    @Test
    void anUnknownKeyIdIsRejected() {
        String token = TestJwts.mint("rotated-away", keyPair.getPrivate(), claims());
        AuthenticationException e = assertThrows(AuthenticationException.class, () -> authenticate(token));
        assertTrue(e.getMessage().contains("signing key"), e.getMessage());
    }

    @Test
    void anEs256TokenAuthenticates() throws Exception {
        KeyPair ec = TestJwts.ecKeyPair("P-256");
        JwkSource jwks = kid -> KID.equals(kid) ? ec.getPublic() : null;
        JwtBearerAuthenticationStrategy es = new JwtBearerAuthenticationStrategy(
                ISSUER, AUDIENCE, "preferred_username", jwks, () -> NOW, SKEW);
        String token = TestJwts.mintEc(KID, "ES256", ec.getPrivate(), claims());
        assertEquals("alice", es.authenticate(new Credentials("", token)));
    }

    @Test
    void anEs256TokenSignedByTheWrongKeyIsRejected() throws Exception {
        KeyPair ec = TestJwts.ecKeyPair("P-256");
        KeyPair impostor = TestJwts.ecKeyPair("P-256");
        JwkSource jwks = kid -> KID.equals(kid) ? ec.getPublic() : null; // kid resolves to the real key
        JwtBearerAuthenticationStrategy es = new JwtBearerAuthenticationStrategy(
                ISSUER, AUDIENCE, "preferred_username", jwks, () -> NOW, SKEW);
        String token = TestJwts.mintEc(KID, "ES256", impostor.getPrivate(), claims());
        assertThrows(AuthenticationException.class, () -> es.authenticate(new Credentials("", token)));
    }

    @Test
    void anEdDsaTokenAuthenticates() throws Exception {
        KeyPair ed = TestJwts.ed25519KeyPair();
        JwkSource jwks = kid -> KID.equals(kid) ? ed.getPublic() : null;
        JwtBearerAuthenticationStrategy edStrategy = new JwtBearerAuthenticationStrategy(
                ISSUER, AUDIENCE, "preferred_username", jwks, () -> NOW, SKEW);
        String token = TestJwts.mintEdDsa(KID, ed.getPrivate(), claims());
        assertEquals("alice", edStrategy.authenticate(new Credentials("", token)));
    }

    @Test
    void anEdDsaTokenSignedByTheWrongKeyIsRejected() throws Exception {
        KeyPair ed = TestJwts.ed25519KeyPair();
        KeyPair impostor = TestJwts.ed25519KeyPair();
        JwkSource jwks = kid -> KID.equals(kid) ? ed.getPublic() : null; // kid resolves to the real key
        JwtBearerAuthenticationStrategy edStrategy = new JwtBearerAuthenticationStrategy(
                ISSUER, AUDIENCE, "preferred_username", jwks, () -> NOW, SKEW);
        String token = TestJwts.mintEdDsa(KID, impostor.getPrivate(), claims());
        assertThrows(AuthenticationException.class, () -> edStrategy.authenticate(new Credentials("", token)));
    }

    @Test
    void anUnsupportedAlgorithmIsRejected() {
        // A token claiming an unsupported alg (here HS256) is rejected before any signature work.
        String token = TestJwts.mint(KID, "HS256", keyPair.getPrivate(), claims());
        AuthenticationException e = assertThrows(AuthenticationException.class, () -> authenticate(token));
        assertTrue(e.getMessage().contains("alg"), e.getMessage());
    }

    @Test
    void anEmptyOrMalformedTokenIsRejected() {
        assertThrows(AuthenticationException.class, () -> authenticate(""));
        assertThrows(AuthenticationException.class, () -> authenticate("only.two"));
    }
}
