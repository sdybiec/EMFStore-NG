package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.humanfactor.emf.repository.it.harvest.NotificationHarvestSupport.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvested from EMFStore's {@code ContainmentNotificationTest} (changetracking.test): adding a child to a
 * containment reference both <b>creates</b> the child and links it, and removing it links-out and deletes.
 *
 * <p><b>Finding (an add/remove asymmetry).</b> On a containment <em>add</em>, the container-side opposite
 * ({@code parent}) is folded into the containment notification, so an add is exactly {@link
 * CreateDeleteOperation} (create) + one {@link MultiReferenceOperation} (add) — two ops. On a containment
 * <em>remove</em>, EMF clears the container with its own SET notification, so a remove is three ops: the
 * opposite {@link SingleReferenceOperation} ({@code parent → null}), the {@code MultiReferenceOperation}
 * (remove), and the {@code CreateDeleteOperation} (delete).
 */
class ContainmentNotificationHarvestTest {

    @SuppressWarnings("unchecked")
    private static List<EObject> children(EObject owner, NotificationHarvestSupport s) {
        return (List<EObject>) owner.eGet(s.f("children"));
    }

    @Test
    void addingAChildCreatesItAndLinksIt() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject c = EcoreUtil.create(a.eClass());
        s.resource.setID(c, "c");
        s.reset();

        children(a, s).add(c);

        List<AbstractOperation> ops = s.recorded();
        assertEquals(2, ops.size()); // Create + MultiRef add; the parent opposite is folded in, not a 3rd op
        assertTrue(ops.stream().anyMatch(o -> o instanceof CreateDeleteOperation cd
                && !cd.isDelete() && cd.modelElementId().equals(id("c"))));
        assertTrue(ops.stream().anyMatch(o -> o instanceof MultiReferenceOperation m
                && m.isAdd() && m.modelElementId().equals(id("a")) && m.featureName().equals("children")
                && m.values().contains(id("c"))));
    }

    @Test
    void removingAChildLinksOutAndDeletesIt() throws Exception {
        NotificationHarvestSupport s = new NotificationHarvestSupport();
        EObject a = s.node("a");
        EObject c = EcoreUtil.create(a.eClass());
        s.resource.setID(c, "c");
        children(a, s).add(c);
        s.reset();

        children(a, s).remove(c);

        List<AbstractOperation> ops = s.recorded();
        assertEquals(3, ops.size()); // opposite parent-unset + MultiRef remove + Delete (see class javadoc)
        assertTrue(ops.stream().anyMatch(o -> o instanceof SingleReferenceOperation r
                && r.modelElementId().equals(id("c")) && r.featureName().equals("parent") && r.newValue() == null));
        assertTrue(ops.stream().anyMatch(o -> o instanceof MultiReferenceOperation m
                && !m.isAdd() && m.modelElementId().equals(id("a")) && m.featureName().equals("children")
                && m.values().contains(id("c"))));
        assertTrue(ops.stream().anyMatch(o -> o instanceof CreateDeleteOperation cd
                && cd.isDelete() && cd.modelElementId().equals(id("c"))));
    }
}
