package com.humanfactor.emf.repository.clientkit.diag;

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
