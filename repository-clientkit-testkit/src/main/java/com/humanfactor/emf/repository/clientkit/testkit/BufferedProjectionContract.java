package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The <b>scheduling</b> contract for option F of {@code docs/published/where-the-cache-goes.html} — keep serving
 * the finished value while the next one derives in the background.
 *
 * <p>{@link ProjectionCacheContract} covers the derivation: after a cache settles, it must equal a fresh
 * derivation. That is necessary and nowhere near sufficient for F, because <b>everything F is worth happens
 * before it settles.</b> A cache that blocks the reader for a full rebuild on every advance passes the
 * derivation contract completely — it is simply option C — and no assertion there can tell the two apart. This
 * contract is the part that can.
 *
 * <h2>Why this is published rather than kept as a unit test</h2>
 *
 * <p>The option page carries a Guava sketch as an alternative way to build F, and the sketch, transcribed
 * literally, <b>does not build F</b>. It keys a {@code LoadingCache} by {@code VersionId} and relies on
 * {@code refreshAfterWrite}; but a version advance produces a <em>new key</em>, and a new key is a cache miss,
 * so the reader blocks on {@code load} for the whole derivation. Measured at a 300 ms derivation, the read after
 * an advance blocked 300 ms — the guarantee F exists for, absent, in code presented as "this IS the double
 * buffering". {@code refreshAfterWrite} only refreshes a key that already exists and is accessed again, which
 * means a single-key cache, not a version-keyed one.
 *
 * <p>Nothing in the repository could have caught that, because the assertions that would have — the ones below —
 * lived in a package-private unit test of one class. An adopter building F on Guava, or on Caffeine, or by hand,
 * had the seam and the derivation contract and no way to ask the question that matters: <em>did I build F, or
 * did I build C without noticing?</em> Extending this class answers it.
 *
 * <h2>What an implementation must supply</h2>
 *
 * <p>Construction, a bounded wait for the background work to land, and three counters. The counters are not
 * incidental instrumentation: {@link Counters#coalesced()} is the only number that says whether the staleness
 * bound is doing anything, and {@link Counters#failed()} is the only signal a permanently failing deriver gives
 * — it goes on serving its last good value and simply stops moving.
 *
 * <p>Every assertion here is a count, a value, or a bounded wait on a condition. Nothing sleeps for a duration
 * and nothing asserts that something did <em>not</em> happen within a window, which is the flaky shape.
 *
 * <p>The derived value is fixed as a {@code String} — one element's {@code name} attribute — deliberately. These
 * cases are about <em>which</em> value is served and when, so a contract generic in the value type would buy
 * nothing and cost every implementer a type parameter and an equality hook.
 */
public abstract class BufferedProjectionContract {

    /** Long enough for a loaded CI machine, short enough that a genuine hang still fails the build. */
    protected static final Duration PATIENCE = Duration.ofSeconds(10);

    /** A window no test will wait out, for the cases that assert what happens while a refresh is still pending. */
    private static final Duration NEVER_FIRES = Duration.ofMinutes(10);

    private static final ModelElementId E0 = ModelElementId.fromString("e0");

    private final List<ProjectionCache<String>> opened = new ArrayList<>();

    // ---- what an implementation must supply ---------------------------------------------------------------------

    /**
     * A fresh buffered cache over {@code replica}, already holding a derivation at {@code initialVersion}, that
     * refreshes at most once per {@code staleness} and derives <b>off the calling thread</b>.
     *
     * <p>{@code staleness} debounces the <b>version advance</b>, not access and not a clock: an advance arms a
     * rebuild for {@code staleness} from now, further advances inside that window fold into the same rebuild
     * rather than extending it, and an idle projection derives never.
     */
    protected abstract ProjectionCache<String> bufferedCacheOver(
            Project replica, Function<Project, String> deriver, Duration staleness, VersionId initialVersion);

    /** Blocks until no refresh is pending, or {@code patience} elapses. Must wait on a condition, never sleep. */
    protected abstract boolean awaitSettled(ProjectionCache<String> cache, Duration patience)
            throws InterruptedException;

    /** The cache's running totals. */
    protected abstract Counters counters(ProjectionCache<String> cache);

    /** Releases whatever the cache holds — a scheduler thread, usually. Called for every cache the contract opens. */
    protected void close(ProjectionCache<String> cache) {
        if (cache instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                throw new IllegalStateException("closing the cache under test failed", e);
            }
        }
    }

    /**
     * @param refreshes derivations that completed and published
     * @param coalesced advances that folded into an already-armed rebuild instead of arming their own
     * @param failed    derivations that threw on the background path
     */
    public record Counters(long refreshes, long coalesced, long failed) { }

    // ---- the contract -------------------------------------------------------------------------------------------

    @Test
    void itAnswersImmediatelyFromTheVersionItWasBuiltAt() {
        Fixture f = fixture(NEVER_FIRES);
        assertEquals("v1-value", f.cache.projection());
        assertEquals(VersionId.of("v1"), f.cache.version());
    }

    /**
     * <b>The property the whole option exists for</b>, and the one {@link ProjectionCacheContract} deliberately
     * does not assert: an advance does not change what readers see.
     *
     * <p>This is the case the published Guava sketch fails, and it fails it <em>without any timing</em>. A
     * version-keyed {@code LoadingCache} treats the advance as a miss, so the read returns the <b>new</b> value —
     * having blocked to build it. The assertion is a positive one about the old value still being served, not a
     * negative one about the new value being absent within some window, so there is no race to lose.
     */
    @Test
    void anAdvanceDoesNotChangeWhatReadersSee() {
        Fixture f = fixture(NEVER_FIRES);

        f.advance("v2");

        assertEquals("v1-value", f.cache.projection(),
                "readers must keep the finished value while the next one is pending — a cache that returns the "
                        + "new value here derived it on the reader's thread, which is option C, not option F");
        assertEquals(VersionId.of("v1"), f.cache.version(), "and the stamp must say which version that is");
        assertNotEquals(VersionId.of("v2"), f.cache.version(), "the replica is ahead of the projection, visibly");
    }

    @Test
    void theRefreshPublishesTheNewValueAndTheStampMovesWithIt() throws Exception {
        Fixture f = fixture(Duration.ZERO);

        f.advance("v2");
        assertTrue(awaitSettled(f.cache, PATIENCE), "the refresh must complete");

        assertEquals("v2-value", f.cache.projection());
        assertEquals(VersionId.of("v2"), f.cache.version());
        assertEquals(1, counters(f.cache).refreshes(), "exactly one derivation for one advance");
    }

    /**
     * The staleness bound's reason for existing: <b>ten commits in a burst cost one derivation.</b> Asserted as a
     * count, not a duration — the window is long enough that all ten land inside it, so "nine coalesced" is exact.
     *
     * <p>An implementation that debounces on <em>access</em> rather than on the advance cannot satisfy this: with
     * no reader touching it, nothing has happened for it to count.
     */
    @Test
    void advancesInsideTheWindowFoldIntoOneRebuild() {
        Fixture f = fixture(NEVER_FIRES);

        for (int i = 2; i <= 11; i++) {
            f.advance("v" + i);
        }

        Counters counters = counters(f.cache);
        assertEquals(9, counters.coalesced(),
                "the first advance armed the rebuild; the other nine must fold into it and cost nothing");
        assertEquals(0, counters.refreshes(), "and none of them may derive anything on the applier's thread");
    }

    /**
     * A derivation that finishes to find the replica has moved again must go round once more rather than sit on a
     * value it already knows is behind. Without this, a commit landing <em>during</em> a rebuild stays invisible
     * until some later commit happens to arm another one — unbounded staleness, reached silently.
     */
    @Test
    void aRefreshThatFinishesBehindArmsItselfAgain() throws Exception {
        AtomicInteger derivations = new AtomicInteger();
        CountDownLatch firstRefreshStarted = new CountDownLatch(1);
        CountDownLatch replicaMovedAgain = new CountDownLatch(1);

        Fixture f = fixture(Duration.ZERO, model -> {
            if (derivations.incrementAndGet() == 2) {          // 1 is the construction-time derivation
                firstRefreshStarted.countDown();
                await(replicaMovedAgain);
            }
            return name(model);
        });

        f.advance("v2");
        assertTrue(firstRefreshStarted.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS),
                "the refresh must have started on a background thread — if it did not, the deriver ran on the "
                        + "advancing thread and this implementation is not buffering at all");

        f.advance("v3");                                        // lands while the v2 derivation is still running
        replicaMovedAgain.countDown();

        assertTrue(awaitSettled(f.cache, PATIENCE), "it must re-arm and catch up on its own");
        assertEquals("v3-value", f.cache.projection());
        assertEquals(VersionId.of("v3"), f.cache.version());
    }

    /**
     * A derivation that fails in the background must be neither swallowed nor fatal: it is counted, the last good
     * value goes on serving, and the retry heals a transient failure.
     *
     * <p>The counter is the point. Because the retry is silent and the stale value looks entirely normal, a
     * <em>permanently</em> failing deriver presents as a projection that simply stops moving — and this number is
     * the only thing anywhere that says why.
     */
    @Test
    void aFailedBackgroundRefreshIsCountedAndThenRetried() throws Exception {
        AtomicInteger derivations = new AtomicInteger();
        Fixture f = fixture(Duration.ZERO, model -> {
            if (derivations.incrementAndGet() == 2) {          // 1 is the construction-time derivation
                throw new IllegalStateException("derivation failed");
            }
            return name(model);
        });

        f.advance("v2");
        assertTrue(awaitSettled(f.cache, PATIENCE), "a failed refresh must still settle, not hang");

        assertEquals(1, counters(f.cache).failed(), "the failure must be counted, not swallowed");
        assertEquals("v2-value", f.cache.projection(), "and the retry must catch up");
        assertEquals(VersionId.of("v2"), f.cache.version());
    }

    // ---- the fixture --------------------------------------------------------------------------------------------

    @AfterEach
    void closeEverythingThisContractOpened() {
        for (ProjectionCache<String> cache : opened) {
            close(cache);
        }
        opened.clear();
    }

    private Fixture fixture(Duration staleness) {
        return fixture(staleness, BufferedProjectionContract::name);
    }

    private Fixture fixture(Duration staleness, Function<Project, String> deriver) {
        InMemoryProject replica = new InMemoryProject();
        InMemoryModelElement element = new InMemoryModelElement(E0, "Entry");
        element.setAttribute("name", "v1-value");
        replica.addElement(element);

        ProjectionCache<String> cache = bufferedCacheOver(replica, deriver, staleness, VersionId.of("v1"));
        opened.add(cache);
        return new Fixture(replica, cache);
    }

    /** The derived value: one attribute, so a test can name exactly what it expects to be served. */
    private static String name(Project model) {
        return (String) model.element(E0).getAttribute("name");
    }

    /**
     * Keeps the replica and the cache in the order the seam specifies — <b>apply the span first, then notify</b>.
     * A fixture that notified first would be testing the wrong contract.
     */
    private final class Fixture {
        private final InMemoryProject replica;
        private final ProjectionCache<String> cache;
        private String current = "v1-value";

        Fixture(InMemoryProject replica, ProjectionCache<String> cache) {
            this.replica = replica;
            this.cache = cache;
        }

        /** Renames the element to {@code <version>-value} and advances the cache to {@code version}. */
        void advance(String version) {
            String next = version + "-value";
            List<AbstractOperation> span = List.of(new AttributeOperation(E0, "name", current, next));
            for (AbstractOperation op : span) {
                op.apply(replica);
            }
            current = next;
            cache.onAdvanced(VersionId.of(version), span);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(PATIENCE.toMillis(), TimeUnit.MILLISECONDS)) {
                fail("timed out waiting for the test to release the deriver");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail("interrupted while holding the deriver");
        }
    }
}
