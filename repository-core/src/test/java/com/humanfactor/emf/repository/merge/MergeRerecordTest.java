package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Phase-2 re-recording ({@link MergeRerecord}, spec §9.3): the merger rebuilds the kept local operations well-formed
 * against the rebased state, so the committed merge package is <b>cleanly invertible</b> (design-note finding #3).
 * Each test also checks the load-bearing property directly — reversing {@code mergedPending} on the post-incoming head
 * restores that head — which is what makes reversing the whole accepted history restore the base.
 */
class MergeRerecordTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final Merger merger = new Merger();

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement b = ModelElement.create(book, "Book");
        b.setAttribute("title", "orig");
        p.addElement(b);
        p.addElement(ModelElement.create(author, "Author"));
        return p;
    }

    private InMemoryProject head(List<AbstractOperation> incoming) {
        InMemoryProject h = base();
        for (AbstractOperation op : incoming) {
            op.apply(h);
        }
        return h;
    }

    /** Reversing mergedPending on the post-incoming head must restore that head exactly (clean invertibility). */
    private void assertReversesToHead(List<AbstractOperation> incoming, List<AbstractOperation> mergedPending) {
        InMemoryProject h = head(incoming);
        InMemoryProject rebuilt = head(incoming);
        for (AbstractOperation op : mergedPending) {
            op.apply(rebuilt);
        }
        for (int i = mergedPending.size() - 1; i >= 0; i--) {
            mergedPending.get(i).reverse().apply(rebuilt);
        }
        assertEquals(h, rebuilt, "reversing mergedPending did not restore the head it was committed onto");
    }

    @Test
    void aRebasedAttributeSetIsReRecordedWithTheCorrectOldValue() {
        List<AbstractOperation> local = new ArrayList<>(List.of(new AttributeOperation(book, "title", "orig", "local")));
        List<AbstractOperation> incoming = List.of(new AttributeOperation(book, "title", "orig", "incoming"));
        InMemoryProject ws = base();
        local.forEach(op -> op.apply(ws));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        // The stale old="orig" is corrected to the value it now sits on, "incoming" — so the op is invertible.
        assertEquals(List.of(new AttributeOperation(book, "title", "incoming", "local")), r.mergedPending());
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aRedundantReferenceAddIsDroppedAsSetUnion() {
        // Base: book.tags = []. Both sides add the same target (author) to the unique reference. The incoming add
        // already put author there, so the rebasing side's add is redundant on a unique reference — keeping it would
        // duplicate author (and its reverse would remove the surviving one), so it is dropped. The references converge
        // to a single occurrence [author] (set-union), and the merge history stays invertible.
        InMemoryProject ws = base();
        AbstractOperation addLocal = new MultiReferenceOperation(book, "tags", true, 0, List.of(author));
        List<AbstractOperation> local = new ArrayList<>(List.of(addLocal));
        addLocal.apply(ws); // ws: book.tags = [author]
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", true, 0, List.of(author)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.mergedPending().isEmpty(),
                "the redundant same-value add is dropped — references are unique (set-union), not [author, author]");
        assertEquals(List.of(author), ws.element(book).references("tags"),
                "the reference holds a single occurrence");
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aRedundantUniqueAttributeAddIsDroppedAsSetUnion() {
        // Base: book.keywords = []. Both sides add the same value to a UNIQUE attribute (unique=true). The incoming add
        // already put "emf" there, so the rebasing side's add is redundant on a set — keeping it would duplicate the
        // value (and its reverse would remove the survivor), so it is dropped. The values converge to a single "emf"
        // (set-union), exactly as a unique reference does; the merge history stays invertible.
        InMemoryProject ws = base();
        AbstractOperation addLocal = new MultiAttributeOperation(book, "keywords", true, 0, List.of("emf"), true);
        List<AbstractOperation> local = new ArrayList<>(List.of(addLocal));
        addLocal.apply(ws); // ws: book.keywords = ["emf"]
        List<AbstractOperation> incoming =
                List.of(new MultiAttributeOperation(book, "keywords", true, 0, List.of("emf"), true));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.mergedPending().isEmpty(),
                "the redundant same-value add is dropped — the attribute is unique (set-union), not [emf, emf]");
        assertEquals(List.of("emf"), ws.element(book).attributeValues("keywords"),
                "the unique attribute holds a single occurrence");
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aRedundantBagAttributeAddIsKept() {
        // The same scenario on a NON-unique attribute (unique=false, the default): an attribute is a bag, so the
        // rebasing side's add is NOT redundant — both occurrences are kept, converging to ["tag", "tag"]. This is the
        // behavioural difference the flag encodes: references and unique attributes set-union; bags accumulate.
        InMemoryProject ws = base();
        AbstractOperation addLocal = new MultiAttributeOperation(book, "notes", true, 0, List.of("tag"));
        List<AbstractOperation> local = new ArrayList<>(List.of(addLocal));
        addLocal.apply(ws); // ws: book.notes = ["tag"]
        List<AbstractOperation> incoming = List.of(new MultiAttributeOperation(book, "notes", true, 0, List.of("tag")));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertEquals(1, r.mergedPending().size(), "the bag keeps the second add");
        assertEquals(List.of("tag", "tag"), ws.element(book).attributeValues("notes"),
                "a non-unique attribute accumulates duplicates");
        assertReversesToHead(incoming, r.mergedPending());
    }

    @Test
    void aDoubleRemoveDropsTheRedundantLocalRemove() {
        // Base: book.tags = [author]. Both sides remove author. The local remove is a no-op after the incoming remove;
        // keeping it would make the merge history un-invertible (its reverse re-adds author), so it is dropped.
        InMemoryProject ws = base();
        ws.element(book).references("tags").add(author);
        AbstractOperation removeLocal = new MultiReferenceOperation(book, "tags", false, 0, List.of(author));
        List<AbstractOperation> local = new ArrayList<>(List.of(removeLocal));
        removeLocal.apply(ws); // ws: book.tags = []
        List<AbstractOperation> incoming = List.of(new MultiReferenceOperation(book, "tags", false, 0, List.of(author)));

        MergeResult r = merger.merge(ws, local, incoming, new PreferLocalPolicy());

        assertTrue(r.mergedPending().isEmpty(),
                "the redundant local remove is dropped — keeping it would re-add author on reverse");
        assertTrue(ws.element(book).references("tags").isEmpty());
    }

    // ---- Normalizing a single operation ---------------------------------------------------------------------------
    //
    // The cases above reach the normalizer through a merge, which is the realistic route but only ever hands it
    // operations whose values are distinct and whose composites keep at least one live sub-op. These drive
    // MergeRerecord directly with the shapes a merge fixture does not produce: an operation carrying the same value
    // twice, and a composite every sub-op of which normalizes away.

    @Test
    void aUniqueReferenceAddCarryingTheSameTargetTwiceIsDedupedWithinTheOperation() {
        // Distinct from the redundant-add case above: the reference does NOT already hold author, so trimming against
        // current state removes nothing. The duplicate is inside the operation's own value list, and a unique
        // reference cannot hold a target twice — keeping both would make the reverse remove an occurrence that the
        // apply never added.
        InMemoryProject ws = base();
        AbstractOperation op = new MultiReferenceOperation(book, "tags", true, 0, List.of(author, author));

        AbstractOperation normalized = MergeRerecord.normalizeAndApply(op, ws);

        assertEquals(new MultiReferenceOperation(book, "tags", true, 0, List.of(author)), normalized);
        assertEquals(List.of(author), ws.element(book).references("tags"), "one occurrence, not two");
        assertReverses(normalized, ws);
    }

    @Test
    void aUniqueAttributeAddCarryingTheSameValueTwiceIsDedupedWithinTheOperation() {
        InMemoryProject ws = base();
        AbstractOperation op = new MultiAttributeOperation(book, "keywords", true, 0, List.of("emf", "emf"), true);

        AbstractOperation normalized = MergeRerecord.normalizeAndApply(op, ws);

        assertEquals(new MultiAttributeOperation(book, "keywords", true, 0, List.of("emf"), true), normalized);
        assertEquals(List.of("emf"), ws.element(book).attributeValues("keywords"), "a set holds one occurrence");
        assertReverses(normalized, ws);
    }

    @Test
    void aBagAttributeAddKeepsAValueCarriedTwice() {
        // The same operation shape on a NON-unique attribute: a bag is allowed to hold the value twice, so nothing is
        // trimmed. This is what makes the dedupe above a property of uniqueness rather than of the normalizer.
        InMemoryProject ws = base();
        AbstractOperation op = new MultiAttributeOperation(book, "notes", true, 0, List.of("tag", "tag"));

        AbstractOperation normalized = MergeRerecord.normalizeAndApply(op, ws);

        assertEquals(op, normalized);
        assertEquals(List.of("tag", "tag"), ws.element(book).attributeValues("notes"));
    }

    @Test
    void aCompositeWhoseEverySubOperationDropsIsItselfDropped() {
        // Base already holds both values, so each sub-op is a redundant add on a unique feature and normalizes to
        // null. The composite is then empty, and an empty composite must be dropped rather than committed — it would
        // re-commit as a redundant empty version.
        InMemoryProject ws = base();
        ws.element(book).references("tags").add(author);
        ws.element(book).attributeValues("keywords").add("emf");

        AbstractOperation composite = new CompositeOperation(List.of(
                new MultiReferenceOperation(book, "tags", true, 0, List.of(author)),
                new MultiAttributeOperation(book, "keywords", true, 0, List.of("emf"), true)));

        assertNull(MergeRerecord.normalizeAndApply(composite, ws), "an empty composite is dropped, not committed");
        assertEquals(List.of(author), ws.element(book).references("tags"), "and nothing was applied");
        assertEquals(List.of("emf"), ws.element(book).attributeValues("keywords"));
    }

    @Test
    void aCompositeKeepingOneLiveSubOperationSurvivesWithOnlyThatOne() {
        // The boundary of the case above: one sub-op is redundant and drops, the other is real. The composite must
        // survive carrying only the live sub-op — dropping the whole composite would lose a real edit.
        InMemoryProject ws = base();
        ws.element(book).references("tags").add(author);

        AbstractOperation composite = new CompositeOperation(List.of(
                new MultiReferenceOperation(book, "tags", true, 0, List.of(author)),   // redundant → drops
                new AttributeOperation(book, "title", "orig", "renamed")));            // real → kept

        AbstractOperation normalized = MergeRerecord.normalizeAndApply(composite, ws);

        assertEquals(new CompositeOperation(List.of(new AttributeOperation(book, "title", "orig", "renamed"))),
                normalized);
        assertEquals("renamed", ws.element(book).getAttribute("title"));
    }

    /** A normalized operation must invert exactly on the state it was applied to. */
    private void assertReverses(AbstractOperation normalized, InMemoryProject after) {
        InMemoryProject expected = base();
        normalized.reverse().apply(after);
        assertEquals(expected, after, "reversing the normalized operation did not restore the state before it");
    }
}
