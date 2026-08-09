package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.merge.InMemoryMergeAuditLog;
import com.humanfactor.emf.repository.merge.MergeAuditEvent;
import com.humanfactor.emf.repository.merge.MergeAuditEvent.ConflictRecord;
import com.humanfactor.emf.repository.merge.MergeAuditExport;
import com.humanfactor.emf.repository.merge.MergeAuditIntegrityException;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The portable, tamper-evident merge-audit export ({@link MergeAuditExport}; design note
 * {@code docs/design/reserved-structure-metamodel.md}). A merge audit trail exports to a self-contained
 * bundle whose digest seals the ordered events, so a third party can recompute it and detect any alteration —
 * a flipped conflict choice, a dropped record — without trusting the sender.
 */
class MergeAuditExportTest {

    private final InMemoryMergeAuditLog log = new InMemoryMergeAuditLog();

    @Test
    void theExportSealsTheTrailAndVerifiesAgainstItsDigest() {
        log.record(merged("v0", "v1", "ACCEPT_LOCAL", "vellum:/ws/Fiction/Grimm.xmi"));
        log.record(aborted("v1", "v1"));

        MergeAuditExport export = log.export();

        assertEquals(2, export.events().size());
        assertEquals("SHA-256", export.algorithm());
        assertTrue(export.isIntact());                 // stored canonical/digest are self-consistent
        assertTrue(export.verify(export.digest()));    // recomputing from the events reproduces the seal
        // The digest is deterministic: exporting the same events again yields the same seal.
        assertEquals(export.digest(), MergeAuditExport.of(export.events()).digest());
    }

    @Test
    void aTamperedTrailNoLongerMatchesTheOriginalSeal() {
        log.record(merged("v0", "v1", "ACCEPT_LOCAL", "vellum:/ws/Fiction/Grimm.xmi"));
        log.record(merged("v1", "v2", "ACCEPT_INCOMING", "vellum:/ws/Fiction/Classics/Andersen.xmi"));
        MergeAuditExport original = log.export();

        // Flip one conflict's kept side — the kind of alteration the seal exists to catch.
        List<MergeAuditEvent> tampered = List.of(
                merged("v0", "v1", "ACCEPT_INCOMING", "vellum:/ws/Fiction/Grimm.xmi"), // choice flipped
                original.events().get(1));
        MergeAuditExport forged = MergeAuditExport.of(tampered);

        assertNotEquals(original.digest(), forged.digest());
        assertFalse(forged.verify(original.digest())); // the tampered trail fails the original seal
        assertTrue(original.verify(original.digest())); // the untouched trail still verifies

        // Dropping a record is caught too.
        MergeAuditExport truncated = MergeAuditExport.of(List.of(original.events().get(0)));
        assertFalse(truncated.verify(original.digest()));
    }

    @Test
    void aVerifiedExportImportsIntoAnotherLog() {
        log.record(merged("v0", "v1", "ACCEPT_LOCAL", "vellum:/ws/Fiction/Grimm.xmi"));
        log.record(aborted("v1", "v1"));
        MergeAuditExport export = log.export();

        // A separate store consolidates the received trail after checking it against the out-of-band digest.
        InMemoryMergeAuditLog consolidated = new InMemoryMergeAuditLog();
        int imported = consolidated.importFrom(export, export.digest());

        assertEquals(2, imported);
        assertEquals(export.events(), consolidated.events()); // the trail arrived intact and in order
        assertEquals(1, consolidated.aborted().size());
        // Re-exporting the imported trail reproduces the same seal — import preserved the events exactly.
        assertEquals(export.digest(), consolidated.export().digest());
    }

    @Test
    void aForgedTrailIsRejectedOnImport() {
        log.record(merged("v0", "v1", "ACCEPT_LOCAL", "vellum:/ws/Fiction/Grimm.xmi"));
        MergeAuditExport export = log.export();

        // Forge the trail (flip the kept side) and re-seal it — self-consistent, but not the original.
        MergeAuditExport forged = MergeAuditExport.of(
                List.of(merged("v0", "v1", "ACCEPT_INCOMING", "vellum:/ws/Fiction/Grimm.xmi")));
        assertTrue(forged.isIntact()); // a re-sealed forgery passes the self-consistency check...

        InMemoryMergeAuditLog consolidated = new InMemoryMergeAuditLog();
        // ...but fails against the original out-of-band digest, and nothing is appended.
        assertThrows(MergeAuditIntegrityException.class,
                () -> consolidated.importFrom(forged, export.digest()));
        assertTrue(consolidated.events().isEmpty());
    }

    @Test
    void aCorruptedExportIsRejectedByTheSelfConsistencyImport() {
        log.record(merged("v0", "v1", "ACCEPT_LOCAL", "vellum:/ws/Fiction/Grimm.xmi"));
        MergeAuditExport good = log.export();

        // An export whose stored digest no longer matches its canonical form (transit corruption).
        MergeAuditExport corrupted = new MergeAuditExport(
                good.events(), good.algorithm(), "deadbeef", good.canonical());
        assertFalse(corrupted.isIntact());

        InMemoryMergeAuditLog consolidated = new InMemoryMergeAuditLog();
        assertThrows(MergeAuditIntegrityException.class, () -> consolidated.importFrom(corrupted));
        assertTrue(consolidated.events().isEmpty());
    }

    @Test
    void mergeConsolidatesTrailsInTimeOrder() {
        MergeAuditExport a = MergeAuditExport.of(List.of(at(300), at(100)));
        MergeAuditExport b = MergeAuditExport.of(List.of(at(200)));

        MergeAuditExport all = MergeAuditExport.merge(a, b);

        assertTrue(all.isIntact());
        assertEquals(List.of(100L, 200L, 300L), timestamps(all)); // union ordered by time
        assertTrue(all.verify(all.digest()));
    }

    @Test
    void mergeDeduplicatesOverlappingEvents() {
        MergeAuditEvent shared = at(100);
        MergeAuditExport a = MergeAuditExport.of(List.of(shared, at(200)));
        MergeAuditExport b = MergeAuditExport.of(List.of(shared, at(300))); // overlapping export shares one event

        MergeAuditExport all = MergeAuditExport.merge(a, b);

        assertEquals(3, all.events().size());                  // the shared event appears once
        assertEquals(List.of(100L, 200L, 300L), timestamps(all));
    }

    @Test
    void mergeRejectsACorruptedPart() {
        MergeAuditExport good = MergeAuditExport.of(List.of(at(100)));
        MergeAuditExport corrupted = new MergeAuditExport(
                good.events(), good.algorithm(), "deadbeef", good.canonical());

        assertThrows(MergeAuditIntegrityException.class, () -> MergeAuditExport.merge(good, corrupted));
    }

    private static List<Long> timestamps(MergeAuditExport export) {
        return export.events().stream().map(MergeAuditEvent::timestamp).toList();
    }

    /** A minimal event stamped at {@code ts} — enough to assert union ordering and dedup. */
    private static MergeAuditEvent at(long ts) {
        return new MergeAuditEvent("updated", ts, "v0", "v1", List.of(), List.of("vellum:/ws/m.xmi"));
    }

    private static MergeAuditEvent merged(String from, String to, String choice, String rewritten) {
        return new MergeAuditEvent("merged", 1_000L, from, to,
                List.of(new ConflictRecord(List.of("m-1"), List.of("m-1"), choice)), List.of(rewritten));
    }

    private static MergeAuditEvent aborted(String from, String to) {
        return new MergeAuditEvent("conflict", 2_000L, from, to,
                List.of(new ConflictRecord(List.of("m-1"), List.of("m-1"), "ABORT")), List.of());
    }
}
