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
    // A live model pre-materialized off the UI thread by Open Model's progress dialog, adopted by the editor's init.
    // Transient and NOT part of identity: it is a one-shot handoff, so re-opening the same model still matches the
    // existing editor rather than spawning a duplicate.
    private final transient PreparedLiveModel prepared;
    // The historical counterpart, and REQUIRED rather than optional when version() is set — see initHistorical.
    // Transient and not part of identity for the same reason as prepared: re-opening a version already open must
    // match the existing editor, which is also what makes the four-argument constructor below useful on its own.
    private final transient PreparedHistoricalModel preparedHistorical;

    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri) {
        this(projectId, modelName, metamodelNsUri, null, null, null);
    }

    /**
     * A historical input with no snapshot attached. This is an <b>identity</b> — what {@code findEditor} is asked
     * with, and what equality is computed from — not something the editor can open: {@code initHistorical} refuses
     * an input that carries no materialized snapshot, because fetching one is a round trip and the editor opens on
     * the display thread. Use the five-argument constructor to open.
     */
    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri, VersionId version) {
        this(projectId, modelName, metamodelNsUri, version, null, null);
    }

    /** A live (non-historical) input carrying a resource pre-built off the UI thread (Open Model's progress dialog). */
    public ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri,
                                      PreparedLiveModel prepared) {
        this(projectId, modelName, metamodelNsUri, null, prepared, null);
    }

    /** A historical input carrying the snapshot Open Version fetched off the UI thread — the openable form. */
    ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri, VersionId version,
                               PreparedHistoricalModel preparedHistorical) {
        this(projectId, modelName, metamodelNsUri, version, null, preparedHistorical);
    }

    private ReflectiveModelEditorInput(String projectId, String modelName, String metamodelNsUri, VersionId version,
                                       PreparedLiveModel prepared, PreparedHistoricalModel preparedHistorical) {
        this.projectId = projectId;
        this.modelName = modelName;
        this.metamodelNsUri = metamodelNsUri;
        this.version = version;
        this.prepared = prepared;
        this.preparedHistorical = preparedHistorical;
    }

    /** The off-UI-thread-materialized live model to adopt, or {@code null} to build in the editor. */
    PreparedLiveModel prepared() {
        return prepared;
    }

    /** The off-UI-thread-fetched historical snapshot to adopt, or {@code null} — which the editor refuses. */
    PreparedHistoricalModel preparedHistorical() {
        return preparedHistorical;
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
