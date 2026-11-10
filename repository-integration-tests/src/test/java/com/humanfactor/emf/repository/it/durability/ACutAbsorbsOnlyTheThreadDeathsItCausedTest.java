package com.humanfactor.emf.repository.it.durability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * <b>{@link PowerCutFileSystem} swallows the background thread deaths it caused, and nothing else.</b>
 *
 * <h2>Why the apparatus is tested rather than the symptom</h2>
 * The symptom is a race: H2's LOB cleaner has to be mid-task at the moment a cut lands for its thread to die,
 * so the stack trace appears in some runs and not others — a full reactor run on this commit printed it zero
 * times while the report that prompted the fix showed three. **A test that waited for the race would be a
 * test that passes for the wrong reason most of the time**, which is worse than no test: it would report the
 * handler working on runs where the handler was never reached.
 *
 * <p>So the thread death is synthesised instead. What is asserted is the thing that can actually be got wrong
 * — <em>which</em> failures are absorbed — and the negative case is the one that matters, because a handler
 * that swallows everything turns every future background defect in these three durability tests into silence.
 *
 * <p>No stderr capture: the delegation case is asserted by installing a recording handler <b>before</b>
 * {@code install()} and watching what reaches it. That is stronger than reading {@code System.err} and it
 * also pins the save/restore, which is the other thing a global handler can get wrong.
 */
class ACutAbsorbsOnlyTheThreadDeathsItCausedTest {

    /** A handler that records rather than prints, standing in for whatever was installed before. */
    private static final class Recorded implements Thread.UncaughtExceptionHandler {

        private final List<String> seen = new ArrayList<>();

        @Override
        public void uncaughtException(Thread thread, Throwable failure) {
            seen.add(failure.getClass().getSimpleName());
        }
    }

    private final Recorded before = new Recorded();
    private Thread.UncaughtExceptionHandler originalDefault;

    @AfterEach
    void putTheHandlerBack() {
        PowerCutFileSystem.uninstall();
        Thread.setDefaultUncaughtExceptionHandler(originalDefault);
    }

    /** Kills a thread with {@code failure} and waits for it, so the handler has certainly run. */
    private static void aThreadDiesOf(Throwable failure) throws InterruptedException {
        Thread dying = new Thread(() -> {
            throw failure instanceof RuntimeException thrown ? thrown : new RuntimeException(failure);
        }, "a-background-thread");
        dying.start();
        dying.join();
    }

    @Test
    void aDeadChannelOfOursIsAbsorbedAndAnythingElseReachesTheHandlerThatWasThereBefore()
            throws InterruptedException {
        originalDefault = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(before);

        PowerCutFileSystem.install();
        assertEquals(0, PowerCutFileSystem.absorbedBackgroundFailures(), "install clears the count");

        // The real shape: H2 wraps our ClosedChannelException two deep before its thread dies.
        aThreadDiesOf(new IllegalStateException("Map tempLobMap(7) is closed",
                new RuntimeException("Writing to PowerCutFileChannel failed", new ClosedChannelException())));

        assertEquals(1, PowerCutFileSystem.absorbedBackgroundFailures(),
                "a thread death caused by a cut this harness fired is absorbed and counted");
        assertEquals(List.of(), before.seen,
                "and it does not reach the handler that was installed before — that is the noise being removed");

        // A failure this harness did not cause must stay exactly as loud as it was.
        aThreadDiesOf(new IllegalStateException("a real defect, nothing to do with a cut"));

        assertEquals(1, PowerCutFileSystem.absorbedBackgroundFailures(),
                "an unrelated thread death is not absorbed, so the count does not move");
        assertEquals(List.of("IllegalStateException"), before.seen,
                "it is delegated to the previous handler instead. A handler that swallowed this would turn "
                        + "every future background defect in these durability tests into silence, which is the "
                        + "failure this assertion exists for");
    }

    @Test
    void uninstallPutsThePreviousHandlerBack() {
        originalDefault = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(before);

        PowerCutFileSystem.install();
        assertTrue(Thread.getDefaultUncaughtExceptionHandler() != before,
                "while installed, the harness's own handler is in place");

        PowerCutFileSystem.uninstall();

        assertSame(before, Thread.getDefaultUncaughtExceptionHandler(),
                "uninstall restores exactly what was there before, so a test that runs after one of these "
                        + "does not inherit the absorbing handler");
    }
}
