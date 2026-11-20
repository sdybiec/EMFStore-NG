package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.emf.EditorTreePresence;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.emf.VellumModelUri;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.emf.common.ui.viewer.IViewerProvider;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

/**
 * <b>A model editor's tree shows who else is on each element</b>: "◂ alice" after the element a peer is on, and
 * "alice inside" on a collapsed row that holds it. The rules are {@link EditorTreePresence#suffixFor}'s; the wiring is
 * that both kinds of editor, generated and reflective, have their trees decorated when they are shown.
 */
public class EditorTreePresenceTest extends WorkbenchBotTest {

    private static final Instant NOW = Instant.parse("2026-11-20T16:00:00Z");

    private EObject library;
    private EObject book;
    private EObject writer;

    /** A library holding a borrowed book through a feature map's member, and a writer, in a {@code vellum:} resource. */
    @SuppressWarnings("unchecked")
    @Before
    public void aLibrary() {
        MetamodelRegistry registry = new MetamodelRegistry();
        new SampleLibrary().register(registry);
        EPackage pkg = registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow();
        ResourceSet resources = new ResourceSetImpl();
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("*", new XMIResourceFactoryImpl());
        XMIResource resource = (XMIResource) resources.createResource(
                VellumModelUri.of("p1", "Gutenberg Library", SampleLibrary.LIBRARY_NS));
        library = EcoreUtil.create((EClass) pkg.getEClassifier("Library"));
        resource.getContents().add(library);
        resource.setID(library, "lib");
        book = EcoreUtil.create((EClass) pkg.getEClassifier("Book"));
        ((EList<EObject>) library.eGet(library.eClass().getEStructuralFeature("borrowedBooks"))).add(book);
        resource.setID(book, "b0");
        writer = EcoreUtil.create((EClass) pkg.getEClassifier("Writer"));
        ((EList<EObject>) library.eGet(library.eClass().getEStructuralFeature("writers"))).add(writer);
        resource.setID(writer, "w0");
    }

    private static Presence at(String user, String pointer) {
        return new Presence(user, ModelElementId.fromString(pointer), NOW);
    }

    @Test
    public void aPeersElementIsMarked() {
        List<Presence> others = List.of(at("alice", "b0#12")); // a caret within the book is on the book
        assertEquals("◂ alice", EditorTreePresence.suffixFor(book, true, others));
        assertNull("nobody is on the writer", EditorTreePresence.suffixFor(writer, true, others));
    }

    /** Collapsed, a row says who is inside it, so they can be found; expanded, their own rows say it. */
    @Test
    public void aCollapsedRowSaysWhoIsInside() {
        List<Presence> others = List.of(at("alice", "b0"), at("bob", "lib"), at("carol", "w0"));
        assertEquals("◂ bob; alice, carol inside", EditorTreePresence.suffixFor(library, true, others));
        assertEquals("◂ bob", EditorTreePresence.suffixFor(library, false, others));
    }

    /** The top of a generated editor's tree is the resource: collapsed, it says who is anywhere in the model. */
    @Test
    public void aCollapsedResourceRowSaysWhoIsInIt() {
        List<Presence> others = List.of(at("bob", "lib"), at("alice", "b0"), at("dave", "not-in-this-model"));
        assertEquals("alice, bob inside", EditorTreePresence.insideResource(library.eResource(), true, others));
        assertNull("expanded, its rows say it", EditorTreePresence.insideResource(library.eResource(), false, others));
    }

    /**
     * After the label when it fits; otherwise pinned to the visible edge over the label's tail, never off-screen, with
     * an ellipsis just before it saying the label was cut. Widths: suffix 60, ellipsis 12, tree edge at 400.
     */
    @Test
    public void aSuffixThatWouldLandPastTheEdgeIsPinnedToItAfterAnEllipsis() {
        assertEquals(new EditorTreePresence.Placement(108, false, -1),
                EditorTreePresence.place(20, 100, 60, 12, 400));
        assertEquals("a label running past the edge, like a vellum: URI",
                new EditorTreePresence.Placement(336, true, 324), EditorTreePresence.place(20, 900, 60, 12, 400));
        assertEquals("only just too long", new EditorTreePresence.Placement(336, true, 324),
                EditorTreePresence.place(20, 330, 60, 12, 400));
        assertEquals("a tree narrower than the block starts it where the label does",
                new EditorTreePresence.Placement(32, true, 20), EditorTreePresence.place(20, 300, 60, 12, 50));
    }

    @Test
    public void anElementOutsideAnIdentifiedResourceIsNotMarked() {
        EObject loose = EcoreUtil.create(book.eClass());
        assertNull(EditorTreePresence.suffixFor(loose, true, List.of(at("alice", "b0"))));
    }

    /** Both kinds of model editor have their trees decorated once they are shown. */
    @Test
    public void bothKindsOfEditorAreDecorated() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = "editor-tree-presence-" + System.nanoTime();
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        // One kind of editor at a time: a live model is edited in one kind of editor at once.
        for (boolean useGenerated : new boolean[] {true, false}) {
            AtomicReference<IEditorPart> editor = new AtomicReference<>();
            onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                try {
                    editor.set(useGenerated
                            ? new ModelEditorOpener().open(page, projectId, "Extended Library",
                                    EXTLibraryPackage.eNS_URI, null)
                            : new ModelEditorOpener().openReflective(page, new ReflectiveModelEditorInput(
                                    projectId, "Extended Library", EXTLibraryPackage.eNS_URI)));
                } catch (Exception opening) {
                    throw new IllegalStateException(opening);
                }
            });
            try {
                bot.waitUntil(new DefaultCondition() {
                    @Override
                    public boolean test() {
                        return onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () ->
                                EditorTreePresence.isDecorating(treeOf(editor.get())));
                    }

                    @Override
                    public String getFailureMessage() {
                        return editor.get().getSite().getId() + "'s tree was never decorated";
                    }
                });
            } finally {
                onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () ->
                        editor.get().getSite().getPage().closeEditor(editor.get(), false));
            }
        }
    }

    /**
     * With someone present, the real painter pins their names over the resource row's overlong label, and hovering
     * the row then shows the full label. Once they leave, the row is no longer cut, hovering clears the tooltip this
     * set, and a tooltip the editor set itself is left alone. Presence is simulated through
     * {@code PresenceService.simulate}, so the painting, the mark it leaves and the hover are all the real ones.
     */
    @Test
    public void hoveringACutLabelShowsItInFull() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = "editor-tree-tooltip-" + System.nanoTime();
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);
        AutoCloseable alice = PresenceService.get().simulate(projectId, List.of(at("alice", "w1")));
        AtomicReference<IEditorPart> editor = new AtomicReference<>();
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            try {
                editor.set(new ModelEditorOpener().open(PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                        .getActivePage(), projectId, "Extended Library", EXTLibraryPackage.eNS_URI, null));
            } catch (Exception opening) {
                throw new IllegalStateException(opening);
            }
        });
        try {
            bot.waitUntil(new DefaultCondition() {
                @Override
                public boolean test() {
                    return onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () ->
                            EditorTreePresence.isDecorating(treeOf(editor.get())));
                }

                @Override
                public String getFailureMessage() {
                    return "the generated editor's tree was never decorated";
                }
            });
            String[] present = hoverTheResourceRow(editor.get());
            assertEquals("hovering the row its names cut off shows the full label", present[1], present[0]);

            // Let every repaint already queued land while alice is still here, so it leaves the row marked cut. A
            // stray expose after she left would otherwise clear the mark on its own: one arrived from GTK's loop when
            // this was first written, and the test passed with the presence-driven repaint removed.
            settle();
            settle();
            alice.close();
            // No forced repaint here: the tree must repaint because presence changed, or the row stays marked cut.
            bot.waitUntil(new DefaultCondition() {
                @Override
                public boolean test() {
                    return onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () -> {
                        Tree tree = treeOf(editor.get());
                        org.eclipse.swt.graphics.Rectangle bounds = tree.getItem(0).getBounds();
                        hover(tree, bounds.x + 2, bounds.y + bounds.height / 2);
                        return tree.getToolTipText() == null;
                    });
                }

                @Override
                public String getFailureMessage() {
                    return "the tooltip outlived the presence that cut the label: the tree did not repaint when "
                            + "presence changed";
                }
            });
            String kept = onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String>) () -> {
                Tree tree = treeOf(editor.get());
                tree.setToolTipText("the editor's own");
                org.eclipse.swt.graphics.Rectangle bounds = tree.getItem(0).getBounds();
                hover(tree, bounds.x + 2, bounds.y + bounds.height / 2);
                String tip = tree.getToolTipText();
                tree.setToolTipText(null);
                return tip;
            });
            assertEquals("a tooltip the editor set is left alone", "the editor's own", kept);
        } finally {
            alice.close();
            onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () ->
                    editor.get().getSite().getPage().closeEditor(editor.get(), false));
        }
    }

    /** Runs the UI thread's queue dry, waits, and does it again: whatever was going to repaint has repainted. */
    private static void settle() throws InterruptedException {
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            org.eclipse.swt.widgets.Display display = org.eclipse.swt.widgets.Display.getCurrent();
            while (display.readAndDispatch()) {
                // drain
            }
        });
        Thread.sleep(300);
    }

    /** Collapses the tree, paints it now, hovers its first row; returns {tooltip, that row's label}. */
    private static String[] hoverTheResourceRow(IEditorPart editor) {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.Result<String[]>) () -> {
            Tree tree = treeOf(editor);
            ((TreeViewer) ((IViewerProvider) editor).getViewer()).collapseAll();
            tree.redraw();
            tree.update(); // paint now, so the mark reflects who is present now
            org.eclipse.swt.widgets.TreeItem row = tree.getItem(0);
            org.eclipse.swt.graphics.Rectangle bounds = row.getBounds();
            hover(tree, bounds.x + 2, bounds.y + bounds.height / 2);
            return new String[] {tree.getToolTipText(), row.getText()};
        });
    }

    private static void hover(Tree tree, int x, int y) {
        org.eclipse.swt.widgets.Event move = new org.eclipse.swt.widgets.Event();
        move.x = x;
        move.y = y;
        tree.notifyListeners(org.eclipse.swt.SWT.MouseMove, move);
    }

    private static Tree treeOf(IEditorPart editor) {
        return editor instanceof IViewerProvider provider && provider.getViewer() instanceof TreeViewer viewer
                ? viewer.getTree() : null;
    }
}
