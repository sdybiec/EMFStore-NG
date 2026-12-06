package com.humanfactor.emf.repository.it.conflict;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.settings.SettingsFacade;
import com.humanfactor.emf.repository.clientkit.host.InMemoryKeyValueStore;
import com.humanfactor.emf.repository.clientkit.host.Logger;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicyManager;
import com.humanfactor.emf.repository.clientkit.merge.PolicyMerge;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reserved settings model between two clients and a real server (design note
 * {@code docs/design/reserved-settings-model.md}): which policy an automatic resolution uses, and the rule that a
 * conflict on the settings themselves goes to a person. Verification steps 4 and 5, through the same seam a
 * Workbench's auto-drain uses — {@link ConflictPolicyManager#resolve} over a {@link ControllerSyncGateway}.
 *
 * <p>Client A works through a gateway; "someone else" is a direct commit to the server, which is all a second
 * client's push amounts to from A's side. A's installation prefers {@code KEEP_MINE} throughout, so every outcome
 * that is not "keep mine" is the project's settings overriding it.
 */
class ProjectSettingsAcrossClientsTest {

    private static final String P = "P";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("someone", Instant.EPOCH, "elsewhere");

    private RepositoryService server;
    private ConflictPolicyManager installation;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Emma");
        initial.addElement(book);
        server.share(P, initial, LOG);
        installation = new ConflictPolicyManager(new InMemoryKeyValueStore(), new InMemoryKeyValueStore(),
                Logger.noop());
        installation.setPolicy(P, ConflictPolicy.KEEP_MINE);
    }

    @Test
    void stepFour_aSettingsConflictIsDeferredToAPersonWhateverTheBlanketPolicy() {
        commitElsewhere(p -> SettingsEdits.addRule(p, "priority", null, null, "MAX"));
        ModelElementId rule = ProjectSettings.read(head()).orElseThrow().rules().get(0).id();
        Client a = checkout();
        a.settings.setRuleAspect(rule, Settings.JOIN, "MIN");          // A, offline
        commitElsewhere(p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "AND"));   // someone else

        assertTrue(a.gateway.update().isConflict());
        PolicyMerge.Result result = installation.resolve(a.gateway, P, a.space.baseVersion().value());

        assertTrue(result.isDeferred(), "KEEP_MINE is installed, and still a person must answer: " + result);
        assertEquals("MIN", a.space.project().element(rule).getAttribute(Settings.JOIN), "untouched");

        UpdateResult answered = a.gateway.resolveWith(
                InteractiveMergePolicy.askingAPerson(decision -> MergeChoice.ACCEPT_INCOMING));
        assertEquals(UpdateResult.Status.MERGED, answered.status(), answered.toString());
        assertEquals("AND", a.space.project().element(rule).getAttribute(Settings.JOIN), "the person's answer");
    }

    @Test
    void stepFour_headlessTheSyncAbortsWithTheWorkspaceUntouched() {
        commitElsewhere(p -> SettingsEdits.addRule(p, "priority", null, null, "MAX"));
        ModelElementId rule = ProjectSettings.read(head()).orElseThrow().rules().get(0).id();
        Client a = checkout();
        a.settings.setRuleAspect(rule, Settings.JOIN, "MIN");
        commitElsewhere(p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "AND"));

        // A headless client answering by rule, through the very seam PolicyMerge uses: refused by the Merger.
        UpdateResult byRule = a.gateway.resolveWith(decision -> MergeChoice.ACCEPT_LOCAL);
        assertTrue(byRule.isConflict(), byRule.toString());
        assertEquals("MIN", a.space.project().element(rule).getAttribute(Settings.JOIN));
    }

    @Test
    void theCommittedPolicyArrivingInTheIncomingSpanBeatsTheInstallationsChoice() {
        Client a = checkout();
        a.edit(new AttributeOperation(BOOK, "title", "Emma", "Mansfield Park"));        // A, offline
        commitElsewhere(p -> SettingsEdits.setConflictPolicy(p, "KEEP_THEIRS"));        // someone sets the policy
        commitElsewhere(p -> new AttributeOperation(BOOK, "title", "Emma", "Persuasion")); // and edits the title

        assertTrue(a.gateway.update().isConflict());
        assertEquals(Optional.of("KEEP_THEIRS"), a.gateway.projectSettings().flatMap(ProjectSettings::policy),
                "A's base has no settings at all; the head it failed to reach does, and that is what a merge uses");
        assertEquals(ConflictPolicy.KEEP_THEIRS, installation.effectivePolicy(P, a.gateway.projectSettings()));

        PolicyMerge.Result result = installation.resolve(a.gateway, P, a.space.baseVersion().value());
        assertTrue(result.isResolved(), result.toString());
        assertEquals("Persuasion", a.space.project().element(BOOK).getAttribute("title"),
                "the project's KEEP_THEIRS, not the installation's KEEP_MINE");
    }

    @Test
    void stepFive_aLocalUnpushedPolicyChangeDoesNotDecideItsOwnSync() {
        commitElsewhere(p -> SettingsEdits.setConflictPolicy(p, "ASK"));
        Client a = checkout();
        a.settings.setConflictPolicy("KEEP_MINE");                                       // unpushed loosening
        a.edit(new AttributeOperation(BOOK, "title", "Emma", "Mansfield Park"));
        commitElsewhere(p -> new AttributeOperation(BOOK, "title", "Emma", "Persuasion"));

        assertTrue(a.gateway.update().isConflict());
        assertEquals(Optional.of("KEEP_MINE"), a.settings.current().flatMap(ProjectSettings::policy));
        assertEquals(Optional.of("ASK"), a.gateway.projectSettings().flatMap(ProjectSettings::policy));

        PolicyMerge.Result result = installation.resolve(a.gateway, P, a.space.baseVersion().value());
        assertTrue(result.isDeferred(), "the committed ASK is in force, not the pending KEEP_MINE: " + result);
    }

    @Test
    void stepEight_aProjectWithNoSettingsResolvesByTheInstallationsChoiceAsBefore() {
        Client a = checkout();
        a.edit(new AttributeOperation(BOOK, "title", "Emma", "Mansfield Park"));
        commitElsewhere(p -> new AttributeOperation(BOOK, "title", "Emma", "Persuasion"));

        assertTrue(a.gateway.update().isConflict());
        assertEquals(Optional.empty(), a.gateway.projectSettings());
        PolicyMerge.Result result = installation.resolve(a.gateway, P, a.space.baseVersion().value());
        assertTrue(result.isResolved());
        assertEquals("Mansfield Park", a.space.project().element(BOOK).getAttribute("title"), "KEEP_MINE, as before");
    }

    /** The docs site's example (Conflicts and merging, "Settings that belong to the project"), run for real. */
    @Test
    void theDocsSiteExampleRecordsAndPushesTheProjectsSettings() {
        Client a = checkout();
        SettingsFacade settings = a.settings();
        // docs:start project-settings
        settings.setConflictPolicy("KEEP_THEIRS");
        settings.addRule("books", null, "isbn", null); // no two books may share an isbn
        // docs:end project-settings
        assertTrue(a.gateway.commit(LOG).isCommitted());

        ProjectSettings shared = ProjectSettings.read(head()).orElseThrow();
        assertEquals(Optional.of("KEEP_THEIRS"), shared.policy());
        assertEquals("isbn", shared.ruleFor("books").orElseThrow().key());
    }

    // ---- helpers ---------------------------------------------------------------

    /** One client: a working copy at the server's head, its gateway, and its settings facade. */
    private record Client(ProjectSpace space, ControllerSyncGateway gateway, SettingsFacade settings) {
        void edit(AbstractOperation op) {
            op.apply(space.project());
            space.record(op);
        }
    }

    private Client checkout() {
        CheckoutResult checkout = server.checkout(P, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(P, checkout.project(), checkout.version());
        return new Client(space, new ControllerSyncGateway(server, space, (projectId, branch) -> List.of()),
                new SettingsFacade(space));
    }

    private Project head() {
        return server.checkout(P, Branch.DEFAULT).project();
    }

    /** Commits one edit, built against the server's head, as another client's push would land it. */
    private void commitElsewhere(Function<Project, AbstractOperation> edit) {
        CheckoutResult at = server.checkout(P, Branch.DEFAULT);
        server.commit(P, Branch.DEFAULT, at.version(), new ChangePackage(List.of(edit.apply(at.project())), LOG), LOG);
    }
}
