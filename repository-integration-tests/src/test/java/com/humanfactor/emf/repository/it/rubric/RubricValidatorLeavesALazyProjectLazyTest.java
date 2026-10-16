package com.humanfactor.emf.repository.it.rubric;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricValidator;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code RubricValidator} reads a lazily-resolved project without materialising it, and without writing to
 * it.</b> Two claims, because the promotion audit of ADR 0019 slice 3 turned up two separate ways a read can
 * fail to be one.
 *
 * <h2>Claim one: it does not promote</h2>
 *
 * <p>{@code Project} offers two readers and only one of them is free. {@code element(id)} decodes out of a
 * {@link BlobBackedProject}'s blob and <em>keeps</em> the result in the overlay, because "a handed-out element
 * must be the one that is kept" (ADR 0017 §4.4); {@code elementForReading(id)} decodes and keeps nothing. So a
 * walk over {@code elementIds()} through {@code element} leaves the whole project resident — and this validator
 * is a whole-project walk that the server runs <em>on the commit path</em> for every governed commit.
 *
 * <p>It had five promoting reads, and the one worth naming is not the obvious loop:
 * {@code checkReference} tested its target's existence with {@code contains} (free) and then read the target's
 * <em>class</em> with {@code element(target).type()}. That promotes the <b>target</b>, so validating one element
 * pulled in its referenced neighbours — on a music library, a release its tracks, each track its contents, each
 * content its files. A per-element validator in the local idiom still materialised a connected component.
 *
 * <h2>Claim two: it does not mutate</h2>
 *
 * <p>{@code elementForReading}'s contract is that the caller neither retains nor mutates what it is handed, and
 * the second half is easy to break by accident: {@code ModelElement}'s per-feature accessors are
 * <b>get-or-create</b>. {@code element.references("author")} is a {@code computeIfAbsent}, so merely <em>asking
 * whether</em> a feature holds anything leaves an empty entry behind under that name. On a
 * {@code BlobBackedProject} the decoded element is discarded, so the write is invisible; on an
 * {@code InMemoryProject} it is the project's own element, because {@code Project.elementForReading} is a
 * <b>default delegating to {@code element}</b> — laziness exists only where an implementation overrides it. A
 * validator asking about every declared feature of every element therefore rewrote the model it was validating.
 *
 * <p>So the second claim is checked on an {@code InMemoryProject}, where it can fail, with a direct census of
 * feature keys — <b>and not with a digest</b>. {@link ProjectDigest} does not see this, measurably: reverting
 * the fix does not change it, because {@code WireCodec.encodeElement} skips a feature whose collection is
 * empty, on purpose. An empty entry is not a change in content; it is a change in <em>shape</em>, which is what
 * every reader asking "which features does this element have?" from {@code allReferences().keySet()} sees —
 * and is exactly how the same defect produced false violations in the Ecore validator of slice 2. The digest
 * assertions below stay as a check that nothing <em>else</em> moved.
 *
 * <p><b>And the fixture leaves declared features unset on purpose</b> ({@code cites} on no book, {@code tags}
 * on two thirds of them). A {@code computeIfAbsent} only writes when the key is <em>absent</em>, so a fixture
 * in which every declared feature holds a value cannot observe this at all. The first version of this test was
 * exactly that fixture: reverting {@code checkReference} to the creating accessor changed nothing it asserted,
 * which is how the gap was found.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class RubricValidatorLeavesALazyProjectLazyTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "validating");

    /** Enough elements that promoting them all is unmistakable rather than arguable. */
    private static final int BOOKS = 300;
    private static final int WRITERS = 15;

    private static final Rubric RUBRIC = RubricParser.parse("""
            { "$grammar": "vellum/rubric/1", "id": "https://example.org/metamodels/lib/1",
              "enums": { "Color": ["RED", "GREEN", "BLUE"] },
              "classes": {
                "Library": { "features": {
                  "name":    { "attr": "string" },
                  "writers": { "ref": "Writer", "containment": true, "many": true } } },
                "Writer": { "features": {
                  "name":  { "attr": "string", "required": true },
                  "books": { "ref": "Book", "containment": true, "many": true } } },
                "Book": { "features": {
                  "title":  { "attr": "string", "required": true },
                  "color":  { "attr": "Color" },
                  "tags":   { "attr": "string", "many": true },
                  "cites":  { "ref": "Book", "many": true },
                  "author": { "ref": "Writer", "required": true } } } } }""");

    // ---- fixtures -------------------------------------------------------------------------------------------

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    /**
     * A conformant library: one {@code Library} containing {@code WRITERS} writers, each containing its share of
     * {@code BOOKS} books, every child recording the owner that holds it, every book pointing at its author.
     */
    private static InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        ModelElement lib = ModelElement.create(id("lib"), "Library");
        lib.setAttribute("name", "Gutenberg");
        p.addElement(lib);

        for (int w = 0; w < WRITERS; w++) {
            ModelElement writer = ModelElement.create(id("w" + w), "Writer");
            writer.setAttribute("name", "Writer " + w);
            JsonLdModelMapping.recordOwnership(writer, id("lib"), "writers");
            lib.references("writers").add(writer.id());
            p.addElement(writer);
        }
        for (int b = 0; b < BOOKS; b++) {
            ModelElementId owner = id("w" + (b % WRITERS));
            ModelElement book = ModelElement.create(id("b" + b), "Book");
            book.setAttribute("title", "Book " + b);
            book.setAttribute("color", b % 2 == 0 ? "RED" : "BLUE");
            // `tags` on only some books, and `cites` on none: a declared-but-ABSENT feature is the only state
            // in which a get-or-create read writes anything, so a fixture that sets everything would let the
            // mutation claim below pass without testing it. It did, until a mutation survived and said so.
            if (b % 3 == 0) {
                book.attributeValues("tags").add("tag" + (b % 7));
            }
            book.references("author").add(owner);
            JsonLdModelMapping.recordOwnership(book, owner, "books");
            p.element(owner).references("books").add(book.id());
            p.addElement(book);
        }
        return p;
    }

    private static BlobBackedProject lazily(Project eager) {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        byte[] blob = codec.encode("lib", new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(eager, null)));
        return assertInstanceOf(BlobBackedProject.class,
                codec.lazySnapshot("lib", blob).orElseThrow().stateOwned(),
                "this fixture must serve the lazy read, or the residency assertions below prove nothing");
    }

    private static RubricValidator validator() {
        return RubricValidator.of(RUBRIC);
    }

    // ---- claim one: it does not promote --------------------------------------------------------------------

    @Test
    void a_full_validation_leaves_it_lazy() {
        BlobBackedProject lazy = lazily(library());
        assertEquals(0, lazy.residentElements(), "the fixture must start lazy");

        List<Violation> violations = validator().validate(lazy);

        assertEquals(0, lazy.residentElements(),
                "the validator promoted the project it was validating -- all " + (BOOKS + WRITERS + 1)
                        + " elements of it, on the commit path, for every governed commit");
        assertEquals(List.of(), violations, "and it still validated the model");
    }

    @Test
    void and_so_does_an_incremental_validation_of_an_attribute_edit() {
        BlobBackedProject lazy = lazily(library());
        ChangePackage edit = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(id("b7"), "title", "Book 7", "Retitled")), LOG);

        validator().validate(lazy, edit);

        assertTrue(lazy.residentElements() <= 1,
                "an attribute edit's closure is the one element it touched; anything more is a leak: "
                        + lazy.residentElements());
    }

    @Test
    void and_so_does_the_structural_referrer_scan() {
        BlobBackedProject lazy = lazily(library());
        ModelElement created = ModelElement.create(id("b-new"), "Book");
        ChangePackage structural = new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(created), false)), LOG);

        validator().validate(lazy, structural);

        assertEquals(0, lazy.residentElements(),
                "the referrer scan reads every element in the project to find the ones that point at what the "
                        + "change created -- the one O(model) walk this design keeps, and so the one that most "
                        + "needs to read without promoting");
    }

    @Test
    void and_a_reference_check_does_not_promote_the_element_it_points_at() {
        // The read that was least obvious: contains() is free, but reading the target's class to type-check the
        // reference went through element(target). One book's author pulls in a Writer; 300 books pull in all 15.
        BlobBackedProject lazy = lazily(library());
        ChangePackage edit = new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(id("b0"), "title", "Book 0", "Edited")), LOG);

        validator().validate(lazy, edit);

        assertTrue(lazy.residentElements() <= 1,
                "validating b0 checks its `author` reference, whose target is w0 -- which must be read for "
                        + "reading, not promoted: " + lazy.residentElements());
    }

    // ---- claim two: it does not mutate --------------------------------------------------------------------

    @Test
    void validating_an_in_memory_project_does_not_change_it() {
        InMemoryProject project = library();
        String before = ProjectDigest.of(project);
        List<String> keysBefore = featureKeys(project);

        assertEquals(List.of(), validator().validate(project));

        assertEquals(List.of(), appeared(keysBefore, featureKeys(project)),
                "the validator added feature entries to the elements it read. ModelElement's per-feature "
                        + "accessors are get-or-create, so asking whether a feature holds anything creates it -- "
                        + "and on an InMemoryProject, elementForReading hands back the project's own element");
        assertEquals(before, ProjectDigest.of(project), "and nothing else about the project moved");
    }

    @Test
    void and_neither_does_an_incremental_validation() {
        InMemoryProject project = library();
        String before = ProjectDigest.of(project);
        List<String> keysBefore = featureKeys(project);
        ModelElement created = ModelElement.create(id("b-new"), "Book");
        created.setAttribute("title", "New");
        created.references("author").add(id("w0"));
        JsonLdModelMapping.recordOwnership(created, id("w0"), "books");

        // Validate the pre-change state against a structural change: the referrer scan reads every element.
        validator().validate(project, new ChangePackage(List.<AbstractOperation>of(
                new CreateDeleteOperation(List.of(created), false)), LOG));

        assertEquals(List.of(), appeared(keysBefore, featureKeys(project)));
        assertEquals(before, ProjectDigest.of(project));
    }

    /**
     * The orphaned-child path, which is the only way into {@code holds()}'s <em>second</em> read.
     *
     * <p>{@code holds} asks the owner's reference list first and returns on a hit, so in a well-formed model its
     * feature-map branch is never reached — and a mutation there survives every other test here. A child whose
     * recorded owner does not hold it is the one state that falls through to it. (Found by that mutation
     * surviving, not by reading the code.)
     */
    @Test
    void and_neither_does_validating_a_project_with_an_orphaned_child() {
        InMemoryProject project = library();
        project.element(id("w2")).references("books").clear(); // every book w2 claims to hold is now an orphan
        String before = ProjectDigest.of(project);
        List<String> keysBefore = featureKeys(project);

        List<Violation> violations = validator().validate(project);

        assertTrue(codes(violations).contains("orphaned-child"),
                "the fixture must take the orphaned path, or the feature-map read is still not reached: "
                        + codes(violations));
        assertEquals(List.of(), appeared(keysBefore, featureKeys(project)));
        assertEquals(before, ProjectDigest.of(project));
    }

    @Test
    void and_validating_twice_gives_the_same_answer() {
        // The consequence a reader would actually meet: if validation mutates, the second run sees a different
        // model than the first. This passed before the fix (the empty entries changed nothing a check reads),
        // which is exactly why it is not the only assertion above.
        InMemoryProject project = library();
        RubricValidator validator = validator();

        assertEquals(codes(validator.validate(project)), codes(validator.validate(project)));
    }

    // ---- the differential: the answers must not have changed ----------------------------------------------

    @Test
    void and_a_lazy_project_is_validated_identically_to_the_eager_one_it_was_encoded_from() {
        // Reading without promoting is only sound because elementForReading decodes the same element. A lazy
        // project that answered differently would be a worse defect than the residency it saves.
        InMemoryProject eager = library();
        eager.element(id("b3")).setAttribute("color", "MAUVE");       // enum-membership
        eager.element(id("b4")).setAttribute("title", null);          // required attribute
        eager.element(id("b5")).references("author").clear();         // required reference
        eager.element(id("w2")).references("books").clear();          // orphans every book w2 claims to hold

        List<Violation> fromEager = validator().validate(eager);
        List<Violation> fromLazy = validator().validate(lazily(eager));

        assertTrue(!fromEager.isEmpty(), "the fixture must produce violations, or this compares two empty lists");
        assertEquals(describe(fromEager), describe(fromLazy),
                "the lazy and eager reads disagreed about what is wrong with the same model");
    }

    // ---- helpers --------------------------------------------------------------------------------------------

    /** Every (element, feature) key the project holds a value under, in all four structures that can hold one. */
    private static List<String> featureKeys(Project project) {
        List<String> keys = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.elementForReading(id);
            if (element == null) {
                continue;
            }
            element.attributes().keySet().forEach(f -> keys.add(id.value() + ".attr." + f));
            element.allMultiAttributes().keySet().forEach(f -> keys.add(id.value() + ".multi." + f));
            element.allReferences().keySet().forEach(f -> keys.add(id.value() + ".ref." + f));
            element.allMaps().keySet().forEach(f -> keys.add(id.value() + ".map." + f));
            element.allFeatureMaps().keySet().forEach(f -> keys.add(id.value() + ".fmap." + f));
        }
        return keys.stream().sorted().toList();
    }

    /** The keys present after but not before — a readable diff instead of two thousand-entry lists. */
    private static List<String> appeared(List<String> before, List<String> after) {
        List<String> added = new ArrayList<>(after);
        added.removeAll(before);
        return added.size() > 12 ? added.subList(0, 12) : added;
    }

    private static List<String> codes(List<Violation> violations) {
        return violations.stream().map(Violation::code).distinct().sorted().toList();
    }

    private static List<String> describe(List<Violation> violations) {
        return violations.stream().map(Violation::toString).sorted().toList();
    }
}
