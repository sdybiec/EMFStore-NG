package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;

import com.humanfactor.emf.repository.clientkit.emf.CommandObserver.Kind;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.command.CommandStackListener;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EventObject;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Automatic composite grouping driven by the EMF command stack (spec §5.2, §5.4).
 *
 * <p>Wraps a {@link NotificationChangeRecorder} and registers as a {@link CommandStackListener}
 * on an EMF {@link CommandStack}. The operations translated from the notifications a command
 * fires while it executes are buffered; when the command stack signals a boundary —
 * {@link #commandStackChanged}, raised after each execute/undo/redo — the buffered operations
 * are flushed to the project space as a single {@link CompositeOperation}. One user command
 * therefore becomes one atomic operation for conflict detection and merging, with no manual
 * {@code beginComposite}/{@code endComposite} bookkeeping. A command that produced exactly one
 * operation is recorded as-is, so trivial edits are not wrapped in a singleton composite.
 *
 * <p>This is the notification recorder's intended production wiring: editors that mutate the
 * model through {@code EditingDomain} commands get correctly-scoped composites for free. Edits
 * made outside a command (direct {@code eSet}) are still recorded, and flush at the next
 * command boundary or on {@link #uninstall()}.
 *
 * <h2>Why the constructor demands a VellumCommandStack</h2>
 * It used to take any {@link CommandStack} and quietly do less with a plain one, and "less" was not a smaller
 * guarantee — it was a wrong change package, in three ways that no listener can detect from the after-state:
 *
 * <ul>
 *   <li>A command that runs another command through the stack announces a boundary in the middle of the user's
 *       action, so the outer command's first edits are filed under the inner one and the rest are orphaned.</li>
 *   <li>With no start signal, an edit made outside any command is swept into the next command's composite and
 *       labelled with that command's name — a group asserting a command did something it never touched.</li>
 *   <li>A failed command and a flushed stack arrive identically, so a command that failed without changing
 *       anything silently costs the user the undo of the command before it.</li>
 * </ul>
 *
 * <p>The pending change package is not a UI convenience: it is the durable, offline-first artifact that a commit
 * sends, and a composite is the atomic unit conflict detection and merge reason about. A mis-grouped one is a wrong
 * unit of work, recorded silently and synced. Nothing at runtime can tell "this editor only ever runs flat,
 * non-nested, failure-free commands" from "this editor is mis-grouping right now", so the degradation is not merely
 * partial, it is unbounded and undetectable — which is why it is refused rather than accepted.
 *
 * <p>Adopting the stack is what an editor's author does to use Vellum, and it is a small thing where the editing
 * domain is built: {@code ReflectiveModelEditor} constructs one, and a generated EMF editor takes an
 * {@code @generated NOT} on {@code initializeEditingDomain} (the Extended Library sample shows it). An editor that
 * has not is refused at the point it would be bound, with a message saying so — see {@code ModelEditorOpener}.
 * {@link NotificationChangeRecorder} remains available for a caller that has no command stack at all and wants a
 * flat, honestly ungrouped record.
 */
public final class CommandStackChangeRecorder implements ChangeRecorder, CommandStackListener {

    private final NotificationChangeRecorder inner;
    private final VellumCommandStack commandStack;
    private final List<AbstractOperation> commandBuffer = new ArrayList<>();
    /**
     * What each undoable command put in the pending log, newest last — the ledger an undo pops from.
     *
     * <p>It mirrors the command stack rather than indexing the log, because undo here is restricted to the top of
     * the stack: a command that is not on top cannot be undone, so a ledger that can only be pushed and popped is
     * the exact shape of what is undoable. An entry's operation is null when its command recorded nothing.
     */
    private final Deque<Entry> undoable = new ArrayDeque<>();
    private final Deque<Entry> redoable = new ArrayDeque<>();
    private Supplier<ProjectSpace> projectSpace;

    /** One command and the single pending entry it produced (null when it recorded nothing). */
    private record Entry(Command command, AbstractOperation recorded) { }

    public CommandStackChangeRecorder(XMIResource resource, VellumCommandStack commandStack) {
        this.inner = new NotificationChangeRecorder(resource);
        this.commandStack = Objects.requireNonNull(commandStack, "commandStack");
    }

    @Override
    public void install(Supplier<ProjectSpace> projectSpace) {
        this.projectSpace = projectSpace;
        inner.install(projectSpace);
        inner.setSink(commandBuffer::add); // buffer per command instead of appending directly
        commandStack.addCommandStackListener(this);
        commandStack.addCommandObserver(boundary);
    }

    /**
     * Closes the buffer before a command opens it, so edits that no command made are not filed under one.
     *
     * <h2>What the start signal buys, which is the one thing listening cannot</h2>
     * A {@code CommandStackListener} fires only after the fact, so everything sitting in the buffer when a command
     * ends is attributed to it — including edits made before it began. An {@code eSet} typed straight at the model,
     * followed by any command, was recorded as part of that command:
     *
     * <pre>
     *   Composite(Set Subtitle)[title := typed-outside-any-command, subtitle := from the command]
     * </pre>
     *
     * <p>That was a silent mis-grouping until composites carried a label; now it is a composite that states a
     * command did something the command never touched. Flushing here makes the stray edit its own unlabelled entry,
     * which is what it is.
     *
     * <p>This is the signal that cannot be inferred, and the reason the recorder requires a stack that announces
     * it rather than making do with one that does not.
     */
    private final CommandObserver boundary = new CommandObserver() {
        @Override
        public void commandStarted(Command command, Kind kind) {
            flush(null); // whatever is buffered predates this command and belongs to no command
            running = kind; // and this is what the notification that follows is about — see commandStackChanged
        }

        @Override
        public void commandFailed(Command command, Kind kind, Exception failure) {
            failed = kind; // consumed by the notification that immediately follows — see commandStackChanged
        }
    };

    /**
     * Which stack operation the notification about to arrive belongs to, or null when none is in flight.
     *
     * <h2>Why this comes from the start signal and not from commandCompleted</h2>
     * Both carry the same {@code (command, kind)} pair, and only one of them arrives in time.
     * {@code commandCompleted} is announced after {@code super.execute} returns, which is after
     * {@code notifyListeners}, so by the time it fires this recorder has already decided what the notification
     * meant. {@code commandStarted} is announced before {@code super.execute} is called, so it is the signal that
     * can inform the decision — the same reason it exists at all.
     */
    private Kind running;

    /**
     * The kind of the action that just failed, set between {@code commandFailed} and the notification it precedes.
     *
     * <p>Null whenever no failure is in flight, which is almost always: the notification for an ordinary execute,
     * undo or redo finds it null and takes the branch it always took.
     */
    private Kind failed;

    /**
     * Delegates to the wrapped notification recorder, which is what makes this recorder bracketable at all.
     *
     * <p>It was not, and the gap was invisible: this class calls itself "the notification recorder's intended
     * production wiring", exposed no suspend, and held its inner recorder privately — so
     * {@code RecorderManagedController}, whose whole purpose is to bracket the apply, could not accept the
     * recorder an EMF editor would actually deploy.
     */
    @Override
    public void suspend() {
        inner.suspend();
    }

    /**
     * Ends one suspension — and when the outermost ends, <b>discards the undo history</b>.
     *
     * <p>A suspension on this recorder means a span was applied to the model from outside: an update, a resolve, a
     * revert. Afterwards the command stack still offers to undo commands recorded before it, and those commands'
     * operations are no longer the last thing in the pending log — an incoming span is. Undo is a pop here, and a
     * pop is only meaningful at the top, so an update that lands under the stack is exactly the case where undo
     * must stop being offered rather than quietly pop the wrong entry.
     *
     * <p>Clearing rather than reconciling is the decision: an editor that lets a user undo across an update is
     * offering to unwind an edit whose base has moved, which is a merge dressed up as an undo.
     */
    @Override
    public void resume() {
        inner.resume();
        if (!inner.isSuspended()) {
            discardUndoHistory();
        }
    }

    /**
     * Forgets every recorded command and empties the stack, so nothing can be undone across the boundary.
     *
     * <p>{@code CommandStack.flush()} is what makes it visible to the user: the workbench's Undo action greys out
     * because the stack says there is nothing to undo, rather than staying enabled and failing later.
     */
    public void discardUndoHistory() {
        undoable.clear();
        redoable.clear();
        commandStack.flush();
    }

    @Override
    public boolean isSuspended() {
        return inner.isSuspended();
    }

    @Override
    public long droppedWhileSuspended() {
        return inner.droppedWhileSuspended();
    }

    @Override
    public void onDropped(java.util.function.Consumer<AbstractOperation> sink) {
        inner.onDropped(sink);
    }

    @Override
    public void uninstall() {
        commandStack.removeCommandStackListener(this);
        commandStack.removeCommandObserver(boundary);
        flush(null); // emit any trailing non-command edits
        inner.setSink(null);
        inner.uninstall();
    }

    /**
     * A command boundary: execute, undo, or redo — and the three are no longer the same thing.
     *
     * <h2>Undo is a pop, not a compensating transaction</h2>
     * Every boundary used to flush the buffer into the log, so an undo appended the inverse operations of the
     * command it was undoing and the log grew {@code [op, inverse]}. That is correct only because the commit path
     * canonizes, and canonization's inverse-annihilation assumes each operation applied exactly as recorded — the
     * assumption that fails for a rebased index-bearing operation.
     *
     * <p>An undo now removes what the command recorded instead. It compares nothing for cancellation; it asks
     * whether the top of the log is the entry that command produced, and drops exactly that. The inverse
     * operations the undo fired are discarded rather than recorded, because they are how the model got back, not
     * something the user did.
     *
     * <h2>When the pop cannot be trusted, undo stops being offered</h2>
     * The guard is {@link ProjectSpace#dropLastRecorded}, and its refusal is not an error to route around. If the
     * top of the log is not this command's entry, something else recorded after it — a direct edit outside a
     * command, most likely — and the stack has stopped describing the log. Then the old behaviour is the correct
     * fallback for <em>this</em> undo (record the inverses, which is always sound), and the undo history is
     * discarded so the next one cannot compound the divergence.
     *
     * <p>Redo re-records what the redone command fires. It does not replay the popped entry: the operations are
     * observed fresh against the state they actually land on, which is the same reason the update path replays a
     * raw span rather than a canonized one.
     *
     * <h2>A failed command is not a flushed stack, and inference cannot tell them apart</h2>
     * Both arrive here as {@code getMostRecentCommand() == null}, and this used to treat them alike: clear both
     * ledgers, flush the buffer. For a failed <em>execute</em> that is wrong, because EMF never pushed the command —
     * the stack's history is untouched and everything undoable before it still is. Clearing anyway left the ledger
     * empty while the stack still offered undo, so the next undo could not find its entry, fell back to recording
     * compensating inverses, and discarded the history. A command that failed before changing anything — the common
     * shape, since a command that validates and gives up has not touched the model — silently cost the user the undo
     * of the command before it.
     *
     * <p>{@code commandFailed} is what closes that hole, and it works only because the stack announces it from
     * {@code handleError}, which EMF calls before it notifies. A failed <em>undo</em> stays in the other branch on
     * purpose: EMF really does call {@code flush()} on that path, so there the history is genuinely gone.
     *
     * <p>This is also the third of the three things a plain stack cannot supply, and the one that made the
     * requirement in the constructor's note more than a preference: there is no after-state that distinguishes the
     * two cases, so a recorder listening to a plain stack does not get this wrong occasionally — it cannot get it
     * right at all.
     */
    @Override
    public void commandStackChanged(EventObject event) {
        try {
            record();
        } catch (RuntimeException failure) {
            recordingFailed(failure);
        }
    }

    /**
     * Reports a failure to record, and keeps it from becoming something worse on its way out.
     *
     * <h2>What escaping from the listener actually does, measured</h2>
     * {@code BasicCommandStack.execute} calls {@code notifyListeners()} from <em>inside</em> the region its own
     * {@code RuntimeException} handler covers — the notify is at bytecode offset 113 and the handler's range is
     * [13, 116). So an exception thrown here does not reach the caller. EMF catches it, logs it through
     * {@code handleError}, sets {@code mostRecentCommand} to null, <b>disposes a command that succeeded</b>, and
     * notifies a second time — and that second notification is indistinguishable from a flushed stack, so this
     * recorder would clear its own undo ledger on the way out. A failure to make an edit durable would be turned
     * into a corrupted history and a disposed command, with the original cause buried in a platform log.
     *
     * <p>So it never escapes. What can realistically fail here is the durable write — a closed project space, a
     * pending log that cannot be appended to — which is precisely the failure an offline-first client must not
     * lose. It is counted and handed to {@link #onRecordingFailure a sink}, mirroring how the notification
     * recorder already reports operations dropped while suspended.
     *
     * <p><b>An unobserved sink is still a silent loss</b>, and that is a real limit rather than a solved problem:
     * counting is the floor, not the answer. A host that can tell the user — the workbench, which owns a
     * diagnostics channel — should install one, and {@link #recordingFailures()} is there so that a host which has
     * not can at least be asked.
     */
    private void recordingFailed(RuntimeException failure) {
        recordingFailures++;
        Consumer<RuntimeException> sink = recordingFailureSink;
        if (sink != null) {
            try {
                sink.accept(failure);
            } catch (RuntimeException reportingFailed) {
                // A sink that throws must not become the thing that escapes, for the reason above.
            }
        }
    }

    /** How many times recording an edit has failed since install; see {@link #onRecordingFailure}. */
    public long recordingFailures() {
        return recordingFailures;
    }

    /**
     * Receives every failure to record an edit, for a host that can surface one; null clears it.
     *
     * <p>The recorder cannot show a dialog and must not throw, so this is the only way a failed durable write
     * becomes visible to anyone. A host that leaves it unset is choosing to lose that news.
     */
    public void onRecordingFailure(Consumer<RuntimeException> sink) {
        this.recordingFailureSink = sink;
    }

    private long recordingFailures;
    private Consumer<RuntimeException> recordingFailureSink; // null ⇒ failures are counted and not reported

    private void record() {
        Command mostRecent = commandStack.getMostRecentCommand();
        Kind justFailed = failed;
        Kind kind = running;
        failed = null;
        running = null;
        if (mostRecent == null) {
            if (justFailed == Kind.EXECUTE) {
                // A command threw. EMF logged it and dropped it WITHOUT pushing it, so the stack's history is
                // exactly what it was — the ledgers still describe it and must survive. Only the partial edit is
                // recorded, on its own: EMF does not roll back, so it is really in the model, and it is not what
                // the command meant to do, so no label should claim otherwise.
                flush(null);
                return;
            }
            // The stack was flushed — by us, by a client discarding history, or by EMF itself, which flushes on a
            // failed undo. Nothing is undoable any more.
            undoable.clear();
            redoable.clear();
            flush(null); // no command produced these — a failed command's partial edit, or a direct edit
            return;
        }
        if (kind == Kind.UNDO) {
            undone(mostRecent);
            return;
        }
        if (kind == Kind.REDO) {
            if (!redoable.isEmpty() && redoable.peek().command() == mostRecent) {
                redoable.pop();
            }
            undoable.push(new Entry(mostRecent, flush(mostRecent)));
            return;
        }
        // An execute: a new command, so anything that could have been redone is now unreachable.
        redoable.clear();
        undoable.push(new Entry(mostRecent, flush(mostRecent)));
    }

    /**
     * Pops the command's recorded entry out of the log, or compensates — and the two failures differ.
     *
     * <h2>Why a refused pop is not one situation but two</h2>
     * <b>The entry is gone from the log entirely.</b> Overwhelmingly that means it was <em>committed</em>: the
     * commit cleared the pending list, and the edit now lives in a version on the server. Undoing it cannot be a
     * pop, because there is nothing local left to remove — it has to be a new forward edit that reverses it, which
     * is what recording the inverses produces. That is not a divergence and undo keeps working: the command is
     * still on the stack, so redo re-executes it and records it fresh. This is the ordinary
     * edit-commit-undo-commit cycle, and it must not disable anything.
     *
     * <p><b>The entry is still in the log, just not on top.</b> Something recorded after it — a direct edit that
     * bypassed the command stack — so the stack has stopped describing the log. Compensating is still sound, but
     * continuing to offer undo is not: the next pop would reach further into operations that were never this
     * stack's. So the history goes.
     *
     * <p>Collapsing the two, which the first version of this did, breaks the common case to defend against the rare
     * one: an undo after a commit discarded the redo history, and a redo the user was entitled to silently did
     * nothing.
     */
    private void undone(Command command) {
        Entry entry = undoable.isEmpty() ? null : undoable.pop();
        if (entry != null && entry.command() == command
                && (entry.recorded() == null || projectSpace.get().dropLastRecorded(entry.recorded()))) {
            commandBuffer.clear(); // the inverses got the model back; they are not an edit to record
            redoable.push(entry);
            return;
        }
        boolean buried = entry != null && entry.recorded() != null
                && projectSpace.get().pendingOperations().contains(entry.recorded());
        flush(command); // the inverses become a compensating edit — always sound, merely noisier than a pop
        if (buried || entry == null || entry.command() != command) {
            discardUndoHistory(); // the stack no longer describes the log; stop offering a pop that cannot land
        } else {
            redoable.push(entry); // committed away, not diverged: redo is still the user's to take
        }
    }

    /**
     * Groups the buffer into one pending entry and records it; returns what was recorded, or null.
     *
     * <h2>When a single operation stays bare, which is not the obvious rule</h2>
     * A one-edit command could always be wrapped, and then every command would map to exactly one composite. EMFStore
     * does not do that, and the reason is worth copying rather than the shape: its {@code AutoOperationWrapper}
     * returns the operation unchanged when there is one of them <em>and the command is an
     * {@code AbstractOverrideableCommand}</em> — which is every standard EMF editing command, {@code SetCommand},
     * {@code AddCommand}, {@code RemoveCommand}, {@code DeleteCommand} and the rest.
     *
     * <p>The distinction is about whether the wrapper would carry information. A {@code SetCommand} that sets one
     * attribute has a label ("Set Title") that says no more than the {@code AttributeOperation} already does, so the
     * composite is packaging and nothing else. A <em>custom</em> command that makes one edit is different: its label
     * is the only place its intent is written down, and collapsing it throws that away — "Retire Book" becomes an
     * anonymous attribute change that happens to set a flag.
     *
     * <p>{@code command} is null for edits that arrived outside any command at all. Those stay bare when there is one
     * of them: there is no intent to preserve, and wrapping would claim a grouping nobody asked for. (EMFStore wraps
     * that case, because its condition tests the command's type and null is not that type; keeping it bare is the
     * deliberate difference.)
     */
    private AbstractOperation flush(Command command) {
        if (commandBuffer.isEmpty()) {
            return null;
        }
        AbstractOperation grouped = commandBuffer.size() == 1 && collapses(command)
                ? commandBuffer.get(0)
                : new CompositeOperation(List.copyOf(commandBuffer), null, command == null ? null : command.getLabel());
        commandBuffer.clear();
        projectSpace.get().record(grouped);
        return grouped;
    }

    /** The EMF.Edit base class every standard editing command extends — see {@link #collapses}. */
    private static final String OVERRIDEABLE = "org.eclipse.emf.edit.command.AbstractOverrideableCommand";

    /**
     * Whether a lone operation from {@code command} says everything the command would have — see {@link #flush}.
     *
     * <h2>Why this asks by name instead of with instanceof</h2>
     * {@code AbstractOverrideableCommand} lives in {@code org.eclipse.emf.edit}, which this module depends on at
     * <b>test</b> scope only, deliberately: the recorder itself needs nothing beyond {@code org.eclipse.emf.common},
     * and promoting the dependency to compile scope to satisfy one {@code instanceof} would put EMF.Edit on the
     * classpath of every consumer of this kit — a real cost, paid by everyone, for a refinement to how one-operation
     * commands are grouped.
     *
     * <p>The trade is a check that a rename would silently defeat, and the honest mitigation is that it fails in the
     * harmless direction: an unrecognised name means "do not collapse", so a standard command would be wrapped in a
     * composite it does not need rather than a custom command losing its label. {@code CommandStackChangeRecorderTest}
     * drives a real {@code SetCommand} through this, so the name is checked against EMF rather than against memory.
     *
     * <p>The blank-label test in front of it is a guard, not the mechanism, and the difference is worth recording
     * because the obvious refinement does not work. "Wrap only when the command contributes a name" sounds like the
     * property the type test approximates — but {@code AbstractCommand.getLabel()} defaults to EMF's own
     * {@code "Do Command"}, so every command has a non-blank label and the test never fires. Recognising that
     * default would mean matching a localized string from EMF's plugin properties, which is worse than the type
     * test in every way. The type is the only durable signal, which is presumably how EMFStore arrived at it.
     */
    private static boolean collapses(Command command) {
        if (command == null) {
            return true;
        }
        String label = command.getLabel();
        if (label == null || label.isBlank()) {
            return true; // nothing to preserve; only reachable for a Command that is not an AbstractCommand
        }
        for (Class<?> type = command.getClass(); type != null; type = type.getSuperclass()) {
            if (OVERRIDEABLE.equals(type.getName())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void beginComposite() {
        projectSpace.get().beginComposite();
    }

    @Override
    public void endComposite() {
        projectSpace.get().endComposite();
    }
}
