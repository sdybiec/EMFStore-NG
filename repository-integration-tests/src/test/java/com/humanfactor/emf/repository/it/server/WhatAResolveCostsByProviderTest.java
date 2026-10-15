package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.BoundedSnapshotCache;
import com.humanfactor.emf.repository.server.persistence.CachingPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.LazySnapshotReads;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What one {@code resolve} costs, by provider</b> — the measurement that decides whether the snapshot cache
 * should forward {@code LazySnapshotReads}, and in which of two shapes.
 *
 * <h2>The question, and why it needed a measurement rather than a reading</h2>
 *
 * <p>{@code VersioningEngine.baseStateOf} reads a snapshot through the stored bytes when the provider implements
 * {@link LazySnapshotReads} (ADR 0017 phase 6) and materialises the whole project otherwise.
 * {@code CachingPersistenceProvider} does not implement it, the probe is against the outermost provider, and the
 * cache is on by default — so the default deployment materialises on every resolve, which
 * {@code WhichPathAResolveTakesTest} pins. The question is what to do about it, and the answer was not derivable:
 *
 * <ul>
 *   <li><b>Shape A</b> — forward the capability. The lazy read then runs, but
 *       {@code JdbcPersistenceProvider.lazySnapshotAt} is a fresh {@code SELECT data} whose {@code getBytes}
 *       materialises the whole BYTEA, and it is not cached. So A removes a materialisation and <em>adds a blob
 *       fetch per resolve</em>. Which is cheaper is a property of the store, not of the code.</li>
 *   <li><b>Shape B</b> — cache the blob so the lazy read is served from memory: neither cost. Bigger, and with a
 *       lifetime question (a project reading through a cached array outliving its eviction).</li>
 * </ul>
 *
 * <h2>The decision rule, stated before the numbers</h2>
 *
 * <p>Written down here so it cannot be fitted to what came out, which is the failure this benchmark would
 * otherwise invite: <b>if Shape A's added I/O costs less than the materialisation it removes, A is worth landing
 * as a stopgap while B is built. If it loses on this store, go straight to B.</b>
 *
 * <p><b>And the limit of that verdict, which is not small.</b> Every arm here runs H2 in-process, so the "I/O" is
 * a function call and a memory copy. A remote Postgres would move the whole snapshot across a socket on every
 * resolve, and nothing in this file would notice. So a verdict <em>for</em> A from this table is a verdict for A
 * <b>on an embedded store only</b> — which is Sonoteca's case and not a server deployment's. A verdict against A
 * here is the stronger result, because a cost that shows up even with the I/O made free is a real cost.
 *
 * <h2>What is measured</h2>
 *
 * <ul>
 *   <li><b>alloc/resolve</b> — {@code getThreadAllocatedBytes}, which counts what the thread asked for whether or
 *       not it survived: the right unit for garbage and deterministic where a heap sample is not.</li>
 *   <li><b>db bytes/resolve</b> — summed from every {@code ResultSet.getBytes} the arm performs, through a
 *       reflective proxy over the {@code DataSource}. This is the term Shape A trades for, so it is counted at
 *       the JDBC boundary rather than inferred from the blob size.</li>
 *   <li><b>ms/resolve</b> — wall clock, reported and never asserted on.</li>
 *   <li><b>path</b> — the {@code Project} implementation that came back, which is the anti-vacuity check: an arm
 *       that silently took the other path would produce a difference of zero and read as a finding.</li>
 * </ul>
 *
 * <p><b>The assertions are shapes, not thresholds</b>, following {@code WhatTheIndexPassAllocatesTest}: a byte
 * count is machine-specific and a threshold on one is a number pretending to be a claim. What is asserted is what
 * would hold on another machine — which path each arm takes, that the eager arms allocate more than the lazy
 * ones, and that the lazy arms are the only ones still reading blobs once the cache is warm.
 *
 * <h2>What it measured, and the verdict the rule above produces</h2>
 *
 * <p>Three runs on this project's build machine, per resolve, 30 commits at interval 25. Allocation and db bytes
 * are given as measured ranges; <b>allocation varied by under 0.5% across the three runs and db bytes not at all,
 * while wall time varied by up to 3x</b> — so the milliseconds are a range of one machine's noise and the
 * comparisons below rest on the ones that are not.
 *
 * <pre>
 *   231 elements         alloc/resolve     db bytes            ms
 *   raw-lazy           255,951-258,471       37,841   0.550-1.649
 *   cached (default)           153,783            0   0.038-0.059
 *   cached+A           132,095-133,021       35,615   0.378-0.704
 *   raw-eager          715,179-718,743       37,841   0.940-1.098
 *
 *   1,151 elements       alloc/resolve     db bytes            ms
 *   raw-lazy           446,247-448,132      181,782   1.230-2.056
 *   cached (default)   759,223-759,247            0   0.393-0.647
 *   cached+A           332,879-333,191      179,526   1.453-1.843
 *   raw-eager        2,994,703-2,996,455    181,782   1.743-2.306
 * </pre>
 *
 * <p><b>Shape A is the lowest-allocating arrangement and the slowest useful one, and the time gap does not
 * overlap between runs.</b> It allocates least at both sizes — it removes the materialisation and keeps the cache
 * for the replayed versions — and it takes <b>6 to 18 times</b> the default's time at 231 elements and <b>2 to 5
 * times</b> at 1,151. The rule above asked whether A's added I/O costs less than the materialisation it removes.
 * It does not, <em>and the I/O here is free</em>: H2 is in-process, so that gap is the blob fetch and the index
 * build with no socket and no disk in it. On a remote store it can only widen.
 *
 * <p><b>So: not Shape A. Shape B.</b> Caching the blob removes the one term that makes A slow — the fetch and
 * index A pays on every resolve and B would pay once per version — while keeping A's allocation win. The
 * measurement did not just rank them; it says what B has to do to be worth building.
 *
 * <h2>Re-measured after the decode became lazy (2026-10-15), and what moved</h2>
 *
 * <p>The table above decided a change that has since landed, so it is kept as the record of that decision
 * rather than refreshed in place. What invalidates part of it is a <em>later</em> change: a decode now reads
 * its snapshot through the blob (ADR 0017 §5.2), so an arm that takes the eager resolve path materialises from
 * a version that already holds its bytes. Three more runs, same machine, same shape:
 *
 * <pre>
 *   231 elements          alloc/resolve     db bytes            ms   was (alloc)
 *   raw-lazy            258,055-262,087       37,841   0.432-0.883   255,951-258,471
 *   cached, withheld     65,271- 65,303            0   0.036-0.045           153,783
 *   cached+A            132,031-132,183       35,615   0.279-0.386   132,095-133,021
 *   raw-eager           715,057-716,655       37,841   0.562-0.713   715,179-718,743
 *
 *   1,151 elements        alloc/resolve     db bytes            ms   was (alloc)
 *   raw-lazy            452,943-453,775      181,782   1.258-1.911   446,247-448,132
 *   cached, withheld             72,855            0   0.051-0.092           759,223
 *   cached+A            333,399-333,543      179,526   1.729-1.839   332,879-333,191
 *   raw-eager         2,997,703-2,998,567    181,782   1.756-2.218 2,994,703-2,996,455
 * </pre>
 *
 * <p><b>The three arms the change should not touch are unchanged to within 0.1%, and the one it should help
 * fell by 2.4x and 10.4x.</b> That pairing is worth more than either figure: {@code raw-eager} holds its
 * ground because its opt-out reaches the decode too, {@code raw-lazy} and {@code cached+A} because they were
 * already reading through bytes — and the cached arm stops materialising a project it had just decoded.
 *
 * <p><b>It also makes one of the two comparisons recorded below moot.</b> {@code cached > rawLazy} was false at
 * 231 elements and the reason was a confound; it is now false at <em>both</em> sizes and for a different reason
 * — the cached arm does not materialise at all. The paragraph stays because the lesson was about reading a
 * contaminated comparison, not about which way it pointed.
 *
 * <h2>A claim this javadoc made from one run, and the confound it fell into</h2>
 *
 * <p>After the first run this section said the lazy read "is not unconditionally cheaper than materialising" and
 * that <b>phase 6 is a pessimisation on small models</b>, because at 231 elements the bare lazy store allocated
 * more than the cached arm and appeared slower than the bare eager one. <b>Both halves were wrong, and wrong by
 * the exact confound this test's own guard comment warns about one screen below.</b>
 *
 * <ul>
 *   <li>The allocation comparison was {@code raw-lazy} against <em>cached</em> — two arms differing in where the
 *       base state comes from <b>and</b> where the replayed versions come from. Against the arm that isolates the
 *       question, {@code raw-eager}, the lazy read allocates <b>2.8x less at 231 elements and 6.7x less at
 *       1,151</b>. It is cheaper at both sizes, and ADR 0017's premise holds on small models too.</li>
 *   <li>The timing half came from a single run. Over three, {@code raw-lazy} at 231 elements spans 0.550-1.649 ms
 *       against {@code raw-eager}'s 0.940-1.098 — overlapping ranges, so there is no ordering there to report.</li>
 * </ul>
 *
 * <p>It is left recorded rather than quietly deleted because the mistake is the useful part: <b>the confound was
 * identified, written down as the reason a guard was dropped, and then walked into anyway, one paragraph later,
 * on the same two columns.</b> Knowing which comparison is contaminated does not stop you reading a table.
 *
 * <p>Opt-in: {@code mvn -q -pl repository-integration-tests test -Dtest=WhatAResolveCostsByProviderTest
 * -Dvellum.bench=true} ({@code -Dvellum.bench.large=true} adds the real dataset). Tunables:
 * {@code -Dvellum.bench.versions} (30), {@code -Dvellum.bench.snapshotInterval} (25).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class WhatAResolveCostsByProviderTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "resolve cost");
    private static final long WARM_UP_NANOS = 750_000_000L;
    private static int dbSeq;

    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versions = Integer.getInteger("vellum.bench.versions", 30);
    private final int interval = Integer.getInteger("vellum.bench.snapshotInterval", 25);

    @Test
    void whatOneResolveCostsOnEachProviderArrangement() throws Exception {
        // The head must be mid-interval, or `resolve` is a snapshot read with no replay and every arm is
        // measured on the one shape that flatters the eager path.
        assertTrue(versions % interval != 0,
                "the head would be a snapshot version (versions=" + versions + " interval=" + interval
                        + "), so no arm would replay. Choose versions not divisible by the interval.");

        List<GutenbergFixture> models = new ArrayList<>();
        models.add(GutenbergFixture.small(200));
        models.add(GutenbergFixture.small(1_000));
        if (includeLarge) {
            models.add(GutenbergFixture.real());
        }

        System.out.printf("%n==== what one resolve costs, by provider arrangement ====%n");
        System.out.printf("     %d commits at snapshot interval %d, head mid-interval%n%n", versions, interval);
        System.out.printf("  %-28s %-22s %13s %13s %10s  %s%n",
                "model", "arm", "alloc/resolve", "db B/resolve", "ms", "path");

        List<Run> runs = new ArrayList<>();
        for (GutenbergFixture fx : models) {
            for (Arm arm : Arm.values()) {
                Run run = measure(fx, arm);
                runs.add(run);
                System.out.printf("  %-28s %-22s %13s %13s %10.3f  %s%n",
                        fx.label() + " (" + fx.elementCount() + " el)", arm.label,
                        String.format("%,d", run.allocPerResolve), String.format("%,d", run.dbBytesPerResolve),
                        run.msPerResolve, run.path);
            }
            Run rawLazy = pick(runs, fx.label() + " (" + fx.elementCount() + " el)", Arm.RAW_LAZY);
            Run cached = pick(runs, fx.label() + " (" + fx.elementCount() + " el)", Arm.CACHED);
            Run cachedA = pick(runs, fx.label() + " (" + fx.elementCount() + " el)", Arm.CACHED_FORWARDING);
            System.out.printf("  %-28s %-22s Shape A vs default: %.2fx the allocation, %.1fx the time%n",
                    "", "",
                    cachedA.allocPerResolve / (double) cached.allocPerResolve,
                    cachedA.msPerResolve / cached.msPerResolve);
            System.out.printf("  %-28s %-22s bare lazy vs bare eager: %.2fx the allocation, %.1fx the time%n%n",
                    "", "",
                    rawLazy.allocPerResolve / (double) pick(runs, rawLazy.model, Arm.RAW_EAGER).allocPerResolve,
                    rawLazy.msPerResolve / pick(runs, rawLazy.model, Arm.RAW_EAGER).msPerResolve);
        }

        System.out.printf("  raw-lazy    = JdbcPersistenceProvider alone; the lazy read is on by default.%n");
        System.out.printf("  cached      = CachingPersistenceProvider over it, with LazySnapshotReads withheld%n");
        System.out.printf("                by this test's proxy: the arrangement that WAS the default until%n");
        System.out.printf("                2026-10-15, when the decorator began serving the lazy read itself.%n");
        System.out.printf("  cached+A    = Shape A: the capability forwarded past the cache to the store. The%n");
        System.out.printf("                forwarding lives in this test, not in production -- nothing shipped.%n");
        System.out.printf("  raw-eager   = the store's own withEagerSnapshotReads() opt-out, for the pre-phase-6%n");
        System.out.printf("                cost on the same machine.%n");
        System.out.printf("  db B        = bytes out of ResultSet.getBytes, counted at the JDBC boundary.%n");
        System.out.printf("  H2 IN PROCESS: the I/O Shape A adds is a memory copy here. A remote store would move%n");
        System.out.printf("  the whole snapshot per resolve and this table could not see it -- so a verdict FOR A%n");
        System.out.printf("  from these numbers is a verdict for an embedded store only.%n");

        guardTheShapes(runs);
    }

    /** What would still be true on another machine: which path, and two orderings that follow from it. */
    private void guardTheShapes(List<Run> runs) {
        for (Run run : runs) {
            String expected = run.arm.path.getSimpleName();
            assertEquals(expected, run.path,
                    "the " + run.arm.label + " arm did not take the path it is named after, so its row is a "
                            + "measurement of some other arrangement");
        }

        for (String model : runs.stream().map(r -> r.model).distinct().toList()) {
            Run rawLazy = pick(runs, model, Arm.RAW_LAZY);
            Run cached = pick(runs, model, Arm.CACHED);
            Run cachedA = pick(runs, model, Arm.CACHED_FORWARDING);
            Run rawEager = pick(runs, model, Arm.RAW_EAGER);

            // Same store, same path, one flag between them -- so this is the eager path's own cost against the
            // lazy path's, with nothing else moving. The measured margins are 2.8x and 6.7x.
            assertTrue(rawEager.allocPerResolve > rawLazy.allocPerResolve,
                    model + ": the store's own eager opt-out should cost what the eager path costs ("
                            + rawEager.allocPerResolve + " vs " + rawLazy.allocPerResolve + ")");

            // Categorical rather than a margin: once warm, the cached arm answers every version from memory and
            // pulls no blob at all, while any arm reaching the lazy read must fetch one per resolve. If this
            // fails the cache is not being hit and every row above describes something else.
            assertEquals(0, cached.dbBytesPerResolve,
                    model + ": the cached arm fetched blobs after warm-up, so it is not serving from memory");
            assertTrue(cachedA.dbBytesPerResolve > 0,
                    model + ": Shape A must fetch a blob per resolve -- that is the cost it trades for");
            assertTrue(rawLazy.dbBytesPerResolve > 0,
                    model + ": so must the bare lazy store");

            // TWO COMPARISONS ARE DELIBERATELY NOT ASSERTED, and the first was asserted and failed.
            //
            // `cached > rawLazy` -- "materialising allocates more than reading through bytes" -- is false at 231
            // elements: 153,783 against 259,695. It reads as a contradiction and is not one. Those two arms
            // differ in TWO ways, not one: where the base state comes from AND where the replayed versions come
            // from. The bare lazy store re-fetches and re-decodes every version after the snapshot on each
            // resolve; the cached arm has them in memory. So the comparison was never "lazy versus eager", and a
            // guard that reads as though it were would have encoded a confound as an invariant.
            //
            // `cachedA < cached` is the claim the change actually rests on, and it holds at both sizes -- but by
            // 14% at 231 elements against 2.3x at 1,151. A 14% margin is not a shape, it is this machine, so it
            // is reported in the table and left to the reader rather than asserted. The direction of its growth
            // with model size is the useful part and is what the two rows show.
        }
    }

    private static Run pick(List<Run> runs, String model, Arm arm) {
        return runs.stream().filter(r -> r.model.equals(model) && r.arm == arm).findFirst().orElseThrow();
    }

    /**
     * The four arrangements, whether each reaches the lazy snapshot read, and which {@code Project}
     * implementation it therefore produces.
     *
     * <p><b>Those last two stopped being the same question on 2026-10-15</b>, and the second is now recorded
     * per arm rather than derived from the first. A decode reads its snapshot through the blob as well
     * (ADR 0017 §5.2), so an arm that takes the <em>eager resolve path</em> — one that never calls
     * {@code lazySnapshotAt} — still gets a {@code BlobBackedProject} back, because what it materialises from
     * is a version that holds its bytes. The one arm that still produces a graph is {@code raw-eager}, whose
     * {@code withEagerSnapshotReads()} opt-out reaches both read paths by design.
     */
    private enum Arm {
        RAW_LAZY("raw-lazy", true, BlobBackedProject.class),
        CACHED("cached, capability withheld", false, BlobBackedProject.class),
        CACHED_FORWARDING("cached+A", true, BlobBackedProject.class),
        RAW_EAGER("raw-eager", false, InMemoryProject.class);

        private final String label;
        private final boolean lazy;
        private final Class<?> path;

        Arm(String label, boolean lazy, Class<?> path) {
            this.label = label;
            this.lazy = lazy;
            this.path = path;
        }
    }

    private record Run(String model, Arm arm, long allocPerResolve, long dbBytesPerResolve, double msPerResolve,
                       String path) {
    }

    private Run measure(GutenbergFixture fx, Arm arm) {
        AtomicLong dbBytes = new AtomicLong();
        DataSource counted = counting(freshDatabase(), dbBytes);
        JdbcPersistenceProvider jdbc = arm == Arm.RAW_EAGER
                ? new JdbcPersistenceProvider(counted).withEagerSnapshotReads()
                : new JdbcPersistenceProvider(counted);

        PersistenceProvider provider = switch (arm) {
            case CACHED -> wrapped(new CachingPersistenceProvider(jdbc, new BoundedSnapshotCache(cacheBudget())),
                    null);
            case CACHED_FORWARDING -> wrapped(
                    new CachingPersistenceProvider(jdbc, new BoundedSnapshotCache(cacheBudget())), jdbc);
            default -> wrapped(jdbc, jdbc);
        };

        VersioningEngine engine = new VersioningEngine(provider, interval);
        RepositoryService service = new RepositoryService(engine);
        String project = "rc-" + arm.name().toLowerCase() + "-" + System.nanoTime();

        VersionId head = engine.share(project, fx.copy(), LOG).id();
        for (int v = 0; v < versions; v++) {
            head = service.commit(project, Branch.DEFAULT, head, edits(fx, v), LOG, null, null).id();
        }

        // Warmed by elapsed time rather than a count, for the reason CommitPathDigestBenchmarkTest records: a
        // fixed count warms a small model for tens of milliseconds, and the first row then reports the same code
        // over less data as slower. The cache is also warm by the end of this, which the db-bytes column needs.
        long warmUntil = System.nanoTime() + WARM_UP_NANOS;
        int warmed = 0;
        Project last = null;
        while (System.nanoTime() < warmUntil || warmed < 5) {
            last = engine.resolve(project, head);
            warmed++;
        }
        String path = last.getClass().getSimpleName();

        int reps = fx.elementCount() > 20_000 ? 5 : 25;
        dbBytes.set(0);
        long bytesBefore = allocatedBytes();
        long t0 = System.nanoTime();
        for (int i = 0; i < reps; i++) {
            engine.resolve(project, head);
        }
        double ms = (System.nanoTime() - t0) / 1e6 / reps;
        long alloc = (allocatedBytes() - bytesBefore) / reps;

        return new Run(fx.label() + " (" + fx.elementCount() + " el)", arm, alloc, dbBytes.get() / reps, ms, path);
    }

    private long cacheBudget() {
        return 256L * 1024 * 1024;
    }

    /**
     * <b>One wrapper, applied to every arm, so the harness's own cost cancels.</b>
     *
     * <p>Shape A is built here rather than in production: {@code lazy} is answered from the store underneath the
     * cache, which is exactly what {@code CachingPersistenceProvider} would do if it implemented
     * {@link LazySnapshotReads}. Passing {@code null} withholds the capability, which is today's behaviour.
     *
     * <p><b>Every arm is wrapped, including the ones that need no forwarding</b> — and that is the point rather
     * than tidiness. A reflective proxy costs an argument array and an {@code invoke} per call; applied to one
     * arm it would be a bias in favour of the other three, on the exact comparison this benchmark exists to
     * decide. Applied to all four it is a constant that cancels in every difference below. It is a dynamic proxy
     * and not a written-out delegate because {@code PersistenceProvider} has two dozen methods, a third of them
     * defaults: a hand-written harness would inherit a default where the real decorator delegates, and measure a
     * provider nobody ships. Here each call lands on the target, where its own default resolves.
     */
    private static PersistenceProvider wrapped(PersistenceProvider target, LazySnapshotReads lazy) {
        Class<?>[] faces = lazy == null
                ? new Class<?>[] {PersistenceProvider.class}
                : new Class<?>[] {PersistenceProvider.class, LazySnapshotReads.class};
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(), faces, (p, method, args) -> {
                    Object receiver = "lazySnapshotAt".equals(method.getName()) ? lazy : target;
                    try {
                        return method.invoke(receiver, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    private ChangePackage edits(GutenbergFixture fx, int seed) {
        ProjectSpace space = new ProjectSpace("bench", fx.copy(), VersionId.of("base"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        fx.applyEdits(recorder, 8, seed);
        return new ChangePackage(new ArrayList<>(space.pendingOperations()), LOG);
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:resolve-cost-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    /**
     * Counts every byte the arm pulls out of a {@code ResultSet} as a blob, at the JDBC boundary.
     *
     * <p>Reflective rather than a hand-written set of delegating classes, because the chain the provider walks is
     * {@code DataSource → Connection → PreparedStatement → ResultSet} and only the last method on it matters.
     * {@code rs.getBytes} is where a BYTEA becomes a Java array, so it is the one place the cost Shape A trades
     * for is visible as a number rather than as an inference from the blob's size.
     */
    private static DataSource counting(DataSource real, AtomicLong bytes) {
        return (DataSource) proxy(real, DataSource.class, bytes);
    }

    private static Object proxy(Object target, Class<?> iface, AtomicLong bytes) {
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, (p, method, args) -> {
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            if ("getBytes".equals(method.getName()) && result instanceof byte[]) {
                bytes.addAndGet(((byte[]) result).length);
            }
            // PreparedStatement before Statement: the former extends the latter, and proxying it as a Statement
            // would hide setString from the caller.
            if (result instanceof Connection) {
                return proxy(result, Connection.class, bytes);
            }
            if (result instanceof PreparedStatement) {
                return proxy(result, PreparedStatement.class, bytes);
            }
            if (result instanceof Statement) {
                return proxy(result, Statement.class, bytes);
            }
            if (result instanceof ResultSet) {
                return proxy(result, ResultSet.class, bytes);
            }
            return result;
        });
    }

    /** What this thread asked for, survived or not — the right unit for garbage. */
    private static long allocatedBytes() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        return threads.getThreadAllocatedBytes(Thread.currentThread().getId());
    }
}
