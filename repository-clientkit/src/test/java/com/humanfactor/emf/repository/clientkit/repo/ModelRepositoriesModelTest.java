package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.client.workspace.WorkspaceStore;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of {@link ModelRepositoriesModel} (drill-down {@code vellum-rcp-share-checkout.md} §7):
 * login-gated listing, cross-referencing locally checked-out projects, branch lookup, and delete-then-refresh —
 * all over a fake {@link RepositoryGateway} and an in-memory {@link WorkspaceModel}.
 */
class ModelRepositoriesModelTest {

    private static final ServerInfo SERVER = new ServerInfo("srv", "localhost", 8443, Protocol.HTTPS, "repo");
    private static final Credentials CREDS = new Credentials("alice", "pw");
    private static final SessionAuthenticator OK = creds -> SessionId.create();

    private static WorkspaceModel workspaceWithLocal(String... projectIds) {
        FakeStore store = new FakeStore();
        for (String id : projectIds) {
            store.workspace.addHandle(new ProjectSpaceHandle(id, "local-" + id, new ServerRef("srv"),
                    VersionId.of("v1"), Path.of("/state/" + id)));
        }
        WorkspaceModel model = new WorkspaceModel(new WorkspaceLocator(store));
        model.restore();
        return model;
    }

    private static ServerConnection loggedIn() {
        ServerConnection connection = new ServerConnection(SERVER);
        connection.login(CREDS, OK);
        return connection;
    }

    @Test
    void refreshRequiresLogin() {
        ModelRepositoriesModel model = new ModelRepositoriesModel(
                new ServerConnection(SERVER), new FakeGateway(), new WorkspaceModel(new WorkspaceLocator(new FakeStore())));
        assertThrows(IllegalStateException.class, model::refresh);
    }

    @Test
    void refreshProceedsWhenTheLocalSessionLeaseHasElapsed() {
        // After a period of inactivity the client-side UserSession lease elapses, but the connection is still present
        // (not logged out) and the transport re-authenticates the server session on demand. The model must list
        // rather than throw "not logged in" — the bug seen when reopening the Model Repositories view after idling.
        ServerConnection idled = new ServerConnection(SERVER);
        idled.login(CREDS, OK, Duration.ofMinutes(30), Instant.EPOCH); // lease expired long ago (present, inactive)
        assertFalse(idled.isLoggedIn(), "the local session lease has elapsed");

        FakeGateway gateway = new FakeGateway();
        gateway.projects.add(new RemoteProject("shared-1", VersionId.of("v5")));
        ModelRepositoriesModel model = new ModelRepositoriesModel(idled, gateway, workspaceWithLocal("shared-1"));

        model.refresh(); // must not throw

        assertEquals(1, model.entries().size(), "the listing proceeded despite the elapsed local lease");
        assertTrue(entry(model, "shared-1").checkedOutLocally());
    }

    @Test
    void refreshListsAndMarksCheckedOut() {
        FakeGateway gateway = new FakeGateway();
        gateway.projects.add(new RemoteProject("shared-1", VersionId.of("v5")));
        gateway.projects.add(new RemoteProject("remote-2", VersionId.of("v2")));
        WorkspaceModel workspace = workspaceWithLocal("shared-1");

        ModelRepositoriesModel model = new ModelRepositoriesModel(loggedIn(), gateway, workspace);
        int[] fired = {0};
        model.addChangeListener(() -> fired[0]++);

        model.refresh();

        assertEquals(2, model.entries().size());
        RemoteProjectEntry shared = entry(model, "shared-1");
        RemoteProjectEntry remote = entry(model, "remote-2");
        assertTrue(shared.checkedOutLocally());
        assertEquals("local-shared-1", shared.local().orElseThrow().localName());
        assertFalse(remote.checkedOutLocally());
        assertEquals(1, fired[0]);
    }

    @Test
    void branchesDelegatesToGateway() {
        FakeGateway gateway = new FakeGateway();
        gateway.branches.addAll(List.of("trunk", "feature"));
        ModelRepositoriesModel model = new ModelRepositoriesModel(
                loggedIn(), gateway, new WorkspaceModel(new WorkspaceLocator(new FakeStore())));
        assertEquals(List.of("trunk", "feature"), model.branches("anything"));
    }

    @Test
    void deleteProjectCallsGatewayAndRefreshes() {
        FakeGateway gateway = new FakeGateway();
        gateway.projects.add(new RemoteProject("shared-1", VersionId.of("v5")));
        gateway.projects.add(new RemoteProject("remote-2", VersionId.of("v2")));
        ModelRepositoriesModel model = new ModelRepositoriesModel(
                loggedIn(), gateway, new WorkspaceModel(new WorkspaceLocator(new FakeStore())));
        model.refresh();

        model.deleteProject("remote-2", "remote-2");

        assertEquals("remote-2", gateway.deletedId);
        assertEquals("remote-2", gateway.deletedConfirmation);
        assertEquals(1, model.entries().size(), "re-listed after delete");
        assertEquals("shared-1", model.entries().get(0).projectId());
    }

    private static RemoteProjectEntry entry(ModelRepositoriesModel model, String projectId) {
        return model.entries().stream().filter(e -> e.projectId().equals(projectId)).findFirst().orElseThrow();
    }

    /** A mutable in-memory {@link RepositoryGateway}. */
    private static final class FakeGateway implements RepositoryGateway {
        final List<RemoteProject> projects = new ArrayList<>();
        final List<String> branches = new ArrayList<>();
        String deletedId;
        String deletedConfirmation;

        @Override
        public List<RemoteProject> listProjects(SessionId session) {
            return List.copyOf(projects);
        }

        @Override
        public List<String> branches(SessionId session, String projectId) {
            return List.copyOf(branches);
        }

        @Override
        public void deleteProject(SessionId session, String projectId, String confirmation) {
            this.deletedId = projectId;
            this.deletedConfirmation = confirmation;
            projects.removeIf(p -> p.projectId().equals(projectId));
        }
    }

    /** Minimal in-memory {@link WorkspaceStore} for building a WorkspaceModel. */
    private static final class FakeStore implements WorkspaceStore {
        final Workspace workspace = new Workspace("test-ws", this);

        @Override public Workspace load() { return workspace; }
        @Override public void persist(Workspace workspace) { }
        @Override public void writeSnapshot(Path stateDir, Project baseState) { }
        @Override public Optional<Project> readSnapshot(Path stateDir) { return Optional.empty(); }
        @Override public ProjectSpace open(ProjectSpaceHandle handle) {
            return new ProjectSpace(handle.projectId(), new InMemoryProject(), handle.baseVersion());
        }
        @Override public Path projectDir(String projectId) { return Path.of("/state", projectId); }
    }
}
