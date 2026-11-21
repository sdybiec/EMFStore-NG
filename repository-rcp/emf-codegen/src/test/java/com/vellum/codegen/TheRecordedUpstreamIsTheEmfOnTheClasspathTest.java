package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * The originals recorded in {@code templates/UPSTREAM.sha256} are the templates in the EMF this module builds
 * against. The integration module holds the copies to those hashes; this holds the hashes to EMF, so moving EMF in
 * this pom fails here until the copies are re-synced to the new originals.
 */
class TheRecordedUpstreamIsTheEmfOnTheClasspathTest {

    @Test
    void eachRecordedOriginalIsTheOneInEmfsJar() throws IOException, NoSuchAlgorithmException {
        Map<String, String> recorded = new TreeMap<>();
        for (String line : Files.readAllLines(Path.of("templates/UPSTREAM.sha256"), StandardCharsets.UTF_8)) {
            if (!line.isBlank() && !line.startsWith("#")) {
                String[] parts = line.split("\\s+", 2);
                recorded.put(parts[1], parts[0]);
            }
        }
        assertFalse(recorded.isEmpty(), "UPSTREAM.sha256 records nothing, so this compares nothing");
        Map<String, String> inJar = new TreeMap<>();
        for (String template : recorded.keySet()) {
            try (InputStream in = TemplateCompiler.class.getResourceAsStream("/templates/" + template)) {
                inJar.put(template, in == null ? "MISSING" : HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(in.readAllBytes())));
            }
        }
        assertEquals(recorded, inJar);
    }
}
