package com.humanfactor.emf.repository.it.cambium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.cambium.CambiumContentTypeHandler;
import com.humanfactor.emf.repository.cambium.ModelUpgrader;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.migration.AttributeRenameMigration;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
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

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR 0014 phase 6 end to end: <b>upgrade-on-checkout</b>, over HTTP, against the real server and the real
 * {@link CambiumContentTypeHandler}.
 *
 * <p>What phases 4 and 5 proved was that checkout dispatches on the content-type and fetches what a family needs. What
 * they could not reach is the case Cambium exists for: the project is <em>resolvable</em> — this workbench holds a
 * metamodel for its nsURI — and the model is still at an older version of it. Nothing in resolve/fetch/register has a
 * place to say so, so the model arrived at whatever version it was written at and the workbench read it with the
 * schema it happened to have. Here the stored content-type says {@code v=1}, the workbench says {@code v=2}, and
 * {@link WorkspaceActions#upgradeOnCheckout} translates the state through Cambium before anyone edits it.
 *
 * <p>Three cases, and the second two are the ones that keep the feature honest: a model from the <em>future</em>
 * proposes nothing (the upgrade runs one way), and the re-stamp is driven separately from the translation so that a
 * project is never re-labelled as a version it was not translated to.
 */
class CambiumUpgradeOnCheckoutOverHttpTest {

    private static final String NS = "http://example.org/lib";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage v1 = library("title");
    private final EPackage v2 = library("name");
    private final MetamodelRegistry registry = new MetamodelRegistry().register(v2);
    private final AtomicInteger upgrades = new AtomicInteger();

    private RepositoryHttpServer server;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        ContentTypes.bind(new CambiumContentTypeHandler(
                registry, version("2"), this::metamodelFor, mapper, renameUpgrader()));
    }

    @AfterEach
    void stop() {
        ContentTypes.unbind(ContentType.SCHEME_CAMBIUM);
        if (server != null) {
            server.stop();
        }
    }

    /**
     * The feature. A project shared at {@code v=1} is resolvable on a {@code v=2} workbench — so {@code
     * ensureMetamodel} correctly fetches nothing — and {@code upgradeOnCheckout} then translates the checked-out state
     * through Cambium, so what reaches an editor is the {@code v=2} form.
     */
    @Test
    void aProjectOneVersionBehindIsTranslatedOnTheWayIn() {
        RepositoryHttpClient alice = login();
        alice.share("lib", new InMemoryProject(), LOG, null, version("1").format());

        WorkspaceActions.ensureMetamodel(alice, "lib");
        assertEquals(0, upgrades.get(), "ensureMetamodel resolves and fetches; it must not upgrade anything");

        Project state = stateAtV1();
        Project upgraded = WorkspaceActions.upgradeOnCheckout(alice, "lib", state);

        assertNotSame(state, upgraded, "an upgrade happened, so the caller does not get its input back");
        assertEquals("EMF", state.element(BOOK).getAttribute("title"), "upgrade is a function: the input is untouched");
        assertEquals(1, upgrades.get(), "Cambium's upgrader ran exactly once");
        assertEquals("EMF", upgraded.element(BOOK).getAttribute("name"), "the v=2 feature carries the value");
        assertNull(upgraded.element(BOOK).getAttribute("title"), "the v=1 feature is gone");
    }

    /**
     * The upgrade runs one way. A model written at a version <em>newer</em> than this workbench's is not resolvable —
     * nothing here describes it — and no upgrade is proposed, because translating it would mean running the migration
     * backwards. {@code ensureMetamodel} is the right response (fetch that version's metamodel), and it is best-effort:
     * this server holds none, and checkout still lands.
     */
    @Test
    void aProjectFromTheFutureProposesNoUpgrade() {
        RepositoryHttpClient alice = login();
        alice.share("lib", new InMemoryProject(), LOG, null, version("3").format());

        WorkspaceActions.ensureMetamodel(alice, "lib"); // best-effort: no v=3 metamodel is published anywhere
        Project state = stateAtV1();
        Project result = WorkspaceActions.upgradeOnCheckout(alice, "lib", state);

        assertSame(state, result, "no upgrade is on offer for a model from the future — the state comes back as is");
        assertEquals(0, upgrades.get(), "the upgrader must never be asked to run a version backwards");
    }

    /**
     * The re-stamp half, with no EMF in it. {@code ContentTypeHandler.upgrade} is documented as a function that leaves
     * its input's stamps alone; {@code ProjectMetamodel.restamp} is the separate step that re-labels the result. Driven
     * here through a neutral handler so the flow's composition is what is under test, not Cambium's translation.
     *
     * <p>The two halves are separate precisely so they cannot half-happen: the input keeps the version it was written
     * at — if the upgrade had failed, nothing would claim otherwise — and only the translated copy is re-labelled.
     */
    @Test
    void theFlowReStampsTheResultAndLeavesTheInputAtTheVersionItWasWrittenAt() {
        ContentTypes.bind(new ContentTypeHandler() {
            @Override public String scheme() {
                return ContentType.SCHEME_CAMBIUM;
            }
            @Override public boolean isResolvable(ContentType contentType) {
                return true;
            }
            @Override public Optional<byte[]> backingArtifact(ContentType contentType) {
                return Optional.empty();
            }
            @Override public String distributionKey(ContentType contentType) {
                return contentType.identifier();
            }
            @Override public void register(ContentType contentType, byte[] artifact) {
            }
            @Override public Optional<ContentType> upgradeTarget(ContentType stored) {
                return "1".equals(stored.param("v").orElse(null)) ? Optional.of(version("2")) : Optional.empty();
            }
            @Override public Project upgrade(Project state, ContentType from, ContentType to) {
                return state.copy(); // a translation that changes nothing, so only the stamping is observable
            }
        });

        RepositoryHttpClient alice = login();
        alice.share("lib", new InMemoryProject(), LOG, null, version("1").format());

        InMemoryProject state = new InMemoryProject();
        ModelElement node = ModelElement.create(ModelElementId.fromString("model-node"), "Model");
        ProjectMetamodel.stamp(node, version("1"));
        state.addElement(node);

        Project upgraded = WorkspaceActions.upgradeOnCheckout(alice, "lib", state);

        assertEquals(version("2").format(), ProjectMetamodel.contentTypeOf(upgraded),
                "the upgraded project must record the version it is now at, or the next reader upgrades it again");
        assertEquals(version("1").format(), ProjectMetamodel.contentTypeOf(state),
                "the input must keep the version it was written at: re-stamping it would make a failed upgrade "
                        + "indistinguishable from a successful one");
        assertEquals(NS, upgraded.element(ModelElementId.fromString("model-node"))
                        .getAttribute(Structure.METAMODEL_NS_URI),
                "the legacy metamodel-id attribute is re-stamped with it — one fact written twice (ADR 0014)");
    }

    /** A project whose server-side content-type is absent leaves the state alone, exactly as before this existed. */
    @Test
    void aProjectWithNoRecordedContentTypeIsLeftAlone() {
        RepositoryHttpClient alice = login();
        alice.share("lib", new InMemoryProject(), LOG, null, null);

        Project state = stateAtV1();
        assertSame(state, WorkspaceActions.upgradeOnCheckout(alice, "lib", state));
        assertFalse(upgrades.get() > 0);
        assertTrue(WorkspaceActions.editorContentTypeIds(version("1")).isEmpty(),
                "Cambium models are EMF models: the family offers no editor ids and leaves the namespace to route");
    }

    private Project stateAtV1() {
        InMemoryProject state = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "EMF");
        state.addElement(book);
        return state;
    }

    private static ContentType version(String v) {
        return ContentType.of(ContentType.SCHEME_CAMBIUM, NS, Map.of("pkg", "org.example.lib", "v", v));
    }

    private Optional<EPackage> metamodelFor(ContentType contentType) {
        return contentType.param("v").map(v -> switch (v) {
            case "1" -> v1;
            case "2" -> v2;
            default -> null;
        });
    }

    private static EPackage library(String attr) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI(NS);
        lib.setNsPrefix("lib");
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute a = f.createEAttribute();
        a.setName(attr);
        a.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(a);
        lib.getEClassifiers().add(book);
        return lib;
    }

    private ModelUpgrader renameUpgrader() {
        return (source, sourceCt, targetCt) -> {
            upgrades.incrementAndGet();
            ResourceSet in = mapper.newResourceSet(v1);
            XMIResource loaded =
                    mapper.loadXmi(in, URI.createURI(sourceCt), new String(source, StandardCharsets.UTF_8));
            Project renamed = new AttributeRenameMigration("title", "name").migrate(mapper.toProject(loaded));
            ResourceSet out = mapper.newResourceSet(v2);
            XMIResource upgraded = mapper.toResource(renamed, v2, out, URI.createURI(targetCt));
            return mapper.toXmi(upgraded).getBytes(StandardCharsets.UTF_8);
        };
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(
                java.net.URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }
}
