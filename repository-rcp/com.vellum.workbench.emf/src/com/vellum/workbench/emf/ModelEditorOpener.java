package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorRegistry;
import com.humanfactor.emf.repository.clientkit.editor.EditorSelection;
import com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.logging.PlatformLog;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExtensionRegistry;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.core.runtime.content.IContentTypeManager;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.ui.URIEditorInput;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.impl.EPackageImpl;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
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
 * <p>Content type is resolved by <em>namespace</em>, not file name: a Vellum model has no file on disk, and its name
 * carries no metamodel-specific extension, so the content types are the ones whose describer declares the model's
 * namespace ({@link #namespaceContentTypes}).
 *
 * <p><b>The choice is reported.</b> Each open logs, to the platform log (the Error Log view), which editor was chosen,
 * every content type tried and what each was bound to — once per metamodel and decision in a session, so a fallback
 * to the reflective editor is never silent and an editor that opens many models does not fill the log
 * ({@link EditorChoiceReport}).
 */
public final class ModelEditorOpener {

    /** The reflective editor contributed by this bundle (declared in {@code plugin.xml}). */
    public static final String REFLECTIVE_EDITOR_ID = ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID;

    private static final PlatformLog LOG = PlatformLog.forClass(ModelEditorOpener.class);

    /** The decisions reported this session; see {@link EditorChoiceReport.Seen}. */
    private static final EditorChoiceReport.Seen REPORTED = new EditorChoiceReport.Seen();

    /**
     * The editor chosen for a model, and the decision in {@link EditorChoiceReport}'s words.
     *
     * @param selection the editor to open
     * @param decision  which editor, every content type tried and what it was bound to
     */
    public record EditorChoice(EditorSelection selection, String decision) {
    }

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
     * it, so a family whose models declare no content type for their namespace can route its own editor.
     *
     * <p><b>Two axes, one ordering.</b> The ids a {@code ContentTypeHandler} derives from the schema go <em>ahead</em>
     * of the ones declared for the namespace, because a family naming its own editor is a stronger statement than a
     * describer naming a namespace. Nothing else changes: the ids are still most-specific-first,
     * {@link ModelEditorSelector} still requires each to resolve to a purpose-built registered editor, and an
     * unmatched id costs one lookup. For EMF — whose handler contributes nothing, because the namespace's own
     * declarations already answer — the list is exactly the namespace's.
     */
    public IEditorPart open(IWorkbenchPage page, String projectId, String modelName, String nsUri,
            PreparedLiveModel prepared, ContentType schema) throws PartInitException {
        EditorChoice choice = choose(nsUri, schema);
        EditorSelection selection = choice.selection();
        if (REPORTED.firstTime(nsUri, choice.decision())) {
            LOG.info(EditorChoiceReport.message(modelName, nsUri, choice.decision()));
        }
        // A live model is edited in one kind of editor at a time (LiveModels): say so before opening, not after. An
        // editor already known to refuse will not be opened, so the open is a reflective one for this purpose.
        boolean generated = !selection.isReflective() && !CANNOT_RECORD.contains(selection.editorId());
        String refused = LiveModels.refusal(projectId, nsUri, generated);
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
        return openIn(page, selection.editorId(), projectId, modelName, nsUri, prepared);
    }

    /** Editors refused this session because they cannot record: each is tried once, so its open and close show once. */
    private static final Set<String> CANNOT_RECORD = ConcurrentHashMap.newKeySet();

    /**
     * Opens the live model in {@code editorId}, a purpose-built editor, on a {@code vellum:} URI; or, when that editor
     * cannot record a live model, in the reflective editor instead, with a note saying why.
     *
     * <h2>Why fall back rather than fail</h2>
     * An editor whose editing domain is not built on a {@code VellumCommandStack} cannot record the user's edits as
     * the commands they ran, and is refused the model ({@link UnsupportedCommandStackException}); leaving it open would
     * put in front of the user an editable model whose change package nobody can trust. The open used to fail there,
     * with that message as an error. But the model has an editor that can record it, the reflective one, and a stock
     * EMF editor is the commonest editor there is: failing made "a generated editor is registered" worse than "none
     * is". So the refused editor is closed, the live model is taken back from it, and the reflective editor opens with
     * the reason on the status line and in the Error Log. The editor is not tried again this session, so the user sees
     * its open-and-close once and every later open goes straight to the reflective editor.
     *
     * <p>Public and separate from {@link #open} because the editor is the input: a test can name an editor that
     * cannot record without registering it for a content type, which would route every model of that type to it.
     */
    public IEditorPart openIn(IWorkbenchPage page, String editorId, String projectId, String modelName, String nsUri,
            PreparedLiveModel prepared) throws PartInitException {
        if (CANNOT_RECORD.contains(editorId)) {
            return openReflectiveInstead(page, editorId, projectId, modelName, nsUri, prepared, null);
        }
        URIEditorInput input = new URIEditorInput(VellumModelUri.of(projectId, modelName, nsUri), modelName);
        IEditorPart editor = page.openEditor(input, editorId);
        try {
            recordPerCommand(editor); // before keepClean: bind recording first, cosmetics after
        } catch (UnsupportedCommandStackException unsupported) {
            List<Resource> held = resourcesOf(editor);
            page.closeEditor(editor, false);
            // The close normally returns a lent live model through LiveModels' part listener. Returned here as well,
            // and before the reflective editor asks for it, so nothing depends on when the platform fires that.
            for (Resource resource : held) {
                LiveModels.returnLent(resource); // a no-op for a resource that is not lent, or was already returned
            }
            CANNOT_RECORD.add(editorId);
            return openReflectiveInstead(page, editorId, projectId, modelName, nsUri, prepared, unsupported);
        }
        keepClean(editor);
        return editor;
    }

    /**
     * The reflective editor, in place of {@code editorId}, which cannot record: logged with the refusal the first
     * time ({@code refusal} non-null), and said on the status line every time.
     */
    private IEditorPart openReflectiveInstead(IWorkbenchPage page, String editorId, String projectId, String modelName,
            String nsUri, PreparedLiveModel prepared, UnsupportedCommandStackException refusal)
            throws PartInitException {
        String note = modelName + " opened in the reflective editor, because " + editorId
                + " cannot record a live model: its editing domain is not built on a VellumCommandStack.";
        if (refusal != null) {
            LOG.warn(note + " It is not tried again this session. " + refusal.getMessage(), refusal);
        }
        String refused = LiveModels.refusal(projectId, nsUri, false);
        if (refused != null) {
            throw new PartInitException(refused);
        }
        IEditorPart reflective = openOrReport(page,
                new ReflectiveModelEditorInput(projectId, modelName, nsUri, prepared), REFLECTIVE_EDITOR_ID);
        if (reflective.getEditorSite() != null) {
            reflective.getEditorSite().getActionBars().getStatusLineManager().setMessage(note);
        }
        return reflective;
    }

    private static List<Resource> resourcesOf(IEditorPart editor) {
        if (editor instanceof IEditingDomainProvider provider && provider.getEditingDomain() != null
                && provider.getEditingDomain().getResourceSet() != null) {
            return List.copyOf(provider.getEditingDomain().getResourceSet().getResources());
        }
        return List.of();
    }

    /**
     * Opens a past version, read-only: in the editor a live open of the same model would use, when that is a
     * purpose-built editor that can record and an EMF editing domain can be marked read-only; otherwise in the
     * reflective editor, as before. {@code prepared} is the snapshot, fetched off the display thread.
     *
     * <h2>Why the live open's editor, and only that</h2>
     * The point is that history looks the way editing does. A model whose live opens fall back to the reflective
     * editor, because no editor is found or the one found cannot record, gets the reflective editor for history too.
     * A stock EMF editor could show history, which needs no recorder, but then history would look different from
     * editing for exactly the metamodels where the two already differ.
     *
     * <h2>What makes it read-only</h2>
     * The snapshot is handed to the editor under its version's {@code vellum:} URI ({@link HistoricalModels}), never
     * recorded, never lent from the live model, and marked read-only in the editor's
     * {@link AdapterFactoryEditingDomain}, which EMF's {@code Set}, {@code Add}, {@code Remove}, {@code Move} and
     * {@code Replace} commands and its property sheet consult. It is also watched for a change made past the domain. An editor without such a domain, or one
     * that did not load the snapshot it was offered, is closed and the reflective editor opens instead.
     */
    public IEditorPart openHistorical(IWorkbenchPage page, String projectId, String modelName, String nsUri,
            PreparedHistoricalModel prepared) throws PartInitException {
        ReflectiveModelEditorInput reflective =
                new ReflectiveModelEditorInput(projectId, modelName, nsUri, prepared.version(), prepared);
        EditorSelection selection = choose(nsUri, null).selection();
        if (selection.isReflective() || CANNOT_RECORD.contains(selection.editorId())) {
            return openReflective(page, reflective);
        }
        URI uri = VellumModelUri.of(projectId, modelName, nsUri, prepared.version());
        URIEditorInput input = new URIEditorInput(uri, historicalName(modelName, prepared.version()));
        IEditorPart open = page.findEditor(input);
        if (open != null) {
            page.activate(open);
            return open;
        }
        HistoricalModels.offer(uri, prepared.resource());
        IEditorPart editor;
        try {
            editor = page.openEditor(input, selection.editorId());
        } finally {
            HistoricalModels.withdraw(uri); // taken by the factory if the editor loaded it; withdrawn if it did not
        }
        if (!(editor instanceof IEditingDomainProvider provider)
                || !(provider.getEditingDomain() instanceof AdapterFactoryEditingDomain domain)
                || !domain.getResourceSet().getResources().contains(prepared.resource())) {
            page.closeEditor(editor, false);
            LOG.warn(historicalName(modelName, prepared.version()) + " opened in the reflective editor, because "
                    + selection.editorId() + " has no EMF editing domain holding the version, so it could not be"
                    + " made read-only.");
            return openReflective(page, reflective);
        }
        if (domain.getResourceToReadOnlyMap() == null) {
            domain.setResourceToReadOnlyMap(new HashMap<>());
        }
        domain.getResourceToReadOnlyMap().put(prepared.resource(), Boolean.TRUE);
        HistoricalModels.watch(prepared.resource(), selection.editorId());
        if (editor.getEditorSite() != null) {
            editor.getEditorSite().getActionBars().getStatusLineManager().setMessage(
                    historicalName(modelName, prepared.version()) + ": a past version, which cannot be edited.");
        }
        return editor;
    }

    /**
     * The editor already showing {@code version} of the model, in either kind of editor, or {@code null}. Asked
     * before the version is fetched, so an open version costs no round trip.
     */
    public static IEditorPart findHistorical(IWorkbenchPage page, String projectId, String modelName, String nsUri,
            VersionId version) {
        IEditorPart reflective = page.findEditor(new ReflectiveModelEditorInput(projectId, modelName, nsUri, version));
        return reflective != null ? reflective : page.findEditor(
                new URIEditorInput(VellumModelUri.of(projectId, modelName, nsUri, version)));
    }

    /** A past version's tab: the model, the version, and that it is read-only. */
    static String historicalName(String modelName, VersionId version) {
        return modelName + " @ " + version.value() + " (read-only)";
    }

    /**
     * Open a specific model input in the reflective editor, bypassing content-type selection: a live model, or a
     * read-only past version (a {@link ReflectiveModelEditorInput} bound to a {@code VersionId}), which then opens
     * with no editing domain and no recorder. A past version reaches here from {@link #openHistorical} when no editor a
     * live open would use can show it. Until 2026-11-27 every past version came here, because the generated editor
     * shell (§4.2) could only load the live, recorded model.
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
     * Chooses the editor for a model of {@code nsUri}, recording what the selector looked up as it looked it up.
     *
     * <p>The registry is wrapped rather than the selection re-derived: each lookup is noted as {@link
     * ModelEditorSelector} makes it, so the decision lists exactly the content types it tried, in its order, and
     * stops where it stopped. A second walk over the ids would be a second implementation of the policy, free to
     * disagree with the first.
     */
    public static EditorChoice choose(String nsUri, ContentType schema) {
        List<String> offered = WorkspaceActions.editorContentTypeIds(schema);
        NamespaceContentTypes declared = namespaceContentTypes(nsUri);
        EditorRegistry registry = new WorkbenchEditorRegistry();
        List<EditorChoiceReport.Lookup> lookups = new ArrayList<>();
        EditorRegistry recording = contentTypeId -> {
            Optional<String> editorId = registry.editorForContentType(contentTypeId);
            lookups.add(new EditorChoiceReport.Lookup(contentTypeId,
                    offered.contains(contentTypeId) ? EditorChoiceReport.Source.SCHEMA
                            : declared.declared().contains(contentTypeId) ? EditorChoiceReport.Source.NAMESPACE
                            : EditorChoiceReport.Source.BASE_TYPE,
                    editorId.orElse(null)));
            return editorId;
        };
        List<String> ids = new ArrayList<>(offered);
        ids.addAll(declared.all()); // editorContentTypeIds, from the lists already in hand
        EditorSelection selection = new ModelEditorSelector(recording).select(ids);
        EPackage registered = registeredPackage(nsUri);
        ExtensionBoundEditors.Choice byExtension = null;
        if (selection.isReflective()) {
            // Only when no content type found one: a content-type binding names its content exactly, and a file
            // extension is linked to a namespace only through the bundle it lives in (ExtensionBoundEditors).
            byExtension = ExtensionBoundEditors.choose(ExtensionBoundEditors.candidates(nsUri),
                    registered == null ? null : registered.getName(), ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS);
            if (byExtension.editorId() != null) {
                selection = EditorSelection.registered(byExtension.editorId());
            }
        }
        return new EditorChoice(selection, EditorChoiceReport.decision(lookups, byExtension, selection,
                ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS, generatedPackage(registered)));
    }

    /**
     * The class of a generated {@code EPackage}, or {@code null} when the metamodel is dynamic (an
     * {@link EPackageImpl} itself, as one loaded from an {@code .ecore} is) or not registered at all.
     *
     * <p>Resolving a registered descriptor loads the model bundle's package, which every open of such a model does
     * anyway; a failure to resolve one says nothing about the editor, so it is read as "no generated code".
     */
    static String generatedPackage(EPackage ePackage) {
        return ePackage == null || ePackage.getClass() == EPackageImpl.class ? null : ePackage.getClass().getName();
    }

    /** {@code nsUri}'s registered package, or {@code null} when none is registered or it cannot be resolved. */
    private static EPackage registeredPackage(String nsUri) {
        if (nsUri == null) {
            return null;
        }
        try {
            return EPackage.Registry.INSTANCE.getEPackage(nsUri);
        } catch (RuntimeException unresolvable) {
            return null;
        }
    }

    /**
     * The editor content-type ids to try for a model, most-specific first: the ids the model's <b>schema</b> family
     * offers for {@code schema} (ADR 0014 — empty when it records none, no handler is bound, or the family has no
     * opinion), then the content types declared for {@code nsUri} and their base types
     * ({@link #namespaceContentTypes}).
     *
     * <p>Public and standalone because it is the whole of the routing decision and a pure function of its two inputs
     * — which is what makes "a family's offer outranks the namespace's declarations, and an unregistered offer costs
     * one lookup" a thing a test can state rather than a property of an editor-opening side effect.
     */
    public static List<String> editorContentTypeIds(String nsUri, ContentType schema) {
        List<String> ids = new ArrayList<>(WorkspaceActions.editorContentTypeIds(schema));
        ids.addAll(namespaceContentTypes(nsUri).all());
        return ids;
    }

    /**
     * The content types declared for models of {@code nsUri}: every content type whose describer names it by a
     * {@code namespace} parameter, or matches it by a {@code namespacePattern} one, as EMF's generated content types do
     * ({@code RootXMLContentHandlerImpl$Describer}), and then the base types of each, most specific first.
     *
     * <h2>Why read the declarations rather than probe</h2>
     * This used to hand the platform a minimal XMI document in the namespace, with no file name, and take every type
     * {@code findContentTypesFor} returned. That answers a different question. With no name the platform considers
     * every content type and keeps any it cannot rule <em>out</em>, so for a namespace nothing declares it returned
     * nearly all of them, the generated {@code extendedLibrary} type among them; that was the only one bound to a
     * purpose-built editor, so the selector chose the Extended Library editor for a model of a dynamic metamodel.
     * The probe only looked right for a namespace that has a content type, because the matching type sorts first.
     * {@link EditorChoiceReport} found it the first time it listed what was tried.
     *
     * <p>A declaration is exact: an unknown or dynamic namespace matches nothing and falls back to the reflective
     * editor, and a generated one matches the content type its genmodel names, as before.
     */
    static NamespaceContentTypes namespaceContentTypes(String nsUri) {
        IContentTypeManager manager = Platform.getContentTypeManager();
        IExtensionRegistry extensions = Platform.getExtensionRegistry();
        if (nsUri == null || nsUri.isBlank() || manager == null || extensions == null) {
            return new NamespaceContentTypes(List.of(), List.of());
        }
        Set<String> declared = new LinkedHashSet<>();
        for (String point : CONTENT_TYPE_POINTS) {
            for (IConfigurationElement element : extensions.getConfigurationElementsFor(point)) {
                if ("content-type".equals(element.getName()) && declaresNamespace(element, nsUri)) {
                    IContentType type = contentTypeOf(manager, element);
                    if (type != null) {
                        declared.add(type.getId());
                    }
                }
            }
        }
        Set<String> bases = new LinkedHashSet<>();
        for (String id : declared) {
            IContentType type = manager.getContentType(id);
            for (IContentType base = type.getBaseType(); base != null; base = base.getBaseType()) {
                if (!declared.contains(base.getId())) {
                    bases.add(base.getId());
                }
            }
        }
        return new NamespaceContentTypes(List.copyOf(declared), List.copyOf(bases));
    }

    /**
     * What {@link #namespaceContentTypes} found.
     *
     * @param declared the content types that declare the namespace
     * @param bases    their base types, nearest first, none repeated
     */
    record NamespaceContentTypes(List<String> declared, List<String> bases) {

        List<String> all() {
            List<String> all = new ArrayList<>(declared);
            all.addAll(bases);
            return all;
        }
    }

    /** The content-type extension point, and the one it replaced, which still carries old declarations. */
    private static final List<String> CONTENT_TYPE_POINTS =
            List.of("org.eclipse.core.contenttype.contentTypes", "org.eclipse.core.runtime.contentTypes");

    private static boolean declaresNamespace(IConfigurationElement contentType, String nsUri) {
        for (IConfigurationElement describer : contentType.getChildren("describer")) {
            for (IConfigurationElement parameter : describer.getChildren("parameter")) {
                String value = parameter.getAttribute("value");
                if (value == null) {
                    continue;
                }
                if ("namespace".equals(parameter.getAttribute("name")) && value.equals(nsUri)) {
                    return true;
                }
                if ("namespacePattern".equals(parameter.getAttribute("name")) && matches(value, nsUri)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matches(String pattern, String nsUri) {
        try {
            return Pattern.matches(pattern, nsUri);
        } catch (PatternSyntaxException malformed) {
            return false; // the platform ignores a describer it cannot build, and so does this
        }
    }

    /**
     * The registered content type a declaration made. A simple id is qualified by the contributing bundle, and one
     * containing a dot is taken as written; both are tried, and the platform's own registry says which it holds.
     */
    private static IContentType contentTypeOf(IContentTypeManager manager, IConfigurationElement element) {
        String id = element.getAttribute("id");
        if (id == null || id.isBlank()) {
            return null;
        }
        String qualified = element.getNamespaceIdentifier() + '.' + id;
        List<String> candidates = id.indexOf('.') < 0 ? List.of(qualified, id) : List.of(id, qualified);
        for (String candidate : candidates) {
            IContentType type = manager.getContentType(candidate);
            if (type != null) {
                return type;
            }
        }
        return null;
    }
}
