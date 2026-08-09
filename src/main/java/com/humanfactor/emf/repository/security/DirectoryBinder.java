package com.humanfactor.emf.repository.security;

/**
 * The LDAP bind seam (spec §10): attempts a <em>simple</em> authenticated bind to the
 * directory as a distinguished name with a password. This is the one directory-touching
 * operation {@link com.humanfactor.emf.repository.security.server.LdapAuthenticationStrategy LdapAuthenticationStrategy} needs, factored out so the strategy's policy
 * (DN construction, the empty-password guard, escaping) stays unit-testable without a live
 * server. The production binding is {@link com.humanfactor.emf.repository.security.server.JndiDirectoryBinder JndiDirectoryBinder} (JDK JNDI over LDAP); tests
 * substitute an in-memory directory.
 */
@FunctionalInterface
public interface DirectoryBinder {

    /**
     * Attempts a simple bind as {@code dn} with {@code password}.
     *
     * @return {@code true} if the directory accepts the credentials, {@code false} if it
     *         rejects them
     * @throws DirectoryException if the directory cannot be reached or errors (an infrastructure
     *         failure, distinct from a credential rejection)
     */
    boolean bind(String dn, String password);
}
