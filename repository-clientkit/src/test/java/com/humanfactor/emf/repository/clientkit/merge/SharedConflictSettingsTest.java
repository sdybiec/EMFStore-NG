package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.settings.SettingsFacade;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The "share these conflict settings with the project" offer (docs/design/reserved-settings-model.md, Migration). */
class SharedConflictSettingsTest {

    private static final Map<String, RegisterJoin> JOINS = Map.of("priority", RegisterJoin.MAX);

    @Test
    void onlyAnAdminIsOffered() {
        for (Role role : new Role[] {Role.READER, Role.WRITER, null}) {
            assertEquals(Optional.empty(),
                    SharedConflictSettings.offer(role, Optional.empty(), ConflictPolicy.KEEP_THEIRS, JOINS),
                    "a push of the result needs ADMIN, so " + role + " is offered nothing");
        }
    }

    @Test
    void aProjectWithoutSettingsIsOfferedThisInstallationsPolicyAndJoins() {
        SharedConflictSettings.Offer offer = SharedConflictSettings
                .offer(Role.ADMIN, Optional.empty(), ConflictPolicy.KEEP_THEIRS, JOINS).orElseThrow();
        assertEquals(Optional.of(ConflictPolicy.KEEP_THEIRS), offer.policy());
        assertEquals(JOINS, offer.joins());
        assertTrue(offer.describe().contains("Keep theirs") && offer.describe().contains("'priority'"),
                offer.describe());
    }

    @Test
    void nothingIsOfferedThatWouldOnlyRestateTheDefault() {
        assertEquals(Optional.empty(),
                SharedConflictSettings.offer(Role.ADMIN, Optional.empty(), ConflictPolicy.ASK, Map.of()));
    }

    @Test
    void whatTheProjectAlreadySaysIsNeitherOfferedNorOverwritten() {
        InMemoryProject project = new InMemoryProject();
        SettingsEdits.setConflictPolicy(project, "KEEP_THEIRS").apply(project);
        SettingsEdits.addRule(project, "priority", null, null, "MIN").apply(project);
        Optional<ProjectSettings> committed = ProjectSettings.read(project);

        assertEquals(Optional.empty(), SharedConflictSettings.offer(Role.ADMIN, committed,
                ConflictPolicy.KEEP_THEIRS, JOINS), "same policy, and the project's own priority rule stands");

        SharedConflictSettings.Offer offer = SharedConflictSettings.offer(Role.ADMIN, committed,
                ConflictPolicy.KEEP_MINE, Map.of("priority", RegisterJoin.MAX, "done", RegisterJoin.OR)).orElseThrow();
        assertEquals(Optional.of(ConflictPolicy.KEEP_MINE), offer.policy());
        assertEquals(Map.of("done", RegisterJoin.OR), offer.joins(), "only the feature the project has no rule for");
    }

    @Test
    void sharingRecordsOnePendingChangeThatIsNotInForceUntilCommitted() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        ProjectSpace space = new ProjectSpace("P", project, VersionId.of("v1"));
        SharedConflictSettings.Offer offer = SharedConflictSettings
                .offer(Role.ADMIN, Optional.empty(), ConflictPolicy.KEEP_THEIRS, JOINS).orElseThrow();

        SharedConflictSettings.share(space, offer);

        assertEquals(1, space.pendingOperations().size(), "one change, so it is pushed or refused as one");
        assertTrue(Settings.touches(space.pendingOperations().get(0)));
        SettingsFacade settings = new SettingsFacade(space);
        assertEquals(Optional.of("KEEP_THEIRS"), settings.current().flatMap(ProjectSettings::policy));
        assertEquals("MAX", settings.current().orElseThrow().ruleFor("priority").orElseThrow().join());
        assertEquals(Optional.empty(), settings.committed(), "pending, so no merge uses it yet");
    }
}
