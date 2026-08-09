package com.humanfactor.emf.repository.security.server;

import java.security.PublicKey;

/**
 * The JWKS lookup seam (spec §10): resolves a JOSE {@code kid} to the public key that verifies a token's
 * signature. This is the one network-touching operation
 * {@link JwtBearerAuthenticationStrategy} needs, factored out so the strategy's token policy (segment parsing,
 * signature check, {@code iss}/{@code aud}/{@code exp} validation, principal extraction) stays unit-testable
 * without a live identity provider. The production binding is {@link HttpJwkSource} (fetches and caches the
 * IdP's JWKS over HTTPS); tests supply a locally-generated key.
 */
@FunctionalInterface
public interface JwkSource {

    /**
     * The verification key published for {@code kid}, or {@code null} if the key set has no such key (an unknown
     * or rotated-away key id). A token whose {@code kid} resolves to {@code null} is rejected as unauthenticated.
     *
     * @param kid the {@code kid} from the JWT header ({@code ""} when the header carries none)
     * @throws IllegalStateException if the key set cannot be retrieved — an infrastructure failure, distinct from
     *         a simply-unknown key id
     */
    PublicKey findKey(String kid);
}
