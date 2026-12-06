package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@link Merger} under a project's reserved settings model (design note
 * {@code docs/design/reserved-settings-model.md}, verification steps 3, 4 and 5, and its joins and key rules).
 *
 * <p>Each test builds a <em>base</em> state, applies the local edits to a copy of it to make the workspace the merge
 * finds, and builds the incoming edits against another copy, so every old value and index is the one the server
 * would hold. The merger is the default one — fine-grained, the policy declaring nothing — so whatever order or key
 * semantics a merge shows came from the project's settings.
 */
class MergerHonoursProjectSettingsTest {

    private static final ModelElementId SHELF = ModelElementId.fromString("shelf");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private final Merger merger = new Merger();

    @Test
    void stepThree_rulesForDifferentFeaturesMergeCleanly() {
        InMemoryProject base = base(p -> SettingsEdits.setConflictPolicy(p, "ASK").apply(p));
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> SettingsEdits.addRule(p, "tags", "IGNORE", null, null));
        List<AbstractOperation> incoming = record(base.copy(),
                p -> SettingsEdits.addRule(p, "priority", null, null, "MAX"));

        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());
        assertTrue(r.isMerged(), "two admins adding rules for different features do not conflict");
        assertTrue(r.decisions().isEmpty());
        ProjectSettings merged = ProjectSettings.read(ws).orElseThrow();
        assertTrue(merged.ruleFor("tags").isPresent());
        assertTrue(merged.ruleFor("priority").isPresent());
    }

    @Test
    void stepFour_aConflictOnTheSettingsIsNeverSettledByARule() {
        InMemoryProject base = base(p -> SettingsEdits.addRule(p, "priority", null, null, "MAX").apply(p));
        ModelElementId rule = ProjectSettings.read(base).orElseThrow().rules().get(0).id();

        for (HeadlessMergePolicy byRule : List.<HeadlessMergePolicy>of(new PreferLocalPolicy(),
                new PreferIncomingPolicy(), new InteractiveMergePolicy(decision -> MergeChoice.ACCEPT_LOCAL))) {
            InMemoryProject ws = base.copy();
            List<AbstractOperation> local = record(ws, p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "MIN"));
            List<AbstractOperation> incoming = record(base.copy(),
                    p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "AND"));

            MergeResult r = merger.merge(ws, local, incoming, byRule);
            assertTrue(r.isAborted(), () -> byRule.getClass().getSimpleName() + " settled a settings conflict");
            assertEquals(1, r.decisions().size(), "the conflict is still reported, for an inbox to show");
            assertEquals("MIN", ws.element(rule).getAttribute(Settings.JOIN), "the workspace is untouched");
        }
    }

    @Test
    void stepFour_aPersonCanSettleIt() {
        InMemoryProject base = base(p -> SettingsEdits.addRule(p, "priority", null, null, "MAX").apply(p));
        ModelElementId rule = ProjectSettings.read(base).orElseThrow().rules().get(0).id();
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "MIN"));
        List<AbstractOperation> incoming = record(base.copy(),
                p -> SettingsEdits.setRuleAspect(p, rule, Settings.JOIN, "AND"));

        InteractiveMergePolicy person = new InteractiveMergePolicy(
                InteractiveMergePolicy.askingAPerson(decision -> MergeChoice.ACCEPT_INCOMING));
        MergeResult r = merger.merge(ws, local, incoming, person);
        assertTrue(r.isMerged());
        assertEquals(1, person.presented().size(), "the decision was put to the person");
        assertEquals("AND", ws.element(rule).getAttribute(Settings.JOIN));
    }

    @Test
    void stepFive_aLocalUnpushedKeyRuleDoesNotDecideItsOwnMerge() {
        // Locally, still pending: declare books keyed by isbn, and add a book with isbn X.
        InMemoryProject base = base(p -> { });
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws,
                p -> SettingsEdits.addRule(p, "books", null, "isbn", null),
                p -> addBook("b1", "978-X"));
        // Incoming: someone else added a different book with the same isbn.
        List<AbstractOperation> incoming = record(base.copy(), p -> addBook("b2", "978-X"));

        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());
        assertTrue(r.isMerged(), "the key rule is not committed, so it is not in force for this merge");
        assertTrue(r.decisions().isEmpty());
    }

    @Test
    void aCommittedKeyRuleRaisesTheConflictTheDefaultsDoNot() {
        InMemoryProject base = base(p -> SettingsEdits.addRule(p, "books", null, "isbn", null).apply(p));
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> addBook("b1", "978-X"));
        List<AbstractOperation> incoming = record(base.copy(), p -> addBook("b2", "978-X"));

        MergeResult r = merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy());
        assertTrue(r.isAborted(), "two different books with one isbn is a hard conflict once the key is committed");

        // The control: the same edits on a base without the rule merge cleanly, so the rule is what raised it.
        InMemoryProject plainBase = base(p -> { });
        InMemoryProject plainWs = plainBase.copy();
        List<AbstractOperation> plainLocal = record(plainWs, p -> addBook("b1", "978-X"));
        List<AbstractOperation> plainIncoming = record(plainBase.copy(), p -> addBook("b2", "978-X"));
        assertTrue(merger.merge(plainWs, plainLocal, plainIncoming, new AbortOnHardConflictPolicy()).isMerged());
    }

    @Test
    void aKeyRuleArrivingInTheIncomingSpanIsInForceForThatMerge() {
        InMemoryProject base = base(p -> { });
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> addBook("b1", "978-X"));
        List<AbstractOperation> incoming = record(base.copy(),
                p -> SettingsEdits.addRule(p, "books", null, "isbn", null),
                p -> addBook("b2", "978-X"));

        assertTrue(merger.merge(ws, local, incoming, new AbortOnHardConflictPolicy()).isAborted());
    }

    @Test
    void aCommittedJoinSettlesItsFeatureAheadOfTheCallersPolicy() {
        InMemoryProject base = base(p -> SettingsEdits.addRule(p, "priority", null, null, "MAX").apply(p));
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> new AttributeOperation(BOOK, "priority", 1, 5));
        List<AbstractOperation> incoming = record(base.copy(), p -> new AttributeOperation(BOOK, "priority", 1, 9));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());
        assertTrue(r.isMerged());
        assertEquals(9, ws.element(BOOK).getAttribute("priority"), "MAX keeps the greater value, not the local one");
    }

    @Test
    void theOverlayReachesAReservationBackedDetectorToo() {
        InMemoryProject base = base(p -> SettingsEdits.addRule(p, "books", null, "isbn", null).apply(p));
        InMemoryProject ws = base.copy();
        List<AbstractOperation> local = record(ws, p -> addBook("b1", "978-X"));
        List<AbstractOperation> incoming = record(base.copy(), p -> addBook("b2", "978-X"));

        Merger reservationBacked = new Merger(ConflictDetector.reservationBacked(FeatureConflictPolicy.defaults()));
        assertTrue(reservationBacked.merge(ws, local, incoming, new AbortOnHardConflictPolicy()).isAborted());
    }

    // ---- helpers ---------------------------------------------------------------

    /** A shelf holding one book (priority 1), with {@code setup} applied. */
    private static InMemoryProject base(Consumer<InMemoryProject> setup) {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(SHELF, "Shelf"));
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("priority", 1);
        p.addElement(book);
        setup.accept(p);
        return p;
    }

    /** Builds each edit against {@code project} as it stands, applies it, and returns the edits in order. */
    @SafeVarargs
    private static List<AbstractOperation> record(InMemoryProject project,
                                                  java.util.function.Function<InMemoryProject, AbstractOperation>... edits) {
        List<AbstractOperation> ops = new ArrayList<>();
        for (var edit : edits) {
            AbstractOperation op = edit.apply(project);
            op.apply(project);
            ops.add(op);
        }
        return ops;
    }

    private static AbstractOperation addBook(String id, String isbn) {
        ModelElementId bookId = ModelElementId.fromString(id);
        ModelElement book = ModelElement.create(bookId, "Book");
        book.setAttribute("isbn", isbn);
        return new CompositeOperation(List.of(
                new CreateDeleteOperation(book, false),
                new MultiReferenceOperation(SHELF, "books", true, 0, List.of(bookId))));
    }

    @Test
    void aProjectWithoutSettingsMergesExactlyAsBefore() {
        InMemoryProject ws = base(p -> { });
        List<AbstractOperation> local = record(ws, p -> new AttributeOperation(BOOK, "priority", 1, 5));
        List<AbstractOperation> incoming = record(base(p -> { }), p -> new AttributeOperation(BOOK, "priority", 1, 9));
        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());
        assertTrue(r.isMerged());
        assertEquals(5, ws.element(BOOK).getAttribute("priority"), "no settings, no join: the policy decides");
        assertFalse(ws.contains(Settings.SETTINGS_ROOT), "and merging creates no settings");
    }
}
