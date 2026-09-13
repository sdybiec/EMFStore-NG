package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.client.health.ClientMetricsSnapshot;
import com.humanfactor.emf.repository.client.health.IncidentRecord;
import com.humanfactor.emf.repository.client.health.IncidentRecorder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The Developer perspective's export bundle (M10; drill-down {@code vellum-rcp-developer-perspective.md} §7): the
 * Sync Trace NDJSON, selected raw change packages, and a server-readiness snapshot collected into one zip for a bug
 * report. It is a plain, SWT-free accumulator of named text entries — so the assembly is headless and unit-testable,
 * and the RCP action over it is a thin file-write. Entries keep insertion order and are stamped with a fixed
 * (1980-01-01) time so the same inputs always produce byte-identical archives, which keeps a re-exported bundle
 * diffable in a bug tracker.
 */
public final class DiagnosticBundle {

    /** The ZIP epoch (1980-01-01) — a fixed entry time makes the archive reproducible across runs. */
    private static final long FIXED_TIME = 315_532_800_000L;

    private final Map<String, String> entries = new LinkedHashMap<>();

    /** Adds (or replaces) a named text entry; {@code name} is the path inside the archive. */
    public DiagnosticBundle add(String name, String content) {
        entries.put(Objects.requireNonNull(name, "name"), content == null ? "" : content);
        return this;
    }

    /** Adds the recorder's Sync Trace as {@code sync-trace.ndjson}. */
    public DiagnosticBundle addTrace(DiagnosticsRecorder recorder) {
        return add("sync-trace.ndjson", Objects.requireNonNull(recorder, "recorder").toNdjson());
    }

    /** Adds one selected raw change package under {@code change-packages/} (the JSON a commit sent). */
    public DiagnosticBundle addChangePackage(String label, String json) {
        return add("change-packages/" + Objects.requireNonNull(label, "label"), json);
    }

    /** Adds the read-only Server Status snapshot as {@code server-status.txt}. */
    public DiagnosticBundle addServerStatus(String snapshot) {
        return add("server-status.txt", snapshot);
    }

    /**
     * Adds what went wrong on this client as {@code incidents.txt}.
     *
     * <p>The third thing a bug report needs and the one it never had. The Sync Trace says what the application
     * asked for and how long it took; the counters say how often; <b>this says what failed, the first time it
     * did</b> — and the three answer questions asked by three different people, which is why they are three
     * entries rather than one merged log.
     *
     * <p>Writes the header even when there are no incidents, because <em>capture was on and found nothing</em> and
     * <em>capture was never on</em> are different bug reports, and a bundle that renders them identically wastes
     * the first exchange of every support conversation.
     */
    public DiagnosticBundle addIncidents(IncidentRecorder recorder) {
        Objects.requireNonNull(recorder, "recorder");
        StringBuilder out = new StringBuilder();
        out.append("capture: ").append(recorder.isCapturing() ? "on" : "OFF — nothing was being recorded")
                .append(System.lineSeparator());
        out.append("persistence: ")
                .append(recorder.sink().isPersisting() ? "on" : "off (memory only; a restart loses these)")
                .append(System.lineSeparator());
        String sinkError = recorder.sink().lastError();
        if (sinkError != null) {
            // A sink that cannot write is a diagnostic that is not there. Saying so here is the difference between
            // a support engineer reading an empty file as "nothing happened" and reading it as "nothing was kept".
            out.append("persistence-error: ").append(sinkError).append(System.lineSeparator());
        }
        out.append("distinct: ").append(recorder.distinct())
                .append("  total: ").append(recorder.total())
                .append("  suppressed-kinds: ").append(recorder.suppressed())
                .append(System.lineSeparator());
        if (recorder.suppressed() > 0) {
            out.append("NOTE: the bound was reached, so this is not a complete list of what went wrong.")
                    .append(System.lineSeparator());
        }
        out.append(System.lineSeparator());
        for (IncidentRecord incident : recorder.incidents()) {
            out.append(incident).append(System.lineSeparator());
        }
        return add("incidents.txt", out.toString());
    }

    /**
     * Adds the client counter snapshot as {@code client-metrics.txt}.
     *
     * <p>One consistent reading rather than a field at a time: two counters read a millisecond apart describe two
     * different clients, and a ratio computed across that gap is a number nobody can reproduce.
     */
    public DiagnosticBundle addClientMetrics(ClientMetricsSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        StringBuilder out = new StringBuilder();
        for (var component : ClientMetricsSnapshot.class.getRecordComponents()) {
            try {
                out.append(component.getName()).append('=')
                        .append(component.getAccessor().invoke(snapshot))
                        .append(System.lineSeparator());
            } catch (ReflectiveOperationException unreadable) {
                // Reflection over a record's own components cannot normally fail; if it does, the bundle says so
                // rather than losing the line silently, which is the rule the rest of this class follows.
                out.append(component.getName()).append("=(unreadable: ")
                        .append(unreadable.getClass().getSimpleName()).append(')')
                        .append(System.lineSeparator());
            }
        }
        return add("client-metrics.txt", out.toString());
    }

    /** The accumulated entries (archive path → content), in insertion order. */
    public Map<String, String> entries() {
        return Map.copyOf(entries);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** The bundle as zip bytes — deterministic for identical entries (fixed entry time, insertion order). */
    public byte[] toZipBytes() {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                ZipEntry zipEntry = new ZipEntry(entry.getKey());
                zipEntry.setTime(FIXED_TIME);
                zip.putNextEntry(zipEntry);
                zip.write(entry.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException impossible) {
            // A ByteArrayOutputStream never throws on write; surface defensively rather than swallow.
            throw new UncheckedIOException("assembling the diagnostic bundle failed", impossible);
        }
        return buffer.toByteArray();
    }

    /** Writes the zip to {@code target}. */
    public void writeTo(Path target) throws IOException {
        Files.write(Objects.requireNonNull(target, "target"), toZipBytes());
    }
}
