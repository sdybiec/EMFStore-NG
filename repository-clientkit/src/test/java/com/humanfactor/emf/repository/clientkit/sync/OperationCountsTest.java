package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.sync.TestOps.composite;
import static com.humanfactor.emf.repository.clientkit.sync.TestOps.leaf;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The commit/update header counts (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2). */
class OperationCountsTest {

    @Test
    void leafCountsAsOne() {
        assertEquals(1, OperationCounts.leafCount(leaf("a")));
    }

    @Test
    void compositeSumsItsLeaves() {
        assertEquals(2, OperationCounts.leafCount(composite(leaf("a"), leaf("b"))));
    }

    @Test
    void nestedCompositeRecurses() {
        AbstractOperation nested = composite(leaf("a"), composite(leaf("b"), leaf("c")));
        assertEquals(3, OperationCounts.leafCount(nested));
    }

    @Test
    void rootCountsMatchTheHeaders() {
        List<AbstractOperation> roots = List.of(leaf("a"), composite(leaf("b"), leaf("c")));
        assertEquals(2, OperationCounts.composite(roots), "number of composite (top-level) changes");
        assertEquals(3, OperationCounts.overall(roots), "number of overall (leaf) changes");
    }

    @Test
    void emptyIsZero() {
        assertEquals(0, OperationCounts.composite(List.of()));
        assertEquals(0, OperationCounts.overall(List.of()));
    }
}
