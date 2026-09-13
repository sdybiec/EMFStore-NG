package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.client.workspace.WorkspaceStore;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of the SWT-free {@link WorkspaceView} (drill-down {@code vellum-rcp-scaffolding-and-shell.md}
 * §11): restore/persist over a fake {@link WorkspaceStore}, lazy-once open, derived state, and change events.
 */
class WorkspaceViewTest {

    private static ProjectSpaceHandle local(String name) {
        return new ProjectSpaceHandle("id-" + name, name, null, VersionId.of("v0"), "/state/" + name);
    }

    private static ProjectSpaceHandle checkedOut(String name, String serverId) {
        return new ProjectSpaceHandle("id-" + name, name, new ServerRef(serverId),
                VersionId.of("v1"), "/state/" + name);
    }

    private static ServerInfo server(String id) {
        return new ServerInfo(id, "localhost", 8443, Protocol.HTTPS, "repo");
    }

    private static WorkspaceView modelOver(FakeStore store) {
        return new WorkspaceView(new WorkspaceLocator(store));
    }

    @Test
    void restoreLoadsRegistryAndDerivesStateAndFiresLoaded() {
        FakeStore store = new FakeStore();
        store.workspace.addServer(server("srv"));
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(checkedOut("Clients", "srv"));
        WorkspaceView model = modelOver(store);

        List<WorkspaceEvent> events = new ArrayList<>();
        model.addListener(events::add);
        model.restore();

        assertEquals(2, model.projects().size());
        assertEquals(1, model.servers().size());
        assertEquals(ProjectState.LOCAL, model.project("Drafts").orElseThrow().state());
        assertEquals(ProjectState.CHECKED_OUT, model.project("Clients").orElseThrow().state());
        assertEquals(1, events.size());
        assertEquals(WorkspaceEvent.Kind.LOADED, events.get(0).kind());
    }

    @Test
    void openIsLazyCachedAndFiresExactlyOnce() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(checkedOut("Clients", "srv"));
        WorkspaceView model = modelOver(store);
        model.restore();
        ProjectSpaceView node = model.project("Clients").orElseThrow();

        List<WorkspaceEvent> opened = new ArrayList<>();
        model.addListener(e -> {
            if (e.kind() == WorkspaceEvent.Kind.PROJECT_OPENED) {
                opened.add(e);
            }
        });

        assertFalse(node.isOpen());
        assertEquals(0, store.openCount);

        model.open(node);
        ProjectSpace first = node.open();
        model.open(node); // idempotent

        assertTrue(node.isOpen());
        assertEquals(1, store.openCount, "store opened exactly once");
        assertSame(first, node.open(), "cached project space");
        assertEquals(1, opened.size(), "PROJECT_OPENED fired once");
    }

    @Test
    void dirtyTracksPendingOperations() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(checkedOut("Clients", "srv"));
        WorkspaceView model = modelOver(store);
        model.restore();
        ProjectSpaceView node = model.project("Clients").orElseThrow();

        assertFalse(node.hasUncommittedChanges(), "closed project reports clean");
        node.directory().createFolder("", "Fiction"); // a recorded structure edit
        assertTrue(node.hasUncommittedChanges(), "pending op → dirty");
    }

    @Test
    void addProjectUpsertsAndFiresAdded() {
        FakeStore store = new FakeStore();
        WorkspaceView model = modelOver(store);
        model.restore();

        List<WorkspaceEvent> added = new ArrayList<>();
        model.addListener(e -> {
            if (e.kind() == WorkspaceEvent.Kind.PROJECT_ADDED) {
                added.add(e);
            }
        });

        ProjectSpaceView node = model.addProject(local("Sandbox"), ProjectState.LOCAL);
        assertEquals(1, model.projects().size());
        assertEquals("Sandbox", node.localName());
        assertEquals(1, added.size());
    }

    @Test
    void setStateTransitionsAndFires() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        WorkspaceView model = modelOver(store);
        model.restore();
        ProjectSpaceView node = model.project("Drafts").orElseThrow();

        List<WorkspaceEvent> changed = new ArrayList<>();
        model.addListener(e -> {
            if (e.kind() == WorkspaceEvent.Kind.PROJECT_STATE_CHANGED) {
                changed.add(e);
            }
        });

        model.setState(node, ProjectState.SHARED);
        assertEquals(ProjectState.SHARED, node.state());
        assertEquals(1, changed.size());
    }

    @Test
    void persistDelegatesToStore() {
        FakeStore store = new FakeStore();
        WorkspaceView model = modelOver(store);
        model.restore();
        model.persist();
        assertSame(store.workspace, store.persisted, "the loaded registry is what gets flushed");
    }

    @Test
    void removeDropsTheNodeRegistryHandleAndDurableStateAndFiresRemoved() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Clients"));
        WorkspaceView model = modelOver(store);
        model.restore();
        List<WorkspaceEvent> events = new ArrayList<>();
        model.addListener(events::add);

        ProjectSpaceView drafts = model.project("Drafts").orElseThrow();
        model.remove(drafts);

        assertTrue(model.project("Drafts").isEmpty(), "the node is gone from the model");
        assertEquals(1, model.projects().size());
        assertTrue(store.workspace.handle("Drafts").isEmpty(), "the registry handle is dropped");
        assertEquals("/state/Drafts", store.deletedSlot, "the replica's durable state is deleted by slot");
        assertSame(store.workspace, store.persisted, "the registry drop is flushed");
        assertEquals(WorkspaceEvent.Kind.PROJECT_REMOVED, events.get(events.size() - 1).kind());
        assertEquals(drafts, events.get(events.size() - 1).project());

        // Survives a reload: a fresh model over the same store no longer lists it.
        WorkspaceView reopened = modelOver(store);
        reopened.restore();
        assertTrue(reopened.project("Drafts").isEmpty(), "removal persists across a restart");
        assertTrue(reopened.project("Clients").isPresent(), "siblings are untouched");
    }

    @Test
    void removeClosesAnOpenProjectSpaceBeforeDeletingItsState() {
        // Regression: removing a project must release its open durable pending-log handle first, otherwise the
        // file stays locked (on Windows), the best-effort delete leaves a leftover pending.log, and re-creating a
        // project in the same directory later fails with "cannot enable durability at <dir>".
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        WorkspaceView model = modelOver(store);
        model.restore();
        ProjectSpaceView drafts = model.project("Drafts").orElseThrow();
        model.open(drafts);
        assertTrue(drafts.isOpen(), "materialized before removal");

        model.remove(drafts);

        assertFalse(drafts.isOpen(), "the durable pending-log handle is released before the delete");
        assertEquals("/state/Drafts", store.deletedSlot, "and the durable state is then deleted");
    }

    @Test
    void renameChangesTheLocalNameKeepsServerIdentityAndFiresRenamed() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Clients"));
        WorkspaceView model = modelOver(store);
        model.restore();
        List<WorkspaceEvent> events = new ArrayList<>();
        model.addListener(events::add);

        ProjectSpaceView drafts = model.project("Drafts").orElseThrow();
        ProjectSpaceView renamed = model.rename(drafts, "Sketches");

        assertEquals("Sketches", renamed.localName());
        assertEquals(drafts.projectId(), renamed.projectId(), "the server identity (projectId) is unchanged");
        assertTrue(model.project("Drafts").isEmpty(), "the old name no longer resolves");
        assertTrue(model.project("Sketches").isPresent(), "the new name resolves");
        assertTrue(store.workspace.handle("Sketches").isPresent(), "the registry handle is renamed");
        assertTrue(store.workspace.handle("Drafts").isEmpty());
        assertSame(store.workspace, store.persisted, "the rename is flushed");
        assertEquals(WorkspaceEvent.Kind.PROJECT_RENAMED, events.get(events.size() - 1).kind());

        assertThrows(IllegalArgumentException.class, () -> model.rename(renamed, "Clients"),
                "a name already in use is rejected");

        WorkspaceView reopened = modelOver(store);
        reopened.restore();
        assertTrue(reopened.project("Sketches").isPresent(), "the rename persists across a restart");
    }

    @Test
    void accessorsAreEmptyBeforeRestoreAndPersistRequiresRestore() {
        WorkspaceView model = modelOver(new FakeStore());
        assertTrue(model.projects().isEmpty());
        assertTrue(model.servers().isEmpty());
        assertFalse(model.isLoaded());
        assertThrows(IllegalStateException.class, model::persist);
    }

    @Test
    void usageReportsEachProjectAsAPeekWithoutOpening() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Notes"));
        WorkspaceView model = modelOver(store);
        model.restore();

        List<WorkspaceUsage> usage = model.usage();
        assertEquals(List.of("Drafts", "Notes"), usage.stream().map(WorkspaceUsage::localName).toList());
        assertFalse(usage.get(0).open()); // a peek — closed projects are not materialized
        assertEquals(0, usage.get(0).pendingOperations());
        assertEquals(0, store.openCount); // usage() opened nothing
    }

    @Test
    void forgetAllRemovesEveryProject() {
        FakeStore store = new FakeStore();
        store.workspace.addHandle(local("Drafts"));
        store.workspace.addHandle(local("Notes"));
        WorkspaceView model = modelOver(store);
        model.restore();

        model.forgetAll();
        assertTrue(model.projects().isEmpty());
    }

    @Test
    void resetForgetsProjectsAndClearsServers() {
        FakeStore store = new FakeStore();
        store.workspace.addServer(server("srv"));
        store.workspace.addHandle(local("Drafts"));
        WorkspaceView model = modelOver(store);
        model.restore();

        model.reset();
        assertTrue(model.projects().isEmpty());
        assertTrue(model.servers().isEmpty());
    }

    /** In-memory {@link WorkspaceStore}: a stable registry, lazily-materialized project spaces, open counting. */
    private static final class FakeStore implements WorkspaceStore {

        final Workspace workspace;
        final Map<String, ProjectSpace> spaces = new HashMap<>();
        Workspace persisted;
        int openCount;
        String deletedSlot;

        FakeStore() {
            this.workspace = new Workspace("test-ws", this);
        }

        @Override
        public Workspace load() {
            return workspace;
        }

        @Override
        public void persist(Workspace workspace) {
            this.persisted = workspace;
        }

        @Override
        public void writeSnapshot(String stateKey, Project baseState) {
            // no-op for the registry-level tests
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
        // Keyed on the LOCAL NAME, as the filesystem store is. A double that keys on the project id would hand
        // two replicas of one project the same slot, which is the defect this seam was changed to make impossible
        // — and a double is exactly where such a defect gets to keep living.
        public String projectSlot(String projectId, String localName) {
            return "/state/" + localName;
        }

        @Override
        public void deleteProject(String stateKey) {
            this.deletedSlot = stateKey;
        }
    }
}
