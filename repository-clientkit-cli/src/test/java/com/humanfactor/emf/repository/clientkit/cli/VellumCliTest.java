package com.humanfactor.emf.repository.clientkit.cli;

import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the {@link VellumCli} — a non-RCP consumer of the offline client-kit (ADR 0004) — through a full session
 * against a real HTTP server: login, list repositories, checkout, attach a file, commit (which uploads the blob),
 * and read history. Proves the kit's view-models, seams, and HTTP bindings compose into a working client with only
 * text presentation on top and no embedded server.
 */
class VellumCliTest {

    private static final LogMessage SHARE = new LogMessage("alice", Instant.ofEpochSecond(1_000), "share");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withBlobStore(new InMemoryBlobStore()).start();
        baseUri = URI.create("http://localhost:" + server.port());

        RepositoryHttpClient seed = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        seed.login("alice", "pw");
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("w"), "Widget"));
        seed.share("Widgets", project, SHARE);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private VellumCli cli(Path workspace) {
        return new VellumCli(baseUri, HttpClient::newHttpClient, workspace);
    }

    @Test
    void drivesAFullOfflineClientSessionThroughTheKit(@TempDir Path workspace) {
        VellumCli cli = cli(workspace);

        assertTrue(cli.execute("login alice pw").contains("logged in as alice"));
        assertTrue(cli.execute("repos").contains("Widgets"), "the shared project is listed");
        assertTrue(cli.execute("checkout Widgets").contains("checked out Widgets"));
        assertTrue(cli.execute("status").contains("0 pending change(s)"), "clean after checkout");

        assertTrue(cli.execute("attach / notes.txt hello from the cli").contains("notes.txt"));
        String status = cli.execute("status");
        assertTrue(status.contains("1 blob(s) awaiting upload"), status);
        assertTrue(!status.contains("0 pending change(s)"), "the File node is a pending change: " + status);

        String commit = cli.execute("commit added notes");
        assertTrue(commit.contains("committed Widgets"), commit);
        assertTrue(commit.contains("1 blob(s) uploaded"), commit);

        assertTrue(cli.execute("history").contains("added notes"), "the commit shows in history");
        assertTrue(cli.execute("status").contains("0 blob(s) awaiting upload"), "clean again after commit");
    }

    @Test
    void guardsCommandsThatNeedLoginOrACheckout(@TempDir Path workspace) {
        VellumCli cli = cli(workspace);

        assertTrue(cli.execute("repos").contains("not logged in"));
        assertTrue(cli.execute("status").contains("not logged in"));

        cli.execute("login alice pw");
        assertTrue(cli.execute("status").contains("no project checked out"));
        assertTrue(cli.execute("commit whatever").contains("no project checked out"));
    }

    @Test
    void reportsUnknownCommandsAndHelp(@TempDir Path workspace) {
        VellumCli cli = cli(workspace);
        assertTrue(cli.execute("help").contains("commit"));
        assertTrue(cli.execute("frobnicate the widget").contains("unknown command: frobnicate"));
        assertTrue(cli.execute("").isEmpty(), "blank line is a no-op");
    }
}
