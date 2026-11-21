package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.emf.ui.VellumUndoAction;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.session.WorkbenchSession;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.edit.ui.action.EditingDomainActionBarContributor;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.jface.action.IAction;
import org.eclipse.jface.action.LegacyActionTools;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.actions.ActionFactory;
import org.junit.Assume;
import org.junit.Test;

/**
 * Edit &gt; Undo says which of its three outcomes the next undo will be.
 *
 * <h2>What is being tested, and where it could break silently</h2>
 * {@code CommandStackChangeRecorder.undoOutcome()} is unit-tested against the recorder, and those tests construct
 * the stack themselves. They say the prediction is right; they cannot say anybody asks for it. Four separate
 * joints stand between the prediction and the menu item, and each of them fails quietly:
 *
 * <ol>
 *   <li>The editor's contributor must override {@code createUndoAction()} to return a {@link VellumUndoAction}
 *       — {@code ReflectiveModelEditorActionBarContributor} in the workbench, {@code EXTLibraryActionBarContributor}
 *       in the sample. Drop the override and the editor still opens and still undoes, with EMF's plain label,
 *       which is exactly the state this change was made to end.</li>
 *   <li>EMF must retarget it, so the test reads the action back from
 *       {@code ActionBars.getGlobalActionHandler(ActionFactory.UNDO)} rather than from the contributor's field.
 *       That is the object the workbench's Edit menu and the Ctrl+Z binding actually run, and a subclass that is
 *       constructed but not retargeted would pass a field check and change nothing a user sees.</li>
 *   <li>The action must be able to <em>find</em> the recorder. It first looked for a {@code VellumLiveResource} in
 *       the domain's resource set, which the generated editor has and {@code ReflectiveModelEditor} does not, so
 *       the qualifier would never once have appeared in the workbench's own editor. It now asks the domain's
 *       command stack, which both editors have and both are required to have.</li>
 *   <li>The qualifier must survive the trip to the menu item. EMF's label keeps the accelerator inside the text
 *       ({@code "&Undo Set@Ctrl+Z"}) and {@code ActionContributionItem} cuts everything from that separator
 *       onwards before showing it, so a qualifier appended at the end is thrown away by JFace and never seen.
 *       Hence the assertions run on {@code LegacyActionTools.removeAcceleratorText} of the label rather than on
 *       the label — a test reading the raw text called the appended version correct.</li>
 * </ol>
 *
 * <p>All four are load-bearing and none of them raises anything when it breaks: the label simply reverts to
 * saying nothing, which is the failure the whole change is about.
 *
 * <h2>One test per outcome, deliberately</h2>
 * Same reason as the recorder's own outcome tests: written as one method walking all three, the first mismatch
 * ends the method and the later cases are never reached, so an injection aimed at a later branch fails at an
 * earlier assertion and the branch it was aimed at goes unexercised while looking proven.
 *
 * <p>The assertions are on substrings of the label rather than on the constants the action uses, so that the
 * wording is itself pinned — the wording <em>is</em> the deliverable here, and a test written against the same
 * constant the code sets could not tell a rewritten warning from an intact one.
 *
 * <p>Skipped rather than failed when the workspace is not loaded, like its neighbours; needs a display, so run the
 * Tycho build under {@code xvfb-run}.
 */
public class UndoLabelSaysWhichUndoTest extends WorkbenchBotTest {

    /** Arranges the state the next undo will act on, inside the open editor. */
    private interface Arrangement {
        void arrange(EditingDomain domain, EObject library, ProjectSpace space);
    }

    /** The ordinary case: the command's entry is on top of the log, so the undo removes it and says nothing extra. */
    @Test
    public void anUndoThatWillPopIsLabelledPlainly() {
        String label = undoLabelAfter("undo-label-pop-uitest", (domain, library, space) ->
                domain.getCommandStack().execute(
                        SetCommand.create(domain, library, feature(library, "name"), "renamed by a command")));

        assertFalse("an ordinary undo must carry no qualifier — a warning on the common path is noise, and it "
                        + "would train the user to ignore the one case that matters: " + label,
                label.contains("as a new edit"));
        assertTrue("and it must still be EMF's own Undo label: " + label, label.contains("Undo"));
    }

    /** The entry was committed away, so the undo records the inverses as a new forward edit instead of popping. */
    @Test
    public void anUndoOfACommittedEditSaysItWillBeANewEdit() {
        String label = undoLabelAfter("undo-label-committed-uitest", (domain, library, space) -> {
            domain.getCommandStack().execute(
                    SetCommand.create(domain, library, feature(library, "name"), "renamed by a command"));
            space.clearPending(); // what a confirmed commit leaves behind
        });

        assertTrue("an undo of a committed edit records a reversing edit rather than removing one, and the label "
                        + "has to say so — the user is about to acquire a change to commit, not lose one: " + label,
                label.contains("as a new edit"));
        assertFalse("but it is not the history-discarding case, and must not claim to be: " + label,
                label.contains("clears undo history"));
    }

    /** A non-command edit landed on top, so the undo compensates and throws the remaining history away. */
    @Test
    public void anUndoUnderAStrayEditSaysItWillClearTheHistory() {
        String label = undoLabelAfter("undo-label-buried-uitest", (domain, library, space) -> {
            domain.getCommandStack().execute(
                    SetCommand.create(domain, library, feature(library, "name"), "first, by a command"));
            library.eSet(feature(library, "address"), "typed straight at the model, outside any command");
            // A second command flushes the stray edit into the log, burying the first command's entry.
            domain.getCommandStack().execute(
                    SetCommand.create(domain, library, feature(library, "name"), "second, by a command"));
            domain.getCommandStack().undo(); // undo the second; the first is now under the stray edit
        });

        assertTrue("losing the whole undo history is the expensive outcome and the one the user must be told "
                        + "about before the click, not discover afterwards: " + label,
                label.contains("clears undo history"));
    }

    /**
     * The generated editor gets the same qualified label, through the same hook a third party would use.
     *
     * <h2>Why this is a test and not a footnote</h2>
     * The sample Extended Library editor is the demonstration a third-party author copies, and it was deliberately
     * left unwired for a while because {@code VellumUndoAction} sat in {@code com.vellum.workbench.emf}, whose
     * only exported package is {@code x-friends}'d to this test bundle. Wiring it from there would have shown a
     * reader a move they cannot make. The action now lives in {@code com.vellum.emf.ui}, which requires neither
     * the workbench nor {@code org.eclipse.ui}, and the sample's {@code createUndoAction}, now generated by the
     * Vellum editor templates, is exactly what any editor's author writes or generates.
     *
     * <p>So what this pins is not a second copy of the label logic — there is one — but that the adoption an
     * outsider is told to perform actually reaches the menu from a generated editor. It drives the committed-away
     * case because that is the one where the qualifier appears at all; the outcome branches themselves are
     * covered above and in the recorder's unit tests, and repeating all three through a second editor would buy
     * editor coverage at three times the cost of the thing being covered.
     */
    @Test
    public void theGeneratedEditorsUndoIsQualifiedThroughTheSameHook() {
        String label = undoLabelAfter("undo-label-generated-uitest",
                UndoLabelSaysWhichUndoTest::generatedEditor, (domain, library, space) -> {
                    domain.getCommandStack().execute(
                            SetCommand.create(domain, library, feature(library, "name"), "renamed by a command"));
                    space.clearPending();
                });

        assertTrue("the sample editor is what a third-party author copies, so its Undo has to carry the same "
                        + "qualifier the workbench's does — and get it the same way: " + label,
                label.contains("as a new edit"));
    }

    /** Opens an editor on the provisioned model. Which editor is a variable here, because both are wired. */
    private interface EditorOpener {
        IEditorPart open(IWorkbenchPage page, String projectId) throws Exception;
    }

    private static IEditorPart reflectiveEditor(IWorkbenchPage page, String projectId) throws Exception {
        return new ModelEditorOpener().openReflective(page,
                new ReflectiveModelEditorInput(projectId, "Extended Library", EXTLibraryPackage.eNS_URI));
    }

    private static IEditorPart generatedEditor(IWorkbenchPage page, String projectId) throws Exception {
        // The real selection path (content type → editor id → vellum: URI), as OpenModelHandler does it.
        return new ModelEditorOpener().open(page, projectId, "Extended Library", EXTLibraryPackage.eNS_URI, null);
    }

    private String undoLabelAfter(String projectBase, Arrangement arrangement) {
        return undoLabelAfter(projectBase, UndoLabelSaysWhichUndoTest::reflectiveEditor, arrangement);
    }

    /**
     * Opens an editor on a freshly provisioned model, arranges, and returns the retargeted Undo label.
     *
     * <p>The arrangement runs on the UI thread with the editor open, because a command stack and an editing domain
     * are UI-thread things; the assertion runs on the JUnit thread, on the returned string. That split is not
     * decoration — an assertion that fails inside a raw {@code syncExec} is handed to the display's
     * runtime-exception handler and merely logged, and the test reports green. {@code onUiThread} does rethrow, and
     * {@code UiThreadFailuresReachJUnitTest} pins that, but a value coming back needs no such argument.
     *
     * <p>The contributor is read as EMF's {@code EditingDomainActionBarContributor} rather than as either editor's
     * subclass, because the two editors have different ones and the thing being checked is the same in both: what
     * {@code createUndoAction} returned, seen through the retargeting that carries it to Edit &gt; Undo.
     */
    private String undoLabelAfter(String projectBase, EditorOpener open, Arrangement arrangement) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, projectBase);
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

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
                ProjectSpace space = workspace.project(projectId).orElseThrow().open();
                arrangement.arrange(domain, library, space);

                return undoLabel(editor);
            } finally {
                page.closeEditor(editor, false);
            }
        });
    }

    /**
     * The label the workbench would put on Edit &gt; Undo for {@code editor}, right now. Call on the UI thread.
     *
     * <p>It reads the action back from {@code getGlobalActionHandler} rather than from the contributor's field,
     * because that is the object the Edit menu and the Ctrl+Z binding actually run — a subclass that is
     * constructed but not retargeted would pass a field check and change nothing a user sees. And it returns the
     * text with the accelerator removed, because EMF's label carries the accelerator inside it
     * ("&amp;Undo Set@Ctrl+Z") and {@code ActionContributionItem} strips it with exactly this call before setting
     * the menu item's text: a qualifier appended past that separator is silently cut, and {@code getText()} alone
     * would not notice. Measured — it happened.
     */
    static String undoLabel(IEditorPart editor) {
        EditingDomainActionBarContributor contributor =
                (EditingDomainActionBarContributor) editor.getEditorSite().getActionBarContributor();
        IAction undo = contributor.getActionBars().getGlobalActionHandler(ActionFactory.UNDO.getId());
        if (!(undo instanceof VellumUndoAction qualified)) {
            throw new AssertionError("Edit > Undo is retargeted to " + (undo == null ? "nothing at all"
                    : undo.getClass().getName()) + ", so nothing can qualify its label; "
                    + contributor.getClass().getSimpleName() + ".createUndoAction() must return a "
                    + VellumUndoAction.class.getSimpleName());
        }
        if (!(editor instanceof IEditingDomainProvider provider)
                || qualified.getEditingDomain() != provider.getEditingDomain()) {
            throw new AssertionError("the retargeted Undo action is not bound to this editor's domain, so it can "
                    + "neither enable nor label itself from the edits just made");
        }
        qualified.update();
        return LegacyActionTools.removeAcceleratorText(qualified.getText());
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
