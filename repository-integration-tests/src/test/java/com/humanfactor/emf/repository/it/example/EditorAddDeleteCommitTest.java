package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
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
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.command.DeleteCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression: adding and deleting model elements in the reflective editor, then committing, must succeed. Deleting an
 * element that was <em>never touched before</em> (a checked-out element, not one created this session) used to fail
 * commit with "delete of unknown element": EMF clears an element's xmi:id on detach, and the change recorder sees the
 * removal only afterwards, so it minted a fresh id for the delete — one the server never saw. {@code EmfElementIds}
 * now seeds its id memo from the materialized model, so the delete resolves to the checked-out id.
 */
class EditorAddDeleteCommitTest {

    private static final String PROJECT = "gutenberg-library";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    @Test
    @SuppressWarnings("unchecked")
    void addingAndDeletingElementsInTheEditorCommitsCleanly() {
        RepositoryHttpServer server = startServer();
        try {
            URI baseUri = URI.create("http://localhost:" + server.port());
            RepositoryHttpClient alice = login(baseUri);
            EmfModelMapper mapper = new EmfModelMapper();
            EPackage lib = libraryMetamodel();
            EClass libraryClass = (EClass) lib.getEClassifier("Library");
            EClass bookClass = (EClass) lib.getEClassifier("Book");
            EReference books = (EReference) libraryClass.getEStructuralFeature("books");
            EAttribute title = (EAttribute) bookClass.getEStructuralFeature("title");

            // A shared library with two existing books, checked out into an editor.
            XMIResource authored = (XMIResource) mapper.newResourceSet(lib)
                    .createResource(org.eclipse.emf.common.util.URI.createURI("g.library"));
            EObject library = EcoreUtil.create(libraryClass);
            authored.getContents().add(library);
            authored.setID(library, "library");
            for (int i = 0; i < 2; i++) {
                EObject b = EcoreUtil.create(bookClass);
                b.eSet(title, "Existing " + i);
                ((List<EObject>) library.eGet(books)).add(b);
                authored.setID(b, "book-" + i);
            }
            Project structured = mapper.toStructuredProject(authored, PROJECT, lib.getNsURI());
            alice.share(PROJECT, structured, LOG);

            // Materialize the editor as the workbench does: toResource + recorder + reflective editing domain.
            ProjectSpace space = new ProjectSpace(PROJECT, EmfModelMapper.domainOnly(structured), VersionId.of("v0"));
            ResourceSet rs = mapper.newResourceSet(lib);
            XMIResource live = mapper.toResource(EmfModelMapper.domainOnly(structured), lib, rs,
                    org.eclipse.emf.common.util.URI.createURI(PROJECT));
            new NotificationChangeRecorder(live).install(space);
            ComposedAdapterFactory af = new ComposedAdapterFactory();
            af.addAdapterFactory(new ResourceItemProviderAdapterFactory());
            af.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
            AdapterFactoryEditingDomain domain = new AdapterFactoryEditingDomain(af, new BasicCommandStack(), rs);
            EObject liveLibrary = live.getContents().get(0);
            EReference liveBooks = (EReference) liveLibrary.eClass().getEStructuralFeature("books");

            // Add a new book (and set its title)...
            Command add = CreateChildCommand.create(domain, liveLibrary,
                    domain.getNewChildDescriptors(liveLibrary, null).iterator().next(), List.of(liveLibrary));
            domain.getCommandStack().execute(add);
            EObject newBook = ((List<EObject>) liveLibrary.eGet(liveBooks)).stream()
                    .filter(b -> live.getID(b) == null || !live.getID(b).startsWith("book-"))
                    .reduce((a, b) -> b).orElseThrow();
            newBook.eSet((EAttribute) newBook.eClass().getEStructuralFeature("title"), "Newly Added");

            // ...delete an existing, never-before-touched book, and the new one.
            EObject existing0 = ((List<EObject>) liveLibrary.eGet(liveBooks)).stream()
                    .filter(b -> "book-0".equals(live.getID(b))).findFirst().orElseThrow();
            domain.getCommandStack().execute(DeleteCommand.create(domain, existing0));
            domain.getCommandStack().execute(DeleteCommand.create(domain, newBook));

            CommitResult result = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice, space))
                    .commit("alice", "add and delete");
            assertTrue(result.isCommitted(),
                    "adding and deleting elements commits cleanly — the delete names the checked-out id, not a fresh one");

            // The server reflects it: book-0 is deleted, book-1 (untouched) remains, the added-then-deleted book is absent.
            CheckoutResult after = login(baseUri).checkout(PROJECT, Branch.DEFAULT);
            assertFalse(after.project().contains(ModelElementId.fromString("book-0")), "the deleted existing book is gone");
            assertTrue(after.project().contains(ModelElementId.fromString("book-1")), "the untouched book remains");
        } finally {
            server.stop();
        }
    }

    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute t = f.createEAttribute();
        t.setName("title");
        t.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(t);
        EClass library = f.createEClass();
        library.setName("Library");
        EReference books = f.createEReference();
        books.setName("books");
        books.setContainment(true);
        books.setUpperBound(-1);
        books.setEType(book);
        library.getEStructuralFeatures().add(books);
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(book);
        pkg.getEClassifiers().add(library);
        return pkg;
    }

    private static RepositoryHttpServer startServer() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        return new RepositoryHttpServer(secured, sessions, 0).start();
    }

    private static RepositoryHttpClient login(URI baseUri) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }
}
