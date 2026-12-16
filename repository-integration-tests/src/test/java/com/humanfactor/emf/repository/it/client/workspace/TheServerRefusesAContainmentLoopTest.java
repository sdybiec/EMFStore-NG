package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ConformanceDryRun;
import com.humanfactor.emf.repository.validate.ContainmentLoops;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.junit.jupiter.api.Test;

/**
 * The server refuses a commit whose moves leave an element inside itself, on every project with a metamodel and
 * whatever its conformance policy (decided 2026-12-16; it used to accept one and report it). The browser's merge now
 * drops such a move when it has the schema, so this is the backstop: an older client, a client without the schema, a
 * commit written by hand.
 */
class TheServerRefusesAContainmentLoopTest {

    private static final String PROJECT = "loops";
    private static final LogMessage LOG = new LogMessage("test", Instant.EPOCH, "edit");
    private static final ModelElementId LIB = ModelElementId.fromString("lib");
    private static final ModelElementId I1 = ModelElementId.fromString("i1");
    private static final ModelElementId I2 = ModelElementId.fromString("i2");
    private static final EPackage PKG;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("loops");
        PKG.setNsURI("http://example.org/containment-loops");
        PKG.setNsPrefix("loops");
        EClass item = f.createEClass();
        item.setName("Item");
        EClass library = f.createEClass();
        library.setName("Library");
        PKG.getEClassifiers().addAll(List.of(item, library));
        item.getEStructuralFeatures().addAll(List.of(many("children", item, true), many("related", item, false)));
        library.getEStructuralFeatures().add(many("items", item, true));
    }

    private static final AbstractOperation I1_UNDER_I2 = new ReparentOperation(I1, LIB, "items", 0, I2, "children", 0);
    private static final AbstractOperation I2_UNDER_I1 = new ReparentOperation(I2, LIB, "items", 0, I1, "children", 0);

    @Test
    void aCommitThatClosesALoopIsRefusedUnderTheDefaultPolicy() {
        refused(server(null, true), "the default policy");
    }

    @Test
    void andUnderTheRefusingPolicy() {
        refused(server(ConformancePolicy.REJECT_EVERY_WRITER, true), "the refusing policy");
    }

    @Test
    void aMoveThatClosesNoLoopLands() {
        RepositoryService server = server(null, true);
        CheckoutResult at = server.checkout(PROJECT);
        server.commit(PROJECT, "trunk", at.version(), new ChangePackage(List.of(I1_UNDER_I2), LOG), LOG);
        assertEquals(List.of(I1), server.checkout(PROJECT).project().element(I2).references("children"));
    }

    @Test
    void aProjectWithoutAMetamodelHasNothingToJudgeALoopByAndTakesIt() {
        RepositoryService server = server(null, false);
        CheckoutResult at = server.checkout(PROJECT);
        server.commit(PROJECT, "trunk", at.version(),
                new ChangePackage(List.of(I1_UNDER_I2, I2_UNDER_I1), LOG), LOG);
        Project head = server.checkout(PROJECT).project();
        assertEquals(List.of(I1), head.element(I2).references("children"));
        assertEquals(List.of(I2), head.element(I1).references("children"), "the loop lands: nothing says it is one");
    }

    /** Both moves in one commit, as a merge that knew no containment would compose them: refused, head unchanged. */
    private static void refused(RepositoryService server, String which) {
        CheckoutResult at = server.checkout(PROJECT);
        String before = ProjectDigest.of(at.project());
        ChangePackage loop = new ChangePackage(List.of(I1_UNDER_I2, I2_UNDER_I1), LOG);

        ConformanceDryRun dryRun = server.dryRunConformance(PROJECT, "trunk", at.version(), loop, "client");
        assertTrue(dryRun.enforced() && dryRun.violations().stream().anyMatch(v -> ContainmentLoops.CODE.equals(v.code())),
                () -> "under " + which + " the dry run did not report the loop: " + dryRun);

        ValidationException refusal = assertThrows(ValidationException.class,
                () -> server.commit(PROJECT, "trunk", at.version(), loop, LOG),
                () -> "under " + which + " the server took a commit that leaves i1 and i2 inside each other");
        assertTrue(refusal.getMessage().contains(ContainmentLoops.CODE), refusal::getMessage);
        assertEquals(before, ProjectDigest.of(server.checkout(PROJECT).project()), "a refused commit changed head");
        assertFalse(server.checkout(PROJECT).project().element(I1).references("children").contains(I2));
    }

    private static RepositoryService server(ConformancePolicy policy, boolean governed) {
        RepositoryService unconfigured = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformanceFactory(new EcoreConformance());
        RepositoryService server = policy == null ? unconfigured : unconfigured.withConformancePolicy(policy);
        server.share(PROJECT, seed(), LOG, governed ? PKG.getNsURI() : null);
        if (governed) {
            server.uploadMetamodel(PROJECT, EmfMetamodels.toEcoreBundle(PKG));
        }
        return server;
    }

    /** A library holding two items. */
    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(LIB, "Library"));
        for (ModelElementId id : List.of(I1, I2)) {
            p.addElement(ModelElement.create(id, "Item"));
            p.element(LIB).references("items").add(id);
        }
        return p;
    }

    private static EReference many(String name, EClass type, boolean containment) {
        EReference r = EcoreFactory.eINSTANCE.createEReference();
        r.setName(name);
        r.setEType(type);
        r.setContainment(containment);
        r.setUpperBound(-1);
        return r;
    }
}
