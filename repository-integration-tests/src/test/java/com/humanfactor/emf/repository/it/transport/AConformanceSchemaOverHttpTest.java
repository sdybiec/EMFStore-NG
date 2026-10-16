package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.emf.EcoreConformance;
import com.humanfactor.emf.repository.emf.EcoreModelValidator;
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
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.validate.ConformanceSchema;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.SchemaModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformancePolicy;

import org.eclipse.emf.ecore.EPackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.net.ssl.SSLContext;

/**
 * The conformance <b>schema</b> crosses the wire, and a validator rebuilt from what arrived reaches the server's
 * own verdicts (§14.1, ADR 0019 slice 6).
 *
 * <h2>What this proves that the unit tests cannot</h2>
 * {@code SchemaModelValidator} is held to the rules and {@code EcoreSchemas} to the projection, both against
 * objects handed straight from one to the other. The claim slice 6 actually makes is a step further out: the
 * projection of a <em>real</em> {@code .ecore} survives being encoded, sent, and decoded by something that has
 * never seen EMF — which is the only reason a browser can validate at all.
 *
 * <p>So each test below validates the same project twice: once with the server's validator, and once with a
 * validator built from the schema a client fetched over a socket. Equal verdicts is the whole contract. Anything
 * the codec or the transport quietly drops shows up as a disagreement, and in the direction that matters: a lost
 * {@code hasDefaultValue} or {@code unsettable} flag makes the client report a required feature the server does
 * not, so a client-side gate would block a write the server would accept — the worse of the two failures, and the
 * one ADR 0019 is written around.
 *
 * <p>The remaining step — that the <em>transpiled</em> validator reaches those verdicts too — is a claim about
 * J2CL rather than about the rules, and {@code run-parity-conformance.mjs} is where it is held.
 */
class AConformanceSchemaOverHttpTest {

    private static final String PROJECT = "library";
    private static final String UNDESCRIBABLE = "rubric-governed";
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "share");

    /** A validator with no data form at all: the shape {@code conformanceSchemaOf} has to report honestly. */
    private static final ModelValidator A_LAMBDA = project -> List.of();

    private final EmfModelMapper mapper = new EmfModelMapper();

    private SSLContext tls;
    private RepositoryHttpServer server;
    private java.net.URI baseUri;
    private EcoreModelValidator serverSide;

    @BeforeEach
    void start() throws Exception {
        EPackage library = libraryMetamodel();
        // The artifact a client really uploads at share: one blob carrying every reachable package.
        serverSide = new EcoreConformance().validatorFor(library.getNsURI(), EmfMetamodels.toEcoreBundle(library));

        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        SessionManager sessions = new SessionManager(
                new InMemoryAuthenticationStrategy().addUser("alice", "pw"));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(id -> switch (id) {
                    case PROJECT -> Optional.of(serverSide);
                    case UNDESCRIBABLE -> Optional.of(A_LAMBDA);
                    default -> Optional.empty();
                })
                // FLAG, so a non-conformant project can still be shared: this test is about the schema, and a
                // refusing posture would make every fixture below a commit failure instead of a verdict.
                .withConformancePolicy(ConformancePolicy.FLAG_EVERY_WRITER);
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()),
                sessions, 0, tls).start();
        baseUri = java.net.URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient signedIn() {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw");
        return client;
    }

    // ---- the round trip ------------------------------------------------------------------------------------

    @Test
    void aValidatorRebuiltFromTheFetchedSchemaAgreesWithTheServerOnAConformantProject() {
        RepositoryHttpClient client = signedIn();
        Project project = aBook("Dubliners", 1914);
        client.share(PROJECT, project, LOG, "mm:library");

        SchemaModelValidator clientSide = rebuilt(client);

        assertEquals(List.of(), serverSide.validate(project), "the fixture must be conformant to begin with");
        assertEquals(List.of(), clientSide.validate(project),
                "and a schema that arrived with a feature missing would report it as undeclared, which is the "
                        + "failure direction that blocks a legal write");
    }

    @Test
    void andOnEveryKindOfViolationTheRulesCanReach() {
        RepositoryHttpClient client = signedIn();
        client.share(PROJECT, aBook("Dubliners", 1914), LOG, "mm:library");
        SchemaModelValidator clientSide = rebuilt(client);

        Project broken = aBook("Ulysses", 1922);
        ModelElement book = broken.element(ModelElementId.fromString("book"));
        book.setAttribute("pages", "not a number");               // type-mismatch
        book.setAttribute("nosuchFeature", "x");                  // undeclared-feature
        broken.addElement(ModelElement.create(ModelElementId.fromString("ghost"), "NoSuchClass")); // unknown-type

        List<Violation> fromTheServer = serverSide.validate(broken);
        assertTrue(fromTheServer.size() >= 3, "the fixture must reach several rules: " + fromTheServer);
        assertEquals(rendered(fromTheServer), rendered(clientSide.validate(broken)),
                "identical verdicts, message text included -- the messages name the schema that refused and the "
                        + "kind a value should have been, and both come out of the projection");
    }

    @Test
    void everyFeatureArrivesCarryingEveryFlagItLeftWith() {
        RepositoryHttpClient client = signedIn();
        client.share(PROJECT, aBook("Dubliners", 1914), LOG, "mm:library");
        ConformanceSchema arrived = client.conformanceSchemaOf(PROJECT).orElseThrow();
        ConformanceSchema own = serverSide.conformanceSchema();

        assertEquals(own.classNames(), arrived.classNames(), "a lost class is an unknown-type per instance");
        assertEquals(own.ambiguousNames(), arrived.ambiguousNames());
        for (String name : own.classNames()) {
            // Records, so this is field-by-field over every feature: kind, bounds, many, type name, value kind,
            // enum literals, referenceType, and the two flags below.
            assertEquals(own.classNamed(name), arrived.classNamed(name),
                    "class " + name + " did not survive the encode/send/decode intact");
        }

        // The two flags worth naming, because of the DIRECTION they fail in. `hasDefaultValue` and `unsettable`
        // are what make a required-but-missing feature *not* a violation (the two deliberate under-reports). They
        // are booleans, so anything that dropped them would decode them as false -- the reporting direction -- and
        // a client-side gate would then refuse writes this very server accepts.
        long flagged = arrived.classNames().stream()
                .flatMap(name -> arrived.classNamed(name).checkedFeatures().stream())
                .filter(f -> f.hasDefaultValue() || f.unsettable())
                .count();
        assertTrue(flagged > 0,
                "no feature arrived with either flag set, so this metamodel cannot witness them and the equality "
                        + "above is weaker than it looks: " + arrived.classNames());
        assertTrue(arrived.classNamed("Book").checkedFeatures().stream()
                        .anyMatch(f -> f.name().equals("pages") && f.hasDefaultValue()),
                "pages is an EInt, whose type has a default (0) -- the flag that stops an unset primitive being "
                        + "reported as missing");
    }

    @Test
    void theSchemaThatArrivesCarriesItsSupertypesRatherThanJustItsOwnName() {
        RepositoryHttpClient client = signedIn();
        client.share(PROJECT, aBook("Dubliners", 1914), LOG, "mm:library");
        ConformanceSchema arrived = client.conformanceSchemaOf(PROJECT).orElseThrow();

        ConformanceSchema.SchemaClass writer = arrived.classNamed("Writer");
        assertNotNull(writer, "the metamodel's classes must arrive: " + arrived.classNames());
        assertTrue(writer.conformsTo().contains("Writer"), "a class conforms to itself");
        assertTrue(writer.conformsTo().size() > 1,
                "Writer extends Person, and the supertype closure is what makes a reference's type check a set "
                        + "membership the browser can do without the metamodel graph: " + writer.conformsTo());
        assertEquals(serverSide.conformanceSchema().classNamed("Writer").conformsTo(), writer.conformsTo(),
                "and it arrives identical to the server's own, not merely non-empty");
    }

    @Test
    void theMetamodelIdTravelsBecauseItIsInEveryMessage() {
        RepositoryHttpClient client = signedIn();
        client.share(PROJECT, aBook("Dubliners", 1914), LOG, "mm:library");

        assertEquals(serverSide.conformanceSchema().metamodelId(),
                client.conformanceSchemaOf(PROJECT).orElseThrow().metamodelId(),
                "a violation says which schema refused it, so a blank id makes every client-side message "
                        + "anonymous -- and `provenance()` folds the id in, which is what identifies a watermark");
    }

    // ---- what cannot be described -------------------------------------------------------------------------

    @Test
    void aValidatorWithNoDataFormComesBackEmptyRatherThanAsAnEmptySchema() {
        RepositoryHttpClient client = signedIn();
        client.share(UNDESCRIBABLE, aBook("Dubliners", 1914), LOG, "mm:whatever");

        Optional<ConformanceSchema> arrived = client.conformanceSchemaOf(UNDESCRIBABLE);

        assertTrue(arrived.isEmpty(),
                "the project IS governed -- by a predicate with no data form. An empty schema here would read as "
                        + "'no constraints', and a client would report every project clean while the server "
                        + "enforces rules it cannot see");
        assertFalse(client.conformanceSchemaOf(UNDESCRIBABLE).isPresent(), "and it is stable, not a one-off");
    }

    @Test
    void anUngovernedProjectIsAlsoEmptyAndTheTwoAreNotDistinguishedHere() {
        RepositoryHttpClient client = signedIn();
        client.share("plain", aBook("Dubliners", 1914), LOG, "mm:library");

        assertTrue(client.conformanceSchemaOf("plain").isEmpty(),
                "nothing governs it, so there is nothing to describe. Empty deliberately does not distinguish "
                        + "'ungoverned' from 'undescribable': both mean a client cannot validate locally, and "
                        + "`validate` is the one call that answers either");
    }

    // ---- fixtures -----------------------------------------------------------------------------------------

    /** The client's own validator, built from the schema that came down the socket. */
    private SchemaModelValidator rebuilt(RepositoryHttpClient client) {
        ConformanceSchema arrived = client.conformanceSchemaOf(PROJECT).orElseThrow(
                () -> new AssertionError("the server could not describe a validator built from a real .ecore"));
        assertFalse(arrived.isEmpty(), "an empty schema finds nothing wrong, which would pass every test below");
        return new SchemaModelValidator(arrived, Structure.STRUCTURE_ROOT, Structure.CONTAINER);
    }

    private static Project aBook(String title, int pages) {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("book"), "Book");
        book.setAttribute("title", title);
        book.setAttribute("pages", pages);
        project.addElement(book);
        return project;
    }

    private static List<String> rendered(List<Violation> violations) {
        return violations.stream()
                .map(v -> v.code() + "|" + v.elementId() + "|" + v.feature() + "|" + v.message())
                .sorted()
                .toList();
    }

    private EPackage libraryMetamodel() throws Exception {
        org.eclipse.emf.common.util.URI ecoreUri = org.eclipse.emf.common.util.URI.createFileURI(
                Path.of(getClass().getResource("/models/library.ecore").toURI()).toAbsolutePath().toString());
        return mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri).get(0);
    }
}
