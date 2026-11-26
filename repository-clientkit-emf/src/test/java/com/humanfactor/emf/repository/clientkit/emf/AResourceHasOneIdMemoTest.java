package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.emf.common.util.TreeIterator;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * A project and the recorders over its resource share one id memo, built by one walk.
 *
 * <p>Each built its own, and each construction walks the whole resource asking it for every id: on a
 * 628,146-element checkout the extra walks were about a fifth of the EMF build (Sonoteca D-1025). The memos agreed
 * only because they were seeded from the same content. What sees the difference is a count of the walks, since
 * two memos seeded alike answer every question alike.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AResourceHasOneIdMemoTest {

    @Test
    void the_memo_for_a_resource_is_the_same_one_each_time_it_is_asked_for() {
        CountingResource resource = aResourceOf(10);

        assertSame(EmfElementIds.forResource(resource), EmfElementIds.forResource(resource));
    }

    @Test
    void a_project_and_both_recorders_walk_the_resource_once_for_ids_and_once_for_the_project() {
        CountingResource resource = aResourceOf(10);
        EPackage metamodel = resource.getContents().get(0).eClass().getEPackage();

        new EmfProject(resource, metamodel);
        new NotificationChangeRecorder(resource);
        new TransactionalChangeRecorder(resource);

        assertEquals(2, resource.walks.get(),
                "one walk to seed the shared memo and one for the project's own index, not one more per recorder");
    }

    @Test
    void an_id_the_project_gives_is_the_one_the_shared_memo_keeps_through_a_detach() {
        CountingResource resource = aResourceOf(3);
        EPackage metamodel = resource.getContents().get(0).eClass().getEPackage();
        EmfProject project = new EmfProject(resource, metamodel);
        EObject added = EcoreUtil.create((EClass) metamodel.getEClassifier("Book"));
        resource.getContents().add(added);

        var given = project.idOf(added);
        resource.getContents().remove(added); // an XMIResource clears the xmi:id on detach

        assertEquals(given, EmfElementIds.forResource(resource).of(added),
                "what a recorder asks of the memo after the delete is the id the project gave, not a fresh one");
    }

    // ---- fixtures ------------------------------------------------------------------------------------------

    /** A resource that counts the whole-content walks made of it. */
    private static final class CountingResource extends XMIResourceImpl {
        final AtomicInteger walks = new AtomicInteger();

        CountingResource() {
            super(URI.createURI("memory:/one-memo.xmi"));
        }

        @Override
        public TreeIterator<EObject> getAllContents() {
            walks.incrementAndGet();
            return super.getAllContents();
        }

        @Override
        protected boolean useUUIDs() {
            return false;
        }
    }

    private static CountingResource aResourceOf(int books) {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("memo");
        pkg.setNsURI("urn:memo");
        pkg.setNsPrefix("memo");
        EClass book = EcoreFactory.eINSTANCE.createEClass();
        book.setName("Book");
        pkg.getEClassifiers().add(book);
        CountingResource resource = new CountingResource();
        for (int i = 0; i < books; i++) {
            EObject eo = EcoreUtil.create(book);
            resource.getContents().add(eo);
            resource.setID(eo, "book-" + i);
        }
        resource.walks.set(0);
        return resource;
    }
}
