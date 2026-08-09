package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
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
