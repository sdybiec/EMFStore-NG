package com.humanfactor.emf.repository.launch;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The {@code vellum.http.provider} default resolution (prototype "B": Jetty-by-default for the standalone server): an
 * explicit {@code jetty}/{@code jdk} always wins; the {@code auto} default (and any unrecognized value) prefers Jetty
 * when it is on the classpath and degrades to the JDK host when it is not — so flipping the default can never make a
 * lean, Jetty-less deployment fail to boot.
 */
class HttpProviderResolutionTest {

    @Test
    void explicitJettyAlwaysWinsEvenWhenAbsent() {
        assertTrue(ServerLauncher.useJetty("jetty", false), "an explicit jetty request is honored");
    }

    @Test
    void explicitJdkAlwaysWinsEvenWhenJettyAvailable() {
        assertFalse(ServerLauncher.useJetty("jdk", true), "an explicit jdk request keeps the lean host");
    }

    @Test
    void autoPrefersJettyWhenAvailableElseTheJdkHost() {
        assertTrue(ServerLauncher.useJetty("auto", true), "auto → Jetty when its jars are present");
        assertFalse(ServerLauncher.useJetty("auto", false), "auto → JDK host when Jetty is absent (graceful)");
    }

    @Test
    void anUnrecognizedValueFallsBackToAvailabilityLikeAuto() {
        assertTrue(ServerLauncher.useJetty("bogus", true));
        assertFalse(ServerLauncher.useJetty("", false));
    }

    @Test
    void resolutionIsCaseInsensitive() {
        assertTrue(ServerLauncher.useJetty("JETTY", false));
        assertFalse(ServerLauncher.useJetty("Jdk", true));
    }

    @Test
    void theRuntimeProbeSeesJettyOnThisTestClasspath() {
        // The server module has Jetty on its test classpath, so the one-arg (classpath-probing) resolver picks Jetty
        // for the auto default here — the same decision a standalone server that ships Jetty makes.
        assertTrue(ServerLauncher.useJetty(ServerLauncher.HTTP_PROVIDER_AUTO));
    }
}
