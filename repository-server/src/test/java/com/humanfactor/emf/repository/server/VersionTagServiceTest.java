package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The version-tag store/service contract (spec §6.3): bind, move, remove, list, and the version-exists guard. */
class VersionTagServiceTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId X = ModelElementId.fromString("x");

    private RepositoryService service;
    private VersionId root;
    private VersionId head;

    @BeforeEach
    void seed() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Thing"));
        root = service.share("P", project, LOG).id();
        head = service.commit("P", Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(X, "name", null, "n1")), LOG), LOG).id();
    }

    @Test
    void bindsAndListsATag() {
        service.tag("P", root, "v1.0");
        assertEquals(Map.of("v1.0", root), service.tags("P"));
    }

    @Test
    void reTaggingMovesTheName() {
        service.tag("P", root, "release");
        service.tag("P", head, "release");
        assertEquals(Map.of("release", head), service.tags("P"), "a name resolves to its latest version");
    }

    @Test
    void removeReportsWhetherTheTagExisted() {
        service.tag("P", root, "v1.0");
        assertTrue(service.removeTag("P", "v1.0"));
        assertFalse(service.removeTag("P", "v1.0"));
        assertTrue(service.tags("P").isEmpty());
    }

    @Test
    void aTagMustPointAtARealVersion() {
        assertThrows(IllegalArgumentException.class, () -> service.tag("P", VersionId.of("nope"), "ghost"));
        assertThrows(IllegalArgumentException.class, () -> service.tag("P", root, "  "));
        assertTrue(service.tags("P").isEmpty(), "rejected tags are not stored");
    }

    @Test
    void tagsArePerProject() {
        InMemoryProject other = new InMemoryProject();
        other.addElement(ModelElement.create(X, "Thing"));
        Version q0 = service.share("Q", other, LOG);
        service.tag("P", root, "shared-name");
        service.tag("Q", q0.id(), "shared-name");

        assertEquals(Map.of("shared-name", root), service.tags("P"));
        assertEquals(Map.of("shared-name", q0.id()), service.tags("Q"), "same name, different project, no collision");
    }
}
