package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.testkit.ProjectionCacheContract;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What every EMF projection has to supply to run the shared {@link ProjectionCacheContract}, in one place — so a
 * concrete option is exactly one method: {@code cacheOver}.
 *
 * <p>The point of factoring it is not brevity. Options C and D differ in when they materialize and in whether they
 * can drift; they must not differ in <em>how they are judged</em>. Two subclasses with two copies of the
 * comparison could quietly diverge, and the contract's central claim — that an implementation is correct exactly
 * when it equals a fresh derivation — would then mean two different things for the two options it is supposed to
 * hold identical.
 */
abstract class EmfProjectionContract extends ProjectionCacheContract<XMIResource> {

    private static final String ECORE = "/models/projection-contract.ecore";

    protected final EmfModelMapper mapper = new EmfModelMapper();
    protected final EPackage metamodel = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);

    @Override
    protected Function<Project, XMIResource> deriver() {
        return project -> mapper.toResource(project, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("expected.xmi"));
    }

    /**
     * Structural comparison, because EMF gives us no other kind. An {@code XMIResource} has no value equality, so
     * the neutral default would compare object identity and pass trivially. Both sides are mapped back to the
     * neutral model and compared there, so a difference in EMF object identity — expected and irrelevant, since
     * one side was just built and the other may have been mutated forty times — does not read as a divergence,
     * while a difference in an attribute, a reference or the element set does.
     */
    @Override
    protected void assertProjectionsEqual(XMIResource expected, XMIResource actual, String message) {
        Project fromExpected = mapper.toProject(expected);
        Project fromActual = mapper.toProject(actual);
        for (ModelElementId id : fromExpected.elementIds()) {
            assertEquals(fromExpected.element(id), fromActual.element(id), message + " [element " + id + "]");
        }
        assertEquals(count(fromExpected), count(fromActual), message + " [element count]");
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    static URI ecoreUri() {
        var url = EmfProjectionContract.class.getResource(ECORE);
        if (url == null) {
            throw new IllegalStateException(ECORE + " is not on the test classpath");
        }
        try {
            Path onDisk = Path.of(url.toURI());
            if (Files.isRegularFile(onDisk)) {
                return URI.createFileURI(onDisk.toAbsolutePath().toString());
            }
        } catch (RuntimeException | java.net.URISyntaxException notAFile) {
            // packaged in a jar → copy it out
        }
        try (InputStream in = EmfProjectionContract.class.getResourceAsStream(ECORE)) {
            Path temp = Files.createTempFile("projection-contract", ".ecore");
            temp.toFile().deleteOnExit();
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            return URI.createFileURI(temp.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
