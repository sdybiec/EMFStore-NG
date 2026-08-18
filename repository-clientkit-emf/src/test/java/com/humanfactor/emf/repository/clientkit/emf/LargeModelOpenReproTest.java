package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Characterizes {@code ProjectSpaceView.open()} for a large checked-out model — the path that materializes a project's
 * durable snapshot from disk. A Gutenberg-scale library (23,301 writers) checkpoints and reopens with its content
 * intact, so a model this size round-trips through the durable store.
 *
 * <p><b>Why this matters (root-cause note).</b> The durable snapshot <em>used to be</em> Java-serialized, which had
 * two scaling hazards: {@code ObjectOutputStream} kept a handle table referencing every object (a peak of ~2x the
 * model's size — {@code OutOfMemoryError} in {@code HandleTable.growEntries} around 300–500k elements on a 1&nbsp;GB
 * heap), and {@code readObject}/{@code writeObject} recursed by object-graph depth (a {@code StackOverflowError} risk
 * for deeply-nested models — a trace-less crash). It is now streamed one element at a time
 * ({@code WireCodec.writeProjectStream}/{@code readProjectStream}): only a single element's encoding is in memory and
 * the per-element decode has bounded depth, so neither memory nor stack scales with the element count. Measured on
 * the same 1&nbsp;GB heap, the switch cut the 250k peak from ~790&nbsp;MB to ~550&nbsp;MB and moved the ceiling past
 * 500k (which previously OOM'd). Opening a large model must still avoid the UI thread (the History Browser no longer
 * forces it on selection); this test pins that a Gutenberg-scale model reopens correctly through the streaming form.
 */
class LargeModelOpenReproTest {

    private static final int WRITERS = 23_301; // the reported "22,301 more" page + the first window

    @Test
    void aGutenbergScaleModelReopensFromItsDurableSnapshot(@TempDir Path root) {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage library = libraryMetamodel();
        XMIResource authored = (XMIResource) mapper.newResourceSet(library)
                .createResource(URI.createURI("gutenberg.library"));
        buildLibrary(library, authored, WRITERS);
        Project structured = mapper.toStructuredProject(authored, "Gutenberg Library", library.getNsURI());

        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        workspace.createLocal("gutenberg-library", "Gutenberg Library", structured); // durable checkpoint
        workspace.persist();

        // Fresh workspace → the node is unopened, exactly like a checkout restored at launch. open() reads the
        // Java-serialized snapshot back (the path that froze/crashed the UI thread before it was moved off it).
        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        ProjectSpaceView node = reloaded.project("Gutenberg Library").orElseThrow();
        Project reopened = node.open().project();

        assertTrue(reopened.contains(ModelElementId.fromString("library")), "the library root round-tripped");
        assertTrue(reopened.contains(ModelElementId.fromString("w0")), "the first writer round-tripped");
        assertTrue(reopened.contains(ModelElementId.fromString("w" + (WRITERS - 1))),
                "the last writer round-tripped — the whole large snapshot reopened");
    }

    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        EAttribute writerName = f.createEAttribute();
        writerName.setName("name");
        writerName.setEType(EcorePackage.Literals.ESTRING);
        writer.getEStructuralFeatures().add(writerName);
        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        EReference writers = f.createEReference();
        writers.setName("writers");
        writers.setContainment(true);
        writers.setUpperBound(-1);
        writers.setEType(writer);
        libraryClass.getEStructuralFeatures().add(writers);
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(libraryClass);
        return pkg;
    }

    private static void buildLibrary(EPackage library, XMIResource resource, int writers) {
        EClass libraryClass = (EClass) library.getEClassifier("Library");
        EClass writerClass = (EClass) library.getEClassifier("Writer");
        EAttribute writerName = (EAttribute) writerClass.getEStructuralFeature("name");
        EReference writersRef = (EReference) libraryClass.getEStructuralFeature("writers");
        EObject libraryRoot = EcoreUtil.create(libraryClass);
        resource.getContents().add(libraryRoot);
        resource.setID(libraryRoot, "library");
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) libraryRoot.eGet(writersRef);
        for (int i = 0; i < writers; i++) {
            EObject w = EcoreUtil.create(writerClass);
            w.eSet(writerName, "Writer " + i);
            list.add(w);
            resource.setID(w, "w" + i);
        }
    }
}
