package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.api.ValidationException;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitValidatorTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId ghost = ModelElementId.fromString("ghost");
    private final LogMessage log = new LogMessage("u", Instant.EPOCH, "m");

    private InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage cp(AbstractOperation... ops) {
        return new ChangePackage(List.of(ops), log);
    }

    @Test
    void acceptsOperationsOnExistingElements() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new AttributeOperation(book, "title", null, "EMF"))));
    }

    @Test
    void acceptsCreateThenUse() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(ModelElement.create(ghost, "Note"), false),
                        new AttributeOperation(ghost, "text", null, "hi"))));
    }

    @Test
    void rejectsUseBeforeCreate() {
        assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(),
                cp(new AttributeOperation(ghost, "text", null, "hi")))); // ghost never created
    }

    @Test
    void rejectsDeleteOfUnknownElement() {
        assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(ModelElement.create(ghost, "Note"), true))));
    }

    /**
     * The mirror of {@link #rejectsDeleteOfUnknownElement()}, which was missing until 2026-09-16.
     *
     * <p>The create branch registered unconditionally, so a package creating an element the base state already
     * holds was accepted. The damage is not a confusing error — it is that the accepted history then carries
     * two creates for one id, each with whatever containment it brought, and both survive. A power-cut soak
     * reached exactly that and the head came out holding one element in two containers, which reads like a
     * merge defect and is not one.
     */
    @Test
    void rejectsCreateOfAnElementThatAlreadyExists() {
        ValidationException refused = assertThrows(ValidationException.class,
                () -> new CommitValidator().validate(base(),
                        cp(new CreateDeleteOperation(ModelElement.create(book, "Book"), false))));
        assertTrue(refused.getMessage().contains("create of existing element"), refused.getMessage());
        assertTrue(refused.getMessage().contains("book"), "the message must name the id: " + refused.getMessage());
    }

    /** Twice in one package is the same violation, and the base state need not be involved at all. */
    @Test
    void rejectsTheSameElementCreatedTwiceInOnePackage() {
        assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(ModelElement.create(ghost, "Note"), false),
                        new CreateDeleteOperation(ModelElement.create(ghost, "Note"), false))));
    }

    /**
     * Delete-then-create of one id in a single package stays legal, and this is the case a naive "has this id
     * ever appeared?" rule would break. The element genuinely does not exist at the moment the create runs, so
     * the package is representable and the server must take it.
     */
    @Test
    void acceptsDeleteThenCreateOfTheSameId() {
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(ModelElement.create(book, "Book"), true),
                        new CreateDeleteOperation(ModelElement.create(book, "Book"), false))));
    }

    /** And a subtree create of elements none of which exist is untouched by the new rule. */
    @Test
    void acceptsASubtreeCreateOfWhollyNewElements() {
        ModelElementId child = ModelElementId.fromString("child");
        assertDoesNotThrow(() -> new CommitValidator().validate(base(),
                cp(new CreateDeleteOperation(
                        List.of(ModelElement.create(ghost, "Note"), ModelElement.create(child, "Note")), false))));
    }

    /**
     * A reparent names three elements and the boundary must check all three.
     *
     * <p>{@code modelElementId()} answers with the child — this operation's pairing key, not an element it
     * writes — so reading it alone let a move into or out of an element that does not exist through the gate.
     * Harmless to the stored state, because {@code ReparentOperation.apply} no-ops when either end is missing,
     * and that is exactly the problem: the server accepted a package that silently did nothing, which is what
     * use-before-create exists to refuse.
     */
    @Test
    void rejectsAReparentNamingAParentThatDoesNotExist() {
        assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(),
                cp(new ReparentOperation(book, ghost, "parts", 0, book, "parts", 0))),
                "the old parent does not exist");
        assertThrows(ValidationException.class, () -> new CommitValidator().validate(base(),
                cp(new ReparentOperation(book, book, "parts", 0, ghost, "parts", 0))),
                "and neither does the new one");
    }

    /**
     * The ordinary client sequence stays legal, and it is the one a naive rule breaks: move a child out of a
     * parent, then delete that parent. The parent is still present when the reparent is checked, because the
     * walk tracks {@code present} in operation order rather than against the final state.
     */
    @Test
    void acceptsAReparentFollowedByADeleteOfTheParentItLeft() {
        ModelElementId child = ModelElementId.fromString("child");
        ModelElementId other = ModelElementId.fromString("other");
        InMemoryProject base = base();
        base.addElement(ModelElement.create(child, "Note"));
        base.addElement(ModelElement.create(other, "Box"));

        assertDoesNotThrow(() -> new CommitValidator().validate(base,
                cp(new ReparentOperation(child, book, "parts", 0, other, "parts", 0),
                        new CreateDeleteOperation(ModelElement.create(book, "Book"), true))));
    }

    @Test
    void rejectsOversizedChangePackage() {
        CommitValidator small = new CommitValidator(2);
        assertThrows(ValidationException.class, () -> small.validate(base(),
                cp(new AttributeOperation(book, "a", null, "1"),
                        new AttributeOperation(book, "b", null, "2"),
                        new AttributeOperation(book, "c", null, "3"))));
    }
}
