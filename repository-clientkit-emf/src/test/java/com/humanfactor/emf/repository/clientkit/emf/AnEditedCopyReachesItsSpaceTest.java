package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * <b>An edit made on a copy of a space's project reaches the space</b>, with nothing telling the recorder it is a
 * copy: it sees that the space's project is not a write-through {@code EmfProject} over the model it watches.
 *
 * <p>The workbench's live editor materializes the space's project into an EMF resource and edits that copy.
 * {@code ProjectSpace.record} only appends to the pending list and expects its caller to have applied the
 * operation to the space's project already, so the editor's edits reached the pending list, and the commit, but
 * never the space's own project. Reported as a drag-and-drop reorder of the Gutenberg Library's writers, which a
 * second workbench checked out correctly while the author's own editor showed the original order after the commit.
 *
 * <p>The fixture is a plain containment list, as the Gutenberg metamodel's {@code writers} is, plus an attribute,
 * because the defect is not about moves. Each test reads the space's project the way a rebuilt editor would, by
 * materializing it, and compares that with the copy the edits were made on.
 */
class AnEditedCopyReachesItsSpaceTest {

    private EPackage pkg;
    private EReference writers;
    private EAttribute name;
    private ProjectSpace space;
    private XMIResource copy;
    private EObject library;

    @BeforeEach
    void aSpaceAndAnEditorCopyOfIt() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsURI("http://example.org/edited-copy");
        pkg.setNsPrefix("lib");
        EClass writer = f.createEClass();
        writer.setName("Writer");
        name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        writer.getEStructuralFeatures().add(name);
        EClass lib = f.createEClass();
        lib.setName("Library");
        writers = f.createEReference();
        writers.setName("writers");
        writers.setEType(writer);
        writers.setContainment(true);
        writers.setUpperBound(-1);
        lib.getEStructuralFeatures().add(writers);
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(lib);

        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource original = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("original.xmi"));
        EObject root = EcoreUtil.create(lib);
        original.setID(root, "lib");
        original.getContents().add(root);
        for (int i = 1; i <= 5; i++) {
            EObject w = EcoreUtil.create(writer);
            w.eSet(name, "Writer" + i);
            original.setID(w, "w" + i);
            listOf(root).add(w);
        }
        space = new ProjectSpace("p", mapper.toProject(original));

        // The editor's model: a copy materialized from the space's project, as VellumLiveResource builds it.
        copy = mapper.toResource(space.project(), pkg, mapper.newResourceSet(pkg), URI.createURI("live.xmi"));
        library = copy.getContents().get(0);
    }

    @Test
    void aMoveAndASetThroughTheNotificationRecorderReachTheSpace() {
        new NotificationChangeRecorder(copy).install(() -> space);

        listOf(library).move(0, 4);
        listOf(library).get(1).eSet(name, "Renamed");

        assertEquals(List.of("w5:Writer5", "w1:Renamed", "w2:Writer2", "w3:Writer3", "w4:Writer4"), names(library),
                "the edits did not take effect on the copy, so the rest of this test proves nothing");
        assertEquals(names(library), rebuilt(space.project()),
                "the copy shows the edits, but the space's project does not: a commit would advance the space with "
                        + "the old content, and a rebuilt editor would show the edits undone");
    }

    @Test
    void aCommandRecordedPerCommandReachesTheSpaceAndAnUndoPopLeavesIt() {
        VellumCommandStack stack = new VellumCommandStack();
        AdapterFactoryEditingDomain domain =
                new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack);
        new CommandStackChangeRecorder(copy, stack).install(() -> space);
        List<String> before = rebuilt(space.project());

        stack.execute(MoveCommand.create(domain, library, writers, listOf(library).get(4), 0));
        stack.execute(SetCommand.create(domain, listOf(library).get(1), name, "Renamed"));
        assertEquals(names(library), rebuilt(space.project()), "both commands must reach the space's project");

        stack.undo();
        stack.undo();
        assertEquals(before, names(library), "undo did not restore the copy, so the rest proves nothing");
        assertEquals(0, space.pendingOperations().size(),
                "an undo of the latest command pops its entry rather than recording an inverse");
        assertEquals(before, rebuilt(space.project()),
                "a popped command must also be reversed on the space's project: the EMF undo reverted only the copy");

        stack.redo();
        assertEquals(names(library), rebuilt(space.project()), "a redo records again, and must apply again");
    }

    // ---------------------------------------------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private EList<EObject> listOf(EObject owner) {
        return (EList<EObject>) owner.eGet(writers);
    }

    private List<String> names(EObject lib) {
        List<String> out = new ArrayList<>();
        for (EObject w : listOf(lib)) {
            out.add(((XMIResource) w.eResource()).getID(w) + ":" + w.eGet(name));
        }
        return out;
    }

    /** The space's project, materialized the way a rebuilt editor would see it. */
    private List<String> rebuilt(Project project) {
        ResourceSet rs = new EmfModelMapper().newResourceSet(pkg);
        XMIResource fresh = new EmfModelMapper().toResource(project, pkg, rs, URI.createURI("rebuilt.xmi"));
        return names(fresh.getContents().get(0));
    }
}
