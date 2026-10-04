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
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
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
     * Inside the digest: what the 65 % is actually spent on, in bytes <em>and</em> in time.
     *
     * <h2>Why both instruments, when the question was allocation</h2>
     *
     * <p>Because here they disagree, and the disagreement is the finding. {@code ProjectDigest.of} does two
     * things per element — build the element's canonical text, and feed that text to {@link Sha256} — and only
     * the first allocates much. The hash reuses one 64-byte block for the life of the digest and runs a loop of
     * 32-bit integer arithmetic, so a reading taken in bytes attributes almost none of its cost to it and would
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
     * <h2>Each term is timed directly, and that is the second thing this test had to learn</h2>
     *
     * <p>The first version derived every term by <b>subtracting one whole loop from another</b> — hash = (
     * serialise and hash) − (serialise) — which is the obvious way to isolate a phase and does not work here.
     * The serialise loop takes tens of milliseconds and varies by tens of percent between runs; the JDK's hash
     * over the same data takes about two. The difference of two such measurements is noise with a plausible
     * magnitude. It printed <em>serialise alone slower than serialise-plus-hash</em>, a negative
     * canonicalisation term, a throughput of 1,236,648 MB/s and a ratio of 22 million — and across four runs it
     * reported the hash as 0.3 ms, 19.5 ms, 17.1 ms and 21.8 ms of a digest it put at 38.8 ms, 48.9 ms and
     * 42.2 ms. Four runs, four stories.
     *
     * <p>So the texts are built once and the hashes are timed over <em>them</em>, each phase measured on its own
     * rather than inferred from a subtraction. What remains derived is the canonicalisation-and-framing
     * remainder, which is reported as a remainder and asserted on only for its sign.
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
        List<String> texts = serialise(project, ids);
        long text = 0;
        for (String each : texts) {
            text += each.length();
        }

        for (int i = 0; i < 2; i++) {                   // steady state before either instrument reads
            serialise(project, ids);
            hashOurs(texts);
            hashJdk(texts);
            ProjectDigest.of(project);
        }

        long[] serialise = weighAndTime(() -> serialise(project, ids));
        long[] ours = weighAndTime(() -> hashOurs(texts));
        long[] jdk = weighAndTime(() -> hashJdk(texts));
        long[] whole = weighAndTime(() -> ProjectDigest.of(project));
        long viaStrings = serialise[0] + ours[0];

        System.out.printf("%n==== inside ProjectDigest.of — %,d elements, %,d bytes of canonical text ====%n",
                elements, text);
        report("serialise to strings", serialise, elements);
        report("hash (Sha256)", ours, elements);
        report("hash (MessageDigest)", jdk, elements);
        System.out.printf("  %-24s %,14d bytes  %11s ns  %8s ns/element   (the two above)%n",
                "= string route", viaStrings, "—", "—");
        report("ProjectDigest.of", whole, elements);
        System.out.printf("  the portable hash is %.1fx the JDK's on this workload, and %.0f%% of the digest%n",
                (double) ours[1] / jdk[1], 100.0 * ours[1] / whole[1]);
        System.out.printf("  throughput: %,d MB/s ours, %,d MB/s the JDK's%n",
                text / Math.max(1, ours[1] / 1_000), text / Math.max(1, jdk[1] / 1_000));
        System.out.printf("  the digest allocates %,d bytes against the string route's %,d — %.0f%% of it%n",
                whole[0], viaStrings, 100.0 * whole[0] / viaStrings);

        // What makes the reading above a measurement rather than arithmetic on noise. None of these is a timing
        // bound — a tight bound on a shared machine is a flaky test that teaches people to ignore it — and none
        // of them is a claim about production. They say the three arms are what the table calls them.
        //
        // NOT `hashOurs > 0` over a subtraction, which is where this started: a mutant that removed the hashing
        // from the Sha256 arm altogether **passed** that, because a difference between two timings of
        // near-identical loops is positive about half the time by chance. The assertion claiming to rule out
        // noise was satisfied by noise.
        assertEquals(hashJdk(texts), hashOurs(texts),
            "the two hash arms disagree, so at least one of them is not hashing the bytes the other is — and "
                + "the ratio printed above is then between two different workloads");
        assertTrue(jdk[1] < ours[1],
            "MessageDigest (" + jdk[1] + " ns) did not beat the pure-Java hash (" + ours[1] + " ns) over the "
                + "same bytes. Either the JVM has grown an intrinsic for this code or the arms are mixed up; "
                + "either way the ratio above means nothing");
        assertTrue(ours[0] > 32L * elements,
            "the Sha256 arm allocated only " + ours[0] + " bytes over " + elements + " elements, so it is not "
                + "encoding the text it hashes and this is not the production path's cost");
        // The optimisation, asserted in bytes. `of` writes each element's canonical JSON straight into the hash,
        // so it must cost less than building that JSON as a string and hashing the string — and by a margin
        // worth the code, not by a hair. Allocation is counted exactly, so this can be a real bound.
        //
        // This assertion replaces one that derived a canonicalisation term by subtracting these two arms from
        // the digest. **That one fired here, correctly, and for a reason worth recording:** once `of` stopped
        // building the string the remainder went NEGATIVE, because the digest now does less than the sum of the
        // parts it used to be made of. The assertion was describing a structure the code no longer had. A guard
        // that goes red when its subject is improved is a guard aimed at the implementation rather than the
        // claim, which is what this one tries not to be.
        assertTrue(whole[0] < viaStrings * 3 / 4,
            "the streaming digest allocated " + whole[0] + " bytes where building the strings and hashing them "
                + "costs " + viaStrings + ". It is supposed to be substantially cheaper than the route it "
                + "replaced; at this margin the sink is probably materialising something per element again");
        assertTrue(text > elements,
            "the canonical text is shorter than one byte per element, so the serialise loop is not doing the "
                + "work this attributes to it");
    }

    /**
     * Which of the digest's three representations is the big one — asked before building a remedy, because the
     * obvious answer and the measured one need not agree.
     *
     * <p>{@code of} holds the wire map ({@link WireCodec#encodeElement}), the canonical copy with its keys
     * sorted ({@code CanonicalForm}), and the JSON string ({@link Json#write}). A streaming canonical writer
     * can remove the second and the third; it cannot remove the first without writing a second answer to "what
     * is this element?", which {@code ProjectDigest}'s own javadoc rules out — a second answer to that question
     * is the drift this whole package exists to detect. So what decides whether the remedy is worth building is
     * how much of the cost lives in the two that are removable.
     */
    @Test
    void whichRepresentationIsTheBigOne() throws Exception {
        GutenbergFixture fx = GutenbergFixture.small(4_000);
        Project project = fx.baseProject();
        int elements = fx.elementCount();
        List<ModelElementId> ids = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ids.add(id);
        }

        for (int i = 0; i < 2; i++) {
            encodeOnly(project, ids);
            serialise(project, ids);
            ProjectDigest.of(project);
        }

        long[] encode = weighAndTime(() -> encodeOnly(project, ids));
        long[] serialised = weighAndTime(() -> serialise(project, ids));
        long[] whole = weighAndTime(() -> ProjectDigest.of(project));

        System.out.printf("%n==== the digest's three representations — %,d elements ====%n", elements);
        report("encodeElement only", encode, elements);
        report("+ Json.write", serialised, elements);
        report("ProjectDigest.of (all)", whole, elements);
        System.out.printf("  the wire map is %.0f%% of the digest's bytes and cannot be removed; "
                + "the other %.0f%% can%n",
                100.0 * encode[0] / whole[0], 100.0 * (whole[0] - encode[0]) / whole[0]);

        assertTrue(encode[0] > 0, "the encode arm allocated nothing, so it is not encoding");
        assertTrue(whole[0] > encode[0],
            "the whole digest allocated no more than encoding alone, so there is nothing for the other two "
                + "representations and this split is measuring one thing twice");
    }

    /** The one representation a streaming writer cannot remove: the wire map, per element. */
    private long encodeOnly(Project project, List<ModelElementId> ids) {
        long n = 0;
        for (ModelElementId id : ids) {
            n += WireCodec.encodeElement(project.element(id)).size();
        }
        return n;
    }

    /**
     * What §14.1's validation costs now, against what it cost — the two routes to the same id set (D-215).
     *
     * <h2>Why this measures the two routes and not two whole commits</h2>
     * Because the change is one substitution, and a whole commit buries it. {@code CommitValidator} wants the
     * ids in the base; it used to get them by resolving the project and walking {@code elementIds()}, and it now
     * gets them from the engine's index. Both arms are run here, on the same project at the same version, so the
     * figure is the substitution itself rather than a difference between two runs of everything.
     *
     * <h2>What this harness understates, said plainly</h2>
     * {@code InMemoryPersistenceProvider} holds {@code Version} objects, so its resolve is a deep copy and a
     * replay with <b>no blob decode in it at all</b>. Production stores blobs, and the phase table above
     * measures that decode separately at ~1,629 bytes per element. So the "resolve" arm below is the deep copy
     * and the replay only, and the production saving is this plus that decode — which is also why the first
     * version of this test, which compared a whole commit against a resolve and asserted the commit was
     * smaller, was comparing two things neither of which was the change.
     */
    @Test
    void whatValidationsIdSetCostsBothWays() throws Exception {
        GutenbergFixture fx = GutenbergFixture.small(4_000);
        int elements = fx.elementCount();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
        RepositoryService service = new RepositoryService(engine);
        VersionId head = service.share("lib", fx.copy(), LOG).id();
        for (int i = 0; i < 2; i++) {
            head = service.commit("lib", "trunk", head, oneCommitsWorth(fx), LOG).id();
        }
        VersionId at = head;

        for (int i = 0; i < 2; i++) {                       // steady state before either arm is read
            engine.elementIdsAt("lib", at);
            idsByResolving(engine, at);
        }

        long misses = engine.elementIdIndexMisses();
        long[] indexed = weighAndTime(() -> engine.elementIdsAt("lib", at));
        long[] resolved = weighAndTime(() -> idsByResolving(engine, at));
        long missesDuring = engine.elementIdIndexMisses() - misses;

        long warmMark = allocated();
        service.commit("lib", "trunk", at, oneCommitsWorth(fx), LOG);
        long wholeCommit = allocated() - warmMark;

        System.out.printf("%n==== §14.1's id set, both routes — %,d elements ====%n", elements);
        report("from the index", indexed, elements);
        report("by resolving (the old way)", resolved, elements);
        System.out.printf("  %-26s %,14d bytes  %,8d per element%n",
                "a whole warm commit", wholeCommit, wholeCommit / elements);
        System.out.printf("  the index answers in %.1f%% of the bytes%s%n",
                100.0 * indexed[0] / Math.max(1, resolved[0]),
                ", and production adds a blob decode to the resolve arm only");

        assertEquals(0, missesDuring,
            "the index arm missed " + missesDuring + " time(s), so it measured the resolve it is supposed to "
                + "be replacing");
        assertTrue(indexed[0] * 10 < resolved[0],
            "reading the id set from the index cost " + indexed[0] + " bytes against the resolve's "
                + resolved[0] + " — the index is supposed to be an order of magnitude cheaper, so either it is "
                + "copying the set or it is not being hit");
        assertEquals(idsByResolving(engine, at).size(), engine.elementIdsAt("lib", at).size(),
            "the two routes disagree about how many ids there are, so the cheap one is cheap and wrong");
    }

    private static Set<ModelElementId> idsByResolving(VersioningEngine engine, VersionId at) {
        Set<ModelElementId> ids = new HashSet<>();
        for (ModelElementId id : engine.resolve("lib", at).elementIds()) {
            ids.add(id);
        }
        return ids;
    }

    /**
     * What the blob encode's two remaining copies are each worth (D-216).
     *
     * <p>D-210 took this from three copies to two: the checksum is written as the bytes pass instead of being
     * appended to a finished array. What is left is the {@link java.io.ByteArrayOutputStream}'s doubling — every
     * growth copies everything written so far, and the old and new arrays are live at once — and
     * {@code toByteArray}, an exact copy of the whole blob made so that {@code setBytes} can have an array.
     *
     * <p>D-210 also measured and <b>refused</b> the obvious way to remove both: streaming into a JDBC blob
     * column, which worked, and which {@code ForcingFilesystemDurabilityTest} then caught losing acknowledged
     * commits under a power cut. So this prices the two copies separately, to find what can be had without
     * touching the column type at all.
     */
    @Test
    void whatTheBlobEncodesTwoCopiesCost() throws Exception {
        GutenbergFixture fx = GutenbergFixture.small(4_000);
        Project state = fx.baseProject();
        int elements = fx.elementCount();
        BinaryVersionCodec codec = new BinaryVersionCodec();
        Version version = new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, "sha256:x"));

        int blob = codec.encode("library", version).length;

        for (int i = 0; i < 2; i++) {
            codec.encode("library", version);
            presizedThenCopied(codec, version, blob);
            presizedNoCopy(codec, version, blob);
        }

        long[] asIs = weighAndTime(() -> codec.encode("library", version));
        long[] presized = weighAndTime(() -> presizedThenCopied(codec, version, blob));
        long[] noCopy = weighAndTime(() -> presizedNoCopy(codec, version, blob));
        long[] nowhere = weighAndTime(() -> toNowhere(codec, version));
        long[] readOnly = weighAndTime(() -> justRead(state));
        long[] shipped = weighAndTime(() -> intoABlobBuffer(codec, version, blob));

        System.out.printf("%n==== the blob encode — %,d elements, a %,d byte blob ====%n", elements, blob);
        report("as it is (2 copies)", asIs, elements);
        report("presized, then copied", presized, elements);
        report("presized, no copy", noCopy, elements);
        report("to a sink that keeps none", nowhere, elements);
        report("walk the accessors only", readOnly, elements);
        report("what insertVersion does now", shipped, elements);
        System.out.printf("  the blob is %,d bytes; the encode allocates %.1fx it as it is, "
                + "%.1fx presized, %.1fx with neither copy%n",
                blob, (double) asIs[0] / blob, (double) presized[0] / blob, (double) noCopy[0] / blob);

        assertTrue(presized[0] < asIs[0],
            "presizing the buffer did not reduce allocation (" + presized[0] + " against " + asIs[0]
                + "), so the doublings are not where the cost is and presizing would buy nothing");
        assertTrue(noCopy[0] < presized[0],
            "skipping toByteArray did not reduce allocation (" + noCopy[0] + " against " + presized[0] + ")");
        assertEquals(blob, codec.encode("library", version).length,
            "the blob changed size between runs, so these arms are not encoding the same thing");
    }

    /** The doublings removed, the exact copy kept. */
    private byte[] presizedThenCopied(BinaryVersionCodec codec, Version version, int size) throws Exception {
        java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream(size);
        codec.encodeTo(sink, "library", version);
        return sink.toByteArray();
    }

    /** Both removed: the buffer is written once and handed over as it stands. */
    private int presizedNoCopy(BinaryVersionCodec codec, Version version, int size) throws Exception {
        java.io.ByteArrayOutputStream sink = new java.io.ByteArrayOutputStream(size);
        codec.encodeTo(sink, "library", version);
        return sink.size();
    }

    /**
     * The whole encode with <b>no buffer at all</b> — counting bytes and keeping none.
     *
     * <p>This is what separates "the walk costs this" from "the buffer costs this", and it is here because two
     * guesses about the remainder were wrong before it was written: that {@code DataOutputStream.writeUTF}
     * allocates an array per call (it allocates 928 bytes for 100,000 strings — the JDK writes straight into
     * the stream's buffer), and that {@code ModelElement}'s accessors copy (they return the live map or
     * {@code Collections.emptyMap()}).
     */
    private long toNowhere(BinaryVersionCodec codec, Version version) throws Exception {
        Counting sink = new Counting();
        codec.encodeTo(sink, "library", version);
        return sink.written;
    }

    /** What the insert path does now: one presized buffer, written once, handed over uncopied. */
    private int intoABlobBuffer(BinaryVersionCodec codec, Version version, int hint) throws Exception {
        com.humanfactor.emf.repository.server.codec.BlobBuffer buffer =
                new com.humanfactor.emf.repository.server.codec.BlobBuffer(hint);
        codec.encodeTo(buffer, "library", version);
        try (java.io.InputStream ignored = buffer.asInputStream()) {
            return buffer.size();
        }
    }

    /** The walk without the writes: every accessor the encode reads, nothing else. */
    private long justRead(Project project) {
        long seen = 0;
        for (ModelElementId id : project.elementIds()) {
            var e = project.element(id);
            seen += e.attributes().size() + e.allReferences().size() + e.allMaps().size()
                    + e.allFeatureMaps().size() + e.allMultiAttributes().size();
        }
        return seen;
    }

    /** A sink that keeps nothing, so the encode's cost is the walk and the writes and no storage. */
    private static final class Counting extends java.io.OutputStream {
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

    private static void report(String name, long[] weighed, int elements) {
        System.out.printf("  %-24s %,14d bytes  %,11d ns  %,8d ns/element%n",
                name, weighed[0], weighed[1], weighed[1] / elements);
    }

    /** {@code of}'s per-element work with the hash and the canonicaliser removed, kept so the hash can be timed
     * over it rather than inferred by subtracting it. */
    private List<String> serialise(Project project, List<ModelElementId> ids) {
        List<String> texts = new ArrayList<>(ids.size());
        for (ModelElementId id : ids) {
            texts.add(Json.write(WireCodec.encodeElement(project.element(id))));
        }
        return texts;
    }

    /** The hash this project ships, over text already built. */
    private String hashOurs(List<String> texts) {
        Sha256.Streaming digest = Sha256.streaming();
        for (String text : texts) {
            digest.updateUtf8(text);
        }
        return digest.hex();
    }

    /** The same bytes through {@code MessageDigest}. The control for what the portable hash costs. */
    private String hashJdk(List<String> texts) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (String text : texts) {
            digest.update(text.getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }

    /** How many times each arm runs before its cost is divided out. See {@link #weighAndTime}. */
    private static final int REPETITIONS = 10;

    /**
     * Allocation and elapsed nanoseconds for one run of {@code work}, in that order — each averaged over
     * {@link #REPETITIONS} runs.
     *
     * <p>Averaged because this benchmark's whole method is <b>subtracting one arm from another</b>, and a
     * difference of two single measurements that are within noise of each other is noise. Allocation does not
     * need it — {@code getThreadAllocatedBytes} is a counter, and the per-run figure came out identical to the
     * byte on repeated runs — but it divides cleanly, so both come back on the same footing rather than one
     * averaged and one not.
     */
    private static long[] weighAndTime(Work work) throws Exception {
        long bytesBefore = allocated();
        long start = System.nanoTime();
        for (int i = 0; i < REPETITIONS; i++) {
            work.run();
        }
        long nanos = System.nanoTime() - start;
        return new long[] {(allocated() - bytesBefore) / REPETITIONS, nanos / REPETITIONS};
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
