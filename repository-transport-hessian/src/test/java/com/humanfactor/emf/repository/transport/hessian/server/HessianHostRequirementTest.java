package com.humanfactor.emf.repository.transport.hessian.server;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EmbeddedServerProvider;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.TransportException;

/**
 * The Hessian port requires embedded Jetty, and says so when it is missing.
 *
 * <h2>What this is and is not</h2>
 * It is <b>not</b> a missing fallback. {@code docs/deployment.md} states that this port "runs on embedded Jetty
 * regardless of {@code vellum.http.provider}" — the JSON ports drop to the JDK {@code com.sun.net.httpserver}
 * host when Jetty's jars are absent and this one does not, deliberately. I first recorded that asymmetry as a
 * gap and it is not one; the decision was documented before I looked.
 *
 * <p>What was missing is the <b>failure</b>. Jetty is a {@code provided} dependency, so a lean deployment that
 * ships without it and sets {@code vellum.hessian.port} got a {@code NoClassDefFoundError} naming an internal
 * Jetty class. <b>A documented requirement that fails like an internal bug teaches the operator nothing</b>, and
 * the launcher already answers the neighbouring question properly — "no {@code EmbeddedServerProvider} is on the
 * classpath — add repository-transport-hessian" — for the case where the module itself is absent. This is the
 * same courtesy for the case where the module is present and its host is not.
 *
 * <p>The availability is a parameter rather than a probe, for the reason {@code ServerLauncher.useJetty(String,
 * boolean)} takes one: a test that runs with Jetty on the classpath cannot exercise a classpath probe, and a
 * test that cannot exercise the branch is a test of the branch's absence.
 *
 * <p>In the {@code server} package rather than beside its siblings so that seam can stay package-private — the
 * alternative was widening a production method to {@code public} for a test's convenience, which is how a
 * testing seam becomes an API somebody depends on.
 */
class HessianHostRequirementTest {

    private final HessianEmbeddedServerProvider provider = new HessianEmbeddedServerProvider();

    @Test
    void aMissingJettyIsRefusedWithAMessageNamingTheRequirementAndTheRemedy() {
        TransportException refused = assertThrows(TransportException.class,
                () -> provider.start(EndpointResolver.fixed(null), EmbeddedServerPolicy.none(), 0, null, false),
                "with no Jetty on the classpath the port must refuse to open, not fail later inside Jetty");

        String message = refused.getMessage();
        assertTrue(message.contains("vellum.hessian.port"),
                "the message must name the key that asked for the port: " + message);
        assertTrue(message.contains("vellum.http.provider"),
                "...and say that this port ignores the provider key, which is the thing an operator who set it "
                        + "to jdk will otherwise assume covers them: " + message);
        assertTrue(message.contains("Jetty"),
                "...and name what is missing, since that is the remedy: " + message);
    }

    /**
     * The control. A refusal that fires when Jetty <em>is</em> present would take the port out entirely, which is
     * a more expensive failure than the confusing one this replaces.
     */
    @Test
    void theProviderStillOpensThePortWhenJettyIsPresent() {
        EmbeddedServerProvider.Handle handle = provider.start(
                EndpointResolver.fixed(null), EmbeddedServerPolicy.none(), 0, null, true);
        try {
            assertNotNull(handle);
            assertTrue(handle.port() > 0, "the port did not bind: " + handle.port());
        } finally {
            handle.stop();
        }
    }
}
