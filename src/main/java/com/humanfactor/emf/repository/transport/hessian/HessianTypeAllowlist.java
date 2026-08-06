package com.humanfactor.emf.repository.transport.hessian;

import com.caucho.hessian.io.SerializerFactory;

/**
 * The deserialization type-allowlist guard for the Hessian transport (spec §14.1, §14.7).
 *
 * <p>Hessian, like Java serialization, will instantiate whatever class a stream names — the classic
 * deserialization-gadget attack surface. This guard puts Hessian's {@code ClassFactory} in
 * <em>whitelist</em> mode, so the decoder refuses to resolve <em>any</em> application class unless it
 * is explicitly allowed; an unlisted type degrades to a plain {@code java.util.HashMap} instead of
 * being constructed. The Hessian transport speaks a neutral wire — the operation taxonomy and the
 * repository types are carried as {@link WireCodec} maps/lists of strings, numbers and booleans (all
 * Hessian built-ins, which bypass class resolution) — so the strict default (no application types
 * allowed) round-trips every legitimate message while neutralizing a hostile one.
 *
 * <p>{@link #allow(String)} widens the list for a deployer who chooses to exchange concrete domain
 * objects; patterns follow Hessian's {@code ClassFactory} syntax (e.g. {@code
 * "com.humanfactor.emf.repository.*"}).
 */
public final class HessianTypeAllowlist {

    private final SerializerFactory factory;

    public HessianTypeAllowlist() {
        this.factory = new SerializerFactory();
        this.factory.getClassFactory().setWhitelist(true); // deny all application class resolution
    }

    /** The strict default: only Hessian built-ins (containers, strings, numbers) may deserialize. */
    public static HessianTypeAllowlist strict() {
        return new HessianTypeAllowlist();
    }

    /** Permits classes matching a Hessian {@code ClassFactory} pattern to be deserialized. */
    public HessianTypeAllowlist allow(String pattern) {
        factory.getClassFactory().allow(pattern);
        return this;
    }

    /** The configured Hessian serializer factory to hand to a {@code Hessian2Input}/{@code Output}. */
    public SerializerFactory serializerFactory() {
        return factory;
    }
}
