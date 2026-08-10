package com.humanfactor.emf.repository.clientkit.diag;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless coverage of {@link DiagnosticsRecorder} (drill-down {@code vellum-rcp-developer-perspective.md} §3). */
class DiagnosticsRecorderTest {

    @Test
    void aroundTimesRecordsAndReturnsResult() {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder(200, new DiagFixtures.ScriptedClock(1000, 1050));

        String version = recorder.around("commit", "P", () -> "v2", r -> "COMMITTED");

        assertEquals("v2", version);
        assertEquals(1, recorder.entries().size());
        TraceEntry entry = recorder.entries().get(0);
        assertEquals("commit", entry.op());
        assertEquals("P", entry.projectId());
        assertEquals("COMMITTED", entry.status());
        assertFalse(entry.error());
        assertEquals(1000, entry.startMillis());
        assertEquals(50, entry.durationMillis());
        assertTrue(entry.traceId().matches("[0-9a-f]{32}"), "captured a 32-hex W3C trace id");
    }

    @Test
    void errorPathRecordsAndRethrows() {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder(200, new DiagFixtures.ScriptedClock(1, 5));

        assertThrows(IllegalStateException.class, () ->
                recorder.around("commit", "P", () -> {
                    throw new IllegalStateException("boom");
                }, r -> "COMMITTED"));

        TraceEntry entry = recorder.entries().get(0);
        assertTrue(entry.error());
        assertEquals("ERROR", entry.status());
        assertEquals("boom", entry.detail());
    }

    @Test
    void ringBufferDropsOldest() {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder(2,
                new DiagFixtures.ScriptedClock(1, 2, 3, 4, 5, 6));
        recorder.around("a", "P", () -> null, r -> "OK");
        recorder.around("b", "P", () -> null, r -> "OK");
        recorder.around("c", "P", () -> null, r -> "OK");

        List<TraceEntry> entries = recorder.entries();
        assertEquals(2, entries.size());
        assertEquals(1, entries.get(0).seq(), "oldest (seq 0) dropped");
        assertEquals("b", entries.get(0).op());
        assertEquals("c", entries.get(1).op());
    }

    @Test
    void sequenceIsMonotonicAndListenersFire() {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder();
        int[] fired = {0};
        recorder.addChangeListener(() -> fired[0]++);
        recorder.around("login", null, () -> null, r -> "OK");
        recorder.around("commit", "P", () -> null, r -> "COMMITTED");

        assertEquals(0, recorder.entries().get(0).seq());
        assertEquals(1, recorder.entries().get(1).seq());
        assertEquals(2, fired[0]);
    }

    @Test
    void exportsNdjsonOnePerLine() {
        DiagnosticsRecorder recorder = new DiagnosticsRecorder();
        recorder.around("commit", "P", () -> null, r -> "COMMITTED");
        recorder.around("update", "P", () -> null, r -> "UPDATED");

        String ndjson = recorder.toNdjson();
        String[] lines = ndjson.strip().split("\n");
        assertEquals(2, lines.length);
        assertTrue(lines[0].startsWith("{") && lines[0].contains("\"op\":\"commit\""));
        assertTrue(lines[1].contains("\"status\":\"UPDATED\""));
    }
}
