package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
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

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.CreateChildCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ComposedAdapterFactory;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.eclipse.emf.edit.provider.resource.ResourceItemProviderAdapterFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end proof that a model edit made through the reflective editor's command path commits <b>over the wire</b>.
 * A model is shared and checked out over a real HTTP server; it is then materialized exactly as
 * {@code ReflectiveModelEditor.buildLiveResource} does — an EMF resource with a {@link NotificationChangeRecorder}
 * installed on the checked-out {@link ProjectSpace} — and edited with the same EMF commands the editor's actions run
 * (a {@link SetCommand} for an attribute, a {@link CreateChildCommand} for the New Child menu). The recorder turns
 * those edits into pending operations, which the M5 {@link CommitViewModel} over a {@link ControllerSyncGateway}
 * sends to the server. A fresh checkout confirms the server advanced to a new version carrying both edits.
 */
class ModelEditCommitOverHttpTest {

    private static final String PROJECT = "library";
    private static final String LIB_NS = "http://example.com/lib/1.0.0";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private final EmfModelMapper mapper = new EmfModelMapper();
    private EPackage metamodel;

    private RepositoryHttpServer server;
    private java.net.URI baseUri;

    @BeforeEach
    void start() {
        metamodel = buildLibraryMetamodel();
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = java.net.URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void anEditorEditCommitsOverTheWireAndSurvivesReCheckout() {
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");

        // Share a model with one book titled "Old".
        alice.share(PROJECT, initialLibrary("Old"), LOG);

        // Check it out over the wire and materialize it the way the reflective editor does.
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
        VersionId base = checkout.version();
        ProjectSpace space = new ProjectSpace(PROJECT, checkout.project(), base);

        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource = mapper.toResource(
                EmfModelMapper.domainOnly(space.project()), metamodel, resourceSet, URI.createURI("live.xmi"));
        new NotificationChangeRecorder(resource).install(space); // EMF edits -> recorded ops on the space

        AdapterFactoryEditingDomain editingDomain = editingDomain(resourceSet);

        EObject library = resource.getContents().get(0);
        EStructuralFeature books = library.eClass().getEStructuralFeature("books");
        EObject book = (EObject) ((List<?>) library.eGet(books)).get(0);
        assertEquals("Old", book.eGet(book.eClass().getEStructuralFeature("title")));

        // Edit through the editor's command path: rename the book (Properties/SetCommand) and add a new one (New Child).
        editingDomain.getCommandStack().execute(
                SetCommand.create(editingDomain, book, book.eClass().getEStructuralFeature("title"), "New"));
        editingDomain.getCommandStack().execute(CreateChildCommand.create(
                editingDomain, library, editingDomain.getNewChildDescriptors(library, null).iterator().next(),
                List.of(library)));

        assertTrue(space.hasPendingOperations(), "the editor edits were recorded as pending operations");

        // Commit over the wire through the M5 view-model + controller gateway.
        CommitViewModel commit = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice, space));
        assertTrue(commit.canCommit());
        assertTrue(commit.preview().overallCount() >= 2, "the set + create are staged for commit");
        CommitResult result = commit.commit("alice", "rename a book and add one");

        assertTrue(result.isCommitted(), "the server accepted the commit");
        assertNotEquals(base, result.newVersion(), "the server advanced to a new version");
        assertEquals(result.newVersion(), alice.headOf(PROJECT, Branch.DEFAULT), "head is the committed version");
        assertFalse(space.hasPendingOperations(), "pending cleared after a confirmed commit");

        // Re-check out over the wire: the edits are durably on the server.
        CheckoutResult reChecked = alice.checkout(PROJECT, Branch.DEFAULT);
        assertEquals(result.newVersion(), reChecked.version());
        XMIResource fresh = mapper.toResource(
                EmfModelMapper.domainOnly(reChecked.project()), metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("fresh.xmi"));
        EObject freshLibrary = fresh.getContents().get(0);
        List<?> freshBooks = (List<?>) freshLibrary.eGet(freshLibrary.eClass().getEStructuralFeature("books"));
        assertEquals(2, freshBooks.size(), "the added book round-tripped through the server");
        assertEquals(1, freshBooks.stream()
                .filter(b -> "New".equals(((EObject) b).eGet(((EObject) b).eClass().getEStructuralFeature("title"))))
                .count(), "the renamed book round-tripped through the server");
        space.close();
    }

    // ---- fixture ---------------------------------------------------------------

    private AdapterFactoryEditingDomain editingDomain(ResourceSet resourceSet) {
        ComposedAdapterFactory adapterFactory = new ComposedAdapterFactory();
        adapterFactory.addAdapterFactory(new ResourceItemProviderAdapterFactory());
        adapterFactory.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());
        return new AdapterFactoryEditingDomain(adapterFactory, new BasicCommandStack(), resourceSet);
    }

    /** A structured project holding a {@code Library} with one {@code Book} of the given title. */
    private Project initialLibrary(String bookTitle) {
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource src = (XMIResource) rs.createResource(URI.createURI("src.xmi"));
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EClass bookClass = (EClass) metamodel.getEClassifier("Book");
        EObject library = EcoreUtil.create(libraryClass);
        library.eSet(libraryClass.getEStructuralFeature("name"), "My Library");
        EObject book = EcoreUtil.create(bookClass);
        book.eSet(bookClass.getEStructuralFeature("title"), bookTitle);
        @SuppressWarnings("unchecked")
        List<EObject> books = (List<EObject>) library.eGet(libraryClass.getEStructuralFeature("books"));
        books.add(book);
        src.getContents().add(library);
        return mapper.toStructuredProject(src, "My Library", LIB_NS);
    }

    private static EPackage buildLibraryMetamodel() {
        EcoreFactory ecore = EcoreFactory.eINSTANCE;

        EClass book = ecore.createEClass();
        book.setName("Book");
        EAttribute title = ecore.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);

        EClass library = ecore.createEClass();
        library.setName("Library");
        EAttribute name = ecore.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        library.getEStructuralFeatures().add(name);
        EReference books = ecore.createEReference();
        books.setName("books");
        books.setContainment(true);
        books.setUpperBound(-1);
        books.setEType(book);
        library.getEStructuralFeatures().add(books);

        EPackage pkg = ecore.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI(LIB_NS);
        pkg.getEClassifiers().add(book);
        pkg.getEClassifiers().add(library);
        return pkg;
    }
}
