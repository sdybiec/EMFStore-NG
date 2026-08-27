package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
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
 * A live, incrementally-maintained EMF projection satisfies the same {@link ProjectionCacheContract} as a
 * version-keyed memo and the rebuild-from-scratch oracle — which is the payoff from writing the contract before
 * writing any implementation. This one mutates an EMF model in place, forty spans deep, and no case in the
 * contract can tell it apart from one that rebuilds every time.
 *
 * <p>It is also the first implementation to need {@link #assertProjectionsEqual}. An {@code XMIResource} has no
 * value equality, so the neutral default would compare object identity and pass trivially; the override compares
 * both sides through {@link EmfModelMapper#toProject}, which is a structural comparison of what the models
 * <em>mean</em>. Phase 1 predicted this hook would be needed here and left it as the one thing the neutral
 * contract admits it cannot know.
 */
class LiveEmfProjectionConformanceTest extends ProjectionCacheContract<XMIResource> {

    private static final String ECORE = "/models/projection-contract.ecore";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage metamodel = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);

    @Override
    protected ProjectionCache<XMIResource> cacheOver(Project replica, Function<Project, XMIResource> deriver) {
        // null, not a placeholder version: the contract's replica has not been advanced yet, and the seam says
        // version() is null until it has been.
        return new LiveEmfProjection(replica, metamodel, null, mapper);
    }

    @Override
    protected Function<Project, XMIResource> deriver() {
        return project -> mapper.toResource(project, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("expected.xmi"));
    }

    /**
     * Structural comparison, because EMF gives us no other kind. Both resources are mapped back to the neutral
     * model and compared there, so a difference in EMF object identity — which is expected and irrelevant, since
     * one side was just built and the other has been mutated forty times — does not read as a divergence, while a
     * difference in an attribute, a reference or the element set does.
     */
    @Override
    protected void assertProjectionsEqual(XMIResource expected, XMIResource actual, String message) {
        Project fromExpected = mapper.toProject(expected);
        Project fromActual = mapper.toProject(actual);
        for (ModelElementId id : fromExpected.elementIds()) {
            assertEquals(fromExpected.element(id), fromActual.element(id),
                    message + " [element " + id + "]");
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

    private static URI ecoreUri() {
        var url = LiveEmfProjectionConformanceTest.class.getResource(ECORE);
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
        try (InputStream in = LiveEmfProjectionConformanceTest.class.getResourceAsStream(ECORE)) {
            Path temp = Files.createTempFile("projection-contract", ".ecore");
            temp.toFile().deleteOnExit();
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            return URI.createFileURI(temp.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
