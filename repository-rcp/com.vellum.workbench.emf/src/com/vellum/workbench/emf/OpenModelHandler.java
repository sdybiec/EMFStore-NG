package com.vellum.workbench.emf;


import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.model.ModelElement;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.lang.reflect.InvocationTargetException;
import java.util.Set;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Opens the selected model in the reflective editor (M2; drill-down {@code vellum-rcp-emf-onboarding.md} §5). The
 * model's metamodel is recorded on its reserved-structure node ({@link Structure#METAMODEL_NS_URI}, stamped by the
 * mapper at import/share), so when that metamodel is registered the model opens straight away with no prompt. Failing
 * that, it falls back to the id persisted with the project at share time (ADR 0008 phase 4); the prompt survives only
 * for a model that records no metamodel and whose project carries no registered id, or one not registered here.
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
        Set<String> registered = WorkbenchMetamodels.registry().registeredNsUris();

        // Open the project's snapshot and, when the model already names a registered metamodel, build its EMF resource
        // — all under a progress dialog off the UI thread, so a large model shows progress instead of freezing. Only a
        // model that records no registered metamodel falls back to the prompt (then the editor materializes on open).
        OpenPrep prep;
        try {
            prep = prepareUnderProgress(entry, projectId, modelName);
        } catch (InvocationTargetException failed) {
            Throwable cause = failed.getCause() != null ? failed.getCause() : failed;
            MessageDialog.openError(shell, "Open Model", "Could not open " + modelName + ".\n\n" + cause.getMessage());
            return null;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }

        String nsUri = prep.nsUri();
        PreparedLiveModel prepared = prep.prepared();
        if (nsUri == null) {
            // The node recorded no registered metamodel. Fall back to the id persisted with the project at share time
            // (ADR 0008 phase 4) before prompting, so a legacy model in a metamodel-tagged project still opens with no
            // prompt. The project is already open, so materializing on open (and, failing all else, the prompt) is cheap.
            String stored = storedMetamodelId(shell, projectId);
            if (stored != null && WorkbenchMetamodels.registry().isRegistered(stored)) {
                nsUri = stored;
            } else {
                nsUri = promptForNsUri(shell, modelName, registered, prep.recorded() != null ? prep.recorded() : stored);
                if (nsUri == null) {
                    return null;
                }
            }
        }

        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            opener.open(page, projectId, modelName, nsUri, prepared, prep.schema());
        } catch (PartInitException | org.eclipse.core.commands.ExecutionException failed) {
            MessageDialog.openError(shell, "Open Model",
                    "Could not open " + modelName + ".\n\n" + failed.getMessage());
        }
        return null;
    }

    /**
     * Opens the project's snapshot and, when its recorded metamodel <em>resolves</em>, builds the model — under a
     * progress dialog, off the UI thread. Resolution goes through {@link RegistryMetamodelResolver}, which covers both
     * a dynamic {@code .ecore} metamodel the user registered <em>and</em> a generated metamodel on EMF's global
     * {@link EPackage.Registry} (e.g. the Extended Library sample) — so a generated model opens with no prompt even
     * though it was never hand-registered. Returns the resolved metamodel URI and the built model when known, else
     * just what the node recorded (so the caller can prompt). Rethrows failure as {@link InvocationTargetException}.
     */
    private static OpenPrep prepareUnderProgress(StructuredEntry entry, String projectId, String modelName)
            throws InvocationTargetException, InterruptedException {
        OpenPrep[] box = {new OpenPrep(null, null, null, null)};
        // busyCursorWhile runs off the UI thread with a busy cursor, escalating to a modal progress dialog only when
        // the open runs long — so a small model opens with no flash, a large one shows progress instead of freezing.
        PlatformUI.getWorkbench().getProgressService().busyCursorWhile(monitor -> {
            monitor.beginTask("Opening " + modelName + "…", IProgressMonitor.UNKNOWN);
            try {
                ProjectSpace space = entry.project().open(); // the snapshot read — off the UI thread
                // Reads of the model, so on its thread (ProjectSpace#useModelThread); the open above stays here.
                String recorded = space.onModelThread(() -> recordedMetamodelNsUri(space, entry));
                ContentType schema = space.onModelThread(() -> recordedContentType(space, entry));
                EPackage metamodel = recorded == null
                        ? null : new RegistryMetamodelResolver().resolve(recorded).orElse(null);
                box[0] = metamodel != null
                        ? new OpenPrep(recorded, recorded, schema,
                                ReflectiveModelEditor.materialize(projectId, modelName, metamodel))
                        : new OpenPrep(null, recorded, schema, null); // metamodel unresolvable — the caller prompts
            } finally {
                monitor.done();
            }
        });
        return box[0];
    }

    /**
     * The metamodel id persisted with the project at share time (ADR 0008 phase 3), read back through the connected
     * repository session; {@code null} when no session is connected, the project records none, or the lookup fails (a
     * legacy project, or an offline read) — the caller then falls back to prompting.
     */
    private static String storedMetamodelId(Shell shell, String projectId) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            return null;
        }
        try {
            // Off the display thread: this is a server read on the path to opening an editor, and it runs before
            // the fallback prompt — so on an unreachable server the workbench froze and then asked a question.
            // The catch below is unchanged: BackgroundWork rethrows a RuntimeException exactly as it was.
            String id = BackgroundWork.run(shell, "Looking up the project's metamodel…",
                    () -> session.client().metamodelOf(projectId));
            return id != null && !id.isBlank() ? id : null;
        } catch (RuntimeException lookupFailed) {
            return null; // offline, or a server that does not record the id — prompt instead
        }
    }

    /** The metamodel URI the model node records, read from an already-open space; {@code null} if it records none. */
    private static String recordedMetamodelNsUri(ProjectSpace space, StructuredEntry entry) {
        ModelElement element = space.project().element(entry.node().id());
        return element != null && element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String uri
                && !uri.isBlank() ? uri : null;
    }

    /**
     * The model node's <b>schema</b> content-type ({@link Structure#CONTENT_TYPE}, ADR 0014), or {@code null} when the
     * node records none (a model shared before it existed) or records one that will not parse. Offered to the owning
     * family at open so it can route its own editor; never used to resolve the metamodel, which stays the nsURI's job.
     */
    private static ContentType recordedContentType(ProjectSpace space, StructuredEntry entry) {
        ModelElement element = space.project().element(entry.node().id());
        if (element == null || !(element.getAttribute(Structure.CONTENT_TYPE) instanceof String raw) || raw.isBlank()) {
            return null;
        }
        try {
            return ContentType.parse(raw);
        } catch (RuntimeException unparseable) {
            return null; // a stamp this build does not understand routes by the probe, exactly as before
        }
    }

    /**
     * The open/prepare result: the resolved metamodel URI + built model when known, else what the node recorded, plus
     * the schema content-type the node records (for editor routing).
     */
    private record OpenPrep(String nsUri, String recorded, ContentType schema, PreparedLiveModel prepared) {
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
