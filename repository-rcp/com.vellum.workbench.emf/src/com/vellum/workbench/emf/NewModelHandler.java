package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.providers.StructuredEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * New Model…: creates an empty EMF model in the selected project's reserved structure. Picks a registered metamodel
 * (M2 registry) and a concrete root {@link EClass}, then adds a default root plus a {@code Model} node under the
 * selected folder (or the project root) via {@link EmfModelMapper#addEmptyModel}. A pending change — commit to
 * publish it; open the new model to start editing.
 */
public final class NewModelHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        ProjectSpaceView project = selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "New Model", "Select a project or folder.");
            return null;
        }
        EPackage metamodel = pickMetamodel(shell);
        if (metamodel == null) {
            return null; // cancelled, or nothing registered (already reported)
        }
        EClass rootClass = pickRootClass(shell, metamodel);
        if (rootClass == null) {
            return null;
        }
        InputDialog nameDialog = new InputDialog(shell, "New Model", "Model name:", rootClass.getName(),
                name -> name == null || name.isBlank() ? "A model name is required" : null);
        if (nameDialog.open() != Window.OK) {
            return null;
        }

        try {
            ProjectSpace space = project.open();
            EmfModelMapper.addEmptyModel(space, metamodel, rootClass, selectedFolderPath(event),
                    nameDialog.getValue().trim());
            refreshNavigator(event);
            MessageDialog.openInformation(shell, "New Model",
                    "Created '" + nameDialog.getValue().trim() + "'. Open it to edit; commit " + project.projectId()
                            + " to publish it.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "New Model", "Could not create the model.\n\n" + failed.getMessage());
        }
        return null;
    }

    /** Picks a registered metamodel: auto-selects a lone one, prompts when several, guides when none (mirrors Import). */
    private static EPackage pickMetamodel(Shell shell) {
        Set<String> nsUris = WorkbenchMetamodels.registry().registeredNsUris();
        if (nsUris.isEmpty()) {
            MessageDialog.openInformation(shell, "New Model",
                    "Register the model's metamodel first (File → Register Metamodel…).");
            return null;
        }
        String nsUri;
        if (nsUris.size() == 1) {
            nsUri = nsUris.iterator().next();
        } else {
            ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
            dialog.setTitle("New Model");
            dialog.setMessage("Select the metamodel:");
            dialog.setElements(nsUris.toArray());
            if (dialog.open() != Window.OK) {
                return null;
            }
            nsUri = (String) dialog.getFirstResult();
        }
        return nsUri == null ? null : WorkbenchMetamodels.registry().resolve(nsUri).orElse(null);
    }

    /** Picks a concrete root {@link EClass} from the metamodel (abstract/interface classes cannot be instantiated). */
    private static EClass pickRootClass(Shell shell, EPackage metamodel) {
        List<EClass> concrete = new ArrayList<>();
        for (EClassifier classifier : metamodel.getEClassifiers()) {
            if (classifier instanceof EClass eClass && !eClass.isAbstract() && !eClass.isInterface()) {
                concrete.add(eClass);
            }
        }
        if (concrete.isEmpty()) {
            MessageDialog.openInformation(shell, "New Model",
                    metamodel.getNsURI() + " has no instantiable classes.");
            return null;
        }
        if (concrete.size() == 1) {
            return concrete.get(0);
        }
        ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider() {
            @Override
            public String getText(Object element) {
                return ((EClass) element).getName();
            }
        });
        dialog.setTitle("New Model");
        dialog.setMessage("Select the model's root type:");
        dialog.setElements(concrete.toArray());
        return dialog.open() == Window.OK ? (EClass) dialog.getFirstResult() : null;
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

    /** The folder to create under: a selected folder's path, else the project root (""). */
    private static String selectedFolderPath(ExecutionEvent event) {
        if (HandlerUtil.getCurrentSelection(event) instanceof IStructuredSelection selection
                && selection.getFirstElement() instanceof StructuredEntry entry
                && entry.node().kind() == NodeKind.FOLDER) {
            return entry.node().path();
        }
        return "";
    }

    private static void refreshNavigator(ExecutionEvent event) {
        IWorkbenchPart part = HandlerUtil.getActivePart(event);
        if (part instanceof ModelExplorerView view) {
            view.refresh();
        }
    }
}
