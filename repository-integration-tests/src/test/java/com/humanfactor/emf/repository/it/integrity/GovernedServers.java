package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.version.Version;

import org.eclipse.emf.ecore.EPackage;

/**
 * A server that <em>refuses</em> any commit whose resulting head breaks the project's metamodel, for the
 * randomized live-model harnesses.
 *
 * <p>Those harnesses already check head with {@link WellFormedness} after the fact. Running them against a
 * refusing server checks the other direction too, which is what step 1 of
 * {@code docs/design/metamodel-aware-merging.md} needs as evidence: that the server's structural rules
 * (one container, whole pairs, no dangling or repeated references, unique feature-map members) never refuse
 * a commit an honest client's merge produces. A refusal surfaces as a {@code ValidationException} from the
 * commit that the harness did not expect, and fails the run where it happened.
 */
public final class GovernedServers {

    private GovernedServers() {
    }

    /** Shares {@code seed} as {@code project} under {@code pkg}, with commits that break it refused. */
    public static RepositoryService rejecting(String project, Project seed, LogMessage log, EPackage pkg) {
        RepositoryService service = rejecting();
        share(service, project, seed, log, pkg);
        return service;
    }

    /** An empty refusing server, for a harness that needs the version {@link #share} returns. */
    public static RepositoryService rejecting() {
        return new RepositoryService(new InMemoryPersistenceProvider())
                .withConformanceFactory(new EcoreConformance())
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
    }

    /** Shares {@code seed} under {@code pkg} on {@code service} and uploads the metamodel it is held to. */
    public static Version share(RepositoryService service, String project, Project seed, LogMessage log,
                                EPackage pkg) {
        Version v0 = service.share(project, seed, log, pkg.getNsURI());
        service.uploadMetamodel(project, EmfMetamodels.toEcoreBundle(pkg));
        return v0;
    }
}
