package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.humanfactor.emf.repository.model.ContainmentEdges;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * <b>A real metamodel's feature-map containment reaches the shared containment walk.</b>
 *
 * <p>{@code library230}'s {@code Library.books} is a feature-map group whose {@code borrowedBooks} and
 * {@code returnedBooks} members contain {@code Book}s. {@link EcoreContainmentPolicy} declares the members, as EMF does,
 * and {@link ContainmentEdges} asked only about the group, so every book in a library mapped from EMF had no container
 * as far as the integrity checks, the delete cascade and presence's rollup could tell. The unit cases are
 * {@code AFeatureMapMemberCanBeContainmentTest}'s, in core; this is the two halves meeting on a mapped model.
 */
class AFeatureMapsContainmentReachesTheSharedWalkTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    @SuppressWarnings("unchecked")
    @Test
    void aMappedLibrarysBooksAreContainedByIt() throws Exception {
        EPackage pkg = mapper.loadMetamodel(mapper.newResourceSet(), URI.createFileURI(
                Path.of(getClass().getResource("/models/library230.ecore").toURI()).toAbsolutePath().toString())).get(0);
        EClass libraryClass = (EClass) pkg.getEClassifier("Library");
        EClass bookClass = (EClass) pkg.getEClassifier("Book");
        EClass writerClass = (EClass) pkg.getEClassifier("Writer");
        XMIResource resource = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("lib.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        resource.getContents().add(library);
        resource.setID(library, "lib");
        EObject writer = EcoreUtil.create(writerClass);
        ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature("writers"))).add(writer);
        resource.setID(writer, "w1");
        for (String[] book : new String[][] {{"borrowedBooks", "b1"}, {"returnedBooks", "b2"}}) {
            EObject created = EcoreUtil.create(bookClass);
            ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature(book[0]))).add(created);
            resource.setID(created, book[1]);
            created.eSet(bookClass.getEStructuralFeature("author"), writer); // Writer.books: a cross-reference
        }
        Project project = mapper.toProject(resource);
        ContainmentPolicy policy = EcoreContainmentPolicy.of(pkg);
        assertFalse(policy.isContainment("Library", "books"), "the premise: EMF declares the members, not the group");

        Map<ModelElementId, ModelElementId> containerOf = ContainmentEdges.all(project, policy).stream()
                .collect(Collectors.toMap(ContainmentEdges.Edge::child, ContainmentEdges.Edge::parent));

        ModelElementId lib = ModelElementId.fromString("lib");
        assertEquals(Map.of(ModelElementId.fromString("w1"), lib,
                        ModelElementId.fromString("b1"), lib,
                        ModelElementId.fromString("b2"), lib), containerOf,
                "each book is contained once, by the library, and the writer's books are not containment");
    }
}
