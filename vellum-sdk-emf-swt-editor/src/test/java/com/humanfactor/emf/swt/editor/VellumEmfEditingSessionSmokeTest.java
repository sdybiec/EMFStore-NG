package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.command.Command;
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
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.edit.provider.ItemProviderAdapter;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless smoke test for the SWT-free integration spine. Proves the one thing the whole editor rests on — an EMF
 * command-stack edit is recorded into the Vellum {@link ProjectSpace}'s pending change package — plus undo collapse
 * and the {@link TimeTravel} reconstruction, all with no display. Mirrors the kit's own
 * {@code CommandStackChangeRecorderTest} set-up (dynamic Ecore metamodel, ID'd element, empty ProjectSpace).
 */
class VellumEmfEditingSessionSmokeTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EClass bookClass;
    private EStructuralFeature title;
    private XMIResource resource;
    private ProjectSpace space;
    private VellumEmfEditingSession session;

    @BeforeEach
    void setUp() {
        EPackage lib = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(lib);
        resource = (XMIResource) rs.createResource(URI.createURI("book.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "book");
        resource.getContents().add(book);

        space = new ProjectSpace("p", new InMemoryProject());
        session = new VellumEmfEditingSession(space, resource); // installs the recorder
    }

    /** Closed, as a host closes it: an open session also holds the process's change-tree labels (SessionLabels). */
    @AfterEach
    void closeSession() {
        session.close();
    }

    private EObject book() {
        return resource.getEObject("book");
    }

    /**
     * The session adapts a dynamic object through {@link VellumReflectiveItemProviderAdapterFactory}, so a dynamic
     * model's feature-map rows can be deleted here; EMF's own reflective factory throws on them. The behaviour is
     * {@code AFeatureMapRowOfADynamicModelCanBeRemovedTest}'s, in repository-clientkit-emf; this is the wiring.
     */
    @Test
    void aDynamicObjectIsAdaptedByTheFactoryThatCanRemoveAFeatureMapRow() {
        Object provider = session.adapterFactory().adapt(book(), ITreeItemContentProvider.class);

        assertInstanceOf(VellumReflectiveItemProviderAdapterFactory.class,
                ((ItemProviderAdapter) provider).getAdapterFactory());
    }

    @Test
    void editThroughTheCommandStackIsRecordedToTheProjectSpace() {
        Command set = SetCommand.create(session.editingDomain(), book(), title, "EMF");
        session.commandStack().execute(set);

        assertTrue(space.hasPendingOperations(), "the edit should mark the project dirty");
        List<AbstractOperation> ops = space.pendingOperations();
        assertEquals(1, ops.size());
        AttributeOperation attr = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertEquals("EMF", attr.newValue());
        assertTrue(session.millisSinceLastEdit() < 60_000, "the edit timestamp feeds the admission guard");
    }

    /**
     * The session's own adapter factory must adapt the {@link org.eclipse.emf.ecore.resource.Resource} it was built
     * around, because that resource is what the editor sets as its tree viewer's input.
     *
     * <p>Written after a falsification found nothing guarding it. {@code ReflectiveEditorAdapterFactoryTest} in
     * repository-clientkit-emf documents this crash and its fix — but it <b>builds its own</b>
     * {@code ComposedAdapterFactory} in the test body, so it demonstrates EMF's behaviour rather than pinning this
     * class's wiring. Deleting the {@code ResourceItemProviderAdapterFactory} line from the constructor here — the
     * exact "Failed to create the part's controls" defect — left that test passing 2/2. A guard that retypes the
     * fix cannot notice the fix being removed; only one holding the production object can.
     */
    @Test
    void theSessionsAdapterFactoryAdaptsTheResourceTheEditorShowsIt() {
        ITreeItemContentProvider provider = (ITreeItemContentProvider)
                session.adapterFactory().adapt(resource, ITreeItemContentProvider.class);

        // Asserted separately so the failure names the wiring rather than an NPE two lines later. Removing the
        // ResourceItemProviderAdapterFactory from the constructor lands here: the registry-backed composition has
        // nothing that adapts a Resource and returns null. (In the RCP runtime, where the registry does supply a
        // factory for EObject, the same gap surfaces as the ClassCastException this crash was first reported as.)
        assertNotNull(provider, "nothing in the session's ComposedAdapterFactory adapts a Resource, so the editor's "
                + "tree viewer has no content provider for its own input — check that the constructor still adds a "
                + "ResourceItemProviderAdapterFactory");

        // What AdapterFactoryContentProvider.getElements(resource) does when the viewer input is the resource.
        assertEquals(List.of(book()), List.copyOf(provider.getElements(resource)),
                "the tree's top-level elements must be the resource's root objects");
    }

    /**
     * Edit then undo leaves nothing pending — and now leaves nothing to canonize either.
     *
     * <p>The assertion is unchanged; what it proves is not. It used to hold because the inverse was recorded and
     * {@code canonizePending} annihilated the adjacent pair, so the same green covered "the pair cancelled" and
     * "the entry was removed". The recorder pops the command's entry now, so this passes without any cancellation
     * having to be sound — see {@code CommandStackChangeRecorderTest}, which asserts the mechanism directly.
     */
    @Test
    void undoLeavesNothingPending() {
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book(), title, "EMF"));
        session.undo();

        assertFalse(space.hasPendingOperations(), "edit-then-undo should leave nothing pending");
    }

    @Test
    void timeTravelReconstructsAPastVersionAndRoundTrips() {
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book(), title, "EMF"));
        List<AbstractOperation> recorded = List.copyOf(space.pendingOperations()); // the ops v1 -> v2

        Project head = mapper.toProject(resource); // book.title = "EMF"
        VersionId v1 = VersionId.of("v1");
        VersionId v2 = VersionId.of("v2");
        TimeTravel timeTravel = new TimeTravel(new FakeHistory(recorded), "p");

        Project base = timeTravel.stateAt(head, v2, v1); // reverse the recorded ops -> title unset
        assertNotEquals(head, base, "reconstructing an earlier version must change the model");

        Project forward = timeTravel.applyForward(base, v1, v2); // re-apply -> back to head
        assertEquals(head, forward, "apply-then-reverse must round-trip exactly (operations are invertible)");
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/swt-editor-test");
        lib.setNsPrefix("lib");
        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute t = f.createEAttribute();
        t.setName("title");
        t.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(t);
        lib.getEClassifiers().add(bookClass);
        this.title = t;
        return lib;
    }

    /**
     * {@code revertToBase} discards every pending edit, and is the one destructive verb on this class.
     *
     * <p>Written because a sweep for public methods with no call site found it had neither a caller nor a test — an
     * SDK verb that throws away a user's uncommitted work, and nothing anywhere had ever run it. Its two siblings
     * ({@code undo}, {@code redo}) are exercised above. The gap is the point: <b>a capability offered to embedders is
     * still shipped code</b>, and "no production caller" is a reason it needs a test, not a reason it can go without
     * one — nothing else will notice if it stops working.
     */
    @Test
    void revertToBaseDiscardsEveryPendingEdit() {
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book(), title, "first"));
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book(), title, "second"));
        assertFalse(space.pendingOperations().isEmpty(), "the two edits should be pending before the revert");

        session.revertToBase();

        assertEquals(List.of(), space.pendingOperations(), "revertToBase must leave nothing pending");
        assertFalse(space.hasPendingOperations(), "and the project must no longer report itself dirty");
    }

    /** A HistoryGateway that returns a fixed change set for {@code changesBetween}; the rest is unused here. */
    private record FakeHistory(List<AbstractOperation> changes) implements HistoryGateway {
        @Override
        public List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to) {
            return changes;
        }

        @Override
        public List<HistoryEntry> history(String projectId, String branch) {
            return List.of();
        }

        @Override
        public List<String> branches(String projectId) {
            return List.of();
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return null;
        }

        @Override
        public void tag(String projectId, VersionId version, String name) {
        }

        @Override
        public boolean removeTag(String projectId, String name) {
            return false;
        }

        @Override
        public Map<String, VersionId> tags(String projectId) {
            return Map.of();
        }
    }
}
