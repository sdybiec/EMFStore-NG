package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>A workspace opens each project space over the projection it was given, and the pending log replays onto it.</b>
 * Slice 2 of the shared-model work: where the workbench's spaces start holding a live model rather than a neutral
 * one.
 *
 * <p>Every live space in a workspace is built in one place, the store's open, from a snapshot and a pending log; a
 * create-local, a checkout and a share all write a snapshot and close their space. So the projection is applied there,
 * to the snapshot's base before the replay. The test that matters is the second: edits recorded in one opening are
 * replayed onto the projected project in the next, and come out equal to what was recorded.
 */
class AWorkspaceOpensItsSpacesThroughItsProjectionTest {

    private static final EPackage PKG;
    private static final EClass NOTE;
    private static final EAttribute TEXT;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("proj");
        PKG.setNsURI("http://example.org/workspace-projection");
        PKG.setNsPrefix("proj");
        NOTE = f.createEClass();
        NOTE.setName("Note");
        TEXT = f.createEAttribute();
        TEXT.setName("text");
        TEXT.setEType(EcorePackage.Literals.ESTRING);
        NOTE.getEStructuralFeatures().add(TEXT);
        PKG.getEClassifiers().add(NOTE);
    }

    @TempDir
    Path root;

    @Test
    void aSpaceOpensOverItsProjectionAndThePendingLogReplaysOntoIt() {
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        Project base = seeded();
        workspace.createLocal("p", "p", base);
        List<ProjectSpace> opened = new ArrayList<>();
        workspace.useProjection(new ProjectProjection() {
            @Override
            public Project project(Project snapshot) {
                return StructuredEmfProject.of(snapshot, List.of(PKG));
            }

            @Override
            public void opened(ProjectSpace space) {
                opened.add(space);
            }
        });

        ProjectSpaceView node = workspace.project("p").orElseThrow();
        ProjectSpace first = node.open();
        StructuredEmfProject structured = assertInstanceOf(StructuredEmfProject.class, first.project());
        assertEquals(List.of(first), opened, "opened() is told of the space once it is complete");
        assertEquals(ProjectDigest.canonicalForm(base), ProjectDigest.canonicalForm(structured));

        // An edit on the live model, recorded: it goes to the durable pending log.
        XMIResource live = structured.resourceFor(PKG);
        assertNotNull(live, "the space's model has no live resource");
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(live);
        recorder.install(() -> first);
        live.getEObject("n1").eSet(TEXT, "edited in the live model");
        assertEquals(1, first.pendingOperations().size());
        recorder.uninstall();
        String edited = ProjectDigest.canonicalForm(first.project());
        node.close();

        // Reopened: the snapshot is projected, then the pending log is replayed onto the projected project.
        ProjectSpace second = workspace.project("p").orElseThrow().open();
        StructuredEmfProject reopened = assertInstanceOf(StructuredEmfProject.class, second.project());
        assertEquals(edited, ProjectDigest.canonicalForm(reopened), "the replay onto the projection lost the edit");
        assertEquals("edited in the live model", reopened.resourceFor(PKG).getEObject("n1").eGet(TEXT),
                "the replayed edit is not in the reopened live model");
        assertEquals(1, second.pendingOperations().size(), "the edit is still pending after the reopen");
        assertSame(second, opened.get(opened.size() - 1));
        workspace.project("p").orElseThrow().close();
    }

    @Test
    void withoutAProjectionASpaceOpensNeutral() {
        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        workspace.createLocal("p", "p", seeded());

        ProjectSpaceView node = workspace.project("p").orElseThrow();
        assertInstanceOf(InMemoryProject.class, node.open().project(), "the default changed what a space holds");
        assertTrue(node.open().project().contains(ModelElementId.fromString("n1")));
        node.close();
    }

    private static Project seeded() {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
        EObject note = EcoreUtil.create(NOTE);
        note.eSet(TEXT, "the original");
        resource.getContents().add(note);
        resource.setID(note, "n1");
        return mapper.toStructuredProject(resource, "Notes", PKG.getNsURI());
    }
}
