package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.progress.WorkCounter;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;

/**
 * The headless share/checkout workspace primitives (M4; drill-down {@code vellum-rcp-share-checkout.md} §4/§7.3;
 * ADR 0011 phase 2, §4.3). Each is a pure {@code client → workspace → metamodel-distribution} sequence with no SWT,
 * JFace, or Eclipse dependency, so the interactive RCP handlers and any headless embedder drive the exact same SDK
 * flow. Metamodel distribution goes through the neutral {@link MetamodelDistribution} seam and is best-effort
 * throughout — share/checkout succeed regardless of whether a metamodel could be published or fetched.
 *
 * <p>Promoted out of the RCP {@code ShareActions}/{@code Checkouts}: the workbench keeps thin adapters that unpack
 * their view session and (for Share) refresh the Model Repositories view; everything that touches the transport
 * client, the workspace, and the metamodel seam lives here.
 */
public final class WorkspaceActions {

    private WorkspaceActions() {
    }

    /**
     * Shares {@code node} to {@code connection}'s server under {@code projectId} with {@code message} (a default is
     * used when it is blank): mints v0 via {@code client.share} (making the sharer project ADMIN), publishes the
     * project's metamodel best-effort, then records the {@code SHARED} transition in {@code workspace}. Returns the
     * minted root version. Runs on the caller's thread; wrap in a progress runnable for large projects. Does no UI
     * refresh — the caller re-lists any affected view.
     */
    public static VersionId shareLocal(RepositoryHttpClient client, ServerSession connection, WorkspaceView workspace,
                                       ProjectSpaceView node, String projectId, String message) {
        return shareLocal(client, connection, workspace, node, projectId, message, null);
    }

    /**
     * As {@link #shareLocal(RepositoryHttpClient, ServerSession, WorkspaceView, ProjectSpaceView, String, String)},
     * with the project's {@link MetamodelBinding} supplied by the caller — the family's own answer to both questions
     * the share flow asks: what these models <em>are</em>, and what a peer needs in order to read them.
     *
     * <h2>Who needs to supply it, and why a content-type alone was not enough</h2>
     * The neutral kit learns a project's content-type from a stamp on its <b>reserved-structure model node</b>. A
     * family that projects into that structure stamps it there and the six-argument form finds it. A family whose
     * models are a flat graph has no model node to stamp — the JSON-LD mapper synthesizes a containment root and no
     * directory — so for those projects the derivation finds nothing.
     *
     * <p>This overload first took a bare {@link ContentType}, which fixed the recording and left the publishing
     * broken. Measured against a real server: the project recorded {@code jsonld:<id>} and its metamodel reached
     * neither the catalog nor the attachment, because {@link #publishMetamodel} publishes only through a bound
     * {@code ContentTypeHandler} or a bound {@code MetamodelDistribution.Access} — <b>and nothing in this tree binds
     * either</b> outside the workbench's start-up, which is EMF-only and builds under the {@code tycho} profile. A
     * peer could then read the id, fetch nothing, and resolve no binding. So the inbound path had bytes to work from
     * only if somebody uploaded them by hand.
     *
     * <p>A binding closes both halves at once: {@code binding.mapper().contentType()} is what to record, and
     * {@link MetamodelBinding#metamodelArtifact()} is what to publish, keyed by that content-type's identifier so
     * the fetch and the publish agree on one key. It needs no global registry and no start-up wiring, which is what
     * made the seam-bound routes unreachable. An empty artifact publishes nothing and is correct — a JSON-LD
     * {@code @context} travels as its id.
     *
     * <p>A stamp on the project still wins when there is one: a structured project has already said what it is, per
     * model, and a heterogeneous one must not be flattened to a single declaration.
     *
     * <h2>Its only caller here is a test, and that is the honest state</h2>
     * Every share in this tree goes through the six-argument form: the workbench's {@code ShareActions} and its
     * handlers, whose projects are EMF and therefore stamped, and which correctly need to supply nothing. The kit
     * ships no flat-graph share consumer, so nothing in-tree needs this overload — the CLI only checks projects out.
     *
     * <p>Recorded rather than left to look like an oversight, because the difference matters and this codebase has
     * been caught by it twice: a method with no production caller is usually a wire someone forgot, and the way to
     * tell the two apart is whether anyone wrote down which it is. This is the same status as
     * {@code RepositoryGateway}'s throwing defaults — a seam for a consumer outside this tree, kept honest by an
     * end-to-end test that drives it exactly as such a consumer would. If a flat-graph sharer ever lands here, it
     * calls this; if one never does, this paragraph is why it stayed.
     */
    public static VersionId shareLocal(RepositoryHttpClient client, ServerSession connection, WorkspaceView workspace,
                                       ProjectSpaceView node, String projectId, String message,
                                       MetamodelBinding<?> binding) {
        Project project = node.open().project();
        String author = connection.session().map(UserSession::username).orElse("");
        LogMessage log = new LogMessage(author, Instant.now(),
                message == null || message.isBlank() ? "share " + projectId : message);
        // ADR 0014: the metamodel-neutral content-type (the generalization of the metamodel id) so a checkout can
        // decide, before materializing, whether it can already interpret the project. Read from the project's
        // reserved structure when it carries one; else from the binding the caller supplied. Null (heterogeneous, or
        // a family that neither stamps nor supplies a binding) is still allowed — an older server ignores it anyway.
        SharePlan plan = planShare(connection, node, projectId, message, binding);
        VersionId root = sendShare(client, projectId, plan, WorkCounter.NONE);
        recordShared(workspace, projectId, plan, root);
        return root;
    }

    /**
     * Everything a share needs to send, worked out from the project without touching the server.
     *
     * <p>A record rather than six locals because the three phases below have to be callable separately, and a
     * caller that splits them must not re-derive any of this: {@link #planShare} opens the project space, and
     * doing that twice replays the pending log twice.
     */
    public record SharePlan(Project project, LogMessage log, String metamodelId, String contentType,
                            MetamodelBinding<?> binding, ServerRef origin) {
    }

    /**
     * The local half of a share: open the project, read what it says it is, and decide what to send.
     *
     * <h2>Why a share is three methods and not one</h2>
     * {@link #shareLocal} does all three in a row, which is right for a headless caller on one thread and wrong
     * for a UI that must not freeze. Those three phases belong on <b>different threads</b>, and nothing about
     * that is visible when they are one method:
     *
     * <ul>
     *   <li>this one <b>opens the project space</b>, which materializes the model by replaying its pending log —
     *       seconds for a large project, and model work, so it belongs on whatever thread owns the model
     *       (in the workbench, the display thread, per the single-writer contract);</li>
     *   <li>{@link #sendShare} is the round trip, and the only part that may leave that thread;</li>
     *   <li>{@link #recordShared} <b>mutates the workspace</b>, so it comes back.</li>
     * </ul>
     *
     * <p>The workbench's four share actions used to run all three on the display thread because this was one
     * call and there was no way to take only the middle of it.
     */
    public static SharePlan planShare(ServerSession connection, ProjectSpaceView node, String projectId,
                                      String message, MetamodelBinding<?> binding) {
        Project project = node.open().project();
        String author = connection.session().map(UserSession::username).orElse("");
        LogMessage log = new LogMessage(author, Instant.now(),
                message == null || message.isBlank() ? "share " + projectId : message);
        // ADR 0014: the metamodel-neutral content-type (the generalization of the metamodel id) so a checkout can
        // decide, before materializing, whether it can already interpret the project. Read from the project's
        // reserved structure when it carries one; else from the binding the caller supplied. Null (heterogeneous, or
        // a family that neither stamps nor supplies a binding) is still allowed — an older server ignores it anyway.
        String stamped = ProjectMetamodel.contentTypeOf(project);
        String contentType = stamped != null ? stamped
                : (binding == null ? null : binding.mapper().contentType().format());
        // ADR 0008: the metamodel id, so Open Version / Open Model resolve it later with no prompt. The content-type's
        // identifier IS that id, so the two cannot disagree about which metamodel the project uses.
        String metamodelId = contentType == null ? ProjectMetamodel.idOf(project)
                : ContentType.parse(contentType).identifier();
        return new SharePlan(project, log, metamodelId, contentType, binding, connection.server().ref());
    }

    /**
     * The network half of a share: mint the root version, then publish the metamodel the plan names.
     *
     * <p><b>Callable off the thread that owns the model, and only under a lock on editing.</b> The encode reads
     * the whole project, so a concurrent edit would be a race — which is why the workbench runs this behind a
     * modal round rather than a background refresh, and why this says so rather than leaving it to be inferred.
     *
     * <p>{@code counter} is forwarded to the client's counting {@code share}, which reports the encode element by
     * element. {@link WorkCounter#NONE} for a caller with nothing to report to.
     */
    public static VersionId sendShare(RepositoryHttpClient client, String projectId, SharePlan plan,
                                      WorkCounter counter) {
        VersionId root = client.share(projectId, plan.project(), plan.log(), plan.metamodelId(),
                plan.contentType(), null, counter);
        publishBindingArtifact(client, projectId, plan.metamodelId(), plan.binding());
        publishMetamodel(client, projectId, plan.metamodelId(), plan.contentType());
        return root;
    }

    /**
     * The workspace half of a share: record the SHARED transition at the minted root.
     *
     * <p>Mutates the workspace, so it belongs on the thread that owns the model — the writer loop, which in the
     * workbench is the display thread.
     */
    public static void recordShared(WorkspaceView workspace, String projectId, SharePlan plan, VersionId root) {
        workspace.share(projectId, projectId, plan.project(), root, plan.origin());
    }

    /**
     * Ensures the caller can interpret the checked-out project's schema. <b>Content-type-first</b> (ADR 0014): dispatch
     * to the {@link ContentTypeHandler} for the project's recorded content-type — if it is already resolvable, nothing
     * is fetched; otherwise the backing artifact (the {@code .ecore} the server holds, keyed by the handler's
     * distribution key) is downloaded and registered through the handler. Falls back to the metamodel-id path (ADR
     * 0008, Option B(i)) when the project records no content-type (a legacy project or an older server) or no handler is
     * bound (headless / no EMF layer). Best-effort throughout — checkout lands regardless. UI-free, so it is callable
     * off the UI thread.
     */
    public static void ensureMetamodel(RepositoryHttpClient client, String projectId) {
        try {
            String recorded = client.contentTypeOf(projectId);
            if (recorded != null && !recorded.isBlank()) {
                ContentType contentType = ContentType.parse(recorded);
                java.util.Optional<ContentTypeHandler> handler = ContentTypes.handlerFor(contentType);
                if (handler.isPresent()) {
                    ContentTypeHandler h = handler.get();
                    if (!h.isResolvable(contentType)) {
                        byte[] artifact = fetchMetamodel(client, projectId, h.distributionKey(contentType));
                        if (artifact != null) {
                            h.register(contentType, artifact);
                        }
                    }
                    return; // handled through the neutral content-type seam
                }
            }
        } catch (RuntimeException neutralUnavailable) {
            // best-effort — fall through to the legacy metamodel-id path (older server, or a malformed content-type)
        }

        // Legacy fallback (ADR 0008): resolve by the recorded metamodel id through the MetamodelDistribution seam.
        MetamodelDistribution.access().ifPresent(access -> {
            try {
                String nsUri = client.metamodelOf(projectId);
                if (nsUri == null || nsUri.isBlank() || access.isRegistered(nsUri)) {
                    return;
                }
                byte[] ecore = fetchMetamodel(client, projectId, nsUri);
                if (ecore != null) {
                    access.register(ecore);
                }
            } catch (RuntimeException fetchFailed) {
                // best-effort — the checkout still lands; the metamodel can be registered manually if needed
            }
        });
    }

    /**
     * Upgrades a just-checked-out {@code state} to the content-type this process would rather read it as, when the
     * project's family offers one (ADR 0014 phase 6 — <b>upgrade-on-checkout</b>). Returns the upgraded project, or
     * <b>{@code state} itself</b> when there is nothing to do; {@code result != state} is the caller's signal that an
     * upgrade happened.
     *
     * <p>The sequence is resolve &rarr; translate &rarr; re-stamp: {@link #ensureMetamodel} has already made the
     * stored content-type resolvable (fetching the version's backing artifact if this process did not hold it), the
     * handler's {@code upgrade} translates the state, and {@link ProjectMetamodel#restamp} rewrites the stamps so the
     * result records what it now <em>is</em>. The translation is a function and the re-stamp is separate precisely so
     * the two cannot half-happen: a project that was not translated is never re-labelled.
     *
     * <p><b>Two failure modes, deliberately treated differently.</b> A content-type that cannot be <em>looked up</em>
     * — an older server, a project that records none, a malformed string — means no upgrade was ever on offer, so this
     * returns {@code state} and checkout proceeds exactly as it did before this method existed. A handler that
     * <em>offered</em> an upgrade and then failed to perform it propagates: the caller asked for the newer form,
     * silently handing back the older one under the same name is how a stale model reaches an editor built for the new
     * schema. That asymmetry is the whole difference from {@link #ensureMetamodel}, which is best-effort throughout
     * because a model with no metamodel registered simply opens by another route.
     */
    public static Project upgradeOnCheckout(RepositoryHttpClient client, String projectId, Project state) {
        ContentType stored;
        ContentTypeHandler handler;
        ContentType target;
        try {
            String recorded = client.contentTypeOf(projectId);
            if (recorded == null || recorded.isBlank()) {
                return state;
            }
            stored = ContentType.parse(recorded);
            java.util.Optional<ContentTypeHandler> bound = ContentTypes.handlerFor(stored);
            if (bound.isEmpty()) {
                return state;
            }
            handler = bound.get();
            java.util.Optional<ContentType> proposed = handler.upgradeTarget(stored);
            if (proposed.isEmpty()) {
                return state;
            }
            target = proposed.get();
        } catch (RuntimeException noUpgradeOnOffer) {
            return state; // an older server, a project with no content-type, or an unparseable one — as before
        }

        Project upgraded = handler.upgrade(state, stored, target);
        ProjectMetamodel.restamp(upgraded, target);
        return upgraded;
    }

    /**
     * The <b>editor</b> content-type ids the project's family offers for a model stamped {@code contentType}, most
     * specific first, or an empty list when no handler is bound or the family has no opinion (ADR 0014 phase 6).
     *
     * <p>A one-line dispatch, here rather than at the call site because the call site is in the RCP and the thing
     * being dispatched on is the schema seam. {@code ModelEditorSelector} consumes the result ahead of the content
     * types the platform holds declared for the model's namespace, and still requires each to resolve to a
     * purpose-built registered editor — so this widens what may be offered and decides nothing.
     */
    public static java.util.List<String> editorContentTypeIds(ContentType contentType) {
        if (contentType == null) {
            return java.util.List.of();
        }
        return ContentTypes.handlerFor(contentType)
                .map(handler -> handler.editorContentTypeIds(contentType))
                .orElse(java.util.List.of());
    }

    /**
     * The {@link MetamodelBinding} for a checked-out project, rebuilt from the metamodel the server holds — the
     * <b>inbound counterpart</b> of the publish at share.
     *
     * <p>A binding is the framework's whole fast path: the mapper, the live recorder, the schema-derived conflict
     * policy and the ADR 0013 validator. Until this existed the kit could only go the other way. {@code
     * MetamodelBindings}' one production consumer was {@code BindingArtifactDistribution}, which resolves a binding by
     * id at <em>share</em> time to publish its artifact; nothing anywhere resolved one on the way in, so in a shipped
     * client four of the seam's five collaborators were unreachable and the fifth was the one that goes out.
     *
     * <p>Empty when the project records no metamodel id, when the server holds no definition for it, or when no
     * binding family on the classpath reads it — all ordinary, and all the reason a caller treats the result as an
     * enhancement rather than a requirement. The neutral substrate remains the universal fallback.
     */
    public static java.util.Optional<MetamodelBinding<?>> bindingFor(RepositoryHttpClient client, String projectId) {
        String metamodelId = metamodelIdOf(client, projectId);
        if (metamodelId == null || metamodelId.isBlank()) {
            return java.util.Optional.empty();
        }
        byte[] definition;
        try {
            definition = fetchMetamodel(client, projectId, metamodelId);
        } catch (RuntimeException unavailable) {
            return java.util.Optional.empty(); // an older server, or nothing published — the neutral path still works
        }
        return MetamodelBindings.serviceLoaded().forDefinition(metamodelId, definition);
    }

    /**
     * Installs the project metamodel's containment policy on {@code gateway}, so its conflict inbox also reports
     * {@code single-container} and {@code containment-acyclic} over the merged state. Returns {@code gateway} for
     * chaining, changed or not.
     *
     * <p>This is the <b>join</b> the two halves were waiting for. {@link MetamodelBinding#containmentPolicy()}
     * knows which features own their children; {@code ControllerSyncGateway.withContainment} knows what to do with
     * that. Nothing connected them, so the capability existed twice and was reachable nowhere — the same shape as
     * the pre-commit gate before {@code withPreCommitValidator}, and this is the sibling move for containment.
     *
     * <p><b>Best-effort, like everything else here.</b> Empty at every step is ordinary and leaves the gateway
     * exactly as it was: a project that records no metamodel id, a server holding no definition, no binding family
     * on the classpath that reads it, or a family that cannot answer by feature name (generic JSON-LD). A caller
     * treats containment reporting as an enhancement, never a requirement — the neutral substrate is still the
     * universal fallback, and an un-installed policy means containment goes unchecked rather than asserted flat.
     *
     * <p>The resolution costs a metamodel fetch, so a caller that already holds a binding should call
     * {@link ControllerSyncGateway#withContainment} directly rather than paying for {@link #bindingFor} twice.
     */
    public static ControllerSyncGateway installContainment(RepositoryHttpClient client, String projectId,
                                                           ControllerSyncGateway gateway) {
        if (client == null || projectId == null || gateway == null) {
            return gateway;
        }
        bindingFor(client, projectId)
                .flatMap(MetamodelBinding::containmentPolicy)
                .ifPresent(gateway::withContainment);
        return gateway;
    }

    /**
     * The project's metamodel id: the identifier of its recorded content-type (ADR 0014) when it has one, else the
     * metamodel id recorded at share (ADR 0008). The same order {@link #ensureMetamodel} resolves in.
     */
    private static String metamodelIdOf(RepositoryHttpClient client, String projectId) {
        try {
            String recorded = client.contentTypeOf(projectId);
            if (recorded != null && !recorded.isBlank()) {
                return ContentType.parse(recorded).identifier();
            }
        } catch (RuntimeException unavailable) {
            // an older server with no content-type field — fall through to the ADR 0008 id
        }
        try {
            return client.metamodelOf(projectId);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /**
     * Whether any workspace project was checked out from the server at {@code host} — the Remove-Server guard (P3).
     * Origin is tracked per {@link ServerRef} (host-scoped), so this is conservative for two servers sharing a host:
     * it reports {@code true} while any checkout from that host exists.
     */
    public static boolean checkedOutFrom(WorkspaceView workspace, String host) {
        if (workspace == null || host == null) {
            return false;
        }
        for (ProjectSpaceView node : workspace.projects()) {
            ServerRef origin = node.handle().origin();
            if (origin != null && host.equals(origin.serverId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Publishes the definition the caller's binding carries, under the project's metamodel id.
     *
     * <p>The direct route, and the only one that needs nothing bound at start-up. {@link #publishMetamodel} below
     * reaches the server through two seams — a {@code ContentTypeHandler} for the recorded content-type, or the
     * legacy {@code MetamodelDistribution.Access} — and <b>a bare kit consumer has neither</b>, which is how a share
     * came to record a metamodel id and publish nothing under it. Both routes still run after this one, for a
     * consumer that has bound them; this is best-effort in the same way and for the same reason.
     *
     * <p>Publishing under {@code metamodelId} rather than any key of the binding's own is deliberate: that is the id
     * recorded on the project and therefore the id {@link #bindingFor} will fetch by. A publish keyed on anything
     * else is a definition nobody can find.
     */
    private static void publishBindingArtifact(RepositoryHttpClient client, String projectId, String metamodelId,
                                               MetamodelBinding<?> binding) {
        if (binding == null || metamodelId == null || metamodelId.isBlank()) {
            return;
        }
        binding.metamodelArtifact().ifPresent(  // empty is correct for a family whose metamodel needs no blob
                artifact -> putBackingArtifact(client, projectId, metamodelId, artifact.bytes()));
    }

    /**
     * Makes the project's metamodel available on the server so a client that lacks it can fetch and register it on
     * checkout. <b>Prefers the server-wide catalog</b> (Option B(ii)) — content-addressed, so identical metamodels are
     * stored once across projects — and falls back to a <b>per-project attachment</b> (Option B(i)) when the catalog
     * is unavailable <em>or refuses</em>: a namespace pointer is append-only, so a project sharing an evolved
     * metamodel under a namespace another project already published lands on the attachment path by design.
     * Best-effort throughout: the project is shared regardless (older server, no EMF layer, or refusal).
     */
    private static void publishMetamodel(RepositoryHttpClient client, String projectId, String metamodelId,
                                         String contentType) {
        // Content-type-first (ADR 0014): let the family handler produce the backing artifact, published under its own
        // distribution key (EMF: the nsURI, so the catalog dedups by metamodel identity). A family with no downloadable
        // schema (handler.backingArtifact empty) publishes nothing — the modelled EMF-free case.
        try {
            if (contentType != null && !contentType.isBlank()) {
                ContentType ct = ContentType.parse(contentType);
                java.util.Optional<ContentTypeHandler> handler = ContentTypes.handlerFor(ct);
                if (handler.isPresent()) {
                    handler.get().backingArtifact(ct)
                            .ifPresent(artifact -> putBackingArtifact(client, projectId, handler.get().distributionKey(ct), artifact));
                    return; // handled through the neutral content-type seam
                }
            }
        } catch (RuntimeException neutralUnavailable) {
            // best-effort — fall through to the legacy metamodel-id path
        }

        // Legacy fallback (ADR 0008): publish the .ecore by nsURI through the MetamodelDistribution seam.
        if (metamodelId == null || metamodelId.isBlank()) {
            return;
        }
        MetamodelDistribution.access().ifPresent(access -> {
            byte[] ecore = access.metamodelFor(metamodelId);
            if (ecore != null) {
                putBackingArtifact(client, projectId, metamodelId, ecore);
            }
        });
    }

    /**
     * Publishes {@code artifact} under {@code distributionKey}: server-wide catalog (B(ii)) first, per-project (B(i))
     * fallback.
     *
     * <p><b>The catch used to be called {@code noCatalog}</b>, and the name was the whole reason: when it was written,
     * an unreachable route was the only way this call could fail, so the fallback was simply "an older server". A
     * catalog namespace pointer is now <em>append-only</em>, so a second project sharing an evolved metamodel under
     * the same nsURI is refused — and lands here, in a branch that believes the server has no catalog at all. The
     * fallback it takes is still the right one (the project's true schema does reach the server, as an attachment),
     * but only because {@link #fetchMetamodel} now reads the attachment first. The pair is the fix; neither half is.
     */
    private static void putBackingArtifact(RepositoryHttpClient client, String projectId, String distributionKey,
                                           byte[] artifact) {
        try {
            client.putCatalogMetamodel(distributionKey, artifact); // B(ii): de-duplicated across projects
        } catch (RuntimeException catalogUnavailableOrRefused) {
            try {
                client.uploadMetamodel(projectId, artifact); // B(i): this project's own copy, always exactly its schema
            } catch (RuntimeException attachFailed) {
                // best-effort — the project is shared regardless
            }
        }
    }

    /**
     * The project's metamodel bytes, <b>preferring the per-project attachment</b> (Option B(i)) and falling back to the
     * <b>server-wide catalog</b> (Option B(ii), fetched by nsURI). Returns {@code null} when neither has it.
     *
     * <h2>Why the attachment wins, which is the opposite of what this did</h2>
     * The two stores are keyed differently: an attachment belongs to <em>this project</em>, a catalog entry to an
     * <em>nsURI shared by every project that uses it</em>. Only the first is incapable of being wrong here — the
     * catalog can hold a different revision of the same namespace, and this method's job is to hand back the schema
     * <em>this</em> project was shared with.
     *
     * <p>Catalog-first was not merely made wrong by the append-only rule; it was already wrong, less visibly. While a
     * namespace pointer was last-write-wins, project A sharing v1 and then project B sharing v2 left the catalog at
     * v2, and <em>A's</em> checkout silently registered v2 against a v1 model. Append-only reversed which revision
     * you get and made it permanent, which is what made the defect reproducible enough to find. So this is a fix to
     * a pre-existing bug that a later rule turned from a race into a certainty.
     *
     * <p>The cost is one extra round trip in the common case: a project whose metamodel published to the catalog
     * cleanly has no attachment, so the miss here is paid before the catalog read. It is one GET on the
     * already-expensive path that is about to register a metamodel, and it buys the invariant that the bytes returned
     * for a project are the bytes that project was shared with.
     */
    private static byte[] fetchMetamodel(RepositoryHttpClient client, String projectId, String nsUri) {
        try {
            byte[] attached = client.downloadMetamodel(projectId);
            if (attached != null) {
                return attached;
            }
        } catch (RuntimeException noAttachment) {
            // fall through to the catalog
        }
        return client.catalogMetamodel(nsUri);
    }
}
