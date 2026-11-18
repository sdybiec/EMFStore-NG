package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.emf.UnsupportedCommandStackException;
import com.vellum.workbench.emf.VellumLiveResource;
import com.vellum.workbench.emf.VellumModelUri;
import com.vellum.workbench.ui.session.WorkbenchSession;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.Assume;
import org.junit.Test;

/**
 * An editor whose command stack cannot record correctly is refused the model, and keeps recording until it is.
 *
 * <h2>Why refusing is the behaviour under test</h2>
 * The recorder can listen to any {@code CommandStack} and it used to, doing quietly less with a plain one. "Less"
 * was not a smaller guarantee: a nested command splits the user's action in two, a stray edit is swept into the next
 * command's group and labelled with its name, and a failed command is indistinguishable from a flushed stack. Each
 * writes a change package that is wrong rather than coarse, and that package is the durable artifact a commit sends.
 * Nothing at runtime separates an editor that stays inside the flat case from one that is mis-grouping right now, so
 * the degradation cannot be bounded — which is what makes it a refusal rather than a tier.
 *
 * <p>Two halves matter and they are easy to get wrong in opposite directions. The refusal has to happen <b>before</b>
 * the working recorder is torn down: {@code bindCommandStack} uninstalls the per-notification recorder before
 * installing the command one, so a check placed after that would leave the resource recording nothing at all —
 * silently, which is the exact failure being refused. And the refusal has to <b>name the remedy</b>, because the
 * person who hits it is the editor's author and the fix is theirs to make.
 *
 * <p>Skipped rather than failed when the workspace is not loaded, like its neighbours; needs a display, so run the
 * Tycho build under {@code xvfb-run}.
 */
public class UnsupportedStackIsRefusedTest extends WorkbenchBotTest {

    @Test
    public void aPlainCommandStackIsRefusedAndTheResourceKeepsRecording() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "unsupported-stack-uitest");
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        onUiThread((VoidResult) () -> {
            // Materialize the copy an editor's resource set gets for a vellum: URI, without an editor. Built directly,
            // not through the factory: with live spaces on, the factory lends the space's live model instead (slice 4),
            // and this test is about the copy's refusal, which must hold in both modes.
            ResourceSet resourceSet = new ResourceSetImpl();
            VellumLiveResource live = new VellumLiveResource(
                    VellumModelUri.of(projectId, "Extended Library", EXTLibraryPackage.eNS_URI));
            resourceSet.getResources().add(live);
            try {
                live.load(java.util.Map.of());
            } catch (java.io.IOException failed) {
                throw new AssertionError("the copy did not load: " + failed.getMessage(), failed);
            }

            UnsupportedCommandStackException refused = null;
            try {
                live.bindCommandStack("test.editor", new BasicCommandStack());
            } catch (UnsupportedCommandStackException expected) {
                refused = expected;
            }
            if (refused == null) {
                throw new AssertionError("a plain BasicCommandStack must be refused, not quietly accepted");
            }
            assertTrue("the refusal names the stack it got: " + refused.getMessage(),
                    refused.getMessage().contains(BasicCommandStack.class.getName()));
            assertTrue("and names the remedy, because the editor's author is who can act on it: "
                            + refused.getMessage(),
                    refused.getMessage().contains("VellumCommandStack"));

            // The refusal happened before anything was torn down, so the resource still records. A check placed
            // after the uninstall would leave this at zero — an editor recording nothing, silently.
            ProjectSpace space = workspace.project(projectId).orElseThrow().open();
            int before = space.pendingOperations().size();
            live.getContents().get(0).eSet(
                    EXTLibraryPackage.Literals.LIBRARY__NAME, "edited after the refusal");
            assertEquals("the live resource still records after a refused bind", before + 1,
                    space.pendingOperations().size());
        });
    }
}
