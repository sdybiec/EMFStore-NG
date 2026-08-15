package com.humanfactor.emf.repository.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class ChainedAuthenticationStrategyTest {

    private static final Credentials ANY = new Credentials("u", "p");

    private static AuthenticationStrategy succeeds(String principal) {
        return credentials -> principal;
    }

    private static AuthenticationStrategy rejects(String message) {
        return credentials -> {
            throw new AuthenticationException(message);
        };
    }

    private static AuthenticationStrategy errors(RuntimeException e) {
        return credentials -> {
            throw e;
        };
    }

    @Test
    void primarySuccessShortCircuitsAndDoesNotTryFallbacks() {
        AtomicBoolean fallbackTried = new AtomicBoolean(false);
        AuthenticationStrategy chain = new ChainedAuthenticationStrategy(List.of(
                succeeds("alice"),
                credentials -> {
                    fallbackTried.set(true);
                    return "should-not-happen";
                }));
        assertEquals("alice", chain.authenticate(ANY));
        assertFalse(fallbackTried.get(), "the fallback must not run once the primary authenticates");
    }

    @Test
    void fallsThroughToBreakGlassWhenPrimaryRejects() {
        AuthenticationStrategy chain = new ChainedAuthenticationStrategy(List.of(
                rejects("directory rejected credentials"), succeeds("root")));
        assertEquals("root", chain.authenticate(ANY));
    }

    @Test
    void fallsThroughWhenPrimaryIsUnreachable() {
        // A transient outage (not an AuthenticationException) must also pass over to the next provider — that is the
        // point of break-glass: the local admin still works when the directory is down.
        AuthenticationStrategy chain = new ChainedAuthenticationStrategy(List.of(
                errors(new IllegalStateException("LDAP connection refused")), succeeds("root")));
        assertEquals("root", chain.authenticate(ANY));
    }

    @Test
    void whenEveryProviderFailsTheLastRejectionIsSurfacedVerbatim() {
        AuthenticationStrategy chain = new ChainedAuthenticationStrategy(List.of(
                rejects("directory rejected credentials"),
                rejects("account temporarily locked after repeated failures")));
        AuthenticationException thrown =
                assertThrows(AuthenticationException.class, () -> chain.authenticate(ANY));
        // The last delegate's message reaches the caller unchanged, so the login-lockout audit classification still sees it.
        assertTrue(thrown.getMessage().contains("locked"), thrown.getMessage());
    }

    @Test
    void aTransientErrorFromTheLastProviderIsPresentedAsARejection() {
        AuthenticationStrategy chain = new ChainedAuthenticationStrategy(List.of(
                rejects("nope"), errors(new IllegalStateException("boom"))));
        AuthenticationException thrown =
                assertThrows(AuthenticationException.class, () -> chain.authenticate(ANY));
        assertEquals("authentication failed", thrown.getMessage());
    }

    @Test
    void aSingleElementChainBehavesLikeThatStrategy() {
        assertEquals("solo", new ChainedAuthenticationStrategy(List.of(succeeds("solo"))).authenticate(ANY));
        AuthenticationStrategy rejecting = new ChainedAuthenticationStrategy(List.of(rejects("only-message")));
        assertEquals("only-message",
                assertThrows(AuthenticationException.class, () -> rejecting.authenticate(ANY)).getMessage());
    }

    @Test
    void anEmptyChainIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new ChainedAuthenticationStrategy(List.of()));
    }
}
