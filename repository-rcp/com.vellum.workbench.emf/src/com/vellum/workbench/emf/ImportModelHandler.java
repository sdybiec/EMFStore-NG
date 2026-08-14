package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Path;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Import Model action (M2/M4 onboarding; drill-down {@code vellum-rcp-emf-onboarding.md} §5,
 * {@code vellum-rcp-share-checkout.md} §4): brings an EMF {@code .xmi} model into the workspace as a <b>LOCAL</b>
 * project — the source the {@link com.vellum.workbench.ui.session.WorkbenchSession Share} action promotes to a server. It
 * resolves the model's metamodel through the M2 registry ({@link WorkbenchMetamodels}), maps the resource to a
 * versioned {@link Project} with the same {@link EmfModelMapper} the reflective editor uses, and registers it via
 * the kit's {@link WorkspaceModel#createLocal}. No server connection required.
 */
public final class ImportModelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Import Model", "The workspace is not ready yet.");
            return null;
        }

        EPackage metamodel = pickMetamodel(shell);
        if (metamodel == null) {
            return null; // cancelled, or no metamodel registered (already reported)
        }

        FileDialog fileDialog = new FileDialog(shell, SWT.OPEN);
        fileDialog.setText("Import EMF Model");
        fileDialog.setFilterExtensions(new String[] {"*.xmi", "*.xml", "*.*"});
        String path = fileDialog.open();
        if (path == null) {
            return null;
        }

        String modelName = baseName(path);
        Project project;
        try {
            EmfModelMapper mapper = new EmfModelMapper();
            ResourceSet resourceSet = mapper.newResourceSet(metamodel);
            XMIResource resource = mapper.loadXmi(resourceSet, URI.createFileURI(path), Path.of(path));
            // Wrap the domain graph in the reserved structure so the model is browsable/openable under the project.
            project = mapper.toStructuredProject(resource, modelName, metamodel.getNsURI());
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Import Model",
                    "Could not read the model at " + path + " against " + metamodel.getNsURI() + ".\n\n"
                            + failed.getMessage());
            return null;
        }

        InputDialog idDialog = new InputDialog(shell, "Import Model",
                "Local project id:", modelName, id -> id == null || id.isBlank() ? "A project id is required" : null);
        if (idDialog.open() != Window.OK) {
            return null;
        }
        String projectId = idDialog.getValue().trim();

        try {
            workspace.createLocal(projectId, projectId, project);
            MessageDialog.openInformation(shell, "Import Model",
                    "Imported " + projectId + " as a local project. Use Share… to promote it to a server.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Import Model",
                    "Could not create the local project " + projectId + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    /** Picks a registered metamodel: auto-selects a lone one, prompts when there are several, guides when there are none. */
    private static EPackage pickMetamodel(Shell shell) {
        Set<String> nsUris = WorkbenchMetamodels.registry().registeredNsUris();
        if (nsUris.isEmpty()) {
            MessageDialog.openInformation(shell, "Import Model",
                    "Register the model's metamodel first (Vellum → Register Metamodel…).");
            return null;
        }
        String nsUri;
        if (nsUris.size() == 1) {
            nsUri = nsUris.iterator().next();
        } else {
            ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
            dialog.setTitle("Import Model");
            dialog.setMessage("Select the model's metamodel:");
            dialog.setElements(nsUris.toArray());
            if (dialog.open() != Window.OK) {
                return null;
            }
            nsUri = (String) dialog.getFirstResult();
        }
        return nsUri == null ? null : WorkbenchMetamodels.registry().resolve(nsUri).orElse(null);
    }

    private static String baseName(String path) {
        String name = Path.of(path).getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
