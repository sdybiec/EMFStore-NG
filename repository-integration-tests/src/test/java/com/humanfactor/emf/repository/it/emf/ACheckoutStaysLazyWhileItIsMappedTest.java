package com.humanfactor.emf.repository.it.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Test;

/**
 * A lazy checkout is still lazy after the EMF resource has been built out of it.
 *
 * <h2>The restart that could not fit a 44,000-track library</h2>
 *
 * <p>A library imported over several sessions opened once and then failed on every subsequent launch with
 * {@code OutOfMemoryError: Java heap space} while checking the library out. The heap dump's occupant was a single
 * {@code LinkedHashMap} of <b>855,734 entries retaining 1,229,488,144 bytes</b> — {@code BlobBackedProject.overlay},
 * reached as {@code CheckoutResult.project} — beside 855,734 {@code EPropertiesHolderImpl}: the same model resident
 * twice, in server form and in client form, because the client form was being built out of the server one.
 *
 * <p>ADR 0017 exists so that a checked-out project is <em>never</em> resident: a snapshot blob plus an index, decoded
 * per element on demand. {@code BlobBackedProject} keeps that promise against two accessors and says in its own class
 * note what separates them — "{@code element} therefore promotes into the overlay, and the cost is that a
 * whole-project walk through {@code element} would promote the whole project, which is what
 * {@code elementForReading} exists to avoid". {@link EmfModelMapper#toResource} is a whole-project walk, and it was
 * reading through {@code element}. So the premise held in the codec, in the resolve and in the index pass, and failed
 * in the one place a checkout is actually consumed — a path that runs only at startup, which is where the user met it.
 *
 * <h2>Why this test is in the integration module</h2>
 *
 * <p>Because the two halves of the claim live in modules that cannot see each other: {@code BlobBackedProject} is the
 * server's and the mapper is the client kit's, and nothing but a test with both on its classpath can watch a real
 * lazy project while a real mapper walks it. {@code TheResourceIsBuiltByReadingTest} makes the same claim next to the
 * mapper by counting which accessor it calls, which fails in seconds; this one asks the project itself, which is the
 * question the heap dump asked.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class ACheckoutStaysLazyWhileItIsMappedTest {

    /** 500 books + 25 writers + 50 borrowers + 1 library. Enough that promoting all of them is unmistakable. */
    private static final int BOOKS = 500;
    private static final int ELEMENTS = 576;

    private final EmfModelMapper mapper = new EmfModelMapper();

    @Test
    void so_materializing_it_as_emf_leaves_nothing_resident() throws Exception {
        EPackage library = libraryMetamodel();
        Project lazily = lazyCheckoutOf(library, BOOKS);
        assertEquals(0, ((BlobBackedProject) lazily).residentElements(),
                "the fixture must start lazy, or this test proves nothing");

        XMIResource resource = mapper.toResource(lazily, library,
                mapper.newResourceSet(library), URI.createURI("library.xmi"));

        assertEquals(0, ((BlobBackedProject) lazily).residentElements(),
                "the checkout was made wholly resident in order to map it -- 855,734 elements of it, on the user's "
                        + "library, in a heap that also had to hold the EMF form being built out of them");
        assertTrue(resource.getContents().size() >= 1, "and it still built the resource");
    }

    /**
     * And the resource it built is the one it would have built from an eager project.
     *
     * <p>The differential that makes the zero above worth having. Reading without promoting is only sound because
     * {@code elementForReading} decodes the same element; a lazy project that answered differently from the eager one
     * it was encoded from would be a worse defect than the gigabyte it saves, and would show up here as a different
     * document.
     */
    @Test
    void and_the_document_is_the_one_an_eager_project_produces() throws Exception {
        EPackage library = libraryMetamodel();
        BinaryVersionCodec codec = new BinaryVersionCodec();
        Project eager = projectOf(library, BOOKS);
        byte[] blob = codec.encode("library", versionOf(eager));
        Project lazily = codec.lazySnapshot("library", blob).orElseThrow().stateOwned();

        String fromEager = serialize(mapper.toResource(eager, library,
                mapper.newResourceSet(library), URI.createURI("library.xmi")));
        String fromLazy = serialize(mapper.toResource(lazily, library,
                mapper.newResourceSet(library), URI.createURI("library.xmi")));

        assertEquals(fromEager, fromLazy, "the lazy project mapped to a different document");
        assertEquals(0, ((BlobBackedProject) lazily).residentElements(),
                "and it is still lazy after being serialized out of");
    }

    /**
     * The domain-only view every production caller takes first, which is the same walk one call earlier.
     *
     * <p>The project has to carry the reserved structure (spec \u00a76) for this to mean anything: {@code domainOnly}
     * returns a structureless project unchanged without reading an element of it, so running it over the plain
     * Gutenberg fixture would pass whichever accessor it used.
     */
    @Test
    void and_so_does_the_domain_only_view_taken_on_the_way_there() throws Exception {
        EPackage library = libraryMetamodel();
        Project lazily = lazyCheckoutOf(structuredProjectOf(library, BOOKS));
        assertTrue(lazily.contains(Structure.STRUCTURE_ROOT), "the fixture must carry the reserved structure");

        Project stripped = EmfModelMapper.domainOnly(lazily);

        assertEquals(0, ((BlobBackedProject) lazily).residentElements(),
                "domainOnly promoted the project it was stripping, which undoes the fix one call before it is "
                        + "reached -- every production caller runs it immediately before toResource");
        assertTrue(count(stripped.elementIds()) > 0, "and it produced a view");
        assertTrue(!stripped.contains(Structure.STRUCTURE_ROOT), "with the reserved structure taken off");
    }

    /**
     * And it does not <em>write</em> to the project it strips either.
     *
     * <p>The companion to the residency claim above, and the half a lazy fixture cannot show. {@code domainOnly}
     * finds the reserved nodes by walking each element's {@code container} chain, and
     * {@code ModelElement.references(f)} is <b>get-or-create</b> — so asking the question left an empty
     * {@code container} entry on every element it asked about. Against a {@code BlobBackedProject} the decoded
     * element is thrown away and the write with it, which is why the test above passed while this one would not
     * have; against an {@code InMemoryProject}, {@code elementForReading} is a default delegating to
     * {@code element}, so it was the project's own element being edited by a read.
     *
     * <p><b>A digest does not see this, and that is not a flaw in the digest.</b> The first version of this test
     * compared {@code ProjectDigest.of} before and after, and reverting the fix did not fail it:
     * {@code WireCodec.encodeElement} skips a feature whose collection is empty, on purpose, so an empty entry
     * is genuinely not a change in content. It is a change in <em>shape</em> — which is what every reader that
     * asks "which features does this element have?" by iterating {@code allReferences().keySet()} actually sees,
     * and which is how the same defect produced false violations in the Ecore validator of ADR 0019 slice 2. So
     * the instrument here is a census of feature keys; the digest stays as a check that nothing else moved.
     */
    @Test
    void and_stripping_an_eager_project_does_not_write_to_it() throws Exception {
        EPackage library = libraryMetamodel();
        Project structured = structuredProjectOf(library, 20);
        List<String> keysBefore = featureKeys(structured);
        String digestBefore = ProjectDigest.of(structured);

        Project stripped = EmfModelMapper.domainOnly(structured);

        assertEquals(keysBefore, featureKeys(structured),
                "domainOnly added a reserved `container` feature to the elements it read");
        assertEquals(digestBefore, ProjectDigest.of(structured), "and nothing else about them moved");
        assertTrue(count(stripped.elementIds()) > 0, "and it still produced a view");
    }

    /** Every (element, feature) key the project holds a value under — the shape a digest does not compare. */
    private static List<String> featureKeys(Project project) {
        List<String> keys = new java.util.ArrayList<>();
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

    // ---- fixtures --------------------------------------------------------------

    private Project lazyCheckoutOf(EPackage library, int books) throws Exception {
        return lazyCheckoutOf(projectOf(library, books));
    }

    private Project lazyCheckoutOf(Project eager) {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        byte[] blob = codec.encode("library", versionOf(eager));
        return codec.lazySnapshot("library", blob).orElseThrow().stateOwned();
    }

    /** The same library with a {@code ProjectStructure} root and a {@code Model} node over it. */
    private Project structuredProjectOf(EPackage library, int books) {
        ResourceSet resourceSet = mapper.newResourceSet(library);
        XMIResource generated = GutenbergModel.generate(library, resourceSet,
                URI.createURI("gutenberg.xmi"), books);
        return mapper.toStructuredProject(generated, "Gutenberg Library", library.getNsURI());
    }

    private Project projectOf(EPackage library, int books) {
        ResourceSet resourceSet = mapper.newResourceSet(library);
        XMIResource generated = GutenbergModel.generate(library, resourceSet,
                URI.createURI("gutenberg.xmi"), books);
        Project project = mapper.toProject(generated);
        assertEquals(ELEMENTS, count(project.elementIds()), "the fixture's size is pinned on purpose");
        return project;
    }

    private EPackage libraryMetamodel() throws Exception {
        ResourceSet metaSet = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        return mapper.loadMetamodel(metaSet, ecoreUri).get(0);
    }

    private static Version versionOf(Project state) {
        return new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), new LogMessage("tester", Instant.EPOCH, "test")),
                Snapshot.restored(state, null));
    }

    private static int count(Iterable<?> ids) {
        int n = 0;
        for (Object ignored : ids) {
            n++;
        }
        return n;
    }

    private static String serialize(XMIResource resource) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try {
            resource.save(bytes, null);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        return bytes.toString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
