package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.preferences.EditingPreferencePage;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.WorkbenchSession;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.jface.preference.IPreferenceNode;
import org.eclipse.jface.preference.PreferenceManager;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>Vellum ▸ Editing</b>'s undo setting actually changes what an editor does.
 *
 * <h2>The joint this covers, which nothing else can</h2>
 * The behaviour itself — keep the undo history after an outside edit, or discard it — is unit-tested against
 * {@code CommandStackChangeRecorder}, which sets the mode on itself. Those tests say the mode works; they cannot
 * say the preference selects it. Between the two sits a translation nothing else exercises: the UI bundle stores
 * a string and knows nothing about the recorder's enum, the recorder is headless and knows nothing about
 * preferences, and {@code RecorderSettings} in the EMF bundle is the only code that joins them.
 *
 * <p>A preference that changes nothing is the classic silent failure of a settings page — the checkbox moves, the
 * value persists, the page even reports it back correctly, and the program carries on doing what it did. Nothing
 * throws. So both ends are asserted here: that the mode reaches the recorder the editor is actually using, and
 * that flipping it changes what the user is told the next undo will do.
 *
 * <p>Each test restores the previous value, because the preference store is instance-scoped and shared by every
 * test in this bundle. Leaving it set would make some later test depend on run order — which is the kind of thing
 * that fails once, on someone else's machine.
 *
 * <p>Skipped rather than failed when the workspace is not loaded, like its neighbours; needs a display, so run the
 * Tycho build under {@code xvfb-run}.
 */
public class UndoHistoryPreferenceTest extends WorkbenchBotTest {

    /**
     * The page is registered where a user can reach it, and its class resolves.
     *
     * <p>The cheapest thing to get wrong in this whole change, and the one nothing else would notice: a typo in
     * {@code plugin.xml}'s {@code class} attribute, or a page never added to the extension at all. Everything
     * else here would still pass — the preference has a default, the recorder reads it, the editor honours it —
     * and the only symptom would be a setting with no way to change it. Asking the workbench's own preference
     * manager is what distinguishes "the code exists" from "the user can get at it"; constructing the page class
     * directly, as the Certificates test does, proves neither.
     */
    @Test
    public void theEditingPageIsRegisteredAndInstantiable() {
        String outcome = onUiThread((Result<String>) () -> {
            PreferenceManager manager = PlatformUI.getWorkbench().getPreferenceManager();
            // Anti-vacuity: if the walk itself were broken, the assertion below would fail for the wrong reason
            // and read as a missing page. The Vellum root is registered by the same extension.
            if (findById(manager.getRootSubNodes(), VELLUM_PAGE_ID) == null) {
                return "the preference tree walk found nothing, not even " + VELLUM_PAGE_ID;
            }
            IPreferenceNode node = findById(manager.getRootSubNodes(), EDITING_PAGE_ID);
            if (node == null) {
                return "no preference page is registered as " + EDITING_PAGE_ID;
            }
            node.createPage(); // resolves and instantiates the class named in plugin.xml
            try {
                return node.getPage() == null ? "the node produced no page" : node.getPage().getClass().getName();
            } finally {
                node.disposeResources();
            }
        });

        assertEquals("Vellum > Editing must be registered and its class resolvable, or the setting exists with no "
                        + "way for anyone to change it — and nothing else in this suite would say so",
                EditingPreferencePage.class.getName(), outcome);
    }

    /** The node with {@code id} anywhere under {@code nodes} — by id, so moving the page to another category is fine. */
    private static IPreferenceNode findById(IPreferenceNode[] nodes, String id) {
        for (IPreferenceNode node : nodes) {
            if (id.equals(node.getId())) {
                return node;
            }
            IPreferenceNode found = findById(node.getSubNodes(), id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /** The setting selects the recorder's mode — the translation from a stored string to the recorder's enum. */
    @Test
    public void theEditingPreferenceSelectsTheRecordersMode() {
        String mode = underPreference(VellumPreferences.UNDO_KEEP_COMPENSATING, "undo-pref-wiring-uitest",
                UndoHistoryPreferenceTest::reflectiveEditor,
                (editor, domain, library) -> {
                    CommandStack stack = domain.getCommandStack();
                    if (!(stack instanceof VellumCommandStack vellum)) {
                        return "the editor is not on a VellumCommandStack: " + stack.getClass().getName();
                    }
                    return CommandStackChangeRecorder.installedOn(vellum)
                            .map(recorder -> recorder.undoAfterDivergence().name())
                            .orElse("no recorder is installed on this editor's command stack");
                });

        assertEquals("the Editing preference must reach the recorder the editor is using. It is stored as a "
                        + "string by a UI bundle that knows nothing about the recorder's enum, so the translation "
                        + "in RecorderSettings is the only thing that makes the setting mean anything — and a "
                        + "setting that means nothing fails silently, which is what this is here to prevent.",
                CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING.name(), mode);
    }

    /**
     * The generated editor takes the setting too, and it is a separate wiring site.
     *
     * <p>The two editors build their recorders in different places — {@code ReflectiveModelEditor} when it
     * constructs its domain, {@code VellumLiveResource} when an editor's command stack is bound to it — so
     * applying the preference at one of them says nothing about the other. Leaving the second unwired would give
     * a workbench where the setting works in one editor and is quietly ignored in the other, which is worse than
     * not having it: the user has been told it applies.
     */
    @Test
    public void theGeneratedEditorTakesTheSettingToo() {
        String mode = underPreference(VellumPreferences.UNDO_KEEP_COMPENSATING, "undo-pref-generated-uitest",
                UndoHistoryPreferenceTest::generatedEditor,
                (editor, domain, library) -> {
                    CommandStack stack = domain.getCommandStack();
                    if (!(stack instanceof VellumCommandStack vellum)) {
                        return "the editor is not on a VellumCommandStack: " + stack.getClass().getName();
                    }
                    return CommandStackChangeRecorder.installedOn(vellum)
                            .map(recorder -> recorder.undoAfterDivergence().name())
                            .orElse("no recorder is installed on this editor's command stack");
                });

        assertEquals("the generated editor's recorder is built at a different site than the reflective editor's, "
                        + "and a setting honoured by one editor and ignored by the other is worse than no setting",
                CommandStackChangeRecorder.UndoAfterDivergence.KEEP_COMPENSATING.name(), mode);
    }

    /**
     * With the setting on, an undo under a stray edit stops threatening the history — and the label says so.
     *
     * <p>The end of the chain, deliberately measured at the menu rather than at the recorder. Under the default
     * this exact arrangement produces "clears undo history" ({@code UndoLabelSaysWhichUndoTest}); the preference
     * is the only thing that differs here, so the two together say the setting changes the outcome and not merely
     * a field.
     */
    @Test
    public void keepingTheHistoryChangesWhatTheUndoPromises() {
        String label = underPreference(VellumPreferences.UNDO_KEEP_COMPENSATING, "undo-pref-label-uitest",
                UndoHistoryPreferenceTest::reflectiveEditor,
                (editor, domain, library) -> {
                    domain.getCommandStack().execute(
                            SetCommand.create(domain, library, feature(library, "name"), "first, by a command"));
                    library.eSet(feature(library, "address"), "typed straight at the model, outside any command");
                    // A second command flushes the stray edit into the log, burying the first command's entry.
                    domain.getCommandStack().execute(
                            SetCommand.create(domain, library, feature(library, "name"), "second, by a command"));
                    domain.getCommandStack().undo(); // undo the second; the first is now under the stray edit
                    return UndoLabelSaysWhichUndoTest.undoLabel(editor);
                });

        assertFalse("with the history kept, the undo no longer discards it, so the warning must not appear — a "
                        + "threat the program will not carry out is worse than no warning: " + label,
                label.contains("clears undo history"));
        assertTrue("it still compensates rather than removing, which is the part that has not changed: " + label,
                label.contains("as a new edit"));
    }

    private static final String VELLUM_PAGE_ID = "com.vellum.workbench.ui.preferences";
    private static final String EDITING_PAGE_ID = "com.vellum.workbench.ui.preferences.editing";

    /** Opens an editor on the provisioned model; both editors build their recorders, at different sites. */
    private interface EditorOpener {
        IEditorPart open(IWorkbenchPage page, String projectId) throws Exception;
    }

    private static IEditorPart reflectiveEditor(IWorkbenchPage page, String projectId) throws Exception {
        return new ModelEditorOpener().openReflective(page,
                new ReflectiveModelEditorInput(projectId, "Extended Library", EXTLibraryPackage.eNS_URI));
    }

    private static IEditorPart generatedEditor(IWorkbenchPage page, String projectId) throws Exception {
        return new ModelEditorOpener().open(page, projectId, "Extended Library", EXTLibraryPackage.eNS_URI, null);
    }

    /** Runs inside an open editor on the UI thread and returns whatever the test wants to assert on. */
    private interface InEditor {
        String measure(IEditorPart editor, EditingDomain domain, EObject library);
    }

    /**
     * Opens the reflective editor on a fresh model with {@code policy} in force, measures, and restores.
     *
     * <p>The preference is set <em>before</em> the editor opens because that is when the recorder reads it; the
     * page says as much. Restoring in a finally is not tidiness — the store is instance-scoped and shared with
     * every other test in this bundle.
     */
    private String underPreference(String policy, String projectBase, EditorOpener open, InEditor body) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, projectBase);
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        String previous = VellumPreferences.getUndoAfterDivergence();
        VellumPreferences.setUndoAfterDivergence(policy);
        try {
            return onUiThread((Result<String>) () -> {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                IEditorPart editor;
                try {
                    editor = open.open(page, projectId);
                } catch (Exception opening) {
                    throw new AssertionError("could not open the editor: " + opening, opening);
                }
                try {
                    EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
                    EObject library = domain.getResourceSet().getResources().stream()
                            .filter(resource -> !resource.getContents().isEmpty())
                            .map(Resource::getContents)
                            .findFirst()
                            .orElseThrow(() -> new AssertionError("the editor materialized nothing"))
                            .get(0);
                    return body.measure(editor, domain, library);
                } finally {
                    page.closeEditor(editor, false);
                }
            });
        } finally {
            VellumPreferences.setUndoAfterDivergence(previous);
        }
    }

    /** The named feature of {@code owner}'s class — by name, so the test holds for a dynamic metamodel too. */
    private static EStructuralFeature feature(EObject owner, String name) {
        EStructuralFeature feature = owner.eClass().getEStructuralFeature(name);
        if (feature == null) {
            throw new AssertionError("the provisioned model's root has no '" + name + "': " + owner.eClass().getName());
        }
        return feature;
    }
}
