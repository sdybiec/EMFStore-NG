package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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

    private EObject book() {
        return resource.getEObject("book");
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

    @Test
    void undoCanonizesTheEditAway() {
        session.commandStack().execute(SetCommand.create(session.editingDomain(), book(), title, "EMF"));
        session.undo(); // records the inverse; canonizePending annihilates the adjacent pair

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
