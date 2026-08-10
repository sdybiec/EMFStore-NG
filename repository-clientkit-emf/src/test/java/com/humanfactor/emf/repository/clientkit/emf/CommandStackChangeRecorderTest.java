package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;

import org.eclipse.emf.common.command.AbstractCommand;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * The EMF command-stack listener (spec §5.2, §5.4): operations produced within one EMF
 * command are grouped into a single composite automatically, with no manual boundary calls.
 */
class CommandStackChangeRecorderTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId bookId = ModelElementId.fromString("book");

    private EClass bookClass;
    private EStructuralFeature title;
    private EStructuralFeature subtitle;

    private XMIResource resource;
    private CommandStack stack;
    private ProjectSpace ps;

    @BeforeEach
    void setUp() {
        EPackage library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("cmd.xmi"));
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "book");
        resource.getContents().add(book);

        stack = new BasicCommandStack();
        ps = new ProjectSpace("p", new InMemoryProject());
        new CommandStackChangeRecorder(resource, stack).install(ps);
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/cmd");
        lib.setNsPrefix("lib");
        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute t = f.createEAttribute();
        t.setName("title");
        t.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(t);
        EAttribute s = f.createEAttribute();
        s.setName("subtitle");
        s.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(s);
        lib.getEClassifiers().add(bookClass);
        this.title = t;
        this.subtitle = s;
        return lib;
    }

    private EObject book() {
        return resource.getEObject("book");
    }

    /** An EMF command whose {@code execute} runs the given model edits. */
    private static AbstractCommand command(Runnable body) {
        return new AbstractCommand() {
            @Override
            protected boolean prepare() {
                return true;
            }

            @Override
            public void execute() {
                body.run();
            }

            @Override
            public void redo() {
                body.run();
            }
        };
    }

    @Test
    void oneMultiEditCommandBecomesOneComposite() {
        stack.execute(command(() -> {
            book().eSet(title, "EMF");
            book().eSet(subtitle, "Eclipse Modeling Framework");
        }));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        CompositeOperation c = assertInstanceOf(CompositeOperation.class, ops.get(0));
        assertEquals(2, c.subOperations().size());
    }

    @Test
    void singleEditCommandIsNotWrappedInASingletonComposite() {
        stack.execute(command(() -> book().eSet(title, "EMF")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(1, ops.size());
        assertInstanceOf(AttributeOperation.class, ops.get(0)); // recorded as-is, no composite
    }

    @Test
    void separateCommandsAreRecordedAsSeparateOperations() {
        stack.execute(command(() -> book().eSet(title, "v1")));
        stack.execute(command(() -> book().eSet(title, "v2")));

        List<AbstractOperation> ops = ps.pendingOperations();
        assertEquals(2, ops.size());
        assertEquals("v1", ((AttributeOperation) ops.get(0)).newValue());
        assertEquals("v2", ((AttributeOperation) ops.get(1)).newValue());
    }

    @Test
    void groupedCompositeReplaysToTheSameState() {
        stack.execute(command(() -> {
            book().eSet(title, "EMF");
            book().eSet(subtitle, "Eclipse Modeling Framework");
        }));

        Project replayed = new InMemoryProject();
        replayed.addElement(com.humanfactor.emf.repository.model.ModelElement.create(bookId, "Book")); // pre-existing book
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }
}
