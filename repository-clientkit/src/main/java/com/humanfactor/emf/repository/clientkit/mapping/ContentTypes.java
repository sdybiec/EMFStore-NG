package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The registry of {@link ContentTypeHandler}s, keyed by {@link ContentType#scheme() scheme} (ADR 0014). A framework
 * layer {@link #bind binds} one handler per family at start-up (the same inversion of control
 * {@link MetamodelDistribution#bind} uses, so the neutral kit and the {@code ui} bundle need not depend on the EMF
 * layer that owns the metamodel registry); the share and checkout flows look a handler up with
 * {@link #handlerFor(ContentType)}.
 *
 * <p><b>Phase 1 (this class): dispatch only.</b> The flow helpers the ADR sketches — {@code ensureResolvable} at
 * checkout and {@code publish} at share, both over a {@code RepositoryGateway} — arrive in a later phase; today the
 * flows still call {@link MetamodelDistribution} directly, so binding a handler here changes no behaviour.
 */
public final class ContentTypes {

    private static final Map<String, ContentTypeHandler> HANDLERS = new ConcurrentHashMap<>();

    private ContentTypes() {
    }

    /** Binds (or replaces) the handler for its {@link ContentTypeHandler#scheme() scheme}; typically once at start-up. */
    public static void bind(ContentTypeHandler handler) {
        HANDLERS.put(handler.scheme(), handler);
    }

    /** Removes the handler bound for {@code scheme}, if any (chiefly for tests). */
    public static void unbind(String scheme) {
        HANDLERS.remove(scheme);
    }

    /** The handler for {@code contentType}'s scheme, or empty when no family layer has bound one. */
    public static Optional<ContentTypeHandler> handlerFor(ContentType contentType) {
        return Optional.ofNullable(HANDLERS.get(contentType.scheme()));
    }
}
