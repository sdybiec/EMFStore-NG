package com.humanfactor.emf.repository.web.proto;

import java.util.Objects;

/**
 * A detected conflict between a local and an incoming operation, at a {@link Severity}. The real
 * {@code conflict.Conflict} is a one-line {@code record}; this is its full Java-8 expansion — the clearest
 * measure of the record down-level's fixed per-type cost (accessors + canonical ctor + equals/hashCode/toString).
 */
public final class Conflict {

    private final Operation local;
    private final Operation incoming;
    private final Severity severity;

    public Conflict(Operation local, Operation incoming, Severity severity) {
        this.local = local;
        this.incoming = incoming;
        this.severity = severity;
    }

    public Operation local() {
        return local;
    }

    public Operation incoming() {
        return incoming;
    }

    public Severity severity() {
        return severity;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Conflict)) {
            return false;
        }
        Conflict other = (Conflict) o;
        return Objects.equals(local, other.local)
                && Objects.equals(incoming, other.incoming)
                && severity == other.severity;
    }

    @Override
    public int hashCode() {
        return Objects.hash(local, incoming, severity);
    }

    @Override
    public String toString() {
        return "Conflict[local=" + local + ", incoming=" + incoming + ", severity=" + severity + "]";
    }
}
