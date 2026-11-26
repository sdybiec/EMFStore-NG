package com.humanfactor.emf.repository.clientkit.emf.workspace;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.client.progress.Cancellation;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.progress.WorkCounter;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodelBinding;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.eclipse.emf.ecore.xmi.XMLResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The EMF-flavored project handle (golden-paths design note §Option 2): the same task-shaped verbs as the neutral
 * {@code WorkspaceProject}, one binding down — {@link #edit(Consumer)} hands the developer a live EMF
 * {@link XMIResource} / {@link EObject} graph, and every incoming-applying verb ({@link #update()},
 * {@link #resolve(HeadlessMergePolicy)}, {@link #sync(String)}, and the rebase step of {@link #push(String)})
 * manages the notification-recorder lifecycle for you, so the suspend-around-apply footgun cannot fire.
 *
 * <pre>{@code
 * EmfWorkspaceProject p = EmfWorkspace.of(conn).checkout("library", extlibPackage);
 * p.edit(res -> ((Book) res.getEObject("b0")).setTitle("…"));   // ordinary EMF; recorded automatically
 * p.push("retitle");                                            // commit-with-rebase, recorder managed
 * p.update();                                                   // recorder suspended around the apply
 * }</pre>
 *
 * <p>This promotes the sample's hand-rolled {@code Librarian} — the checkout → write-through {@code EmfProject} →
 * {@code NotificationChangeRecorder} → {@code SynchronizationController} wiring, plus the suspend dance — to a
 * first-class type. The neutral/EMF split is layered, not collapsed: this sits above {@code repository-client}'s
 * neutral handle and the EMF mapper, mirroring {@code vellum-sdk} / {@code vellum-sdk-emf}.
 */
public final class EmfWorkspaceProject implements AutoCloseable {

    /** The safe default: abort the merge on a hard conflict rather than silently choosing a side. */
    public static final HeadlessMergePolicy DEFAULT_MERGE_POLICY = new AbortOnHardConflictPolicy();


    private final String projectId;
    private final XMIResource resource;
    private final EPackage metamodel;
    private final EmfModelMapper mapper;
    private final RecorderManagedController managed;
    private final ProjectSpace space;
    private final String clientId;
    private final Clock clock;
    /** The server this handle syncs with, asked for the history chain a {@link #keep} records. */
    private final com.humanfactor.emf.repository.api.RepositoryEndpoint server;

    private EmfWorkspaceProject(String projectId, XMIResource resource, EPackage metamodel, EmfModelMapper mapper,
                                RecorderManagedController managed, ProjectSpace space, String clientId, Clock clock,
                                com.humanfactor.emf.repository.api.RepositoryEndpoint server) {
        this.server = server;
        this.projectId = projectId;
        this.resource = resource;
        this.metamodel = metamodel;
        this.mapper = mapper;
        this.managed = managed;
        this.space = space;
        this.clientId = clientId;
        this.clock = clock;
    }

    // --- construction (promoted from the sample's Librarian) --------------------------------------------------

    /**
     * Check out a project's head and wire the whole EMF spine over it: a write-through {@link EmfProject} on a live
     * {@link XMIResource}, a {@link NotificationChangeRecorder} whose lifecycle is managed, and a
     * {@link SynchronizationController}. Edits made through {@link #edit(Consumer)} thereafter are recorded
     * automatically.
     */
    static EmfWorkspaceProject checkout(ServerConnection conn, String projectId, EPackage metamodel,
                                        String resourceName, String clientId, Clock clock,
                                        Function<XMIResource, ChangeRecorder> recording,
                                        String declaredMetamodelId) {
        return checkout(conn, projectId, metamodel, resourceName, clientId, clock, recording,
                declaredMetamodelId, ProgressSink.NONE);
    }

    /**
     * {@link #checkout}, reporting both phases of the wait to {@code progress} (S-09, T-14.45).
     *
     * <p>Two tasks, because the wait is two costs with a handover between them and one bar across both would
     * stall where the first ends. S-09's split on a 40,000-track project: the decode inside Vellum is 53–72% of
     * the samples and the EMF materialisation 26–45%.
     *
     * <p>{@code done()} from a {@code finally} on each, as {@code ProgressSink} requires — a checkout that
     * throws half-way must not leave a bar running.
     */
    static EmfWorkspaceProject checkout(ServerConnection conn, String projectId, EPackage metamodel,
                                        String resourceName, String clientId, Clock clock,
                                        Function<XMIResource, ChangeRecorder> recording,
                                        String declaredMetamodelId, ProgressSink progress) {
        ProgressSink sink = ProgressSink.guarded(progress);
        // The element count the decode reads out of the blob, kept for the second phase. Project exposes
        // elementIds() and no size(), so the alternative was walking a quarter of a million ids to produce a
        // number phase one had already been told -- a pre-walk whose only output is a denominator. UNKNOWN
        // stands until the decode states it, which over HTTP it never does.
        int[] elements = {ProgressSink.UNKNOWN};
        WorkCounter decoding = ProgressSink.counting("Reading the project", sink);
        CheckoutResult co;
        try {
            co = conn.checkout(projectId, new WorkCounter() {
                @Override
                public void expecting(int units) {
                    elements[0] = units;
                    decoding.expecting(units);
                }

                @Override
                public void worked(int units) {
                    decoding.worked(units);
                }
            });
        } finally {
            sink.done();
        }
        return build(conn, projectId, co.project(), co.version(), metamodel, resourceName, clientId, clock,
                recording, declaredMetamodelId, sink, elements[0]);
    }

    /** Publish a seed project, then wire the EMF spine over it at the shared root version. */
    static EmfWorkspaceProject share(ServerConnection conn, String projectId, Project seed, EPackage metamodel,
                                     String message, String resourceName, String clientId, Clock clock,
                                     Function<XMIResource, ChangeRecorder> recording,
                                     String declaredMetamodelId) {
        return share(conn, projectId, seed, metamodel, message, resourceName, clientId, clock, recording,
                declaredMetamodelId, ProgressSink.NONE, Cancellation.NONE);
    }

    /**
     * {@link #share}, reporting both phases of the wait to {@code progress} — the publish-side counterpart of
     * {@link #checkout}'s two tasks.
     *
     * <h2>Two costs again, and the same handover</h2>
     *
     * A share pays the encode of the whole project graph and then the EMF materialisation over the same graph.
     * The second phase was <b>already instrumented</b> — {@code build} begins "Building the model" against an
     * element total — and this method used to hand it {@code ProgressSink.NONE} and
     * {@code ProgressSink.UNKNOWN}, so a publish of a quarter-million-element project reported nothing while the
     * identical work on the checkout path reported twice. Wiring the sink through was most of the gap; the
     * encode is the new half.
     *
     * <h2>How phase two gets a real total out of a phase one that states none</h2>
     *
     * {@code WireCodec.encodeProject} refuses a pre-walk for a denominator, so phase one is honestly
     * indeterminate. But the counter is told {@code worked(1)} per element, so <b>tallying what it is told
     * yields the element count by the time the share returns</b> — and that is the total phase two needs. The
     * checkout path reaches the same place from the other direction, taking the number the decode states in
     * {@code expecting}. Neither walks the ids to produce it.
     *
     * <p>{@code done()} from a {@code finally}, as {@code ProgressSink} requires: a share that throws half-way
     * must not leave a bar running.
     */
    static EmfWorkspaceProject share(ServerConnection conn, String projectId, Project seed, EPackage metamodel,
                                     String message, String resourceName, String clientId, Clock clock,
                                     Function<XMIResource, ChangeRecorder> recording,
                                     String declaredMetamodelId, ProgressSink progress, Cancellation stop) {
        ProgressSink sink = ProgressSink.guarded(progress);
        WorkCounter encoding = ProgressSink.counting("Publishing the project", sink);
        int[] encoded = {0};
        VersionId root;
        try {
            root = conn.share(projectId, seed, new LogMessage(clientId, clock.instant(), message),
                    new WorkCounter() {
                        @Override
                        public void expecting(int units) {
                            encoding.expecting(units);
                        }

                        @Override
                        public void worked(int units) {
                            encoded[0] += units;
                            encoding.worked(units);
                        }
                    }, stop);
        } finally {
            sink.done();
        }
        // Zero means the binding reported nothing -- the in-process one, which cannot see the encode -- and
        // UNKNOWN is then the honest total for phase two rather than a bar that is instantly complete.
        return build(conn, projectId, seed, root, metamodel, resourceName, clientId, clock, recording,
                declaredMetamodelId, sink, encoded[0] == 0 ? ProgressSink.UNKNOWN : encoded[0]);
    }

    private static EmfWorkspaceProject build(ServerConnection conn, String projectId, Project base, VersionId version,
                                             EPackage metamodel, String resourceName, String clientId, Clock clock,
                                             Function<XMIResource, ChangeRecorder> recording,
                                             String declaredMetamodelId, ProgressSink progress,
                                             int elementTotal) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        // Populate the write-through resource from the checkout BEFORE the recorder is installed, so the initial
        // load is not mistaken for local edits.
        //
        // The second of the two phases a checkout waits on, and the one that is EMF's rather than Vellum's:
        // S-09 attributed 26-45% of the samples here (EMF core lists, resolve, this metamodel's factory, XMI).
        // The denominator is the project's own element count, which is in hand -- `base` is decoded by now --
        // so this bar has a real total rather than UNKNOWN. Its own task, because the decode's is finished.
        progress.begin("Building the model", elementTotal);
        XMIResource resource;
        try {
            resource = mapper.toResource(base, metamodel, resourceSet, URI.createURI(resourceName));
        } finally {
            progress.done();
        }
        return wire(conn, projectId, resource, mapper, version, metamodel, clientId, clock, recording,
                declaredMetamodelId);
    }

    /**
     * The spine over a resource that already holds the project at {@code version}: the write-through
     * {@link EmfProject}, the recorder and the controller. A checkout reaches it with the resource it has just
     * materialised and {@link #resume} with the one it has just read back from a kept copy; the recorder is built
     * and installed here in both, after the resource is populated, so neither load is mistaken for local edits.
     */
    private static EmfWorkspaceProject wire(ServerConnection conn, String projectId, XMIResource resource,
                                            EmfModelMapper mapper, VersionId version, EPackage metamodel,
                                            String clientId, Clock clock,
                                            Function<XMIResource, ChangeRecorder> recording,
                                            String declaredMetamodelId) {
        EmfProject project = new EmfProject(resource, metamodel);
        ProjectSpace space = new ProjectSpace(projectId, project, version);
        // Built here, where the resource is populated and the recorder is not yet installed — the ordering the
        // comment above protects. EmfWorkspace.recordedBy is what varies this; the default is the flat one.
        ChangeRecorder recorder = recording.apply(resource);
        // The opposite overlay on the merge, from the metamodel this workspace was built with: two actors
        // forcing one single-valued opposite endpoint to different owners is a contradiction neither operation
        // names. On the merger only — see SynchronizationController.withMergeOpposites for why that is sound
        // against this controller's gate and refused against any other.
        SynchronizationController controller = new SynchronizationController(conn.endpoint(), space)
                .withMergeOpposites(new EmfMetamodelBinding(metamodel).singleValuedOpposites())
                // Null unless EmfWorkspace.declaring was used, and null is contractually "declares nothing".
                .withDeclaredMetamodel(declaredMetamodelId);
        RecorderManagedController managed = new RecorderManagedController(recorder, controller); // installs the recorder
        return new EmfWorkspaceProject(projectId, resource, metamodel, mapper, managed, space, clientId, clock,
                conn.endpoint());
    }

    // --- keeping a copy, and resuming from it -----------------------------------------------------------

    /**
     * Saves this handle's model to {@code file}, so that a later session can {@link #resume} from it rather than
     * check the whole project out again.
     *
     * <h2>What it is for</h2>
     * A desktop client re-opens the same project at every launch, and nearly always nothing else changed it in
     * between. A checkout pays for the whole project every time: the server's decode and the EMF materialisation,
     * linear in elements (S-09: 14.9 s for 628,146 elements at 0.2.3). Reading this file back costs the EMF load
     * alone, and {@link #resume} then asks the server only for what was committed since {@link #baseVersion()}.
     *
     * <h2>Only a clean handle keeps</h2>
     * The copy stands for the project <em>at {@link #baseVersion()}</em>, and a handle with pending operations is
     * not that: its model holds edits the server has not seen, and a resume would start from them as though they
     * were committed. So a dirty handle is refused rather than saved; commit or push first.
     *
     * <p>XMI and not EMF's binary format, because the element ids are the resource's own ids and only XMI carries
     * them: a copy read back without them would index nothing. Written to a sibling file and moved over the old
     * one, so a session that dies while saving leaves the previous copy whole rather than half of a new one.
     *
     * @return what {@link #resume} needs: the project, the version the copy holds, and where it is
     * @throws IllegalStateException when this handle has uncommitted operations
     */
    public KeptCopy keep(Path file) {
        Objects.requireNonNull(file, "file");
        if (dirty()) {
            throw new IllegalStateException("A copy is kept only of a handle with nothing uncommitted: "
                    + projectId + " has pending operations at " + baseVersion().value()
                    + ", and a copy of it would stand for a version that does not hold them. Commit or push first.");
        }
        Path whole = file.toAbsolutePath();
        Path partial = whole.resolveSibling(whole.getFileName() + ".part");
        try {
            if (whole.getParent() != null) {
                Files.createDirectories(whole.getParent());
            }
            try (OutputStream out = Files.newOutputStream(partial)) {
                resource.save(out, Map.of(XMLResource.OPTION_ENCODING, "UTF-8"));
            }
            Files.move(partial, whole, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException failed) {
            throw new UncheckedIOException("Could not keep a copy of " + projectId + " at " + whole, failed);
        }
        return new KeptCopy(projectId, baseVersion(), whole, lineageAt(baseVersion()));
    }

    /**
     * The first version of every project: {@code VersioningEngine.createProject} names it {@code v0} and stores
     * the digest of the state it was created with.
     */
    private static final VersionId ROOT = VersionId.of("v0");

    /**
     * What names the history this handle's {@code version} belongs to, or null when the server cannot say.
     *
     * <p>Version ids are a counter, so a second server, or this one restored from a backup and committed to since,
     * can hold a {@code v13} that is not this copy's {@code v13}. Two stored values tell them apart, and both are
     * reads, never a resolve:
     * <ul>
     *   <li>the digest stored with the project's first version, which is the state it was created with — the
     *       history chain cannot say that, because it folds the operations committed and starts from the same
     *       constant for every project;</li>
     *   <li>the history chain at {@code version}, which folds every operation committed since.</li>
     * </ul>
     * Two histories that agree on both started from the same state and applied the same operations, so a copy of
     * one is a copy of the other.
     */
    private String lineageAt(VersionId version) {
        String chain = space.chainAt(version);
        return lineageOn(server, projectId, version, chain);
    }

    /** {@link #lineageAt}, asked of {@code server}, using {@code knownChain} for the chain when there is one. */
    private static String lineageOn(com.humanfactor.emf.repository.api.RepositoryEndpoint server,
                                    String projectId, VersionId version, String knownChain) {
        try {
            String root = server.storedDigest(projectId, ROOT);
            String chain = knownChain != null ? knownChain : server.historyChain(projectId, version);
            return root == null || chain == null ? null : root + "|" + chain;
        } catch (RuntimeException cannotSay) {
            return null;
        }
    }

    /**
     * How a kept copy is read back.
     *
     * <p>A copy's references are written as element ids, and EMF by default resolves each one as it is parsed. A
     * reference to an element further down the file is not registered yet, so the lookup falls back to a walk of
     * everything read so far, which makes the load quadratic: measured, a 32 MB copy of 125,061 elements took
     * 220 s that way and 0.9–1.3 s with resolution deferred to the end of the parse, against a 2.9 s checkout
     * of the same project.
     */
    public static final Map<String, Object> KEPT_COPY_LOAD_OPTIONS = Map.of(
            XMLResource.OPTION_DEFER_IDREF_RESOLUTION, Boolean.TRUE);

    /**
     * Opens {@code projectId} from a {@link KeptCopy} and catches it up, or checks it out whole when the copy
     * cannot be used, saying why.
     *
     * <p>The copy is read into a fresh resource, the spine is wired over it at the copy's version exactly as a
     * checkout wires one, and then {@link #update()} brings in what was committed since: the same verb, with the
     * recorder suspended around the apply, that an open handle uses for somebody else's changes. So nothing the
     * server holds is fetched whole, and nothing read from the file is recorded as a local edit.
     *
     * <p>A full checkout instead, with the reason, when the copy is for another project, cannot be read, or holds
     * a version this server cannot continue from — and the decision is made here rather than by the caller,
     * because a caller that cannot tell a good copy from a bad one would have to distrust every one.
     */
    static Resumed resume(ServerConnection conn, String projectId, EPackage metamodel, KeptCopy kept,
                          String resourceName, String clientId, Clock clock,
                          Function<XMIResource, ChangeRecorder> recording, String declaredMetamodelId,
                          ProgressSink progress) {
        Objects.requireNonNull(kept, "kept");
        ProgressSink sink = ProgressSink.guarded(progress);
        String because;
        if (!kept.projectId().equals(projectId)) {
            because = "the copy was kept for " + kept.projectId() + ", not " + projectId;
        } else {
            // Asked before the copy is read: one call, against a read that is most of a resume.
            because = historyDiffers(conn, projectId, kept);
        }
        if (because == null) {
            EmfWorkspaceProject handle = null;
            try {
                EmfModelMapper mapper = new EmfModelMapper();
                ResourceSet resourceSet = mapper.newResourceSet(metamodel);
                XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI(resourceName));
                sink.begin("Reading the copy kept from the last session", ProgressSink.UNKNOWN);
                try (InputStream in = Files.newInputStream(kept.file())) {
                    resource.load(in, KEPT_COPY_LOAD_OPTIONS);
                } finally {
                    sink.done();
                }
                handle = wire(conn, projectId, resource, mapper, kept.version(), metamodel, clientId, clock,
                        recording, declaredMetamodelId);
                // Seeded with the copy's own chain, so an update that verifies history folds from what this copy
                // is rather than from what the server says the version is.
                handle.space.recordHistoryChain(kept.version(),
                        kept.lineage().substring(kept.lineage().indexOf('|') + 1));
                handle.update();
                return new Resumed(handle, Optional.empty());
            } catch (IOException | RuntimeException unusable) {
                if (handle != null) {
                    handle.close();
                }
                because = "the copy kept at " + kept.file() + " could not be used: " + unusable;
            }
        }
        return new Resumed(checkout(conn, projectId, metamodel, resourceName, clientId, clock, recording,
                declaredMetamodelId, progress), Optional.of(because));
    }

    /**
     * Why the server's history at the kept version is not the copy's, or null when it is.
     *
     * <p>Version ids are a counter, so the version alone cannot say the copy and the server mean the same model:
     * a second server, or this one restored from a backup and committed to since, can hold the copy's version
     * number with other contents. Resuming from such a copy would apply the changes since to the wrong base, and
     * the first commit from it would send that to everybody. So a copy is used only when the server names the
     * same history at its version ({@link #lineageAt}), and "cannot tell" is a checkout, never a guess.
     */
    private static String historyDiffers(ServerConnection conn, String projectId, KeptCopy kept) {
        String version = kept.version().value();
        if (kept.lineage() == null) {
            return "the copy carries no record of its history, so it cannot be told from another history's "
                    + version;
        }
        String theirs = lineageOn(conn.endpoint(), projectId, kept.version(), null);
        if (theirs == null) {
            return "the server could not say which history its " + version + " belongs to";
        }
        if (!theirs.equals(kept.lineage())) {
            return "the server's history at " + version + " is not the one the copy was kept from";
        }
        return null;
    }

    // --- identity & state -------------------------------------------------------

    /** The project id this handle is bound to. */
    public String projectId() {
        return projectId;
    }

    /** The live, write-through EMF resource — ordinary EMF, edited through {@link #edit(Consumer)}. */
    public XMIResource resource() {
        return resource;
    }

    /** The EMF object with the given resource id, or {@code null} if absent (a typed {@code resource().getEObject}). */
    public EObject eObject(String id) {
        return resource.getEObject(id);
    }

    /** A neutral {@link Project} snapshot of the current resource state (spec §5.3). */
    public Project model() {
        return mapper.toProject(resource);
    }

    /** The version this working copy is based on. */
    public VersionId baseVersion() {
        return space.baseVersion();
    }

    /** {@code true} when the working copy has uncommitted local operations. */
    public boolean dirty() {
        return space.hasPendingOperations();
    }

    /** The underlying {@link ProjectSpace} — the SPI seam. */
    public ProjectSpace space() {
        return space;
    }

    /** The recorder-managed controller — the SPI seam for the raw sync engine with the lifecycle handled. */
    public RecorderManagedController sync() {
        return managed;
    }

    // --- editing ----------------------------------------------------------------

    /**
     * Edit the live EMF graph. The {@code editor} receives the write-through {@link XMIResource}; ordinary EMF
     * mutations ({@code eSet}, containment {@code EList} edits, {@code EcoreUtil.create}) fire notifications that the
     * managed recorder translates into Vellum operations on the pending log — no explicit recording call. Returns
     * this handle for chaining.
     */
    public EmfWorkspaceProject edit(Consumer<XMIResource> editor) {
        editor.accept(resource);
        return this;
    }

    // --- sync verbs -------------------------------------------------------------

    /** One optimistic commit against the current base — the raw, single-attempt result (recorder stays live). */
    public CommitResult commit(String message) {
        return managed.commit(log(message));
    }

    /**
     * Commit the local pending onto the server head, rebasing under {@code policy} as many rounds as the head keeps
     * moving, and return the committed {@link VersionId}. The rebase step {@link #update(HeadlessMergePolicy)
     * updates} with the recorder suspended, so the applied incoming span never echoes back as local edits. A hard
     * conflict the policy declines to resolve throws {@link EmfPushConflictException}.
     */
    public VersionId push(String message, HeadlessMergePolicy policy) {
        return push(message, policy, WorkspaceProject.DEFAULT_RETRY);
    }

    /**
     * {@link #push(String, HeadlessMergePolicy)} under an explicit waiting policy.
     *
     * <h2>Why this handle has its own loop rather than delegating</h2>
     * The neutral {@link WorkspaceProject#push} does the same thing, but this one has to {@code update} through
     * {@code managed} so the recorder is suspended around the incoming apply — otherwise the span merged in
     * echoes back as fresh local edits. The <em>loop body</em> therefore differs; the waiting <em>policy</em> is
     * shared, which is the part that was wrong here.
     *
     * <p>It was wrong in exactly the way the neutral handle's was, and outlived the fix there: a fixed
     * {@code MAX_PUSH_ATTEMPTS} of immediate retries with no delay. Measured with 100 clients on one project, a
     * retry loop that does not wait left <b>98 of them landing nothing</b>. Two copies of a loop are two chances
     * to have this defect and one place to fix it, which is how the second copy survived.
     */
    public VersionId push(String message, HeadlessMergePolicy policy, SyncRetry retry) {
        SyncRetry.Budget budget = retry.begin();
        while (budget.mayAttempt()) {
            budget.attempted();
            CommitResult r = managed.commit(log(message));
            switch (r.status()) {
                case COMMITTED -> { return r.newVersion(); }
                case NOTHING_TO_COMMIT -> { return baseVersion(); }
                case INVALID -> throw new IllegalStateException(
                        "commit of '" + projectId + "' was invalid: " + r.violations());
                case REJECTED -> {
                    UpdateResult u = managed.update(policy); // recorder suspended around the apply
                    if (u.status() == UpdateResult.Status.CONFLICT) {
                        throw new EmfPushConflictException(projectId);
                    }
                    if (!budget.pause()) {
                        break; // interrupted — let the interrupt stand rather than spinning through it
                    }
                }
            }
        }
        // Reported through the controller, which is where a ClientHealth is attached. This handle owns its own
        // push loop — it must, because it updates through the managed controller so the recorder is suspended
        // around the incoming apply — and owning a loop means owning the duty to report its exhaustion. The
        // duplicated-loop defect this class already carried is the same shape: two copies of a loop are two
        // chances to miss something one place remembers.
        managed.controller().recordRetriesExhausted();
        throw new SyncNotConvergedException("push", projectId, budget.attempts(), budget.elapsed());
    }

    /** {@link #push(String, HeadlessMergePolicy)} under the {@link #DEFAULT_MERGE_POLICY}. */
    public VersionId push(String message) {
        return push(message, DEFAULT_MERGE_POLICY);
    }

    /** Pull the server head into the live resource, merging under {@code policy}, recorder suspended around the apply. */
    public UpdateResult update(HeadlessMergePolicy policy) {
        return managed.update(policy);
    }

    /** {@link #update(HeadlessMergePolicy)} under the {@link #DEFAULT_MERGE_POLICY}. */
    public UpdateResult update() {
        return managed.update(DEFAULT_MERGE_POLICY);
    }

    /** Resolve the divergence against head under {@code policy}, recorder suspended around the apply. */
    public MergeResult resolve(HeadlessMergePolicy policy) {
        return managed.resolve(policy);
    }

    /** Locked update-then-commit as one server-serialized step (abort on conflict), recorder suspended around the apply. */
    public SyncResult sync(String message) {
        return managed.sync(log(message));
    }

    /**
     * {@link #sync(String)}, waiting while the project is locked by another client.
     *
     * <p>The sync lock never blocks — a contender is refused at once, with no queue and no fairness behind it — so
     * without this a client simply loses to whoever asks next. Only lock unavailability is retried; a
     * {@code CONFLICT} is returned untouched, because the merge policy declining a merge is not something another
     * attempt changes.
     *
     * @throws SyncNotConvergedException if the project stayed locked for the whole deadline; the local work is
     *         untouched and the next call carries it
     */
    public SyncResult syncWhenFree(String message, SyncRetry retry) {
        SyncRetry.Budget budget = retry.begin();
        while (budget.mayAttempt()) {
            budget.attempted();
            try {
                return managed.sync(log(message));
            } catch (LockUnavailableException heldByAnother) {
                if (!budget.pause()) {
                    break; // interrupted — let the interrupt stand
                }
            }
        }
        managed.controller().recordRetriesExhausted();
        throw new SyncNotConvergedException("sync", projectId, budget.attempts(), budget.elapsed());
    }

    /** {@link #syncWhenFree(String, SyncRetry)} under {@link WorkspaceProject#DEFAULT_RETRY}. */
    public SyncResult syncWhenFree(String message) {
        return syncWhenFree(message, WorkspaceProject.DEFAULT_RETRY);
    }

    /**
     * Locked update-then-commit under a merge {@code policy}, recorder suspended around the apply. The merge runs
     * inside the server lock, so a non-aborting policy (e.g. {@code PreferLocalPolicy}) integrates a stale writer's
     * divergence and commits it atomically ({@code MERGED}) where {@link #sync(String)} would conflict. An
     * interactive policy is rejected (it would hold the lock across user prompts).
     */
    public SyncResult sync(String message, HeadlessMergePolicy policy) {
        return managed.sync(log(message), policy);
    }

    /**
     * Discard every pending local edit and return the live resource to its base version, recorder suspended.
     *
     * <p>Here because this facade names every other verb that touches the model, and the only route to this one was
     * {@link #space()}{@code .revert()} — which on this handle is the unbracketed form. Reverting applies the
     * reverses of the pending log onto the write-through resource with a {@code NotificationChangeRecorder}
     * listening, so each undo is recorded as a fresh local edit on its way through: every observer of the space is
     * told the user just made changes during the verb that discards them, and each lands in the durable pending log
     * before the clear. Discards uncommitted work; there is no undo.
     */
    public void revert() {
        managed.revert();
    }

    private LogMessage log(String message) {
        return new LogMessage(clientId, clock.instant(), message);
    }

    /** Releases the underlying project space (its durable pending-log handle, when durability is enabled). */
    @Override
    public void close() {
        space.close();
    }
}
