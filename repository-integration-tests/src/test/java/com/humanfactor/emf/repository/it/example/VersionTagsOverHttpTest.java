package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.history.HistoryEntry;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The M7 version-tags extension end-to-end over a real HTTP server: tag a version, see the tag on its history row
 * (both the wire {@link VersionSummary} and the client-kit {@link HistoryEntry} the history view consumes), move the
 * tag, list tags, remove a tag, and reject a tag on a non-existent version — the last deferred server/wire piece
 * from the RCP spec index.
 */
class VersionTagsOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final ModelElementId X = ModelElementId.fromString("x");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    /** Shares "P" and commits once, returning [root, head]. */
    private VersionId[] seedTwoVersions(RepositoryHttpClient client) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Thing"));
        VersionId root = client.share("P", project, LOG);
        VersionId head = client.commit("P", Branch.DEFAULT, root,
                new ChangePackage(List.of(new AttributeOperation(X, "name", null, "n1")), LOG), LOG, "alice").id();
        return new VersionId[] {root, head};
    }

    private VersionSummary row(RepositoryHttpClient client, VersionId id) {
        return client.history("P", Branch.DEFAULT).stream()
                .filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void aTagAppearsOnItsVersionRowAndInTheTagList() {
        RepositoryHttpClient a = login();
        VersionId[] v = seedTwoVersions(a);

        a.tag("P", v[0], "v1.0");

        assertEquals(Map.of("v1.0", v[0]), a.tags("P"), "the tag list maps the name to its version");
        VersionSummary tagged = row(a, v[0]);
        assertTrue(tagged.isTagged(), "the tagged version's row reports a tag");
        assertEquals(List.of("v1.0"), tagged.tags(), "the row carries the tag name");
        assertFalse(row(a, v[1]).isTagged(), "an untagged version has no tags");
    }

    @Test
    void tagsSurfaceOnTheClientKitHistoryEntry() {
        RepositoryHttpClient a = login();
        VersionId[] v = seedTwoVersions(a);
        a.tag("P", v[1], "latest");

        HistoryEntry head = new HttpHistoryGateway(a).history("P", Branch.DEFAULT).stream()
                .filter(e -> e.id().equals(v[1])).findFirst().orElseThrow();

        assertTrue(head.isTagged(), "the history view-model's entry reports the tag");
        assertEquals(List.of("latest"), head.tags());
    }

    @Test
    void retaggingMovesTheTag() {
        RepositoryHttpClient a = login();
        VersionId[] v = seedTwoVersions(a);
        a.tag("P", v[0], "release");

        a.tag("P", v[1], "release"); // move it

        assertEquals(Map.of("release", v[1]), a.tags("P"), "the tag now points at the new version");
        assertFalse(row(a, v[0]).isTagged(), "the old version no longer carries the moved tag");
        assertTrue(row(a, v[1]).isTagged());
    }

    @Test
    void removingATagReportsWhetherItExisted() {
        RepositoryHttpClient a = login();
        VersionId[] v = seedTwoVersions(a);
        a.tag("P", v[0], "v1.0");

        assertTrue(a.removeTag("P", "v1.0"), "removing an existing tag returns true");
        assertFalse(a.removeTag("P", "v1.0"), "removing a missing tag returns false");
        assertTrue(a.tags("P").isEmpty(), "no tags remain");
    }

    @Test
    void taggingANonExistentVersionIsRejected() {
        RepositoryHttpClient a = login();
        seedTwoVersions(a);
        assertThrows(RuntimeException.class, () -> a.tag("P", VersionId.of("does-not-exist"), "ghost"));
        assertTrue(a.tags("P").isEmpty(), "the rejected tag was not stored");
    }
}
