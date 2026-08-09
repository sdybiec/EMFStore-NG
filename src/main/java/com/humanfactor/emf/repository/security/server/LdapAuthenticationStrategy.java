package com.humanfactor.emf.repository.security.server;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AuthenticationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.DirectoryBinder;


/**
 * The shipped production authentication default: LDAP / Active Directory (spec §10). It
 * authenticates by binding to the directory as the user — the standard, safe LDAP login
 * flow — and implements the same {@link AuthenticationStrategy} SPI as the in-memory default,
 * so the server is unaware which is wired in.
 *
 * <p>The user's distinguished name is built from a pattern such as
 * {@code "uid={0},ou=people,dc=example,dc=com"} (or an Active Directory
 * {@code "{0}@corp.example.com"} userPrincipalName), with {@code {0}} replaced by the
 * RFC&nbsp;4514-escaped username. A directory-touching bind is then attempted through the
 * {@link DirectoryBinder} seam. Directories that need a search-then-bind (DN not derivable
 * from the username) supply a binder that performs the lookup.
 *
 * <p><b>Security:</b> an empty password is rejected up front, without contacting the
 * directory. Many LDAP servers treat a bind carrying a valid DN and an empty password as an
 * <em>unauthenticated</em> bind that succeeds — which would authenticate anyone. Guarding it
 * here closes that well-known hole.
 */
public final class LdapAuthenticationStrategy implements AuthenticationStrategy {

    private final String dnPattern;
    private final DirectoryBinder binder;

    /**
     * @param dnPattern a DN or userPrincipalName template containing {@code {0}} for the username
     * @param binder    the directory bind seam ({@link JndiDirectoryBinder} in production)
     */
    public LdapAuthenticationStrategy(String dnPattern, DirectoryBinder binder) {
        if (!dnPattern.contains("{0}")) {
            throw new IllegalArgumentException("dnPattern must contain the {0} username placeholder");
        }
        this.dnPattern = dnPattern;
        this.binder = binder;
    }

    @Override
    public String authenticate(Credentials credentials) {
        String username = credentials.username();
        String password = credentials.password();
        if (username == null || username.isEmpty() || password == null || password.isEmpty()) {
            // Reject before binding: an empty password can be an anonymous bind that "succeeds".
            throw new AuthenticationException("empty username or password");
        }
        String dn = dnPattern.replace("{0}", escape(username));
        if (!binder.bind(dn, password)) {
            throw new AuthenticationException("directory rejected credentials for " + username);
        }
        return username;
    }

    /** Escapes RFC&nbsp;4514 special characters in an RDN value so the username can't alter the DN. */
    static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean special = c == '\\' || c == ',' || c == '+' || c == '"' || c == '<' || c == '>' || c == ';'
                    || c == '=' || c == '#'
                    || (c == ' ' && (i == 0 || i == value.length() - 1)); // leading/trailing space
            if (special) {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }
}
