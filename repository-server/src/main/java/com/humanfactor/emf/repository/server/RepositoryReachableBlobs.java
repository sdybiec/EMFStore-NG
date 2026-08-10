package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.blob.ReachableBlobs;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The production {@link ReachableBlobs}: computes the blob keep-set from a live {@link RepositoryService} by
 * materializing every retained version of every project on every branch and unioning the File-node blob hashes
 * ({@link FileNodes#reachableBlobHashes(Iterable)}). Each version is resolved once even when it appears on more
 * than one branch's history. Because the union spans all versions — not just the branch heads — a blob referenced
 * only by history is kept, so a {@link com.humanfactor.emf.repository.blob.BlobGarbageCollector} driven by this walk
 * never collects an attachment a historical checkout still needs.
 */
public final class RepositoryReachableBlobs implements ReachableBlobs {

    private final RepositoryService service;

    public RepositoryReachableBlobs(RepositoryService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @Override
    public Set<BlobRef> reachable() {
        Set<VersionId> seen = new LinkedHashSet<>();
        List<Project> states = new ArrayList<>();
        for (String projectId : service.projects()) {
            for (Branch branch : service.getBranches(projectId)) {
                for (Version version : service.getHistory(projectId, branch.name())) {
                    if (seen.add(version.id())) {
                        states.add(service.resolve(projectId, version.id()));
                    }
                }
            }
        }
        Set<BlobRef> refs = new LinkedHashSet<>();
        for (String hash : FileNodes.reachableBlobHashes(states)) {
            refs.add(new BlobRef(hash));
        }
        return refs;
    }
}
