package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.editor.EditorSelection;
import com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector;
import com.vellum.workbench.emf.EditorChoiceReport;
import com.vellum.workbench.emf.EditorChoiceReport.Lookup;
import com.vellum.workbench.emf.EditorChoiceReport.Source;
import com.vellum.workbench.emf.ExtensionBoundEditors;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ModelEditorOpener.EditorChoice;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.junit.Test;

/**
 * Editor selection says which editor a model opens in and why ({@code vellum-rcp-emf-onboarding.md} §4.1). It used
 * to fall back to the reflective editor in silence, so a generated editor the lookup could not reach left nothing
 * behind to say so, and the reflective editor, which renders the generated item providers, looks enough like the
 * generated one that the fallback was easy to miss.
 *
 * <p>The first three tests run the real selection against the running platform's content types and editors, so
 * the report is shown to describe what the selector did rather than a second account of it. The rest pin the
 * wording over fixed lookups, including the case nothing in this runtime produces: a metamodel with generated code
 * that still falls back.
 */
public class TheEditorChoiceSaysWhyTest {

    private static final String EXTLIBRARY_EDITOR_ID =
            "org.eclipse.emf.examples.extlibrary.presentation.EXTLibraryEditorID";
    private static final String EXTLIBRARY_CONTENT_TYPE = "org.eclipse.emf.examples.library.extendedLibrary";
    private static final Set<String> FALLBACKS = ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS;

    /** What the opener hands the report when it consulted the editors declared by file extension and found none. */
    private static final ExtensionBoundEditors.Choice NOTHING_BY_EXTENSION =
            new ExtensionBoundEditors.Choice(List.of(), null);

    @Test
    public void theSampleOpensInItsGeneratedEditorAndTheReportSaysWhichLookupFoundIt() {
        EditorChoice choice = ModelEditorOpener.choose(EXTLibraryPackage.eNS_URI, null);

        assertEquals(EXTLIBRARY_EDITOR_ID, choice.selection().editorId());
        assertTrue(choice.decision(), choice.decision().startsWith(EXTLIBRARY_EDITOR_ID + ". "));
        assertTrue(choice.decision(), choice.decision().contains("most specific first: "
                + EXTLIBRARY_CONTENT_TYPE + " (declared for the namespace) → " + EXTLIBRARY_EDITOR_ID + ", chosen."));
        assertFalse("the hint is for a fallback, and this is not one: " + choice.decision(),
                choice.decision().contains("generated code"));
        assertFalse("a content type found the editor, so the editors declared by extension were not consulted: "
                + choice.decision(), choice.decision().contains("file extension"));
    }

    /** The sample's own content type is tried first, and its base types after it, nearest first. */
    @Test
    public void theNamespacesDeclaredTypeComesFirstAndItsBaseTypesFollow() {
        List<String> ids = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI, null);

        assertEquals(EXTLIBRARY_CONTENT_TYPE, ids.get(0));
        assertEquals("the base type the sample's plugin.xml names: " + ids, "org.eclipse.emf.ecore.xmi", ids.get(1));
        assertFalse("a content type that declares another namespace must not be tried: " + ids,
                ids.contains("org.eclipse.emf.ecore"));
    }

    /**
     * The defect this report found the first time it ran. Selection used to probe with a minimal XMI document and no
     * file name, and the platform then returns every content type it cannot rule out: for this namespace that was
     * nearly all of them, {@code extendedLibrary} last, and as the only one bound to a purpose-built editor it won. A
     * model of any dynamic metamodel was routed to the Extended Library editor. Content types are now the ones that
     * declare the namespace, and nothing declares this one.
     */
    @Test
    public void aNamespaceNothingDeclaresOpensInTheReflectiveEditorAndTriesNothing() {
        EditorChoice choice = ModelEditorOpener.choose("http://example.invalid/vellum/no-such-metamodel", null);

        assertTrue(choice.decision(), choice.selection().isReflective());
        assertEquals("the reflective editor. No content type matched: none declares this namespace and the schema"
                + " offered none. No editor declared by file extension is linked to this namespace.",
                choice.decision());
    }

    @Test
    public void aFallbackForAMetamodelWithGeneratedCodeSaysWhyItsEditorMayNotHaveBeenFound() {
        String decision = EditorChoiceReport.decision(
                List.of(new Lookup("com.example.order", Source.NAMESPACE, null)), NOTHING_BY_EXTENSION,
                EditorSelection.reflectiveFallback(), FALLBACKS, "com.example.order.impl.OrderPackageImpl");

        assertEquals("the reflective editor. Content types tried, most specific first: com.example.order"
                + " (declared for the namespace) → no editor bound. No editor declared by file extension is linked"
                + " to this namespace. The metamodel has generated code (com.example.order.impl.OrderPackageImpl), so"
                + " it may have a generated editor as well. One is found through a contentTypeBinding to a content"
                + " type that declares this namespace, or, declared with extensions=, when its bundle registers the"
                + " namespace or requires the bundle that registers its item providers; and it is taken only if its"
                + " bundle requires the one that provides VellumCommandStack, as an editor generated with the Vellum"
                + " templates does.",
                decision);
    }

    @Test
    public void aGenericBindingIsPassedOverAndEachLookupSaysWhereItCameFrom() {
        String decision = EditorChoiceReport.decision(List.of(
                        new Lookup("com.example.offered", Source.SCHEMA, null),
                        new Lookup("com.example.order", Source.NAMESPACE, null),
                        new Lookup("org.eclipse.core.runtime.xml", Source.BASE_TYPE,
                                "org.eclipse.ui.DefaultTextEditor")),
                null, EditorSelection.reflectiveFallback(), FALLBACKS, null);

        assertEquals("the reflective editor. Content types tried, most specific first: com.example.offered"
                + " (from the schema) → no editor bound; com.example.order (declared for the namespace) → no editor"
                + " bound; org.eclipse.core.runtime.xml (a base type) → org.eclipse.ui.DefaultTextEditor, passed over"
                + " as a generic or reflective editor.", decision);
    }

    @Test
    public void noContentTypeAtAllIsSaidInsteadOfAnEmptyList() {
        assertEquals("the reflective editor. No content type matched: none declares this namespace and the schema"
                + " offered none.",
                EditorChoiceReport.decision(List.of(), null, EditorSelection.reflectiveFallback(), FALLBACKS, null));
    }

    @Test
    public void theMessageNamesTheModelAndItsNamespace() {
        assertEquals("Opening Extended Library (http://example.invalid/x) in the reflective editor. …",
                EditorChoiceReport.message("Extended Library", "http://example.invalid/x",
                        "the reflective editor. …"));
    }

    /** Once per metamodel and decision: a second model of the same metamodel adds nothing, a changed choice does. */
    @Test
    public void aDecisionIsReportedOncePerMetamodelAndAgainOnlyWhenItChanges() {
        EditorChoiceReport.Seen seen = new EditorChoiceReport.Seen();

        assertTrue(seen.firstTime("urn:a", "the reflective editor. x"));
        assertFalse(seen.firstTime("urn:a", "the reflective editor. x"));
        assertTrue("the choice for the same metamodel changed", seen.firstTime("urn:a", "com.example.Editor. y"));
        assertTrue("another metamodel, same words", seen.firstTime("urn:b", "the reflective editor. x"));
    }
}
