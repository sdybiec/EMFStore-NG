package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.api.ValidationException;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    @Test
    void rejectsOversizedChangePackage() {
        CommitValidator small = new CommitValidator(2);
        assertThrows(ValidationException.class, () -> small.validate(base(),
                cp(new AttributeOperation(book, "a", null, "1"),
                        new AttributeOperation(book, "b", null, "2"),
                        new AttributeOperation(book, "c", null, "3"))));
    }
}
