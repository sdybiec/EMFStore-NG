package com.vellum.ui.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The four rules of {@link OneReadAtATime}, driven rather than described.
 *
 * <p>This said <i>three</i> for as long as the class has had four — rule 4, the stale answer coming off at
 * once, arrived with the test below that drives it and the headline above it was not re-read. The same
 * half-updated claim ADR 0019's status line carried, in a javadoc rather than a record.
 *
 * <p>Deterministic because both hops are seams: {@link Held} queues the worker's body so a test decides when
 * a read lands, and {@link DirectUiExecutor} runs the render inline. No thread, no sleep, no display — which
 * is the point of this class living in this module rather than in the RCP kit, and is why rule 2 can be
 * asserted at all. A rule about what happens <em>during</em> a read needs a read it can hold open.
 */
class OneReadAtATimeTest {

    /** A worker that holds each read until a test lets it finish, so "in the air" is a state a test can be in. */
    private static final class Held implements OneReadAtATime.Worker {

        private final Deque<Runnable> waiting = new ArrayDeque<>();

        @Override
        public void run(Runnable read) {
            waiting.add(read);
        }

        boolean land() {
            Runnable next = waiting.poll();
            if (next == null) {
                return false;
            }
            next.run();
            return true;
        }

        int inTheAir() {
            return waiting.size();
        }
    }

    private final Held worker = new Held();
    private final List<String> asked = new ArrayList<>();
    private final List<String> rendered = new ArrayList<>();
    private boolean alive = true;

    private OneReadAtATime<String, String> reads() {
        return new OneReadAtATime<>(key -> {
            asked.add(key);
            return "answer for " + key;
        }, "nothing", worker, new DirectUiExecutor(), () -> alive);
    }

    @Test
    void readsOnceForAKeyAndNotAgainWhileItIsShowing() {
        OneReadAtATime<String, String> reads = reads();

        reads.wants("a", rendered::add);
        assertTrue(worker.land());
        assertEquals(List.of("a"), asked);
        assertEquals(List.of("answer for a"), rendered);

        // Rule 1: a driver repeating the same key costs nothing. This is the 10 Hz case.
        for (int tick = 0; tick < 10; tick++) {
            reads.wants("a", rendered::add);
        }
        assertEquals(List.of("a"), asked, "one read for one key, however often it is asked for");
        assertEquals(0, worker.inTheAir());
    }

    @Test
    void holdsOneReadInTheAirAndCoalescesEverythingBehindIt() {
        OneReadAtATime<String, String> reads = reads();

        reads.wants("a", rendered::add);
        assertTrue(reads.reading(), "the read is in the air");
        assertEquals(1, worker.inTheAir());
        assertEquals(List.of(), asked, "scheduled, and not yet run: in the air is before the question is asked");

        // RULE 2, and the reason this class exists rather than ViewRefresh. Four more keys arrive while the
        // first read is still running: superseding would start four more reads and throw three answers away.
        reads.wants("b", rendered::add);
        reads.wants("c", rendered::add);
        reads.wants("d", rendered::add);
        reads.wants("e", rendered::add);
        assertEquals(1, worker.inTheAir(), "still one, because the rest were remembered rather than started");

        assertTrue(worker.land());
        // "a" ran and landed, and nobody wants it any more, so it is not painted. Exactly ONE follow-up is
        // now scheduled, for the newest key: b and c were never asked and never will be.
        assertEquals(List.of("a"), asked);
        assertEquals(List.of(), rendered, "a's answer is not painted: it is not what is wanted");
        assertEquals(1, worker.inTheAir(), "one follow-up, not four");

        assertTrue(worker.land());
        assertEquals(List.of("a", "e"), asked, "b, c and d coalesced into e and cost nothing");
        assertEquals(List.of("answer for e"), rendered);
        assertEquals("e", reads.showingKey());
        assertFalse(reads.reading());
        assertEquals(0, worker.inTheAir());
    }

    @Test
    void takesAStaleAnswerOffAtOnceRatherThanWhenItsReplacementLands() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);
        assertTrue(worker.land());
        assertEquals(List.of("answer for a"), rendered);
        rendered.clear();

        // RULE 4, and the defect it is from: the embedder's lyrics pane held the PREVIOUS track's words while
        // the next track's read was in the air. The read for "b" has not landed -- it has not even run -- and
        // a's answer must already be off screen, because it is wrong rather than merely old.
        reads.wants("b", rendered::add);

        assertEquals(List.of("nothing"), rendered, "cleared at once, not when b lands");
        assertNull(reads.showingKey());
        assertEquals("nothing", reads.showing());
        assertTrue(reads.reading(), "and b's read is on its way");

        assertTrue(worker.land());
        assertEquals(List.of("nothing", "answer for b"), rendered);
    }

    @Test
    void andDoesNotClearWhenTheKeyHasNotChanged() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);
        assertTrue(worker.land());
        rendered.clear();

        // Rule 4 must not fire on rule 1's path, or a 10 Hz driver would blank the view ten times a second.
        for (int tick = 0; tick < 10; tick++) {
            reads.wants("a", rendered::add);
        }

        assertEquals(List.of(), rendered, "nothing rendered at all: the view already shows what is wanted");
        assertEquals("answer for a", reads.showing());
    }

    @Test
    void rendersNothingOnceTheViewHasGone() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);

        // RULE 3, and the second check is the one that matters: the read was scheduled while the view was
        // alive and lands after it has gone. Asking only before scheduling would render into nothing here.
        alive = false;
        assertTrue(worker.land());

        assertEquals(List.of(), rendered);
        assertNull(reads.showingKey());
    }

    @Test
    void andRefusesToStartOneForAViewThatHasAlreadyGone() {
        OneReadAtATime<String, String> reads = reads();
        alive = false;

        reads.wants("a", rendered::add);

        assertEquals(0, worker.inTheAir(), "nothing is scheduled for a view that is already gone");
        assertEquals(List.of(), asked);
    }

    @Test
    void aNullKeyEmptiesTheViewWithoutReadingAnything() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);
        assertTrue(worker.land());
        rendered.clear();

        reads.wants(null, rendered::add);

        assertEquals(List.of("nothing"), rendered, "the empty answer, not a read of null");
        assertEquals(List.of("a"), asked);
        assertNull(reads.showingKey());
        assertEquals("nothing", reads.showing());
    }

    /**
     * The same null key, asked <em>while a read is in the air</em> — and this is the edge that drawing the
     * state machine for ADR&nbsp;0020 found nobody had asserted.
     *
     * <h2>Why it is not the test above with one line moved</h2>
     * The sibling asks for null from the showing state, after the worker has landed, so rule 4 fires and the
     * empty answer is rendered on the spot. Here there is nothing on screen to clear, and the read already
     * running is for a key the caller has since withdrawn. Two different things have to happen: the answer is
     * <b>dropped rather than painted under a key nobody asked for</b>, and <b>no further read starts</b>,
     * because what is wanted now is nothing at all.
     *
     * <p>The first is the one worth a test. Rendering it anyway would put a stale answer on screen under a
     * withdrawn label, which is rule 4's failure arriving by the other door — and a caller that withdraws a
     * key is usually a view being torn down or a selection being cleared, so it is the door a real
     * application goes through.
     */
    @Test
    void aNullKeyArrivingMidReadDropsTheAnswerAndStartsNothing() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);
        assertEquals(1, worker.inTheAir(), "a's read is running");

        reads.wants(null, rendered::add);

        assertEquals(List.of(), rendered, "nothing is on screen to clear, so nothing is rendered yet");
        assertEquals(1, worker.inTheAir(), "and nothing was started behind it — null is not a key to read");

        assertTrue(worker.land(), "a's answer arrives, for a key nobody wants any more");

        assertEquals(List.of(), rendered, "and it is dropped, not painted under the withdrawn key");
        assertEquals(List.of("a"), asked, "the read already running still cost its round trip — unavoidable");
        assertNull(reads.showingKey());
        assertEquals("nothing", reads.showing());
        assertFalse(reads.reading(), "the machine settles: nothing showing, nothing in the air");
        assertEquals(0, worker.inTheAir());
    }

    @Test
    void aFailedReadEmptiesTheViewRatherThanLeavingAnotherKeysAnswerUnderIt() {
        OneReadAtATime<String, String> reads = new OneReadAtATime<>(key -> {
            asked.add(key);
            throw new IllegalStateException("the server is not there");
        }, "nothing", worker, new DirectUiExecutor(), () -> alive);

        reads.wants("a", rendered::add);
        assertTrue(worker.land());

        assertEquals(List.of("nothing"), rendered);
        assertEquals("a", reads.showingKey(), "the key is showing: the view is this key's, and it is empty");
    }

    @Test
    void showingIsCachedRatherThanReRead() {
        OneReadAtATime<String, String> reads = reads();
        reads.wants("a", rendered::add);
        assertTrue(worker.land());
        int readsSoFar = asked.size();

        for (int look = 0; look < 5; look++) {
            assertEquals("answer for a", reads.showing());
        }

        // The accessor runs on the loop. If it answered by calling `read` again it would be running the
        // worker's question on the thread that paints, which is the defect this class is about.
        assertEquals(readsSoFar, asked.size(), "showing() asked the read nothing");
    }
}
