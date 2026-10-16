package com.humanfactor.emf.repository.it.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricValidator;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Incremental server-side conformance (ADR 0013): once a governed project's base has been proven conformant (the first
 * governed commit validates fully), subsequent commits validate only the change's affected closure — yet still reject
 * both a local violation and a cross-element one (a delete that dangles an untouched referrer), so the trust boundary is
 * exactly as strong as full validation while doing work proportional to the change.
 */
class RubricServerIncrementalConformanceTest {

    private static final ModelElementId B1 = ModelElementId.fromString("b1");
    private static final ModelElementId W1 = ModelElementId.fromString("w1");
    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "commit");

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "classes": {
                "Book": { "features": {
                  "title":  { "attr": "string", "required": true },
                  "author": { "ref": "Writer", "required": true } } },
                "Writer": { "features": { "name": { "attr": "string" } } } } }""");

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement w = ModelElement.create(W1, "Writer");
        w.setAttribute("name", "Ada");
        ModelElement b = ModelElement.create(B1, "Book");
        b.setAttribute("title", "Engines");
        b.references("author").add(W1);
        p.addElement(w);
        p.addElement(b);
        return p;
    }

    private static ChangePackage rename(String from, String to) {
        return new ChangePackage(List.of(new AttributeOperation(B1, "title", from, to)), LOG);
    }

    private static RepositoryService governed() {
        return new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(projectId -> "lib".equals(projectId)
                        ? Optional.of(RubricValidator.of(RUBRIC)) : Optional.empty())
                // REJECT, declared rather than inherited: FLAG is the default since ADR 0019. The
                // incremental contract this exercises is the same under either posture -- what differs is
                // whether a violation refuses the commit or is recorded against it.
                .withConformancePolicy(ConformancePolicy.REJECT_EVERY_WRITER);
    }

    /** Share, then a first conformant commit that validates fully and establishes the conformant baseline (→ v1). */
    private static VersionId shareAndBaseline(RepositoryService svc) {
        Version v0 = svc.share("lib", seed(), LOG, RUBRIC.id());
        Version v1 = svc.commit("lib", Branch.DEFAULT, v0.id(), rename("Engines", "Motors"), LOG, "owner");
        assertEquals(v1.id(), svc.headOf("lib", Branch.DEFAULT), "the baseline commit advanced the head");
        return v1.id();
    }

    @Test
    void anIncrementalCommitRejectsALocalViolationAndAdmitsAConformantChange() {
        RepositoryService svc = governed();
        VersionId v1 = shareAndBaseline(svc);

        // v1 is now proven conformant, so this commit validates incrementally. Clearing the required title is a local
        // violation on the one changed element — caught by the incremental check.
        ChangePackage clearTitle = new ChangePackage(List.of(new AttributeOperation(B1, "title", "Motors", null)), LOG);
        assertThrows(ValidationException.class, () -> svc.commit("lib", Branch.DEFAULT, v1, clearTitle, LOG, "owner"));
        assertEquals(v1, svc.headOf("lib", Branch.DEFAULT), "the non-conformant incremental commit was rejected");

        Version v2 = svc.commit("lib", Branch.DEFAULT, v1, rename("Motors", "Turbines"), LOG, "owner");
        assertEquals(v2.id(), svc.headOf("lib", Branch.DEFAULT), "a conformant incremental commit advances the head");
    }

    @Test
    void anIncrementalCommitRejectsACrossElementViolationFromDeletingAReferencedTarget() {
        RepositoryService svc = governed();
        VersionId v1 = shareAndBaseline(svc);

        // Deleting the Writer w1 dangles b1.author — a violation on b1, which this change does not otherwise touch. The
        // incremental validator's referrer scan for the deleted id must still catch it (the trust boundary holds).
        ModelElement w1Copy = seed().element(W1).deepCopy();
        ChangePackage deleteWriter = new ChangePackage(List.of((AbstractOperation) new CreateDeleteOperation(w1Copy, true)), LOG);

        assertThrows(ValidationException.class, () -> svc.commit("lib", Branch.DEFAULT, v1, deleteWriter, LOG, "owner"));
        assertEquals(v1, svc.headOf("lib", Branch.DEFAULT), "deleting a referenced target was rejected incrementally");
    }
}
