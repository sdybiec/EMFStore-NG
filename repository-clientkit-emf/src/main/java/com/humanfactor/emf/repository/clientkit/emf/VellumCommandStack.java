package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.emf.CommandObserver.Kind;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;

/**
 * A command stack that announces one boundary per <b>user</b> command, not one per {@code execute}.
 *
 * <h2>Why a listener cannot do this on its own</h2>
 * {@link CommandStackChangeRecorder} groups by listening: it buffers the operations a command produces and flushes
 * them at each {@code commandStackChanged}. That is enough until a command executes another command <em>through the
 * stack</em>, because {@code BasicCommandStack.execute} notifies listeners at the end of every call, including the
 * nested ones — and it does so while the outer command is still running.
 *
 * <p>The result is not merely a lost grouping, it is a wrong one. Measured against a plain {@code BasicCommandStack},
 * one user command that sets an attribute, runs a nested command, then sets another attribute produces <b>two</b>
 * entries:
 *
 * <pre>
 *   Composite[title := outer-before, subtitle := inner]   &lt;- the outer's first edit, filed under the inner command
 *   AttributeOperation title := outer-after               &lt;- the outer's last edit, on its own
 * </pre>
 *
 * The boundary falls in the middle of the user's action, so the first entry claims the inner command did something
 * it did not, and an undo of that action pops only the tail of it.
 *
 * <p>No listener can tell that apart. At the nested notification the stack looks exactly as it does after two
 * ordinary sequential commands — same {@code getMostRecentCommand}, same list, same top. The signal that is missing
 * is "we are still inside an outer execute", and only the stack knows it. This is the same conclusion EMFStore
 * reached: its {@code EMFStoreBasicCommandStack} keeps a {@code currentCommand} field and notifies only for the
 * outermost execute.
 *
 * <h2>What it costs</h2>
 * Suppression applies to {@code execute} only. {@code undo} and {@code redo} are never nested by EMF and notify as
 * before, so the recorder's undo handling is untouched.
 *
 * <p>The stack has to be <em>constructed</em>, which is the real constraint: an editor gets this only where it
 * builds its own editing domain ({@code ReflectiveModelEditor}) or where its author opts in inside generated code
 * (the Extended Library sample's {@code @generated NOT} on {@code initializeEditingDomain}).
 *
 * <p>It is <b>required</b>, not offered. {@link CommandStackChangeRecorder}'s constructor takes this type, and the
 * workbench refuses to open a live model in an editor that has not adopted it. That was a deliberate reversal: the
 * recorder used to install on any {@code CommandStack} and do quietly less with a plain one, on the reasoning that
 * a third-party editor keeping some support beat none. What it kept was not a weaker guarantee but a wrong change
 * package — the boundary in the middle of a user's action, above, plus a stray edit labelled with a command that
 * never touched it and a failed command indistinguishable from a flushed stack. That package is the durable
 * artifact a commit sends and a composite is the unit merge reasons about, and nothing at runtime can tell an
 * editor staying inside the flat case from one mis-grouping right now. An undetectable, unbounded corruption of
 * the synced history is not a lesser tier of an offline-first platform; it is the one thing it must not do.
 */
public class VellumCommandStack extends BasicCommandStack {

    /** How many {@code execute} calls are on the JVM stack right now; 1 is the outermost. */
    private int depth;

    /** Observers of the boundaries this stack announces. Copy-on-write: read on every command, written rarely. */
    private final List<CommandObserver> observers = new CopyOnWriteArrayList<>();

    /**
     * Whether a bracket is open — tracked separately from {@link #action} rather than inferred from it.
     *
     * <p>{@code action} would be the obvious flag, and it is the wrong one: a command can legitimately be null in
     * EMF's API, so "no command" and "no open bracket" are different states. Conflating them makes a bracket opened
     * for a null command impossible to close, which leaks a {@code commandStarted} with no partner. The guards in
     * {@code execute}/{@code undo}/{@code redo} mean that cannot happen today; this makes it not depend on them.
     */
    private boolean bracketOpen;

    /** The command whose bracket is open; meaningless unless {@link #bracketOpen}. */
    private Command action;

    /** Which stack operation {@link #action} is; meaningless unless {@link #bracketOpen}. */
    private Kind actionKind;

    /** Registers an observer of command boundaries. */
    public void addCommandObserver(CommandObserver observer) {
        observers.add(Objects.requireNonNull(observer, "observer"));
    }

    /** Removes a previously registered observer; unknown observers are ignored. */
    public void removeCommandObserver(CommandObserver observer) {
        observers.remove(observer);
    }

    /**
     * The registered observers, for a caller in this package that needs to find one it put there.
     *
     * <p>Package-private on purpose. It exists so {@link CommandStackChangeRecorder#installedOn} can answer "is a
     * recorder listening to this stack, and which one", which is what lets UI reach the recorder from the only
     * thing it reliably holds — the editing domain's command stack. Widening it would turn a registration list
     * into a public registry, and an observer another tool added is that tool's business, not ours.
     */
    List<CommandObserver> commandObservers() {
        return List.copyOf(observers);
    }

    /**
     * Runs {@code command}, bracketed — unless EMF is not going to run it at all.
     *
     * <h2>Why the guard, which {@code undo} and {@code redo} always had</h2>
     * {@code BasicCommandStack.execute} does nothing for a null command, and for one whose {@code canExecute()} is
     * false it disposes the command and returns <em>without even notifying its listeners</em>. Announcing a bracket
     * for either says a user action happened when none did, and it says it only to observers — the listener path
     * never hears about the declined command, so the two seams disagree about what occurred. Harmless while the only
     * observer uses the start signal to flush a buffer, and a wrong entry the moment anything records on a boundary.
     *
     * <p>{@code canExecute()} is asked twice, here and inside {@code super.execute}. That is EMF's own pattern —
     * {@code CompoundCommand} does the same — and {@code AbstractCommand} caches the answer from its first
     * {@code prepare()}, so the work is done once.
     */
    @Override
    public void execute(Command command) {
        if (command == null || !command.canExecute()) {
            super.execute(command); // let EMF do whatever it does with one (dispose it, or nothing); no bracket
            return;
        }
        boolean outermost = depth == 0;
        if (outermost) {
            open(command, Kind.EXECUTE);
        }
        depth++;
        try {
            super.execute(command);
        } finally {
            depth--;
        }
        if (outermost) {
            closeAsCompleted();
        }
    }

    @Override
    public void undo() {
        if (!canUndo()) {
            return;
        }
        // Captured before the call: undo moves the stack pointer, so afterwards this command is the REDO command.
        open(getUndoCommand(), Kind.UNDO);
        super.undo();
        closeAsCompleted();
    }

    @Override
    public void redo() {
        if (!canRedo()) {
            return;
        }
        open(getRedoCommand(), Kind.REDO);
        super.redo();
        closeAsCompleted();
    }

    /**
     * Closes the bracket as a failure, here rather than after the call — which is what makes the signal usable.
     *
     * <h2>Where this sits relative to everything else, measured</h2>
     * {@code BasicCommandStack.execute} catches the exception and calls {@code handleError}, then nulls
     * {@code mostRecentCommand}, disposes the command, and only then notifies its listeners. So announcing from here
     * puts {@code commandFailed} <em>before</em> {@code commandStackChanged}, which is the order a listener needs if
     * it is to treat the notification that follows as a failure rather than as a flushed stack — the two are
     * otherwise the same after-state, and {@link CommandStackChangeRecorder} could not tell them apart.
     *
     * <p>Closing after {@code super.execute} returned, as this used to, is too late for that: the listener has
     * already run and already decided. The success path has no such constraint and still closes after the call —
     * deliberately, because the notify inside {@code super.execute} is covered by that method's own
     * {@code RuntimeException} handler, so an observer that threw there would be caught by EMF, logged, and
     * misreported as a failure of a command that had actually succeeded.
     *
     * <p>The depth test keeps a nested command's failure from closing the outer one's bracket: a nested
     * {@code execute} runs at depth 2, and the outer command may well carry on and finish successfully. Undo and redo
     * run at depth 0. Logging still happens, because {@code super} still runs.
     */
    @Override
    protected void handleError(Exception exception) {
        if (depth <= 1 && bracketOpen) {
            Command failed = action;
            Kind kind = actionKind;
            bracketOpen = false;
            action = null;
            for (CommandObserver observer : observers) {
                try {
                    observer.commandFailed(failed, kind, exception);
                } catch (RuntimeException misbehaving) {
                    // Best effort by contract: one tool's observer must not break another's, or the user's edit.
                }
            }
        }
        logError(exception);
    }

    /**
     * Logs a failed command — the one half of {@link #handleError} a subclass may replace, and the only way to
     * drop EMF's logging without also dropping the failure announcement above.
     *
     * <h2>Why the seam is here rather than anywhere else</h2>
     * {@code BasicCommandStack.handleError} does <b>nothing but log</b>: it wraps the exception and hands it to
     * {@code CommonPlugin.INSTANCE.log}. So overriding this forfeits no behaviour — which is what makes the split
     * safe, and is worth stating because "suppress the superclass" usually is not.
     *
     * <p>Standalone, that log is a stack trace on {@code System.err}. {@code EMFPlugin.log} asks
     * {@code getPluginLogger()} for a logger and, finding none outside OSGi, calls
     * {@code printStackTrace(System.err)}. The logger comes from the OSGi plugin instance, so there is nothing to
     * install and {@code CommonPlugin.INSTANCE} is a static singleton this code does not own — hence a seam on our
     * side rather than a logger on EMF's.
     *
     * <p><b>A rejected command is an ordinary outcome here, not a defect.</b> An editor asks for an edit the model
     * refuses; the stack announces the failure, the observer records it, the user sees it. Routing that to stderr as
     * an unhandled-looking trace puts a normal event in the channel reserved for abnormal ones, where it buries the
     * abnormal ones. Overriding this to route the failure to the host's own logging — or to drop it, since
     * {@link CommandObserver#commandFailed} already carries the exception — is the intended use.
     *
     * <p>Not overridden by default: a stack that silently swallowed failures for every caller would be the worse
     * error, and a host that has not thought about it should keep EMF's behaviour.
     */
    protected void logError(Exception exception) {
        super.handleError(exception);
    }

    /** Opens a bracket and announces its start. */
    private void open(Command command, Kind kind) {
        bracketOpen = true;
        action = command;
        actionKind = kind;
        for (CommandObserver observer : observers) {
            try {
                observer.commandStarted(command, kind);
            } catch (RuntimeException misbehaving) {
                // as above
            }
        }
    }

    /** Closes the bracket as a success, unless {@link #handleError} already closed it as a failure. */
    private void closeAsCompleted() {
        if (!bracketOpen) {
            return;
        }
        Command command = action;
        Kind kind = actionKind;
        bracketOpen = false;
        action = null;
        for (CommandObserver observer : observers) {
            try {
                observer.commandCompleted(command, kind);
            } catch (RuntimeException misbehaving) {
                // as above
            }
        }
    }

    /**
     * Notifies only when the outermost {@code execute} finishes — or when something other than execute asks.
     *
     * <p>{@code super.execute} notifies at the end of its own call, so the depth seen here is the depth of the call
     * doing the notifying: 1 for the outermost execute, more for a nested one. {@code undo}, {@code redo} and
     * {@code flush} notify at depth 0 and are deliberately let through, which is why undo behaviour is unchanged.
     *
     * <h2>Who this protects, which is no longer the recorder</h2>
     * It was the whole nesting fix while {@link CommandStackChangeRecorder} recorded from
     * {@code commandStackChanged}. It does not do that any more — it records from the bracket, and the bracket is
     * opened only at depth 0 — so the recorder would group a nested command correctly even if every notification
     * came through. The manifest caught exactly that: the row pinning "one user command is one entry" went green
     * against an injection here, because the guarantee had moved to the {@code depth == 0} test in
     * {@link #execute}, where the row now points.
     *
     * <p>This is still worth keeping, for everyone else. An editor's own listeners — the generated editor's
     * dirty-state tracking, its selection follower, {@code ModelEditorOpener}'s {@code saveIsDone} hook — fire on
     * every notification, and a nested command has no business making them fire twice for one user action.
     */
    @Override
    protected void notifyListeners() {
        if (depth <= 1) {
            super.notifyListeners();
        }
    }
}
