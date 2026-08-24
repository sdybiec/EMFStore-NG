package com.humanfactor.emf.repository.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The {@code VELLUM_ALLOWED_ORIGINS} launch config wiring (ADR 0015 phase 0.1): a comma-separated env value becomes
 * {@link ServerLauncher.Config.Tuning#allowedOrigins()}, which {@code launch(...)} hands to
 * {@code RepositoryHttpServer.withAllowedOrigins}. Absent or blank ⇒ empty ⇒ same-origin only.
 */
class ServerLauncherAllowedOriginsTest {

    @Test
    void parsesACommaSeparatedAllowlistTrimmingWhitespace() {
        ServerLauncher.Config config = ServerLauncher.Config.fromEnvironment(
                Map.of("VELLUM_ALLOWED_ORIGINS", "https://app.example,  https://studio.example "));

        assertEquals(List.of("https://app.example", "https://studio.example"),
                config.tuning().allowedOrigins());
    }

    @Test
    void absentAllowlistIsEmpty() {
        ServerLauncher.Config config = ServerLauncher.Config.fromEnvironment(Map.of());
        assertTrue(config.tuning().allowedOrigins().isEmpty(), "no env value ⇒ same-origin only");
    }

    @Test
    void blankAllowlistIsEmpty() {
        ServerLauncher.Config config = ServerLauncher.Config.fromEnvironment(
                Map.of("VELLUM_ALLOWED_ORIGINS", "   "));
        assertTrue(config.tuning().allowedOrigins().isEmpty(), "a blank value ⇒ same-origin only");
    }
}
