import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * Where the blob encode's allocation actually goes — named by class, not guessed at.
 *
 * <p>D-216 measured the encode of a 746,447-byte blob at 6,062,010 bytes of allocation, removed ~2.5 MB of
 * buffer copies, established that the walk over an element's accessors is free (0.05x the blob), and left
 * ~3.5 MB "in the writes themselves" unexplained after three refuted hypotheses. It said so rather than
 * guessing a fourth time. This is the fourth attempt, done with an instrument instead of a hypothesis.
 *
 * <p><b>Why a spike and not a test.</b> It needs a JVM of its own with small, fixed TLABs so that
 * {@code jdk.ObjectAllocationInNewTLAB} fires often enough to be a histogram rather than an anecdote — D-216's
 * JFR attempt got 400 samples inside a surefire fork and they were swamped by class loading. A test cannot ask
 * for a different JVM, and a run script that did would be a second build system.
 *
 * <p>Run it with {@code run.sh}. It prints the total from {@code getThreadAllocatedBytes} (the figure D-216
 * reports) and then the same allocation attributed per class, with the first frame of ours in the stack.
 */
public final class Run {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "encode");

    public static void main(String[] args) throws Exception {
        int books = Integer.getInteger("books", 4_000);
        int iterations = Integer.getInteger("iterations", 20);

        GutenbergFixture fixture = GutenbergFixture.small(books);
        Project state = fixture.baseProject();
        BinaryVersionCodec codec = new BinaryVersionCodec();
        Version version = new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, "sha256:x"));

        int blob = codec.encode("library", version).length;
        for (int i = 0; i < 3; i++) {
            toNowhere(codec, version);
        }
        long allocated = allocatedBy(() -> toNowhere(codec, version));

        System.out.printf("%n==== the encode, %,d elements, a %,d byte blob ====%n",
                fixture.elementCount(), blob);
        System.out.printf("  to a sink that keeps none: %,d bytes  (%.1fx the blob, %,d per element)%n",
                allocated, (double) allocated / blob, allocated / fixture.elementCount());

        Path jfr = Files.createTempFile("encode-allocation", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable("jdk.ObjectAllocationInNewTLAB").withoutThreshold().withStackTrace();
            recording.enable("jdk.ObjectAllocationOutsideTLAB").withoutThreshold().withStackTrace();
            recording.setDestination(jfr);
            recording.start();
            for (int i = 0; i < iterations; i++) {
                toNowhere(codec, version);
            }
            recording.stop();
        }
        histogram(jfr, iterations, blob, fixture.elementCount());
        Files.deleteIfExists(jfr);
    }

    /** Allocation by class, summed over the recording and divided back down to one encode. */
    private static void histogram(Path jfr, int iterations, int blob, int elements) throws Exception {
        Map<String, long[]> bytesByClass = new HashMap<>();
        Map<String, String> whereByClass = new HashMap<>();
        long total = 0;
        try (RecordingFile file = new RecordingFile(jfr)) {
            while (file.hasMoreEvents()) {
                RecordedEvent event = file.readEvent();
                String name = event.getEventType().getName();
                long size;
                if (name.equals("jdk.ObjectAllocationInNewTLAB")) {
                    size = event.getLong("tlabSize");
                } else if (name.equals("jdk.ObjectAllocationOutsideTLAB")) {
                    size = event.getLong("allocationSize");
                } else {
                    continue;
                }
                String type = event.getClass("objectClass").getName();
                if (!ours(event)) {
                    continue; // another thread, or JVM start-up: not this encode
                }
                bytesByClass.computeIfAbsent(type, k -> new long[2])[0] += size;
                bytesByClass.get(type)[1]++;
                whereByClass.putIfAbsent(type, firstFrameOfOurs(event));
                total += size;
            }
        }

        System.out.printf("%n==== attributed by class over %d encodes (JFR, small fixed TLABs) ====%n",
                iterations);
        System.out.printf("  sampled total %,d bytes, i.e. %,d an encode%n", total, total / iterations);
        List<Map.Entry<String, long[]>> rows = new ArrayList<>(bytesByClass.entrySet());
        rows.sort(Comparator.comparingLong((Map.Entry<String, long[]> r) -> -r.getValue()[0]));
        System.out.printf("%n  %-44s %>14s %>9s %>7s  %s%n".replace(">", ""),
                "class", "bytes/encode", "share", "per el", "first frame of ours");
        for (Map.Entry<String, long[]> row : rows) {
            long perEncode = row.getValue()[0] / iterations;
            if (perEncode < 1024) {
                continue;
            }
            System.out.printf("  %-44s %14d %8.1f%% %7d  %s%n",
                    row.getKey(), perEncode, 100.0 * row.getValue()[0] / Math.max(1, total),
                    perEncode / elements, whereByClass.get(row.getKey()));
        }
        System.out.printf("%n  (the blob is %,d bytes; %,d elements)%n", blob, elements);
    }

    /** Events on this thread, inside an encode: anything else is the JVM or the fixture. */
    private static boolean ours(RecordedEvent event) {
        if (event.getStackTrace() == null) {
            return false;
        }
        for (RecordedFrame frame : event.getStackTrace().getFrames()) {
            String where = frame.getMethod().getType().getName();
            if (where.startsWith("com.humanfactor.emf.repository.server.codec")) {
                return true;
            }
        }
        return false;
    }

    private static String firstFrameOfOurs(RecordedEvent event) {
        for (RecordedFrame frame : event.getStackTrace().getFrames()) {
            String where = frame.getMethod().getType().getName();
            if (where.startsWith("com.humanfactor.emf")) {
                return simple(where) + "." + frame.getMethod().getName() + ":" + frame.getLineNumber();
            }
        }
        return "(none)";
    }

    private static String simple(String type) {
        return type.substring(type.lastIndexOf('.') + 1);
    }

    private static long toNowhere(BinaryVersionCodec codec, Version version) {
        Counting sink = new Counting();
        try {
            codec.encodeTo(sink, "library", version);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return sink.written;
    }

    private static final class Counting extends OutputStream {
        private long written;

        @Override
        public void write(int b) {
            written++;
        }

        @Override
        public void write(byte[] b, int off, int len) {
            written += len;
        }
    }

    private static long allocatedBy(Runnable work) {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long id = Thread.currentThread().getId();
        long before = threads.getThreadAllocatedBytes(id);
        work.run();
        return threads.getThreadAllocatedBytes(id) - before;
    }
}
