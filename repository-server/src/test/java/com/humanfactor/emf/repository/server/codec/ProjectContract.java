package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * What every {@link Project} has to do, run against each implementation.
 *
 * <h2>Why this did not exist before, and why it has to now</h2>
 *
 * <p>{@code Project} had <b>two production implementations and no shared suite</b> — {@code InMemoryProject} in
 * core and {@code EmfProject} in the EMF client kit — each with its own tests. ADR 0017 §4.3 refused to add a
 * third on top of that, because the third one's entire job is to be <em>indistinguishable</em> from the first:
 * every later phase (a streaming digest, an {@code O(changed)} size, a copy-forward encode, a lazy {@code
 * resolve}) is correct only if a blob-backed project behaves exactly like a resident one. "Behaves exactly like"
 * is not a property a test of one implementation can state.
 *
 * <p>So the contract is written here, where the third implementation is, and is run against {@code
 * InMemoryProject} <b>first</b> — a contract that only ever passes against the new thing is a description of the
 * new thing. {@code EmfProject} is <b>not</b> yet bound to it: it lives in a module this one does not depend on,
 * and dragging the dependency the wrong way to satisfy a test would be worse than recording the gap. That is the
 * honest limit, and it is the one ADR 0017 §4.3 names.
 *
 * <h2>The two clauses that are easy to get wrong</h2>
 *
 * <p><b>{@code element} hands back the live element.</b> An operation mutates what it is given, in place, so an
 * implementation that returned a detached copy would silently lose every attribute write. For a blob-backed
 * project that is the promote-on-access rule; for a resident one it is free. The contract states it as one thing.
 *
 * <p><b>{@code copy} is independent in both directions.</b> Mutating the copy must not reach the original and
 * mutating the original must not reach the copy — including through an element handed out <em>before</em> the
 * copy was taken, which is the case a shared-base implementation can get wrong while passing everything else.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
abstract class ProjectContract {

    /** A project holding exactly these elements, as the implementation under test builds one. */
    protected abstract Project projectOf(List<ModelElement> elements);

    protected static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    protected static ModelElement element(String id, String title) {
        ModelElement e = ModelElement.create(id(id), "Track");
        e.setAttribute("title", title);
        e.references("release").add(id("release-1"));
        return e;
    }

    private static String canonical(ModelElement element) {
        return Json.write(WireCodec.encodeElement(element));
    }

    private static List<ModelElementId> idsOf(Project project) {
        List<ModelElementId> ids = new ArrayList<>();
        project.elementIds().forEach(ids::add);
        return ids;
    }

    private Project three() {
        return projectOf(List.of(element("a", "Alpha"), element("b", "Beta"), element("c", "Gamma")));
    }

    // ---- reading ------------------------------------------------------------------------------

    @Test
    void contains_answers_for_what_is_there_and_what_is_not() {
        Project project = three();
        assertTrue(project.contains(id("a")));
        assertTrue(project.contains(id("c")));
        assertFalse(project.contains(id("zz")));
    }

    @Test
    void element_returns_null_rather_than_throwing_for_an_absent_id() {
        assertNull(three().element(id("zz")));
    }

    @Test
    void element_returns_the_element_that_was_put_in() {
        Project project = three();
        assertEquals(canonical(element("b", "Beta")), canonical(project.element(id("b"))));
    }

    @Test
    void element_is_the_live_element_so_a_mutation_through_it_is_kept() {
        Project project = three();
        project.element(id("b")).setAttribute("title", "Renamed");
        assertEquals("Renamed", project.element(id("b")).getAttribute("title"),
                "an operation mutates the element it is handed; a copy would lose the write");
    }

    @Test
    void element_hands_back_the_same_instance_twice() {
        Project project = three();
        assertSame(project.element(id("b")), project.element(id("b")),
                "two operations in one package must mutate one element, not two");
    }

    @Test
    void element_ids_are_every_id_once() {
        List<ModelElementId> ids = idsOf(three());
        assertEquals(3, ids.size(), "ids: " + ids);
        assertEquals(Set.of(id("a"), id("b"), id("c")), new LinkedHashSet<>(ids));
    }

    @Test
    void element_ids_may_be_iterated_while_the_project_is_mutated() {
        Project project = three();
        Iterable<ModelElementId> ids = project.elementIds();
        project.addElement(element("d", "Delta"));
        project.removeElement(id("a"));
        List<ModelElementId> seen = new ArrayList<>();
        ids.forEach(seen::add);
        assertEquals(Set.of(id("a"), id("b"), id("c")), new LinkedHashSet<>(seen),
                "the iterable is a snapshot of the ids as they were");
    }

    @Test
    void element_for_reading_answers_the_same_values_as_element() {
        Project project = three();
        for (ModelElementId each : idsOf(project)) {
            assertEquals(canonical(project.element(each)), canonical(project.elementForReading(each)),
                    each + " reads differently than it resolves");
        }
        assertNull(project.elementForReading(id("zz")));
    }

    @Test
    void element_for_reading_sees_the_current_value_of_a_changed_element() {
        Project project = three();
        project.element(id("b")).setAttribute("title", "Renamed");
        project.addElement(element("d", "Delta"));
        project.removeElement(id("a"));

        assertEquals("Renamed", project.elementForReading(id("b")).getAttribute("title"),
                "a read that returned the stored value would digest a library that is not there");
        assertEquals("Delta", project.elementForReading(id("d")).getAttribute("title"));
        assertNull(project.elementForReading(id("a")), "a removed element reads as absent");
    }

    // ---- writing ------------------------------------------------------------------------------

    @Test
    void add_element_adds_and_replace_does_not_change_the_id_set() {
        Project project = three();
        long before = project.structuralVersion();
        project.addElement(element("d", "Delta"));
        long afterAdd = project.structuralVersion();
        assertTrue(project.contains(id("d")));
        assertEquals(4, idsOf(project).size());
        assertNotSame(before, afterAdd);

        project.addElement(element("d", "Delta again"));
        assertEquals(afterAdd, project.structuralVersion(),
                "replacing an element leaves the id set alone, so the structural version must not move");
        assertEquals("Delta again", project.element(id("d")).getAttribute("title"));
    }

    @Test
    void remove_element_removes_and_removing_an_absent_id_is_a_no_op() {
        Project project = three();
        project.removeElement(id("b"));
        assertFalse(project.contains(id("b")));
        assertNull(project.element(id("b")));
        assertEquals(2, idsOf(project).size());

        long after = project.structuralVersion();
        project.removeElement(id("zz"));
        assertEquals(after, project.structuralVersion(), "removing what is not there changes nothing");
    }

    @Test
    void an_element_removed_and_added_again_is_there() {
        Project project = three();
        project.removeElement(id("b"));
        project.addElement(element("b", "Beta returns"));
        assertTrue(project.contains(id("b")));
        assertEquals("Beta returns", project.element(id("b")).getAttribute("title"));
        assertEquals(3, idsOf(project).size());
    }

    @Test
    void structural_version_moves_only_when_the_id_set_does() {
        Project project = three();
        long before = project.structuralVersion();
        project.element(id("b")).setAttribute("title", "Renamed");
        assertEquals(before, project.structuralVersion(), "an attribute edit is not a structural change");
    }

    // ---- copying ------------------------------------------------------------------------------

    @Test
    void copy_holds_the_same_state() {
        Project copy = three().copy();
        assertEquals(Set.of(id("a"), id("b"), id("c")), new LinkedHashSet<>(idsOf(copy)));
        assertEquals(canonical(element("b", "Beta")), canonical(copy.element(id("b"))));
    }

    @Test
    void a_mutation_of_the_copy_does_not_reach_the_original() {
        Project original = three();
        Project copy = original.copy();
        copy.element(id("b")).setAttribute("title", "Changed in the copy");
        copy.addElement(element("d", "Delta"));
        copy.removeElement(id("a"));

        assertEquals("Beta", original.element(id("b")).getAttribute("title"));
        assertFalse(original.contains(id("d")));
        assertTrue(original.contains(id("a")));
    }

    @Test
    void a_mutation_of_the_original_does_not_reach_the_copy() {
        Project original = three();
        Project copy = original.copy();
        original.element(id("b")).setAttribute("title", "Changed in the original");
        original.addElement(element("d", "Delta"));
        original.removeElement(id("a"));

        assertEquals("Beta", copy.element(id("b")).getAttribute("title"));
        assertFalse(copy.contains(id("d")));
        assertTrue(copy.contains(id("a")));
    }

    /**
     * The clause a shared-base implementation can fail while passing the two above: an element handed out before
     * the copy was taken is already promoted, so the copy must copy <em>it</em>, not re-read the base.
     */
    @Test
    void an_element_handed_out_before_the_copy_is_copied_as_it_then_was() {
        Project original = three();
        original.element(id("b")).setAttribute("title", "Changed before the copy");
        Project copy = original.copy();
        assertEquals("Changed before the copy", copy.element(id("b")).getAttribute("title"));

        copy.element(id("b")).setAttribute("title", "And again in the copy");
        assertEquals("Changed before the copy", original.element(id("b")).getAttribute("title"),
                "the copy's promoted element must be its own");
    }

    @Test
    void the_empty_project_is_a_project() {
        Project empty = projectOf(List.of());
        assertEquals(0, idsOf(empty).size());
        assertFalse(empty.contains(id("a")));
        assertNull(empty.element(id("a")));
        assertNull(empty.elementForReading(id("a")));
    }
}
