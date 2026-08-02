package com.humanfactor.emf.emfstore.migration;

import com.humanfactor.emf.emfstore.admin.MaintenanceMode;
import com.humanfactor.emf.emfstore.change.ChangePackage;
import com.humanfactor.emf.emfstore.change.LogMessage;
import com.humanfactor.emf.emfstore.model.InMemoryProject;
import com.humanfactor.emf.emfstore.model.ModelElement;
import com.humanfactor.emf.emfstore.model.ModelElementId;
import com.humanfactor.emf.emfstore.model.Project;
import com.humanfactor.emf.emfstore.operation.AttributeOperation;
import com.humanfactor.emf.emfstore.server.InMemoryPersistenceProvider;
import com.humanfactor.emf.emfstore.server.VersioningEngine;
import com.humanfactor.emf.emfstore.version.Branch;
import com.humanfactor.emf.emfstore.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MigrationServiceTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("op", Instant.EPOCH, "migrate");

    private VersioningEngine engine;
    private MaintenanceMode maintenance;
    private MigrationService migration;

    @BeforeEach
    void setUp() {
        engine = new VersioningEngine(new InMemoryPersistenceProvider());
        maintenance = new MaintenanceMode();
        migration = new MigrationService(engine, maintenance);

        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        engine.share(P, initial, log);
        engine.commit(P, new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);
    }

    @Test
    void migrationRequiresMaintenanceMode() {
        assertThrows(IllegalStateException.class,
                () -> migration.migrate(P, "trunk", new AttributeRenameMigration("title", "name"), log));
    }

    @Test
    void renameMigrationReBaselinesHead() {
        maintenance.enter(P);
        Version migrated = migration.migrate(P, "trunk", new AttributeRenameMigration("title", "name"), log);

        Project head = engine.resolve(P, migrated.id());
        assertEquals("EMF", head.element(book).getAttribute("name")); // renamed
        assertNull(head.element(book).getAttribute("title"));         // old feature gone

        // older history is preserved and still resolves under the old schema
        Version v1 = engine.history(P, Branch.DEFAULT).get(1);
        assertEquals("EMF", engine.resolve(P, v1.id()).element(book).getAttribute("title"));
    }
}
