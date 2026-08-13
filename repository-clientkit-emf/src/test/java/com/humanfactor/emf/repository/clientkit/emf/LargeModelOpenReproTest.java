package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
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
 * Characterizes {@code ProjectNode.open()} for a large checked-out model — the path that materializes a project's
 * durable snapshot from disk. A Gutenberg-scale library (23,301 writers) checkpoints and reopens with its content
 * intact, so a model this size round-trips through the durable store.
 *
 * <p><b>Why this matters (root-cause note).</b> The durable snapshot is written and read with Java serialization
 * ({@code FilesystemWorkspaceStore} uses {@code ObjectOutputStream}/{@code ObjectInputStream}). That has two
 * scaling hazards for very large models, so opening one is not free:
 * <ul>
 *   <li><b>Memory.</b> {@code ObjectOutputStream} keeps a handle table referencing <em>every</em> object it writes
 *       (for back-references), and the read rebuilds the whole graph plus its own table — a peak of roughly twice
 *       the model's steady-state size. Measured on a 1&nbsp;GB heap: ~260&nbsp;MB at 50k elements, ~790&nbsp;MB at
 *       250k, and {@code OutOfMemoryError} (in {@code HandleTable.growEntries}) around 300–500k. So there is a hard
 *       element ceiling proportional to {@code -Xmx}.</li>
 *   <li><b>Stack.</b> {@code readObject}/{@code writeObject} recurse by object-graph depth, so a deeply-nested model
 *       can {@code StackOverflowError} on open — a hard, often trace-less crash.</li>
 * </ul>
 * The consequence for the UI: materializing a large model must never run on the UI thread, where an OOM/SOE becomes
 * a trace-less workbench crash (the History Browser used to force exactly that on selection — now fixed). This test
 * pins that a Gutenberg-scale model is comfortably under the ceiling and reopens correctly.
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

        WorkspaceModel workspace = WorkspaceModel.atRoot(root);
        workspace.restore();
        workspace.createLocal("gutenberg-library", "Gutenberg Library", structured); // durable checkpoint
        workspace.persist();

        // Fresh workspace → the node is unopened, exactly like a checkout restored at launch. open() reads the
        // Java-serialized snapshot back (the path that froze/crashed the UI thread before it was moved off it).
        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();
        ProjectNode node = reloaded.project("Gutenberg Library").orElseThrow();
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
