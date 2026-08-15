package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AuthenticationStrategy;
import com.humanfactor.emf.repository.security.ChainedAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.JwtBearerAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.LdapAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.LocalPasswordAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.TestJwts;

import com.sun.net.httpserver.HttpServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The config-selectable identity provider (spec §10): {@code vellum.auth.provider} chooses which
 * {@link AuthenticationStrategy} {@link ServerLauncher} wires in, so a real deployment binds a directory
 * through configuration alone — no composition-root Java. This test exercises the whole selection path
 * ({@code vellum.auth.*} → {@link ServerLauncher.Config.Auth} → {@link ServerLauncher#authenticationStrategy})
 * against a <em>real</em> embedded LDAP directory (UnboundID {@link InMemoryDirectoryServer}), so the
 * {@code ldap} branch authenticates over the actual JDK-JNDI bind rather than a fake.
 */
class ServerLauncherAuthTest {

    private static final String BASE_DN = "dc=example,dc=com";
    private static final String DN_PATTERN = "uid={0},ou=people,dc=example,dc=com";

    private static final String OIDC_ISSUER = "https://idp.example.com/realms/vellum";
    private static final String OIDC_AUDIENCE = "vellum";

    private InMemoryDirectoryServer ldap;
    private String ldapUrl;
    private HttpServer jwksServer;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE_DN);
        config.setSchema(null); // relax schema so test entries load without a full schema set
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("test", 0)); // ephemeral port
        ldap = new InMemoryDirectoryServer(config);
        ldap.startListening();
        ldapUrl = "ldap://localhost:" + ldap.getListenPort();
        ldap.add("dn: " + BASE_DN, "objectClass: top", "objectClass: domain", "dc: example");
        ldap.add("dn: ou=people," + BASE_DN, "objectClass: top", "objectClass: organizationalUnit", "ou: people");
        ldap.add("dn: uid=alice,ou=people," + BASE_DN, "objectClass: top", "objectClass: person",
                "objectClass: organizationalPerson", "objectClass: inetOrgPerson",
                "uid: alice", "cn: Alice", "sn: Example", "userPassword: s3cret-alice");
    }

    @AfterEach
    void tearDown() {
        if (ldap != null) {
            ldap.shutDown(true);
        }
        if (jwksServer != null) {
            jwksServer.stop(0);
        }
    }

    /** Starts a loopback JWKS endpoint publishing {@code kid}'s RSA key, and returns its URI. */
    private String startJwks(String kid, KeyPair keyPair) throws Exception {
        return startJwks(TestJwts.jwksJson(kid, keyPair));
    }

    /** Starts a loopback JWKS endpoint serving {@code jwksBody}, and returns its URI. */
    private String startJwks(String jwksBody) throws Exception {
        jwksServer = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        byte[] body = jwksBody.getBytes(StandardCharsets.UTF_8);
        jwksServer.createContext("/jwks", exchange -> {
            exchange.sendResponseHeaders(200, body.length);
            try (var os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        jwksServer.start();
        return "http://localhost:" + jwksServer.getAddress().getPort() + "/jwks";
    }

    private static ServerLauncher.Config config(Map<String, String> values) {
        return ServerLauncher.Config.from(
                com.humanfactor.emf.repository.config.Config.of(ConfigSource.map(values)));
    }

    @Test
    void defaultProviderIsTheInMemoryUserMap() {
        ServerLauncher.Config config = config(Map.of("vellum.users", "admin:s3cret"));
        assertEquals(ServerLauncher.Config.Auth.Provider.MEMORY, config.auth().provider());

        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);
        assertInstanceOf(InMemoryAuthenticationStrategy.class, strategy);
        assertEquals("admin", strategy.authenticate(new Credentials("admin", "s3cret")));
        assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("admin", "wrong")));
    }

    @Test
    void ldapProviderBindsAgainstTheConfiguredDirectory() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "ldap",
                "vellum.auth.ldap.url", ldapUrl,
                "vellum.auth.ldap.dn-pattern", DN_PATTERN));
        assertEquals(ServerLauncher.Config.Auth.Provider.LDAP, config.auth().provider());
        assertEquals(ldapUrl, config.auth().ldapUrl());

        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);
        assertInstanceOf(LdapAuthenticationStrategy.class, strategy);
        // A real JNDI bind against the embedded directory — the selected strategy authenticates end to end.
        assertEquals("alice", strategy.authenticate(new Credentials("alice", "s3cret-alice")));
        assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("alice", "wrong")));
    }

    @Test
    void oidcConfigSelectsTheJwtBearerStrategy() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "oidc",
                "vellum.auth.oidc.issuer", OIDC_ISSUER,
                "vellum.auth.oidc.audience", OIDC_AUDIENCE,
                "vellum.auth.oidc.jwks-uri", "https://idp.example.com/jwks",
                "vellum.auth.oidc.username-claim", "email"));
        assertEquals(ServerLauncher.Config.Auth.Provider.OIDC, config.auth().provider());
        assertEquals(OIDC_ISSUER, config.auth().oidcIssuer());
        assertEquals("email", config.auth().oidcUsernameClaim());
        assertInstanceOf(JwtBearerAuthenticationStrategy.class, ServerLauncher.authenticationStrategy(config));
    }

    @Test
    void oidcProviderVerifiesATokenAgainstTheConfiguredJwks() throws Exception {
        KeyPair keyPair = TestJwts.rsaKeyPair();
        String jwksUri = startJwks("k1", keyPair);
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "oidc",
                "vellum.auth.oidc.issuer", OIDC_ISSUER,
                "vellum.auth.oidc.audience", OIDC_AUDIENCE,
                "vellum.auth.oidc.jwks-uri", jwksUri));
        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", OIDC_ISSUER);
        claims.put("aud", OIDC_AUDIENCE);
        claims.put("sub", "alice-sub");
        claims.put("preferred_username", "alice");
        claims.put("exp", System.currentTimeMillis() / 1000 + 3600);
        String token = TestJwts.mint("k1", keyPair.getPrivate(), claims);

        // End to end: the config-selected strategy fetches the served JWKS and verifies a real RS256 token.
        assertEquals("alice", strategy.authenticate(new Credentials("", token)));
        assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("", token + "tampered")));
    }

    @Test
    void oidcVerifiesAnEs256TokenAgainstTheConfiguredJwks() throws Exception {
        KeyPair ec = TestJwts.ecKeyPair("P-256");
        String jwksUri = startJwks(TestJwts.ecJwksJson("k1", "P-256", ec));
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "oidc",
                "vellum.auth.oidc.issuer", OIDC_ISSUER,
                "vellum.auth.oidc.audience", OIDC_AUDIENCE,
                "vellum.auth.oidc.jwks-uri", jwksUri));
        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", OIDC_ISSUER);
        claims.put("aud", OIDC_AUDIENCE);
        claims.put("sub", "alice-sub");
        claims.put("preferred_username", "alice");
        claims.put("exp", System.currentTimeMillis() / 1000 + 3600);
        String token = TestJwts.mintEc("k1", "ES256", ec.getPrivate(), claims);

        // End to end with an ECDSA (ES256) token: the JOSE R||S signature verifies against the fetched EC key.
        assertEquals("alice", strategy.authenticate(new Credentials("", token)));
    }

    @Test
    void oidcVerifiesAnEdDsaTokenAgainstTheConfiguredJwks() throws Exception {
        KeyPair ed = TestJwts.ed25519KeyPair();
        String jwksUri = startJwks(TestJwts.okpJwksJson("k1", ed));
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "oidc",
                "vellum.auth.oidc.issuer", OIDC_ISSUER,
                "vellum.auth.oidc.audience", OIDC_AUDIENCE,
                "vellum.auth.oidc.jwks-uri", jwksUri));
        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", OIDC_ISSUER);
        claims.put("aud", OIDC_AUDIENCE);
        claims.put("sub", "alice-sub");
        claims.put("preferred_username", "alice");
        claims.put("exp", System.currentTimeMillis() / 1000 + 3600);
        String token = TestJwts.mintEdDsa("k1", ed.getPrivate(), claims);

        // End to end with an EdDSA (Ed25519) token: the raw Ed25519 signature verifies against the fetched key.
        assertEquals("alice", strategy.authenticate(new Credentials("", token)));
    }

    @Test
    void oidcWithoutIssuerFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "oidc",
                        "vellum.auth.oidc.audience", OIDC_AUDIENCE,
                        "vellum.auth.oidc.jwks-uri", "https://idp.example.com/jwks")));
        assertTrue(e.getMessage().contains("vellum.auth.oidc.issuer"), e.getMessage());
    }

    @Test
    void oidcWithoutAudienceFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "oidc",
                        "vellum.auth.oidc.issuer", OIDC_ISSUER,
                        "vellum.auth.oidc.jwks-uri", "https://idp.example.com/jwks")));
        assertTrue(e.getMessage().contains("vellum.auth.oidc.audience"), e.getMessage());
    }

    @Test
    void oidcWithoutJwksUriFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "oidc",
                        "vellum.auth.oidc.issuer", OIDC_ISSUER,
                        "vellum.auth.oidc.audience", OIDC_AUDIENCE)));
        assertTrue(e.getMessage().contains("vellum.auth.oidc.jwks-uri"), e.getMessage());
    }

    private static final AtomicInteger LOCAL_DB = new AtomicInteger();

    @Test
    void localConfigSelectsTheLocalPasswordStrategyAndBootstrapsAnAdmin() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));
        assertEquals(ServerLauncher.Config.Auth.Provider.LOCAL, config.auth().provider());

        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config); // no datasource → in-memory
        assertInstanceOf(LocalPasswordAuthenticationStrategy.class, strategy);
        assertEquals("root", strategy.authenticate(new Credentials("root", "hunter2")));
        assertThrows(AuthenticationException.class, () -> strategy.authenticate(new Credentials("root", "nope")));
    }

    @Test
    void localBootstrapPersistsToTheFleetDatasourceAndIsIdempotent() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:launch-cred-" + LOCAL_DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));

        // First selection seeds the admin into the shared store...
        assertEquals("root", ServerLauncher.authenticationStrategy(config, ds)
                .authenticate(new Credentials("root", "hunter2")));
        // ...a second node over the same datasource authenticates the already-seeded user (bootstrap is idempotent).
        assertEquals("root", ServerLauncher.authenticationStrategy(config, ds)
                .authenticate(new Credentials("root", "hunter2")));
    }

    @Test
    void localPhase3ProtectionKeysParse() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.max-login-failures", "5",
                "vellum.auth.local.lockout-seconds", "120",
                "vellum.auth.local.min-password-length", "12",
                "vellum.auth.local.password-denylist", "password, hunter2"));
        assertEquals(5, config.auth().localMaxLoginFailures());
        assertEquals(120, config.auth().localLockoutSeconds());
        assertEquals(12, config.auth().localMinPasswordLength());
        assertEquals("password, hunter2", config.auth().localPasswordDenylist());
    }

    @Test
    void localLockoutRefusesEvenACorrectPasswordAfterTooManyFailures() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.max-login-failures", "2",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));
        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);

        // Two failures reach the threshold and lock the account (base window is 60s — still open during the test).
        for (int i = 0; i < 2; i++) {
            assertThrows(AuthenticationException.class,
                    () -> strategy.authenticate(new Credentials("root", "wrong")));
        }
        AuthenticationException locked = assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("root", "hunter2")));
        assertTrue(locked.getMessage().contains("locked"), locked.getMessage());
    }

    @Test
    void providerChainFallsThroughToTheLocalBreakGlassAccount() {
        // ldap,local is the canonical break-glass shape; memory,local exercises the same chain without a directory:
        // a normal user authenticates via the primary (memory), while a local-only admin falls through to local.
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "memory,local",
                "vellum.users", "alice:pw-alice",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));
        assertEquals(java.util.List.of(
                        ServerLauncher.Config.Auth.Provider.MEMORY, ServerLauncher.Config.Auth.Provider.LOCAL),
                config.auth().providers());
        assertEquals(ServerLauncher.Config.Auth.Provider.MEMORY, config.auth().provider()); // primary

        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);
        assertInstanceOf(ChainedAuthenticationStrategy.class, strategy);
        assertEquals("alice", strategy.authenticate(new Credentials("alice", "pw-alice"))); // primary (memory)
        assertEquals("root", strategy.authenticate(new Credentials("root", "hunter2")));     // fallback (local)
        assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("alice", "wrong")));            // neither provider accepts
        assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("ghost", "whatever")));
    }

    @Test
    void localLockoutIsOnByDefault() {
        // No max-login-failures configured: a local-password deployment still gets brute-force protection out of the
        // box (the default is 5), so the wiring — not just the parsed value — is exercised here.
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));
        assertEquals(5, config.auth().localMaxLoginFailures());
        AuthenticationStrategy strategy = ServerLauncher.authenticationStrategy(config);

        for (int i = 0; i < 5; i++) {
            assertThrows(AuthenticationException.class,
                    () -> strategy.authenticate(new Credentials("root", "wrong")));
        }
        AuthenticationException locked = assertThrows(AuthenticationException.class,
                () -> strategy.authenticate(new Credentials("root", "hunter2")));
        assertTrue(locked.getMessage().contains("locked"), locked.getMessage());
    }

    @Test
    void localLockoutIsFleetSharedOverADatasource() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:launch-throttle-" + LOCAL_DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "local",
                "vellum.auth.local.pbkdf2-iterations", "10000",
                "vellum.auth.local.max-login-failures", "2",
                "vellum.auth.local.bootstrap-username", "root",
                "vellum.auth.local.bootstrap-password", "hunter2"));
        AuthenticationStrategy nodeA = ServerLauncher.authenticationStrategy(config, ds);
        AuthenticationStrategy nodeB = ServerLauncher.authenticationStrategy(config, ds); // second node, same datasource

        for (int i = 0; i < 2; i++) {
            assertThrows(AuthenticationException.class, () -> nodeA.authenticate(new Credentials("root", "wrong")));
        }
        // The failures were counted in the shared datasource, so node B refuses even the correct password.
        AuthenticationException locked = assertThrows(AuthenticationException.class,
                () -> nodeB.authenticate(new Credentials("root", "hunter2")));
        assertTrue(locked.getMessage().contains("locked"), locked.getMessage());
    }

    @Test
    void localWithTooLowAWorkFactorFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "local",
                        "vellum.auth.local.pbkdf2-iterations", "500")));
        assertTrue(e.getMessage().contains("pbkdf2-iterations"), e.getMessage());
    }

    @Test
    void providerNameIsCaseInsensitive() {
        ServerLauncher.Config config = config(Map.of(
                "vellum.auth.provider", "LDAP",
                "vellum.auth.ldap.url", ldapUrl,
                "vellum.auth.ldap.dn-pattern", DN_PATTERN));
        assertEquals(ServerLauncher.Config.Auth.Provider.LDAP, config.auth().provider());
    }

    @Test
    void unknownProviderFailsFastWithAClearMessage() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of("vellum.auth.provider", "kerberos")));
        assertTrue(e.getMessage().contains("kerberos"), e.getMessage());
        assertTrue(e.getMessage().contains("memory"), e.getMessage());
    }

    @Test
    void ldapWithoutAUrlFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "ldap",
                        "vellum.auth.ldap.dn-pattern", DN_PATTERN)));
        assertTrue(e.getMessage().contains("vellum.auth.ldap.url"), e.getMessage());
    }

    @Test
    void ldapWithoutADnPatternFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "ldap",
                        "vellum.auth.ldap.url", ldapUrl)));
        assertTrue(e.getMessage().contains("vellum.auth.ldap.dn-pattern"), e.getMessage());
    }

    @Test
    void ldapDnPatternMissingThePlaceholderFailsAtBoot() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> config(Map.of(
                        "vellum.auth.provider", "ldap",
                        "vellum.auth.ldap.url", ldapUrl,
                        "vellum.auth.ldap.dn-pattern", "uid=fixed,ou=people," + BASE_DN)));
        assertTrue(e.getMessage().contains("{0}"), e.getMessage());
    }
}
