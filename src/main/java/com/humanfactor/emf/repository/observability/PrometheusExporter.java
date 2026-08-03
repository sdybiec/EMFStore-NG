package com.humanfactor.emf.repository.observability;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Renders metrics in the Prometheus text exposition format (spec §13.3 — observability export).
 * Dependency-free: a monitoring system scrapes the {@code /metrics} endpoint and parses this
 * standard format, so metrics reach Prometheus/Grafana/OpenTelemetry collectors with no client
 * library on the server.
 *
 * <p>Each metric family emits its {@code # HELP}/{@code # TYPE} header once, then one sample line
 * per label set. Label values are escaped per the exposition format.
 */
public final class PrometheusExporter {

    private final StringBuilder out = new StringBuilder();
    private final Set<String> declared = new HashSet<>();

    public PrometheusExporter gauge(String name, String help, double value) {
        declare(name, help, "gauge");
        out.append(name).append(' ').append(num(value)).append('\n');
        return this;
    }

    public PrometheusExporter gauge(String name, String help, String label, Map<String, ? extends Number> byLabel) {
        declare(name, help, "gauge");
        appendLabelled(name, label, byLabel);
        return this;
    }

    public PrometheusExporter counter(String name, String help, double value) {
        declare(name, help, "counter");
        out.append(name).append(' ').append(num(value)).append('\n');
        return this;
    }

    public PrometheusExporter counter(String name, String help, String label, Map<String, ? extends Number> byLabel) {
        declare(name, help, "counter");
        appendLabelled(name, label, byLabel);
        return this;
    }

    /** The full exposition text (UTF-8), suitable as the {@code /metrics} response body. */
    public String expose() {
        return out.toString();
    }

    // ---- internals -------------------------------------------------------------

    private void appendLabelled(String name, String label, Map<String, ? extends Number> byLabel) {
        for (Map.Entry<String, ? extends Number> e : byLabel.entrySet()) {
            out.append(name).append('{').append(label).append("=\"").append(escape(e.getKey())).append("\"} ")
                    .append(num(e.getValue().doubleValue())).append('\n');
        }
    }

    private void declare(String name, String help, String type) {
        if (declared.add(name)) {
            out.append("# HELP ").append(name).append(' ').append(help).append('\n');
            out.append("# TYPE ").append(name).append(' ').append(type).append('\n');
        }
    }

    private static String num(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return Double.toString(value); // Prometheus accepts NaN / +Inf / -Inf
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value); // integral values without a trailing ".0"
        }
        return Double.toString(value);
    }

    private static String escape(String value) {
        StringBuilder b = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> b.append("\\\\");
                case '"' -> b.append("\\\"");
                case '\n' -> b.append("\\n");
                default -> b.append(c);
            }
        }
        return b.toString();
    }
}
