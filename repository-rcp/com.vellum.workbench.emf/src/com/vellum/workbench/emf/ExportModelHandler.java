package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.util.Map;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Export Model action (the inverse of {@link ImportModelHandler}): serializes the project selected in the Model
 * Explorer back out to a standard EMF {@code .xmi} file, using the same {@link EmfModelMapper} the reflective editor
 * and Import use. Works on any workspace project (local, shared, or checked out) — no server connection required.
 */
public final class ExportModelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        ProjectSpaceView project = selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Export Model", "Select a project in the Model Explorer to export.");
            return null;
        }

        EPackage metamodel = pickMetamodel(shell);
        if (metamodel == null) {
            return null; // cancelled, or no metamodel registered (already reported)
        }

        FileDialog fileDialog = new FileDialog(shell, SWT.SAVE);
        fileDialog.setText("Export EMF Model");
        fileDialog.setFilterExtensions(new String[] {"*.xmi", "*.xml", "*.*"});
        fileDialog.setFileName(project.projectId() + ".xmi");
        fileDialog.setOverwrite(true);
        String path = fileDialog.open();
        if (path == null) {
            return null;
        }

        try {
            ProjectSpace space = project.open();
            EmfModelMapper mapper = new EmfModelMapper();
            ResourceSet resourceSet = mapper.newResourceSet(metamodel);
            XMIResource resource = mapper.toResource(
                    EmfModelMapper.domainOnly(space.project()), metamodel, resourceSet, URI.createFileURI(path));
            resource.save(Map.of());
            MessageDialog.openInformation(shell, "Export Model",
                    "Exported " + project.projectId() + " to " + path + ".");
        } catch (RuntimeException | java.io.IOException failed) {
            MessageDialog.openError(shell, "Export Model",
                    "Could not export " + project.projectId() + " to " + path + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    private static ProjectSpaceView selectedProject(ExecutionEvent event) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured && !structured.isEmpty()) {
            Object first = structured.getFirstElement();
            if (first instanceof ProjectSpaceView project) {
                return project;
            }
            if (first instanceof StructuredEntry entry) {
                return entry.project();
            }
        }
        return null;
    }

    /** Picks a registered metamodel: auto-selects a lone one, prompts when several, guides when none (mirrors Import). */
    private static EPackage pickMetamodel(Shell shell) {
        Set<String> nsUris = WorkbenchMetamodels.registry().registeredNsUris();
        if (nsUris.isEmpty()) {
            MessageDialog.openInformation(shell, "Export Model",
                    "Register the model's metamodel first (File → Register Metamodel…).");
            return null;
        }
        String nsUri;
        if (nsUris.size() == 1) {
            nsUri = nsUris.iterator().next();
        } else {
            ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
            dialog.setTitle("Export Model");
            dialog.setMessage("Select the model's metamodel:");
            dialog.setElements(nsUris.toArray());
            if (dialog.open() != Window.OK) {
                return null;
            }
            nsUri = (String) dialog.getFirstResult();
        }
        return nsUri == null ? null : WorkbenchMetamodels.registry().resolve(nsUri).orElse(null);
    }
}
