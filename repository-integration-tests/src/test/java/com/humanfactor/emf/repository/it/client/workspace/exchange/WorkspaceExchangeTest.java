package com.humanfactor.emf.repository.it.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.client.workspace.Workspace;
import com.humanfactor.emf.repository.client.workspace.WorkspaceCli;
import com.humanfactor.emf.repository.client.workspace.WorkspaceLocator;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.protocol.FormatVersion;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.exchange.BundledBlob;
import com.humanfactor.emf.repository.client.workspace.exchange.BundleCodec;
import com.humanfactor.emf.repository.client.workspace.exchange.BundleIntegrityException;
import com.humanfactor.emf.repository.client.workspace.exchange.ProjectEntry;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExport;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceExporter;
import com.humanfactor.emf.repository.client.workspace.exchange.WorkspaceImporter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** P6 (spec §9): the sealed, portable export bundle and the import trust boundary. */
class WorkspaceExchangeTest {

    private final Map<String, RepositoryService> servers = new HashMap<>();
    private final ConnectionProvider provider =
            (server, session) -> InProcessServerConnection.of(servers.get(server.id()));

    /** Seed a workspace with one committed project holding a Fiction/Grimm structure. */
    private void seed(Path root) {
        servers.putIfAbsent("s1", new RepositoryService(new InMemoryPersistenceProvider()));
        // try-with-resources, so the seeding session's pending-log handle does not outlive the seed. Unbound,
        // `new WorkspaceCli(WorkspaceSdk.open(...))` leaves nothing that CAN be closed.
        try (WorkspaceSdk sdk = WorkspaceSdk.open(root, provider)) {
        WorkspaceCli cli = new WorkspaceCli(sdk);
        cli.execute("remote add s1 host 8443 main");
        cli.execute("share s1 proj a");
        cli.execute("use a");
        cli.execute("mkdir Fiction");
        cli.execute("newmodel Fiction/Grimm");
        cli.execute("commit a init");
        }
    }

    private static byte[] bundleOf(Path root) {
        Workspace ws = WorkspaceLocator.atRoot(root).locate();
        return new BundleCodec().encode(new WorkspaceExporter().export(ws));
    }

    @Test void exportImportRoundTripReopensOffline(@TempDir Path root1, @TempDir Path root2) {
        seed(root1);
        new WorkspaceImporter().importInto(bundleOf(root1), root2, null);

        try (WorkspaceSdk sdk = WorkspaceSdk.open(root2, provider)) {
            WorkspaceCli restored = new WorkspaceCli(sdk);
            assertEquals("a -> proj @v1", restored.execute("projects"));
            assertEquals("using a", restored.execute("use a"));
            assertEquals("Grimm", restored.execute("ls Fiction"));
        }
    }

    @Test void exportIsDeterministic(@TempDir Path root) {
        seed(root);
        assertArrayEquals(bundleOf(root), bundleOf(root));
    }

    @Test void tamperedBundleFailsTheSeal(@TempDir Path root) {
        seed(root);
        byte[] bundle = bundleOf(root);
        bundle[bundle.length - 5] ^= 0x01;   // flip a byte in the sealed canonical payload
        assertThrows(BundleIntegrityException.class, () -> new BundleCodec().decode(bundle));
    }

    @Test void bundleCarriesNoSessionToken(@TempDir Path root) {
        seed(root);
        Workspace ws = WorkspaceLocator.atRoot(root).locate();
        ws.addSession(new UserSession(new ServerRef("s1"), "scott",
                new SessionId("SECRET-TOKEN"), Instant.parse("2026-01-01T00:00:00Z")));
        byte[] bundle = new BundleCodec().encode(new WorkspaceExporter().export(ws));
        assertFalse(new String(bundle, StandardCharsets.UTF_8).contains("SECRET-TOKEN"));
    }

    @Test void newerMajorFormatIsRefused(@TempDir Path root) {
        byte[] bundle = new BundleCodec().encode(
                WorkspaceExport.of(FormatVersion.of(2, 0), List.of(), List.of(), List.of()));
        assertThrows(UnsupportedOperationException.class,
                () -> new WorkspaceImporter().importInto(bundle, root, null));
    }

    @Test void reimportOfTheSameProjectIsIdempotent(@TempDir Path root1, @TempDir Path root2) {
        seed(root1);
        byte[] bundle = bundleOf(root1);
        new WorkspaceImporter().importInto(bundle, root2, null);
        Workspace second = new WorkspaceImporter().importInto(bundle, root2, null);
        assertEquals(1, second.projectSpaces().size());
    }

    @Test void malformedProjectIsRejectedBeforeAnyWrite(@TempDir Path root) {
        ProjectEntry bad = new ProjectEntry("proj", "a", "s1", null, null, new byte[0], new byte[0], null);
        byte[] bundle = new BundleCodec().encode(
                WorkspaceExport.of(WorkspaceExport.CURRENT, List.of(), List.of(bad), List.of()));
        assertThrows(BundleIntegrityException.class,
                () -> new WorkspaceImporter().importInto(bundle, root, null));
        assertFalse(Files.exists(root.resolve("projects").resolve("proj")), "nothing written on reject");
    }

    @Test void blobsAreDedupedByHash() {
        byte[] shared = "shared".getBytes(StandardCharsets.UTF_8);
        WorkspaceExport export = WorkspaceExport.of(WorkspaceExport.CURRENT, List.of(), List.of(),
                List.of(new BundledBlob("h1", shared), new BundledBlob("h1", shared)));
        long blobLines = export.canonical().lines().filter(l -> l.startsWith("BLOB")).count();
        assertEquals(1, blobLines);
    }
}
