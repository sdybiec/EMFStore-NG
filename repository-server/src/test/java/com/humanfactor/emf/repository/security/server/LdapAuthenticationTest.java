package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.DirectoryBinder;
import com.humanfactor.emf.repository.security.DirectoryException;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionManager;

import org.junit.jupiter.api.Test;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The LDAP production authentication binding (spec §10): authenticates by binding to the
 * directory through the {@link DirectoryBinder} seam. A fake in-memory directory stands in for
 * a live server, so DN construction, escaping, and the empty-password guard are all exercised.
 */
class LdapAuthenticationTest {

    private static final String PATTERN = "uid={0},ou=people,dc=example,dc=com";

    /** A fake directory: accepts exactly the registered (dn, password) pairs; records calls. */
    private static final class FakeDirectory implements DirectoryBinder {
        final Map<String, String> byDn = new HashMap<>();
        String lastDn;
        int bindCalls;

        FakeDirectory add(String dn, String password) {
            byDn.put(dn, password);
            return this;
        }

        @Override
        public boolean bind(String dn, String password) {
            bindCalls++;
            lastDn = dn;
            return Objects.equals(byDn.get(dn), password);
        }
    }

    @Test
    void validCredentialsBindAndReturnUsername() {
        FakeDirectory dir = new FakeDirectory().add("uid=scott,ou=people,dc=example,dc=com", "secret");
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, dir);

        assertEquals("scott", ldap.authenticate(new Credentials("scott", "secret")));
        assertEquals("uid=scott,ou=people,dc=example,dc=com", dir.lastDn); // DN built from the pattern
    }

    @Test
    void wrongPasswordIsRejected() {
        FakeDirectory dir = new FakeDirectory().add("uid=scott,ou=people,dc=example,dc=com", "secret");
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, dir);

        assertThrows(AuthenticationException.class,
                () -> ldap.authenticate(new Credentials("scott", "wrong")));
    }

    @Test
    void unknownUserIsRejected() {
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, new FakeDirectory());
        assertThrows(AuthenticationException.class,
                () -> ldap.authenticate(new Credentials("nobody", "secret")));
    }

    @Test
    void emptyPasswordIsRejectedWithoutContactingTheDirectory() {
        FakeDirectory dir = new FakeDirectory().add("uid=scott,ou=people,dc=example,dc=com", "secret");
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, dir);

        assertThrows(AuthenticationException.class,
                () -> ldap.authenticate(new Credentials("scott", "")));
        assertEquals(0, dir.bindCalls, "empty-password bind must not reach the directory");
    }

    @Test
    void usernameIsEscapedIntoTheDn() {
        FakeDirectory dir = new FakeDirectory();
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, dir);

        // An injection-style username: the comma and '=' must be escaped, not alter the DN.
        assertThrows(AuthenticationException.class,
                () -> ldap.authenticate(new Credentials("evil,ou=admins", "x")));
        assertEquals("uid=evil\\,ou\\=admins,ou=people,dc=example,dc=com", dir.lastDn);
    }

    @Test
    void patternWithoutPlaceholderIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new LdapAuthenticationStrategy("uid=fixed,dc=example,dc=com", new FakeDirectory()));
    }

    @Test
    void plugsIntoTheSessionManager() {
        FakeDirectory dir = new FakeDirectory().add("uid=scott,ou=people,dc=example,dc=com", "secret");
        SessionManager sm = new SessionManager(new LdapAuthenticationStrategy(PATTERN, dir));

        Session s = sm.login(new Credentials("scott", "secret"));
        assertEquals("scott", sm.resolve(s.id()).username());
        assertThrows(AuthenticationException.class, () -> sm.login(new Credentials("scott", "nope")));
    }

    @Test
    void directoryOutageIsNotTreatedAsRejection() {
        DirectoryBinder down = (dn, password) -> {
            throw new DirectoryException("server down", new RuntimeException());
        };
        LdapAuthenticationStrategy ldap = new LdapAuthenticationStrategy(PATTERN, down);

        // Infrastructure failure surfaces as DirectoryException, never as a silent success.
        assertThrows(DirectoryException.class,
                () -> ldap.authenticate(new Credentials("scott", "secret")));
    }
}
