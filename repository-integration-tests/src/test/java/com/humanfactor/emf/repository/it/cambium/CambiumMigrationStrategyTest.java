package com.humanfactor.emf.repository.it.cambium;

import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.migration.AttributeRenameMigration;
import com.humanfactor.emf.repository.migration.MigrationService;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.cambium.CambiumMigrationStrategy;
import com.humanfactor.emf.repository.cambium.ModelUpgrader;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The Cambium migration adapter (spec §13.4): the strategy owns {@code Project ⇄ EMF-stream}
 * and delegates the {@code stream → stream} metamodel upgrade to a {@link ModelUpgrader}.
 * Here the upgrader is a reference implementation that performs a real EMF-level attribute
 * rename ({@code title → name}) between two version-stamped metamodels, standing in for the
 * Cambium {@code EModelEvolutionModelUpgrader} runtime.
 */
class CambiumMigrationStrategyTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId book = ModelElementId.fromString("book");

    private EPackage sourceMetamodel; // Book { title }
    private EPackage targetMetamodel; // Book { name }
    private CambiumMigrationStrategy strategy;

    private static final String SOURCE_CT = "http://example.org/lib/v1";
    private static final String TARGET_CT = "http://example.org/lib/v2";

    @BeforeEach
    void setUp() {
        sourceMetamodel = library(SOURCE_CT, "title");
        targetMetamodel = library(TARGET_CT, "name");
        strategy = new CambiumMigrationStrategy(
                mapper, sourceMetamodel, targetMetamodel, SOURCE_CT, TARGET_CT, referenceUpgrader());
    }

    /** A one-EClass metamodel {@code Book { <attr> : EString }} stamped with {@code nsURI}. */
    private EPackage library(String nsURI, String attr) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI(nsURI);
        lib.setNsPrefix("lib");
        EClass bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute a = f.createEAttribute();
        a.setName(attr);
        a.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(a);
        lib.getEClassifiers().add(bookClass);
        return lib;
    }

    /**
     * Reference {@link ModelUpgrader}: loads the source XMI under the source metamodel, renames
     * {@code title → name} at the EMF level, and re-serializes under the target metamodel —
     * exactly the shape Cambium's evolution runtime fills in production.
     */
    private ModelUpgrader referenceUpgrader() {
        return (source, sourceCt, targetCt) -> {
            ResourceSet in = mapper.newResourceSet(sourceMetamodel);
            XMIResource loaded = mapper.loadXmi(in, URI.createURI(sourceCt), new String(source, StandardCharsets.UTF_8));
            Project renamed = new AttributeRenameMigration("title", "name").migrate(mapper.toProject(loaded));
            ResourceSet out = mapper.newResourceSet(targetMetamodel);
            XMIResource upgraded = mapper.toResource(renamed, targetMetamodel, out, URI.createURI(targetCt));
            return mapper.toXmi(upgraded).getBytes(StandardCharsets.UTF_8);
        };
    }

    @Test
    void migratesProjectStateThroughTheUpgrader() {
        InMemoryProject state = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "EMF");
        state.addElement(b);

        Project migrated = strategy.migrate(state);

        assertEquals("EMF", migrated.element(book).getAttribute("name")); // upgraded feature
        assertNull(migrated.element(book).getAttribute("title"));         // old feature gone
    }

    @Test
    void migrateMustNotMutateTheInput() {
        InMemoryProject state = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "EMF");
        state.addElement(b);

        strategy.migrate(state);

        assertEquals("EMF", state.element(book).getAttribute("title")); // input untouched
        assertNull(state.element(book).getAttribute("name"));
    }

    @Test
    void reBaselinesHeadThroughMigrationService() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        MaintenanceMode maintenance = new MaintenanceMode();
        MigrationService migration = new MigrationService(engine, maintenance);
        LogMessage log = new LogMessage("op", Instant.EPOCH, "migrate");

        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share("proj", initial, log);
        engine.commit("proj", new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);
        engine.provider().setMetamodel("proj", SOURCE_CT);

        maintenance.enter("proj");
        Version migrated = migration.migrate("proj", "trunk", strategy, log);

        Project head = engine.resolve("proj", migrated.id());
        assertEquals("EMF", head.element(book).getAttribute("name")); // migrated form
        assertNull(head.element(book).getAttribute("title"));
        // The project is now under the target metamodel, so clients declaring it can commit.
        assertEquals(TARGET_CT, engine.provider().metamodel("proj").orElseThrow());
    }

    @Test
    void namesTheTargetPackagesNsUriAsTheMetamodelItMigratesTo() {
        assertEquals(java.util.Optional.of(TARGET_CT), strategy.targetMetamodelId());
    }
}
