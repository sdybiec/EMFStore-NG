package com.humanfactor.emf.repository.client.health;

import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.drift.DriftReport;
import com.humanfactor.emf.repository.drift.HistoryDivergence;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The incident recorder, tested against the four ways a capture like this is usually useless.
 *
 * <p>It is easy to write something that records incidents and is worthless anyway: one that fills with successful
 * retries, one that copies the model into the diagnostics, one that throws while recording, one that silently
 * stops keeping things. Each of those is a test here, because each has a corresponding design decision that is
 * invisible in the happy path.
 */
class IncidentRecorderTest {

    private static AtomicLong tick() {
        return new AtomicLong(1_000L);
    }

    @Test
    void aStormOfOneFaultIsOneRecordWithACount() {
        AtomicLong now = tick();
        IncidentRecorder recorder = new IncidentRecorder(8, now::get);

        for (int i = 0; i < 5_000; i++) {
            now.addAndGet(10);
            recorder.recordThrown("exchange", new IllegalStateException("connection reset by peer"));
        }

        assertEquals(1, recorder.distinct(), "five thousand of one fault is one incident, not five thousand");
        assertEquals(5_000, recorder.total());
        IncidentRecord only = recorder.incidents().get(0);
        assertEquals(5_000, only.occurrences());
        assertEquals(1_010L, only.firstSeenAt(), "the first occurrence's time is kept");
        assertEquals(51_000L, only.lastSeenAt(), "and the last, so the span is visible");
        assertTrue(only.isRepeating());
    }

    @Test
    void messagesThatDifferOnlyInIdentifiersAreTheSameIncident() {
        // Without normalisation there is no deduplication at all: every retry against a new version is a new
        // message, so a bounded ring fills with one fault wearing ten thousand different numbers.
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get);
        recorder.recordThrown("commit", new IllegalStateException("no such version: v41 in project-7"));
        recorder.recordThrown("commit", new IllegalStateException("no such version: v42 in project-7"));
        recorder.recordThrown("commit", new IllegalStateException("no such version: v9999 in project-7"));
        recorder.recordThrown("commit",
                new IllegalStateException("no such version: sha256:9f2b1c8ad4 in project-7"));

        assertEquals(1, recorder.distinct(), "four spellings of one fault");
        assertEquals("no such version: v41 in project-7", recorder.incidents().get(0).summary(),
                "the FIRST message is what is kept — the first failure is the one this exists for");
    }

    @Test
    void differentTypesAtTheSameSiteStayDifferentIncidents() {
        // The whole value of the typed exceptions: overloaded says "wait here" and draining says "leave this
        // node". A capture that collapsed them by site would throw away the instruction.
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get);
        recorder.recordThrown("exchange", new IllegalStateException("node is shedding load"));
        recorder.recordThrown("exchange", new UnsupportedOperationException("node is draining"));

        assertEquals(2, recorder.distinct());
        List<String> kinds = recorder.incidents().stream().map(IncidentRecord::kind).toList();
        assertTrue(kinds.contains("IllegalStateException") && kinds.contains("UnsupportedOperationException"));
    }

    @Test
    void aDriftReportIsRecordedWithoutItsModelContent() {
        // The sharpest rule in the design note, and the one a reasonable implementation gets wrong: DriftReport's
        // differences are element-level detail INCLUDING attribute values. Folding that list into a record would
        // copy the model into a diagnostic that outlives the operation — the exact thing the operator audit
        // record refuses to do when it stores a canonical form's digest and never the form.
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get);
        String secret = "Patient-Record-Nineteen-Confidential";
        DriftReport report = new DriftReport("p-1", VersionId.of("v4"), "sha256:aaa", "sha256:bbb",
                List.of("e-9.attributes:\n      expected = " + secret + "\n      actual   = something else",
                        "e-12.attributes:\n      expected = " + secret));

        recorder.recordDrift(report);

        IncidentRecord kept = recorder.incidents().get(0);
        assertEquals(IncidentRecorder.MODEL_DRIFT, kept.kind());
        assertFalse(kept.toString().contains(secret),
                "a drift incident must carry digests and a COUNT of differences, never the differing values");
        assertEquals("2", kept.facts().get("differingElements"), "the count is what makes it actionable");
        assertEquals("sha256:aaa", kept.facts().get("serverDigest"));
        assertEquals("sha256:bbb", kept.facts().get("localDigest"));
    }

    @Test
    void aBisectedDivergenceKeepsTheSpanAndWhatTheSearchCost() {
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get);
        recorder.recordHistoryDivergence(new HistoryDivergence("p-1", VersionId.of("v3"), VersionId.of("v4"),
                "chain-server", "chain-client", 6));

        IncidentRecord kept = recorder.incidents().get(0);
        assertEquals(IncidentRecorder.HISTORY_DIVERGENCE, kept.kind());
        assertEquals("v3", kept.facts().get("lastAgreed"));
        assertEquals("v4", kept.facts().get("firstDisagreed"));
        assertEquals("6", kept.facts().get("roundTrips"),
                "the round trips are the only way the log(n) claim is observable after the fact");
    }

    @Test
    void anUnboundedDivergenceSaysSoRatherThanPrintingNull() {
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get);
        recorder.recordHistoryDivergence(new HistoryDivergence("p-1", null, VersionId.of("v2"),
                "chain-server", "chain-client", 2));
        assertEquals("(before the window)", recorder.incidents().get(0).facts().get("lastAgreed"));
    }

    @Test
    void theBoundKeepsTheFirstFailuresAndCountsWhatItTurnedAway() {
        // Evicting the oldest would discard the first failure, which is the one the idea is named after. Keeping
        // the first N is only defensible if the turning-away is visible, so both halves are asserted.
        IncidentRecorder recorder = new IncidentRecorder(3, tick()::get);
        for (int i = 0; i < 10; i++) {
            recorder.record("Kind" + i, "site", "message " + i, Map.of());
        }

        assertEquals(3, recorder.distinct());
        assertEquals(7, recorder.suppressed(), "the seven kinds that did not fit are counted, not forgotten");
        assertEquals("Kind0", recorder.incidents().get(0).kind(), "the earliest distinct incident survives");
        assertEquals(10, recorder.total());
    }

    @Test
    void recordingNeverThrows() {
        // An FFDC path that throws while recording converts a diagnosable error into a mystery. Nulls everywhere,
        // a throwable whose getMessage() throws, and a facts map that refuses to be read.
        IncidentRecorder recorder = new IncidentRecorder(4, tick()::get);

        recorder.record(null, null, null, null);
        recorder.recordThrown(null, null);
        recorder.recordDrift(null);
        recorder.recordHistoryMismatch(null);
        recorder.recordHistoryDivergence(null);
        recorder.recordThrown("exchange", new RuntimeException() {
            @Override
            public String getMessage() {
                throw new IllegalStateException("even the message is broken");
            }
        });

        assertNotNull(recorder.incidents(), "the recorder survived every one of those");
    }

    @Test
    void aRecorderThatIsOffSaysSoRatherThanLookingEmpty() {
        // "Nobody was looking" and "nothing went wrong" must not render identically: an application reporting the
        // second when the first is true is the failure this whole subsystem exists to detect, reproduced inside it.
        assertFalse(IncidentRecorder.OFF.isCapturing());
        IncidentRecorder.OFF.recordThrown("exchange", new IllegalStateException("ignored"));
        assertEquals(0, IncidentRecorder.OFF.distinct());

        assertTrue(new IncidentRecorder(4).isCapturing());
    }

    @Test
    void aThrowIsKeptInMemoryAndOnlyAnEscapeIsPersisted() {
        // The design note's sharpest distinction, and the reason this is not a classic FFDC: a correct client
        // throws and recovers by design. Persisting every throw fills the disk with successful retries.
        List<IncidentRecord> written = new ArrayList<>();
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get).withSink(new IncidentSink() {
            @Override
            public void write(IncidentRecord record) {
                written.add(record);
            }

            @Override
            public void purge() {
                // nothing to retain in a list
            }
        });

        for (int i = 0; i < 7; i++) {
            recorder.recordThrown("exchange", new IllegalStateException("lock held by another"));
        }
        assertEquals(0, written.size(), "seven retried throws persist nothing");

        recorder.escaped("SyncNotConverged", "retry-budget", "a retry budget was spent without converging",
                Map.of("attempts", "7"));
        assertEquals(1, written.size(), "the escape is what reaches the disk");
        assertEquals("7", written.get(0).facts().get("attempts"),
                "failed immediately and failed after seven retries are different defects");
    }

    @Test
    void aSinkThatThrowsCannotBreakTheClient() {
        IncidentRecorder recorder = new IncidentRecorder(8, tick()::get).withSink(new IncidentSink() {
            @Override
            public void write(IncidentRecord record) {
                throw new IllegalStateException("the disk is full");
            }

            @Override
            public void purge() {
                throw new IllegalStateException("so is the inode table");
            }
        });

        recorder.escaped("Kind", "site", "message", Map.of());
        assertEquals(1, recorder.distinct(), "the incident is still held in memory");
    }

    @Test
    void normalisationCollapsesIdentifiersAndNotWords() {
        // Guarding the rule directly, because it is the one that decides whether deduplication happens at all --
        // and because over-eager normalisation would collapse two genuinely different faults into one row.
        assertEquals("no such version: # in #", IncidentRecorder.normalise("no such version: v41 in p-7"));
        assertEquals("digest #", IncidentRecorder.normalise("digest 9f2b1c8ad4e5f601"));
        assertEquals("no such version: # in #", IncidentRecorder.normalise("no such version: sha256:9f2b in p-7"),
                "a version id can be a name or a hash, and the same fault must not take two rows for that");
        assertEquals("connection reset by peer", IncidentRecorder.normalise("connection reset by peer"));
        assertTrue(!IncidentRecorder.normalise("node is draining")
                .equals(IncidentRecorder.normalise("node is shedding load")));
    }
}
