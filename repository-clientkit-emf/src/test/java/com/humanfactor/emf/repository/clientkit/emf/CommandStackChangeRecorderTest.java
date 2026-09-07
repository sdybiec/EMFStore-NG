package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;

import org.eclipse.emf.common.command.AbstractCommand;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.CommandStack;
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

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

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
    private CommandStack stack;
    private ProjectSpace ps;

    @BeforeEach
    void setUp() {
        EPackage library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("cmd.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "book");
        resource.getContents().add(book);

        stack = new BasicCommandStack();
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
        assertEquals("EMF", ((AttributeOperation) ps.pendingOperations().get(0)).newValue());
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

    @Test
    void singleEditCommandIsNotWrappedInASingletonComposite() {
        stack.execute(command(() -> book().eSet(title, "EMF")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        assertInstanceOf(AttributeOperation.class, ops.get(0)); // recorded as-is, no composite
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
        assertEquals("half", ((AttributeOperation) afterFailure.get(0)).newValue());

        stack.execute(command(() -> book().eSet(subtitle, "next")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size(),
                "the failed command's edit and the next command's edit are two entries: " + ops);
        assertInstanceOf(AttributeOperation.class, ops.get(1),
                "the next command produced one edit, so it is one operation — if this is a composite, the failed "
                        + "command's leftovers were swept into it");
        assertEquals("next", ((AttributeOperation) ops.get(1)).newValue());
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
     * run two ordinary commands in a row. {@link NestingAwareCommandStack} supplies the missing fact — that an outer
     * execute is still in progress — which is the same answer EMFStore's {@code EMFStoreBasicCommandStack} reaches
     * with its {@code currentCommand} field.
     */
    @Test
    void oneUserCommandThatRunsANestedCommandBecomesOneEntry() {
        CommandStack nesting = new NestingAwareCommandStack();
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

    @Test
    void separateCommandsAreRecordedAsSeparateOperations() {
        stack.execute(command(() -> book().eSet(title, "v1")));
        stack.execute(command(() -> book().eSet(title, "v2")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size());
        assertEquals("v1", ((AttributeOperation) ops.get(0)).newValue());
        assertEquals("v2", ((AttributeOperation) ops.get(1)).newValue());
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
