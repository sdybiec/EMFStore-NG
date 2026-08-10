package com.humanfactor.emf.repository.merge;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * A portable, tamper-evident export of a merge audit trail (spec §9, §14.5): the ordered
 * {@link MergeAuditEvent}s, their deterministic {@code canonical} serialization, and a {@code digest} over
 * that canonical form. The digest is the seal — a third party who receives the export (and the digest out of
 * band) can recompute it and detect any alteration to an event: a changed outcome, a flipped conflict choice,
 * a dropped record. Unlike the crypto-signed {@code CustodyBundle}, this is an integrity checksum rather than
 * an attributable signature — enough to make an audit trail portable and self-verifying.
 */
public record MergeAuditExport(List<MergeAuditEvent> events, String algorithm, String digest, String canonical)
        implements Serializable {
    private static final long serialVersionUID = 1L;

    public MergeAuditExport {
        events = List.copyOf(events);
    }

    /** Exports {@code events} with a SHA-256 digest. */
    public static MergeAuditExport of(List<MergeAuditEvent> events) {
        return of(events, "SHA-256");
    }

    /** Exports {@code events}, sealing the canonical form with the named {@link MessageDigest} algorithm. */
    public static MergeAuditExport of(List<MergeAuditEvent> events, String algorithm) {
        String canonical = canonicalize(events);
        return new MergeAuditExport(events, algorithm, digest(canonical, algorithm), canonical);
    }

    /**
     * Consolidates several audit trails into one — merging merge-audit logs (spec §14.5). The parts'
     * events are unioned (exact-duplicate events, e.g. from overlapping exports, collapse to one), ordered
     * by timestamp (stable — equal timestamps keep the parts' given order), and re-sealed with SHA-256. Each
     * part's own seal is checked for self-consistency first; a corrupted part is rejected with
     * {@link MergeAuditIntegrityException}. This is how a consolidation store folds many clients' trails into
     * one authoritative, time-ordered history.
     */
    public static MergeAuditExport merge(MergeAuditExport... parts) {
        return merge(Arrays.asList(parts));
    }

    /** As {@link #merge(MergeAuditExport...)}, from a list. */
    public static MergeAuditExport merge(List<MergeAuditExport> parts) {
        return merge(parts, "SHA-256");
    }

    /** As {@link #merge(List)}, sealing the consolidated trail with the named digest algorithm. */
    public static MergeAuditExport merge(List<MergeAuditExport> parts, String algorithm) {
        LinkedHashSet<MergeAuditEvent> union = new LinkedHashSet<>();
        for (MergeAuditExport part : parts) {
            if (!part.isIntact()) {
                throw new MergeAuditIntegrityException("merge audit export failed its integrity seal");
            }
            union.addAll(part.events());
        }
        List<MergeAuditEvent> ordered = new ArrayList<>(union);
        ordered.sort(Comparator.comparingLong(MergeAuditEvent::timestamp)); // stable: ties keep union order
        return of(ordered, algorithm);
    }

    /** Recomputes the digest over the events' canonical form and compares it to {@code expectedDigest}. */
    public boolean verify(String expectedDigest) {
        return digest(canonicalize(events), algorithm).equals(expectedDigest);
    }

    /** Self-consistency: the stored {@code canonical} and {@code digest} match a recomputation from the events. */
    public boolean isIntact() {
        String recomputed = canonicalize(events);
        return recomputed.equals(canonical) && digest(recomputed, algorithm).equals(digest);
    }

    // ---- canonical form --------------------------------------------------------

    private static final char US = '\u001f'; // unit separator between an event's fields
    private static final char RS = '\u001e'; // record separator between events

    /** A deterministic, separator-delimited rendering of every event — the bytes the digest seals. */
    private static String canonicalize(List<MergeAuditEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < events.size(); i++) {
            if (i > 0) {
                sb.append(RS);
            }
            MergeAuditEvent e = events.get(i);
            sb.append(e.outcome()).append(US)
                    .append(e.timestamp()).append(US)
                    .append(e.fromVersion()).append(US)
                    .append(e.toVersion()).append(US)
                    .append(conflicts(e.conflicts())).append(US)
                    .append(String.join(",", e.rewritten()));
        }
        return sb.toString();
    }

    private static String conflicts(List<MergeAuditEvent.ConflictRecord> conflicts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < conflicts.size(); i++) {
            if (i > 0) {
                sb.append('+');
            }
            MergeAuditEvent.ConflictRecord c = conflicts.get(i);
            sb.append(String.join(",", c.localElements())).append(';')
                    .append(String.join(",", c.incomingElements())).append(';')
                    .append(c.choice());
        }
        return sb.toString();
    }

    private static String digest(String canonical, String algorithm) {
        try {
            byte[] hash = MessageDigest.getInstance(algorithm)
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("no such digest algorithm: " + algorithm, e);
        }
    }
}
