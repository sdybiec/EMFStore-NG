package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * An attribute that holds its default is not <em>set</em>, in EMF's sense, unless it is unsettable and was set
 * explicitly; {@link EmfModelMapper} leaves such an attribute out of the element. The recorder has to say the same, or
 * the server's head holds a value the author's own replica does not: found by ADR 0022's recorder parity gate, where
 * the desktop recorded an unset enum as its default literal and the browser's recorder recorded it as absent.
 *
 * <p>Each case edits a live model, commits, and requires head to equal the author's replica, digest for digest.
 */
class AnAttributeAtItsDefaultIsRecordedAsUnsetTest {

    private static final LogMessage LOG = new LogMessage("t", Instant.EPOCH, "edit");

    private final EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
    private final EClass library = EcoreFactory.eINSTANCE.createEClass();
    private final EClass item = EcoreFactory.eINSTANCE.createEClass();
    private final EEnum condition = EcoreFactory.eINSTANCE.createEEnum();
    private final EAttribute state = attribute("condition", condition, false);
    private final EAttribute copies = attribute("copies", EcorePackage.Literals.EINT, false);
    private final EAttribute rating = attribute("rating", EcorePackage.Literals.EINT, true);

    AnAttributeAtItsDefaultIsRecordedAsUnsetTest() {
        pkg.setName("defaults");
        pkg.setNsPrefix("defaults");
        pkg.setNsURI("urn:vellum:test:defaults");
        condition.setName("Condition");
        for (String literal : List.of("good", "worn")) {
            EEnumLiteral l = EcoreFactory.eINSTANCE.createEEnumLiteral();
            l.setName(literal);
            l.setValue(condition.getELiterals().size());
            condition.getELiterals().add(l);
        }
        item.setName("Item");
        item.getEStructuralFeatures().addAll(List.of(state, copies, rating));
        library.setName("Library");
        EReference items = EcoreFactory.eINSTANCE.createEReference();
        items.setName("items");
        items.setEType(item);
        items.setContainment(true);
        items.setUpperBound(-1);
        library.getEStructuralFeatures().add(items);
        pkg.getEClassifiers().addAll(List.of(condition, item, library));
    }

    private static EAttribute attribute(String name, org.eclipse.emf.ecore.EClassifier type, boolean unsettable) {
        EAttribute a = EcoreFactory.eINSTANCE.createEAttribute();
        a.setName(name);
        a.setEType(type);
        a.setUnsettable(unsettable);
        return a;
    }

    @Test
    void unsettingAnEnumRecordsItAsAbsentAndHeadIsWhatTheAuthorHolds() {
        List<AbstractOperation> ops = commit(
                (i, worn) -> i.eSet(state, worn),
                (i, worn) -> i.eUnset(state));
        AttributeOperation op = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertEquals("worn", op.oldValue());
        assertNull(op.newValue(), "an enum back at its default is unset, as the mapper says");
    }

    @Test
    void settingAnIntBackToItsDefaultRecordsItAsAbsent() {
        List<AbstractOperation> ops = commit(
                (i, worn) -> i.eSet(copies, 5),
                (i, worn) -> i.eSet(copies, 0));
        AttributeOperation op = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertEquals(5, op.oldValue());
        assertNull(op.newValue());
    }

    @Test
    void movingAnEnumOffItsDefaultRecordsTheOldValueAsAbsent() {
        List<AbstractOperation> ops = commit(
                (i, worn) -> { },
                (i, worn) -> i.eSet(state, worn));
        AttributeOperation op = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertNull(op.oldValue(), "the base element holds no condition, so the old value is absent");
        assertEquals("worn", op.newValue());
    }

    @Test
    void anUnsettableAttributeSetToItsDefaultIsStillSet() {
        List<AbstractOperation> ops = commit(
                (i, worn) -> { },
                (i, worn) -> i.eSet(rating, 0));
        AttributeOperation op = assertInstanceOf(AttributeOperation.class, ops.get(0));
        assertNull(op.oldValue());
        assertEquals(0, op.newValue(), "an unsettable attribute set explicitly is set, whatever its value");
    }

    /** Seeds one item, applies {@code seed}, shares, records {@code edit}, commits; head must equal the replica. */
    @SuppressWarnings("unchecked")
    private List<AbstractOperation> commit(BiConsumer<EObject, EEnumLiteral> seed, BiConsumer<EObject, EEnumLiteral> edit) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource r = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("live.xmi"));
        EObject lib = EcoreUtil.create(library);
        r.getContents().add(lib);
        r.setID(lib, "lib");
        EObject i0 = EcoreUtil.create(item);
        ((EList<EObject>) lib.eGet(library.getEStructuralFeature("items"))).add(i0);
        r.setID(i0, "i0");
        EEnumLiteral worn = condition.getEEnumLiteral("worn");
        seed.accept(i0, worn);

        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());
        var v = server.share("p", mapper.toProject(r), LOG);
        ProjectSpace space = new ProjectSpace("p", new EmfProject(r, pkg), v.id());
        new NotificationChangeRecorder(r).install(() -> space);
        edit.accept(i0, worn);
        List<AbstractOperation> ops = List.copyOf(space.pendingOperations());
        assertEquals(1, ops.size(), "one edit, one operation: " + ops);

        var result = new SynchronizationController(server, space).commit(LOG);
        assertEquals("COMMITTED", String.valueOf(result.status()), "the commit: " + result.violations());
        assertEquals(ProjectDigest.of(server.checkout("p").project()), ProjectDigest.of(space.project().copy()),
                "head is what the author's own replica holds");
        return ops;
    }
}
