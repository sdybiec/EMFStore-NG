package com.humanfactor.emf.swt.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ItemProviderLabeller;
import com.humanfactor.emf.repository.clientkit.sync.ElementLabeller;
import com.humanfactor.emf.repository.clientkit.sync.ElementLabellers;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * <b>While an editing session is open, the change trees name its model as its item providers do.</b>
 *
 * <p>Asked for after the workbench gained it: the SDK's plain-SWT editor showed a Book with a title and no {@code name}
 * attribute as "Book b1" in any change tree it drew. One labeller is shared by every open session and installed from the
 * first opening to the last closing, and a host that installed its own keeps it ({@link SessionLabels} says why).
 */
class AnOpenEditingSessionLabelsTheChangeTreesTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    @AfterEach
    void noLabellerLeftBehind() {
        ElementLabellers.install(null);
    }

    @Test
    void anOpenSessionLabelsItsModelAndTheLastToCloseTakesTheLabelsAway() {
        ModelElement book = book("b1", "Dune");
        assertEquals("Book b1", namesFor(book).nameOf(book.id()), "the premise: a Book has no name attribute");

        VellumEmfEditingSession first = session();
        VellumEmfEditingSession second = session();
        assertInstanceOf(ItemProviderLabeller.class, ElementLabellers.current());
        assertEquals("Book Dune", namesFor(book).nameOf(book.id()));
        assertEquals("Title", namesFor(book).featureName("Book", "title"));

        first.close();
        assertEquals("Book Dune", namesFor(book).nameOf(book.id()), "a session still open keeps its labels");

        second.close();
        assertNull(ElementLabellers.current(), "the last session to close left its labeller installed");
        assertEquals("Book b1", namesFor(book).nameOf(book.id()));
    }

    @Test
    void aHostsOwnLabellerIsNeitherReplacedNorTakenAway() {
        ElementLabeller hosts = hostsLabeller();
        ElementLabellers.install(hosts);

        VellumEmfEditingSession session = session();
        assertSame(hosts, ElementLabellers.current(), "the session replaced the host's labeller");
        session.close();
        assertSame(hosts, ElementLabellers.current(), "closing the session took the host's labeller away");
    }

    /** The host installs its own while a session is open: closing the session takes away only what it installed. */
    @Test
    void aLabellerTheHostInstallsLaterSurvivesTheSessionClosing() {
        VellumEmfEditingSession session = session();
        assertInstanceOf(ItemProviderLabeller.class, ElementLabellers.current());
        ElementLabeller hosts = hostsLabeller();
        ElementLabellers.install(hosts);

        session.close();
        assertSame(hosts, ElementLabellers.current(), "closing the session took away a labeller it did not install");
    }

    private static ElementLabeller hostsLabeller() {
        return new ElementLabeller() {
            @Override public String text(ModelElement element) {
                return "host's " + element.type();
            }

            @Override public Object image(ModelElement element) {
                return null;
            }

            @Override public String featureName(String type, String feature) {
                return null;
            }

            @Override public String valueText(String type, String feature, Object value) {
                return null;
            }
        };
    }

    private VellumEmfEditingSession session() {
        EPackage library = metamodel();
        XMIResource resource = (XMIResource) mapper.newResourceSet(library).createResource(URI.createURI("lib.xmi"));
        return new VellumEmfEditingSession(new ProjectSpace("p", new InMemoryProject()), resource);
    }

    private static NameResolver namesFor(ModelElement element) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(element);
        return NameResolver.forProject(project);
    }

    private static ModelElement book(String id, String title) {
        InMemoryModelElement book = new InMemoryModelElement(ModelElementId.fromString(id), "Book");
        book.setAttribute("title", title);
        return book;
    }

    /** A dynamic metamodel with one class, Book, labelled by its title: no generated code, no {@code name}. */
    private static EPackage metamodel() {
        EcoreFactory ecore = EcoreFactory.eINSTANCE;
        EPackage library = ecore.createEPackage();
        library.setName("library");
        library.setNsPrefix("library");
        library.setNsURI("http://example.org/session-labels-test");
        EClass bookClass = ecore.createEClass();
        bookClass.setName("Book");
        EAttribute title = ecore.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(title);
        library.getEClassifiers().add(bookClass);
        return library;
    }
}
