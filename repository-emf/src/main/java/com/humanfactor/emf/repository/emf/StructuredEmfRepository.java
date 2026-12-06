package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeAuditEvent;
import com.humanfactor.emf.repository.merge.MergeAuditLog;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Wires <b>resource-per-model</b> EMF workspaces into the repository's share/checkout (spec §6.1, §14.4;
 * design note {@code docs/design/reserved-structure-metamodel.md}). A client holds a structured workspace —
 * a {@code structure} resource plus one resource per model — and this bridge maps it through
 * {@link ResourcePerModelMapper} to the single unified {@link Project} the server versions, so history stays
 * per-project while the client's on-disk view stays split per model.
 *
 * <ul>
 *   <li><b>share</b> — read the workspace (entry point: its structure resource) into one {@code Project} and
 *       share it, so the whole multi-model project becomes one versioned history;</li>
 *   <li><b>checkout</b> — resolve the head into one {@code Project} and materialize it back into a fresh
 *       workspace of split resources, each model at its folder-path URI.</li>
 * </ul>
 *
 * <p>Because storage is per-project, renaming or moving a model between checkouts changes which file its
 * domain content lands in on the next checkout — the folder tree drives the layout.
 */
public final class StructuredEmfRepository {

    private final ResourcePerModelMapper perModel = new ResourcePerModelMapper();

    /** The version checked out plus the physical layout it was written into. */
    public record Checkout(VersionId version, String branch, ProjectLayout layout) {
    }

    /**
     * Shares the structured workspace in {@code workspace} (whose entry point is {@code structureUri}) as one
     * versioned project, returning the initial {@link Version}.
     */
    public Version share(RepositoryService service, String projectId, ResourceSet workspace,
                         URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return service.share(projectId, unified, log);
    }

    /**
     * Checks out {@code projectId}'s head into {@code into} as split resources under {@code baseUri}, returning
     * the version and the layout produced.
     */
    public Checkout checkout(RepositoryService service, String projectId, ResourceSet into,
                             EPackage structurePkg, URI baseUri) {
        CheckoutResult result = service.checkout(projectId);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }

    // ---- secured overloads -----------------------------------------------------

    /**
     * Shares the structured workspace through a {@link SecuredRepositoryService} under session {@code sid}
     * (spec §10): the same flow, gated by authentication and the per-project ACL (the sharer becomes the
     * project's owner).
     */
    public Version share(SecuredRepositoryService service, SessionId sid, String projectId,
                         ResourceSet workspace, URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return service.share(sid, projectId, unified, log);
    }

    /**
     * Checks out through a {@link SecuredRepositoryService} under session {@code sid} (spec §10): a caller
     * without READ on the project is refused before any resource is written.
     */
    public Checkout checkout(SecuredRepositoryService service, SessionId sid, String projectId,
                             ResourceSet into, EPackage structurePkg, URI baseUri) {
        CheckoutResult result = service.checkout(sid, projectId);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }

    // ---- remote overloads ------------------------------------------------------

    /**
     * Shares the structured workspace over the network through an already-logged-in {@link RepositoryHttpClient}
     * (spec §6, §14.8): the identical flow — read the workspace into one {@link Project} and share it — runs
     * unchanged over the JSON/HTTPS wire, the client carrying its session on every request.
     */
    public VersionId share(RepositoryHttpClient client, String projectId, ResourceSet workspace,
                           URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return client.share(projectId, unified, log);
    }

    /** Checks out {@code projectId}'s head over the network into {@code into} as split resources. */
    public Checkout checkout(RepositoryHttpClient client, String projectId, ResourceSet into,
                             EPackage structurePkg, URI baseUri) {
        CheckoutResult result = client.checkout(projectId, Branch.DEFAULT);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }

    // ---- incremental checkout --------------------------------------------------

    /**
     * A checkout that also reports which resources <em>changed</em> since a prior checkout.
     *
     * @param rewritten instance-resource URIs whose contents changed and must be persisted;
     * @param reused    instance-resource URIs unchanged since {@code from} — safe to leave on disk untouched;
     * @param removed   instance-resource URIs that existed in the prior layout but no longer do (a model was
     *                  renamed, moved, or deleted, so its old file is now stale).
     */
    public record IncrementalCheckout(VersionId version, String branch, ProjectLayout layout,
                                      Set<URI> rewritten, Set<URI> reused, Set<URI> removed) {
    }

    /**
     * Checks out {@code projectId}'s head and classifies each resource against the workspace already checked
     * out at version {@code from} (whose layout is {@code current}): only the files that actually changed need
     * rewriting, the rest can be reused. The materialized workspace in {@code into} is always complete and
     * correct — the classification just tells the caller what to persist.
     *
     * <p>The diff drives the classification. The changed element ids from {@code from..to} (spec §7.2) are
     * mapped to their owning resources via {@link ResourcePerModelMapper#ownership}: a pure content edit
     * touches only the file that owns the edited element. But a <em>structural</em> change — the set of
     * instance URIs differs, because a model was renamed, moved, added, or deleted — moves domain content
     * between files and can stale cross-model {@code href}s, so every current instance resource is rewritten
     * conservatively and the vanished files are reported as {@code removed}.
     */
    public IncrementalCheckout incrementalCheckout(RepositoryService service, String projectId, ResourceSet into,
                                                   EPackage structurePkg, URI baseUri, VersionId from,
                                                   ProjectLayout current) {
        CheckoutResult result = service.checkout(projectId);
        return classify(result, into, structurePkg, baseUri, current,
                to -> service.getChanges(projectId, from, to));
    }

    /**
     * The incremental checkout through a {@link SecuredRepositoryService} under session {@code sid} (spec §10,
     * §7.2): the same classification, gated by the per-project ACL — a caller without READ is refused before
     * any resource is written, and the diff read ({@code getChanges}) is authorized under the same session.
     */
    public IncrementalCheckout incrementalCheckout(SecuredRepositoryService service, SessionId sid,
                                                   String projectId, ResourceSet into, EPackage structurePkg,
                                                   URI baseUri, VersionId from, ProjectLayout current) {
        CheckoutResult result = service.checkout(sid, projectId);
        return classify(result, into, structurePkg, baseUri, current,
                to -> service.getChanges(sid, projectId, from, to));
    }

    /**
     * The incremental checkout over the network through an already-logged-in {@link RepositoryHttpClient}
     * (spec §7.2): the identical classification — a content edit rewrites only its model's file, a structural
     * change rewrites the tree — runs unchanged over the JSON/HTTPS wire, the diff itself fetched over the
     * same {@code getChanges} route.
     */
    public IncrementalCheckout incrementalCheckout(RepositoryHttpClient client, String projectId, ResourceSet into,
                                                   EPackage structurePkg, URI baseUri, VersionId from,
                                                   ProjectLayout current) {
        CheckoutResult result = client.checkout(projectId, Branch.DEFAULT);
        return classify(result, into, structurePkg, baseUri, current,
                to -> client.getChanges(projectId, from, to));
    }

    // ---- client-side sync loop -------------------------------------------------

    /** The outcome of a structured {@link #update(SynchronizationController, ResourceSet, EPackage, URI,
     * ProjectLayout, HeadlessMergePolicy) update}: the controller's {@link UpdateResult}, the re-materialized
     * layout, and which split resources changed on disk as a result (so the client persists only those). */
    public record StructuredSync(UpdateResult result, ProjectLayout layout,
                                 Set<URI> rewritten, Set<URI> reused, Set<URI> removed) {
    }

    /**
     * Drives the <b>client-side sync loop</b> ({@link SynchronizationController#update(HeadlessMergePolicy)},
     * spec §7.2, §9) for a resource-per-model workspace and re-materializes the split resources to match.
     *
     * <p>The controller integrates the pull into the client's unified in-memory {@link Project} — applying
     * incoming operations, or merging them against local pending edits under {@code policy}. That in-memory
     * project is the source of truth; the split workspace is a derived view, so after the loop this rewrites
     * the resources whose model content actually changed and leaves the rest untouched.
     *
     * <p>Which files changed is computed by diffing the project the split resources currently hold against the
     * integrated project — so it is correct across a plain update <em>and</em> a merge (which also transforms
     * local pending ops), where the server-side {@code getChanges} delta alone would miss the merged-pending
     * edits. Only a completed pull ({@code UPDATED} or {@code MERGED}) re-materializes; {@code UP_TO_DATE} and
     * an aborted {@code CONFLICT} leave the workspace exactly as it was (the merge contract keeps the project
     * untouched on abort). {@code workspace} must currently hold {@code current}, the layout last materialized.
     */
    public StructuredSync update(SynchronizationController controller, ResourceSet workspace,
                                 EPackage structurePkg, URI baseUri, ProjectLayout current,
                                 HeadlessMergePolicy policy) {
        Project onDisk = perModel.read(workspace, current);      // what the split resources currently hold
        UpdateResult result = controller.update(policy);         // pull + integrate/merge into the unified project
        if (result.status() != UpdateResult.Status.UPDATED && result.status() != UpdateResult.Status.MERGED) {
            return unchanged(result, current); // nothing pulled, or the merge aborted — workspace left as-is
        }
        Project integrated = controller.projectSpace().project();
        Set<ModelElementId> changed = diff(onDisk, integrated);

        // Re-materialize the integrated project into the split workspace, under the same base URI.
        for (URI uri : current.instanceUris()) {
            Resource resource = workspace.getResource(uri, false);
            if (resource != null) {
                workspace.getResources().remove(resource);
            }
        }
        ProjectLayout layout = perModel.write(integrated, workspace, structurePkg, baseUri);
        ResourceDelta delta = classifyResources(layout, workspace, current, () -> changed);
        return new StructuredSync(result, layout, delta.rewritten(), delta.reused(), delta.removed());
    }

    /** A no-op sync outcome: the workspace was left as {@code current} (nothing rewritten or removed). */
    private static StructuredSync unchanged(UpdateResult result, ProjectLayout current) {
        return new StructuredSync(result, current, Set.of(),
                new LinkedHashSet<>(current.instanceUris()), Set.of());
    }

    /** A conflict-resolving sync: its {@link StructuredSync} plus the decisions put to the resolver. */
    public record ConflictResolution(StructuredSync sync, List<Decision> decisions) {
    }

    /**
     * Drives the sync loop with <b>interactive, per-conflict resolution</b> (spec §9.1): where the headless
     * {@link #update(SynchronizationController, ResourceSet, EPackage, URI, ProjectLayout, HeadlessMergePolicy)}
     * overload resolves the whole merge by one fixed rule, this asks {@code resolver} to decide <em>each</em>
     * hard conflict on its own — the seam an interactive merge UI implements — so one sync can keep the local
     * side of one collision and take the incoming side of the next. The resolver returns {@code null} to abort
     * (the workspace is then left untouched, {@link StructuredSync#result()} is {@code CONFLICT}).
     *
     * <p>Returns the {@link StructuredSync} — re-materialized to reflect the resolved merge, so only the models
     * a kept edit touched are rewritten — alongside the {@link Decision}s presented, in the order they arose,
     * for the caller to review, log, or replay.
     */
    public ConflictResolution resolve(SynchronizationController controller, ResourceSet workspace,
                                      EPackage structurePkg, URI baseUri, ProjectLayout current,
                                      InteractiveMergePolicy.MergeChoicePrompt resolver) {
        InteractiveMergePolicy policy = new InteractiveMergePolicy(resolver);
        StructuredSync sync = update(controller, workspace, structurePkg, baseUri, current, policy);
        return new ConflictResolution(sync, policy.presented());
    }

    /**
     * The interactive {@link #resolve(SynchronizationController, ResourceSet, EPackage, URI, ProjectLayout,
     * InteractiveMergePolicy.MergeChoicePrompt) resolve} that also writes an append-only
     * {@link MergeAuditEvent} to {@code audit} (spec §9, §14.5). The event records the outcome, the base
     * version moved from and to, each hard conflict with the side that was kept ({@code ACCEPT_LOCAL} /
     * {@code ACCEPT_INCOMING} / {@code ABORT}), and which resources the resolved merge rewrote — the trail
     * that answers, after the fact, which side of a collision the client discarded. One event is recorded per
     * sync, including a clean pull ({@code updated}) or an aborted merge ({@code conflict}).
     */
    public ConflictResolution resolve(SynchronizationController controller, ResourceSet workspace,
                                      EPackage structurePkg, URI baseUri, ProjectLayout current,
                                      InteractiveMergePolicy.MergeChoicePrompt resolver, MergeAuditLog audit) {
        return resolve(controller, workspace, structurePkg, baseUri, current, resolver, audit, Clock.systemUTC());
    }

    /** As {@link #resolve(SynchronizationController, ResourceSet, EPackage, URI, ProjectLayout,
     * InteractiveMergePolicy.MergeChoicePrompt, MergeAuditLog)}, stamping events from {@code clock}. */
    public ConflictResolution resolve(SynchronizationController controller, ResourceSet workspace,
                                      EPackage structurePkg, URI baseUri, ProjectLayout current,
                                      InteractiveMergePolicy.MergeChoicePrompt resolver, MergeAuditLog audit,
                                      Clock clock) {
        VersionId from = controller.projectSpace().baseVersion();
        List<MergeAuditEvent.ConflictRecord> conflicts = new ArrayList<>();
        // A class, not a lambda, so the wrapper says what the wrapped prompt says about who answers: a lambda would
        // report that no person does, and the Merger would then refuse a person's answer to a settings conflict.
        InteractiveMergePolicy.MergeChoicePrompt recording = new InteractiveMergePolicy.MergeChoicePrompt() {
            @Override
            public MergeChoice choose(Decision decision) {
                MergeChoice choice = resolver.choose(decision);
                conflicts.add(new MergeAuditEvent.ConflictRecord(
                        elementIds(decision.localOperations()), elementIds(decision.incomingOperations()),
                        choice == null ? "ABORT" : choice.name()));
                return choice;
            }

            @Override
            public boolean asksAPerson() {
                return resolver.asksAPerson();
            }
        };
        ConflictResolution resolution = resolve(controller, workspace, structurePkg, baseUri, current, recording);

        VersionId to = controller.projectSpace().baseVersion();
        List<String> rewritten = new ArrayList<>();
        for (URI uri : resolution.sync().rewritten()) {
            rewritten.add(uri.toString());
        }
        audit.record(new MergeAuditEvent(
                resolution.sync().result().status().name().toLowerCase(java.util.Locale.ROOT),
                clock.millis(), from.value(), to.value(), conflicts, rewritten));
        return resolution;
    }

    /** The (non-null) target element ids of a decision's operations, as strings. */
    private static List<String> elementIds(List<AbstractOperation> operations) {
        List<String> ids = new ArrayList<>();
        for (AbstractOperation op : operations) {
            if (op.modelElementId() != null) {
                ids.add(op.modelElementId().value());
            }
        }
        return ids;
    }

    /**
     * Element ids whose content differs between two projects — across <b>every</b> feature kind the model has.
     *
     * <p>This compared type, single-valued attributes and references only, so an element whose sole change was to a
     * multi-valued attribute, a feature map or a keyed map compared equal. The consequence is narrower than it
     * looks and worth stating precisely: the integrated project is re-materialized unconditionally, so the file on
     * disk was always correct. What was wrong was the <i>report</i> — such a resource landed in
     * {@link StructuredSync#reused()} rather than {@code rewritten()}. That report is not decoration: it is what a
     * consumer refreshes from, and it is recorded in the merge audit log, which exists precisely to be trusted
     * afterwards by someone who cannot re-derive it.
     *
     * <p>A multi-valued {@code EAttribute} is ordinary in EMF, so this was not an exotic case. Only the
     * {@code update} path consults this diff (the checkout path derives its changed set from the operations
     * themselves); the diff is used there because a merge also transforms local pending operations, which the
     * server-side {@code getChanges} delta alone would not show.
     */
    // Package-private rather than private so the completeness contract above can be tested directly. The
    // fixture metamodel this class is exercised through has no multi-valued EAttribute, and widening a
    // shared .ecore to force one would perturb unrelated tests' expectations about file contents.
    static Set<ModelElementId> diff(Project before, Project after) {
        Set<ModelElementId> changed = new LinkedHashSet<>();
        Set<ModelElementId> ids = new LinkedHashSet<>();
        before.elementIds().forEach(ids::add);
        after.elementIds().forEach(ids::add);
        for (ModelElementId id : ids) {
            if (!before.contains(id) || !after.contains(id)) {
                changed.add(id);
                continue;
            }
            ModelElement a = before.element(id);
            ModelElement b = after.element(id);
            if (!java.util.Objects.equals(a.type(), b.type())
                    || !a.attributes().equals(b.attributes())
                    || !a.allReferences().equals(b.allReferences())
                    || !a.allMultiAttributes().equals(b.allMultiAttributes())
                    || !a.allFeatureMaps().equals(b.allFeatureMaps())
                    || !a.allMaps().equals(b.allMaps())) {
                changed.add(id);
            }
        }
        return changed;
    }

    /**
     * <b>Incremental update</b> over the sync-protocol {@link RepositoryEndpoint} — the subset a
     * synchronizing client drives (spec §7.2), which offers {@code headOf} and {@code getChanges} but
     * <em>no checkout</em>. So this cannot re-fetch the head snapshot; instead it fetches only the delta
     * operations since {@code from} and <b>replays them onto the workspace's own project</b>, then rewrites in
     * place — a true incremental update that never transfers the whole project. Because both the in-process
     * {@link RepositoryService} and the remote {@link RepositoryHttpClient} implement the endpoint, the same
     * update runs unchanged in-process or over the wire.
     *
     * <p>{@code workspace} must currently hold the layout {@code current} at version {@code from}: its
     * resources are read into a {@link Project}, the fetched operations are applied to it, its old instance
     * resources are dropped, and the updated project is materialized back — a content edit rewriting only its
     * model's file, a structural change (rename/move/add/delete) rewriting the tree and reporting the stale
     * file {@code removed}, exactly as {@link #incrementalCheckout} classifies it.
     */
    public IncrementalCheckout incrementalUpdate(RepositoryEndpoint endpoint, String projectId,
                                                 ResourceSet workspace, EPackage structurePkg, URI baseUri,
                                                 VersionId from, ProjectLayout current) {
        UpdateSpan span = endpoint.update(projectId, Branch.DEFAULT, from);
        VersionId to = span.head();
        List<AbstractOperation> delta = span.operations();

        Project project = perModel.read(workspace, current);
        for (AbstractOperation op : delta) {
            op.apply(project); // replay the delta onto the local workspace's project
        }

        // Drop the old instance resources so the updated project can be re-materialized under the same URIs.
        for (URI uri : current.instanceUris()) {
            Resource resource = workspace.getResource(uri, false);
            if (resource != null) {
                workspace.getResources().remove(resource);
            }
        }
        ProjectLayout layout = perModel.write(project, workspace, structurePkg, baseUri);
        Set<ModelElementId> changed = changedElements(delta);
        return classified(layout, workspace, current, to, Branch.DEFAULT, () -> changed);
    }

    /**
     * Materializes {@code result} into split resources and classifies each against {@code current}. The diff
     * ({@code getChanges}) is only consulted when the file set is unchanged — a structural change is decided
     * from the URI sets alone, so no needless round-trip is made in that case.
     */
    private IncrementalCheckout classify(CheckoutResult result, ResourceSet into, EPackage structurePkg,
                                         URI baseUri, ProjectLayout current, ChangeSource changes) {
        VersionId to = result.version();
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return classified(layout, into, current, to, result.branch(),
                () -> changedElements(changes.between(to)));
    }

    private IncrementalCheckout classified(ProjectLayout layout, ResourceSet rs, ProjectLayout current,
                                           VersionId to, String branch, Supplier<Set<ModelElementId>> changed) {
        ResourceDelta delta = classifyResources(layout, rs, current, changed);
        return new IncrementalCheckout(to, branch, layout, delta.rewritten(), delta.reused(), delta.removed());
    }

    /** The rewritten/reused/removed partition of a layout's instance resources. */
    private record ResourceDelta(Set<URI> rewritten, Set<URI> reused, Set<URI> removed) {
    }

    /**
     * Partitions each resource in {@code layout} against {@code current}: a pure content edit (identical URI
     * set) rewrites only the resources owning a changed element (from {@code changed}); a structural change
     * (the URI set differs) rewrites everything and reports vanished files as {@code removed}. {@code changed}
     * is a supplier so the checkout path can skip fetching the diff when the change is already structural.
     */
    private ResourceDelta classifyResources(ProjectLayout layout, ResourceSet rs, ProjectLayout current,
                                            Supplier<Set<ModelElementId>> changed) {
        Set<URI> currentUris = new LinkedHashSet<>(current.instanceUris());
        Set<URI> newUris = new LinkedHashSet<>(layout.instanceUris());

        Set<URI> rewritten = new LinkedHashSet<>();
        if (currentUris.equals(newUris)) {
            Map<ModelElementId, URI> owners = perModel.ownership(rs, layout);
            for (ModelElementId id : changed.get()) {
                URI owner = owners.get(id);
                if (owner != null) {
                    rewritten.add(owner);
                }
            }
        } else {
            rewritten.addAll(newUris);
        }

        Set<URI> reused = new LinkedHashSet<>(newUris);
        reused.removeAll(rewritten);
        Set<URI> removed = new LinkedHashSet<>(currentUris);
        removed.removeAll(newUris);
        return new ResourceDelta(rewritten, reused, removed);
    }

    /** Fetches the operations between the prior version and {@code to}, in-process or over the wire. */
    @FunctionalInterface
    private interface ChangeSource {
        List<AbstractOperation> between(VersionId to);
    }

    /** Flattens the change list (composites expanded) into the set of primary element ids it touches. */
    private static Set<ModelElementId> changedElements(Iterable<AbstractOperation> changes) {
        Set<ModelElementId> ids = new LinkedHashSet<>();
        for (AbstractOperation op : changes) {
            if (op instanceof CompositeOperation composite) {
                for (AbstractOperation sub : composite.subOperationsStar()) {
                    if (sub.modelElementId() != null) {
                        ids.add(sub.modelElementId());
                    }
                }
            } else if (op.modelElementId() != null) {
                ids.add(op.modelElementId());
            }
        }
        return ids;
    }
}
