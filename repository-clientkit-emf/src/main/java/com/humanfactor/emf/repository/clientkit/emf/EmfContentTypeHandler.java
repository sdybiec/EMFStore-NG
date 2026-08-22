package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The EMF implementation of the metamodel-neutral {@link ContentTypeHandler} seam (ADR 0014, phase 2) — the reusable
 * core of what {@code WorkbenchMetamodelDistribution} does for Option&nbsp;B(i), lifted out of the RCP so a headless
 * consumer (ADR 0011) binds the same behaviour. For scheme {@value ContentType#SCHEME_EMF} the content-type's
 * {@link ContentType#identifier() identifier} is the metamodel nsURI; parameters are ignored here (Cambium's
 * version-aware handling is a separate scheme).
 *
 * <p>It resolves and produces metamodels through a {@link MetamodelRegistry} + {@link EmfMetamodels}, exactly as the
 * RCP binding does; the two share {@link EmfMetamodels#registerBundle} so registration can never drift. Persistence is
 * not the kit's concern, so it is injected as an {@code onRegistered} hook (the RCP passes its {@code .ecore} store;
 * a headless consumer may leave it a no-op).
 *
 * <p>Thread-safety follows {@link MetamodelRegistry}, whose accessors are synchronized.
 */
public final class EmfContentTypeHandler implements ContentTypeHandler {

    private final MetamodelRegistry registry;
    private final Consumer<byte[]> onRegistered;

    /** An EMF handler over {@code registry} with no persistence hook (in-memory for this session). */
    public EmfContentTypeHandler(MetamodelRegistry registry) {
        this(registry, bytes -> { });
    }

    /**
     * An EMF handler over {@code registry} that calls {@code onRegistered} with the {@code .ecore} bytes once, after a
     * {@link #register} that actually added at least one new metamodel (the RCP uses this to persist across restarts).
     */
    public EmfContentTypeHandler(MetamodelRegistry registry, Consumer<byte[]> onRegistered) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.onRegistered = Objects.requireNonNull(onRegistered, "onRegistered");
    }

    @Override
    public String scheme() {
        return ContentType.SCHEME_EMF;
    }

    @Override
    public boolean isResolvable(ContentType contentType) {
        return registry.isRegistered(contentType.identifier());
    }

    @Override
    public Optional<byte[]> backingArtifact(ContentType contentType) {
        return registry.resolve(contentType.identifier()).map(EmfMetamodels::toEcoreBundle);
    }

    @Override
    public String distributionKey(ContentType contentType) {
        return contentType.identifier(); // the nsURI — version-free, so the catalog dedups by metamodel identity
    }

    @Override
    public void register(ContentType contentType, byte[] artifact) {
        if (!EmfMetamodels.registerBundle(registry, artifact).isEmpty()) {
            onRegistered.accept(artifact); // only when something new was actually registered
        }
    }
}
