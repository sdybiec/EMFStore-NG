package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;

import org.eclipse.emf.common.command.AbstractCommand;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.command.UnexecutableCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The EMF command-stack listener (spec §5.2, §5.4): operations produced within one EMF
 * command are grouped into a single composite automatically, with no manual boundary calls.
 */
class CommandStackChangeRecorderTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId bookId = ModelElementId.fromString("book");

    private EClass bookClass;
    private EStructuralFeature title;
    private EStructuralFeature subtitle;

    private XMIResource resource;
    private VellumCommandStack stack;
    private ProjectSpace ps;

    /**
     * A stack whose failed commands do not print EMF's trace to {@code System.err}.
     *
     * <p><b>Several tests here execute a command that throws on purpose</b> — that is their subject: the bracket
     * closes as a failure, a partial edit is recorded on its own, the previous command stays undoable. The
     * default {@link VellumCommandStack} keeps EMF's logging, which outside OSGi is
     * {@code printStackTrace(System.err)}, so those tests used to put three full stack traces into the build
     * log of a passing module. A reader scanning for a real problem finds them first.
     *
     * <p>Silenced through {@link VellumCommandStack#logError}, which exists for exactly this and documents it:
     * the seam drops EMF's logging <em>without</em> dropping the {@code commandFailed} announcement, because
     * {@code handleError} tells the observers before it calls here. These tests assert on the announcement, so
     * they lose nothing.
     *
     * <p><b>And the logging itself is still covered</b>, by {@code CommandFailureLoggingSeamTest}: that the
     * default writes EMF's trace, that an overriding subclass silences it and still hears the failure, and that
     * a succeeding command never reaches the seam at all. It captures {@code System.err} rather than letting it
     * through, which is why it is the right home for the claim and this class is not.
     *
     * <p>Used for <em>every</em> stack in this class, not only the three that throw today, so a test added
     * later cannot quietly put the traces back.
     */
    private static VellumCommandStack quietStack() {
        return new VellumCommandStack() {
            @Override
            protected void logError(Exception failed) {
                // Deliberately nothing; see this method's note.
            }
        };
    }

    @BeforeEach
    void setUp() {
        EPackage library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("cmd.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "book");
        resource.getContents().add(book);

        stack = quietStack();
        ps = new ProjectSpace("p", new InMemoryProject());
        new CommandStackChangeRecorder(resource, stack).install(ps);
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/cmd");
        lib.setNsPrefix("lib");
        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute t = f.createEAttribute();
        t.setName("title");
        t.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(t);
        EAttribute s = f.createEAttribute();
        s.setName("subtitle");
        s.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(s);
        lib.getEClassifiers().add(bookClass);
        this.title = t;
        this.subtitle = s;
        return lib;
    }

    private EObject book() {
        return resource.getEObject("book");
    }

    /** An EMF command whose {@code execute} runs the given model edits. */
    private static AbstractCommand command(Runnable body) {
        return new AbstractCommand() {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                body.run();
            }

            @Override
            public void redo() {
                body.run();
            }
        };
    }

    /**
     * The single attribute operation an entry carries, looking through a one-operation composite.
     *
     * <p>The {@link #command} helper builds a plain {@code AbstractCommand}, which EMF labels {@code "Do Command"}
     * and which is not an {@code AbstractOverrideableCommand} — so a one-edit command from it is now wrapped to keep
     * that label, where a real {@code SetCommand} would not be. These tests are about which edits were recorded and
     * in what order, so they look through the packaging rather than assert it; the packaging has tests of its own.
     */
    private static AttributeOperation attr(AbstractOperation op) {
        AbstractOperation inner = op instanceof CompositeOperation c && c.subOperations().size() == 1
                ? c.subOperations().get(0)
                : op;
        return assertInstanceOf(AttributeOperation.class, inner, "expected one attribute edit, found " + op);
    }

    /** A custom command carrying a user-facing label — not an {@code AbstractOverrideableCommand}. */
    private static AbstractCommand labelled(String label, Runnable body) {
        return new AbstractCommand(label) {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                body.run();
            }

            @Override
            public void redo() {
                body.run();
            }
        };
    }

    /** A command that can actually be undone — the stock helper above only knows how to go forwards. */
    private static AbstractCommand reversible(Runnable forwards, Runnable backwards) {
        return new AbstractCommand() {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                forwards.run();
            }

            @Override
            public void redo() {
                forwards.run();
            }

            @Override
            public void undo() {
                backwards.run();
            }
        };
    }

    /**
     * An undo <b>removes</b> what the command recorded; it does not record the inverse.
     *
     * <p>The change this test exists for. An undo fires the inverse notifications, and a live recorder used to
     * observe and append them, so the log grew {@code [op, inverse]} and the commit path relied on canonization to
     * annihilate the pair. Correct, but resting on {@code reverse()} equality holding for every operation shape —
     * and the ordered-list divergence the torture harness found is what it looks like when that assumption fails
     * for an index-bearing operation.
     *
     * <p>Popping asks a smaller question: is the top of the log the entry this command produced? The assertion is
     * on the log's <em>size and content</em> rather than on canonized output, because a log of {@code [op, inverse]}
     * and an empty log both commit as nothing — only the pending state tells them apart before the commit.
     */
    @Test
    void anUndoRemovesWhatTheCommandRecordedRatherThanRecordingItsInverse() {
        stack.execute(reversible(() -> book().eSet(title, "EMF"), () -> book().eSet(title, null)));
        assertEquals(1, ps.pendingOperations().size(), "the command did not record anything to undo");

        stack.undo();

        assertEquals(List.of(), ps.pendingOperations(),
                "an undo left " + ps.pendingOperations().size() + " operation(s) pending. Two means the inverse "
                        + "was recorded as a fresh edit and the log is carrying a compensating transaction that "
                        + "only canonization will remove; one means the pop took the wrong entry");
        assertEquals(null, book().eGet(title), "the undo did not actually revert the model");
    }

    /** Redo records the re-applied command again, so the log matches the model once more. */
    @Test
    void aRedoRecordsTheCommandAgain() {
        stack.execute(reversible(() -> book().eSet(title, "EMF"), () -> book().eSet(title, null)));
        stack.undo();

        stack.redo();

        assertEquals(1, ps.pendingOperations().size(),
                "after redo the log must describe the model again; it holds " + ps.pendingOperations().size());
        assertEquals("EMF", attr(ps.pendingOperations().get(0)).newValue());
        assertEquals("EMF", book().eGet(title), "the redo did not re-apply the command");
    }

    /**
     * An applied span discards the undo history, so nothing can be undone across it.
     *
     * <p>Undo is a pop, and a pop is only meaningful at the top. Once an update lands, the operations of commands
     * executed before it are no longer last in the log — an incoming span is — so undoing one would pop somebody
     * else's entry. Offering it anyway would let a user unwind an edit whose base has moved, which is a merge
     * dressed as an undo.
     *
     * <p>Asserted through {@code canUndo()} rather than an internal flag: the workbench's Undo action is driven by
     * exactly that, so this is the difference between the action greying out and it staying enabled and going
     * wrong.
     */
    @Test
    void anAppliedSpanDiscardsTheUndoHistory() {
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, stack);
        ProjectSpace space = new ProjectSpace("q", new InMemoryProject());
        recorder.install(space);
        stack.execute(reversible(() -> book().eSet(subtitle, "first"), () -> book().eSet(subtitle, null)));
        assertEquals(true, stack.canUndo(), "the fixture recorded no undoable command");

        recorder.suspend();      // an update/resolve/revert applying an incoming span
        book().eSet(title, "from-server");
        recorder.resume();

        assertEquals(false, stack.canUndo(),
                "the undo history survived an applied span, so the workbench would still offer to undo a command "
                        + "whose operations are no longer the last thing in the pending log");
    }

    /**
     * Undo <em>after a commit</em> compensates and keeps redo available.
     *
     * <p>The case that made the first version of the fallback wrong. A commit clears the pending list, so the
     * command's entry is no longer there to pop — and that is not a divergence, it is the ordinary
     * edit-commit-undo cycle. The edit lives in a version on the server now, so undoing it can only be a new
     * forward edit that reverses it.
     *
     * <p>What must not happen is what did: treating "the entry is gone" the same as "the log has diverged" and
     * discarding the undo history, so the redo the user was entitled to silently did nothing. The redo assertion
     * is the point of this test; the pending count merely shows the compensation happened.
     */
    @Test
    void anUndoAfterACommitCompensatesAndLeavesRedoAvailable() {
        stack.execute(reversible(() -> book().eSet(title, "EMF"), () -> book().eSet(title, null)));
        ps.clearPending(); // what a confirmed commit does to the log

        stack.undo();

        assertEquals(1, ps.pendingOperations().size(),
                "undoing a committed edit must record the inverse as a new local edit — there is nothing left to "
                        + "pop, and the edit it reverses is already on the server");
        assertEquals(true, stack.canRedo(),
                "the redo history was discarded after an ordinary undo-following-a-commit; a committed edit that "
                        + "is undone is not a diverged log, and the user is still entitled to redo it");

        stack.redo();
        assertEquals("EMF", book().eGet(title), "the redo did not re-apply the command");
    }

    /**
     * When the pop cannot be trusted, the old behaviour is the fallback — and undo stops being offered.
     *
     * <p>The guard's refusal is the interesting path. Something recorded after the command (a direct edit that
     * bypassed the stack, most likely) means the stack has stopped describing the log, so
     * {@link ProjectSpace#dropLastRecorded} declines and the recorder records the inverses instead: always sound,
     * merely noisier, and exactly what it did before. The undo history is then discarded so the next undo cannot
     * compound the divergence.
     */
    @Test
    void anUndoWhoseEntryIsNoLongerOnTopFallsBackAndStopsOfferingUndo() {
        stack.execute(reversible(() -> book().eSet(title, "EMF"), () -> book().eSet(title, null)));
        ps.record(new AttributeOperation(bookId, "subtitle", null, "recorded outside the stack"));
        assertEquals(2, ps.pendingOperations().size(), "the fixture did not put a foreign entry on top");

        stack.undo();

        assertEquals(3, ps.pendingOperations().size(),
                "the pop should have been refused and the inverse recorded instead, leaving three operations; "
                        + "found " + ps.pendingOperations().size() + ", so the guard dropped an entry that was "
                        + "not the command's");
        assertEquals(false, stack.canUndo(),
                "after a refused pop the undo history must be discarded, or the next undo pops further into "
                        + "operations that were never this stack's");
    }

    @Test
    void oneMultiEditCommandBecomesOneComposite() {
        stack.execute(command(() -> {
            book().eSet(title, "EMF");
            book().eSet(subtitle, "Eclipse Modeling Framework");
        }));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation c = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(2, c.subOperations().size());
    }

    /**
     * A one-edit <b>standard</b> EMF command stays a bare operation — no singleton composite.
     *
     * <p>Driven by a real {@link org.eclipse.emf.edit.command.SetCommand} rather than a stand-in, because the rule
     * this pins is about EMF's own class hierarchy: the recorder collapses when the command extends
     * {@code AbstractOverrideableCommand}, and it asks by name (that package is test-scoped here, so production code
     * cannot say {@code instanceof}). A test using a fake would check the recorder against my belief about EMF's
     * hierarchy; this one checks it against EMF.
     *
     * <p>The reason to collapse is that the composite would carry nothing: {@code SetCommand}'s label says no more
     * than the {@code AttributeOperation} it produced already does.
     */
    @Test
    void aSingleEditStandardCommandIsNotWrappedInASingletonComposite() {
        EditingDomain domain = new AdapterFactoryEditingDomain(
                new ReflectiveItemProviderAdapterFactory(), stack);
        stack.execute(SetCommand.create(domain, book(), title, "EMF"));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        assertInstanceOf(AttributeOperation.class, ops.get(0),
                "a standard EMF command that made one edit adds nothing by being wrapped: " + ops.get(0));
    }

    /**
     * A one-edit <b>custom</b> command keeps its identity, because its label is the only place the intent is written.
     *
     * <p>This is the half of EMFStore's rule that is easy to miss, and the reason its condition names
     * {@code AbstractOverrideableCommand} instead of just counting operations. "Retire Book" that flips one flag
     * would otherwise reach the change package as an anonymous attribute change, and nothing downstream could ever
     * recover what the user thought they were doing.
     */
    @Test
    void aSingleEditCustomCommandKeepsItsLabelInAComposite() {
        stack.execute(labelled("Retire Book", () -> book().eSet(title, "retired")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation wrapped = assertInstanceOf(CompositeOperation.class, ops.get(0),
                "a custom command's label is its only record of intent, so one edit still earns a composite");
        assertEquals("Retire Book", wrapped.label());
        assertEquals(1, wrapped.subOperations().size());
    }

    /** The command's label reaches the change package, and survives a round trip over the wire. */
    @Test
    void theCommandLabelIsCarriedByTheCompositeAndOverTheWire() {
        stack.execute(labelled("Rename Book", () -> {
            book().eSet(title, "EMF");
            book().eSet(subtitle, "Eclipse Modeling Framework");
        }));

        CompositeOperation recorded = assertInstanceOf(CompositeOperation.class, ps.pendingOperations().get(0));
        assertEquals("Rename Book", recorded.label(),
                "without this the change package can say three operations happened but never which command did them");

        AbstractOperation decoded = WireCodec.decodeOps(
                Json.parse(Json.write(WireCodec.encodeOps(List.of(recorded))))).get(0);
        assertEquals(recorded, decoded, "the label has to survive the wire, or it only exists before a commit");
        assertEquals("Rename Book", ((CompositeOperation) decoded).label());
    }

    /**
     * A command that throws part-way through leaves its partial edit in the log, on its own.
     *
     * <h2>Why recording it is right, and not a leak</h2>
     * EMF does not roll back. {@code BasicCommandStack.execute} catches the {@code RuntimeException}, passes it to
     * {@code handleError} — which logs rather than rethrows — sets {@code mostRecentCommand} to null and disposes the
     * command. The edits the command managed to make before throwing are still in the model. A recorder that
     * discarded them would leave the log describing a model that no longer exists, and the next commit would send a
     * span that does not produce the state the user is looking at.
     *
     * <p>So the operation is kept. What matters is <b>where</b> it lands: the null {@code mostRecentCommand} is the
     * signal this recorder treats as "the stack was flushed", and its branch flushes the buffer immediately. Without
     * that, the half-finished command's operations would still be sitting in the buffer when the next command
     * completed, and would be grouped into <em>its</em> composite — a command's entry containing another command's
     * edits, with nothing anywhere to say so.
     *
     * <p>Unlike the nesting case below, no stack subclass is needed: EMF's own failure handling happens to give the
     * one signal that makes this correct. This test exists because that is luck rather than design, and luck needs
     * pinning.
     */
    @Test
    void aFailedCommandsPartialEditIsRecordedOnItsOwnAndNotFiledUnderTheNextCommand() {
        stack.execute(command(() -> {
            book().eSet(title, "half");
            throw new IllegalStateException("the command gave up here");
        }));

        List<AbstractOperation> afterFailure = ps.pendingOperations();
        assertEquals(1, afterFailure.size(),
                "the edit the failed command did make is still in the model, so it has to be in the log too");
        assertEquals("half", attr(afterFailure.get(0)).newValue());

        stack.execute(command(() -> book().eSet(subtitle, "next")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size(),
                "the failed command's edit and the next command's edit are two entries: " + ops);
        assertEquals("half", attr(ops.get(0)).newValue(), "the failed command's edit stayed where it was");
        assertEquals("next", attr(ops.get(1)).newValue(),
                "the next command's entry carries its own edit and only its own — if the failed command's "
                        + "leftovers were swept in, this entry holds two operations: " + ops.get(1));
    }

    /**
     * One user command is one entry, even when it runs another command through the stack.
     *
     * <h2>The defect this pins, which is a wrong grouping rather than a missing one</h2>
     * Against a plain {@code BasicCommandStack} this does not hold, and the failure is not that the two commands
     * stay separate — it is that the boundary falls in the middle of the user's action. Measured:
     *
     * <pre>
     *   Composite[title := outer-before, subtitle := inner]
     *   AttributeOperation title := outer-after
     * </pre>
     *
     * The outer command's first edit is filed under the inner command, and its last edit is orphaned. An undo of
     * what the user did as one action pops only the tail.
     *
     * <p>The recorder cannot fix this by listening harder. {@code BasicCommandStack.execute} notifies at the end of
     * every call including nested ones, and at that moment the stack is indistinguishable from one that has just
     * run two ordinary commands in a row. {@link VellumCommandStack} supplies the missing fact — that an outer
     * execute is still in progress — which is the same answer EMFStore's {@code EMFStoreBasicCommandStack} reaches
     * with its {@code currentCommand} field.
     */
    @Test
    void oneUserCommandThatRunsANestedCommandBecomesOneEntry() {
        VellumCommandStack nesting = quietStack();
        ProjectSpace space = new ProjectSpace("nested", new InMemoryProject());
        new CommandStackChangeRecorder(resource, nesting).install(space);

        nesting.execute(command(() -> {
            book().eSet(title, "outer-before");
            nesting.execute(command(() -> book().eSet(subtitle, "inner")));
            book().eSet(title, "outer-after");
        }));

        List<AbstractOperation> ops = space.pendingOperations();
        assertEquals(1, ops.size(),
                "one command the user ran must be one entry; " + ops.size() + " means the nested execute announced "
                        + "a boundary of its own, and the grouping straddles the user's action: " + ops);
        CompositeOperation grouped = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(3, grouped.subOperations().size(),
                "all three edits belong to the one command that made them, nested or not: " + grouped);
    }

    /**
     * An edit made outside any command is its own entry, not part of the next command's group.
     *
     * <p>The hole the start signal closes, and the one that only got worse when composites learned their command's
     * name. Listening tells you a command ended; it never tells you one began, so everything in the buffer at the
     * end is attributed to whatever just finished. Measured before the fix, a stray {@code eSet} followed by a
     * command produced {@code Composite(Set Subtitle)[title := typed-outside, subtitle := from the command]} — a
     * group naming a command that never touched half of it.
     */
    @Test
    void anEditMadeOutsideAnyCommandIsNotAbsorbedByTheNextCommand() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("stray", new InMemoryProject());
        new CommandStackChangeRecorder(resource, signalling).install(space);

        book().eSet(title, "typed-outside-any-command"); // no command at all
        signalling.execute(labelled("Set Subtitle", () -> book().eSet(subtitle, "from the command")));

        List<AbstractOperation> ops = space.pendingOperations();
        assertEquals(2, ops.size(), "the stray edit and the command are two things that happened: " + ops);
        assertEquals("typed-outside-any-command", attr(ops.get(0)).newValue());
        CompositeOperation fromCommand = assertInstanceOf(CompositeOperation.class, ops.get(1));
        assertEquals("Set Subtitle", fromCommand.label());
        assertEquals(1, fromCommand.subOperations().size(),
                "the command's group holds what the command did and nothing else: " + fromCommand);
    }

    /**
     * A command that fails without changing anything leaves the command before it undoable.
     *
     * <h2>The defect, which is about the ledger rather than about the edit</h2>
     * A failed execute and a flushed stack both reach {@code commandStackChanged} as
     * {@code getMostRecentCommand() == null}, and the recorder used to treat them alike and clear its undo ledger.
     * But EMF never pushes a command that threw, so the stack's history is untouched: it still offers to undo the
     * command before it, while the recorder no longer holds that command's entry. The undo then cannot pop, falls
     * back to recording compensating inverses, and discards the history — so the pending log grows
     * {@code [op, inverse]} where it should have shrunk to nothing, and redo is gone.
     *
     * <p>The edit case hid this: a command that fails <em>after</em> changing something puts its partial edit on top
     * of the log, which legitimately buries the previous command's entry and produces the same fallback for a good
     * reason. Only a command that gives up before touching the model separates the two — and that is the ordinary
     * shape, since a command that validates and refuses has not edited anything.
     *
     * <p>Needs the signalling stack: on a plain one the two cases are genuinely indistinguishable from the
     * after-state, which is the whole reason {@code commandFailed} has to come from the stack.
     */
    @Test
    void aFailedCommandThatChangedNothingLeavesThePreviousCommandUndoable() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("failed-noop", new InMemoryProject());
        new CommandStackChangeRecorder(resource, signalling).install(space);

        signalling.execute(reversible(() -> book().eSet(title, "kept"), () -> book().eSet(title, null)));
        assertEquals(1, space.pendingOperations().size(), "the first command recorded its edit");

        signalling.execute(command(() -> {
            throw new IllegalStateException("gave up before touching the model");
        }));
        assertEquals(1, space.pendingOperations().size(),
                "a command that changed nothing adds nothing: " + space.pendingOperations());

        signalling.undo();

        assertEquals(List.of(), space.pendingOperations(),
                "the undo must POP the first command's entry, leaving the log empty; a compensating [op, inverse] "
                        + "pair means the failure wiped the ledger and the pop could not find its entry: "
                        + space.pendingOperations());
        assertTrue(signalling.canRedo(), "and redo is still the user's to take");
    }

    /**
     * A command EMF declines to run is not a user action and gets no bracket.
     *
     * <p>{@code BasicCommandStack.execute} disposes a command whose {@code canExecute()} is false and returns
     * without notifying its listeners at all, and does nothing whatever for a null one. Announcing a start and a
     * completion for either tells observers a user action happened that the listener path never heard about, so the
     * two seams disagree about what occurred — harmless while the only observer flushes a buffer on start, and a
     * wrong entry as soon as anything records on a boundary.
     */
    @Test
    void aCommandEmfWillNotRunAnnouncesNothing() {
        VellumCommandStack signalling = quietStack();
        List<String> seen = new ArrayList<>();
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandStarted(Command command, CommandObserver.Kind kind) {
                seen.add("started");
            }

            @Override
            public void commandCompleted(Command command, CommandObserver.Kind kind) {
                seen.add("completed");
            }
        });

        signalling.execute(null);
        signalling.execute(UnexecutableCommand.INSTANCE);

        assertEquals(List.of(), seen, "neither is an action the user took: " + seen);

        signalling.execute(command(() -> book().eSet(title, "real")));
        assertEquals(List.of("started", "completed"), seen, "and a real command still brackets normally");
    }

    /**
     * A failure to record does not escape into EMF's own catch, and does not take the undo ledger with it.
     *
     * <h2>What escaping does, which is worse than the failure</h2>
     * {@code BasicCommandStack.execute} notifies its listeners from inside the region its own
     * {@code RuntimeException} handler covers. So a recorder that throws is caught by EMF, logged, its command
     * <b>disposed although it succeeded</b>, and the listeners notified a second time — and that second
     * notification looks exactly like a flushed stack, so the recorder would clear the ledger on the way out. A
     * failed durable write would arrive as a corrupted history with the cause buried in a platform log.
     *
     * <p>Here the space refuses one record. The edit before it must still be undoable afterwards, and the failure
     * must reach the sink rather than the platform.
     */
    @Test
    void aFailureToRecordIsReportedRatherThanThrownAtEmf() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("record-fails", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(space);
        List<RuntimeException> reported = new ArrayList<>();
        recorder.onRecordingFailure(reported::add);

        signalling.execute(reversible(() -> book().eSet(title, "kept"), () -> book().eSet(title, null)));
        assertEquals(1, space.pendingOperations().size(), "the first command recorded normally");

        // Make the next durable write fail the way a closed space or an unwritable log would.
        space.close();
        signalling.execute(command(() -> book().eSet(subtitle, "cannot be recorded")));

        assertEquals(1, recorder.recordingFailures(), "the failure was counted");
        assertEquals(1, reported.size(), "and handed to the sink rather than thrown at EMF: " + reported);
        assertTrue(signalling.canUndo(),
                "EMF must not have disposed the command that succeeded, which is what happens when the "
                        + "exception escapes into its own catch");
        assertEquals(1, undoableEntries(recorder),
                "and the ledger must survive: a second notification with a null most-recent command reads as a "
                        + "flushed stack, so an escaping failure clears the undo history as a side effect");
    }

    /** The ledger's depth, read reflectively — its shape is an implementation detail this one test needs. */
    private static int undoableEntries(CommandStackChangeRecorder recorder) {
        try {
            java.lang.reflect.Field f = CommandStackChangeRecorder.class.getDeclaredField("undoable");
            f.setAccessible(true);
            return ((java.util.Deque<?>) f.get(recorder)).size();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * An undo is recognised by the kind the stack announced, not by EMF's stack pointers.
     *
     * <p>The recorder used to decide "this was an undo" with {@code mostRecent == getRedoCommand()} — true only
     * because of how {@code BasicCommandStack} moves {@code top} through {@code commandList}, which is an internal
     * detail this class has no claim on. {@code commandStarted} carries the kind and arrives before the
     * notification, so the answer can be had rather than deduced. ({@code commandCompleted} carries the same pair
     * and arrives after the notification, which is too late to decide anything with.)
     *
     * <p>The behaviour it protects is the pop: an undo removes what the command recorded instead of appending the
     * inverses, so the log returns to empty rather than growing to two.
     *
     * <p><b>This test passes against the old decode too</b>, and that is worth writing down rather than leaving
     * for someone to discover: the pointer comparison was correct, and the change removes a dependency on EMF's
     * internals rather than fixing a defect. Nothing here distinguishes the two implementations, and nothing could
     * without faking {@code BasicCommandStack}'s pointer arithmetic, which would be testing a strawman. It earns
     * its place as a regression test of the pop, which both implementations must keep.
     */
    @Test
    void anUndoIsRecognisedByTheAnnouncedKind() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("kind", new InMemoryProject());
        new CommandStackChangeRecorder(resource, signalling).install(space);

        signalling.execute(reversible(() -> book().eSet(title, "one"), () -> book().eSet(title, null)));
        signalling.execute(reversible(() -> book().eSet(subtitle, "two"), () -> book().eSet(subtitle, null)));
        assertEquals(2, space.pendingOperations().size());

        signalling.undo();
        assertEquals(1, space.pendingOperations().size(), "the undo popped rather than compensated");
        signalling.undo();
        assertEquals(List.of(), space.pendingOperations(), "and so did the one before it");

        signalling.redo();
        assertEquals(1, space.pendingOperations().size(), "a redo records the command again");
    }

    /**
     * A flush arriving with no bracket clears the ledger, and records what was buffered exactly once.
     *
     * <h2>The one event the listener still owns</h2>
     * Recording moved onto the command bracket, which announces execute, undo and redo directly instead of leaving
     * the recorder to decode them from {@code getMostRecentCommand()} and the stack's pointers. {@code flush()} is
     * the event that move left behind: it empties the stack without being a command, so no bracket opens or closes
     * and nothing announces it. The {@code CommandStackListener} is kept for it alone.
     *
     * <p>Two ways to get this wrong in opposite directions, so both are asserted. Drop the listener entirely and a
     * flush stops clearing the ledger, which then describes a stack that no longer exists and an undo pops an entry
     * belonging to nothing. Keep the listener doing what it used to and every command is handled twice — once by
     * the bracket and once here — so a stray edit buffered before the flush is recorded two times.
     */
    @Test
    void aFlushWithNoBracketClearsTheLedgerExactlyOnce() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("flushed", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(space);

        signalling.execute(reversible(() -> book().eSet(title, "kept"), () -> book().eSet(title, null)));
        assertEquals(1, undoableEntries(recorder), "the command is on the ledger");
        assertEquals(1, space.pendingOperations().size());

        // A direct edit outside any command, then a flush that no bracket announces.
        book().eSet(subtitle, "typed outside any command");
        signalling.flush();

        assertEquals(0, undoableEntries(recorder),
                "a flushed stack has nothing undoable, so the ledger mirroring it must be empty too");
        assertEquals(2, space.pendingOperations().size(),
                "the stray edit belongs in the log, and exactly once — twice means the listener is still doing "
                        + "the bracket's job as well as its own: " + space.pendingOperations());
    }

    /**
     * The predicted undo outcome matches what the undo then does — one test per outcome, deliberately.
     *
     * <h2>Why this is the thing holding the feature up</h2>
     * {@code undoOutcome()} and {@link CommandStackChangeRecorder#undone} read the same facts and are separate
     * code: one peeks, the other pops and performs, and the shapes genuinely differ. Two readings that must agree
     * and share no implementation are exactly where drift lives, and drift here would be worse than no prediction
     * at all — a UI that confidently says "this will pop" and then compensates is a more expensive lie than saying
     * nothing. Sharing the code was considered and rejected: {@code undone} has to branch on what
     * {@code dropLastRecorded} actually returned, because that boolean is the authority. So the binding is these
     * tests, driving each outcome and checking the prediction against the observed effect.
     *
     * <p><b>One method per outcome, and that is not style.</b> Written as a single test walking all three, the
     * first mismatch ends the method and the later cases are never reached — measured: an injection aimed at the
     * buried branch failed at the committed-away assertion instead, so the branch it was aimed at was never
     * exercised. Separate methods make each outcome independently falsifiable, which is the only way any of them
     * is evidence.
     */
    @Test
    void anEmptyStackPredictsNothingToUndo() {
        VellumCommandStack signalling = quietStack();
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(new ProjectSpace("none", new InMemoryProject()));

        assertEquals(CommandStackChangeRecorder.UndoOutcome.NONE, recorder.undoOutcome());
    }

    /** The command's entry is on top of the log, so the undo removes it — a true undo. */
    @Test
    void anUndoThatWillPopIsPredictedAsPop() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("pop", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(space);

        signalling.execute(reversible(() -> book().eSet(title, "one"), () -> book().eSet(title, null)));

        assertEquals(CommandStackChangeRecorder.UndoOutcome.POP, recorder.undoOutcome());
        signalling.undo();
        assertEquals(List.of(), space.pendingOperations(), "predicted POP, and the log shrank to nothing");
    }

    /** The entry was committed away, so there is nothing to pop and the inverses become a new forward edit. */
    @Test
    void anUndoOfACommittedEditIsPredictedAsCompensating() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("committed", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(space);

        signalling.execute(reversible(() -> book().eSet(title, "one"), () -> book().eSet(title, null)));
        space.clearPending(); // what a confirmed commit does

        assertEquals(CommandStackChangeRecorder.UndoOutcome.COMPENSATE, recorder.undoOutcome());
        signalling.undo();
        assertEquals(1, space.pendingOperations().size(),
                "predicted COMPENSATE, and the inverse was recorded as a new forward edit: "
                        + space.pendingOperations());
        assertTrue(signalling.canRedo(), "and redo survives, because this is not a divergence");
    }

    /** A non-command edit landed on top of the entry, so the stack has stopped describing the log. */
    @Test
    void anUndoUnderAStrayEditIsPredictedAsDiscardingTheHistory() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("buried", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.install(space);

        signalling.execute(reversible(() -> book().eSet(title, "kept"), () -> book().eSet(title, null)));
        book().eSet(subtitle, "typed straight at the model, after the command");
        // A second command flushes the stray edit into the log, burying the first command's entry.
        signalling.execute(reversible(() -> book().eSet(title, "second"), () -> book().eSet(title, "kept")));
        signalling.undo(); // undo the second, leaving the first buried under the stray edit

        assertEquals(CommandStackChangeRecorder.UndoOutcome.COMPENSATE_AND_DISCARD_HISTORY, recorder.undoOutcome(),
                "the first command's entry is in the log but no longer on top: " + space.pendingOperations());
        signalling.undo();
        assertFalse(signalling.canUndo(), "predicted a discard, and the history is gone");
    }

    /**
     * The arrangement every mode test below shares: a divergence with a command still underneath it.
     *
     * <p>Two commands, then an edit typed straight at the model, then a third command — whose start flushes the
     * stray edit into the log, burying the second command's entry. Undoing the third is an ordinary pop; undoing
     * the second is the divergence. What is left is the first command, still on the stack, whose fate is the
     * whole of what {@link CommandStackChangeRecorder.UndoAfterDivergence} decides.
     */
    private Diverged divergedHistory(String spaceName, CommandStackChangeRecorder.UndoAfterDivergence mode) {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace(spaceName, new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.undoAfterDivergence(mode);
        recorder.install(space);

        signalling.execute(reversible(() -> book().eSet(title, "a"), () -> book().eSet(title, null)));
        signalling.execute(reversible(() -> book().eSet(title, "b"), () -> book().eSet(title, "a")));
        book().eSet(subtitle, "typed straight at the model, outside any command");
        signalling.execute(reversible(() -> book().eSet(title, "c"), () -> book().eSet(title, "b")));
        signalling.undo(); // the third: its operation is on top of the log, so this is a pop
        signalling.undo(); // the second: buried under the stray edit — the divergence
        return new Diverged(signalling, space, recorder);
    }

    private record Diverged(VellumCommandStack stack, ProjectSpace space, CommandStackChangeRecorder recorder) { }

    /**
     * The default: the same divergence takes the first command's undo with it.
     *
     * <p>Here for contrast rather than coverage — {@code anUndoUnderAStrayEditIsPredictedAsDiscardingTheHistory}
     * already pins the behaviour. What this adds is that the two modes are told apart by the mode and not by the
     * arrangement, since both run the identical sequence.
     */
    @Test
    void discardingIsWhatTheDefaultDoesWithTheSameDivergence() {
        Diverged diverged = divergedHistory("discard", CommandStackChangeRecorder.UndoAfterDivergence.DISCARD_HISTORY);

        assertFalse(diverged.stack().canUndo(),
                "the default stops offering an undo it can no longer honour as a pop");
    }

    /**
     * {@code KEEP_COMPENSATING}: the same divergence, and the command underneath is still undoable.
     *
     * <h2>What this mode is buying, and from whom</h2>
     * The default is safe for the change package and expensive for the user: one {@code eSet} from a view, a
     * drag-and-drop handler or a wizard — code the editor's author may not own — and every undo the user had is
     * gone at the next undo. This mode says the history is worth more than the tidiness of the pending list,
     * which is a judgement about an application rather than about the recorder, and so belongs to the consumer.
     *
     * <p>One test per property, for the reason the outcome tests above are split: a single method walking all of
     * them stops at the first mismatch, and an injection aimed at a later property fails at an earlier assertion
     * while the branch it was aimed at goes unexercised.
     */
    @Test
    void keepingTheHistoryLeavesTheEarlierCommandUndoable() {
        Diverged diverged = divergedHistory("kept", CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING);

        assertTrue(diverged.stack().canUndo(), "the first command is still on the stack and still offered");
        int before = diverged.space().pendingOperations().size();
        diverged.stack().undo();
        assertEquals(before + 1, diverged.space().pendingOperations().size(),
                "and undoing it compensates — a reversing edit recorded, nothing removed: "
                        + diverged.space().pendingOperations());
        assertTrue(diverged.stack().canRedo(), "and it stays redoable, as a committed-away command does");
    }

    /** The prediction follows the mode: the same divergence is an ordinary compensation, not a history loss. */
    @Test
    void keepingTheHistoryIsPredictedAsAPlainCompensation() {
        Diverged diverged = divergedHistory("kept-outcome",
                CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING);

        assertEquals(CommandStackChangeRecorder.UndoOutcome.COMPENSATE, diverged.recorder().undoOutcome(),
                "the buried entry still compensates, but the history is not lost, and a label warning about "
                        + "losing it would be warning about nothing: " + diverged.space().pendingOperations());
    }

    /**
     * A command run <em>after</em> a divergence is popped normally — the demotion is not a one-way latch.
     *
     * <p>It would be easy and wrong to mark the recorder diverged once and for all. The reason the earlier
     * entries cannot be popped is that their operations are no longer on top of the log; an operation recorded
     * after the divergence is, so it can be removed exactly as before. Latching would turn every later undo into
     * a compensation for no reason, which is precisely the pending-list growth this mode is already paying for.
     */
    @Test
    void aCommandRunAfterADivergenceIsStillPopped() {
        Diverged diverged = divergedHistory("kept-then-fresh",
                CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING);

        diverged.stack().execute(reversible(() -> book().eSet(title, "fresh"), () -> book().eSet(title, "a")));
        int afterFresh = diverged.space().pendingOperations().size();

        assertEquals(CommandStackChangeRecorder.UndoOutcome.POP, diverged.recorder().undoOutcome(),
                "this command's operation IS the top of the log: " + diverged.space().pendingOperations());
        diverged.stack().undo();
        assertEquals(afterFresh - 1, diverged.space().pendingOperations().size(),
                "predicted a pop, and the log shrank by exactly the entry that command recorded: "
                        + diverged.space().pendingOperations());
    }

    /**
     * A ledger that disagrees with the stack still discards, in both modes.
     *
     * <p>{@code KEEP_COMPENSATING} relaxes one thing: a log that has moved on underneath entries the recorder
     * still understands. It does not relax not knowing what one is looking at. Here the stack's undo command is
     * one the recorder never saw — it was uninstalled while that command ran, which is what a rebound editor
     * does — so the ledger's top entry belongs to a different command, and no mode keeps a history it cannot
     * read.
     */
    @Test
    void aLedgerThatDisagreesWithTheStackDiscardsUnderBothModes() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("desync", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.undoAfterDivergence(CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING);
        recorder.install(space);

        // Two commands the recorder saw, so there is still a history underneath for a mode to keep or discard —
        // without that, the ledger empties on the mismatch anyway and the test would pass on either behaviour.
        signalling.execute(reversible(() -> book().eSet(title, "seen"), () -> book().eSet(title, null)));
        signalling.execute(reversible(() -> book().eSet(title, "seen again"), () -> book().eSet(title, "seen")));
        recorder.uninstall();
        signalling.execute(reversible(() -> book().eSet(title, "unseen"),
                () -> book().eSet(title, "seen again")));
        recorder.install(space); // the ledger's top is the second command; the stack is undoing the third

        assertEquals(CommandStackChangeRecorder.UndoOutcome.COMPENSATE_AND_DISCARD_HISTORY,
                recorder.undoOutcome(),
                "the ledger and the stack name different commands, which no mode can reconcile");
        signalling.undo();
        assertFalse(signalling.canUndo(),
                "and the whole history went, KEEP_COMPENSATING notwithstanding — the two commands the recorder "
                        + "did see are no more trustworthy than the one it did not, because what is in doubt is "
                        + "the correspondence itself");
    }

    /**
     * A kept entry is never popped, even when the top of the log is its exact value twin.
     *
     * <h2>The mis-removal this exists to prevent</h2>
     * {@code dropLastRecorded} removes the top of the log if it {@code equals} the operation handed in, and
     * equality is by value. That guard is exactly strong enough while the stack still describes the log, because
     * there the entry's operation <em>is</em> the object on top. After a divergence it is not, and compensation
     * makes the collision likely rather than exotic: undoing "set subtitle to s" appends "subtitle: s → null",
     * which is value-equal to whatever earlier command set subtitle back to null.
     *
     * <p>The sequence below builds precisely that. Without the demotion, the third undo hands its own operation
     * to {@code dropLastRecorded}, matches the compensation recorded for a <em>different</em> command, and
     * deletes it — while leaving its own operation in the log. Both directions wrong at once, silently, in the
     * artifact a commit sends. Measured: the log ends at four operations instead of six.
     *
     * <p>This is the test that makes the mode defensible. Without it, "keep the history" is a preference; with
     * it, the thing being kept is safe to keep.
     */
    @Test
    void aKeptEntryIsNotPoppedEvenWhenAnInverseIsItsValueTwin() {
        VellumCommandStack signalling = quietStack();
        ProjectSpace space = new ProjectSpace("twin", new InMemoryProject());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);
        recorder.undoAfterDivergence(CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING);
        recorder.install(space);

        // Three commands that walk subtitle null → s → null → s, so the second's operation and the third's
        // inverse are the same value: Composite[Attr(subtitle, s → null)].
        signalling.execute(reversible(() -> book().eSet(subtitle, "s"), () -> book().eSet(subtitle, null)));
        signalling.execute(reversible(() -> book().eSet(subtitle, null), () -> book().eSet(subtitle, "s")));
        signalling.execute(reversible(() -> book().eSet(subtitle, "s"), () -> book().eSet(subtitle, null)));
        book().eSet(title, "typed straight at the model"); // the divergence, flushed by the next boundary
        signalling.execute(reversible(() -> book().eSet(title, "by a command"),
                () -> book().eSet(title, "typed straight at the model")));

        signalling.undo(); // the fourth: its operation is on top, so this is an ordinary pop
        signalling.undo(); // the third: buried under the stray edit — compensates, and the inverse is the twin

        // The prediction has to refuse the pop for the same reason the undo does. It reads the log with equals()
        // too, so an unguarded reading answers POP here — and a UI that promised a clean removal would then
        // watch a compensation happen instead, which is the substitution undoOutcome() exists to end.
        assertEquals(CommandStackChangeRecorder.UndoOutcome.COMPENSATE, recorder.undoOutcome(),
                "the next entry's operation is value-equal to the top of the log and is still not it: "
                        + space.pendingOperations());

        signalling.undo(); // the second: its operation equals the top of the log, and must NOT be matched to it

        assertEquals(6, space.pendingOperations().size(),
                "three commands, one stray edit and two compensations. Fewer means an undo matched its own "
                        + "operation to another command's compensation by value and removed that instead — the "
                        + "log wrong in both directions at once: " + space.pendingOperations());
    }

    /**
     * The recorder can be found again from the stack it installed itself on, and only while it is installed.
     *
     * <h2>What depends on this</h2>
     * {@code undoOutcome()} is only useful to a UI that can reach the recorder, and what a UI holds is an
     * {@code EditingDomain} — so the lookup has to go through the command stack, the one object every editor has
     * and every editor is required to have. The alternative that was tried first went via the resource, and it
     * answered for the generated editor and silently returned "no answer" for the reflective one, whose resource
     * is built by {@code EmfModelMapper} rather than loaded as a live resource. Silently, because empty is also
     * the correct answer for a domain that is not editing a Vellum model at all.
     *
     * <p>So both halves are asserted: found while installed, and <em>absent</em> after {@code uninstall}. The
     * second is not symmetry for its own sake — a stale lookup would let a closed editor's recorder answer for a
     * stack that has moved on, which is a wrong prediction rather than a missing one.
     */
    @Test
    void theRecorderIsFoundFromTheStackItIsInstalledOn() {
        VellumCommandStack signalling = quietStack();
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, signalling);

        assertTrue(CommandStackChangeRecorder.installedOn(signalling).isEmpty(),
                "nothing is recording until install()");

        recorder.install(new ProjectSpace("lookup", new InMemoryProject()));
        assertSame(recorder, CommandStackChangeRecorder.installedOn(signalling).orElse(null),
                "the recorder listening to this stack is the one a UI must ask about the next undo");

        recorder.uninstall();
        assertTrue(CommandStackChangeRecorder.installedOn(signalling).isEmpty(),
                "an uninstalled recorder must stop answering for this stack, not answer staler");
    }

    /** A stack nobody is recording answers "no answer", which is not the same as "nothing to undo". */
    @Test
    void anUnrecordedStackYieldsNoRecorder() {
        assertTrue(CommandStackChangeRecorder.installedOn(quietStack()).isEmpty());
        assertTrue(CommandStackChangeRecorder.installedOn(null).isEmpty());
    }

    /** Execute, undo and redo each announce a start and a completion, and say which they were. */
    @Test
    void theStackAnnouncesEachActionAndWhichKindItWas() {
        VellumCommandStack signalling = quietStack();
        List<String> seen = new ArrayList<>();
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandStarted(Command command, CommandObserver.Kind kind) {
                seen.add("started:" + kind);
            }

            @Override
            public void commandCompleted(Command command, CommandObserver.Kind kind) {
                seen.add("completed:" + kind);
            }
        });

        signalling.execute(reversible(() -> book().eSet(title, "EMF"), () -> book().eSet(title, null)));
        signalling.undo();
        signalling.redo();

        assertEquals(List.of("started:EXECUTE", "completed:EXECUTE",
                "started:UNDO", "completed:UNDO",
                "started:REDO", "completed:REDO"), seen,
                "EMFStore fires the same two signals for all three, so an observer there cannot tell an undo from "
                        + "an execute; the stack knows, so it says");
    }

    /** A nested execute belongs to the action that contains it and announces nothing of its own. */
    @Test
    void aNestedExecuteAnnouncesNoBoundaryOfItsOwn() {
        VellumCommandStack signalling = quietStack();
        List<String> seen = new ArrayList<>();
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandStarted(Command command, CommandObserver.Kind kind) {
                seen.add("started " + command.getLabel());
            }
        });

        signalling.execute(labelled("Outer", () ->
                signalling.execute(labelled("Inner", () -> book().eSet(title, "EMF")))));

        assertEquals(List.of("started Outer"), seen,
                "one user action is one bracket; the nested command is how the outer one did its work: " + seen);
    }

    /**
     * A command that throws closes its bracket with a failure, carrying the exception EMF swallowed.
     *
     * <p>Without this an observer cannot tell a failed command from one that did nothing, because
     * {@code BasicCommandStack} routes the exception to {@code handleError}, which logs and returns — so
     * {@code execute} comes back normally. The edits made before the throw are still in the model either way.
     */
    @Test
    void aCommandThatThrowsClosesItsBracketAsAFailure() {
        VellumCommandStack signalling = quietStack();
        List<String> seen = new ArrayList<>();
        List<Exception> failures = new ArrayList<>();
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandCompleted(Command command, CommandObserver.Kind kind) {
                seen.add("completed");
            }

            @Override
            public void commandFailed(Command command, CommandObserver.Kind kind, Exception failure) {
                seen.add("failed");
                failures.add(failure);
            }
        });

        signalling.execute(labelled("Doomed", () -> {
            book().eSet(title, "half");
            throw new IllegalStateException("the command gave up here");
        }));

        assertEquals(List.of("failed"), seen, "a bracket closes exactly once, and not as a success");
        assertEquals("the command gave up here", failures.get(0).getMessage());
        assertEquals("half", book().eGet(title), "EMF does not roll back, so the partial edit is still there");
    }

    /** An observer that throws is skipped, so one tool cannot break another's — or the user's edit. */
    @Test
    void aMisbehavingObserverDoesNotBreakTheCommand() {
        VellumCommandStack signalling = quietStack();
        List<String> seen = new ArrayList<>();
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandStarted(Command command, CommandObserver.Kind kind) {
                throw new IllegalStateException("this tool is broken");
            }
        });
        signalling.addCommandObserver(new CommandObserver() {
            @Override
            public void commandStarted(Command command, CommandObserver.Kind kind) {
                seen.add("the second observer still ran");
            }
        });

        signalling.execute(command(() -> book().eSet(title, "EMF")));

        assertEquals(List.of("the second observer still ran"), seen);
        assertEquals("EMF", book().eGet(title), "the edit itself must survive a broken observer");
    }

    @Test
    void separateCommandsAreRecordedAsSeparateOperations() {
        stack.execute(command(() -> book().eSet(title, "v1")));
        stack.execute(command(() -> book().eSet(title, "v2")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size());
        assertEquals("v1", attr(ops.get(0)).newValue());
        assertEquals("v2", attr(ops.get(1)).newValue());
    }

    @Test
    void groupedCompositeReplaysToTheSameState() {
        stack.execute(command(() -> {
            book().eSet(title, "EMF");
            book().eSet(subtitle, "Eclipse Modeling Framework");
        }));

        Project replayed = new InMemoryProject();
        replayed.addElement(com.humanfactor.emf.repository.model.ModelElement.create(bookId, "Book")); // pre-existing book
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }
}
