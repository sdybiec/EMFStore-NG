package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.command.AbstractCommand;
import org.eclipse.emf.common.command.Command;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link VellumCommandStack#logError} — dropping EMF's stderr trace for a failed command <b>without</b> dropping
 * the failure announcement.
 *
 * <h2>The noise this is about</h2>
 * {@code BasicCommandStack.handleError} does nothing but log, and standalone that log is a stack trace on
 * {@code System.err}: {@code EMFPlugin.log} asks {@code getPluginLogger()} for a logger, finds none outside OSGi,
 * and calls {@code printStackTrace(System.err)}. The logger comes from the OSGi plugin instance, and
 * {@code CommonPlugin.INSTANCE} is a static singleton this code does not own, so there is nothing to install.
 *
 * <p>A command the model refuses is an <em>ordinary</em> outcome here — the stack announces it, an observer records
 * it, the user is told. Printing it as an unhandled-looking trace puts a normal event in the channel kept for
 * abnormal ones, where it buries them.
 *
 * <h2>Why both polarities, and in this order</h2>
 * {@link #theDefaultStackWritesEmfsTraceToStderr()} is the positive control and it is not a formality: without it,
 * {@link #anOverridingSubclassSilencesTheTraceAndKeepsTheAnnouncement()} passes just as well against a stack that
 * never wrote to stderr in the first place, a superclass that stopped logging, or a capture harness that is not
 * capturing. It asserts the noise is real and that this pair can fail.
 */
class CommandFailureLoggingSeamTest {

    /** A command that runs and then throws — the shape that reaches {@code handleError}. */
    private static AbstractCommand doomed(String label, RuntimeException failure) {
        return new AbstractCommand(label) {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                throw failure;
            }

            @Override
            public void redo() {
                throw failure;
            }
        };
    }

    /** Runs {@code body} with {@code System.err} captured, and returns what it wrote. */
    private static String stderrDuring(Runnable body) {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setErr(original);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    /** Records what it was told, so the announcement can be asserted independently of the logging. */
    private static final class Recording implements CommandObserver {
        final List<String> seen = new ArrayList<>();
        final List<Exception> failures = new ArrayList<>();

        @Override
        public void commandFailed(Command command, Kind kind, Exception failure) {
            seen.add("failed " + command.getLabel());
            failures.add(failure);
        }
    }

    /**
     * The positive control: unmodified, the stack really does print EMF's trace to stderr.
     *
     * <p>If this ever stops being true the pair below stops meaning anything, so it fails here rather than passing
     * quietly there.
     */
    @Test
    void theDefaultStackWritesEmfsTraceToStderr() {
        VellumCommandStack stack = new VellumCommandStack();
        Recording observer = new Recording();
        stack.addCommandObserver(observer);

        String err = stderrDuring(() ->
                stack.execute(doomed("Refused", new IllegalStateException("the model said no"))));

        assertFalse(err.isEmpty(), "EMF logs a failed command to stderr standalone; nothing was captured");
        assertTrue(err.contains("the model said no"),
                "the captured text is the failure's own trace, not something else: " + err);
        assertEquals(List.of("failed Refused"), observer.seen, "and the announcement happens either way");
    }

    /**
     * The claim: a subclass that overrides {@code logError} writes nothing, and still hears the failure.
     *
     * <p>Asserted together on one run, because they are the two halves of the same requirement — a stack that went
     * quiet by suppressing the whole of {@code handleError} would pass the silence half and fail the user.
     */
    @Test
    void anOverridingSubclassSilencesTheTraceAndKeepsTheAnnouncement() {
        List<Exception> routed = new ArrayList<>();
        VellumCommandStack quiet = new VellumCommandStack() {
            @Override
            protected void logError(Exception exception) {
                routed.add(exception); // the host's own logging would go here
            }
        };
        Recording observer = new Recording();
        quiet.addCommandObserver(observer);
        IllegalStateException refusal = new IllegalStateException("the model said no");

        String err = stderrDuring(() -> quiet.execute(doomed("Refused", refusal)));

        assertEquals("", err, "the override is the only thing between the failure and stderr: " + err);
        assertEquals(List.of("failed Refused"), observer.seen, "the announcement must survive the silence");
        assertSame(refusal, observer.failures.get(0), "and it carries the exception EMF swallowed");
        assertEquals(1, routed.size(), "the seam is reached exactly once per failure");
        assertSame(refusal, routed.get(0), "and it is handed the same exception, unwrapped");
    }

    /**
     * The seam is on the failure path only: a command that succeeds never reaches it.
     *
     * <p>Without this, a {@code logError} called on every command would satisfy the test above and quietly make
     * every host's log a command journal.
     */
    @Test
    void aSucceedingCommandNeverReachesTheSeam() {
        List<Exception> routed = new ArrayList<>();
        VellumCommandStack quiet = new VellumCommandStack() {
            @Override
            protected void logError(Exception exception) {
                routed.add(exception);
            }
        };

        String err = stderrDuring(() -> quiet.execute(new AbstractCommand("Fine") {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                // nothing to do; succeeding is the point
            }

            @Override
            public void redo() {
                // as above
            }
        }));

        assertEquals(List.of(), routed, "the seam belongs to handleError, not to execute");
        assertEquals("", err, "and a successful command is silent with or without the override");
    }
}
