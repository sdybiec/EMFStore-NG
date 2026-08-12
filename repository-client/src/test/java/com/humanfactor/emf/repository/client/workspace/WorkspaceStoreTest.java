package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P2 (spec §5.1, §13.2): the workspace registry round-trips and never persists a session token. */
class WorkspaceStoreTest {

    private static final Instant EXPIRES = Instant.parse("2026-01-01T00:00:00Z");

    @Test void registryRoundTrips(@TempDir Path root) {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        Workspace ws = store.load();
        ws.addServer(new ServerInfo("prod", "vellum.corp", 8443, Protocol.HTTPS, "main"));
        ws.addHandle(new ProjectSpaceHandle("proj-1", "mine", new ServerRef("prod"),
                VersionId.of("v5"), root.resolve("projects/proj-1")));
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
        assertEquals(root.resolve("projects/proj-1"), h.stateDir());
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

    @Test void deleteProjectRemovesTheStateDirAndIsANoOpWhenAbsent(@TempDir Path root) throws Exception {
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        Path dir = store.projectDir("p1");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("state.snap"), "x");
        assertTrue(Files.exists(dir));

        store.deleteProject("p1");
        assertFalse(Files.exists(dir), "the project's state directory is deleted");

        store.deleteProject("never-existed"); // best-effort: absent project is a safe no-op
    }
}
