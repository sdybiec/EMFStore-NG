package com.vellum.workbench.emf;

import java.util.Objects;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * Identifies a versioned model open in the reflective editor (drill-down {@code vellum-rcp-emf-onboarding.md} §5):
 * the checked-out project, the model resource's name, and the metamodel namespace URI the editor materializes it
 * against. Non-persistable — a session's checkouts do not survive a workbench restart — and value-equal on its three
 * fields so re-opening the same model activates the existing editor instead of a duplicate.
 */
public final class ReflectiveModelEditorInput implements IEditorInput {

    private final String projectId;
    private final String modelName;
    private final String metamodelNsUri;

    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri) {
        this.projectId = projectId;
        this.modelName = modelName;
        this.metamodelNsUri = metamodelNsUri;
    }

    public String projectId() {
        return projectId;
    }

    public String modelName() {
        return modelName;
    }

    public String metamodelNsUri() {
        return metamodelNsUri;
    }

    @Override
    public String getName() {
        return modelName;
    }

    @Override
    public String getToolTipText() {
        return modelName + " [" + projectId + "]";
    }

    @Override
    public boolean exists() {
        return false;
    }

    @Override
    public ImageDescriptor getImageDescriptor() {
        return PlatformUI.getWorkbench().getSharedImages().getImageDescriptor(ISharedImages.IMG_OBJ_ELEMENT);
    }

    @Override
    public IPersistableElement getPersistable() {
        return null;
    }

    @Override
    public <T> T getAdapter(Class<T> adapter) {
        return null;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof ReflectiveModelEditorInput input
                && Objects.equals(projectId, input.projectId)
                && Objects.equals(modelName, input.modelName)
                && Objects.equals(metamodelNsUri, input.metamodelNsUri);
    }

    @Override
    public int hashCode() {
        return Objects.hash(projectId, modelName, metamodelNsUri);
    }
}
