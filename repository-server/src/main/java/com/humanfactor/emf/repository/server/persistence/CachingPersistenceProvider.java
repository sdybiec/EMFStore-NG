package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.observability.ReuseDistanceProfiler;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionHeader;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.function.Predicate;

/**
 * A {@link PersistenceProvider} decorator that serves {@link #version} reads through a {@link SnapshotCache}
 * (spec §12, §14) — the missing middle between the versioning engine and a byte-backed store. Wrap a
 * {@link JdbcPersistenceProvider} with it so a repeated {@code resolve}/{@code getChanges}/{@code history}
 * hits decoded versions in memory instead of re-reading and re-decoding them from the datastore, recovering
 * the in-memory provider's speed for the working set while keeping the store's flat baseline heap.
 *
 * <p>Only {@code version} (cache lookup, populate on miss) and {@code remove} (invalidate a pruned version)
 * touch the cache; every other <em>operation</em> passes straight through.
 *
 * <p><b>A capability does not pass through, and that is the one thing to know before wrapping a store in this.</b>
 * {@link LazySnapshotReads} is an interface a provider either implements or does not, and
 * {@code VersioningEngine.baseStateOf} probes for it with {@code instanceof} against the <b>outermost</b>
 * provider. This class does not implement it — so wrapping a {@code JdbcPersistenceProvider} that would have
 * served a resolve through the stored bytes (ADR 0017 phase 6) makes every resolve take the eager path instead: a
 * full decode and a deep copy of the project. The capability is not forwarded, it is <em>removed</em>, for
 * everything underneath.
 *
 * <p>That is deliberate as a mechanism — {@code JdbcPersistenceProvider.lazySnapshotAt} is a fresh
 * {@code SELECT data}, so serving it through here would trade a memory hit for a blob fetch on every resolve —
 * and it was never weighed as a trade, because the cache is on by default and nothing measured what the default
 * costs. {@code WhichPathAResolveTakesTest} pins which path each provider takes, and
 * {@code docs/snapshot-cache.md} says what it means for an operator sizing this. Invalidation on {@code append} is
 * unnecessary — history is append-only, so a new version has a new id and never changes a cached one. On a
 * miss the fetched version is weighed with {@code weightCodec} (its serialized size) so the cache's byte
 * budget is honored; weighing runs on the miss path, which already pays a datastore read, so its cost is
 * amortized against the I/O it will save on the next hit.
 */
public final class CachingPersistenceProvider implements PersistenceProvider {

    private final PersistenceProvider delegate;
    private final SnapshotCache cache;
    private final VersionCodec weightCodec;
    private ReuseDistanceProfiler reuseProfiler; // optional diagnostic (spec §13.3.1)
    private Predicate<String> cacheableProject = projectId -> true; // per-tenant toggle (default: cache all)

    public CachingPersistenceProvider(PersistenceProvider delegate, SnapshotCache cache) {
        this(delegate, cache, new BinaryVersionCodec());
    }

    /** Uses {@code weightCodec} to size cached versions (defaults to {@link BinaryVersionCodec}). */
    public CachingPersistenceProvider(PersistenceProvider delegate, SnapshotCache cache, VersionCodec weightCodec) {
        this.delegate = delegate;
        this.cache = cache;
        this.weightCodec = weightCodec;
    }

    /** The backing cache, for reading {@link SnapshotCache#stats()}. */
    public SnapshotCache cache() {
        return cache;
    }

    /**
     * Attaches a reuse-distance profiler (spec §13.3.1) that observes the access stream so an operator can
     * tell an undersized cache (reuse just beyond the budget) from a no-reuse workload (the cache can't help).
     */
    public CachingPersistenceProvider withReuseProfiler(ReuseDistanceProfiler profiler) {
        this.reuseProfiler = profiler;
        return this;
    }

    /**
     * Restricts caching to the projects the predicate accepts (default: all). Its versions decode to
     * <em>plaintext</em> in the cache, so an <b>encryption-sensitive tenant</b> can opt out — a bypassed
     * project reads straight through to the store on every access, keeping decoded state only for the
     * transient life of a resolve. Compose it with the tenant mapping, e.g.
     * {@code withCachePolicy(p -> !sensitiveTenants.contains(tenantOf.apply(p)))}.
     */
    public CachingPersistenceProvider withCachePolicy(Predicate<String> cacheableProject) {
        this.cacheableProject = cacheableProject;
        return this;
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>Straight to the delegate, deliberately not cached.</b> The cache holds whole {@code Version}s, and
     * a metadata read's whole point is not to have one: putting these in would store entries that look like
     * versions and have no state, so a later {@link #version} could hit one and get a version whose snapshot had
     * silently vanished. Reading from the cache would be sound but would not help — a hit means the full version
     * is already in memory, which is the case this method is not for.
     *
     * <p>Written at all because the interface's default calls {@link #version}: inheriting it would have sent
     * every cached-provider deployment back through the full decode, which is the OutOfMemoryError this method
     * exists to remove, and nothing would have failed. {@code CachingProviderDelegationTest} is what said so —
     * it went red on this omission the first time the reactor ran, with the reason already written in it.
     */
    @Override
    public Version versionMetadata(String projectId, VersionId id) {
        return delegate.versionMetadata(projectId, id);
    }

    @Override
    public Version version(String projectId, VersionId id) {
        if (!cacheableProject.test(projectId)) {
            return delegate.version(projectId, id); // opted-out tenant: no cache get/put, no plaintext residency
        }
        Version cached = cache.get(projectId, id);
        if (cached != null) {
            if (reuseProfiler != null) {
                reuseProfiler.access(key(projectId, id), -1); // hit: reuse the remembered weight
            }
            return cached;
        }
        Version fetched = delegate.version(projectId, id);
        if (fetched != null) {
            // The blob's size, not the blob: weighing an entry used to encode a whole version and read its
            // length, which on a large snapshot is gigabytes of transient heap for a number (D-216). `sizeOf`
            // counts the same writer's bytes into a sink that keeps none, so the weight is identical.
            long weight = weigh(projectId, fetched);
            if (reuseProfiler != null) {
                reuseProfiler.access(key(projectId, id), weight);
            }
            cache.put(projectId, id, fetched, weight);
        }
        return fetched;
    }

    /**
     * The branch of a version, from the cache when it is already resident and from the delegate's header read
     * otherwise.
     *
     * <p>An override and not the inherited default, because the default would call {@link #version} — which on
     * a miss fetches the whole version, <em>re-encodes it</em> to measure its cache weight, and admits it. For
     * a version carrying a snapshot of a large project that is two full passes over the repository to answer a
     * question about one string. A miss here reads the header and admits nothing: a caller asking only for the
     * branch is not evidence that the whole version will be wanted.
     */
    @Override
    public String branchOf(String projectId, VersionId id) {
        if (cacheableProject.test(projectId)) {
            Version cached = cache.get(projectId, id);
            if (cached != null) {
                if (reuseProfiler != null) {
                    reuseProfiler.access(key(projectId, id), -1);
                }
                return cached.branch();
            }
        }
        return delegate.branchOf(projectId, id);
    }

    /**
     * The header, from the cache when the version is already there and from the store otherwise (D-207).
     *
     * <p>{@link #branchOf}'s arrangement for six fields instead of one, and for the same reason: a hit is free
     * because the version is already in hand, and a miss admits nothing — a caller asking for a branch and a
     * history chain is not evidence that the whole version will be wanted, and admitting it would mean fetching
     * and re-encoding a snapshot of the entire project to measure its cache weight.
     *
     * <p>This override exists because {@code CachingProviderDelegationTest} refused the build without it, which
     * is the test working: {@code headerOf} is a {@code default} method, so the omission compiled, and the
     * decorator would have answered the interface's default — {@code VersionHeader.of(version(...))} — which on
     * a miss is the whole-project decode this change exists to remove.
     */
    @Override
    public VersionHeader headerOf(String projectId, VersionId id) {
        if (cacheableProject.test(projectId)) {
            Version cached = cache.get(projectId, id);
            if (cached != null) {
                if (reuseProfiler != null) {
                    reuseProfiler.access(key(projectId, id), -1);
                }
                return VersionHeader.of(cached);
            }
        }
        return delegate.headerOf(projectId, id);
    }

    /**
     * Whether a version carries a snapshot, from the cache when it is resident and from the store otherwise
     * (ADR 0017 phase 8).
     *
     * <p>{@link #headerOf}'s arrangement for one boolean, and the third time the same reasoning applies: the
     * inherited default would call {@link #version}, and on a miss that fetches, decodes and re-encodes the
     * very project the walk is trying not to materialise. Here it is worse than for the other two, because the
     * version this is asked about on the walk's last step is <em>always</em> the one carrying the snapshot.
     *
     * <p>A miss admits nothing, for {@code branchOf}'s reason — and with one extra: the walk asks this of every
     * version between its target and the snapshot, so admitting on this question would fill the cache with the
     * replay chain on the way to a project that the resolve then reads out of bytes.
     */
    @Override
    public boolean carriesSnapshot(String projectId, VersionId id) {
        if (cacheableProject.test(projectId)) {
            Version cached = cache.get(projectId, id);
            if (cached != null) {
                if (reuseProfiler != null) {
                    reuseProfiler.access(key(projectId, id), -1);
                }
                return cached.hasSnapshot();
            }
        }
        return delegate.carriesSnapshot(projectId, id);
    }

    private static String key(String projectId, VersionId id) {
        return projectId + ':' + id.value();
    }

    @Override
    public void remove(String projectId, VersionId id) {
        delegate.remove(projectId, id);
        cache.invalidate(projectId, id); // a pruned version must not linger in the cache
    }

    @Override
    public void deleteProject(String projectId) {
        for (Version v : delegate.versions(projectId)) {
            cache.invalidate(projectId, v.id()); // no deleted version may linger in the cache
        }
        delegate.deleteProject(projectId);
    }

    // ---- pass-through (no cached state to touch) ------------------------------

    @Override
    public boolean hasProject(String projectId) {
        return delegate.hasProject(projectId);
    }

    @Override
    public List<String> projectIds() {
        return delegate.projectIds();
    }

    @Override
    public void createProject(String projectId, Version root) {
        delegate.createProject(projectId, root);
    }

    @Override
    public void setMetamodel(String projectId, String metamodelId) {
        delegate.setMetamodel(projectId, metamodelId);
    }

    @Override
    public java.util.Optional<String> metamodel(String projectId) {
        return delegate.metamodel(projectId);
    }

    @Override
    public void setContentType(String projectId, String contentType) {
        delegate.setContentType(projectId, contentType);
    }

    @Override
    public java.util.Optional<String> contentType(String projectId) {
        return delegate.contentType(projectId);
    }

    @Override
    public void setContainment(String projectId, String containmentFeatures) {
        delegate.setContainment(projectId, containmentFeatures);
    }

    @Override
    public java.util.Optional<String> containment(String projectId) {
        return delegate.containment(projectId);
    }

    @Override
    public void append(String projectId, Version version) {
        delegate.append(projectId, version);
    }

    @Override
    public List<Version> versions(String projectId) {
        return delegate.versions(projectId);
    }

    @Override
    public int versionCount(String projectId) {
        return delegate.versionCount(projectId);
    }

    @Override
    public List<Branch> branches(String projectId) {
        return delegate.branches(projectId);
    }

    @Override
    public Branch branch(String projectId, String name) {
        return delegate.branch(projectId, name);
    }

    @Override
    public void addBranch(String projectId, Branch branch) {
        delegate.addBranch(projectId, branch);
    }

    @Override
    public void setBranchHead(String projectId, String branchName, VersionId head) {
        delegate.setBranchHead(projectId, branchName, head);
    }

    // ---- the interface's default methods -------------------------------------------------------------------
    // Delegated explicitly, every one of them. These are `default` on PersistenceProvider, so a decorator that
    // omits one still COMPILES and silently answers the interface's empty default instead of the store's real
    // value. That is what this class did: wrapping the provider dropped per-project metamodel content (ADR
    // 0008/0014) and the whole metamodel catalog -- seven capabilities, no compiler error, no warning, and no
    // failure until something actually asked. The gateway contract caught it the first time the cache was
    // wired into a running server. `default` is what made the omission invisible; explicitness is the fix, and
    // CachingProviderDelegationTest fails the build if a future default method is added and not delegated here.

    @Override
    public void setMetamodelContent(String projectId, byte[] ecore) {
        delegate.setMetamodelContent(projectId, ecore);
    }

    @Override
    public java.util.Optional<byte[]> metamodelContent(String projectId) {
        return delegate.metamodelContent(projectId);
    }

    @Override
    public String putCatalogMetamodel(String nsUri, byte[] ecore) {
        return delegate.putCatalogMetamodel(nsUri, ecore);
    }

    @Override
    public java.util.Optional<byte[]> catalogMetamodel(String nsUri) {
        return delegate.catalogMetamodel(nsUri);
    }

    @Override
    public java.util.Optional<String> catalogMetamodelHash(String nsUri) {
        return delegate.catalogMetamodelHash(nsUri);
    }

    @Override
    public java.util.Set<String> catalogNsUris() {
        return delegate.catalogNsUris();
    }

    @Override
    public int retainCatalogMetamodels(java.util.Set<String> referencedNsUris) {
        return delegate.retainCatalogMetamodels(referencedNsUris);
    }

    /**
     * The weight {@code cache} stores for a version: the size of its blob.
     *
     * <p>{@code IOException} from a sink that cannot fail is not a condition this method can be asked to have
     * an opinion about, so it becomes the unchecked wrapper the rest of this class already throws.
     */
    private long weigh(String projectId, Version version) {
        try {
            return weightCodec.sizeOf(projectId, version);
        } catch (java.io.IOException e) {
            throw new PersistenceException("weigh version for the cache", e);
        }
    }
}
