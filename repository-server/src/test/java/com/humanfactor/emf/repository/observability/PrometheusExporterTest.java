package com.humanfactor.emf.repository.observability;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Prometheus text exposition format (spec §13.3). */
class PrometheusExporterTest {

    @Test
    void rendersCountersAndGaugesWithHelpAndType() {
        String out = new PrometheusExporter()
                .counter("vellum_http_requests_total", "Requests handled", 5)
                .gauge("vellum_projects", "Shared projects", 3)
                .expose();

        assertTrue(out.contains("# HELP vellum_http_requests_total Requests handled"), out);
        assertTrue(out.contains("# TYPE vellum_http_requests_total counter"), out);
        assertTrue(out.contains("vellum_http_requests_total 5"), out);
        assertTrue(out.contains("# TYPE vellum_projects gauge"), out);
        assertTrue(out.contains("vellum_projects 3"), out);
    }

    @Test
    void integralValuesHaveNoTrailingDecimal() {
        assertTrue(new PrometheusExporter().gauge("g", "h", 4.0).expose().contains("g 4\n"));
        assertTrue(new PrometheusExporter().gauge("g", "h", 1.5).expose().contains("g 1.5\n"));
    }

    @Test
    void labelledSamplesEscapeLabelValues() {
        Map<String, Integer> byProject = new LinkedHashMap<>();
        byProject.put("weird\"name", 2);
        String out = new PrometheusExporter()
                .gauge("vellum_versions", "Versions per project", "project", byProject)
                .expose();

        assertTrue(out.contains("vellum_versions{project=\"weird\\\"name\"} 2"), out);
    }

    @Test
    void helpAndTypeAreEmittedOncePerMetric() {
        Map<String, Integer> byProject = new LinkedHashMap<>();
        byProject.put("a", 1);
        byProject.put("b", 2);
        String out = new PrometheusExporter()
                .gauge("vellum_versions", "Versions per project", "project", byProject)
                .expose();

        assertEquals(1, out.lines().filter(l -> l.equals("# TYPE vellum_versions gauge")).count());
        assertEquals(2, out.lines().filter(l -> l.startsWith("vellum_versions{")).count());
    }
}
