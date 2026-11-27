package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector;
import com.vellum.workbench.emf.ExtensionBoundEditors;
import com.vellum.workbench.emf.ExtensionBoundEditors.Candidate;
import com.vellum.workbench.emf.ExtensionBoundEditors.Choice;
import com.vellum.workbench.emf.ExtensionBoundEditors.Link;
import com.vellum.workbench.emf.ExtensionBoundEditors.Verdict;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ModelEditorOpener.EditorChoice;
import com.vellum.workbench.tests.byextension.ByExtensionPackage;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.Test;

/**
 * An editor declared with {@code extensions=} rather than a {@code contentTypeBinding}, which is what EMF's template
 * writes when the genmodel names no content type, is found for its namespace through the bundle it lives in
 * ({@link ExtensionBoundEditors}, {@code vellum-rcp-emf-onboarding.md} §4.1). Until this, such an editor always lost
 * to the reflective editor, and the report said so in as many words.
 *
 * <p>The first three tests run against the running platform, with this bundle's fixture: a namespace it registers that
 * no content type declares, and an editor for it declared only by extension ({@code plugin.xml}). The rest fix the
 * choosing rules over given candidates.
 */
public class ExtensionBoundEditorsTest {

    private static final String FIXTURE_EDITOR = "com.vellum.workbench.tests.byExtensionEditor";
    private static final Set<String> FALLBACKS = ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS;

    @Test
    public void theFixturesEditorIsFoundThroughItsOwnBundleAndCanRecord() {
        List<Candidate> candidates = ExtensionBoundEditors.candidates(ByExtensionPackage.eNS_URI);

        assertEquals(List.of(new Candidate(FIXTURE_EDITOR, List.of("byextension"), Link.OWN_BUNDLE, true)), candidates);
    }

    @Test
    public void aNamespaceOnlyAnExtensionBoundEditorServesOpensInThatEditorAndTheReportSaysWhy() {
        EditorChoice choice = ModelEditorOpener.choose(ByExtensionPackage.eNS_URI, null);

        assertEquals(choice.decision(), FIXTURE_EDITOR, choice.selection().editorId());
        assertEquals(FIXTURE_EDITOR + ". No content type matched: none declares this namespace and the schema offered"
                + " none. Editors declared by file extension: " + FIXTURE_EDITOR + " (extensions byextension; its own"
                + " bundle registers the namespace) → chosen.", choice.decision());
    }

    /**
     * Only item providers link an editor at one remove. This bundle requires {@code org.eclipse.emf.ecore}, which
     * registers Ecore's package, as every EMF editor's bundle does; if requiring a package's bundle were a link, the
     * fixture, and every editor declared by extension anywhere, would be an Ecore editor.
     */
    @Test
    public void requiringTheBundleThatRegistersAPackageDoesNotLinkAnEditorToIt() {
        assertTrue(ExtensionBoundEditors.candidates(EcorePackage.eNS_URI).stream()
                .noneMatch(candidate -> candidate.editorId().equals(FIXTURE_EDITOR)));
    }

    @Test
    public void theNearerLinkWins() {
        Choice choice = ExtensionBoundEditors.choose(List.of(
                candidate("far", Link.REQUIRED_BUNDLE, true, "x"),
                candidate("near", Link.OWN_BUNDLE, true, "y")), "order", FALLBACKS);

        assertEquals("near", choice.editorId());
        assertEquals(List.of(Verdict.FARTHER, Verdict.CHOSEN), verdicts(choice));
    }

    @Test
    public void aTieGoesToTheEditorWhoseExtensionIsThePackagesName() {
        Choice choice = ExtensionBoundEditors.choose(List.of(
                candidate("other", Link.REQUIRED_BUNDLE, true, "ord"),
                candidate("conventional", Link.REQUIRED_BUNDLE, true, "order")), "Order", FALLBACKS);

        assertEquals("conventional", choice.editorId());
        assertEquals(List.of(Verdict.UNCONVENTIONAL, Verdict.CHOSEN), verdicts(choice));
    }

    /** Registry order is not a preference, so a tie nothing breaks chooses nothing and the report names both. */
    @Test
    public void aTieNothingBreaksChoosesNone() {
        Choice choice = ExtensionBoundEditors.choose(List.of(
                candidate("a", Link.REQUIRED_BUNDLE, true, "a"),
                candidate("b", Link.REQUIRED_BUNDLE, true, "b")), "order", FALLBACKS);

        assertNull(choice.editorId());
        assertEquals(List.of(Verdict.AMBIGUOUS, Verdict.AMBIGUOUS), verdicts(choice));
    }

    /**
     * A stock EMF editor builds its own command stack and is refused when it opens on a live model, which closes it
     * and opens the reflective editor in its place. Taking one here would show that open and close for nothing, so it
     * is passed over, and a recording editor linked less closely is still taken.
     */
    @Test
    public void anEditorThatCannotRecordIsPassedOverEvenWhenNearer() {
        Choice choice = ExtensionBoundEditors.choose(List.of(
                candidate("stock", Link.OWN_BUNDLE, false, "order"),
                candidate("vellum", Link.REQUIRED_BUNDLE, true, "order")), "order", FALLBACKS);

        assertEquals("vellum", choice.editorId());
        assertEquals(List.of(Verdict.CANNOT_RECORD, Verdict.CHOSEN), verdicts(choice));
    }

    @Test
    public void onlyEditorsThatCannotRecordChooseNone() {
        Choice choice = ExtensionBoundEditors.choose(List.of(candidate("stock", Link.OWN_BUNDLE, false, "order")),
                "order", FALLBACKS);

        assertNull(choice.editorId());
        assertEquals(List.of(Verdict.CANNOT_RECORD), verdicts(choice));
    }

    @Test
    public void aGenericOrReflectiveEditorIsNeverChosen() {
        Choice choice = ExtensionBoundEditors.choose(List.of(
                candidate(ModelEditorSelector.EMF_REFLECTIVE_EDITOR_ID, Link.OWN_BUNDLE, true, "order")),
                "order", FALLBACKS);

        assertNull(choice.editorId());
        assertEquals(List.of(Verdict.GENERIC), verdicts(choice));
    }

    private static Candidate candidate(String id, Link link, boolean records, String extension) {
        return new Candidate(id, List.of(extension), link, records);
    }

    private static List<Verdict> verdicts(Choice choice) {
        return choice.lookups().stream().map(ExtensionBoundEditors.Lookup::verdict).toList();
    }
}
