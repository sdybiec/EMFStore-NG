package com.humanfactor.emf.repository.governance;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The single authority for legal holds (production-readiness PROD-16). A hold on a key — a tenant id or a
 * project id — <b>overrides</b> both history retention (a held project is never pruned) and tenant deletion (a
 * held tenant is never crypto-shredded), and protects the corresponding audit records from purge. Sharing one
 * registry across the retention executor, the tenant lifecycle, and the WORM audit log makes "on legal hold"
 * mean the same thing everywhere.
 */
public final class LegalHoldRegistry {

    private final Set<String> held = ConcurrentHashMap.newKeySet();

    /** Places a legal hold on {@code key} (a tenant or project id). */
    public void place(String key) {
        held.add(key);
    }

    /** Releases the hold, re-enabling retention/deletion for {@code key}. */
    public void release(String key) {
        held.remove(key);
    }

    public boolean isHeld(String key) {
        return held.contains(key);
    }

    public Set<String> held() {
        return Set.copyOf(held);
    }
}
