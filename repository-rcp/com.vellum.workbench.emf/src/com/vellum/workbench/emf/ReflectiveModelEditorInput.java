package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.version.VersionId;
import java.util.Objects;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * Identifies a versioned model open in the reflective editor (drill-down {@code vellum-rcp-emf-onboarding.md} §5,
 * {@code vellum-rcp-history-browser.md} §9): the project, the model resource's name, and the metamodel namespace URI
 * the editor materializes it against. When {@link #version()} is set the input is a <em>read-only historical</em>
 * version fetched with {@code checkoutVersion} (History Browser §9); when {@code null} it is the live workspace
 * checkout that records edits. Non-persistable — a session's checkouts do not survive a workbench restart — and
 * value-equal on all four fields so re-opening the same model (or the same historical version) activates the existing
 * editor instead of a duplicate, while a historical version opens beside the live editor rather than replacing it.
 */
public final class ReflectiveModelEditorInput implements IEditorInput {

    private final String projectId;
    private final String modelName;
    private final String metamodelNsUri;
    private final VersionId version; // null ⇒ live workspace checkout; non-null ⇒ read-only historical version (§9)

    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri) {
        this(projectId, modelName, metamodelNsUri, null);
    }

    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri, VersionId version) {
        this.projectId = projectId;
        this.modelName = modelName;
        this.metamodelNsUri = metamodelNsUri;
        this.version = version;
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

    /** The historical version this input opens read-only, or {@code null} for the live workspace checkout. */
    public VersionId version() {
        return version;
    }

    /** Whether this input is a read-only historical version (History Browser §9). */
    public boolean isReadOnly() {
        return version != null;
    }

    @Override
    public String getName() {
        return version == null ? modelName : modelName + " @ " + version.value();
    }

    @Override
    public String getToolTipText() {
        return version == null
                ? modelName + " [" + projectId + "]"
                : modelName + " [" + projectId + " @ " + version.value() + " — read-only]";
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
                && Objects.equals(metamodelNsUri, input.metamodelNsUri)
                && Objects.equals(version, input.version);
    }

    @Override
    public int hashCode() {
        return Objects.hash(projectId, modelName, metamodelNsUri, version);
    }
}
