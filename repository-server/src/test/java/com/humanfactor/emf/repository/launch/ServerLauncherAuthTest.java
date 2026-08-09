package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AuthenticationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.LdapAuthenticationStrategy;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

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

    private InMemoryDirectoryServer ldap;
    private String ldapUrl;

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
