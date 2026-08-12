package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalServerRegistryTest {

    @TempDir
    Path dir;

    private LocalServerRegistry registry() {
        return new LocalServerRegistry(dir.resolve("vellum-local-server.pid"));
    }

    private static LocalServerRecord sample() {
        return new LocalServerRecord(48213, 52731, 52732,
                URI.create("http://localhost:52731"), "tok-123", 1_765_400_000_000L, false);
    }

    @Test
    void writeThenReadRoundTripsEveryField() {
        LocalServerRegistry registry = registry();
        registry.write(sample());

        LocalServerRecord read = registry.read().orElseThrow();
        assertEquals(48213, read.pid());
        assertEquals(52731, read.repositoryPort());
        assertEquals(52732, read.adminPort());
        assertEquals(URI.create("http://localhost:52731"), read.baseUri());
        assertEquals("tok-123", read.token());
        assertEquals(1_765_400_000_000L, read.startedAtEpochMillis());
        assertFalse(read.persistent());
    }

    @Test
    void persistentFlagRoundTrips() {
        LocalServerRegistry registry = registry();
        registry.write(new LocalServerRecord(1, 2, 3, URI.create("http://localhost:2"), "t", 4, true));
        assertTrue(registry.read().orElseThrow().persistent());
    }

    @Test
    void absentRecordReadsAsEmpty() {
        assertEquals(Optional.empty(), registry().read());
    }

    @Test
    void corruptRecordReadsAsEmpty() throws Exception {
        Path path = dir.resolve("vellum-local-server.pid");
        Files.writeString(path, "{ this is not valid json");
        assertEquals(Optional.empty(), new LocalServerRegistry(path).read());
    }

    @Test
    void writeReplacesAndLeavesNoTempArtifact() throws Exception {
        LocalServerRegistry registry = registry();
        registry.write(sample());
        registry.write(new LocalServerRecord(999, 1, 2, URI.create("http://localhost:1"), "t2", 5, false));

        assertEquals(999, registry.read().orElseThrow().pid());
        assertFalse(Files.exists(dir.resolve("vellum-local-server.pid.tmp")), "no leftover temp file");
    }

    @Test
    void deleteIsIdempotent() {
        LocalServerRegistry registry = registry();
        registry.write(sample());
        registry.delete();
        assertEquals(Optional.empty(), registry.read());
        registry.delete(); // second delete is a no-op, not an error
    }
}
