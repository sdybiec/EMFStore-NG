package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.StructuredEntry;
import java.util.Set;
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
 * Opens the selected model in the reflective editor (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §5). The
 * model's metamodel is recorded on its reserved-structure node ({@link Structure#METAMODEL_NS_URI}, stamped by the
 * mapper at import/share), so when that metamodel is registered the model opens straight away with no prompt. The
 * prompt is a fallback only — for a model that records no metamodel, or one whose metamodel is not registered here.
 * {@link ModelEditorOpener} then chooses a registered content-type editor when one exists and the reflective editor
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

        // The model already knows its metamodel — open without asking when it is registered here. Only fall back to
        // the prompt when the model records no metamodel, or names one this workbench has not registered.
        Set<String> registered = WorkbenchMetamodels.registry().registeredNsUris();
        String recorded = recordedMetamodelNsUri(entry);
        String nsUri = recorded != null && registered.contains(recorded) ? recorded
                : promptForNsUri(shell, modelName, registered, recorded);
        if (nsUri == null) {
            return null;
        }

        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            opener.open(page, new ReflectiveModelEditorInput(projectId, modelName, nsUri), modelName);
        } catch (PartInitException | org.eclipse.core.commands.ExecutionException failed) {
            MessageDialog.openError(shell, "Open Model",
                    "Could not open " + modelName + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    /** The metamodel URI the reserved structure records for this model node, or {@code null} if it records none. */
    private static String recordedMetamodelNsUri(StructuredEntry entry) {
        try {
            Project project = entry.project().open().project();
            ModelElement element = project.element(entry.node().id());
            return element != null && element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String uri
                    && !uri.isBlank() ? uri : null;
        } catch (RuntimeException unavailable) {
            return null; // the project can't be opened here — fall back to the prompt
        }
    }

    /** Fallback prompt, prefilled with the model's recorded metamodel (if any) else a registered one; null if cancelled. */
    private static String promptForNsUri(Shell shell, String modelName, Set<String> registered, String recorded) {
        String initial = recorded != null ? recorded : (registered.isEmpty() ? "" : registered.iterator().next());
        String hint = registered.isEmpty() ? "" : "  (registered: " + String.join(", ", registered) + ")";
        InputDialog prompt = new InputDialog(shell, "Open Model",
                "Metamodel namespace URI for " + modelName + hint + ":", initial,
                value -> value == null || value.isBlank() ? "Enter a metamodel namespace URI." : null);
        return prompt.open() == Window.OK ? prompt.getValue().trim() : null;
    }

    private static Object firstElement(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection && !selection.isEmpty()) {
            return selection.getFirstElement();
        }
        return null;
    }
}
