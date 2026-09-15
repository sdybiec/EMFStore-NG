package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §8 follow-on (spec §8.2–8.5): the conflict surface — inbox, render, blast-radius, preview. */
class ConflictSurfaceTest {

    private static final ModelElementId GRIMM = ModelElementId.fromString("grimm");
    private final ConflictSurface surface = new ConflictSurface();

    private static Project withName(String name) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement m = new InMemoryModelElement(GRIMM, "Model");
        m.setAttribute("name", name);
        p.addElement(m);
        return p;
    }

    @Test void inboxReportsAHardDecisionRenderedSemantically() {
        AttributeOperation local = new AttributeOperation(GRIMM, "name", "Grimm", "A");
        AttributeOperation incoming = new AttributeOperation(GRIMM, "name", "Grimm", "B");
        Project current = withName("Grimm");
        local.apply(current); // current holds the local edit (name = A)

        ConflictInbox box = surface.inbox(current, List.of(local), List.of(incoming));
        assertEquals(1, box.decisions().size());

        String rendered = surface.render(box.decisions().get(0), current);
        assertTrue(rendered.contains("name=A"), rendered);
        assertTrue(rendered.contains("name=B"), rendered);
    }

    @Test void inboxSurfacesIntegritySoftConflictForConcurrentSameNameCreates() {
        ModelElementId root = ModelElementId.fromString("root");
        CreateDeleteOperation local = createFolder("folderL", "Dup", root);
        CreateDeleteOperation incoming = createFolder("folderI", "Dup", root);
        Project current = new InMemoryProject();
        local.apply(current);

        ConflictInbox box = surface.inbox(current, List.of(local), List.of(incoming));
        assertTrue(box.decisions().isEmpty(), "different elements — no hard operation conflict");
        assertTrue(box.softWarnings().stream().anyMatch(w -> w.contains("integrity")), box.softWarnings().toString());
    }

    // ---- the containment invariants, installed by withContainment ------------------------------------------------

    private static final ModelElementId PARENT_A = ModelElementId.fromString("a");
    private static final ModelElementId PARENT_B = ModelElementId.fromString("b");
    private static final ModelElementId CHILD = ModelElementId.fromString("child");
    private static final ContainmentPolicy OWNS = ContainmentPolicy.of(Set.of("owns"));

    private static Project threeNodes() {
        InMemoryProject p = new InMemoryProject();
        for (ModelElementId id : List.of(PARENT_A, PARENT_B, CHILD)) {
            p.addElement(new InMemoryModelElement(id, "Node"));
        }
        return p;
    }

    private static AbstractOperation owns(ModelElementId parent) {
        return new MultiReferenceOperation(parent, "owns", true, 0, List.of(CHILD));
    }

    /**
     * The move-vs-move shape, which is the whole reason these belong on a SOFT path: two actors reparent one child
     * into two different parents, the adds land on different owner elements, the pairwise detector never pairs them,
     * and the merge grades <b>zero</b> decisions. Nothing blocks, and the state is wrong.
     */
    @Test void withContainmentSurfacesADoubleContainerTheMergeDoesNotGrade() {
        Project current = threeNodes();
        AbstractOperation local = owns(PARENT_A);
        AbstractOperation incoming = owns(PARENT_B);
        local.apply(current);

        ConflictInbox box = surface.withContainment(OWNS).inbox(current, List.of(local), List.of(incoming));

        assertTrue(box.decisions().isEmpty(), "move-vs-move is ungraded — that is the premise, not an accident");
        assertTrue(box.softWarnings().stream().anyMatch(w -> w.contains("single-container")
                        || w.contains("is contained 2 times")),
                "the merged state has one child in two containers: " + box.softWarnings());
    }

    /** A cycle each side is innocent of: A takes B while B takes A. Also ungraded, also only visible in the state. */
    @Test void withContainmentSurfacesAContainmentCycle() {
        Project current = threeNodes();
        AbstractOperation local = new MultiReferenceOperation(PARENT_A, "owns", true, 0, List.of(PARENT_B));
        AbstractOperation incoming = new MultiReferenceOperation(PARENT_B, "owns", true, 0, List.of(PARENT_A));
        local.apply(current);

        ConflictInbox box = surface.withContainment(OWNS).inbox(current, List.of(local), List.of(incoming));

        assertTrue(box.softWarnings().stream().anyMatch(w -> w.contains("containment cycle")),
                box.softWarnings().toString());
    }

    /**
     * The no-arg surface is unchanged, and this is the assertion that keeps it that way. The constraints are opt-in
     * because a {@code ContainmentPolicy} has to come from a metamodel; installing them by default would put two
     * controls on every inbox that walk no edges and report nothing.
     */
    @Test void theNoArgSurfaceDoesNotCheckContainment() {
        Project current = threeNodes();
        AbstractOperation local = owns(PARENT_A);
        local.apply(current);

        ConflictInbox box = surface.inbox(current, List.of(local), List.of(owns(PARENT_B)));

        assertTrue(surface.containment().isEmpty(), "no policy installed");
        assertTrue(box.softWarnings().stream().noneMatch(w -> w.contains("single-container")),
                "without a policy nothing knows `owns` is containment: " + box.softWarnings());
    }

    /** {@code withContainment} copies — the surface it was called on keeps its own constraints. */
    @Test void withContainmentDoesNotMutateTheSurfaceItCopies() {
        ConflictSurface checked = surface.withContainment(OWNS);

        assertTrue(checked.containment().isPresent());
        assertTrue(surface.containment().isEmpty(), "the original surface did not acquire the policy");

        Project current = threeNodes();
        AbstractOperation local = owns(PARENT_A);
        local.apply(current);
        assertTrue(surface.inbox(current, List.of(local), List.of(owns(PARENT_B))).softWarnings().stream()
                        .noneMatch(w -> w.contains("single-container")),
                "and still does not check containment after the copy was taken");
    }

    /** An installed {@code defaults()} policy is legal and inert — an explicit choice, not a silent one. */
    @Test void anInstalledDefaultPolicyIsInertRatherThanWrong() {
        Project current = threeNodes();
        AbstractOperation local = owns(PARENT_A);
        local.apply(current);

        ConflictSurface inert = surface.withContainment(ContainmentPolicy.defaults());
        ConflictInbox box = inert.inbox(current, List.of(local), List.of(owns(PARENT_B)));

        assertTrue(inert.containment().isPresent(), "the policy is installed");
        assertTrue(box.softWarnings().stream().noneMatch(w -> w.contains("single-container")),
                "and declares no containment feature, so it walks no edges: " + box.softWarnings());
    }

    @Test void blastRadiusIncludesDependentLocalOps() {
        InMemoryModelElement x = new InMemoryModelElement(ModelElementId.fromString("x"), "Model");
        x.setAttribute("name", "X");
        CreateDeleteOperation create = new CreateDeleteOperation(x, false);
        AttributeOperation edit = new AttributeOperation(ModelElementId.fromString("x"), "name", "X", "X2");
        List<AbstractOperation> local = List.of(create, edit);

        Decision decision = new Decision(List.of(create),
                List.of(new AttributeOperation(ModelElementId.fromString("x"), "name", "X", "Y")));
        Set<AbstractOperation> dropped = surface.localBlastRadius(decision, local);
        assertTrue(dropped.contains(edit), "rejecting the create must also drop the dependent edit");
    }

    @Test void previewMutatesNothing() {
        AttributeOperation local = new AttributeOperation(GRIMM, "name", "Grimm", "A");
        AttributeOperation incoming = new AttributeOperation(GRIMM, "name", "Grimm", "B");
        Project current = withName("Grimm");
        local.apply(current); // name = A

        MergePreview preview = surface.preview(current, List.of(local), List.of(incoming), new PreferLocalPolicy());
        assertEquals("A", current.element(GRIMM).getAttribute("name"), "preview must not touch the live project");
        assertTrue(preview.merged());
        assertEquals(1, preview.decisions().size());
    }

    private static CreateDeleteOperation createFolder(String id, String name, ModelElementId container) {
        InMemoryModelElement f = new InMemoryModelElement(ModelElementId.fromString(id), "Folder");
        f.setAttribute("name", name);
        f.references("container").add(container);
        return new CreateDeleteOperation(f, false);
    }
}
