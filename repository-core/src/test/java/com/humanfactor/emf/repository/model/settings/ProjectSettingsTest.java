package com.humanfactor.emf.repository.model.settings;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The reserved settings model's EMF-free core (design note {@code docs/design/reserved-settings-model.md}): the
 * reader, the edits the note's algebra table names, the commit-time invariants and the incoming-head rule.
 */
class ProjectSettingsTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    @Test
    void aProjectWithNoSettingsRootHasNoSettings() {
        InMemoryProject project = domain();
        assertEquals(Optional.empty(), ProjectSettings.read(project));
        assertEquals(List.of(), SettingsInvariants.check(project));
        assertFalse(project.contains(Settings.SETTINGS_ROOT), "reading must not create the root");
    }

    @Test
    void everyEditInTheAlgebraTableAppliesAndReverses() {
        InMemoryProject project = domain();
        InMemoryProject before = project.copy();

        AbstractOperation policy = SettingsEdits.setConflictPolicy(project, "KEEP_THEIRS");
        policy.apply(project);
        assertEquals(Optional.of("KEEP_THEIRS"), ProjectSettings.read(project).orElseThrow().policy());
        assertEquals(Settings.CURRENT_SCHEMA_VERSION, ProjectSettings.read(project).orElseThrow().schemaVersion(),
                "the first edit creates the root, with its schema version, inside its own composite");

        AbstractOperation add = SettingsEdits.addRule(project, "books", "IGNORE", "isbn", null);
        add.apply(project);
        ProjectSettings.FeatureRule rule = ProjectSettings.read(project).orElseThrow().ruleFor("books").orElseThrow();
        assertEquals("isbn", rule.key());
        assertTrue(rule.id().value().startsWith(Settings.RULE_ID_PREFIX));

        AbstractOperation changeKey = SettingsEdits.setRuleAspect(project, rule.id(), Settings.KEY, "title");
        changeKey.apply(project);
        assertEquals("title", ProjectSettings.read(project).orElseThrow().ruleFor("books").orElseThrow().key());

        AbstractOperation remove = SettingsEdits.removeRule(project, rule.id());
        remove.apply(project);
        assertEquals(List.of(), ProjectSettings.read(project).orElseThrow().rules());
        assertFalse(project.contains(rule.id()));
        assertEquals(List.of(), SettingsInvariants.check(project));

        for (AbstractOperation op : List.of(remove, changeKey, add, policy)) {
            op.reverse().apply(project);
        }
        assertEquals(before, project, "reversing every edit in order restores the project exactly");
    }

    @Test
    void everyEditTouchesTheSettingsSubtreeAndADomainEditDoesNot() {
        InMemoryProject project = domain();
        AbstractOperation add = SettingsEdits.addRule(project, "books", null, "isbn", null);
        assertTrue(Settings.touches(add));
        add.apply(project);
        ModelElementId ruleId = ProjectSettings.read(project).orElseThrow().rules().get(0).id();
        assertTrue(Settings.touches(SettingsEdits.setRuleAspect(project, ruleId, Settings.JOIN, null)));
        assertTrue(Settings.touches(SettingsEdits.removeRule(project, ruleId)));
        assertTrue(Settings.touches(SettingsEdits.setConflictPolicy(project, null)));

        assertFalse(Settings.touches(new AttributeOperation(BOOK, "title", "a", "b")));
        // A domain element pointing at a rule is reported: over-reporting is the safe direction for both callers.
        InMemoryModelElement pointer = new InMemoryModelElement(ModelElementId.fromString("p"), "Note");
        pointer.references("about").add(ruleId);
        assertTrue(Settings.touches(new CreateDeleteOperation(pointer, false)));
        assertTrue(Settings.touches(new CompositeOperation(List.of(
                new AttributeOperation(BOOK, "title", "a", "b"),
                new AttributeOperation(ruleId, Settings.KEY, null, "isbn")))));
    }

    @Test
    void invariantOneRefusesARuleWithNoFeatureAndTwoRulesForOneFeature() {
        InMemoryProject project = domain();
        SettingsEdits.addRule(project, "books", null, "isbn", null).apply(project);
        SettingsEdits.addRule(project, "books", "IGNORE", null, null).apply(project);
        assertViolation(project, "two rules for feature 'books'");

        InMemoryProject blank = domain();
        SettingsEdits.addRule(blank, "", null, null, "MAX").apply(blank);
        assertViolation(blank, "names no feature");
    }

    @Test
    void invariantTwoRefusesARuleThatSetsAJoinAndAnOrderOrKey() {
        InMemoryProject withKey = domain();
        SettingsEdits.addRule(withKey, "priority", null, "isbn", "MAX").apply(withKey);
        assertViolation(withKey, "sets a join and an order or key");

        InMemoryProject withOrder = domain();
        SettingsEdits.addRule(withOrder, "priority", "IGNORE", null, "MAX").apply(withOrder);
        assertViolation(withOrder, "sets a join and an order or key");
    }

    @Test
    void invariantThreeRefusesAKeyThatIsNotAFeatureName() {
        InMemoryProject project = domain();
        SettingsEdits.addRule(project, "books", null, "is bn", null).apply(project);
        assertViolation(project, "which is not a feature name");
        assertTrue(SettingsInvariants.isFeatureName("_isbn2"));
        assertFalse(SettingsInvariants.isFeatureName("2isbn"));
        assertFalse(SettingsInvariants.isFeatureName(""));
    }

    @Test
    void invariantFourRefusesASecondProjectSettingsAndOneAtTheWrongId() {
        InMemoryProject project = domain();
        SettingsEdits.setConflictPolicy(project, "ASK").apply(project);
        project.addElement(new InMemoryModelElement(ModelElementId.fromString("settings:other"),
                Settings.PROJECT_SETTINGS));
        assertViolation(project, "a second ProjectSettings element");

        InMemoryProject wrongType = domain();
        wrongType.addElement(new InMemoryModelElement(Settings.SETTINGS_ROOT, "Book"));
        assertViolation(wrongType, "not a ProjectSettings");
    }

    @Test
    void aRuleOutsideTheNamespaceAndAnUnknownLiteralAreRefused() {
        InMemoryProject project = domain();
        SettingsEdits.setConflictPolicy(project, "ASK").apply(project);
        InMemoryModelElement stray = new InMemoryModelElement(ModelElementId.fromString("r1"), Settings.FEATURE_RULE);
        stray.setAttribute(Settings.FEATURE, "books");
        project.addElement(stray);
        new MultiReferenceOperation(Settings.SETTINGS_ROOT, Settings.RULES, true, 0, List.of(stray.id()))
                .apply(project);
        assertViolation(project, "outside the settings:rule: id namespace");

        InMemoryProject literal = domain();
        SettingsEdits.setConflictPolicy(literal, "ASK").apply(literal);
        new AttributeOperation(Settings.SETTINGS_ROOT, Settings.CONFLICT_POLICY, "ASK", "SOMETIMES").apply(literal);
        assertViolation(literal, "not one of [ASK, KEEP_MINE, KEEP_THEIRS, LAST_WRITE_WINS]");
    }

    @Test
    void theOverlayBeatsTheBasePolicyFeatureByFeatureAndOnlyThere() {
        InMemoryProject project = domain();
        SettingsEdits.addRule(project, "tags", "IGNORE", null, null).apply(project);
        SettingsEdits.addRule(project, "books", "SIGNIFICANT", "isbn", null).apply(project);
        SettingsEdits.addRule(project, "priority", null, null, "MAX").apply(project);
        ProjectSettings settings = ProjectSettings.read(project).orElseThrow();

        FeatureConflictPolicy base = FeatureConflictPolicy.builder()
                .unordered("books").keyedBy("writers", "name").build();
        FeatureConflictPolicy overlaid = settings.overlay(base);
        assertFalse(overlaid.isOrdered("tags"), "a rule relaxes");
        assertTrue(overlaid.isOrdered("books"), "a rule beats the base's derivation");
        assertEquals(Optional.of("isbn"), overlaid.uniqueKey("books"));
        assertEquals(Optional.of("name"), overlaid.uniqueKey("writers"), "a feature with no rule keeps the base's");
        assertTrue(overlaid.isOrdered("anything"));
        assertEquals(Map.of("priority", "MAX"), settings.joinKinds());
        assertTrue(settings.declaresKeys());
        assertTrue(settings.declaresDetectionRules());
    }

    @Test
    void theSettingsAtTheIncomingHeadIgnoreLocalPendingEdits() {
        InMemoryProject base = domain();
        SettingsEdits.setConflictPolicy(base, "ASK").apply(base);

        // Locally, still pending: loosen the policy to KEEP_MINE.
        InMemoryProject workspace = base.copy();
        AbstractOperation localLoosening = SettingsEdits.setConflictPolicy(workspace, "KEEP_MINE");
        localLoosening.apply(workspace);
        AbstractOperation localDomain = new AttributeOperation(BOOK, "title", "Emma", "Persuasion");
        localDomain.apply(workspace);

        // Incoming from the server: a key rule, committed by someone else.
        InMemoryProject head = base.copy();
        AbstractOperation incomingRule = SettingsEdits.addRule(head, "books", null, "isbn", null);

        ProjectSettings atHead = ProjectSettings.atIncomingHead(workspace,
                List.of(localLoosening, localDomain), List.of(incomingRule)).orElseThrow();
        assertEquals(Optional.of("ASK"), atHead.policy(), "the local, unpushed loosening is not in force");
        assertEquals("isbn", atHead.ruleFor("books").orElseThrow().key(), "the committed incoming rule is");
        assertEquals(Optional.of("KEEP_MINE"), ProjectSettings.read(workspace).orElseThrow().policy(),
                "and the workspace itself was not touched by the computation");
    }

    @Test
    void whenNeitherSideTouchesTheSettingsTheHeadSettingsAreTheWorkspaces() {
        InMemoryProject workspace = domain();
        SettingsEdits.setConflictPolicy(workspace, "KEEP_THEIRS").apply(workspace);
        AbstractOperation local = new AttributeOperation(BOOK, "title", "Emma", "Persuasion");
        AbstractOperation incoming = new AttributeOperation(BOOK, "pages", 100, 200);
        assertEquals(ProjectSettings.read(workspace),
                ProjectSettings.atIncomingHead(workspace, List.of(local), List.of(incoming)));
        assertEquals(Optional.empty(), ProjectSettings.atIncomingHead(domain(), List.of(local), List.of(incoming)));
    }

    private static InMemoryProject domain() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", "Emma");
        project.addElement(book);
        return project;
    }

    private static void assertViolation(Project project, String fragment) {
        List<String> violations = SettingsInvariants.check(project);
        assertTrue(violations.stream().anyMatch(v -> v.contains(fragment)),
                "expected a violation containing \"" + fragment + "\", got " + violations);
    }
}
