package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ObjectOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P2 (spec §5.1, §13.2): the workspace registry round-trips and never persists a session token. */
class WorkspaceStoreTest {

    private static final Instant EXPIRES = Instant.parse("2026-01-01T00:00:00Z");

    @Test void registryRoundTrips(@TempDir Path root) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        Workspace ws = store.load();
        ws.addServer(new ServerInfo("prod", "vellum.corp", 8443, Protocol.HTTPS, "main"));
        ws.addHandle(new ProjectSpaceHandle("proj-1", "mine", new ServerRef("prod"),
                VersionId.of("v5"), root.resolve("projects/proj-1").toString()));
        ws.addSession(new UserSession(new ServerRef("prod"), "scott",
                new SessionId("SECRET-TOKEN-123"), EXPIRES));
        store.persist(ws);

        Workspace back = new FilesystemWorkspaceStore(root).load();

        assertEquals(1, back.servers().size());
        ServerInfo s = back.servers().get(0);
        assertEquals("prod", s.id());
        assertEquals("vellum.corp", s.host());
        assertEquals(8443, s.port());
        assertEquals(Protocol.HTTPS, s.protocol());
        assertEquals("main", s.repository());

        assertEquals(1, back.projectSpaces().size());
        ProjectSpaceHandle h = back.projectSpaces().get(0);
        assertEquals("proj-1", h.projectId());
        assertEquals("mine", h.localName());
        assertEquals("prod", h.origin().serverId());
        assertEquals(VersionId.of("v5"), h.baseVersion());
        assertEquals(root.resolve("projects/proj-1").toString(), h.stateKey());
    }

    @Test void sessionTokenIsNeverWritten(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        Workspace ws = store.load();
        ws.addSession(new UserSession(new ServerRef("prod"), "scott",
                new SessionId("SECRET-TOKEN-123"), EXPIRES));
        store.persist(ws);

        String onDisk = Files.readString(root.resolve("workspace.registry"));
        assertFalse(onDisk.contains("SECRET-TOKEN-123"), "session token leaked into the registry");

        UserSession loaded = new FilesystemWorkspaceStore(root).load().sessions().get(0);
        assertEquals("scott", loaded.username());
        assertEquals(EXPIRES, loaded.expiresAt());
        assertNull(loaded.session(), "loaded session must carry no token (re-login at sync)");
        assertFalse(loaded.isActive(EXPIRES.minusSeconds(1)), "a tokenless session is never active");
    }

    @Test void absentRegistryLoadsEmpty(@TempDir Path root) {
        Workspace ws = new FilesystemWorkspaceStore(root).load();
        assertTrue(ws.servers().isEmpty());
        assertTrue(ws.projectSpaces().isEmpty());
        assertTrue(ws.sessions().isEmpty());
    }

    @Test void snapshotRoundTripsThroughTheStreamingFormat(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        String slot = store.projectSlot("p1", "mine");
        Path dir = Path.of(slot);
        InMemoryProject project = sampleProject();

        store.writeSnapshot(slot, project);

        // The snapshot is the streaming project form, not Java serialization (no 0xACED handle-table stream).
        byte[] head = Files.readAllBytes(dir.resolve("state.snap"));
        assertFalse((head[0] & 0xFF) == 0xAC && (head[1] & 0xFF) == 0xED,
                "state.snap is the bounded-memory streaming form, not a Java-serialized graph");
        assertEquals(project, store.readSnapshot(slot).orElseThrow(), "the streaming snapshot round-trips");
    }

    @Test void aLegacyJavaSerializedSnapshotIsRejectedWithAnActionableMessage(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        String slot = store.projectSlot("p1", "mine");
        Path dir = Path.of(slot);
        Files.createDirectories(dir);

        // The pre-streaming format a prior version left on disk: a Java-serialized Snapshot. It is no longer read —
        // deserializing an arbitrary object graph is fragile and unsafe, and a workspace has nothing worth migrating.
        try (ObjectOutputStream out = new ObjectOutputStream(Files.newOutputStream(dir.resolve("state.snap")))) {
            out.writeObject(Snapshot.of(sampleProject()));
        }

        IllegalStateException rejected = assertThrows(IllegalStateException.class, () -> store.readSnapshot(slot));
        assertTrue(rejected.getMessage().contains("check it out again"),
                "a legacy snapshot is rejected with an actionable message rather than deserialized");
    }

    @Test void absentSnapshotReadsEmpty(@TempDir Path root) {
        assertTrue(new FilesystemWorkspaceStore(root).readSnapshot(root.resolve("projects/none").toString()).isEmpty());
    }

    private static InMemoryProject sampleProject() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("book"), "Book");
        book.setAttribute("title", "EMF");
        book.setAttribute("copies", 7);
        book.references("authors").add(ModelElementId.fromString("author"));
        project.addElement(book);
        project.addElement(ModelElement.create(ModelElementId.fromString("author"), "Author"));
        return project;
    }

    @Test void deleteProjectRemovesTheStateDirAndIsANoOpWhenAbsent(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        String slot = store.projectSlot("p1", "mine");
        Path dir = Path.of(slot);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("state.snap"), "x");
        assertTrue(Files.exists(dir));

        store.deleteProject(slot);
        assertFalse(Files.exists(dir), "the replica's state directory is deleted");

        store.deleteProject(root.resolve("projects/never-existed").toString()); // absent slot is a safe no-op
    }

    /**
     * A slot name is derived from a user-supplied local name, so it must be a name every platform will accept.
     *
     * <p>Each case below is legal as a Linux directory and refused or silently altered by Windows, which means each
     * is a defect that cannot be found where this is developed. They are asserted rather than trusted to a comment
     * for exactly that reason.
     */
    @Test void aLocalNameIsReducedToSomethingEveryPlatformAccepts() {
        assertEquals("my_project", FilesystemWorkspaceStore.safeName("my:project"), "a colon is a drive separator");
        assertEquals("a_b_c_d", FilesystemWorkspaceStore.safeName("a<b>c|d"), "redirection and pipe characters");
        assertEquals("draft", FilesystemWorkspaceStore.safeName("draft. "),
                "Windows strips a trailing dot or space, so the name would resolve to a different directory");
        assertEquals("CON_", FilesystemWorkspaceStore.safeName("CON"), "a reserved device name");
        assertEquals("con.txt_", FilesystemWorkspaceStore.safeName("con.txt"), "reserved with any extension too");
        assertEquals("project", FilesystemWorkspaceStore.safeName("..."), "a name that reduces to nothing still needs one");
        assertTrue(FilesystemWorkspaceStore.safeName("x".repeat(300)).length() <= 80, "bounded for MAX_PATH");
    }

    /** The allocation half: a name already in use gets its own slot rather than the one that is taken. */
    @Test void aSlotAlreadyOnDiskIsNotHandedOutTwice(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        String first = store.projectSlot("p1", "mine");
        Files.createDirectories(Path.of(first));

        assertEquals(root.resolve("projects/mine-2").toString(), store.projectSlot("p1", "mine"),
                "a replica renamed away from this name still owns its directory, so the next one gets a new slot");
    }
}
