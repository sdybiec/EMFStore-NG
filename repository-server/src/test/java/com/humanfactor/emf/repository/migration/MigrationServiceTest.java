package com.humanfactor.emf.repository.migration;

import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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

    /** A rename that says which metamodel it migrates to, and optionally its file. */
    private static MigrationStrategy toMetamodel(String id, byte[] ecore) {
        AttributeRenameMigration rename = new AttributeRenameMigration("title", "name");
        return new MigrationStrategy() {
            @Override
            public Project migrate(Project state) {
                return rename.migrate(state);
            }

            @Override
            public java.util.Optional<String> targetMetamodelId() {
                return java.util.Optional.of(id);
            }

            @Override
            public java.util.Optional<byte[]> targetMetamodelContent() {
                return java.util.Optional.ofNullable(ecore);
            }
        };
    }

    @Test
    void aMigrationToANamedMetamodelRecordsItAndItsFile() {
        engine.provider().setMetamodel(P, "http://example.org/library/1.0.0");
        engine.provider().setMetamodelContent(P, new byte[] {1});
        maintenance.enter(P);
        byte[] ecore = {2, 3};
        migration.migrate(P, "trunk", toMetamodel("http://example.org/library/2.0.0", ecore), log);

        assertEquals("http://example.org/library/2.0.0", engine.provider().metamodel(P).orElseThrow());
        assertArrayEquals(ecore, engine.provider().metamodelContent(P).orElseThrow());
    }

    @Test
    void aMigrationWithNoFileClearsTheOldMetamodelsFile() {
        engine.provider().setMetamodel(P, "http://example.org/library/1.0.0");
        engine.provider().setMetamodelContent(P, new byte[] {1});
        maintenance.enter(P);
        migration.migrate(P, "trunk", toMetamodel("http://example.org/library/2.0.0", null), log);

        assertEquals("http://example.org/library/2.0.0", engine.provider().metamodel(P).orElseThrow());
        assertTrue(engine.provider().metamodelContent(P).isEmpty());
    }

    @Test
    void aMigrationThatNamesNoMetamodelLeavesTheRecordedOne() {
        engine.provider().setMetamodel(P, "http://example.org/library/1.0.0");
        maintenance.enter(P);
        migration.migrate(P, "trunk", new AttributeRenameMigration("title", "name"), log);

        assertEquals("http://example.org/library/1.0.0", engine.provider().metamodel(P).orElseThrow());
    }

    @Test
    void aCommitThatLandsWhileAMigrationRunsFailsTheMigrationAndIsKept() {
        maintenance.enter(P); // maintenance mode does not stop commits
        int before = engine.versionCount(P);
        MigrationStrategy racing = state -> {
            engine.commit(P, new ChangePackage(
                    List.of(new AttributeOperation(book, "title", "EMF", "EMF 2")), log), log);
            return new AttributeRenameMigration("title", "name").migrate(state);
        };

        assertThrows(IllegalStateException.class, () -> migration.migrate(P, "trunk", racing, log));
        assertEquals(before + 1, engine.versionCount(P)); // the commit, and no re-baseline over it
        Version head = engine.history(P, Branch.DEFAULT).get(engine.versionCount(P) - 1);
        assertEquals("EMF 2", engine.resolve(P, head.id()).element(book).getAttribute("title"));
    }
}
