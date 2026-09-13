package com.humanfactor.emf.repository.client.health;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The persistent sink, tested on the two bounds and the two moments retention has to happen.
 *
 * <p>Each of those is a decision that looks arbitrary until it is wrong: a sink bounded only by age is unbounded
 * in disk under a reconnect loop; one bounded only by size keeps a year-old file describing nothing; one that
 * purges only on a timer never purges on the machine that was switched off for a fortnight, which is precisely the
 * machine the support call is about.
 */
class FileIncidentSinkTest {

    private static final long DAY = 86_400_000L;

    private static IncidentRecord incident(String kind, long at) {
        return new IncidentRecord(kind, "site", "a summary", Map.of("project", "p-1"), at, at, 1);
    }

    @Test
    void writesOneLineOfJsonPerIncident(@TempDir Path dir) {
        AtomicLong now = new AtomicLong(100 * DAY);
        FileIncidentSink sink = new FileIncidentSink(dir, Duration.ofDays(14), 1_000_000, now::get);

        sink.write(incident("ModelDrift", now.get()));
        sink.write(incident("SyncNotConverged", now.get()));

        List<String> lines = sink.lines();
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("{") && lines.get(0).endsWith("}"), "NDJSON: one object per line");
        assertTrue(lines.get(0).contains("\"kind\":\"ModelDrift\""));
        assertTrue(lines.get(0).contains("\"facts\":{\"project\":\"p-1\"}"));
    }

    @Test
    void escapesWhatWouldOtherwiseBreakTheLine(@TempDir Path dir) {
        // A message with a quote or a newline in it would produce a file a parser rejects, and a corrupt
        // diagnostic costs somebody the time to discover that the tool broke rather than the client.
        FileIncidentSink sink = new FileIncidentSink(dir, Duration.ofDays(14), 1_000_000,
                new AtomicLong(100 * DAY)::get);
        sink.write(new IncidentRecord("Kind", "site", "he said \"no\"\nand then a tab\there",
                Map.of(), 1, 1, 1));

        List<String> lines = sink.lines();
        assertEquals(1, lines.size(), "the newline inside the message did not become a second line");
        assertTrue(lines.get(0).contains("\\\"no\\\""));
        assertTrue(lines.get(0).contains("\\n") && lines.get(0).contains("\\t"));
    }

    @Test
    void dropsFilesOlderThanTheAgeBound(@TempDir Path dir) throws IOException {
        AtomicLong now = new AtomicLong(100 * DAY);
        FileIncidentSink sink = new FileIncidentSink(dir, Duration.ofDays(3), 10_000_000, now::get);
        sink.write(incident("Old", now.get()));
        Path old = Files.list(dir).findFirst().orElseThrow();

        now.set(105 * DAY); // five days later, past the three-day bound
        sink.purge();

        assertFalse(Files.exists(old), "a file older than the age bound is dropped");
    }

    @Test
    void dropsOldestFilesUntilTheSizeBoundIsMet(@TempDir Path dir) {
        // Size matters independently of age: a fortnight of a reconnect loop is inside every age bound and is not
        // a bounded quantity of disk.
        AtomicLong now = new AtomicLong(100 * DAY);
        FileIncidentSink sink = new FileIncidentSink(dir, Duration.ofDays(3650), 400, now::get);

        for (int day = 0; day < 6; day++) {
            now.set((100 + day) * DAY);
            sink.write(incident("Kind" + day, now.get()));
        }

        assertTrue(sink.bytes() <= 400, "the total is inside the size bound, was " + sink.bytes());
        List<String> kept = sink.lines();
        assertFalse(kept.isEmpty(), "a size squeeze must not empty the directory");
        String all = String.join("\n", kept);
        assertTrue(all.contains("Kind5"), "the NEWEST incidents survive a squeeze — the oldest are dropped first");
        assertFalse(all.contains("Kind0"), "the oldest file went first");
    }

    @Test
    void purgesOnStartupAsWellAsOnWrite(@TempDir Path dir) throws IOException {
        // The case a timer cannot cover: the process was not running while the data aged. A client that only
        // purged on a schedule would keep a fortnight-old capture on the machine that was switched off.
        AtomicLong now = new AtomicLong(100 * DAY);
        new FileIncidentSink(dir, Duration.ofDays(3), 10_000_000, now::get).write(incident("Stale", now.get()));
        Path written = Files.list(dir).findFirst().orElseThrow();

        // A fresh sink over the same directory a fortnight later, as a restart on a machine that was switched
        // off would make: retention runs in the constructor, because no timer fired while nothing was running.
        now.set(114 * DAY);
        FileIncidentSink afterRestart = new FileIncidentSink(dir, Duration.ofDays(3), 10_000_000, now::get);

        assertFalse(Files.exists(written), "the constructor purged what aged out while nothing was running");
        assertTrue(afterRestart.lines().isEmpty());
    }

    @Test
    void aDirectoryItCannotWriteToIsRecordedRatherThanThrown(@TempDir Path dir) throws IOException {
        // A sink that throws would convert a diagnosable error into a mystery. A sink that fails silently forever
        // is its own trap, so the failure is kept and a bundle can print it.
        Path file = dir.resolve("not-a-directory");
        Files.writeString(file, "in the way");
        FileIncidentSink sink = new FileIncidentSink(file, Duration.ofDays(1), 1_000,
                new AtomicLong(100 * DAY)::get);

        sink.write(incident("Kind", 1));

        assertNotNull(sink.lastError(), "the sink knows it could not write");
        assertTrue(sink.lines().isEmpty());
    }

    @Test
    void aRecorderWithASinkPersistsOnlyWhatEscaped(@TempDir Path dir) {
        AtomicLong now = new AtomicLong(100 * DAY);
        FileIncidentSink sink = new FileIncidentSink(dir, Duration.ofDays(14), 1_000_000, now::get);
        IncidentRecorder recorder = new IncidentRecorder(16, now::get).withSink(sink);

        for (int i = 0; i < 20; i++) {
            recorder.recordThrown("exchange", new IllegalStateException("connection reset by peer"));
        }
        assertTrue(sink.lines().isEmpty(), "twenty retried throws wrote nothing to disk");

        recorder.escaped("SyncNotConverged", "retry-budget", "a retry budget was spent without converging",
                Map.of("attempts", "20"));

        List<String> lines = sink.lines();
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("\"attempts\":\"20\""));
    }

    @Test
    void theOffSinkKeepsNothingAndSaysSo() {
        assertFalse(IncidentSink.NONE.isPersisting());
        IncidentSink.NONE.write(incident("Kind", 1));
        IncidentSink.NONE.purge();
    }

    @SuppressWarnings("unused")
    private static void deleteTree(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
