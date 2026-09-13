package com.humanfactor.emf.repository.clientkit.diag;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.client.health.IncidentRecorder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** Headless coverage of the M10 export bundle (drill-down {@code vellum-rcp-developer-perspective.md} §7). */
class DiagnosticBundleTest {

    @Test
    void collectsTraceChangePackagesAndStatusInOrder() throws Exception {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder();
        recorder.around("commit", "P", () -> null, r -> "COMMITTED");

        DiagnosticBundle bundle = new DiagnosticBundle()
                .add("README.txt", "Vellum diagnostic bundle")
                .addTrace(recorder)
                .addChangePackage("P-v2.json", "{\"operations\":[]}")
                .addServerStatus("readiness: READY");

        Map<String, String> unzipped = unzip(bundle.toZipBytes());
        assertEquals(List.of("README.txt", "sync-trace.ndjson", "change-packages/P-v2.json", "server-status.txt"),
                new ArrayList<>(unzipped.keySet()), "entries keep insertion order");
        assertEquals("Vellum diagnostic bundle", unzipped.get("README.txt"));
        assertTrue(unzipped.get("sync-trace.ndjson").contains("\"op\":\"commit\""), "trace NDJSON is embedded");
        assertEquals("{\"operations\":[]}", unzipped.get("change-packages/P-v2.json"));
        assertEquals("readiness: READY", unzipped.get("server-status.txt"));
    }

    @Test
    void isReproducibleForIdenticalEntries() {
        DiagnosticBundle a = new DiagnosticBundle().add("a.txt", "one").add("b.txt", "two");
        DiagnosticBundle b = new DiagnosticBundle().add("a.txt", "one").add("b.txt", "two");
        assertArrayEquals(a.toZipBytes(), b.toZipBytes(), "same inputs → byte-identical archive");
    }

    @Test
    void startsEmpty() {
        DiagnosticBundle bundle = new DiagnosticBundle();
        assertTrue(bundle.isEmpty());
        bundle.add("x", "y");
        assertFalse(bundle.isEmpty());
    }

    @Test
    void anExportCarriesIncidentsAndCountersBesideTheTrace() throws Exception {
        // Step 5 of the diagnostics note: one export, three answers. The Sync Trace says what the application
        // asked for, the counters say how often, the incidents say what failed the first time it did -- and a bug
        // report that carries only the first cannot answer the question support actually asks.
        IncidentRecorder recorder = new IncidentRecorder(8);
        recorder.recordThrown("exchange", new IllegalStateException("connection reset by peer"));
        recorder.recordThrown("exchange", new IllegalStateException("connection reset by peer"));
        ClientHealth health = new ClientHealth().withIncidents(recorder);
        health.commitAttempted();
        health.commitLanded();

        Map<String, String> files = unzip(new DiagnosticBundle()
                .addIncidents(recorder)
                .addClientMetrics(health.metrics().snapshot())
                .toZipBytes());

        assertTrue(files.containsKey("incidents.txt") && files.containsKey("client-metrics.txt"));
        assertTrue(files.get("incidents.txt").contains("IllegalStateException"));
        assertTrue(files.get("incidents.txt").contains("×2"), "the storm count is the diagnosis, so it is shown");
        assertTrue(files.get("client-metrics.txt").contains("commitsLanded=1"));
    }

    @Test
    void anExportSaysWhenCaptureWasNeverOn() throws Exception {
        // "Nobody was looking" and "nothing went wrong" produce the same empty list, and telling a support
        // engineer they are the same thing wastes the first exchange of every conversation.
        Map<String, String> files = unzip(new DiagnosticBundle()
                .addIncidents(IncidentRecorder.OFF)
                .toZipBytes());

        String incidents = files.get("incidents.txt");
        assertTrue(incidents.contains("capture: OFF"), "an empty list from a recorder that was off says so");
        assertTrue(incidents.contains("persistence: off"));
    }

    @Test
    void anExportSaysWhenTheBoundHidSomething() throws Exception {
        IncidentRecorder recorder = new IncidentRecorder(2);
        for (int i = 0; i < 6; i++) {
            recorder.record("Kind" + i, "site", "message", java.util.Map.of());
        }

        String incidents = unzip(new DiagnosticBundle().addIncidents(recorder).toZipBytes()).get("incidents.txt");

        assertTrue(incidents.contains("suppressed-kinds: 4"));
        assertTrue(incidents.contains("not a complete list"),
                "a truncated list that does not say it is truncated is read as the whole story");
    }

    private static Map<String, String> unzip(byte[] zip) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                out.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return out;
    }
}
