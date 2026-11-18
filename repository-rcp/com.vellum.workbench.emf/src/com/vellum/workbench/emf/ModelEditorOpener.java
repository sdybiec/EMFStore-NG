package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorSelection;
import com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.content.IContentTypeManager;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.ui.URIEditorInput;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;

/**
 * Opens a model in the right editor (drill-down {@code vellum-rcp-emf-onboarding.md} §5, §4.1): if a purpose-built
 * EMF editor is registered for the model's content type, open <em>it</em>; otherwise open Vellum's reflective editor.
 * This is where the Model Explorer's "open" action (double-click a MODEL node) lands.
 *
 * <p>A registered content-type editor — e.g. a metamodel's generated EMF editor — is a standalone editor that loads
 * from a URI. It is opened on a {@code vellum:} URI ({@link VellumModelUri}) so {@link VellumLiveResourceFactory}
 * materializes the checked-out model and records its edits to the {@code ProjectSpace}: the generated editor edits a
 * live, versioned model with no modification. The reflective editor, by contrast, takes a {@link
 * ReflectiveModelEditorInput} and adopts the off-thread-prepared model when one is supplied.
 *
 * <p>Content type is resolved by <em>content</em>, not file name: a Vellum model has no file on disk, so a minimal
 * XMI probe carrying the metamodel namespace lets a generated content type's namespace describer recognize it — a
 * bare name match would miss it, since a model name carries no metamodel-specific extension.
 */
public final class ModelEditorOpener {

    /** The reflective editor contributed by this bundle (declared in {@code plugin.xml}). */
    public static final String REFLECTIVE_EDITOR_ID = ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID;

    private final ModelEditorSelector selector = new ModelEditorSelector(new WorkbenchEditorRegistry());

    /**
     * Open the live checked-out model {@code modelName} of {@code projectId} (metamodel {@code nsUri}). Chooses a
     * registered content-type editor when one exists (opened on a {@code vellum:} URI), else the reflective editor
     * (which adopts {@code prepared} when present).
     */
    public IEditorPart open(IWorkbenchPage page, String projectId, String modelName, String nsUri,
            PreparedLiveModel prepared) throws PartInitException {
        return open(page, projectId, modelName, nsUri, prepared, null);
    }

    /**
     * As {@link #open(IWorkbenchPage, String, String, String, PreparedLiveModel)}, additionally offering the model's
     * <b>schema</b> content-type ({@code schema}, as stamped on its structure node — ADR 0014) to the family that owns
     * it, so a family with no probeable serialization can route its own editor.
     *
     * <p><b>Two axes, one ordering.</b> The ids a {@code ContentTypeHandler} derives from the schema go <em>ahead</em>
     * of the ones the platform's content probe finds, because a family naming its own editor is a stronger statement
     * than a describer recognizing a byte pattern. Nothing else changes: the ids are still most-specific-first,
     * {@link ModelEditorSelector} still requires each to resolve to a purpose-built registered editor, and an
     * unmatched id costs one lookup. For EMF — whose handler contributes nothing, because the XMI probe below already
     * answers correctly — the list is byte-for-byte what it was.
     */
    public IEditorPart open(IWorkbenchPage page, String projectId, String modelName, String nsUri,
            PreparedLiveModel prepared, ContentType schema) throws PartInitException {
        EditorSelection selection = selector.select(editorContentTypeIds(nsUri, schema));
        // A live model is edited in one kind of editor at a time (LiveModels): say so before opening, not after.
        String refused = LiveModels.refusal(projectId, nsUri, !selection.isReflective());
        if (refused != null) {
            throw new PartInitException(refused);
        }
        if (selection.isReflective()) {
            // Through openOrReport, like openReflective: an init failure here would otherwise come back as an
            // error tab and a normal return. The generated-editor branch below cannot have the same check,
            // because the editor id came from content-type selection and its part type is not ours to name.
            return openOrReport(page,
                    new ReflectiveModelEditorInput(projectId, modelName, nsUri, prepared), REFLECTIVE_EDITOR_ID);
        }
        URIEditorInput input = new URIEditorInput(VellumModelUri.of(projectId, modelName, nsUri), modelName);
        IEditorPart editor = page.openEditor(input, selection.editorId());
        try {
            recordPerCommand(editor); // before keepClean: bind recording first, cosmetics after
        } catch (UnsupportedCommandStackException unsupported) {
            // The editor opened and cannot record correctly, so it does not get to hold a live model. Close it and
            // fail the open: leaving it up would put an editable model in front of the user that writes a change
            // package nobody can trust, which is worse than not opening. The message names what the editor's author
            // must change, and PartInitException is what the workbench already renders to the user.
            page.closeEditor(editor, false);
            throw new PartInitException(unsupported.getMessage(), unsupported);
        }
        keepClean(editor);
        return editor;
    }

    /**
     * Open a specific model input in the reflective editor, bypassing content-type selection. Used for opens that
     * must <em>not</em> route to a registered generated editor: a read-only historical version (a
     * {@link ReflectiveModelEditorInput} bound to a {@code VersionId}) needs the reflective editor's read-only,
     * recorder-free path — the generated editor shell (§4.2) always materializes a <em>live</em>, change-recorded
     * model, which is wrong for a point-in-time viewer.
     */
    public IEditorPart openReflective(IWorkbenchPage page, ReflectiveModelEditorInput input) throws PartInitException {
        String refused = input.isReadOnly() ? null
                : LiveModels.refusal(input.projectId(), input.metamodelNsUri(), false);
        if (refused != null) {
            throw new PartInitException(refused);
        }
        return openOrReport(page, input, REFLECTIVE_EDITOR_ID);
    }

    /**
     * {@code page.openEditor}, with the platform's substitution on an init failure turned back into the exception
     * the editor already threw.
     *
     * <h2>What openEditor does with a PartInitException, which is not what it looks like</h2>
     * <b>It swallows it.</b> {@code WorkbenchPage.openEditor} catches a {@link PartInitException} raised inside an
     * editor's {@code init}, substitutes {@code org.eclipse.ui.internal.ErrorEditorPart} and <b>returns
     * normally</b> — with the failed input's own title and tooltip on the tab. So a
     * {@code try { openEditor(…) } catch (PartInitException)} around it never fires for the most likely failure
     * there is, and every such block in this workbench was dead for it: {@code OpenVersionHandler}'s and
     * {@code OpenModelHandler}'s {@code MessageDialog.openError} could not be reached by an init failure.
     *
     * <p>Measured rather than read. A test written the obvious way failed with <i>"the editor opened"</i>, and
     * the diagnostic run reported {@code part=org.eclipse.ui.internal.ErrorEditorPart}. The catch is <em>not</em>
     * entirely dead and that is why it stays: {@code openEditor} does throw when no editor is registered for the
     * id, which is a different failure from the editor refusing its input.
     *
     * <h2>Why detect it here rather than leave the tab</h2>
     * The error tab shows the reason, which a dialog would struggle to recover — the status lives on an internal
     * part. But it drops the context the <em>caller</em> has and the editor does not: which project, which
     * version, which action the user took. The handlers already compose that message and then could not show it.
     *
     * <p>So the substitution is detected by asking whether the part is the one that was requested — no internal
     * API, just {@code instanceof} — the failed tab is closed so a dead editor is not left in the user's face,
     * and the exception is re-raised for the handler to report with its own context. The detail stays in the
     * Error Log either way, and the message says so.
     */
    private static IEditorPart openOrReport(IWorkbenchPage page, ReflectiveModelEditorInput input, String editorId)
            throws PartInitException {
        IEditorPart opened = page.openEditor(input, editorId);
        if (opened instanceof ReflectiveModelEditor) {
            return opened;
        }
        page.closeEditor(opened, false);
        throw new PartInitException("Could not open " + input.getName()
                + ": the editor refused the input. The reason is in the Error Log "
                + "(Window ▸ Show View ▸ Error Log).");
    }

    /**
     * Keep a generated EMF editor from ever showing "dirty". Its edits are recorded to the {@code ProjectSpace} as
     * they are made ({@link VellumLiveResource}), so the editor owns no separate save state — but it drives dirty off
     * its command stack, which would prompt to save on close and mislead (save is a no-op, and closing without saving
     * does not discard already-recorded edits). Marking the command stack "saved" after every change keeps the editor
     * clean while leaving undo/redo intact. No-op for an editor that is not an {@link IEditingDomainProvider}.
     */
    private static void keepClean(IEditorPart editor) {
        if (editor instanceof IEditingDomainProvider provider
                && provider.getEditingDomain().getCommandStack() instanceof BasicCommandStack commandStack) {
            commandStack.saveIsDone();
            commandStack.addCommandStackListener(event -> commandStack.saveIsDone());
        }
    }

    /**
     * Tells a live resource which command stack is editing it, so its edits are recorded per command.
     *
     * <p>A {@link VellumLiveResource} installs a per-notification recorder when it materializes, because at that
     * point no editor exists and no command stack does either. This is the first moment one does. Without it the
     * generated editor's edits reach the change package as a flat run of operations while
     * {@code ReflectiveModelEditor}'s arrive grouped and labelled — the same product describing the same edit two
     * different ways depending on which editor made it.
     *
     * <p>Called for every editor that provides an editing domain, and a no-op for one that does not; the binding
     * itself is idempotent, so opening a second editor on the same resource changes nothing.
     */
    private static void recordPerCommand(IEditorPart editor) {
        if (!(editor instanceof IEditingDomainProvider provider)) {
            return;
        }
        EditingDomain domain = provider.getEditingDomain();
        if (domain == null || domain.getResourceSet() == null) {
            return;
        }
        for (Resource resource : List.copyOf(domain.getResourceSet().getResources())) {
            if (LiveModels.bindLent(resource, editor.getSite().getId(), domain.getCommandStack())) {
                continue; // the space's live model, lent to this editor (slice 4)
            }
            if (resource instanceof VellumLiveResource live) {
                live.bindCommandStack(editor.getSite().getId(), domain.getCommandStack());
            }
        }
    }

    /**
     * The editor content-type ids to try for a model, most-specific first: the ids the model's <b>schema</b> family
     * offers for {@code schema} (ADR 0014 — empty when it records none, no handler is bound, or the family has no
     * opinion), then the ids the platform's content probe finds for {@code nsUri}.
     *
     * <p>Public and standalone because it is the whole of the routing decision and a pure function of its two inputs
     * — which is what makes "a family's offer outranks the probe, and an unregistered offer costs one lookup" a thing
     * a test can state rather than a property of an editor-opening side effect.
     */
    public static List<String> editorContentTypeIds(String nsUri, ContentType schema) {
        List<String> ids = new ArrayList<>(WorkspaceActions.editorContentTypeIds(schema));
        ids.addAll(contentTypeIds(nsUri));
        return ids;
    }

    /**
     * The content-type ids for a model with root namespace {@code nsUri}. Detection is by <em>content</em> with a
     * {@code null} file name (a Vellum model has no file, so a name carries no useful extension): the platform then
     * runs content-type describers against the probe, and a generated content type's namespace describer matches it.
     */
    private static List<String> contentTypeIds(String nsUri) {
        IContentTypeManager manager = Platform.getContentTypeManager();
        if (manager == null) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        try (InputStream probe = namespaceProbe(nsUri)) {
            for (IContentType contentType : manager.findContentTypesFor(probe, null)) {
                ids.add(contentType.getId());
            }
        } catch (IOException ignored) {
            // Fall through with whatever matched (or nothing, ⇒ reflective).
        }
        return ids;
    }

    /**
     * A minimal XMI document whose root element is in namespace {@code nsUri}, for content-type matching. It carries
     * the XMI namespace so a generated content type's XMI namespace describer ({@code kind="xmi"}) recognizes it.
     */
    static InputStream namespaceProbe(String nsUri) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<v:Root xmlns:xmi=\"http://www.omg.org/XMI\" xmi:version=\"2.0\" xmlns:v=\""
                + (nsUri == null ? "" : nsUri) + "\"/>";
        return new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8));
    }
}
