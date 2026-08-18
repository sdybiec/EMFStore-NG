package com.humanfactor.emf.repository.clientkit.emf;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A headless owner of a workbench-independent {@link MetamodelRegistry} plus its cross-session {@link MetamodelStore}
 * (ADR 0011 phase 2, §4.3). The registry is the single home a reflective/EMF consumer resolves metamodels through
 * (generated metamodels resolve via its global-registry fallback for free; dynamic {@code .ecore} metamodels become
 * resolvable once registered); the store is a directory into which each registered {@code .ecore} is copied so it
 * survives the original file moving and reloads on the next launch.
 *
 * <p>Promoted out of the RCP so a non-UI EMF consumer manages metamodels the same way the workbench does. The
 * <em>store directory</em> is the one pluggable seam — the workbench passes its OSGi plugin state location; a headless
 * embedder passes any writable directory. The underlying {@link MetamodelRegistry}/{@link MetamodelStore} were already
 * SWT/Eclipse-free; this only lifts the singleton-and-state-location wiring off them.
 */
public final class MetamodelManager {

    private final MetamodelRegistry registry = new MetamodelRegistry();
    private final Path storeDir;
    private MetamodelStore store; // lazily materialized on first store() call

    /** Builds a manager whose cross-session store lives under {@code storeDir} (created on first use). */
    public MetamodelManager(Path storeDir) {
        this.storeDir = Objects.requireNonNull(storeDir, "storeDir");
    }

    /** The registry the reflective editor resolves metamodels through and the Register action loads into. */
    public MetamodelRegistry registry() {
        return registry;
    }

    /**
     * The cross-session store of user-registered {@code .ecore} metamodels: a directory into which
     * {@link MetamodelStore#register} copies each registered metamodel, so it survives the original file moving or
     * being deleted. Materialized lazily and cached.
     */
    public synchronized MetamodelStore store() {
        if (store == null) {
            store = new MetamodelStore(storeDir);
        }
        return store;
    }
}
