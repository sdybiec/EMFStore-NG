package com.humanfactor.emf.repository.clientkit.host;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.vellum.ui.host.OneReadAtATime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * <b>The compatibility claim the two deprecated names in this package are entirely made of.</b>
 *
 * <h2>Why a test and not a comment</h2>
 * {@code UiExecutor} and {@code DirectUiExecutor} were in release 0.2.2 and moved to
 * {@code com.vellum.ui.host} in 0.2.3 (ADR&nbsp;0020 step 6), because an embedder's architecture rule permitted
 * the name {@code com.humanfactor.emf.repository..} in exactly the two of their packages that own persistence —
 * so a toolkit-free, SDK-free seam was unadoptable for where it was declared. Java has no type aliasing, so the
 * old names cannot re-export the new ones. What they do instead is stated in three javadocs and asserted
 * nowhere, and it is the kind of claim a tidying commit retracts without meaning to: make the old interface
 * stand alone rather than extend, and every sentence about it stays true-looking while every external
 * implementor stops being assignable.
 *
 * <p>So the shapes are pinned here. {@link AnAdoptersExecutor} is the only thing in this file doing real work:
 * it is a class written against the <em>old</em> name, which is what an adopter on 0.2.2 has, and every
 * assertion below is about what this project's current code will still accept from it.
 *
 * <h2>What this cannot say, and it is the larger half</h2>
 * This compiles the old and the new name in <b>one compilation unit against one reactor</b>. An adopter's
 * situation is a separate build resolving the old type out of a published jar, and no test in this repository
 * reproduces that. What is checked here is the part that is this project's to get wrong — the type relation and
 * the forwarding — and not that a consumer's toolchain is happy.
 *
 * <p>And the break the sub-interface does <b>not</b> repair cannot be written as a test at all, because it is a
 * compile error by construction: an external API whose own parameter is typed to
 * {@code clientkit.host.UiExecutor} cannot be handed an instance that implements only
 * {@code com.vellum.ui.host.UiExecutor}. The break is real, one-directional and narrow, and the only honest
 * place to say so is prose.
 */
class TheDeprecatedUiExecutorNamesAreStillTheSameSeamTest {

    /**
     * A class written against the old name, standing in for every external implementor on 0.2.2.
     *
     * <p>It records which method was entered, so the assertions below are about <em>this</em> body running and
     * not merely about an assignment compiling.
     */
    @SuppressWarnings("deprecation") // the whole subject: an adopter implements the deprecated name
    private static final class AnAdoptersExecutor implements UiExecutor {

        private final List<String> entered = new ArrayList<>();

        @Override
        public void async(Runnable task) {
            entered.add("async");
            task.run();
        }

        @Override
        public <T> T sync(Supplier<T> task) {
            entered.add("sync");
            return task.get();
        }
    }

    /** A new API: its parameter is typed to the moved seam, which is where the compatibility question bites. */
    private static int throughTheMovedSeam(com.vellum.ui.host.UiExecutor ui) {
        return ui.sync(() -> 7);
    }

    @Test
    void anImplementationOfTheOldNameStillReachesAnApiTypedToTheNewOne() {
        AnAdoptersExecutor adopter = new AnAdoptersExecutor();

        assertEquals(7, throughTheMovedSeam(adopter),
                "an adopter's executor, written against the deprecated name, must still be usable where the "
                        + "moved seam is asked for — that is the only thing the sub-interface buys");
        assertEquals(List.of("sync"), adopter.entered,
                "and the work must have gone through the adopter's own method, not round it");
    }

    /**
     * The case the move was made <em>for</em>: {@code OneReadAtATime} is the class the embedder could not reach,
     * it takes the seam as a constructor parameter, and it is now declared in the new package. An adopter
     * holding an old-typed executor has to be able to construct it.
     */
    @Test
    void theStateMachineTheMoveWasForTakesAnOldTypedExecutor() {
        AnAdoptersExecutor adopter = new AnAdoptersExecutor();
        OneReadAtATime<String, String> reads = new OneReadAtATime<>(
                key -> key + "!", "", Runnable::run, adopter, () -> true);

        List<String> painted = new ArrayList<>();
        reads.wants("a", painted::add);

        assertEquals(List.of("a!"), painted, "the read must have landed and been rendered");
        assertEquals(List.of("async"), adopter.entered,
                "and it must have been handed back through the adopter's loop, which is the hop this seam is");
    }

    /**
     * The old {@code DirectUiExecutor} forwards rather than re-implementing, so this asserts the forwarding is
     * live — that the name still means run-inline, and still satisfies the moved seam.
     */
    @Test
    @SuppressWarnings("deprecation") // likewise: the deprecated name is the subject
    void theOldDirectUiExecutorIsStillTheRunInlineBinding() {
        DirectUiExecutor direct = new DirectUiExecutor();
        List<Thread> ranOn = new ArrayList<>();

        direct.async(() -> ranOn.add(Thread.currentThread()));

        assertEquals(List.of(Thread.currentThread()), ranOn,
                "run-inline means the calling thread, which is the entire contract of this binding");
        assertEquals("x", direct.sync(() -> "x"), "and sync returns what the task returned");
        assertEquals(7, throughTheMovedSeam(direct),
                "and the old concrete class is still accepted where the moved seam is asked for");
    }
}
