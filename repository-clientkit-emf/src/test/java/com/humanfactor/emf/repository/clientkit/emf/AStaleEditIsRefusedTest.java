package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.RemoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.junit.jupiter.api.Test;

/**
 * <b>An edit made in a copy that no longer matches its project is refused, not applied over what the project
 * holds.</b> See {@link StaleEditException} for the lost update this closes, measured in the workbench.
 *
 * <p>The fixture is the one an editor has: a project space, and a model materialized from it, recorded over. A
 * "remote commit" is then applied to the space's project alone, as the auto-update does, leaving the copy stale. The
 * user's next edit in the copy is the subject.
 *
 * <p>Each recorder delivers a refusal its own way, and each is asserted that way. The command recorder must never
 * throw at its stack, so it reports to its recording-failure sink; the other two throw to whoever made the edit.
 * Every refusal leaves the space as the remote commit left it, with nothing pending.
 *
 * <p>And the refusal is narrow. An edit to something the remote commit did not touch still records, a stale copy
 * notwithstanding. An undo of a refused command reverts the copy and records nothing.
 */
class AStaleEditIsRefusedTest {

    private static final EmfModelMapper MAPPER = new EmfModelMapper();
    private static final EPackage PKG;
    private static final EReference WRITERS;
    private static final EReference NOTES;
    private static final EAttribute NAME;
    private static final EAttribute AGE;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("stale");
        PKG.setNsURI("http://example.org/a-stale-edit-is-refused");
        PKG.setNsPrefix("stale");
        EClass writer = f.createEClass();
        writer.setName("Writer");
        NAME = f.createEAttribute();
        NAME.setName("name");
        NAME.setEType(EcorePackage.Literals.ESTRING);
        writer.getEStructuralFeatures().add(NAME);
        AGE = f.createEAttribute();
        AGE.setName("age");
        AGE.setEType(EcorePackage.Literals.EINT); // never set in the seed: the project omits it, EMF reports 0
        writer.getEStructuralFeatures().add(AGE);
        EClass note = f.createEClass();
        note.setName("Note");
        NOTES = f.createEReference();
        NOTES.setName("notes");
        NOTES.setEType(note);
        NOTES.setContainment(true);
        NOTES.setUpperBound(-1);
        writer.getEStructuralFeatures().add(NOTES);
        EClass library = f.createEClass();
        library.setName("Library");
        WRITERS = f.createEReference();
        WRITERS.setName("writers");
        WRITERS.setEType(writer);
        WRITERS.setContainment(true);
        WRITERS.setUpperBound(-1);
        library.getEStructuralFeatures().add(WRITERS);
        PKG.getEClassifiers().add(writer);
        PKG.getEClassifiers().add(note);
        PKG.getEClassifiers().add(library);
    }

    // --- the command recorder: reports, never throws -------------------------------------------------------------

    @Test
    void theCommandRecorderRefusesAnEditOverARemoteChangeAndReportsIt() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        CommandStackChangeRecorder recorder = copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        copy.execute(SetCommand.create(copy.domain, copy.writer("w2"), NAME, "the user's name"));

        StaleEditException refused = assertInstanceOf(StaleEditException.class, single(reported));
        assertEquals(1, recorder.recordingFailures());
        assertTrue(String.join("\n", refused.differences()).contains("the peer's name"),
                "the refusal says what the project holds: " + refused.differences());
        assertTrue(String.join("\n", refused.differences()).contains("Writer2"),
                "and what the edit assumed it held: " + refused.differences());
        copy.assertTheSpaceKeptTheRemoteChange();
    }

    @Test
    void undoingARefusedCommandRevertsTheCopyAndRecordsNothing() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        CommandStackChangeRecorder recorder = copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");
        copy.execute(SetCommand.create(copy.domain, copy.writer("w2"), NAME, "the user's name"));

        copy.stack.undo();

        assertEquals("Writer2", copy.writer("w2").eGet(NAME), "undo reverts the copy to what it showed");
        assertEquals(1, recorder.recordingFailures(), "undoing a refused command is not a second refusal");
        copy.assertTheSpaceKeptTheRemoteChange();
    }

    @Test
    void theCommandRecorderStillRecordsAnEditTheRemoteChangeDidNotTouch() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        copy.execute(SetCommand.create(copy.domain, copy.writer("w3"), NAME, "the user's name"));

        assertEquals(List.of(), reported, "an edit to a writer the peer did not touch is not stale");
        assertEquals(1, copy.space.pendingOperations().size());
        assertEquals("the user's name", copy.spaceName("w3"));
        assertEquals("the peer's name", copy.spaceName("w2"), "and the remote change is still there");
    }

    /**
     * A reorder recorded in a stale list is refused too, and that is a deliberate choice rather than a necessity.
     * Moves fall back to the recorded element when positions no longer line up, so applying this one would not have
     * moved the wrong writer, and the peer's reorder would have survived. But the user placed the writer relative to
     * positions their editor showed and the project no longer has, so what they asked for is not well defined there.
     */
    @Test
    void aReorderInAListTheRemoteChangeReorderedIsRefused() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        new MReferenceMoveOperation(id("lib"), "writers", id("w4"), 3, 0).apply(copy.space.project());

        copy.execute(MoveCommand.create(copy.domain, copy.library(), WRITERS, copy.writer("w1"), 3));

        assertInstanceOf(StaleEditException.class, single(reported));
        assertEquals(List.of(id("w4"), id("w1"), id("w2"), id("w3")),
                copy.space.project().element(id("lib")).references("writers"), "the peer's order is kept");
        assertTrue(copy.space.pendingOperations().isEmpty());
    }

    /** Deleting a writer the peer renamed would delete a version of it the user never saw: refused. */
    @Test
    void deletingAnElementTheRemoteChangeEditedIsRefused() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        copy.execute(RemoveCommand.create(copy.domain, copy.library(), WRITERS, copy.writer("w2")));

        assertInstanceOf(StaleEditException.class, single(reported));
        copy.assertTheSpaceKeptTheRemoteChange();
    }

    /**
     * The check must not refuse an edit that fits. A delete carries the subtree it removes, and reversing a delete
     * re-creates all of it, so a probe that copied only the elements the operation names as involved would see a
     * re-created note the project "did not have" and refuse every delete of an element with children. Writer w3
     * contains a note, so this delete is a subtree; it fits, and must record.
     *
     * <p>The first version of this test deleted a writer with no children, so the carried elements were only the
     * one named anyway, and removing the guard left it green. Measured by that falsification, not assumed.
     */
    @Test
    void deletingAnElementThatMatchesTheProjectRecords() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        copy.execute(RemoveCommand.create(copy.domain, copy.library(), WRITERS, copy.writer("w3")));

        assertEquals(List.of(), reported);
        assertTrue(!copy.space.project().contains(id("w3")), "the delete reached the project");
        assertTrue(!copy.space.project().contains(id("n3")), "with the note it contained");
        assertEquals("the peer's name", copy.spaceName("w2"));
    }

    /**
     * An attribute that was never set is absent from the project, while EMF reports its default as the value an edit
     * replaced. Taken literally that is a mismatch, and the first version of the check refused this edit: the
     * workbench's generated-editor tests caught it, on a book's unset page count. Absent and the feature's default are
     * the same value, and this must record.
     */
    @Test
    void anEditToAnAttributeThatWasNeverSetIsNotStale() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        copy.execute(SetCommand.create(copy.domain, copy.writer("w3"), AGE, 40));

        assertEquals(List.of(), reported, "an unset attribute's default was taken for a stale value");
        assertEquals(40, copy.space.project().element(id("w3")).getAttribute("age"));
    }

    /** But a value the project does hold is compared exactly: the default never stands in for a peer's value. */
    @Test
    void anEditOverARemoteValueForAnAttributeTheCopyLeftUnsetIsRefused() {
        Copy copy = new Copy();
        List<RuntimeException> reported = new ArrayList<>();
        copy.commandRecorder(reported);
        new AttributeOperation(id("w3"), "age", null, 30).apply(copy.space.project());

        copy.execute(SetCommand.create(copy.domain, copy.writer("w3"), AGE, 40));

        assertInstanceOf(StaleEditException.class, single(reported));
        assertEquals(30, copy.space.project().element(id("w3")).getAttribute("age"), "the peer's age is kept");
    }

    // --- the notification and transactional recorders: thrown to whoever made the edit ----------------------------

    @Test
    void theNotificationRecorderThrowsTheRefusalAtTheEdit() {
        Copy copy = new Copy();
        new NotificationChangeRecorder(copy.model).install(() -> copy.space);
        copy.remotelyRename("w2", "Writer2", "the peer's name");

        assertThrows(StaleEditException.class, () -> copy.writer("w2").eSet(NAME, "the user's name"));

        copy.assertTheSpaceKeptTheRemoteChange();
    }

    @Test
    void theTransactionalRecorderThrowsTheRefusalAtTheCommit() {
        Copy copy = new Copy();
        TransactionalChangeRecorder recorder = new TransactionalChangeRecorder(copy.model);
        recorder.install(() -> copy.space);
        List<Notification> transaction = new ArrayList<>();
        copy.model.eAdapters().add(new EContentAdapter() {
            @Override
            public void notifyChanged(Notification notification) {
                super.notifyChanged(notification);
                transaction.add(notification);
            }
        });
        copy.remotelyRename("w2", "Writer2", "the peer's name");
        copy.writer("w2").eSet(NAME, "the user's name");

        assertThrows(StaleEditException.class, () -> recorder.recordTransaction(List.copyOf(transaction)));

        copy.assertTheSpaceKeptTheRemoteChange();
    }

    // ---------------------------------------------------------------------------------------------------------

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static RuntimeException single(List<RuntimeException> reported) {
        assertEquals(1, reported.size(), "exactly one refusal was reported: " + reported);
        return reported.get(0);
    }

    /** A space holding a library of four writers, and a copy of it materialized as an editor does. */
    private static final class Copy {
        final ProjectSpace space = new ProjectSpace("p", MAPPER.toProject(seeded()));
        final XMIResource model = MAPPER.toResource(EmfModelMapper.domainOnly(space.project()), PKG,
                MAPPER.newResourceSet(PKG), URI.createURI("copy.xmi"));
        final VellumCommandStack stack = new VellumCommandStack();
        final AdapterFactoryEditingDomain domain =
                new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack);

        CommandStackChangeRecorder commandRecorder(List<RuntimeException> reported) {
            CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(model, stack);
            recorder.onRecordingFailure(reported::add);
            recorder.install(() -> space);
            return recorder;
        }

        /** A remote commit, as the auto-update applies it: to the space's project only, never to the copy. */
        void remotelyRename(String writer, String from, String to) {
            new AttributeOperation(id(writer), "name", from, to).apply(space.project());
        }

        void execute(org.eclipse.emf.common.command.Command command) {
            assertTrue(command.canExecute(), "the command must be executable: " + command);
            stack.execute(command);
        }

        EObject library() {
            return model.getEObject("lib");
        }

        EObject writer(String id) {
            return model.getEObject(id);
        }

        Object spaceName(String writer) {
            return space.project().element(id(writer)).getAttribute("name");
        }

        void assertTheSpaceKeptTheRemoteChange() {
            assertEquals("the peer's name", spaceName("w2"), "the refused edit overwrote the remote change");
            assertTrue(space.pendingOperations().isEmpty(), "a refused edit was recorded: " + space.pendingOperations());
        }

        private static XMIResource seeded() {
            XMIResource resource = (XMIResource) MAPPER.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
            EObject library = EcoreUtil.create((EClass) PKG.getEClassifier("Library"));
            resource.setID(library, "lib");
            resource.getContents().add(library);
            for (int i = 1; i <= 4; i++) {
                EObject writer = EcoreUtil.create(WRITERS.getEReferenceType());
                writer.eSet(NAME, "Writer" + i);
                writers(library).add(writer);
                resource.setID(writer, "w" + i);
                if (i == 3) {
                    EObject note = EcoreUtil.create(NOTES.getEReferenceType());
                    notes(writer).add(note);
                    resource.setID(note, "n3");
                }
            }
            return resource;
        }

        @SuppressWarnings("unchecked")
        private static EList<EObject> writers(EObject library) {
            return (EList<EObject>) library.eGet(WRITERS);
        }

        @SuppressWarnings("unchecked")
        private static EList<EObject> notes(EObject writer) {
            return (EList<EObject>) writer.eGet(NOTES);
        }
    }
}
