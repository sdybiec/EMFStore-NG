package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server's two rules for the reserved settings model (design note {@code docs/design/reserved-settings-model.md}):
 * a commit touching the settings needs {@code ADMIN} or is refused whole (verification step 6), and a commit that
 * would break the settings' invariants is refused with no state change (step 2).
 */
class ProjectSettingsCommitRulesTest {

    private static final String P = "proj";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "msg");

    private SessionManager sessions;
    private RepositoryService service;
    private SecuredRepositoryService secured;
    private SessionId alice;
    private SessionId bob;
    private Version v0;

    @BeforeEach
    void setUp() {
        sessions = new SessionManager(new InMemoryAuthenticationStrategy().addUser("alice", "pw").addUser("bob", "pw"));
        service = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        alice = sessions.login(new Credentials("alice", "pw")).id();
        bob = sessions.login(new Credentials("bob", "pw")).id();
        InMemoryProject initial = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Emma");
        initial.addElement(book);
        v0 = secured.share(alice, P, initial, log); // alice is ADMIN
        secured.grantRole(alice, P, "bob", Role.WRITER);
    }

    @Test
    void stepSix_aWriterIsRefusedTheWholeCommitAndAnAdminLandsIt() {
        AbstractOperation domainEdit = new AttributeOperation(BOOK, "title", "Emma", "Persuasion");
        AbstractOperation settingsEdit = SettingsEdits.setConflictPolicy(head(), "KEEP_THEIRS");
        ChangePackage mixed = new ChangePackage(List.of(domainEdit, settingsEdit), log);

        assertThrows(AccessDeniedException.class, () -> secured.commit(bob, P, "trunk", v0.id(), mixed, log));
        assertEquals(1, secured.getHistory(alice, P, "trunk").size(), "refused whole: not even the domain edit");
        assertEquals("Emma", head().element(BOOK).getAttribute("title"));

        assertDoesNotThrow(() -> secured.commit(bob, P, "trunk", v0.id(),
                new ChangePackage(List.of(domainEdit), log), log), "a writer's domain edit alone is fine");

        Version landed = secured.commit(alice, P, "trunk", secured.getHistory(alice, P, "trunk").get(1).id(),
                new ChangePackage(List.of(settingsEdit), log), log);
        assertEquals(Optional.of("KEEP_THEIRS"), ProjectSettings.read(head()).orElseThrow().policy());
        assertEquals(landed.id(), secured.getHistory(alice, P, "trunk").get(2).id());
    }

    @Test
    void stepSix_aWriterCannotReachARuleThroughADomainElementEither() {
        landAsAlice(SettingsEdits.addRule(head(), "books", null, "isbn", null));
        ModelElementId rule = ProjectSettings.read(head()).orElseThrow().rules().get(0).id();
        // Not an edit of the rule's own features, but an operation on the rule's id all the same.
        ChangePackage sneaky = new ChangePackage(List.of(new AttributeOperation(rule, "join", null, "MAX")), log);
        assertThrows(AccessDeniedException.class, () -> secured.commit(bob, P, "trunk", headId(), sneaky, log));
    }

    @Test
    void stepTwo_aDuplicateRuleIsRefusedAtCommit() {
        landAsAlice(SettingsEdits.addRule(head(), "books", null, "isbn", null));
        ChangePackage duplicate = new ChangePackage(List.of(
                SettingsEdits.addRule(head(), "books", "IGNORE", null, null)), log);
        ValidationException refused = assertThrows(ValidationException.class,
                () -> secured.commit(alice, P, "trunk", headId(), duplicate, log));
        assertTrue(refused.getMessage().contains("two rules for feature 'books'"), refused.getMessage());
        assertEquals(1, ProjectSettings.read(head()).orElseThrow().rules().size(), "no state change");
    }

    @Test
    void stepTwo_aRuleWithAJoinAndAKeyIsRefusedAtCommit() {
        ChangePackage both = new ChangePackage(List.of(
                SettingsEdits.addRule(head(), "priority", null, "isbn", "MAX")), log);
        ValidationException refused = assertThrows(ValidationException.class,
                () -> secured.commit(alice, P, "trunk", headId(), both, log));
        assertTrue(refused.getMessage().contains("sets a join and an order or key"), refused.getMessage());
        assertTrue(ProjectSettings.read(head()).isEmpty(), "the lazily created root was refused with the rule");
    }

    @Test
    void stepTwo_aSecondProjectSettingsIsRefusedAtCommit() {
        landAsAlice(SettingsEdits.setConflictPolicy(head(), "ASK"));
        ChangePackage second = new ChangePackage(List.of(new CreateDeleteOperation(
                new InMemoryModelElement(ModelElementId.fromString("settings:another"), Settings.PROJECT_SETTINGS),
                false)), log);
        ValidationException refused = assertThrows(ValidationException.class,
                () -> secured.commit(alice, P, "trunk", headId(), second, log));
        assertTrue(refused.getMessage().contains("a second ProjectSettings element"), refused.getMessage());
    }

    @Test
    void theCheckRunsOnTheStateTheCommitWouldProduceNotOnTheCommitAlone() {
        // Two admins add a rule for one feature concurrently. Each change is sound on its own base; the second,
        // rebased onto the first, would produce two rules for 'books' and is refused by invariant 1.
        // The root exists first: otherwise each change would create it, and the second would be refused as a
        // create of an element that exists -- by the structural validator, for a reason that is not this test's.
        landAsAlice(SettingsEdits.setConflictPolicy(head(), "ASK"));
        Project base = head();
        AbstractOperation first = SettingsEdits.addRule(base, "books", null, "isbn", null);
        AbstractOperation second = SettingsEdits.addRule(base, "books", "IGNORE", null, null);
        landAsAlice(first);
        ValidationException refused = assertThrows(ValidationException.class, () -> secured.commit(alice, P,
                "trunk", headId(), new ChangePackage(List.of(second), log), log));
        assertTrue(refused.getMessage().contains("two rules for feature 'books'"), refused.getMessage());
    }

    @Test
    void aCommitThatDoesNotTouchTheSettingsIsNeverChecked() {
        // A project whose settings are already broken (a state no commit could produce now, as from before the
        // check existed) still takes ordinary edits: the check is of a commit's effect on the settings.
        InMemoryModelElement stray = new InMemoryModelElement(ModelElementId.fromString("settings:old"),
                Settings.PROJECT_SETTINGS);
        service.share("legacy", projectWith(stray), log);
        assertDoesNotThrow(() -> service.commit("legacy", "trunk",
                service.getHistory("legacy", "trunk").get(0).id(),
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", "Emma", "Persuasion")), log),
                log, "bob"));
    }

    // ---- helpers ---------------------------------------------------------------

    private Project head() {
        return service.checkout(P, "trunk").project();
    }

    private com.humanfactor.emf.repository.version.VersionId headId() {
        List<Version> history = secured.getHistory(alice, P, "trunk");
        return history.get(history.size() - 1).id();
    }

    private void landAsAlice(AbstractOperation op) {
        secured.commit(alice, P, "trunk", headId(), new ChangePackage(List.of(op), log), log);
    }

    private static InMemoryProject projectWith(ModelElement extra) {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Emma");
        p.addElement(book);
        p.addElement(extra);
        return p;
    }
}
