package com.humanfactor.emf.repository.governance;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * A <b>WORM</b> (write-once-read-many) audit log with a retention floor (production-readiness PROD-16). Records
 * are append-only and <b>tamper-evident</b>: each carries the SHA-256 hash of the running chain, so any edit,
 * reorder, or deletion of an interior record is detectable by {@link #verifyIntegrity}. Records cannot be
 * removed before their retention period elapses, and never while under legal hold — the compliance guarantee
 * that an audit trail is complete and unaltered for as long as it must be kept.
 *
 * <p>This is the audit-trail counterpart to the append-only version history: you can add and read, but not
 * quietly rewrite the past.
 */
public final class WormAuditLog implements AuditLog {

    /** A sealed audit record: the event, its position, and the chain hash proving its place. */
    public record Sealed(AuditEvent event, long sequence, String chainHash) {
    }

    private static final String GENESIS = "0".repeat(64);

    private final List<Sealed> records = new ArrayList<>();
    private final long retentionMillis;
    private final LegalHoldRegistry legalHold;         // nullable — no hold protection
    private final Function<AuditEvent, String> holdKey; // maps an event to its hold key (e.g. its target)

    public WormAuditLog(long retentionMillis) {
        this(retentionMillis, null, e -> null);
    }

    /**
     * @param retentionMillis how long a record must be kept before it may be purged
     * @param legalHold       the shared hold registry (a held record is never purged); may be null
     * @param holdKey         extracts a record's hold key (a tenant/project id) for the legal-hold check
     */
    public WormAuditLog(long retentionMillis, LegalHoldRegistry legalHold, Function<AuditEvent, String> holdKey) {
        this.retentionMillis = Math.max(0, retentionMillis);
        this.legalHold = legalHold;
        this.holdKey = holdKey;
    }

    @Override
    public synchronized void record(AuditEvent event) {
        String prev = records.isEmpty() ? GENESIS : records.get(records.size() - 1).chainHash();
        long seq = records.size();
        String hash = hash(prev, seq, event);
        records.add(new Sealed(event, seq, hash));
    }

    @Override
    public synchronized List<AuditEvent> events() {
        List<AuditEvent> out = new ArrayList<>(records.size());
        for (Sealed s : records) {
            out.add(s.event());
        }
        return out;
    }

    /** The sealed records, with their chain hashes (for export/inspection). */
    public synchronized List<Sealed> sealed() {
        return new ArrayList<>(records);
    }

    /**
     * Recomputes the hash chain and returns {@code true} iff it is intact — no record was altered, reordered,
     * or removed from the interior. A single flipped byte anywhere breaks every subsequent hash.
     */
    public synchronized boolean verifyIntegrity() {
        return verifyChain(records);
    }

    /**
     * Verifies an arbitrary sealed chain (e.g. one read back from durable storage or shipped to a SIEM): the
     * sequences must be contiguous from 0 and every chain hash must recompute. Any altered, reordered, or
     * removed interior record breaks it. Static so a persisted/exported chain can be checked without the
     * originating log.
     */
    public static boolean verifyChain(List<Sealed> chain) {
        String prev = GENESIS;
        for (int i = 0; i < chain.size(); i++) {
            Sealed s = chain.get(i);
            if (s.sequence() != i) {
                return false;
            }
            String expected = hash(prev, i, s.event());
            if (!expected.equals(s.chainHash())) {
                return false;
            }
            prev = s.chainHash();
        }
        return true;
    }

    /**
     * Purges records whose retention has elapsed by {@code now} — but <b>never</b> one under legal hold — and
     * re-seals the survivors into a fresh chain. Returns the number purged. A held or not-yet-expired record is
     * kept, so the WORM/retention/legal-hold guarantees hold together.
     */
    public synchronized int purgeExpired(long now) {
        List<Sealed> survivors = new ArrayList<>();
        int purged = 0;
        for (Sealed s : records) {
            boolean expired = now - s.event().timestamp() >= retentionMillis;
            boolean held = legalHold != null && legalHold.isHeld(holdKey.apply(s.event()));
            if (expired && !held) {
                purged++;
            } else {
                survivors.add(s);
            }
        }
        // Re-seal the survivors so the chain stays valid and contiguous after a compliant purge.
        records.clear();
        String prev = GENESIS;
        for (int i = 0; i < survivors.size(); i++) {
            AuditEvent e = survivors.get(i).event();
            String hash = hash(prev, i, e);
            records.add(new Sealed(e, i, hash));
            prev = hash;
        }
        return purged;
    }

    private static String hash(String prevHash, long seq, AuditEvent e) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String payload = prevHash + "|" + seq + "|" + e.actor() + "|" + e.timestamp() + "|"
                    + e.action() + "|" + e.target() + "|" + e.detail() + "|" + e.traceId();
            byte[] digest = md.digest(payload.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
