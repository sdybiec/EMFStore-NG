package com.humanfactor.emf.repository.security;

import java.util.List;

/**
 * Tries an ordered list of {@link AuthenticationStrategy} delegates and returns the first that authenticates — the
 * mechanism behind provider precedence and break-glass (spec §10). Put the primary identity provider first (e.g. LDAP
 * or OIDC) and a local admin store last: a normal user is authenticated by the primary, while a local break-glass
 * account still works when the primary <em>rejects</em> it (the account exists only locally) or is <em>unreachable</em>
 * (the primary throws) — the credentials simply fall through to the next provider.
 *
 * <p>A delegate that throws is passed over, whatever it threw — a rejection or a transient IdP outage both mean "not
 * this provider, try the next". Only when every delegate has failed is the failure surfaced, and it is the
 * <em>last</em> delegate's exception that propagates: with the local store last, a lockout or its "invalid credentials"
 * message reaches the caller unchanged (so, e.g., the login-lockout audit classification still sees it). A single-element
 * chain is pointless — callers use a bare strategy for one provider — but is handled: it behaves exactly like that
 * strategy, including its own exceptions.
 */
public final class ChainedAuthenticationStrategy implements AuthenticationStrategy {

    private final List<AuthenticationStrategy> delegates;

    public ChainedAuthenticationStrategy(List<AuthenticationStrategy> delegates) {
        if (delegates == null || delegates.isEmpty()) {
            throw new IllegalArgumentException("a chain needs at least one authentication strategy");
        }
        this.delegates = List.copyOf(delegates);
    }

    @Override
    public String authenticate(Credentials credentials) {
        RuntimeException last = null;
        for (AuthenticationStrategy delegate : delegates) {
            try {
                return delegate.authenticate(credentials);
            } catch (RuntimeException failed) {
                last = failed; // a rejection or outage here doesn't mean the credentials are bad everywhere — try the next
            }
        }
        // Every provider failed. Surface the last delegate's exception as-is when it's already an authentication
        // rejection (preserving its message); otherwise a transient error escaped last, so present it as a rejection.
        if (last instanceof AuthenticationException authRejection) {
            throw authRejection;
        }
        throw new AuthenticationException("authentication failed");
    }
}
