package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.PortableHistoryBundle;
import com.humanfactor.emf.repository.security.SessionId;
import com.vellum.workbench.ui.session.RepositorySession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * The non-UI core of the Export/Import History handlers (B(iii); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.7): assembles a <b>self-contained</b>
 * {@link PortableHistoryBundle} on export and, on import, <b>registers</b> a bundled metamodel into the workbench
 * before the history reaches the server. The handlers own only the file/dialog interaction; this owns everything that
 * touches the session, the bundle format, and the {@link WorkbenchMetamodels workbench metamodel registry}, so the
 * whole wiring is exercised end-to-end without driving a native {@code FileDialog}. The server stays
 * metamodel-agnostic: the wrapping and registration happen entirely here, around its {@code exportHistory}/
 * {@code importHistory}.
 */
public final class HistoryPortability {

    private HistoryPortability() {
    }

    /** The outcome of an import: the nsURIs newly registered from the bundle (empty for a plain, metamodel-less file). */
    public record Imported(Set<String> registeredMetamodels) {
    }

    /**
     * The bytes to write for a history export of {@code projectId}: the server's history <b>bundled with</b> the
     * project's {@code .ecore} metamodel when the workbench can resolve it (a {@link PortableHistoryBundle}), or the
     * plain server history when it cannot (the target must then already have the metamodel).
     */
    public static byte[] exportBytes(RepositorySession session, String projectId) {
        SessionId sessionId = session.connection().session().orElseThrow().session();
        byte[] history = session.repositories().exportHistory(sessionId, projectId);
        Map<String, byte[]> metamodels = metamodelsFor(session, projectId);
        return metamodels.isEmpty() ? history : PortableHistoryBundle.pack(history, metamodels);
    }

    /** Whether {@code fileBytes} carries its metamodel (a portable bundle) rather than being a plain history. */
    public static boolean isSelfContained(byte[] fileBytes) {
        return PortableHistoryBundle.isPortable(fileBytes);
    }

    /**
     * Imports {@code fileBytes} onto {@code session}'s server as {@code projectId}. When the file is a
     * {@link PortableHistoryBundle}, its metamodels are registered into the workbench (and persisted, best-effort)
     * <b>first</b>, so the imported project is openable even if the workbench lacked the metamodel; then the (unwrapped)
     * history is sent to the metamodel-agnostic server.
     */
    public static Imported importBytes(RepositorySession session, String projectId, byte[] fileBytes) {
        byte[] history = fileBytes;
        Set<String> registered = Set.of();
        if (PortableHistoryBundle.isPortable(fileBytes)) {
            PortableHistoryBundle.Contents contents = PortableHistoryBundle.unpack(fileBytes);
            registered = EmfMetamodels.registerInto(WorkbenchMetamodels.registry(), contents.metamodels());
            persist(contents.metamodels(), registered);
            history = contents.history();
        }
        SessionId sessionId = session.connection().session().orElseThrow().session();
        session.repositories().importHistory(sessionId, projectId, history);
        return new Imported(registered);
    }

    /** The project's metamodel as {@code .ecore} blobs (by nsURI), or empty when the workbench cannot resolve it. */
    private static Map<String, byte[]> metamodelsFor(RepositorySession session, String projectId) {
        try {
            String nsUri = session.client().metamodelOf(projectId);
            if (nsUri == null || nsUri.isBlank()) {
                return Map.of();
            }
            return WorkbenchMetamodels.registry().resolve(nsUri).map(EmfMetamodels::toEcore).orElse(Map.of());
        } catch (RuntimeException unavailable) {
            return Map.of(); // fall back to a metamodel-less (id-only) export
        }
    }

    /** Persists the newly registered metamodels so they survive a restart (best-effort). */
    private static void persist(Map<String, byte[]> metamodels, Set<String> registered) {
        for (String nsUri : registered) {
            try {
                Path ecore = Files.createTempFile("vellum-metamodel", ".ecore");
                Files.write(ecore, metamodels.get(nsUri));
                WorkbenchMetamodels.store().register(ecore);
                Files.deleteIfExists(ecore);
            } catch (Exception ignored) {
                // registered in-memory this session; persistence is best-effort
            }
        }
    }
}
