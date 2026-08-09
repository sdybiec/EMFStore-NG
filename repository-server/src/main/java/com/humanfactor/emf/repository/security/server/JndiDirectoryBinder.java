package com.humanfactor.emf.repository.security.server;

import javax.naming.Context;
import javax.naming.NamingException;
import javax.naming.directory.DirContext;
import javax.naming.directory.InitialDirContext;

import java.util.Hashtable;
import com.humanfactor.emf.repository.security.DirectoryBinder;
import com.humanfactor.emf.repository.security.DirectoryException;

/**
 * The production {@link DirectoryBinder}: a simple LDAP bind over JDK JNDI (spec §10). No
 * external dependency — {@code javax.naming} ships with the JRE.
 *
 * <p>It opens an {@link InitialDirContext} configured for {@code simple} authentication with
 * the given DN and password against {@code providerUrl} (e.g. {@code ldaps://ldap.example.com:636}).
 * A successful context open means the directory accepted the credentials; a
 * {@link javax.naming.AuthenticationException} means it rejected them; any other
 * {@link NamingException} is an infrastructure failure surfaced as {@link DirectoryException}
 * (never as a silent success). Prefer an {@code ldaps://} URL so credentials are not sent in
 * the clear (spec §14.7).
 */
public final class JndiDirectoryBinder implements DirectoryBinder {

    private final String providerUrl;

    public JndiDirectoryBinder(String providerUrl) {
        this.providerUrl = providerUrl;
    }

    @Override
    public boolean bind(String dn, String password) {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, providerUrl);
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, dn);
        env.put(Context.SECURITY_CREDENTIALS, password);
        try {
            DirContext ctx = new InitialDirContext(env);
            ctx.close();
            return true;
        } catch (javax.naming.AuthenticationException rejected) {
            return false; // the directory rejected these credentials
        } catch (NamingException e) {
            throw new DirectoryException("LDAP bind failed for " + providerUrl, e);
        }
    }
}
