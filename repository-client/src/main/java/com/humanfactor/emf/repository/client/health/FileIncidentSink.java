package com.humanfactor.emf.repository.client.health;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/**
 * The JVM sink: one NDJSON file per day under a directory, bounded by age <b>and</b> total size.
 *
 * <h2>Why a file per day rather than a file per incident</h2>
 * A file per incident is the classic FFDC shape and it is wrong here, because this client retries by design: a
 * disconnect storm would write ten thousand files and the directory itself becomes the failure. Deduplication in
 * {@link IncidentRecorder} collapses the storm to one record, and a day file keeps the result greppable and cheap
 * to purge — retention over a handful of files is a list and a sum, not a directory walk over thousands.
 *
 * <h2>Both bounds, because either alone is unbounded in practice</h2>
 * Age alone does not bound disk: seven days of a reconnect loop is not a bounded quantity. Size alone does not
 * bound staleness: a quiet client keeps a year-old file that no longer describes anything. So {@link #purge()}
 * drops files older than the age bound, then drops whole files oldest-first until the total fits the size bound.
 *
 * <blockquote>Whole files rather than lines within a file, because a half-truncated NDJSON file is a file a parser
 * reports as corrupt, and a corrupt diagnostic is worse than a missing one — it costs somebody the time to work
 * out that the tool, not the client, is the thing that broke.</blockquote>
 *
 * <h2>On startup as well as on write</h2>
 * A desktop client cannot purge on a timer, because the process may not be running when the timer would fire — and
 * the case that matters is exactly the machine that was switched off for a fortnight. So retention runs in the
 * constructor and after every write.
 *
 * <h2>What it writes</h2>
 * Identifiers, digests and counts — whatever the {@link IncidentRecord} carries, which by construction is never
 * model content. The JSON is written by hand rather than through a mapper so this module keeps its dependency
 * surface, and because the shape is four strings and three numbers.
 */
public final class FileIncidentSink implements IncidentSink {

    /** Files older than this are dropped. A fortnight: long enough to cover "it happened before my holiday". */
    public static final Duration DEFAULT_MAX_AGE = Duration.ofDays(14);

    /** Total bytes kept across all files. 4 MiB of identifiers and digests is a great many incidents. */
    public static final long DEFAULT_MAX_BYTES = 4L * 1024 * 1024;

    private static final long DAY_MILLIS = 86_400_000L;
    private static final String SUFFIX = ".ndjson";
    private static final String PREFIX = "incidents-";

    private final Path directory;
    private final Duration maxAge;
    private final long maxBytes;
    private final LongSupplier clock;

    private volatile String lastError;

    public FileIncidentSink(Path directory) {
        this(directory, DEFAULT_MAX_AGE, DEFAULT_MAX_BYTES, System::currentTimeMillis);
    }

    public FileIncidentSink(Path directory, Duration maxAge, long maxBytes) {
        this(directory, maxAge, maxBytes, System::currentTimeMillis);
    }

    /** For tests: a clock that does not depend on wall time, so age retention is assertable without sleeping. */
    public FileIncidentSink(Path directory, Duration maxAge, long maxBytes, LongSupplier clock) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.maxAge = maxAge == null ? DEFAULT_MAX_AGE : maxAge;
        this.maxBytes = maxBytes <= 0 ? DEFAULT_MAX_BYTES : maxBytes;
        this.clock = clock == null ? System::currentTimeMillis : clock;
        purge(); // on startup — see the class note on why a timer is not enough
    }

    @Override
    public void write(IncidentRecord record) {
        if (record == null) {
            return;
        }
        try {
            Files.createDirectories(directory);
            Files.writeString(fileFor(clock.getAsLong()), toJsonLine(record) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            lastError = null;
        } catch (IOException | RuntimeException cannotWrite) {
            // Swallowed on purpose, recorded so a bundle can say the sink is not working. An FFDC path that
            // throws while recording converts a diagnosable error into a mystery.
            lastError = cannotWrite.getClass().getSimpleName() + ": " + cannotWrite.getMessage();
            return;
        }
        purge(); // on write, so a long-running client stays inside its bound without anyone scheduling anything
    }

    @Override
    public void purge() {
        try {
            if (!Files.isDirectory(directory)) {
                return;
            }
            // Ordered and aged by the DAY IN THE FILENAME, never by the filesystem's modification time.
            //
            // The sink names a file from its own clock, so reading the age back off the filesystem means two
            // clocks deciding one thing. They agree in production and diverge everywhere else: a backup tool, a
            // restore, a copy between machines or a container image rebuild all rewrite mtime without the
            // incidents inside getting any newer, and retention would then keep what it should drop. A test with
            // an injected clock found this by disagreeing with the filesystem, which is the same disagreement in
            // a form somebody notices.
            List<Path> files = listFiles();
            files.sort(Comparator.comparingLong(FileIncidentSink::dayOf));
            long cutoffDay = (clock.getAsLong() - maxAge.toMillis()) / DAY_MILLIS;

            List<Path> kept = new ArrayList<>();
            for (Path file : files) {
                if (dayOf(file) < cutoffDay) {
                    Files.deleteIfExists(file);
                } else {
                    kept.add(file);
                }
            }

            // Oldest first, so a size squeeze keeps the newest: a bound that dropped the newest would keep a
            // record of a problem already fixed and discard the one being reported.
            long total = 0;
            for (Path file : kept) {
                total += Files.size(file);
            }
            for (Path file : kept) {
                if (total <= maxBytes) {
                    break;
                }
                long size = Files.size(file);
                Files.deleteIfExists(file);
                total -= size;
            }
            lastError = null;
        } catch (IOException | RuntimeException cannotPurge) {
            lastError = cannotPurge.getClass().getSimpleName() + ": " + cannotPurge.getMessage();
        }
    }

    @Override
    public String lastError() {
        return lastError;
    }

    /** Everything currently persisted, oldest file first — for a bundle, or for a test. */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        try {
            if (!Files.isDirectory(directory)) {
                return out;
            }
            List<Path> files = listFiles();
            files.sort(Comparator.comparingLong(FileIncidentSink::dayOf));
            for (Path file : files) {
                out.addAll(Files.readAllLines(file, StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException cannotRead) {
            lastError = cannotRead.getClass().getSimpleName() + ": " + cannotRead.getMessage();
        }
        return out;
    }

    /** Total bytes currently held, for a test or a status line. */
    public long bytes() {
        long total = 0;
        try {
            for (Path file : listFiles()) {
                total += Files.size(file);
            }
        } catch (IOException | RuntimeException ignored) {
            return total;
        }
        return total;
    }

    private List<Path> listFiles() throws IOException {
        if (!Files.isDirectory(directory)) {
            return new ArrayList<>();
        }
        try (Stream<Path> found = Files.list(directory)) {
            return found.filter(p -> p.getFileName().toString().startsWith(PREFIX))
                    .filter(p -> p.getFileName().toString().endsWith(SUFFIX))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
    }

    private Path fileFor(long millis) {
        return directory.resolve(PREFIX + (millis / DAY_MILLIS) + SUFFIX);
    }

    /**
     * The day this file is named for, or {@code Long.MIN_VALUE} when the name does not parse.
     *
     * <p>Unparseable sorts oldest so that a stray file in the directory is the first thing a size squeeze removes
     * and is past every age cutoff. The alternative — skipping it — leaves something this sink will never tidy in
     * a directory this sink is supposed to bound.
     */
    private static long dayOf(Path file) {
        String name = file.getFileName().toString();
        try {
            return Long.parseLong(name.substring(PREFIX.length(), name.length() - SUFFIX.length()));
        } catch (RuntimeException notOurs) {
            return Long.MIN_VALUE;
        }
    }

    /** One NDJSON line. Hand-rolled: four strings and three numbers do not justify a mapper dependency. */
    static String toJsonLine(IncidentRecord record) {
        StringBuilder out = new StringBuilder(160);
        out.append('{');
        field(out, "kind", record.kind()).append(',');
        field(out, "site", record.site()).append(',');
        field(out, "summary", record.summary()).append(',');
        out.append("\"firstSeenAt\":").append(record.firstSeenAt()).append(',');
        out.append("\"lastSeenAt\":").append(record.lastSeenAt()).append(',');
        out.append("\"occurrences\":").append(record.occurrences());
        if (!record.facts().isEmpty()) {
            out.append(",\"facts\":{");
            boolean first = true;
            for (Map.Entry<String, String> fact : record.facts().entrySet()) {
                if (!first) {
                    out.append(',');
                }
                field(out, fact.getKey(), fact.getValue());
                first = false;
            }
            out.append('}');
        }
        return out.append('}').toString();
    }

    private static StringBuilder field(StringBuilder out, String name, String value) {
        return out.append('"').append(escape(name)).append("\":\"").append(escape(value)).append('"');
    }

    private static String escape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
