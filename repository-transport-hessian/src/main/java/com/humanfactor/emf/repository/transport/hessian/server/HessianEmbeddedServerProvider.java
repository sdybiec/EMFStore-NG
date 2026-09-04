package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EmbeddedServerProvider;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.TransportException;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;

/**
 * Registers the embedded Jetty/Hessian RPC server through the core {@link EmbeddedServerProvider} SPI, so
 * {@code ServerLauncher} can open the optional Hessian port without the server tier depending on this module.
 * Discovered via {@code META-INF/services}.
 *
 * <h2>This port is Jetty-only, and now says so</h2>
 * {@code docs/deployment.md} states that the Hessian port "runs on embedded Jetty regardless of
 * {@code vellum.http.provider}" — a deliberate decision, not an oversight: the JSON ports fall back to the JDK
 * {@code com.sun.net.httpserver} host when Jetty's jars are absent, and this one does not.
 *
 * <p>What the decision lacked was a <b>legible failure</b>. Jetty is a {@code provided} dependency, so a lean
 * deployment that ships without it and sets {@code vellum.hessian.port} used to get a
 * {@code NoClassDefFoundError} naming an internal Jetty class — a documented requirement failing as though it
 * were a bug in Vellum. The launcher already answers the neighbouring question well ("no
 * {@code EmbeddedServerProvider} is on the classpath — add repository-transport-hessian"); this is the same
 * courtesy for the case where the module <em>is</em> present and its host is not.
 *
 * <p>{@link #start(EndpointResolver, EmbeddedServerPolicy, int, ReloadableSslContext, boolean)} takes the
 * availability as a parameter for the reason {@code ServerLauncher.useJetty(String, boolean)} does: a classpath
 * probe cannot be exercised by a test that has the classpath.
 */
public final class HessianEmbeddedServerProvider implements EmbeddedServerProvider {

    /** Whether the embedded-Jetty classes are on the runtime classpath; they are {@code provided} scope. */
    private static boolean jettyOnClasspath() {
        try {
            Class.forName("org.eclipse.jetty.server.Server", false,
                    HessianEmbeddedServerProvider.class.getClassLoader());
            return true;
        } catch (Throwable absent) { // ClassNotFoundException / NoClassDefFoundError / other LinkageError
            return false;
        }
    }

    @Override
    public Handle start(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port,
                        ReloadableSslContext tls) {
        return start(endpoints, policy, port, tls, jettyOnClasspath());
    }

    /** As {@link #start}, with the Jetty-availability answer supplied — the seam a test can drive. */
    Handle start(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port,
                 ReloadableSslContext tls, boolean jettyAvailable) {
        if (!jettyAvailable) {
            throw new TransportException(
                    "vellum.hessian.port is set but embedded Jetty is not on the classpath. This port runs on "
                            + "Jetty regardless of vellum.http.provider — unlike the JSON ports, it has no "
                            + "com.sun.net.httpserver fallback — so add the Jetty 12 (jakarta/EE10) jars to the "
                            + "deployment, or omit vellum.hessian.port to leave the transport off.");
        }
        JettyHessianServer server = tls == null
                ? new JettyHessianServer(endpoints, policy, port)
                : new JettyHessianServer(endpoints, policy, port, tls);
        server.start();
        return new Handle() {
            @Override
            public int port() {
                return server.port();
            }

            @Override
            public void stop() {
                server.stop();
            }
        };
    }
}
