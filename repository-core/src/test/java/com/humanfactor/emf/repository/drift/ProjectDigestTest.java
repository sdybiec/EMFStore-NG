package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The three canonicalisation rules, each asserted <b>and</b> asserted not to be the other two.
 *
 * <p>Rules that are only asserted positively are the reason this kind of check goes wrong: "sorting keys makes
 * two replicas agree" and "sorting everything makes two replicas agree" are both true, and only one of them is a
 * usable oracle. So each rule here has a partner test showing the digest still <em>distinguishes</em> what that
 * rule must not hide.
 */
class ProjectDigestTest {

    private static ModelElement element(String id, String type) {
        return ModelElement.create(ModelElementId.fromString(id), type);
    }

    private static Project project(ModelElement... elements) {
        InMemoryProject p = new InMemoryProject();
        for (ModelElement e : elements) {
            p.addElement(e);
        }
        return p;
    }

    /**
     * <b>Rule 1.</b> Feature-key insertion order is not part of a model's value.
     *
     * <p>This is the divergence the browser oracle originally reported as a failed merge: one replica applies its
     * own edits first and rebases the other's on top, so each inserts its own feature keys first. Same model,
     * different serialisation.
     */
    @Test
    void featureKeyInsertionOrderDoesNotChangeTheDigest() {
        ModelElement first = element("e1", "Book");
        first.setAttribute("title", "Dune");
        first.setAttribute("isbn", "0441013597");

        ModelElement second = element("e1", "Book");
        second.setAttribute("isbn", "0441013597"); // the same two features, inserted the other way round
        second.setAttribute("title", "Dune");

        assertEquals(ProjectDigest.of(project(first)), ProjectDigest.of(project(second)));
    }

    /** And the partner: a rule that hides key order must not also hide a changed <em>value</em>. */
    @Test
    void aChangedAttributeValueStillChangesTheDigest() {
        ModelElement original = element("e1", "Book");
        original.setAttribute("title", "Dune");
        ModelElement edited = element("e1", "Book");
        edited.setAttribute("title", "Dune Messiah");

        assertNotEquals(ProjectDigest.of(project(original)), ProjectDigest.of(project(edited)));
    }

    /**
     * <b>Rule 2.</b> The element list is an identity set: replicas that created elements in different orders hold
     * the same model.
     */
    @Test
    void elementOrderDoesNotChangeTheDigest() {
        ModelElement a = element("e1", "Book");
        ModelElement b = element("e2", "Writer");

        assertEquals(ProjectDigest.of(project(a, b)), ProjectDigest.of(project(b, a)));
    }

    /** The partner: an identity set still notices a missing member. */
    @Test
    void aMissingElementStillChangesTheDigest() {
        assertNotEquals(
                ProjectDigest.of(project(element("e1", "Book"), element("e2", "Writer"))),
                ProjectDigest.of(project(element("e1", "Book"))));
    }

    /**
     * <b>Rule 3, and the one that matters most.</b> Multi-valued features are <em>indexed</em>, so their order is
     * part of the value and two replicas that settled on different orders have genuinely diverged.
     *
     * <p>This is the assertion that fails if anyone "simplifies" the canonicaliser by sorting arrays too. It would
     * be a one-word change, every other test here would still pass, and the digest would go blind to exactly the
     * class of divergence it is best placed to catch — the measured torture result where both replicas held a
     * multi-valued attribute in the same non-obvious order would have been discarded and never reported.
     */
    @Test
    void multiValuedOrderIsPartOfTheValue() {
        ModelElement forward = element("e1", "Book");
        forward.attributeValues("tags").addAll(List.of("u0-tag", "u1-tag"));
        ModelElement reversed = element("e1", "Book");
        reversed.attributeValues("tags").addAll(List.of("u1-tag", "u0-tag"));

        // If either side stores nothing, this test is asserting about two empty lists and would pass for the
        // wrong reason — the shape of vacuity a "both sides are equal" assertion invites.
        assertEquals(List.of("u0-tag", "u1-tag"), forward.allMultiAttributes().get("tags"),
                "the fixture did not record a multi-valued attribute, so the ordering rule is untested here");

        assertNotEquals(ProjectDigest.of(project(forward)), ProjectDigest.of(project(reversed)),
                "sorting value arrays would make the digest blind to an ordering divergence, which is one of the "
                        + "few things it is uniquely good at catching");
    }

    /** An element's type is model content: a retyped element is a diverged element. */
    @Test
    void elementTypeIsPartOfTheDigest() {
        assertNotEquals(ProjectDigest.of(project(element("e1", "Book"))),
                ProjectDigest.of(project(element("e1", "Writer"))));
    }

    /**
     * A value's Java type is part of the digest, which is safe precisely because both transports round-trip it.
     *
     * <p>Worth pinning rather than leaving implicit: if either wire path ever widened {@code Integer} to
     * {@code Long}, this strictness would turn into false drift between a client and a server holding the same
     * model — so this test is where that regression would surface as a deliberate decision rather than as a
     * mysterious mismatch in production.
     */
    @Test
    void aValuesJavaTypeIsPartOfTheDigest() {
        ModelElement asInt = element("e1", "Book");
        asInt.setAttribute("pages", 412);
        ModelElement asLong = element("e1", "Book");
        asLong.setAttribute("pages", 412L);

        assertNotEquals(ProjectDigest.of(project(asInt)), ProjectDigest.of(project(asLong)));
    }

    /** An empty project has a digest, and it is the same one every time — the base case a fold can get wrong. */
    @Test
    void anEmptyProjectHasAStableDigest() {
        assertEquals(ProjectDigest.of(new InMemoryProject()), ProjectDigest.of(new InMemoryProject()));
        assertTrue(ProjectDigest.of(new InMemoryProject()).startsWith(ProjectDigest.PREFIX));
    }

    /**
     * <b>The canonical form is pinned.</b> Changing it invalidates every digest already stored on a version.
     *
     * <p>This is the test that makes that a decision rather than an accident. The canonical text is produced by
     * the shared {@code Json} writer, so a change to number formatting or string escaping anywhere in the tree
     * would silently produce different digests for unchanged models — history would start reporting drift that
     * had not happened. Here it fails instead, naming the compatibility surface.
     *
     * <p>If this test fails and the new form is genuinely wanted, the change is a version-format migration and
     * every stored digest is invalid: that is the cost §4 of the design note warns about, and it is the reason
     * this assertion spells out the whole string rather than hashing it.
     */
    @Test
    void theCanonicalFormIsPinned() {
        ModelElement book = element("e1", "Book");
        book.setAttribute("title", "Dune");
        book.attributeValues("tags").addAll(List.of("sf", "classic"));
        ModelElement writer = element("e2", "Writer");
        writer.references("books").add(ModelElementId.fromString("e1"));

        assertEquals(
                "{\"elements\":[{\"attributes\":{\"title\":{\"k\":\"s\",\"v\":\"Dune\"}},\"featureMaps\":{},"
                        + "\"id\":\"e1\",\"maps\":{},\"multiAttributes\":{\"tags\":[{\"k\":\"s\",\"v\":\"sf\"},"
                        + "{\"k\":\"s\",\"v\":\"classic\"}]},\"references\":{},\"type\":\"Book\"},"
                        + "{\"attributes\":{},\"featureMaps\":{},\"id\":\"e2\",\"maps\":{},\"multiAttributes\":{},"
                        + "\"references\":{\"books\":[\"e1\"]},\"type\":\"Writer\"}]}",
                ProjectDigest.canonicalForm(project(book, writer)),
                "the canonical form changed. Every digest stored on a version was produced by the old form, so "
                        + "this is a format migration rather than a refactor — see ProjectDigest's javadoc");
    }

    /**
     * A mismatch names the element and the facet, on both sides.
     *
     * <p>The report is the difference between a checksum an operator can act on and one that only tells them
     * something is wrong.
     */
    @Test
    void differencesNameTheElementAndTheFacet() {
        ModelElement mine = element("e1", "Book");
        mine.setAttribute("title", "Dune");
        ModelElement theirs = element("e1", "Book");
        theirs.setAttribute("title", "Dune Messiah");

        List<String> differences = ProjectDigest.differences(project(mine), project(theirs), 10);

        assertEquals(1, differences.size(), differences.toString());
        assertTrue(differences.get(0).startsWith("e1.attributes:"), differences.get(0));
        assertTrue(differences.get(0).contains("Dune Messiah"), differences.get(0));
    }

    /** Two identical projects have nothing to report — the case a difference finder most easily gets wrong. */
    @Test
    void identicalProjectsHaveNoDifferences() {
        ModelElement one = element("e1", "Book");
        one.setAttribute("title", "Dune");
        ModelElement two = element("e1", "Book");
        two.setAttribute("title", "Dune");

        assertEquals(List.of(), ProjectDigest.differences(project(one), project(two), 10));
    }

    /** An element on one side only is reported as that, rather than as a facet difference against nothing. */
    @Test
    void anElementPresentOnOneSideIsNamedAsSuch() {
        List<String> differences = ProjectDigest.differences(
                project(element("e1", "Book")), project(element("e1", "Book"), element("e2", "Writer")), 10);

        assertEquals(1, differences.size(), differences.toString());
        assertTrue(differences.get(0).contains("e2: present only in the actual"), differences.get(0));
    }
}
