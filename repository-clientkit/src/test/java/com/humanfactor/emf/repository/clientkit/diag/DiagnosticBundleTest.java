package com.humanfactor.emf.repository.clientkit.diag;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
