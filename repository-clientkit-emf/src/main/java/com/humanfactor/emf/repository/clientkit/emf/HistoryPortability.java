package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * The headless core of the Export/Import History flows (B(iii); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.7; ADR 0011 phase 2, §4.3): assembles a
 * <b>self-contained</b> {@link PortableHistoryBundle} on export and, on import, <b>registers</b> a bundled metamodel
 * into a {@link MetamodelManager} before the history reaches the server. Everything that touches the session, the
 * bundle format, and the metamodel registry lives here; a caller owns only the file/dialog interaction, so the whole
 * wiring is exercised without a native {@code FileDialog}. The server stays metamodel-agnostic — the wrapping and
 * registration happen entirely here, around its {@code exportHistory}/{@code importHistory}.
 *
 * <p>Promoted out of the RCP {@code com.vellum.workbench.emf.HistoryPortability}: the workbench keeps thin
 * export/import handlers that unpack their view session and metamodel manager and delegate here.
 */
public final class HistoryPortability {

    private HistoryPortability() {
    }

    /** The outcome of an import: the nsURIs newly registered from the bundle (empty for a plain, metamodel-less file). */
    public record Imported(Set<String> registeredMetamodels) {
    }

    /**
     * The bytes to write for a history export of {@code projectId}: the server's history <b>bundled with</b> the
     * project's {@code .ecore} metamodel when {@code metamodels} can resolve it (a {@link PortableHistoryBundle}), or
     * the plain server history when it cannot (the target must then already have the metamodel).
     */
    public static byte[] exportBytes(ServerSession connection, RepositoryGateway repositories,
                                     RepositoryHttpClient client, MetamodelManager metamodels, String projectId) {
        SessionId sessionId = connection.session().orElseThrow().session();
        byte[] history = repositories.exportHistory(sessionId, projectId);
        Map<String, byte[]> bundled = metamodelsFor(client, metamodels, projectId);
        return bundled.isEmpty() ? history : PortableHistoryBundle.pack(history, bundled);
    }

    /** Whether {@code fileBytes} carries its metamodel (a portable bundle) rather than being a plain history. */
    public static boolean isSelfContained(byte[] fileBytes) {
        return PortableHistoryBundle.isPortable(fileBytes);
    }

    /**
     * Imports {@code fileBytes} onto {@code connection}'s server as {@code projectId}. When the file is a
     * {@link PortableHistoryBundle}, its metamodels are registered into {@code metamodels} (and persisted,
     * best-effort) <b>first</b>, so the imported project is openable even where the metamodel was absent; then the
     * (unwrapped) history is sent to the metamodel-agnostic server.
     */
    public static Imported importBytes(ServerSession connection, RepositoryGateway repositories,
                                       MetamodelManager metamodels, String projectId, byte[] fileBytes) {
        byte[] history = fileBytes;
        Set<String> registered = Set.of();
        if (PortableHistoryBundle.isPortable(fileBytes)) {
            PortableHistoryBundle.Contents contents = PortableHistoryBundle.unpack(fileBytes);
            registered = EmfMetamodels.registerInto(metamodels.registry(), contents.metamodels());
            persist(metamodels, contents.metamodels(), registered);
            history = contents.history();
        }
        SessionId sessionId = connection.session().orElseThrow().session();
        repositories.importHistory(sessionId, projectId, history);
        return new Imported(registered);
    }

    /** The project's metamodel as {@code .ecore} blobs (by nsURI), or empty when it cannot be resolved. */
    private static Map<String, byte[]> metamodelsFor(RepositoryHttpClient client, MetamodelManager metamodels,
                                                     String projectId) {
        try {
            String nsUri = client.metamodelOf(projectId);
            if (nsUri == null || nsUri.isBlank()) {
                return Map.of();
            }
            return metamodels.registry().resolve(nsUri).map(EmfMetamodels::toEcore).orElse(Map.of());
        } catch (RuntimeException unavailable) {
            return Map.of(); // fall back to a metamodel-less (id-only) export
        }
    }

    /** Persists the newly registered metamodels so they survive a restart (best-effort). */
    private static void persist(MetamodelManager metamodels, Map<String, byte[]> bundled, Set<String> registered) {
        for (String nsUri : registered) {
            try {
                Path ecore = Files.createTempFile("vellum-metamodel", ".ecore");
                Files.write(ecore, bundled.get(nsUri));
                metamodels.store().register(ecore);
                Files.deleteIfExists(ecore);
            } catch (Exception ignored) {
                // registered in-memory this session; persistence is best-effort
            }
        }
    }
}
