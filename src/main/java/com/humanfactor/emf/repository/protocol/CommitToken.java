package com.humanfactor.emf.repository.protocol;

import java.util.UUID;

/**
 * Client-generated idempotency token for a commit (spec §14.3). A retried commit carries
 * the same token; the server de-duplicates it, giving exactly-once semantics under
 * network loss.
 */
public record CommitToken(String value) {

    public static CommitToken create() {
        return new CommitToken(UUID.randomUUID().toString());
    }
}
