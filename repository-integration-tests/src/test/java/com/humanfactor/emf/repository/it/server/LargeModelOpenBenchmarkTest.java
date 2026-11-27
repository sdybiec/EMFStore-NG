package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopies;
import com.humanfactor.emf.repository.clientkit.emf.workspace.Resumed;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>What it costs a client to open a large EMF model over HTTP, phase by phase.</b>
 *
 * <p>This is the measurement Sonoteca made of its 100,000-track library (628,146 elements) while the checkout went
 * from 37 s to 13 s and the resume from 11 s to 5 s (its D-1024 to D-1029), rebuilt on Vellum alone so that the
 * next change to any of these paths can be measured the same way. It stands up a real JSON port on loopback over
 * an H2 file database, shares a synthetic project of {@code vellum.bench.elements} elements, and times:
 * <ul>
 *   <li><b>the two checkout routes</b>: {@code checkout}, which asks for {@code checkout-binary}, against
 *       {@code checkoutStream}, the JSON route streamed;</li>
 *   <li><b>an EMF checkout</b>, {@link EmfWorkspace#checkout}, which is the route plus the model build;</li>
 *   <li><b>a resume</b> from the copy {@link KeptCopies} kept at the last close, and that close;</li>
 *   <li><b>the questions a resume asks the server</b>: the root's stored digest, a history chain, and an update
 *       of an unchanged project, each of which once decoded the whole root snapshot;</li>
 *   <li><b>history export and import</b>, the binary route promotion uses.</li>
 * </ul>
 *
 * <h2>The guards, because a timing that asserts nothing is a print statement</h2>
 * <ol>
 *   <li>Every resume <b>resumed</b>. A resume that fell back to a checkout would report a checkout's time as a
 *       resume's, and the comparison would mean nothing.</li>
 *   <li>Each route and each handle holds <b>the whole project</b>, element for element by count, so no route is
 *       fast because it carried less.</li>
 *   <li>The root carries a stored digest, the premise of the digest question.</li>
 *   <li>The imported project holds as many elements as the exported one.</li>
 * </ol>
 * No time is asserted: on the same commit this machine moved a tenth between runs (Sonoteca D-1028), and a
 * threshold picked to pass would assert the machine. The table is the result; compare two jars by running each.
 *
 * <p>Opt-in: {@code mvn -q -pl repository-integration-tests test -Dtest=LargeModelOpenBenchmarkTest
 * -Dvellum.bench=true}. Tunables: {@code -Dvellum.bench.elements} (100,000), {@code -Dvellum.bench.rounds} (3).
 * At 628,146 elements it wants a heap of about 8 GB.
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class LargeModelOpenBenchmarkTest {

    private static final String PROJECT = "large";
    private static final LogMessage LOG = new LogMessage("ada", Instant.EPOCH, "seed");
    private static final int ELEMENTS = Integer.getInteger("vellum.bench.elements", 100_000);
    private static final int ROUNDS = Integer.getInteger("vellum.bench.rounds", 3);
    private static final int BOOKS_PER_SHELF = 50;

    @TempDir
    Path dir;

    private final Map<String, List<Long>> timings = new LinkedHashMap<>();

    @Test
    void opensALargeModelOverHttpPhaseByPhase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:file:" + dir.resolve("store").toAbsolutePath() + ";DB_CLOSE_DELAY=-1");
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        JdbcPersistenceProvider store = new JdbcPersistenceProvider(ds);
        RepositoryService service = new RepositoryService(store);
        RepositoryHttpServer server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0).start();
        server.maxRequestBytes(1L << 30); // the share below is one JSON body of the whole project
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
            client.login("ada", "pw");
            EPackage metamodel = metamodel();
            InMemoryProject seed = aLargeProject();
            int expected = count(seed);
            VersionId root = client.share(PROJECT, seed, LOG);
            seed = null;
            EmfWorkspace workspace = EmfWorkspace.of(ServerConnection.http(client), "bench", Clock.systemUTC());
            KeptCopies kept = KeptCopies.in(dir.resolve("kept"));

            for (int round = 0; round <= ROUNDS; round++) {
                boolean warm = round == 0; // the first round warms the JIT, as a long-running client's would be
                System.gc();
                CheckoutResult binary = timed(warm, "checkout, binary route", () -> client.checkout(PROJECT,
                        Branch.DEFAULT));
                assertEquals(expected, count(binary.project()), "the binary route carried the whole project");
                binary = null;
                System.gc();
                CheckoutResult json = timed(warm, "checkout, JSON route streamed",
                        () -> client.checkoutStream(PROJECT, Branch.DEFAULT));
                assertEquals(expected, count(json.project()), "the JSON route carried the whole project");
                json = null;
                System.gc();

                EmfWorkspaceProject checkedOut = timed(warm, "EMF checkout (route + model build)",
                        () -> workspace.checkout(PROJECT, metamodel));
                assertEquals(expected, allContents(checkedOut), "the handle holds the whole project");
                Optional<String> notKept = timed(warm, "close keeping a copy (KeptCopies.keep)",
                        () -> kept.keep(checkedOut));
                assertEquals(Optional.empty(), notKept, "kept");
                checkedOut.close();
                System.gc();

                Resumed resumed = timed(warm, "resume from the kept copy", () -> workspace.resume(PROJECT,
                        metamodel, kept.take(PROJECT).orElseThrow()));
                assertTrue(resumed.fromTheKeptCopy(), () -> "fell back: " + resumed.fullCheckoutBecause());
                assertEquals(expected, allContents(resumed.project()), "the resumed handle holds the whole project");
                resumed.project().close();
                System.gc();

                VersionId head = client.headOf(PROJECT, Branch.DEFAULT);
                String digest = timed(warm, "storedDigest of the root", () -> client.storedDigest(PROJECT, root));
                assertNotNull(digest, "the premise: the root carries a snapshot, and so a digest");
                timed(warm, "historyChain of the root", () -> client.historyChain(PROJECT, root));
                timed(warm, "update of an unchanged project", () -> client.update(PROJECT, Branch.DEFAULT, head));

                // The root as a build before the columns wrote it, which is what every store upgraded across V16
                // holds (Sonoteca D-1034). The first question decodes it and fills the row; the second reads the
                // column. Before D-1034 every question was the first.
                asABuildBeforeTheColumnsWroteIt(ds, root);
                long fellBack = store.blobFallbacks().get(JdbcPersistenceProvider.FALLBACK_STATE_DIGEST);
                assertEquals(digest, timed(warm, "storedDigest of an old root, first ask",
                        () -> client.storedDigest(PROJECT, root)), "the blob's answer is the column's");
                assertEquals(fellBack + 1, store.blobFallbacks().get(JdbcPersistenceProvider.FALLBACK_STATE_DIGEST),
                        "the first ask fell back to the blob");
                assertEquals(digest, timed(warm, "storedDigest of an old root, second ask",
                        () -> client.storedDigest(PROJECT, root)));
                assertEquals(fellBack + 1, store.blobFallbacks().get(JdbcPersistenceProvider.FALLBACK_STATE_DIGEST),
                        "and the second read the column the first one filled");

                byte[] history = timed(warm, "exportHistory", () -> client.exportHistory(PROJECT));
                String copy = PROJECT + "-" + round;
                timed(warm, "importHistory (binary route)", () -> {
                    client.importHistory(copy, history);
                    return null;
                });
                assertEquals(expected, count(client.checkout(copy, Branch.DEFAULT).project()),
                        "the import holds what was exported");
            }
            print();
        } finally {
            server.stop();
        }
    }

    private static void asABuildBeforeTheColumnsWroteIt(JdbcDataSource ds, VersionId id) {
        try (java.sql.Connection c = ds.getConnection();
             java.sql.PreparedStatement ps = c.prepareStatement("UPDATE versions SET seq = NULL, branch = NULL, "
                     + "prev = NULL, merged_from = NULL, history_chain = NULL, has_snapshot = NULL, "
                     + "state_digest = NULL WHERE project = ? AND id = ?")) {
            ps.setString(1, PROJECT);
            ps.setString(2, id.value());
            assertEquals(1, ps.executeUpdate(), "the root's row");
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T timed(boolean warm, String what, Supplier<T> work) {
        long t0 = System.nanoTime();
        T result = work.get();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (!warm) {
            timings.computeIfAbsent(what, k -> new ArrayList<>()).add(ms);
        }
        return result;
    }

    private void print() {
        StringBuilder out = new StringBuilder(String.format(
                "%n==== opening a large EMF model over HTTP, %,d elements, %d rounds after a warm one ====%n",
                ELEMENTS, ROUNDS));
        out.append(String.format("  %-40s %10s %10s %10s%n", "phase", "min ms", "median ms", "max ms"));
        timings.forEach((what, ms) -> {
            List<Long> sorted = new ArrayList<>(ms);
            Collections.sort(sorted);
            out.append(String.format("  %-40s %,10d %,10d %,10d%n", what, sorted.get(0),
                    sorted.get(sorted.size() / 2), sorted.get(sorted.size() - 1)));
        });
        System.out.print(out);
    }

    // ---- the synthetic project ---------------------------------------------------------------------------------

    /**
     * Books with a string, a number, a double and a many-valued attribute, and shelves holding fifty books each by
     * reference: the mix of features a library-shaped model has, so that each codec path carries every kind.
     */
    private static InMemoryProject aLargeProject() {
        InMemoryProject project = new InMemoryProject();
        ModelElement shelf = null;
        for (int i = 0; i < ELEMENTS; i++) {
            if (i % (BOOKS_PER_SHELF + 1) == 0) {
                shelf = ModelElement.create(ModelElementId.fromString("shelf-" + i), "Shelf");
                shelf.setAttribute("label", "Shelf " + i);
                project.addElement(shelf);
                continue;
            }
            ModelElement book = ModelElement.create(ModelElementId.fromString("book-" + i), "Book");
            book.setAttribute("title", "The Title Of Book Number " + i);
            book.setAttribute("year", (long) (1900 + i % 125));
            book.setAttribute("rating", (i % 50) / 10.0);
            book.attributeValues("tags").add("tag-" + (i % 97));
            book.attributeValues("tags").add("shelved");
            project.addElement(book);
            shelf.references("holds").add(book.id());
        }
        return project;
    }

    private static EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("bench");
        pkg.setNsURI("http://example.org/vellum/large-model-bench");
        pkg.setNsPrefix("bench");
        EClass book = f.createEClass();
        book.setName("Book");
        book.getEStructuralFeatures().add(attribute("title", EcorePackage.Literals.ESTRING, 1));
        book.getEStructuralFeatures().add(attribute("year", EcorePackage.Literals.ELONG, 1));
        book.getEStructuralFeatures().add(attribute("rating", EcorePackage.Literals.EDOUBLE, 1));
        book.getEStructuralFeatures().add(attribute("tags", EcorePackage.Literals.ESTRING, -1));
        pkg.getEClassifiers().add(book);
        EClass shelf = f.createEClass();
        shelf.setName("Shelf");
        shelf.getEStructuralFeatures().add(attribute("label", EcorePackage.Literals.ESTRING, 1));
        EReference holds = f.createEReference();
        holds.setName("holds");
        holds.setEType(book);
        holds.setUpperBound(-1);
        shelf.getEStructuralFeatures().add(holds);
        pkg.getEClassifiers().add(shelf);
        return pkg;
    }

    private static EAttribute attribute(String name, EDataType type, int upper) {
        EAttribute a = EcoreFactory.eINSTANCE.createEAttribute();
        a.setName(name);
        a.setEType(type);
        a.setUpperBound(upper);
        return a;
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    /** Every object in the handle's resource, roots and anything they contain. */
    private static int allContents(EmfWorkspaceProject handle) {
        int n = 0;
        for (var all = handle.resource().getAllContents(); all.hasNext(); all.next()) {
            n++;
        }
        return n;
    }
}
