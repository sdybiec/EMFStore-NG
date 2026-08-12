package com.humanfactor.emf.repository.clientkit.server;

import com.humanfactor.emf.repository.transport.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Reads and writes the {@link LocalServerRecord} at a fixed path (drill-down {@code vellum-rcp-local-server-and-acl.md}
 * §A.10.2). Writes are <b>atomic</b> — the JSON is written to a sibling {@code .tmp} and moved into place — so a
 * reader never sees a half-written record; a corrupt or partial record reads back as {@link Optional#empty()} and is
 * treated as absent. SWT/Eclipse-free and headless-testable; the app binding supplies the concrete path (next to the
 * server log in the workspace).
 */
public final class LocalServerRegistry {

    private static final int SCHEMA = 1;

    private final Path recordPath;

    public LocalServerRegistry(Path recordPath) {
        this.recordPath = Objects.requireNonNull(recordPath, "recordPath");
    }

    public Path path() {
        return recordPath;
    }

    /** Atomically writes {@code record}, replacing any existing one. Throws {@link UncheckedIOException} on I/O failure. */
    public void write(LocalServerRecord record) {
        Objects.requireNonNull(record, "record");
        String json = Json.write(Json.obj(
                "schema", SCHEMA,
                "pid", record.pid(),
                "repositoryPort", record.repositoryPort(),
                "adminPort", record.adminPort(),
                "baseUri", record.baseUri().toString(),
                "token", record.token(),
                "startedAtEpochMillis", record.startedAtEpochMillis(),
                "persistent", record.persistent()));
        Path tmp = recordPath.resolveSibling(recordPath.getFileName() + ".tmp");
        try {
            Path parent = recordPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(tmp, json);
            move(tmp, recordPath);
        } catch (IOException failed) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort — the record file itself is untouched, which is what matters
            }
            throw new UncheckedIOException("could not write local-server record " + recordPath, failed);
        }
    }

    /** The record if present and well-formed; empty when absent, unreadable, or corrupt (treated as no record). */
    public Optional<LocalServerRecord> read() {
        if (!Files.isRegularFile(recordPath)) {
            return Optional.empty();
        }
        try {
            Map<String, Object> map = Json.parseObject(Files.readString(recordPath));
            return Optional.of(new LocalServerRecord(
                    number(map, "pid").longValue(),
                    number(map, "repositoryPort").intValue(),
                    number(map, "adminPort").intValue(),
                    URI.create(string(map, "baseUri")),
                    string(map, "token"),
                    number(map, "startedAtEpochMillis").longValue(),
                    Boolean.TRUE.equals(map.get("persistent"))));
        } catch (IOException | RuntimeException malformed) {
            return Optional.empty();
        }
    }

    /** Deletes the record if present (idempotent, best-effort). */
    public void delete() {
        try {
            Files.deleteIfExists(recordPath);
        } catch (IOException ignored) {
            // best effort — a stale record left behind is re-reconciled next start-up
        }
    }

    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException noAtomic) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Number number(Map<String, Object> map, String key) {
        if (map.get(key) instanceof Number value) {
            return value;
        }
        throw new IllegalArgumentException("missing or non-numeric field '" + key + "'");
    }

    private static String string(Map<String, Object> map, String key) {
        if (map.get(key) instanceof String value) {
            return value;
        }
        throw new IllegalArgumentException("missing or non-string field '" + key + "'");
    }
}
