package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.command.Command;

/**
 * What a {@link NestingAwareCommandStack} announces as commands run, for anything that needs to bracket them.
 *
 * <h2>Why this exists next to CommandStackListener</h2>
 * EMF's own {@code CommandStackListener} has one event, fired after the stack has already changed. That is enough to
 * see that <em>something</em> happened and not enough to bracket it: there is no start, no completion distinct from
 * a start, and no failure. {@link CommandStackChangeRecorder} inferred all three from the after-state and got the
 * common path right, but inference has a floor — it cannot distinguish operations a command produced from
 * operations that were merely sitting there when it finished, because it never saw the command begin.
 *
 * <p>These are the three signals EMFStore's {@code ESCommandObserver} carries, for the same reason. The one
 * addition is {@link Kind}: EMFStore fires {@code commandStarted}/{@code commandCompleted} for undo and redo as
 * well, so an observer there cannot tell an undo from an execute. Tools want that distinction — an audit trail that
 * cannot say whether the user did something or took it back is not much of an audit trail — and the stack knows it
 * for free.
 *
 * <p>Every method is a default no-op: an observer that only cares about failures should say only that.
 *
 * <h2>What is guaranteed</h2>
 * Exactly one {@code commandStarted} per user action, and exactly one of {@code commandCompleted} or
 * {@code commandFailed} to close it. Nested {@code execute} calls are part of the outer action and announce nothing
 * of their own. Notifications are best effort: an observer that throws is skipped so that one tool cannot break
 * another's, or break the edit the user was making.
 */
public interface CommandObserver {

    /** Which stack operation is running — the distinction EMFStore's observers do not get. */
    enum Kind {
        EXECUTE, UNDO, REDO
    }

    /**
     * A user action is about to run; nothing it does has happened yet.
     *
     * <p>This is the signal that cannot be inferred, and the reason the interface exists. Anything accumulated
     * before now belongs to whatever came before, not to {@code command}.
     */
    default void commandStarted(Command command, Kind kind) {
    }

    /** The action finished without throwing. */
    default void commandCompleted(Command command, Kind kind) {
    }

    /**
     * The action threw, and EMF swallowed it.
     *
     * <p>{@code BasicCommandStack} routes the exception to its {@code handleError(Exception)}, which logs rather
     * than rethrows, so by default a failed command is indistinguishable from one that did nothing. Whatever the command
     * managed to change before throwing is still in the model — EMF does not roll back — which is exactly why an
     * observer wants to hear about this rather than assume nothing happened.
     */
    default void commandFailed(Command command, Kind kind, Exception failure) {
    }
}
