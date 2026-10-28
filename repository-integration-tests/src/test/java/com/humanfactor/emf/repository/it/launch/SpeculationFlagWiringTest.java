package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.config.VellumConfigKeys;
import com.humanfactor.emf.repository.launch.ServerLauncher;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * <b>{@code vellum.speculation.enabled} is what mounts the speculation channel, which nothing asserted.</b>
 *
 * <h2>The gap</h2>
 *
 * Eight test classes cover speculation — the codec, the registry, the shadow, the manager, two transport
 * conformance suites and {@code SpeculationOverJettyTest}, which drives a real Jetty WebSocket end to end.
 * **Not one launches a {@code ServerLauncher.Node}.** The Jetty test calls
 * {@code .withSpeculation(hub, …)} on the server builder directly, so it proves the channel works *when
 * wired*; it says nothing about whether the flag wires it.
 *
 * <p>Delete the launcher's {@code if (config.tuning().speculationEnabled())} block and all eight stay green
 * while an operator who set the flag gets no channel. That is the third wire found by the same question in
 * this session — after the crypto-shred reaching the snapshot cache, and the reuse profiler reaching the
 * metrics — and the question is always "where does this reach", never "is this control correct".
 *
 * <p>The key was found mechanically rather than by intuition: of the 76 keys in {@code VellumConfigKeys},
 * nine are referenced by no test at all, and this was the one of the nine that mounts a whole channel.
 *
 * <h2>What is asserted, and why both halves</h2>
 *
 * A {@code GET} of {@code /speculation/{projectId}} without WebSocket upgrade headers is not a successful
 * handshake either way — so the observable is not "it works" but **"something is mounted there"**, and the two
 * codes were measured rather than assumed. Mounted, the Jetty WebSocket servlet answers **405** to a GET with
 * no upgrade headers. Unmounted, the repository router answers **400** for a path it does not recognise.
 * <b>The first draft of this test asserted "not 404" and was vacuous</b>: nothing answers 404 here, so both
 * halves passed for the same wrong reason, and only the flag-off control exposed it. The flag-off half is what gives the
 * flag-on half its meaning; without it the test would pass against a node that mounted the channel
 * unconditionally, which is precisely the failure mode in the other direction.
 */
class SpeculationFlagWiringTest {

    @Test
    void theFlagMountsTheChannelAndTheDefaultDoesNot() throws Exception {
        int withFlag;
        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of(
                VellumConfigKeys.SPECULATION_ENABLED, "true")))) {
            withFlag = statusOfSpeculationPath(node);
            assertEquals(405, withFlag,
                    "vellum.speculation.enabled=true and /speculation/{id} did not answer 405. 405 is the "
                            + "mounted WebSocket servlet refusing a GET that carries no upgrade headers -- the "
                            + "evidence that something is listening there. 400 is the repository router's "
                            + "answer for a path it does not know, i.e. nothing mounted: the launcher is not "
                            + "acting on the flag, so an operator who opted into the speculative-shadow channel "
                            + "gets no channel and no error. Eight speculation test classes stay green through "
                            + "this, because every one of them wires the hub onto a server it built itself");
        }

        try (ServerLauncher.Node node = ServerLauncher.launch(config(Map.of()))) {
            assertEquals(400, statusOfSpeculationPath(node),
                    "the flag defaults to false and the path answered something other than the router's 400 "
                            + "for an unknown path, so the channel is mounted anyway and the assertion above says "
                            + "nothing about the flag -- it would pass on a node that ignored the setting. The "
                            + "default matters on its own terms too: this is the only push channel that carries "
                            + "uncommitted model content, and it is off unless asked for");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** Jetty explicitly, because the speculation channel is a WebSocket and only that provider serves one. */
    private static ServerLauncher.Config config(Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_HTTP_PROVIDER", "jetty"));
        extra.forEach((k, v) -> env.put("VELLUM_" + k.substring("vellum.".length())
                .toUpperCase(java.util.Locale.ROOT).replace('.', '_').replace('-', '_'), v));
        return ServerLauncher.Config.fromEnvironment(env);
    }

    /** A plain GET, with no upgrade headers: the question is whether anything is mounted, not whether it talks. */
    private static int statusOfSpeculationPath(ServerLauncher.Node node) throws Exception {
        HttpResponse<String> resp = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(
                        URI.create("http://localhost:" + node.repositoryPort() + "/speculation/any-project"))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        return resp.statusCode();
    }
}
