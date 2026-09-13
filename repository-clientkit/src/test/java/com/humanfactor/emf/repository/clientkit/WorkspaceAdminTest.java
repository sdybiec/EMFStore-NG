package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.client.workspace.WorkspaceStore;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of the unifying {@link WorkspaceAdmin} (ADR 0016 FO-0) — that it composes the workspace registry,
 * usage accounting, forget/reset, and the optional connectivity/policy collaborators behind one object.
 */
class WorkspaceAdminTest {

    private static ProjectSpaceHandle local(String name) {
        return new ProjectSpaceHandle("id-" + name, name, null, VersionId.of("v0"), "/state/" + name);
    }

    private static ServerInfo server(String id) {
        return new ServerInfo(id, "localhost", 8443, Protocol.HTTPS, "repo");
    }

    private static WorkspaceView loaded(FakeStore store) {
        WorkspaceView model = new WorkspaceView(new WorkspaceLocator(store));
        model.restore();
        return model;
    }

    @Test
    void listsProjectsAndReportsUsageWithNoBlobCacheWired() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Notes"));
        WorkspaceAdmin admin = new WorkspaceAdmin(loaded(store));

        assertEquals(2, admin.list().size());
        WorkspaceStorageReport report = admin.usage();
        assertEquals(2, report.projectCount());
        assertEquals(0L, report.blobCacheBytes()); // no BlobService wired
        assertEquals(0, report.totalPendingOperations());
    }

    @Test
    void hasUnsyncedWorkIsFalseForAFreshlyOpenedProject() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        WorkspaceAdmin admin = new WorkspaceAdmin(loaded(store));
        assertFalse(admin.hasUnsyncedWork("Drafts"));
        assertFalse(admin.hasAnyUnsyncedWork());
    }

    @Test
    void revertOpensAndDiscardsWithoutThrowingOnACleanProject() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        WorkspaceAdmin admin = new WorkspaceAdmin(loaded(store));
        admin.revert("Drafts"); // clean → no-op, must not throw
        assertFalse(admin.hasUnsyncedWork("Drafts"));
    }

    @Test
    void forgetDropsOneProjectAndForgetAllEmptiesTheWorkspace() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Notes"));
        WorkspaceAdmin admin = new WorkspaceAdmin(loaded(store));

        admin.forget("Drafts");
        assertEquals(1, admin.list().size());
        admin.forgetAll();
        assertTrue(admin.list().isEmpty());
    }

    @Test
    void resetForgetsEveryProjectAndClearsServers() {
        FakeStore store = new FakeStore();
        store.workspace.addServer(server("srv"));
        store.workspace.addHandle(local("Drafts"));
        WorkspaceView model = loaded(store);
        WorkspaceAdmin admin = new WorkspaceAdmin(model);

        admin.reset();
        assertTrue(admin.list().isEmpty());
        assertTrue(model.servers().isEmpty());
    }

    @Test
    void exposesTheWiredCollaboratorsAndNoOpsWithoutThem() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        ConnectivityMonitor connectivity = new ConnectivityMonitor(() -> true);
        WorkspaceAdmin admin = new WorkspaceAdmin(loaded(store), null, null, null, connectivity);

        assertTrue(admin.connectivity().isPresent());
        assertTrue(admin.conflictPolicy().isEmpty()); // none wired
        // no BlobService / ServerSession wired → these are safe no-ops
        admin.clearCaches();
        admin.signOut();
    }

    /** A minimal in-memory {@link WorkspaceStore}: a stable registry, lazily-materialized spaces, open counting. */
    private static final class FakeStore implements WorkspaceStore {

        final Workspace workspace = new Workspace("test-ws", this);
        final Map<String, ProjectSpace> spaces = new HashMap<>();
        int openCount;

        @Override
        public Workspace load() {
            return workspace;
        }

        @Override
        public void persist(Workspace workspace) {
            // in-memory: the live registry is authoritative
        }

        @Override
        public void writeSnapshot(String stateKey, Project baseState) {
        }

        @Override
        public Optional<Project> readSnapshot(String stateKey) {
            return Optional.empty();
        }

        @Override
        public ProjectSpace open(ProjectSpaceHandle handle) {
            openCount++;
            return spaces.computeIfAbsent(handle.localName(),
                    n -> new ProjectSpace(handle.projectId(), new InMemoryProject(), handle.baseVersion()));
        }

        @Override
        public String projectSlot(String projectId, String localName) {
            return "/state/" + localName;   // per replica, not per project — see WorkspaceStore's class note
        }

        @Override
        public void deleteProject(String stateKey) {
        }
    }
}
