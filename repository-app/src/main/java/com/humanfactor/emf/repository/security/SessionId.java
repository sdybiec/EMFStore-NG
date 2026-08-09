package com.humanfactor.emf.repository.security;

import java.util.UUID;

/** Opaque session identifier carried on every guarded service call (spec §10). */
public record SessionId(String value) {

    public static SessionId create() {
        return new SessionId(UUID.randomUUID().toString());
    }

    @Override
    public String toString() {
        return value;
    }
}
