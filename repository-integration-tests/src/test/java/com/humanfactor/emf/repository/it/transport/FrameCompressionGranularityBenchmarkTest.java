package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.transport.hessian.HessianFrames;
import com.humanfactor.emf.repository.transport.hessian.HessianTypeAllowlist;

import com.caucho.hessian.io.SerializerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * <b>At what granularity should the framed Hessian routes be compressed?</b> — the measurement that decided it.
 *
 * <p>The question is not whether to compress but where to put the boundaries, and the three candidates behave
 * very differently: one gzip member per frame, one per batch of frames, or one across the whole stream. Per-frame
 * is the one that <em>sounds</em> right for a framed protocol — it keeps every unit independent and self-
 * describing, which is what framing is for — and it is the one the numbers rule out.
 *
 * <pre>
 *    ops        raw   per-frame   batch-16   batch-64      whole
 *      2        427         453        250        250        250
 *     20      2,977       3,150        580        444        444
 *    200     28,901      30,589      3,814      2,420      2,060
 *  2,000    292,717     306,357     36,338     21,470     15,920
 * 20,000  2,974,857   3,089,148    359,888    209,521    148,428
 * </pre>
 *
 * <p><b>Per-frame compression is larger than no compression at every size</b> — 1.04× to 1.06× — because an
 * operation frame is about 150 bytes and gzip's header and trailer are about 20, and because nothing is shared
 * between frames. Effectively the entire saving is the shared dictionary: at 2,000 operations whole-stream
 * reaches 5.4% of the raw bytes where batching every 16 frames reaches 12.4%, and the gap widens with size.
 *
 * <p>The objection to one member per stream is that it sounds like buffering, which is what the framing exists
 * to avoid. It is not. gzip's window is 32 KiB whatever the payload, the client drains the deflater after every
 * frame, and the server reads frames one at a time out of the inflated stream — {@link #framesSurviveOneMember()}
 * asserts that last part rather than leaving it as an argument.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=FrameCompressionGranularityBenchmarkTest -Dvellum.bench=true}. It carries
 * no falsification row for the reason its sibling does not — the replay runs without that property, the test
 * would be skipped, and a skip is not a red. The behaviour these numbers chose is falsified by
 * {@link HessianStreamingRoutesTest}, which runs in the default build and whose ratio assertions fail for
 * per-frame compression as surely as for none.
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class FrameCompressionGranularityBenchmarkTest {

    private static final SerializerFactory F = HessianTypeAllowlist.strict().serializerFactory();
    private static final int[] SIZES = {2, 20, 200, 2000, 20000};
    private static final LogMessage LOG = new LogMessage("admin", java.time.Instant.EPOCH, "probe");

    private static List<AbstractOperation> ops(int n) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            list.add(new AttributeOperation(
                    ModelElementId.fromString("e" + (i % 97)), "title", "old-" + i,
                    "The Collected Works, Volume " + i));
        }
        return list;
    }

    /** The frames a streamed commit sends: a header frame then one frame per operation. */
    private static List<byte[]> frames(int n) {
        List<byte[]> frames = new ArrayList<>();
        java.util.Map<String, Object> header = new java.util.LinkedHashMap<>();
        header.put("projectId", "p");
        header.put("branch", "main");
        header.put("expectedBase", "v0");
        header.put("log", WireCodec.encodeLog(LOG));
        header.put("owner", "admin");
        frames.add(HessianFrames.frame(header, F));
        for (AbstractOperation op : ops(n)) {
            frames.add(HessianFrames.frame(WireCodec.encodeOp(op), F));
        }
        return frames;
    }

    private static int raw(List<byte[]> frames) {
        int total = 0;
        for (byte[] f : frames) { total += f.length; }
        return total;
    }

    /** Each frame's bytes gzipped on their own, then re-framed. No dictionary shared between frames. */
    private static int perFrame(List<byte[]> frames) throws Exception {
        int total = 0;
        for (byte[] f : frames) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream g = new GZIPOutputStream(out)) { g.write(f); }
            total += out.size() + 4; // + the outer length prefix a compressed frame still needs
        }
        return total;
    }

    /** One deflater across the whole frame stream — a gzip member per request. */
    private static int wholeStream(List<byte[]> frames) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(out)) {
            for (byte[] f : frames) { g.write(f); }
        }
        return out.size();
    }

    /** A gzip member every {@code batch} frames — concatenated members, which GZIPInputStream reads. */
    private static int perBatch(List<byte[]> frames, int batch) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < frames.size(); i += batch) {
            GZIPOutputStream g = new GZIPOutputStream(out);
            for (int j = i; j < Math.min(i + batch, frames.size()); j++) { g.write(frames.get(j)); }
            g.finish();
        }
        return out.size();
    }

    @Test
    void theGranularitiesCompared() throws Exception {
        System.out.printf("%n%7s %11s %11s %10s %10s %10s %8s%n",
                "ops", "raw", "per-frame", "batch-16", "batch-64", "whole", "whole%");
        for (int n : SIZES) {
            List<byte[]> f = frames(n);
            int r = raw(f);
            System.out.printf("%7d %11d %11d %10d %10d %10d %7.1f%%%n",
                    n, r, perFrame(f), perBatch(f, 16), perBatch(f, 64), wholeStream(f),
                    100.0 * wholeStream(f) / r);
        }
    }

    /** The claim that whole-stream does not cost the framing: one member in, the same frames out, one at a time. */
    @Test
    void framesSurviveOneMember() throws Exception {
        List<byte[]> f = frames(2000);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream g = new GZIPOutputStream(out)) {
            for (byte[] one : f) { g.write(one); }
        }
        int read = 0;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            for (Object frame = HessianFrames.readFrame(in, F); frame != null;
                 frame = HessianFrames.readFrame(in, F)) {
                read++;
            }
        }
        org.junit.jupiter.api.Assertions.assertEquals(f.size(), read,
                "a single gzip member did not inflate back into the frames that went into it");

        // The single largest frame, which is what the frame ceiling is sized against: 16 MiB against ~150 bytes
        // is a DoS backstop with four orders of magnitude of headroom, not a product limit anyone will meet.
        int largest = 0;
        for (byte[] one : f) { largest = Math.max(largest, one.length); }
        System.out.println("largest single frame = " + largest + " bytes");
    }
}
