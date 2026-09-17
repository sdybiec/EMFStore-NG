package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The durable write sequence is <b>recorded and readable after the cut</b>, including across a restart.
 *
 * <h2>Why this instrument exists</h2>
 * Three hypotheses about the commit-token window were wrong in a row: an unforced header write (the fault model
 * is a logical-write decorator, so an executed write has landed), and a batch-identity marker that turned out to
 * be inert in one order and not to prevent the failure in the other. Each was reasoned from one observation.
 *
 * <p>The repeated lesson on this branch is the one from the seed-13 investigation: <b>when the sequence is what
 * is in question, record the sequence</b> rather than deducing which write must have happened. {@link
 * PowerLossLog} already counts durable writes, so it already knows the order; it simply never said. Now it does,
 * and a {@code PowerLoss} carries the sequence in its message.
 *
 * <h2>What makes it usable, and why the trace is keyed on the directory</h2>
 * A power cut discards the {@code ProjectSpace} and its log — the harness rebuilds both from the durability
 * directory — so the object that would naturally hold the trace is precisely the one the fault destroys.
 * Keying on the directory follows the <em>actor</em> instead, which is what makes a sequence that spans a
 * restart readable at all. That is the property {@link #theTraceSurvivesTheRestartTheFaultForces()} pins, and
 * it is the one that matters: every open question about this window is about what happened on each side of a
 * cut, which is a sequence no single incarnation of the log can see.
 */
class TheWriteSequenceIsReadableTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static InMemoryProject seeded() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(BOOK, "Book"));
        return project;
    }

    private static AttributeOperation edit(String value) {
        return new AttributeOperation(BOOK, "title", null, value);
    }

    @Test
    void everyDurableWriteIsNamedInOrder(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = new ProjectSpace("p", seeded());
        space.enableDurability(log);

        space.record(edit("one"));
        space.record(edit("two"));

        List<String> trace = PowerLossLog.trace(dir);
        assertTrue(trace.size() >= 2, "every durable write should be named, got " + trace);
        assertTrue(trace.stream().anyMatch(line -> line.contains("append")),
                "an appended operation must appear by name: " + trace);
        assertTrue(trace.get(0).startsWith("1. "),
                "the sequence must be numbered so a cut can be located in it: " + trace);
        space.close();
        log.close(); // handles released before the temp dir is torn down
    }

    /**
     * The header's token is in the trace, and <b>absence is legible</b>. Every open question about the commit
     * token is "did this header carry one?", so a trace that rendered null and a value the same way would be
     * useless for the investigation it was built for.
     */
    @Test
    void theTokenOnEachHeaderWriteIsVisibleIncludingWhenThereIsNone(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = new ProjectSpace("p", seeded());
        space.enableDurability(log);

        space.setBaseVersion(com.humanfactor.emf.repository.version.VersionId.of("v1")); // no token in flight
        space.record(edit("one"));
        space.currentCommitToken();                                                      // mints one

        List<String> headers = PowerLossLog.trace(dir).stream().filter(l -> l.contains("writeHeader")).toList();
        assertTrue(headers.stream().anyMatch(l -> l.contains("token=none")),
                "a header written with no token must say so: " + headers);
        assertTrue(headers.stream().anyMatch(l -> !l.contains("token=none")),
                "and one written with a token must show it: " + headers);
        space.close();
        log.close(); // handles released before the temp dir is torn down
    }

    /** The cut itself is a line in the sequence, so the window is read off rather than inferred. */
    @Test
    void theCutIsRecordedWhereItLands(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = new ProjectSpace("p", seeded());
        space.enableDurability(log);

        space.record(edit("one"));
        log.arm(1);
        PowerLossLog.PowerLoss cut =
                assertThrows(PowerLossLog.PowerLoss.class, () -> space.record(edit("two")));

        assertTrue(cut.getMessage().contains("durable write sequence so far"),
                "the exception must carry the sequence, not just a count: " + cut.getMessage());
        assertTrue(PowerLossLog.trace(dir).stream().anyMatch(l -> l.startsWith("== POWER LOSS")),
                "the cut must appear in the trace: " + PowerLossLog.trace(dir));
        space.close();
        log.close(); // handles released before the temp dir is torn down
    }

    /**
     * The property the investigation actually needs: the sequence spans the restart the fault forces.
     *
     * <p>A cut destroys the log object, and the client rebuilds one over the same directory. If the trace lived
     * on the instance it would restart empty exactly when the interesting half begins — so what a reader needs
     * (what was written before the cut, and what the recovered client wrote after) would be split across two
     * records with no way to order them.
     */
    @Test
    void theTraceSurvivesTheRestartTheFaultForces(@TempDir Path dir) {
        PowerLossLog.clearTrace(dir);
        PowerLossLog first = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = new ProjectSpace("p", seeded());
        space.enableDurability(first);
        space.record(edit("one"));
        first.arm(1);
        assertThrows(PowerLossLog.PowerLoss.class, () -> space.record(edit("two")));
        int beforeRestart = PowerLossLog.trace(dir).size();

        // What the harness does after a cut: a fresh log over the same directory, recovered from what is there.
        PowerLossLog second = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace recovered = ProjectSpace.recover(second, seeded());
        recovered.record(edit("three"));

        List<String> trace = PowerLossLog.trace(dir);
        assertTrue(trace.size() > beforeRestart,
                "writes after the restart must extend the same sequence, not start a new one: " + trace);
        assertTrue(trace.stream().anyMatch(l -> l.startsWith("== POWER LOSS")),
                "and the cut must still be visible in the middle of it: " + trace);
        recovered.close();
        second.close();
        space.close();
        first.close(); // handles released before the temp dir is torn down
    }

    /** A soak reuses directories, so a stale trace would answer for the previous scenario. */
    @Test
    void clearingForgetsTheSequence(@TempDir Path dir) {
        PowerLossLog log = PowerLossLog.overFilesystem(dir, true);
        ProjectSpace space = new ProjectSpace("p", seeded());
        space.enableDurability(log);
        space.record(edit("one"));
        assertTrue(PowerLossLog.trace(dir).size() > 0);

        PowerLossLog.clearTrace(dir);
        assertEquals(List.of(), PowerLossLog.trace(dir));
        space.close();
        log.close(); // handles released before the temp dir is torn down
    }
}
