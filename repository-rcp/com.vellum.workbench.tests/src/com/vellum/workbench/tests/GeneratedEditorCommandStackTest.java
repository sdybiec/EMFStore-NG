package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.ui.session.WorkbenchSession;

import java.util.List;

import org.eclipse.emf.common.command.AbstractCommand;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * The <em>generated</em> editor edits on a stack that announces command boundaries, like the reflective one.
 *
 * <h2>The gap this closes</h2>
 * A generated EMF editor builds its command stack in {@code initializeEditingDomain()} and exposes no setter, so a
 * tool can listen to it and never replace it. {@code ModelEditorOpener} binds a {@code CommandStackChangeRecorder}
 * to whatever stack the editor built, which buys grouping and command labels; it cannot buy the two things only the
 * stack knows. A plain {@code BasicCommandStack} notifies at the end of <em>every</em> {@code execute} including
 * nested ones — and at that moment it is indistinguishable from one that has just run two ordinary commands — so a
 * nested command splits the user's action in two, and there is no "starting now" signal, so an edit made outside any
 * command is absorbed by whichever command runs next.
 *
 * <p>So the same product had two editors recording the same edits two different ways: {@code ReflectiveModelEditor}
 * builds its own domain and got a {@link VellumCommandStack}, and the generated editor did not. Closing it
 * needed the generated editor to construct our stack — first as a hand edit inside generated code, an
 * {@code @generated NOT} on {@code initializeEditingDomain} that JMerge preserved, and now generated: the Vellum
 * editor templates ({@code repository-rcp/emf-codegen}) emit it when the genmodel switches them on — and a bundle
 * dependency the sample did not have. Both are taken deliberately, and this test is what says so.
 *
 * <h2>Why the type assertion is not enough on its own</h2>
 * It would pass on any subclass, and the point is the behaviour, so the test also runs a command that runs another
 * command through the stack and requires the pair to arrive as <b>one</b> entry. Against a plain stack that produces
 * two, split through the middle of the user's action. Generating the editor without the switch leaves one that
 * still compiles, opens and records — the failure is silent everywhere else.
 *
 * <p>This is now the only supported shape, not the better of two: an editor that has not adopted the stack is
 * refused the model rather than served a change package that is quietly wrong — see
 * {@code UnsupportedStackIsRefusedTest}. Which makes this test the demonstration a third-party author copies.
 *
 * <p>Skipped rather than failed when the workspace is not loaded, like its neighbours; needs a display, so run the
 * Tycho build under {@code xvfb-run}.
 */
public class GeneratedEditorCommandStackTest extends WorkbenchBotTest {

    @Test
    public void theGeneratedEditorEditsOnAStackThatAnnouncesCommandBoundaries() {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "generated-stack-uitest");
        GeneratedEditorOpenTest.provisionLocalModel(workspace, projectId);

        // Asserting inside onUiThread is safe: it captures a failure on the UI thread and rethrows it here, which
        // a raw syncExec does not — SWT hands that to the display's runtime-exception handler, which only logs.
        // UiThreadFailuresReachJUnitTest pins both halves of that.
        onUiThread((VoidResult) () -> {
            IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
            IEditorPart editor;
            try {
                editor = new ModelEditorOpener().open(page, projectId, "Extended Library",
                        EXTLibraryPackage.eNS_URI, null);
            } catch (Exception opening) {
                throw new AssertionError("opening the model via selection failed: " + opening.getMessage(), opening);
            }
            try {
                EditingDomain domain = ((IEditingDomainProvider) editor).getEditingDomain();
                CommandStack stack = domain.getCommandStack();
                assertEquals("the generated editor's command stack must be one that announces command boundaries; "
                                + "a plain BasicCommandStack compiles, opens and records, and gives up nesting "
                                + "suppression and the start signal without a word",
                        VellumCommandStack.class.getName(), stack.getClass().getName());

                Resource live = domain.getResourceSet().getResources().stream()
                        .filter(r -> "vellum".equals(r.getURI().scheme()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("no vellum: resource in the generated editor"));
                Library library = (Library) live.getContents().get(0);
                Book book = (Book) library.getStock().stream().filter(item -> item instanceof Book).findFirst()
                        .orElseThrow(() -> new AssertionError("the provisioned model has no Book"));
                ProjectSpace space = workspace.project(projectId).orElseThrow().open();
                int before = space.pendingOperations().size();

                // One user action that runs another command through the stack part-way through.
                stack.execute(new AbstractCommand("Retitle and repaginate") {
                    @Override
                    protected boolean prepare() {
                        return true;
                    }

                    @Override
                    public void execute() {
                        book.setTitle("outer-before");
                        stack.execute(SetCommand.create(domain, book,
                                EXTLibraryPackage.Literals.BOOK__PAGES, Integer.valueOf(321)));
                        book.setTitle("outer-after");
                    }

                    @Override
                    public void redo() {
                        execute();
                    }
                });

                List<AbstractOperation> pending = space.pendingOperations();
                List<AbstractOperation> added = pending.subList(before, pending.size());
                assertEquals("one command the user ran must be one entry; two means the nested execute announced a "
                                + "boundary of its own and the grouping straddles the user's action: " + added,
                        1, added.size());
            } finally {
                page.closeEditor(editor, false);
            }
        });
    }
}
