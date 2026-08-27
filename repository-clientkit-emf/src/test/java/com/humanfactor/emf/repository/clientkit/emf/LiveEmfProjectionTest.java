package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What option D does beyond satisfying the shared contract: it applies spans <em>incrementally</em> rather than
 * rebuilding, which is the whole trade — and which is why it needs a self-check that a rebuilding projection does
 * not.
 */
class LiveEmfProjectionTest {

    private static final String ECORE = "/models/projection-contract.ecore";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage metamodel = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);
    private final InMemoryProject replica = new InMemoryProject();

    LiveEmfProjectionTest() {
        for (int i = 0; i < 3; i++) {
            InMemoryModelElement e = new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            e.setAttribute("name", "Name" + i);
            replica.addElement(e);
        }
    }

    private LiveEmfProjection projection() {
        return new LiveEmfProjection(replica, metamodel, VersionId.of("v1"), mapper);
    }

    private static List<AbstractOperation> rename(String id, String from, String to) {
        return List.of(new AttributeOperation(ModelElementId.fromString(id), "name", from, to));
    }

    private String nameIn(XMIResource resource, String id) {
        EObject eo = resource.getEObject(id);
        EStructuralFeature name = eo.eClass().getEStructuralFeature("name");
        return (String) eo.eGet(name);
    }

    @Test
    void theProjectionIsBuiltFromTheReplicaAndTypedAgainstTheMetamodel() {
        LiveEmfProjection projection = projection();
        assertEquals("Name0", nameIn(projection.projection(), "e0"));
        assertEquals("Entry", projection.projection().getEObject("e0").eClass().getName());
    }

    @Test
    void spansAreAppliedIncrementally() {
        LiveEmfProjection projection = projection();
        XMIResource before = projection.projection();

        for (AbstractOperation op : rename("e0", "Name0", "Renamed")) {
            op.apply(replica);
        }
        projection.onAdvanced(VersionId.of("v2"), rename("e0", "Name0", "Renamed"));

        assertEquals("Renamed", nameIn(projection.projection(), "e0"));
        assertTrue(before == projection.projection(),
                "the resource is mutated in place — an identity change would mean it rebuilt, which is option C");
        assertEquals(1, projection.stats().operationsApplied());
        assertEquals(VersionId.of("v2"), projection.version());
    }

    @Test
    void verifyIsQuietWhileTheProjectionCorrespondsToTheReplica() {
        LiveEmfProjection projection = projection();
        assertTrue(projection.verify().isEmpty());

        for (AbstractOperation op : rename("e1", "Name1", "Changed")) {
            op.apply(replica);
        }
        projection.onAdvanced(VersionId.of("v2"), rename("e1", "Name1", "Changed"));

        assertTrue(projection.verify().isEmpty(), "an applied span leaves the projection corresponding");
    }

    /**
     * Drift injected the way it happens in life — a span that reached the replica but not the projection, which is
     * what a dropped notification or a mishandled operation kind amounts to. Nothing throws, nothing logs, and the
     * projection serves a wrong answer indefinitely; {@code verify()} is the only thing that notices.
     */
    @Test
    void verifyCatchesAProjectionThatMissedASpan() {
        LiveEmfProjection projection = projection();

        for (AbstractOperation op : rename("e2", "Name2", "OnlyInTheReplica")) {
            op.apply(replica); // the replica moves...
        }
        // ...and the projection is never told.

        assertEquals("Name2", nameIn(projection.projection(), "e2"), "the projection is now serving a stale answer");
        var complaint = projection.verify();
        assertTrue(complaint.isPresent(), "and verify() must be what notices");
        assertTrue(complaint.get().contains("e2"), complaint.get());
        assertEquals(1, projection.stats().verifications());
    }

    /**
     * The sampling verifier is meant to be registered as a {@link GuardedReplica} version listener, which fires
     * off both locks — so the rebuild it performs does not stall readers. Asserted positively: a reader started
     * from inside the verifier must run to completion.
     */
    @Test
    void theSamplingVerifierRunsOffTheLockAndReportsDrift() throws Exception {
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        LiveEmfProjection projection = projection();
        List<String> divergences = new ArrayList<>();
        List<String> readDuringVerification = new ArrayList<>();

        guarded.addVersionListener(head -> {
            Thread reader = new Thread(() -> readDuringVerification.add(guarded.read(p -> "read ok")));
            reader.start();
            try {
                reader.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        guarded.addVersionListener(projection.samplingVerifier(1, divergences::add));

        // The projection is deliberately NOT registered with the guard, so the replica advances without it —
        // exactly the drift the sampler exists to find.
        guarded.advance(VersionId.of("v2"), rename("e0", "Name0", "MovedOn"));

        assertEquals(List.of("read ok"), readDuringVerification,
                "a reader must complete while a version listener verifies — listeners are off-lock");
        assertEquals(1, divergences.size(), "the sampler should have reported the drift: " + divergences);
        assertTrue(divergences.get(0).contains("e0"), divergences.get(0));
    }

    @Test
    void registeringWithAGuardedReplicaKeepsTheProjectionInStep() throws Exception {
        GuardedReplica guarded = new GuardedReplica(replica, VersionId.of("v1"));
        LiveEmfProjection projection = projection();
        guarded.register(projection);

        guarded.advance(VersionId.of("v2"), rename("e0", "Name0", "Together"));

        XMIResource read = guarded.readProjection(projection);
        assertEquals("Together", nameIn(read, "e0"));
        assertEquals(VersionId.of("v2"), projection.version(), "the projection tracks the version it was advanced to");
        assertTrue(projection.verify().isEmpty(), "and still corresponds to the replica");
    }

    @Test
    void aSamplingIntervalBelowOneIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> projection().samplingVerifier(0, ignored -> { }));
    }

    private static URI ecoreUri() {
        var url = LiveEmfProjectionTest.class.getResource(ECORE);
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
        try (InputStream in = LiveEmfProjectionTest.class.getResourceAsStream(ECORE)) {
            Path temp = Files.createTempFile("projection-contract", ".ecore");
            temp.toFile().deleteOnExit();
            Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            return URI.createFileURI(temp.toAbsolutePath().toString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
