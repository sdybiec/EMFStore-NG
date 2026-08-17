package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.net.TrustStoreManager;
import java.nio.file.Path;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * The workbench-wide {@link TrustStoreManager} (P6 certificate management; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.6): the persisted truststore of pinned/self-signed server
 * certificates, backing the Certificates preference page and consulted by {@link RepositoryConnector} on every TLS
 * connect. Stored under the bundle's state location (per-workspace, survives restarts); a home-directory fallback
 * keeps it usable headless.
 */
public final class VellumTrustStore {

    private static volatile TrustStoreManager instance;

    private VellumTrustStore() {
    }

    /** The shared truststore manager, created on first use over the persisted store file. */
    public static synchronized TrustStoreManager get() {
        if (instance == null) {
            instance = new TrustStoreManager(location());
        }
        return instance;
    }

    private static Path location() {
        try {
            Bundle bundle = FrameworkUtil.getBundle(VellumTrustStore.class);
            if (bundle != null && Platform.isRunning()) {
                return Platform.getStateLocation(bundle).append("truststore.p12").toFile().toPath();
            }
        } catch (RuntimeException notRunning) {
            // fall through to the home-directory location
        }
        return Path.of(System.getProperty("user.home", "."), ".vellum", "truststore.p12");
    }
}
