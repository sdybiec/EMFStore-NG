package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.validate.ConformanceSchema;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Two users each move one item under the other: X under Y here, Y under X at head. Each move is legal; composing them
 * is what makes the loop. A live EMF model knows its containment and the merge already dropped the local move there.
 * A plain project knows none, so the same merge committed the loop (ADR 0022's spike, case 1). Told the schema's
 * containment, the plain merge does what the live one does.
 */
class APlainMergeToldTheSchemaRefusesALoopTest {

    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final ModelElementId Y = ModelElementId.fromString("y");

    private static ConformanceSchema.Feature reference(String name, boolean containment) {
        return new ConformanceSchema.Feature(name, ConformanceSchema.FeatureKind.REFERENCE, 0, -1, true, "Item",
                ConformanceSchema.ValueKind.UNCHECKED, List.of(), false, false, "Item", containment, null, true,
                Set.of());
    }

    /** Items hold children through {@code children}, a containment, and cite others through {@code related}. */
    private static final ConformanceSchema SCHEMA = new ConformanceSchema.Builder("plain")
            .add(new ConformanceSchema.SchemaClass("Library", false, Set.of("Library"), Set.of("items"),
                    List.of(reference("items", true))))
            .add(new ConformanceSchema.SchemaClass("Item", false, Set.of("Item"), Set.of("children", "related"),
                    List.of(reference("children", true), reference("related", false))))
            .build();

    private static InMemoryProject base() {
        InMemoryProject project = new InMemoryProject();
        ModelElement lib = ModelElement.create(LIB, "Library");
        lib.references("items").addAll(List.of(X, Y));
        project.addElement(lib);
        project.addElement(ModelElement.create(X, "Item"));
        project.addElement(ModelElement.create(Y, "Item"));
        return project;
    }

    private static final AbstractOperation X_UNDER_Y = new ReparentOperation(X, LIB, "items", 0, Y, "children", 0);
    private static final AbstractOperation Y_UNDER_X = new ReparentOperation(Y, LIB, "items", 1, X, "children", 0);

    /** Merges my move (X under Y) with head's (Y under X), and returns the workspace afterwards. */
    private static Project merged(Merger merger, List<AbstractOperation> pendingOut) {
        Project workspace = base();
        X_UNDER_Y.apply(workspace); // recorded locally: the workspace is at base + mine
        MergeResult result = merger.merge(workspace, new ArrayList<>(List.of(X_UNDER_Y)), List.of(Y_UNDER_X),
                new PreferLocalPolicy());
        assertFalse(result.isAborted(), "a move against a move is no hard conflict");
        pendingOut.addAll(result.mergedPending());
        return workspace;
    }

    @Test
    void theSchemaSaysChildrenContainsAndRelatedDoesNot() {
        assertTrue(SCHEMA.containsThrough("Item", "children"));
        assertFalse(SCHEMA.containsThrough("Item", "related"));
        assertFalse(SCHEMA.containsThrough("Unknown", "children"), "a class the schema does not declare");
    }

    @Test
    void toldTheSchemaTheMergeDropsMyMoveAndHeadsStands() {
        List<AbstractOperation> pending = new ArrayList<>();
        Project workspace = merged(new Merger().withContainment(SCHEMA), pending);
        assertEquals(List.of(), pending, "my move would close the loop, so nothing of it is left to commit");
        assertEquals(List.of(X), workspace.element(LIB).references("items"), "X stays where head leaves it");
        assertEquals(List.of(Y), workspace.element(X).references("children"), "head's move stands");
        assertEquals(List.of(), workspace.element(Y).references("children"), "and Y holds nothing: no loop");
    }

    @Test
    void untoldTheMergeComposesTheLoopAsItAlwaysHas() {
        List<AbstractOperation> pending = new ArrayList<>();
        Project workspace = merged(new Merger(), pending);
        assertEquals(1, pending.size(), "my move is kept");
        assertEquals(List.of(Y), workspace.element(X).references("children"));
        assertEquals(List.of(X), workspace.element(Y).references("children"), "X and Y each inside the other");
        assertEquals(List.of(), workspace.element(LIB).references("items"), "and neither reachable from the library");
    }
}
