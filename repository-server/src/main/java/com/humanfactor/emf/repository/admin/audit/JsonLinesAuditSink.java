package com.humanfactor.emf.repository.admin.audit;

import com.humanfactor.emf.repository.api.admin.AuditEvent;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * An {@link AuditSink} that appends each event as one line of JSON (NDJSON) — the format log
 * collectors (Fluent Bit, Filebeat, Vector) tail and forward to a SIEM (spec §13.5). Each event
 * is written and flushed immediately so the record is durable the moment it is shipped. No
 * external dependency: the small, fixed audit-event shape is serialized directly.
 */
public final class JsonLinesAuditSink implements AuditSink, Closeable {

    private final Writer out;

    public JsonLinesAuditSink(Writer out) {
        this.out = out;
    }

    /** Appends to (or creates) a JSON-lines audit file that a collector can tail. */
    public static JsonLinesAuditSink toFile(Path path) {
        try {
            BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            return new JsonLinesAuditSink(writer);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot open audit file " + path, e);
        }
    }

    @Override
    public synchronized void ship(AuditEvent event) {
        try {
            out.write(toJson(event));
            out.write('\n');
            out.flush(); // durable per event — an audit record must not sit in a buffer
        } catch (IOException e) {
            throw new UncheckedIOException("cannot ship audit event", e);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        out.close();
    }

    private static String toJson(AuditEvent event) {
        StringBuilder b = new StringBuilder(96);
        b.append('{');
        field(b, "actor", event.actor());
        b.append(',').append("\"timestamp\":").append(event.timestamp());
        b.append(',');
        field(b, "action", event.action());
        b.append(',');
        field(b, "target", event.target());
        b.append(',');
        field(b, "detail", event.detail() == null ? "" : event.detail());
        return b.append('}').toString();
    }

    private static void field(StringBuilder b, String name, String value) {
        b.append('"').append(name).append("\":");
        string(b, value == null ? "" : value);
    }

    private static void string(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
    }
}
