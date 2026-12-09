package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.Workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * The import trust boundary (offline-client spec §9.6): neutral decode → seal verify → format gate →
 * bounded structural validation → reconstitute. Nothing is written until every check passes, so a
 * bad bundle never yields a live project space.
 */
public final class WorkspaceImporter {

    public Workspace importInto(byte[] bundle, Path root, byte[] expectedDigest) {
        return importInto(bundle, root, expectedDigest, OnImportConflict.FAIL);
    }

    public Workspace importInto(byte[] bundle, Path root, byte[] expectedDigest, OnImportConflict onConflict) {
        WorkspaceExport export = new BundleCodec().decode(bundle);          // neutral parse + seal check

        if (expectedDigest != null
                && !export.verify(new String(expectedDigest, StandardCharsets.UTF_8))) {
            throw new BundleIntegrityException("bundle digest does not match the expected digest");
        }
        if (export.formatVersion().major() > WorkspaceExport.CURRENT.major()) {
            throw new UnsupportedOperationException(
                    "bundle format " + export.formatVersion() + " is newer than " + WorkspaceExport.CURRENT);
        }
        // bounded structural validation — reject before touching the store (offline-client spec §9.6)
        for (ProjectEntry e : export.projects()) {
            if (e.projectId() == null || e.projectId().isBlank()
                    || e.localName() == null || e.localName().isBlank()
                    || e.state() == null || e.state().length == 0) {
                throw new BundleIntegrityException("malformed project entry: " + e.projectId());
            }
        }

        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(root);
        Workspace workspace = store.load();
        for (ServerInfo server : export.servers()) {
            if (workspace.servers().stream().noneMatch(s -> s.id().equals(server.id()))) {
                workspace.addServer(server);
            }
        }
        for (ProjectEntry e : export.projects()) {
            String localName = resolveName(workspace, e, onConflict);
            if (localName == null) continue;   // SKIP
            // An upsert of a local name that already exists must land in the slot that replica already owns;
            // minting a fresh one would write the imported files beside the live ones and orphan the originals.
            String slot = workspace.handle(localName).map(ProjectSpaceHandle::stateKey)
                    .orElseGet(() -> store.projectSlot(e.projectId(), localName));
            writeProjectFiles(Path.of(slot), e); // host-only bundle I/O: the FS store's slot key is a directory path
            workspace.addHandle(new ProjectSpaceHandle(e.projectId(), localName,
                    new ServerRef(e.originServerId()), e.baseVersion(), slot));
        }
        store.persist(workspace);
        return workspace;
    }

    private static String resolveName(Workspace workspace, ProjectEntry e, OnImportConflict onConflict) {
        Optional<ProjectSpaceHandle> existing = workspace.handle(e.localName());
        if (existing.isEmpty() || existing.get().projectId().equals(e.projectId())) {
            return e.localName();   // free, or re-import of the same project → idempotent upsert
        }
        return switch (onConflict) {
            case FAIL -> throw new BundleIntegrityException(
                    "local name '" + e.localName() + "' already maps to a different project");
            case SKIP -> null;
            case RENAME -> e.localName() + "-imported";
        };
    }

    private static void writeProjectFiles(Path dir, ProjectEntry e) {
        try {
            Files.createDirectories(dir);
            // The bundle carries a whole base; a journal or stage already in this slot belongs to another one.
            Files.deleteIfExists(dir.resolve("state.journal"));
            Files.deleteIfExists(dir.resolve("state.snap.staged"));
            Files.write(dir.resolve("state.snap"), e.state());
            Files.write(dir.resolve("pending.log"), e.pending() == null ? new byte[0] : e.pending());
            Files.write(dir.resolve("header"), List.of(
                    e.projectId(),
                    e.baseVersion() == null ? "" : e.baseVersion().value(),
                    e.commitToken() == null ? "" : e.commitToken().value()), StandardCharsets.UTF_8);
        } catch (IOException io) {
            throw new UncheckedIOException("cannot write imported project " + e.projectId(), io);
        }
    }
}
