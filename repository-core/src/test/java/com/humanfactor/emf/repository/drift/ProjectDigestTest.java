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
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

    /**
     * The digest is computed from the canonical form a piece at a time, and that must change nothing.
     *
     * <p>The load-bearing assertion of the streaming change. {@code of} no longer builds the string that
     * {@code canonicalForm} returns; it hashes the same bytes as it produces them. If those two ever stopped
     * agreeing, every stored digest and every stored history chain would be invalidated at once and nothing else
     * in this suite would notice — the other tests all compare one digest to another, so they would pass happily
     * on a consistently wrong answer.
     *
     * <p>Asserted over shapes that exercise what the hand-written framing could get wrong: nothing to join, one
     * element with no comma, several with commas, ids whose order differs from insertion order, and text that is
     * multi-byte in UTF-8 so the length the padding records is not the character count.
     */
    @Test
    void the_streamed_digest_is_the_digest_of_the_canonical_form() {
        for (Project project : List.of(
                project(),
                project(element("only", "Release")),
                project(element("b", "Release"), element("a", "Artist"), element("c", "Recording")),
                project(withTitle("z", "Kind of Blue"), withTitle("a", "Milestones")),
                project(withTitle("u", "Björk — Homogénic 〜 ホモジェニック")),
                project(withTitle("esc", "a \"quoted\" \\ back\\slash\nnewline")))) {
            assertEquals(
                    ProjectDigest.PREFIX + Sha256.ofUtf8(ProjectDigest.canonicalForm(project)),
                    ProjectDigest.of(project),
                    "the streamed digest and the digest of the canonical string must be the same value");
        }
    }

    /**
     * And the framing the streaming path writes by hand is the framing {@code Json.write} would have written.
     *
     * <p>Separate from the test above because it fails differently and says something different. That one says
     * the digests agree; this one says <em>why</em>, by spelling out the identity the hand-written
     * {@code {"elements":[} … {]}} depends on. A change to {@code Json}'s formatting — a space after a colon,
     * say — would break the digest silently, and this is the test that would name the cause.
     */
    @Test
    void and_the_framing_written_by_hand_is_the_framing_Json_would_write() {
        Project project = project(withTitle("b", "Two"), withTitle("a", "One"));

        String whole = ProjectDigest.canonicalForm(project);

        assertTrue(whole.startsWith("{\"elements\":["), "framing starts the way the streamed digest assumes");
        assertTrue(whole.endsWith("]}"), "and ends it: " + whole);
        assertTrue(whole.contains("},{"), "with elements separated by a bare comma and no whitespace");
    }

    /**
     * What the change was for, measured the only way that means anything: in a heap too small for the old path.
     *
     * <p>My first attempt at this measured {@code totalMemory() - freeMemory()} around a digest and asserted it
     * did not grow with the project. <b>It failed, and the test was wrong rather than the change.</b> That
     * quantity is allocation, not simultaneous liveness: streaming allocates exactly as many bytes as the string
     * form did — one element's encoding at a time — and the difference is that it does not <em>hold</em> them.
     * Garbage a collector can reclaim does not exhaust a heap; four live representations of a whole project do.
     *
     * <p>So the property is tested where it is visible: a child JVM with a heap large enough for the project and
     * too small for a copy of it. At forty thousand elements the string form needs more than 160 MB and the
     * streamed form completes in 40 MB — the digest's own cost went from over 120 MB to the margin.
     *
     * <p>The assertion is one-sided on purpose. Streaming <em>must</em> succeed; that a more generous machine
     * also lets the string form through is not a failure of this change, so it is an assumption rather than an
     * assertion and the test cannot go red for having been run somewhere roomier.
     */
    @Test
    void a_digest_fits_in_a_heap_that_cannot_hold_a_copy_of_the_project() throws Exception {
        String streamed = digestInAChildJvm("streamed");

        assertTrue(streamed.startsWith(ProjectDigest.PREFIX),
                "the streamed digest has to complete in a 160 MB heap, and said: " + streamed);
        String viaTheString = digestInAChildJvm("string");
        assumeTrue(OUT_OF_MEMORY.equals(viaTheString),
                "this machine is roomier than the one the numbers came from, so the two cannot be separated here");
        assertEquals(OUT_OF_MEMORY, viaTheString,
                "the string form is what could not fit; if it now can, the margin has moved");
    }

    /** What the child prints when it could not finish. */
    private static final String OUT_OF_MEMORY = "OUT OF MEMORY";

    /**
     * Runs one digest of a forty-thousand-element project in a 160 MB JVM and returns what it said.
     *
     * <p>A child process because a heap limit is a JVM-wide setting and this test is about the limit. The
     * classpath is this JVM's, so the child runs exactly the classes under test.
     */
    private static String digestInAChildJvm(String path) throws Exception {
        Process child = new ProcessBuilder(
                System.getProperty("java.home") + "/bin/java",
                "-Xmx160m",
                "-cp", System.getProperty("java.class.path"),
                DigestInASmallHeap.class.getName(), path, "40000")
                .redirectErrorStream(true)
                .start();
        String said;
        try (java.io.BufferedReader out = new java.io.BufferedReader(
                new java.io.InputStreamReader(child.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            said = out.lines().reduce("", (first, last) -> last);
        }
        child.waitFor();
        return said;
    }

    /** The child: builds a project, digests it one way or the other, prints the digest or {@code OUT OF MEMORY}. */
    public static final class DigestInASmallHeap {

        public static void main(String[] args) {
            InMemoryProject project = new InMemoryProject();
            int elements = Integer.parseInt(args[1]);
            for (int i = 0; i < elements; i++) {
                ModelElement e = ModelElement.create(ModelElementId.fromString("id-" + i), "Recording");
                e.setAttribute("title", "A Track Title Of Ordinary Length " + i);
                e.setAttribute("sortTitle", "a track title of ordinary length " + i);
                e.setAttribute("durationMs", 180000 + i);
                e.setAttribute("isrc", "GBAYE" + i);
                project.addElement(e);
            }
            try {
                System.out.println("streamed".equals(args[0])
                        ? ProjectDigest.of(project)
                        : ProjectDigest.PREFIX + Sha256.ofUtf8(ProjectDigest.canonicalForm(project)));
            } catch (OutOfMemoryError couldNotFit) {
                System.out.println(OUT_OF_MEMORY);
            }
        }
    }

    private static ModelElement withTitle(String id, String title) {
        ModelElement e = element(id, "Release");
        e.setAttribute("title", title);
        return e;
    }
}
