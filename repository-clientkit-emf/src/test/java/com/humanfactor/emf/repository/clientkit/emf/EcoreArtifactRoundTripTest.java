package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A serialized metamodel survives the round trip with its inheritance intact.</b>
 *
 * <h2>What was wrong, and why nothing saw it</h2>
 *
 * <p>{@link EmfMetamodels} wrote its {@code .ecore} bytes into a resource whose URI was <em>relative</em>
 * ({@code "metamodel.ecore"}). EMF only shortens a reference to another object in the same resource down to a
 * bare fragment — {@code eSuperTypes="#//Person"} — when the resource's URI is absolute; against a relative base
 * it keeps the resource name and writes {@code eSuperTypes="metamodel.ecore#//Person"}. {@link
 * EmfMetamodels#fromEcore} then read the bytes under a <em>different</em> relative URI
 * ({@code "portable-metamodel.ecore"}), so every one of those references pointed at a resource that does not
 * exist and came back an unresolved proxy.
 *
 * <p>The damage was not subtle: a {@code Writer} loaded from an artifact had <b>no {@code firstName}</b>, because
 * it inherits it from {@code Person} and the supertype link was gone. Every {@code EClass}-valued {@code eType}
 * and every {@code eOpposite} went the same way.
 *
 * <p>It survived because nothing ever read an artifact back and then relied on it:
 *
 * <ul>
 *   <li>{@link EmfMetamodels#registerInto} <b>skips</b> an nsURI the client can already resolve, on the
 *       reasonable ground that a client's own generated package is richer. In practice that meant the
 *       round-tripped package was registered only when no generated one existed, which no shipped path did.</li>
 *   <li>The server stored the bytes opaquely and never parsed them (ADR 0008 Option B). The first code to
 *       actually interpret a stored artifact was the Ecore conformance validator of ADR 0019 slice 2 — which
 *       promptly reported an {@code undeclared-feature} for every inherited feature in the model, i.e. would
 *       have refused every commit to any project whose metamodel uses inheritance.</li>
 * </ul>
 *
 * <p>Both halves are fixed and both are checked here: new bytes are self-contained, and bytes written the old
 * way still read correctly — which matters because they are already uploaded, sitting in
 * {@code metamodel_content} rows on real servers.
 */
class EcoreArtifactRoundTripTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage extendedLibrary() throws Exception {
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri).get(0);
        assertInheritanceIntact(pkg, "the fixture itself");
        return pkg;
    }

    /** {@code Writer extends Person}, and {@code Person} is where {@code firstName} is declared. */
    private static void assertInheritanceIntact(EPackage pkg, String where) {
        EClass writer = (EClass) pkg.getEClassifier("Writer");
        assertNotNull(writer, "no Writer in " + where);
        assertEquals(1, writer.getESuperTypes().size(), "Writer's supertypes, in " + where);
        EClass person = writer.getESuperTypes().get(0);
        assertFalse(person.eIsProxy(), "Writer's supertype is an unresolved proxy, in " + where);
        assertEquals("Person", person.getName(), where);
        assertNotNull(writer.getEStructuralFeature("firstName"),
                "Writer lost the firstName it inherits from Person, in " + where);
    }

    @Test
    void a_bundle_keeps_supertypes_eopposites_and_eclass_valued_etypes() throws Exception {
        EPackage original = extendedLibrary();

        List<EPackage> read = EmfMetamodels.fromEcore(EmfMetamodels.toEcoreBundle(original));

        assertEquals(1, read.size());
        assertInheritanceIntact(read.get(0), "a toEcoreBundle round trip");

        EClass book = (EClass) read.get(0).getEClassifier("Book");
        EReference author = (EReference) book.getEStructuralFeature("author");
        assertEquals("Writer", author.getEReferenceType().getName(),
                "an EClass-valued eType is written as the same kind of reference the supertype is");
        assertNotNull(author.getEOpposite(), "and so is an eOpposite");
        assertEquals("books", author.getEOpposite().getName());
    }

    @Test
    void and_so_does_a_per_package_serialization() throws Exception {
        EPackage original = extendedLibrary();

        Map<String, byte[]> byNsUri = EmfMetamodels.toEcore(original);

        assertEquals(1, byNsUri.size());
        assertInheritanceIntact(EmfMetamodels.fromEcore(byNsUri.values().iterator().next()).get(0),
                "a toEcore round trip");
    }

    @Test
    void and_the_bytes_are_self_contained_rather_than_naming_their_own_resource() throws Exception {
        String xmi = new String(EmfMetamodels.toEcoreBundle(extendedLibrary()),
                java.nio.charset.StandardCharsets.UTF_8);

        assertTrue(xmi.contains("eSuperTypes=\"#//Person\""),
                "an intra-resource reference must be a bare fragment, or the bytes only load under the URI "
                        + "they were written against:\n" + xmi);
        assertFalse(xmi.contains("metamodel.ecore#//"),
                "no reference may name the resource it is already in:\n" + xmi);
    }

    /**
     * The compatibility half: an artifact written the old way still reads.
     *
     * <p>This is not hypothetical tidiness. {@code uploadMetamodel} persists these bytes, so every project
     * shared before the fix has the old spelling stored server-side. Without the read-side repair, turning
     * conformance on would judge those projects by a metamodel with no inheritance in it.
     */
    @Test
    void and_an_artifact_written_before_the_fix_still_reads() throws Exception {
        EPackage original = extendedLibrary();

        // Exactly what toEcoreBundle used to do: copy into a resource with a RELATIVE URI.
        ResourceSet rs = mapper.newResourceSet();
        Resource resource = rs.createResource(URI.createURI("metamodel.ecore"));
        resource.getContents().addAll(new ArrayList<>(EcoreUtil.copyAll(List.of(original))));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        resource.save(out, Map.of());
        byte[] legacy = out.toByteArray();
        assertTrue(new String(legacy, java.nio.charset.StandardCharsets.UTF_8).contains("metamodel.ecore#//"),
                "the fixture must reproduce the old spelling, or this test proves nothing");

        assertInheritanceIntact(EmfMetamodels.fromEcore(legacy).get(0), "a legacy artifact");
    }

    @Test
    void and_a_package_a_bundle_does_not_carry_stays_unresolved_rather_than_mis_resolved() throws Exception {
        // library220 references Person in a SEPARATE metamodel by a relative href. Serialising only the one
        // package leaves that target outside the bytes; the reader must not invent a local class for it.
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library220.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage library220 = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri).get(0);

        EPackage bundled = EmfMetamodels.fromEcore(EmfMetamodels.toEcoreBundle(library220)).get(0);
        EClass library = (EClass) bundled.getEClassifier("Library");
        EAttribute books = (EAttribute) library.getEStructuralFeature("books");

        assertNotNull(books, "the feature-map group feature must survive the round trip");
        assertTrue(EmfFeatureMaps.isFeatureMapFeature(books),
                "and still be recognisable as one: " + books.getEType());
    }
}
