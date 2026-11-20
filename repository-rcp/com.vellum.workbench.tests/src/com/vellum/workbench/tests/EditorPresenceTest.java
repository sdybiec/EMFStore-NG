package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.VellumReflectiveItemProviderAdapterFactory;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.emf.EditorPresence;
import com.vellum.workbench.emf.EditorPresence.Location;
import com.vellum.workbench.emf.VellumModelUri;
import com.vellum.workbench.emf.WorkbenchMetamodels;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.providers.WorkspaceViewEditor;
import java.nio.file.Files;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.FeatureMapEntryWrapperItemProvider;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.jface.viewers.StructuredSelection;
import org.junit.Before;
import org.junit.Test;

/**
 * <b>Where a selection puts the user</b>: the element selected in a model editor, the row selected in the Model
 * Explorer. Editors used to announce nothing, so nobody could see which part of a model anyone was on. The selection
 * listener only hands this to {@code PresenceService.announceHere}; what lies within what is {@code PresenceRollupTest}'s.
 */
public final class EditorPresenceTest {

    private EObject library;
    private EObject book;
    private ProjectSpaceView onServer;
    private ProjectSpaceView local;

    /** A Gutenberg-shaped library in a {@code vellum:} resource, as a generated editor holds it. */
    @SuppressWarnings("unchecked")
    @Before
    public void aLibraryInAVellumResource() throws Exception {
        MetamodelRegistry registry = new MetamodelRegistry();
        new SampleLibrary().register(registry);
        EPackage pkg = registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow();
        ResourceSet resources = new ResourceSetImpl();
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("*", new XMIResourceFactoryImpl());
        XMIResource resource = (XMIResource) resources.createResource(
                VellumModelUri.of("p-uri", "Gutenberg Library", SampleLibrary.LIBRARY_NS));
        library = EcoreUtil.create((EClass) pkg.getEClassifier("Library"));
        resource.getContents().add(library);
        resource.setID(library, "lib");
        book = EcoreUtil.create((EClass) pkg.getEClassifier("Book"));
        ((EList<EObject>) library.eGet(library.eClass().getEStructuralFeature("borrowedBooks"))).add(book);
        resource.setID(book, "b0");

        WorkspaceView workspace = WorkspaceView.atRoot(Files.createTempDirectory("editor-presence"));
        workspace.restore();
        onServer = workspace.addProject(new ProjectSpaceHandle("p-server", "server", new ServerRef("s1"), null, null),
                ProjectState.CHECKED_OUT);
        local = workspace.addProject(new ProjectSpaceHandle("p-local", "local", null, null, null), ProjectState.LOCAL);
    }

    private static Location at(Object part, Object selected) {
        return EditorPresence.locate(part, new StructuredSelection(selected));
    }

    @Test
    public void aGeneratedEditorsElementIsInTheProjectItsUriNames() {
        assertEquals(new Location("p-uri", ModelElementId.fromString("b0")), at(null, book));
    }

    @Test
    public void anEditorThatSaysWhichProjectItEditsIsBelieved() {
        WorkspaceViewEditor reflective = new WorkspaceViewEditor() {
            @Override public void reloadIfShowing(String projectId) {
            }

            @Override public String editingProjectId() {
                return "p-editor";
            }
        };
        assertEquals(new Location("p-editor", ModelElementId.fromString("lib")), at(reflective, library));
    }

    /** A borrowed book's row is a wrapper round a feature-map entry; the user is on the book. */
    @Test
    public void aFeatureMapRowIsItsElement() {
        ComposedAdapterFactory factory = new ComposedAdapterFactory();
        factory.addAdapterFactory(new VellumReflectiveItemProviderAdapterFactory());
        try {
            Object row = null;
            ITreeItemContentProvider tree =
                    (ITreeItemContentProvider) factory.adapt(library, ITreeItemContentProvider.class);
            for (Object child : tree.getChildren(library)) {
                if (child instanceof FeatureMapEntryWrapperItemProvider) {
                    row = child;
                }
            }
            assertEquals(new Location("p-uri", ModelElementId.fromString("b0")), at(null, row));
        } finally {
            factory.dispose();
        }
    }

    @Test
    public void theModelExplorersRowsAreLocationsToo() {
        ModelElementId node = ModelElementId.fromString("model-node");
        DirNode model = new DirNode(node, "Gutenberg Library", NodeKind.MODEL, "Gutenberg Library");

        assertEquals(new Location("p-server", node), at(null, new StructuredEntry(onServer, model)));
        assertEquals(new Location("p-server", null), at(null, onServer));
        assertNull("a local project has no presence", at(null, new StructuredEntry(local, model)));
        assertNull(at(null, local));
    }

    @Test
    public void aSelectionThatSaysNothingLeavesTheLastLocation() {
        assertNull("several at once", EditorPresence.locate(null, new StructuredSelection(List.of(book, library))));
        assertNull("not a model element", at(null, "text"));
        EObject loose = EcoreUtil.create(book.eClass());
        assertNull("in no resource, so with no id", at(null, loose));
    }

    /**
     * Start-up wires both halves: editors' selections reach presence, and the rollup knows what the workbench's
     * metamodels contain, so a peer on a borrowed book reaches the library's model row.
     */
    @Test
    public void startUpListensToEditorsAndTellsTheRollupWhatModelsContain() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (!EditorPresence.isListening()
                || !WorkbenchMetamodels.registry().isRegistered(SampleLibrary.LIBRARY_NS)
                || !PresenceService.get().containment().isContainment("Library", "borrowedBooks")) {
            assertTrue("start-up never installed the editors' presence listener, or never gave the rollup the "
                    + "workbench's containment", System.currentTimeMillis() < deadline);
            Thread.sleep(100);
        }
    }
}
