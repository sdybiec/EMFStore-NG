package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformanceRegistry;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Opt-in server-side conformance at the trust boundary (ADR 0013 step 4): a commit whose resulting state violates the
 * project's schema is rejected with no version appended, so even a buggy or malicious client cannot append a
 * non-conformant version. Enforcement is per project — a project with no registered validator is unaffected — and the
 * server stays metamodel-agnostic (it holds a {@link ConformanceRegistry}, and this test supplies a plain
 * {@link ModelValidator}, standing in for any binding's validator).
 */
class ConformanceTrustBoundaryTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    /** Objects when x.name == "bad" in the resulting state — a stand-in for any schema check. */
    private static final ModelValidator REJECTS_BAD = project -> {
        ModelElement x = project.element(X);
        if (x != null && "bad".equals(x.getAttribute("name"))) {
            return List.of(Violation.feature("test", X.value(), "name", "name must not be 'bad'"));
        }
        return List.of();
    };

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement x = ModelElement.create(X, "Thing");
        x.setAttribute("name", "orig");
        p.addElement(x);
        return p;
    }

    private static ChangePackage setName(String name) {
        AbstractOperation op = new AttributeOperation(X, "name", "orig", name);
        return new ChangePackage(List.of(op), LOG);
    }

    /** A registry governing only project "p". */
    private static ConformanceRegistry governs(String projectId) {
        return id -> projectId.equals(id) ? Optional.of(REJECTS_BAD) : Optional.empty();
    }

    @Test
    void aNonConformantCommitIsRejectedAndNoVersionIsAppended() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p"));
        Version v0 = svc.share("p", seed(), LOG);

        assertThrows(ValidationException.class,
                () -> svc.commit("p", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner"));

        assertEquals(v0.id(), svc.headOf("p", Branch.DEFAULT), "the rejected commit left the head untouched");
    }

    @Test
    void aConformantCommitToaGovernedProjectSucceeds() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p"));
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("ok"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT), "the conformant commit advanced the head");
    }

    @Test
    void anUngovernedProjectIsUnaffected() {
        // The registry governs "p" only; project "q" is not schema-governed, so the same violating change commits.
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()).withConformance(governs("p"));
        Version v0 = svc.share("q", seed(), LOG);

        Version v1 = svc.commit("q", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("q", Branch.DEFAULT), "an ungoverned project accepts the change");
    }

    @Test
    void withNoRegistryTheServerStaysAgnostic() {
        RepositoryService svc = new RepositoryService(new InMemoryPersistenceProvider()); // default EMPTY
        Version v0 = svc.share("p", seed(), LOG);

        Version v1 = svc.commit("p", Branch.DEFAULT, v0.id(), setName("bad"), LOG, "owner");

        assertEquals(v1.id(), svc.headOf("p", Branch.DEFAULT), "no registry => no schema enforcement");
    }
}
