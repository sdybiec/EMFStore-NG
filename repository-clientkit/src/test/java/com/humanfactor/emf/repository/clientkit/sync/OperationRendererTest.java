package com.humanfactor.emf.repository.clientkit.sync;

import org.junit.jupiter.api.Test;

import static com.humanfactor.emf.repository.clientkit.sync.TestOps.composite;
import static com.humanfactor.emf.repository.clientkit.sync.TestOps.leaf;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link BasicOperationRenderer} labels (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2). */
class OperationRendererTest {

    private final OperationRenderer renderer = OperationRenderer.basic();

    @Test
    void primitiveShowsTypeAndElement() {
        assertEquals("Leaf on m1", renderer.label(leaf("m1")));
    }

    @Test
    void compositeShowsLeafCount() {
        assertEquals("Composite change (2 changes)", renderer.label(composite(leaf("a"), leaf("b"))));
    }

    @Test
    void compositeWithOneLeafIsSingular() {
        assertEquals("Composite change (1 change)", renderer.label(composite(leaf("a"))));
    }
}
