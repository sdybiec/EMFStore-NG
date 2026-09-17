package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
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
import java.net.http.HttpClient;
import java.time.Instant;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end M2 EMF onboarding <b>through the offline client-kit</b>: an EMF model is projected into a versioned
 * {@link Project} ({@link EmfModelMapper}), shared over a real HTTP server, checked out by a second client and
 * materialized back to EMF, then edited via the plain EMF API — the edit auto-recorded by a
 * {@link NotificationChangeRecorder} — committed through the kit's {@link ControllerSyncGateway}, and pulled by the
 * second client, who sees it in its EMF model. This is the Workbench's whole purpose (versioning EMF models) proven
 * against the kit's sync, headless and with no reflective-editor UI.
 */
class EmfOnboardingOverKitTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private java.net.URI baseUri;

    @BeforeEach
    void start() {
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

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    /** A tiny metamodel: package {@code shop} with one class {@code Widget} carrying a String {@code name}. */
    private static EPackage shopMetamodel() {
        EcoreFactory ef = EcoreFactory.eINSTANCE;
        EPackage pkg = ef.createEPackage();
        pkg.setName("shop");
        pkg.setNsPrefix("shop");
        pkg.setNsURI("http://example.com/shop");
        EClass widget = ef.createEClass();
        widget.setName("Widget");
        EAttribute name = ef.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        widget.getEStructuralFeatures().add(name);
        pkg.getEClassifiers().add(widget);
        return pkg;
    }

    private static EAttribute nameFeature(EPackage shop) {
        return (EAttribute) ((EClass) shop.getEClassifier("Widget")).getEStructuralFeature("name");
    }

    @Test
    void anEmfModelVersionsThroughTheKit() {
        EmfModelMapper mapper = new EmfModelMapper();
        EPackage shop = shopMetamodel();
        EAttribute name = nameFeature(shop);

        // A onboards an EMF model and shares it: the model is mapped into a versioned Project (XMI id = element id).
        RepositoryHttpClient a = login();
        ResourceSet rsOnboard = mapper.newResourceSet(shop);
        XMIResource onboarding = (XMIResource) rsOnboard.createResource(URI.createURI("shop.xmi"));
        EObject widget = EcoreUtil.create((EClass) shop.getEClassifier("Widget"));
        widget.eSet(name, "Anvil");
        onboarding.getContents().add(widget);
        onboarding.setID(widget, "widget-1");
        Project mapped = mapper.toProject(onboarding);
        a.share("Shop", mapped, LOG);

        // B checks out and materializes the Project back to EMF — the model round-trips (id + attribute preserved).
        RepositoryHttpClient b = login();
        CheckoutResult coB = b.checkout("Shop", Branch.DEFAULT);
        ProjectSpace bSpace = new ProjectSpace("Shop", coB.project(), coB.version());
        XMIResource onB = mapper.toResource(bSpace.project(), shop, mapper.newResourceSet(shop),
                URI.createURI("shop-b.xmi"));
        assertEquals("Anvil", onB.getEObject("widget-1").eGet(name), "B sees A's onboarded model");

        // A checks out, materializes to EMF, installs a change recorder, and edits via the plain EMF API.
        CheckoutResult coA = a.checkout("Shop", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("Shop", coA.project(), coA.version());
        XMIResource onA = mapper.toResource(aSpace.project(), shop, mapper.newResourceSet(shop),
                URI.createURI("shop-a.xmi"));
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(onA);
        recorder.install(aSpace); // EMF notifications now translate to recorded operations on aSpace
        onA.getEObject("widget-1").eSet(name, "Hammer"); // an ordinary EMF edit
        assertTrue(new ControllerSyncGateway(a, aSpace).commit(LOG).isCommitted(), "the EMF edit commits via the kit");

        // B updates through the kit and re-materializes: A's EMF edit is now in B's model.
        assertEquals(UpdateResult.Status.UPDATED, new ControllerSyncGateway(b, bSpace).update().status());
        XMIResource onB2 = mapper.toResource(bSpace.project(), shop, mapper.newResourceSet(shop),
                URI.createURI("shop-b2.xmi"));
        assertEquals("Hammer", onB2.getEObject("widget-1").eGet(name), "A's EMF edit propagated to B through the kit");
        bSpace.close();
        aSpace.close();
    }
}
