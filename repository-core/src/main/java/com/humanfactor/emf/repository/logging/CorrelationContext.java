package com.humanfactor.emf.repository.logging;

import org.slf4j.MDC;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Per-request diagnostic context for structured logging (production-readiness PROD-03). Holds a
 * <b>correlation id</b> — generated at the gateway (or carried in on the {@value #HEADER} header) — plus
 * {@code project} / {@code tenant} / {@code session} fields, on a thread-local that is <b>mirrored into
 * SLF4J {@link MDC}</b> so every log line on the request thread is automatically tagged. A single request's
 * work is thus traceable end to end, and across the wire, by one id.
 *
 * <p>The thread-local is the source of truth (so callers can read the id even with no logging binding on the
 * classpath); the MDC mirror is best-effort. Never put a secret or model content here — only ids and names.
 */
public final class CorrelationContext {

    private CorrelationContext() {
    }

    /** The HTTP header carrying the correlation id across the wire. */
    public static final String HEADER = "X-Correlation-Id";

    // MDC / context field names.
    public static final String CORRELATION_ID = "correlationId";
    public static final String PROJECT = "project";
    public static final String TENANT = "tenant";
    public static final String SESSION = "session";

    private static final ThreadLocal<Map<String, String>> CTX = ThreadLocal.withInitial(HashMap::new);

    /** A scoped context; {@link #close()} restores the prior context (nesting-safe). */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** A fresh correlation id. */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Begins a request scope with {@code correlationId} (a new one is minted if it is null/blank), returning a
     * {@link Scope} that restores the prior context on close. Use with try-with-resources at the request edge.
     */
    public static Scope begin(String correlationId) {
        Map<String, String> prior = new HashMap<>(CTX.get());
        String id = (correlationId == null || correlationId.isBlank()) ? newId() : correlationId;
        set(CORRELATION_ID, id);
        return () -> {
            CTX.get().clear();
            CTX.get().putAll(prior);
            syncMdc();
        };
    }

    /** Begins a request scope with a freshly minted correlation id. */
    public static Scope begin() {
        return begin(null);
    }

    /** Sets (or, with {@code null}, clears) a context field, mirroring it into MDC. */
    public static void set(String key, String value) {
        if (value == null) {
            CTX.get().remove(key);
            MDC.remove(key);
        } else {
            CTX.get().put(key, value);
            MDC.put(key, value);
        }
    }

    public static void project(String projectId) {
        set(PROJECT, projectId);
    }

    public static void tenant(String tenant) {
        set(TENANT, tenant);
    }

    public static void session(String sessionId) {
        set(SESSION, sessionId);
    }

    /** The current correlation id, or {@code null} if no scope is active. */
    public static String correlationId() {
        return CTX.get().get(CORRELATION_ID);
    }

    public static String get(String key) {
        return CTX.get().get(key);
    }

    /** The current correlation id, or a fresh one if none is active — for stamping an outbound header. */
    public static String currentOrNew() {
        String id = correlationId();
        return id != null ? id : newId();
    }

    private static void syncMdc() {
        MDC.clear();
        CTX.get().forEach(MDC::put);
    }
}
