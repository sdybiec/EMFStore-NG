package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The mapper reads the project it materializes; it does not fetch it for editing.
 *
 * <h2>The 1.23 GB a 44,000-track library could not fit</h2>
 *
 * <p>A library imported over several sessions opened once and then failed on every restart with
 * {@code OutOfMemoryError: Java heap space}. The stack named an {@code IdentityHashMap} resize inside
 * {@code EmfElementIds} — about 19.5 MB, which is the allocation that tipped the heap over and not the one that
 * filled it. The dominator tree named the occupant: a single {@code LinkedHashMap} of <b>855,734 entries retaining
 * 1,229,488,144 bytes</b>, and it was {@code BlobBackedProject.overlay}, reached as {@code CheckoutResult.project}.
 * 855,734 {@code InMemoryModelElement} <em>and</em> 855,734 {@code BasicEObjectImpl$EPropertiesHolderImpl} in the
 * same dump: the whole library resident twice over, once in server form and once in client form, because the second
 * was being built out of the first.
 *
 * <p>The cause is one word, four times. {@link EmfModelMapper#toResource} walks the whole project, and it walked it
 * through {@code Project.element(id)} — the accessor an <em>editor</em> uses, which a lazy project
 * <b>promotes</b> on so that an in-place {@code apply} is not lost. {@code BlobBackedProject}'s own class note says
 * what that costs in so many words: "a whole-project walk through {@code element} would promote the whole project —
 * which is what {@code elementForReading} exists to avoid". This is that walk, and it is on the path that runs at
 * <em>restart</em> and nowhere else, which is exactly when the user saw it. ADR 0017's premise — that a checkout
 * never has to be resident — held everywhere except the one place the checkout is actually consumed.
 *
 * <h2>Why a test about a call, and not about a state</h2>
 *
 * <p>Because nothing else can see it. {@code TheEncodeCopiesNothingTest} found the same thing about the blob encoder
 * and recorded the reason: "the two accessors are indistinguishable on every implementation that exists — which is
 * an argument for testing the <em>call</em>, since no state can tell them apart". Here it is worse than
 * indistinguishable: a promoted overlay answers every subsequent read with the same values, so the resource comes
 * out byte-identical and every existing mapper test stays green. The only difference is a gigabyte, and the only
 * instrument that sees it is a counter on the two accessors. {@code ACheckoutStaysLazyWhileItIsMappedTest} in the
 * integration module makes the same claim against a real {@code BlobBackedProject}, which is the end of the
 * argument; this is the fast half that will fail in seconds if the word is changed back.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheResourceIsBuiltByReadingTest {

    private static final int BOOKS = 40;

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage library = libraryMetamodel();

    @Nested
    class Materializing_a_whole_project {

        @Test
        void never_reaches_for_the_editing_accessor() {
            AtomicInteger forEditing = new AtomicInteger();
            AtomicInteger forReading = new AtomicInteger();
            Project watched = watching(domainProject(BOOKS), forEditing, forReading);

            mapper.toResource(watched, library, emptyResource());

            assertEquals(0, forEditing.get(),
                    "toResource called element(), which a lazy project promotes on -- so a checkout would be made "
                            + "wholly resident in order to map it, which is the restart OutOfMemoryError");
            assertTrue(forReading.get() >= BOOKS + 1,
                    "and it should have read every element at least once through elementForReading: "
                            + forReading.get());
        }

        /**
         * And exactly twice per element, which is the number the two passes make.
         *
         * <p>Pinned because pass 2 used to ask three times for the same element — once each for references, maps and
         * feature maps — and on a lazy project each ask is a fresh decode of that element's bytes. Hoisting them to
         * one local is not a tidy-up; it is two thirds of pass 2's decoding.
         */
        @Test
        void and_reads_each_element_once_per_pass_rather_than_once_per_feature_kind() {
            AtomicInteger forEditing = new AtomicInteger();
            AtomicInteger forReading = new AtomicInteger();
            Project watched = watching(domainProject(BOOKS), forEditing, forReading);

            mapper.toResource(watched, library, emptyResource());

            assertEquals(2 * (BOOKS + 1), forReading.get(),
                    "two passes over the project, one read each: " + forReading.get());
        }

        /**
         * Whereas the double can see an {@code element} call, which is what makes the zero above mean something.
         *
         * <p>Without this the test above would pass just as well against a watcher wired to the wrong method, or one
         * whose override the mapper reaches past.
         */
        @Test
        void whereas_asking_for_an_element_to_edit_is_visible_to_the_instrument() {
            AtomicInteger forEditing = new AtomicInteger();
            AtomicInteger forReading = new AtomicInteger();
            Project watched = watching(domainProject(1), forEditing, forReading);

            watched.element(ModelElementId.fromString("lib"));

            assertEquals(1, forEditing.get(), "the counter is on the accessor the mapper must not use");
            assertEquals(0, forReading.get(), "and the two are counted apart");
        }

        /** And what it builds is unchanged, which is the licence for reading a project it does not own. */
        @Test
        void and_the_resource_it_builds_is_the_same_either_way() {
            Project project = domainProject(BOOKS);

            XMIResource watchedRun = mapper.toResource(
                    watching(project, new AtomicInteger(), new AtomicInteger()), library, emptyResource());
            XMIResource plainRun = mapper.toResource(project, library, emptyResource());

            assertEquals(plainRun.getContents().size(), watchedRun.getContents().size(),
                    "the same roots");
            assertEquals(serialize(plainRun), serialize(watchedRun),
                    "a mapper that read rather than fetched wrote a different resource");
        }
    }

    @Nested
    class And_so_is_the_domain_only_view_it_is_usually_handed {

        /**
         * {@code domainOnly} is a whole-project walk too, and every production caller runs it immediately before
         * {@code toResource} — so promoting here would undo the fix above before it was reached.
         */
        @Test
        void which_copies_what_it_keeps_rather_than_promoting_what_it_passes() {
            ModelElementId root = ModelElementId.fromString("lib");
            InMemoryProject domain = new InMemoryProject();
            domain.addElement(ModelElement.create(root, "Library"));
            ProjectSpace space = new ProjectSpace("p", domain);
            new DirectoryFacade(space).createModel("", "Lib", root);
            AtomicInteger forEditing = new AtomicInteger();
            AtomicInteger forReading = new AtomicInteger();

            Project stripped = EmfModelMapper.domainOnly(watching(space.project(), forEditing, forReading));

            assertEquals(0, forEditing.get(),
                    "domainOnly called element(); the copy it keeps is its own and is released with it, but an "
                            + "overlay entry belongs to the source project and is not");
            assertTrue(forReading.get() > 0, "and it did read the project: " + forReading.get());
            assertTrue(stripped.contains(root), "while still producing the domain view");
        }
    }

    // ---- fixtures --------------------------------------------------------------

    /** library: Library{books:Book[* containment]} · Book{title:EString} */
    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);

        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        EReference books = f.createEReference();
        books.setName("books");
        books.setEType(book);
        books.setContainment(true);
        books.setUpperBound(-1);
        libraryClass.getEStructuralFeatures().add(books);

        EPackage pkg = f.createEPackage();
        pkg.setName("library");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.org/library");
        pkg.getEClassifiers().add(libraryClass);
        pkg.getEClassifiers().add(book);
        return pkg;
    }

    private static InMemoryProject domainProject(int books) {
        InMemoryProject project = new InMemoryProject();
        ModelElement root = ModelElement.create(ModelElementId.fromString("lib"), "Library");
        for (int i = 0; i < books; i++) {
            ModelElementId id = ModelElementId.fromString("b" + i);
            ModelElement book = ModelElement.create(id, "Book");
            book.setAttribute("title", "A title of a realistic length, number " + i);
            project.addElement(book);
            root.references("books").add(id);
        }
        project.addElement(root);
        return project;
    }

    private XMIResource emptyResource() {
        ResourceSet resourceSet = mapper.newResourceSet(library);
        return (XMIResource) resourceSet.createResource(URI.createURI("library.xmi"));
    }

    private static String serialize(XMIResource resource) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try {
            resource.save(bytes, null);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        return bytes.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * Records which accessor the mapper reaches for, since no state distinguishes them.
     *
     * <p>The same double {@code TheEncodeCopiesNothingTest} uses, for the same reason — and it has to be written out
     * rather than shared, because the two live in modules that do not see each other.
     */
    private static Project watching(Project delegate, AtomicInteger forEditing, AtomicInteger forReading) {
        return new Project() {
            @Override
            public boolean contains(ModelElementId id) {
                return delegate.contains(id);
            }

            @Override
            public ModelElement element(ModelElementId id) {
                forEditing.incrementAndGet();
                return delegate.element(id);
            }

            @Override
            public ModelElement elementForReading(ModelElementId id) {
                forReading.incrementAndGet();
                return delegate.elementForReading(id);
            }

            @Override
            public void addElement(ModelElement element) {
                delegate.addElement(element);
            }

            @Override
            public void removeElement(ModelElementId id) {
                delegate.removeElement(id);
            }

            @Override
            public Iterable<ModelElementId> elementIds() {
                return delegate.elementIds();
            }

            @Override
            public long structuralVersion() {
                return delegate.structuralVersion();
            }

            @Override
            public Project copy() {
                return delegate.copy();
            }
        };
    }
}
