package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.vellum.workbench.ui.StructuredEntry;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Opens the selected model in the reflective editor (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §5). Resolves
 * the model's metamodel namespace URI — prompted here until the dynamic-metamodel registry lands — then delegates to
 * {@link ModelEditorOpener}, which chooses a registered content-type editor when one exists and the reflective editor
 * otherwise.
 */
public final class OpenModelHandler extends AbstractHandler {

    private final ModelEditorOpener opener = new ModelEditorOpener();

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        Object first = firstElement(event);
        if (!(first instanceof StructuredEntry entry) || entry.node().kind() != NodeKind.MODEL) {
            MessageDialog.openInformation(shell, "Open Model", "Select a model to open.");
            return null;
        }
        String projectId = entry.project().projectId();
        String modelName = entry.node().name();

        // Prefill from the registered metamodels (M2 registry) — a single registered metamodel is one OK away.
        java.util.Set<String> registered = WorkbenchMetamodels.registry().registeredNsUris();
        String initial = registered.isEmpty() ? "" : registered.iterator().next();
        String hint = registered.isEmpty() ? "" : "  (registered: " + String.join(", ", registered) + ")";
        InputDialog prompt = new InputDialog(shell, "Open Model",
                "Metamodel namespace URI for " + modelName + hint + ":", initial,
                value -> value == null || value.isBlank() ? "Enter a metamodel namespace URI." : null);
        if (prompt.open() != Window.OK) {
            return null;
        }
        String nsUri = prompt.getValue().trim();

        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            opener.open(page, new ReflectiveModelEditorInput(projectId, modelName, nsUri), modelName);
        } catch (PartInitException | org.eclipse.core.commands.ExecutionException failed) {
            MessageDialog.openError(shell, "Open Model",
                    "Could not open " + modelName + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    private static Object firstElement(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection && !selection.isEmpty()) {
            return selection.getFirstElement();
        }
        return null;
    }
}
