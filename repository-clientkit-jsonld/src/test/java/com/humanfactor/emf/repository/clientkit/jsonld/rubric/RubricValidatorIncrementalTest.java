package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.validate.Violation;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * Incremental server-side validation (ADR 0013): {@code validate(resulting, change)} re-checks only the elements the
 * change could have affected, and — given a conformant base — returns exactly the violations a full validation would.
 * These tests pin both halves: the equivalence on a conformant base, and the scoping (an untouched element's
 * pre-existing violation is trusted, not re-reported) that is the whole point of going incremental.
 */
class RubricValidatorIncrementalTest {

    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "edit");

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "classes": {
                "Book": { "features": {
                  "title":   { "attr": "string", "required": true },
                  "author":  { "ref": "Writer", "required": true },
                  "related": { "ref": "Book", "many": true } } },
                "Writer": { "features": { "name": { "attr": "string" } } } } }""");

    private static final RubricValidator VALIDATOR = RubricValidator.of(RUBRIC);

    private static ModelElementId id(String s) {
        return ModelElementId.fromString(s);
    }

    private static Set<String> codes(List<Violation> v) {
        return v.stream().map(Violation::code).collect(Collectors.toSet());
    }

    /** A conformant base: Book b1 (title, author→w1) and Writer w1. */
    private static InMemoryProject base() {
        InMemoryProject p = new InMemoryProject();
        ModelElement w = ModelElement.create(id("w1"), "Writer");
        w.setAttribute("name", "Ada");
        ModelElement b = ModelElement.create(id("b1"), "Book");
        b.setAttribute("title", "Engines");
        b.references("author").add(id("w1"));
        p.addElement(w);
        p.addElement(b);
        return p;
    }

    private static Project apply(Project base, ChangePackage cp) {
        Project resulting = base.copy();
        for (AbstractOperation op : cp.operations()) {
            op.apply(resulting);
        }
        return resulting;
    }

    @Test
    void aConformantChangeIntroducesNoViolations() {
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(id("b1"), "title", "Engines", "Motors")), LOG);
        assertTrue(VALIDATOR.validate(apply(base(), cp), cp).isEmpty(), "renaming the title keeps the model conformant");
    }

    @Test
    void catchesALocalViolationInAChangedElementAndMatchesFull() {
        // Clearing the required title makes b1 violate multiplicity — a local rule on the touched element.
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(id("b1"), "title", "Engines", null)), LOG);
        Project resulting = apply(base(), cp);

        List<Violation> incremental = VALIDATOR.validate(resulting, cp);
        assertEquals(Set.of("multiplicity"), codes(incremental));
        assertEquals("b1", incremental.get(0).elementId());
        assertEquals(VALIDATOR.validate(resulting), incremental, "incremental equals full on a conformant base");
    }

    @Test
    void catchesADanglingReferenceWhenTheChangeDeletesATarget() {
        // b1.author → w1; deleting w1 (which b1 does not otherwise touch) dangles b1's reference. The referrer scan for
        // the deleted id must re-check b1 even though b1 carries no operation in the change.
        ChangePackage cp = new ChangePackage(
                List.of(new CreateDeleteOperation(base().element(id("w1")).deepCopy(), true)), LOG);
        Project resulting = apply(base(), cp);

        List<Violation> incremental = VALIDATOR.validate(resulting, cp);
        assertTrue(codes(incremental).contains("dangling-reference"), "the referrer of the deleted target is re-checked");
        assertEquals("b1", incremental.get(0).elementId());
        assertEquals(VALIDATOR.validate(resulting), incremental, "incremental equals full on a conformant base");
    }

    @Test
    void trustsAnUntouchedElementsPreexistingViolationRatherThanReReportingIt() {
        // The incremental contract: it reports only what the change INTRODUCES, trusting the base. Here the base already
        // has a non-conformant Book b2 (no title, no author), but the change touches only b1. Full validation would
        // flag b2; incremental deliberately does not — which is exactly the work it saves on a large, mostly-unchanged
        // model. (The server only takes the incremental path once it has proven the base conformant, so this scoping is
        // sound there; the divergence shown here is on a deliberately non-conformant base.)
        InMemoryProject base = base();
        base.addElement(ModelElement.create(id("b2"), "Book")); // pre-existing violation, untouched by the change
        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(id("b1"), "title", "Engines", "Motors")), LOG);
        Project resulting = apply(base, cp);

        assertTrue(VALIDATOR.validate(resulting, cp).isEmpty(), "the untouched b2's pre-existing violation is not re-checked");
        assertTrue(codes(VALIDATOR.validate(resulting)).contains("multiplicity"), "full validation still flags b2");
    }
}
