package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.emf.HistoricalModels;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.PreparedHistoricalModel;
import com.vellum.workbench.emf.ReflectiveModelEditor;
import com.vellum.workbench.emf.VellumModelUri;
import java.util.LinkedHashMap;
import java.util.Map;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.eclipse.emf.edit.command.AddCommand;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.provider.IItemPropertyDescriptor;
import org.eclipse.emf.edit.provider.IItemPropertySource;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * A past version opens in the editor a live open of its model would use, read-only and recorded nowhere
 * ({@code ModelEditorOpener.openHistorical}, {@code vellum-rcp-history-browser.md} §9), so history looks the way
 * editing does. Until this, every version opened in the reflective editor, because the generated editor could load
 * only the live, recorded model.
 *
 * <p>The snapshot is built here rather than fetched: {@code OpenVersionHandler} fetches it off the display thread and
 * hands it to {@code openHistorical}, and what is under test is everything from that hand-over on. Results are
 * collected on the UI thread and asserted after it, because an assertion that fails inside a {@code syncExec} does not
 * fail the test ({@code GeneratedEditorOpenTest}).
 */
public class AVersionOpensReadOnlyInTheEditorItsEditsUseTest extends WorkbenchBotTest {

    private static final String EXTLIBRARY_EDITOR_ID =
            "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";
    /** A dynamic metamodel the workbench registers at start-up, for which no generated editor exists. */
    private static final String DYNAMIC_LIBRARY = "http://www.humanfactor.com/Library/2.2.0";

    @Test
    public void aGeneratedEditorShowsTheVersionReadOnlyAndAChangePastTheDomainIsFlagged() {
        String projectId = "history-uitest-" + System.nanoTime();
        VersionId version = VersionId.of("v-history-1");
        XMIResource snapshot = librarySnapshot();
        Library library = (Library) snapshot.getContents().get(0);
        Book book = library.getBooks().get(0);
        Map<String, Object> seen = new LinkedHashMap<>();

        onUiThread((VoidResult) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            try {
                IEditorPart editor = new ModelEditorOpener().openHistorical(page, projectId, "History Library",
                        EXTLibraryPackage.eNS_URI, new PreparedHistoricalModel(projectId, version, snapshot));
                seen.put("editor", editor.getSite().getId());
                seen.put("title", editor.getTitle());
                AdapterFactoryEditingDomain domain =
                        (AdapterFactoryEditingDomain) ((IEditingDomainProvider) editor).getEditingDomain();
                seen.put("holds the snapshot", domain.getResourceSet().getResources().contains(snapshot));
                seen.put("read-only", domain.isReadOnly(snapshot));
                seen.put("set", SetCommand.create(domain, library, EXTLibraryPackage.Literals.LIBRARY__NAME, "x")
                        .canExecute());
                seen.put("add", AddCommand.create(domain, library, EXTLibraryPackage.Literals.LIBRARY__STOCK,
                        EXTLibraryFactory.eINSTANCE.createBook()).canExecute());
                seen.put("delete", DeleteCommand.create(domain, book).canExecute());
                seen.put("property sheet", nameIsSettable(domain, library));
                seen.put("recorder", snapshot.eAdapters().stream()
                        .anyMatch(adapter -> adapter.getClass().getSimpleName().contains("Recorder")));
                seen.put("changes before", HistoricalModels.changes(snapshot));
                library.setName("changed past the domain"); // what a hand-written action could do
                seen.put("changes after", HistoricalModels.changes(snapshot));
                seen.put("dirty", editor.isDirty());
                seen.put("found again", ModelEditorOpener.findHistorical(page, projectId, "History Library",
                        EXTLibraryPackage.eNS_URI, version) == editor);
                page.closeEditor(editor, false);
            } catch (Exception opening) {
                seen.put("threw", String.valueOf(opening));
            }
        });

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("editor", EXTLIBRARY_EDITOR_ID);
        expected.put("title", "History Library @ v-history-1 (read-only)");
        expected.put("holds the snapshot", true);
        expected.put("read-only", true);
        expected.put("set", false);
        expected.put("add", false);
        expected.put("delete", false);
        expected.put("property sheet", false);
        expected.put("recorder", false);
        expected.put("changes before", 0);
        expected.put("changes after", 1);
        expected.put("dirty", false);
        expected.put("found again", true);
        assertEquals(expected, seen);
    }

    /** No generated editor for the metamodel, so a live open would use the reflective editor, and so does history. */
    @Test
    public void aVersionOfAMetamodelWithNoGeneratedEditorOpensInTheReflectiveEditor() {
        String projectId = "history-reflective-uitest-" + System.nanoTime();
        XMIResource snapshot = new XMIResourceImpl(URI.createURI("history.xmi"));
        Map<String, Object> seen = new LinkedHashMap<>();

        onUiThread((VoidResult) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            try {
                IEditorPart editor = new ModelEditorOpener().openHistorical(page, projectId, projectId,
                        DYNAMIC_LIBRARY, new PreparedHistoricalModel(projectId, VersionId.of("v-1"), snapshot));
                seen.put("editor", editor.getClass().getName());
                page.closeEditor(editor, false);
            } catch (Exception opening) {
                seen.put("threw", String.valueOf(opening));
            }
        });

        assertEquals(Map.of("editor", ReflectiveModelEditor.class.getName()), seen);
    }

    /**
     * The factory serves a version's URI only from a snapshot handed over for it. It never fetches one, because a
     * generated editor's load runs on the display thread, where a {@code checkoutVersion} round trip is refused.
     */
    @Test
    public void aVersionsUriWithNothingHandedOverIsRefusedNotFetched() {
        ResourceSet resources = new ResourceSetImpl();
        URI uri = VellumModelUri.of("never-handed-over", "Library", EXTLibraryPackage.eNS_URI, VersionId.of("v-9"));
        String refused = null;
        try {
            resources.getResource(uri, true);
        } catch (RuntimeException expected) {
            for (Throwable cause = expected; cause != null; cause = cause.getCause()) {
                refused = refused == null ? cause.getMessage() : refused + " / " + cause.getMessage();
            }
        }
        assertTrue("the load was not refused: " + refused,
                refused != null && refused.contains("must be fetched before its editor opens"));
    }

    private static boolean nameIsSettable(AdapterFactoryEditingDomain domain, Library library) {
        IItemPropertySource source =
                (IItemPropertySource) domain.getAdapterFactory().adapt(library, IItemPropertySource.class);
        for (IItemPropertyDescriptor descriptor : source.getPropertyDescriptors(library)) {
            if (descriptor.getFeature(library) == EXTLibraryPackage.Literals.LIBRARY__NAME) {
                return descriptor.canSetProperty(library);
            }
        }
        throw new AssertionError("the library has no name property");
    }

    /** A one-book library, as a past version's snapshot is built: an XMI resource with an id on every object. */
    private static XMIResource librarySnapshot() {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("history.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("The library as it was");
        resource.setID(library, "lib");
        resource.getContents().add(library);
        Book book = EXTLibraryFactory.eINSTANCE.createBook();
        book.setTitle("A book it held");
        resource.setID(book, "b1");
        library.getStock().add(book);
        return resource;
    }
}
