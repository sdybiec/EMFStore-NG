package com.vellum.workbench.emf;

import com.vellum.workbench.ui.session.RepositorySession;
import java.util.Set;

/**
 * The workbench Export/Import History adapter (B(iii); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.7): a thin binding over the headless kit
 * {@link com.humanfactor.emf.repository.clientkit.emf.HistoryPortability} primitive. Unpacks the view
 * {@link RepositorySession} into the transport pieces the primitive needs and supplies the workbench
 * {@link WorkbenchMetamodels#manager() metamodel manager}; the export handlers own only the file/dialog interaction.
 */
public final class HistoryPortability {

    private HistoryPortability() {
    }

    /** The outcome of an import: the nsURIs newly registered from the bundle (empty for a plain, metamodel-less file). */
    public record Imported(Set<String> registeredMetamodels) {
    }

    /**
     * The bytes to write for a history export of {@code projectId}: the server's history bundled with the project's
     * {@code .ecore} metamodel when the workbench can resolve it, or the plain server history when it cannot.
     */
    public static byte[] exportBytes(RepositorySession session, String projectId) {
        return com.humanfactor.emf.repository.clientkit.emf.HistoryPortability.exportBytes(
                session.connection(), session.repositories(), session.client(),
                WorkbenchMetamodels.manager(), projectId);
    }

    /** Whether {@code fileBytes} carries its metamodel (a portable bundle) rather than being a plain history. */
    public static boolean isSelfContained(byte[] fileBytes) {
        return com.humanfactor.emf.repository.clientkit.emf.HistoryPortability.isSelfContained(fileBytes);
    }

    /**
     * Imports {@code fileBytes} onto {@code session}'s server as {@code projectId}, registering any bundled metamodel
     * into the workbench first (best-effort persisted), then sending the unwrapped history to the server.
     */
    public static Imported importBytes(RepositorySession session, String projectId, byte[] fileBytes) {
        return new Imported(com.humanfactor.emf.repository.clientkit.emf.HistoryPortability.importBytes(
                session.connection(), session.repositories(), WorkbenchMetamodels.manager(), projectId, fileBytes)
                .registeredMetamodels());
    }
}
