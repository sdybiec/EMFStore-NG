package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.drift.Sha256;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.validation.CommitValidator;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Where a commit's allocation goes, phase by phase, as a library grows (D-213).
 *
 * <p>Run with {@code -Dvellum.bench=true}. A benchmark rather than a guard: it reports numbers and asserts
 * only the shapes that would make the numbers a lie.
 *
 * <h2>Why allocation and not time</h2>
 *
 * <p>A reported first-run import of a 44,400-file music library freezes for 20–30 seconds every 100–200
 * albums, using three of four cores, and its album rate falls from 3–5 a second to about 1 by the 2,800th.
 * Those freezes are the commits, and three cores is a parallel full collection — so the figure that explains
 * the symptom is <b>bytes the commit asks the allocator for</b>, not milliseconds. {@code
 * CommitPathDigestBenchmarkTest} beside this one times the phases; this one weighs them, and the two together
 * are what a choice between them should rest on.
 *
 * <p>{@code getThreadAllocatedBytes} counts what the thread allocated whether or not it survived, which is the
 * right unit: a collection costs the same whether the garbage was retained for a microsecond or a minute.
 *
 * <h2>What this measures, and the correction it exists because of</h2>
 *
 * <p>I told this project's author that {@code ProjectDigest.of} materialises a JSON string per element and that
 * nobody had counted it. <b>The second half was wrong.</b> It had been counted, measured at about 5 KB of
 * transient heap per element, and fixed: {@code of} streams one element at a time into
 * {@code Sha256.streaming()}, and its javadoc records the 2 GB out-of-memory that prompted it. What remains is
 * allocation <em>rate</em> rather than peak, which is a different claim and a smaller one. This measures which
 * phase actually dominates, so the next change is aimed by a reading rather than by my recollection.
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class WhereACommitsAllocationGoesTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "import");

    /** What one phase of one commit cost. */
    private record Phase(String name, long bytes) {}

    @Test
    void phaseByPhaseAsTheLibraryGrows() throws Exception {
        List<GutenbergFixture> models = new ArrayList<>();
        for (int books : new int[] {250, 1_000, 4_000, 16_000}) {
            models.add(GutenbergFixture.small(books));
        }

        System.out.printf("%n==== allocation per commit phase, by library size ====%n");
        for (GutenbergFixture fx : models) {
            Project state = fx.baseProject();
            int elements = fx.elementCount();
            ChangePackage change = oneCommitsWorth(fx);

            // Warm every path twice so the first reading is not class loading and first-call inflation.
            for (int i = 0; i < 2; i++) {
                run(state, change);
            }

            List<Phase> phases = run(state, change);
            long total = phases.stream().mapToLong(Phase::bytes).sum();
            System.out.printf("%n  %,9d elements  (total %,d bytes, %,d per element)%n",
                    elements, total, total / elements);
            for (Phase phase : phases) {
                System.out.printf("    %-26s %,14d bytes  %,8d per element  %4.1f%%%n",
                        phase.name(), phase.bytes(), phase.bytes() / elements,
                        100.0 * phase.bytes() / total);
            }
        }
    }

    /**
     * One commit's phases, in the order {@code RepositoryService.commit} performs them.
     *
     * <p>Reassembled rather than driven through {@code RepositoryService}, for the reason the sibling benchmark
     * gives about its own split: a phase cannot be weighed from inside a call that does all of them. The risk of
     * a reassembly drifting from the real thing is handled the same way — each phase's result is asserted to be
     * the one production would have produced, below.
     */
    private List<Phase> run(Project state, ChangePackage change) {
        List<Phase> phases = new ArrayList<>();

        // 0. the decode `resolve` begins with. A blob, not an in-memory snapshot: substituting one would have
        // left the largest term of the resolve unmeasured, which is what the first run of this benchmark did.
        BinaryVersionCodec codec = new BinaryVersionCodec();
        byte[] baseBlob = codec.encode("library", new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, null)));
        long mark = allocated();
        Version decoded = codec.decode("library", baseBlob);
        phases.add(new Phase("decode the base blob", allocated() - mark));

        // 1. resolve's final copy, on what the decode produced. Every commit pays both, snapshot due or not
        // (D-211).
        mark = allocated();
        Project base = decoded.snapshot().state();
        phases.add(new Phase("resolve's deep copy", allocated() - mark));

        // 2. §14.1's structural validation, whose only use of the base is an id set.
        mark = allocated();
        Set<ModelElementId> present = new HashSet<>();
        for (ModelElementId id : base.elementIds()) {
            present.add(id);
        }
        phases.add(new Phase("the validator's id set", allocated() - mark));

        // The real validator, so the phase above is not a fiction of my own making.
        mark = allocated();
        new CommitValidator().validate(base, change);
        phases.add(new Phase("validate (whole call)", allocated() - mark));

        // 3. applying the change package.
        mark = allocated();
        change.apply(base);
        phases.add(new Phase("apply the change", allocated() - mark));

        // 4. the digest, on the commits where a snapshot is due (one in five by default).
        mark = allocated();
        String digest = ProjectDigest.of(base);
        phases.add(new Phase("ProjectDigest.of", allocated() - mark));

        // 5. the binary encode of the whole project into the blob.
        Version version = new Version(VersionId.of("v1"), "trunk", 1, null, null, change,
                Snapshot.capturing(base, digest));
        mark = allocated();
        byte[] blob = new BinaryVersionCodec().encode("library", version);
        phases.add(new Phase("encode the blob", allocated() - mark));

        assertTrue(digest.startsWith(ProjectDigest.PREFIX), "the digest phase produced no digest");
        assertTrue(blob.length > 0, "the encode phase produced no blob");
        assertEquals(present.size(), count(base),
            "the id set and the project disagree on how many elements there are, so the phases above describe "
                + "different states");
        return phases;
    }

    /**
     * A change package about the size of one commit's batch of edits.
     *
     * <p>Built the way the sibling benchmark builds its own: a recorder over a scratch working copy, with only
     * the operations kept. The size barely matters to what this measures — every phase but {@code apply} costs
     * the whole library regardless — and that is itself the finding.
     */
    private ChangePackage oneCommitsWorth(GutenbergFixture fx) {
        ProjectSpace space = new ProjectSpace("bench", fx.copy(), VersionId.of("base"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        fx.applyEdits(recorder, 200, 7);
        return new ChangePackage(new ArrayList<>(space.pendingOperations()), LOG);
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }


    /**
     * Inside the digest: what the 64 % is actually spent on, in bytes <em>and</em> in time.
     *
     * <h2>Why both instruments, when the question was allocation</h2>
     *
     * <p>Because here they disagree, and the disagreement is the finding. {@code ProjectDigest.of} does two
     * things per element — build the element's canonical text, and feed that text to {@link Sha256} — and only
     * the first allocates. The hash is a {@code byte[64]} block reused for the life of the digest and a loop of
     * 32-bit integer arithmetic, so a reading taken in bytes attributes <b>none</b> of its cost to it and would
     * send the next change at the serialiser whatever the truth was.
     *
     * <p>That matters for this particular hash. {@link Sha256} is hand-written rather than
     * {@code MessageDigest}, deliberately and for a reason its javadoc defends at length: J2CL does not emulate
     * {@code java.security}, so a digest whose entire purpose is to be compared across the browser boundary
     * could otherwise be computed on one side only. The cost of giving up the JDK's intrinsic was measured
     * before that landed and bounded by a test — and bounded on the argument that the digest is taken
     * <b>"at snapshots … and never on the per-commit path"</b>. That argument is still true as written. What
     * this measures is whether it is still <em>sufficient</em>, now that a snapshot commit on a
     * half-million-element library is the thing that freezes.
     *
     * <h2>How each term is isolated</h2>
     *
     * <p>Every number below is a difference between two loops over the same elements, so nothing rests on my
     * reading of the code:
     *
     * <ul>
     *   <li><b>serialise</b> — {@code WireCodec.encodeElement} then {@code Json.write}, the text thrown away.
     *       This is the whole of the digest's work except canonicalisation and hashing.</li>
     *   <li><b>hash (Sha256)</b> — the same loop, each string additionally fed to a streaming {@code Sha256},
     *       minus the loop above.</li>
     *   <li><b>hash (MessageDigest)</b> — the same again through the JDK, minus the same loop. The ratio of
     *       these two is what adopting the portable hash costs <em>on this workload</em>, as opposed to on the
     *       256 KiB buffer {@code Sha256Test} uses.</li>
     *   <li><b>canonicalise</b> — {@code ProjectDigest.of} minus the serialise-and-hash loop. {@code
     *       CanonicalForm} is package-private and this test is not in its package, which is correct and is why
     *       this term is derived rather than called.</li>
     * </ul>
     *
     * <p>The serialise loop drops {@code canonical}, so its text is not byte-identical to what the digest
     * hashes — key order differs, length does not. It is a cost probe, not an oracle; {@code ProjectDigestTest}
     * owns the bytes.
     */
    @Test
    void insideTheDigest() throws Exception {
        GutenbergFixture fx = GutenbergFixture.small(4_000);
        Project project = fx.baseProject();
        int elements = fx.elementCount();

        List<ModelElementId> ids = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ids.add(id);
        }

        for (int i = 0; i < 2; i++) {                   // steady state before either instrument reads
            serialiseOnly(project, ids);
            serialiseAndHashOurs(project, ids);
            serialiseAndHashJdk(project, ids);
            ProjectDigest.of(project);
        }

        long[] serialise = weighAndTime(() -> serialiseOnly(project, ids));
        long[] ours = weighAndTime(() -> serialiseAndHashOurs(project, ids));
        long[] jdk = weighAndTime(() -> serialiseAndHashJdk(project, ids));
        long[] whole = weighAndTime(() -> ProjectDigest.of(project));

        long text = serialiseOnly(project, ids);
        long hashOurs = ours[1] - serialise[1];
        long hashJdk = Math.max(1, jdk[1] - serialise[1]);
        long canonicalise = whole[1] - ours[1];

        System.out.printf("%n==== inside ProjectDigest.of — %,d elements, %,d bytes of canonical text ====%n",
                elements, text);
        System.out.printf("  %-24s %,14d bytes  %,11d ns  %,8d ns/element%n",
                "serialise", serialise[0], serialise[1], serialise[1] / elements);
        System.out.printf("  %-24s %,14d bytes  %,11d ns  %,8d ns/element%n",
                "hash (Sha256)", ours[0] - serialise[0], hashOurs, hashOurs / elements);
        System.out.printf("  %-24s %,14d bytes  %,11d ns  %,8d ns/element%n",
                "hash (MessageDigest)", jdk[0] - serialise[0], hashJdk, hashJdk / elements);
        System.out.printf("  %-24s %,14d bytes  %,11d ns  %,8d ns/element%n",
                "canonicalise (derived)", whole[0] - ours[0], canonicalise, canonicalise / elements);
        System.out.printf("  %-24s %,14d bytes  %,11d ns%n", "ProjectDigest.of", whole[0], whole[1]);
        System.out.printf("  the portable hash is %.1fx the JDK's on this workload, and %.1f%% of the digest%n",
                (double) hashOurs / hashJdk, 100.0 * hashOurs / whole[1]);
        System.out.printf("  throughput: %,d MB/s ours, %,d MB/s the JDK's%n",
                text / Math.max(1, hashOurs / 1_000), text / Math.max(1, hashJdk / 1_000));

        assertTrue(hashOurs > 0,
            "the hash measured as free, which means the two loops are not differing by the hash — the "
                + "decomposition below is then arithmetic on noise");
        assertTrue(text > elements,
            "the canonical text is shorter than one byte per element, so the serialise loop is not doing the "
                + "work this attributes to it");
    }

    /** {@code of}'s per-element work with the hash and the canonicaliser removed; returns the bytes of text. */
    private long serialiseOnly(Project project, List<ModelElementId> ids) {
        long bytes = 0;
        for (ModelElementId id : ids) {
            bytes += Json.write(WireCodec.encodeElement(project.element(id))).length();
        }
        return bytes;
    }

    /** As above, plus the hash this project ships. The difference is the hash. */
    private long serialiseAndHashOurs(Project project, List<ModelElementId> ids) {
        Sha256.Streaming digest = Sha256.streaming();
        long bytes = 0;
        for (ModelElementId id : ids) {
            String text = Json.write(WireCodec.encodeElement(project.element(id)));
            bytes += text.length();
            digest.updateUtf8(text);
        }
        return digest.hex().length() + bytes;
    }

    /** As above, through {@code MessageDigest}. The control for what the portable hash costs. */
    private long serialiseAndHashJdk(Project project, List<ModelElementId> ids) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long bytes = 0;
        for (ModelElementId id : ids) {
            String text = Json.write(WireCodec.encodeElement(project.element(id)));
            bytes += text.length();
            digest.update(text.getBytes(StandardCharsets.UTF_8));
        }
        return digest.digest().length + bytes;
    }

    /** Allocation and elapsed nanoseconds for one run of {@code work}, in that order. */
    private static long[] weighAndTime(Work work) throws Exception {
        long bytesBefore = allocated();
        long start = System.nanoTime();
        work.run();
        long nanos = System.nanoTime() - start;
        return new long[] {allocated() - bytesBefore, nanos};
    }

    /** {@link Runnable} that may throw, so the JDK arm needs no wrapper. */
    private interface Work {
        void run() throws Exception;
    }

    private static long allocated() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        return threads.getThreadAllocatedBytes(Thread.currentThread().getId());
    }

}
