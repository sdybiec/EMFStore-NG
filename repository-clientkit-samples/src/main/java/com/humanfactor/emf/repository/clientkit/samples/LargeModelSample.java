package com.humanfactor.emf.repository.clientkit.samples;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopies;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopy;
import com.humanfactor.emf.repository.clientkit.emf.workspace.Resumed;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * How a client opens a large EMF model at every launch: resume from the copy the last clean close kept, and keep
 * one at every clean close, so that only the first launch on a machine pays a whole checkout.
 *
 * <p>The pattern is three calls, and this class is them with a clock around each:
 * <ol>
 *   <li>{@link #open}: {@link KeptCopies#take} the copy, if there is one, and {@link EmfWorkspace#resume} from it;
 *       otherwise {@link EmfWorkspace#checkout}. A copy resume cannot trust is a whole checkout that says why.</li>
 *   <li>Work with the handle as with any other: edit, push.</li>
 *   <li>{@link #close}: {@link KeptCopies#keep} after the last push, then close. A handle with work it never
 *       committed keeps nothing, and the reason is returned, not thrown, because a close has still closed.</li>
 * </ol>
 *
 * <p>{@link #main} runs it against a server: it shares a synthetic library of the size asked for if the server does
 * not have the project yet, then launches twice, printing what each launch and each close cost. The first launch
 * checks out; the second resumes. See {@code docs/vellum-large-models-guide.md} for what the numbers mean, and
 * {@code LargeModelOpenBenchmarkTest} for the same phases measured more carefully.
 *
 * <p>Client tier only, as every sample is (ADR 0001): it talks to a server, it never contains one.
 */
public final class LargeModelSample {

    /** The default project id {@link #main} uses. */
    public static final String DEFAULT_PROJECT_ID = "large-library";
    /** The metamodel's namespace URI. */
    public static final String NS_URI = "http://example.org/vellum/samples/large-library";

    private static final int BOOKS_PER_SHELF = 50;

    private LargeModelSample() {
    }

    /** What a launch opened, how, and how long it took. */
    public record Opened(EmfWorkspaceProject project, boolean resumed, Optional<String> checkedOutBecause,
                         Duration took) {
        public Opened {
            Objects.requireNonNull(project, "project");
            Objects.requireNonNull(checkedOutBecause, "checkedOutBecause");
            Objects.requireNonNull(took, "took");
        }
    }

    /** What a close kept, or why it kept nothing, and how long the keep took. */
    public record Closed(Optional<String> notKeptBecause, Duration took) {
        public Closed {
            Objects.requireNonNull(notKeptBecause, "notKeptBecause");
            Objects.requireNonNull(took, "took");
        }
    }

    /**
     * Opens {@code projectId}: from the copy {@code kept} holds for it when there is one and {@code resume} can use
     * it, by a whole checkout otherwise.
     */
    public static Opened open(EmfWorkspace workspace, KeptCopies kept, String projectId, EPackage metamodel) {
        long started = System.nanoTime();
        Optional<KeptCopy> copy = kept.take(projectId);
        if (copy.isEmpty()) {
            EmfWorkspaceProject project = workspace.checkout(projectId, metamodel);
            return new Opened(project, false, Optional.of("nothing was kept for it"), since(started));
        }
        Resumed resumed = workspace.resume(projectId, metamodel, copy.get());
        return new Opened(resumed.project(), resumed.fromTheKeptCopy(), resumed.fullCheckoutBecause(),
                since(started));
    }

    /** Keeps a copy of {@code project} for the next launch, then closes it. Call it after the last push. */
    public static Closed close(KeptCopies kept, EmfWorkspaceProject project) {
        long started = System.nanoTime();
        Optional<String> notKept = kept.keep(project);
        Duration took = since(started);
        project.close();
        return new Closed(notKept, took);
    }

    /**
     * {@code LargeModelSample <server-url> <user> <password> [elements] [kept-directory] [project-id]}: shares a
     * synthetic library of {@code elements} (100,000 by default) if the server lacks the project, then launches
     * twice and prints what each step cost.
     */
    public static void main(String[] args) {
        if (args.length < 3) {
            System.err.println("usage: LargeModelSample <server-url> <user> <password> [elements] [kept-directory]"
                    + " [project-id]");
            System.exit(2);
        }
        int elements = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
        Path keptIn = Path.of(args.length > 4 ? args[4] : "kept");
        String projectId = args.length > 5 ? args[5] : DEFAULT_PROJECT_ID;

        RepositoryHttpClient client = new RepositoryHttpClient(URI.create(args[0]), HttpClient.newHttpClient());
        client.login(args[1], args[2]);
        if (!client.listProjects().contains(projectId)) {
            long started = System.nanoTime();
            client.share(projectId, syntheticLibrary(elements), new LogMessage(args[1], Instant.now(), "sample"));
            System.out.printf("shared %s, %,d elements, in %,d ms%n", projectId, elements, since(started).toMillis());
        }
        EmfWorkspace workspace = EmfWorkspace.of(ServerConnection.http(client), "large-model-sample",
                Clock.systemUTC());
        KeptCopies kept = KeptCopies.in(keptIn);
        EPackage metamodel = metamodel();
        for (int launch = 1; launch <= 2; launch++) {
            Opened opened = open(workspace, kept, projectId, metamodel);
            System.out.printf("launch %d: %s in %,d ms%s%n", launch,
                    opened.resumed() ? "resumed from the kept copy" : "checked out in full",
                    opened.took().toMillis(),
                    opened.resumed() ? "" : " (" + opened.checkedOutBecause().orElse("") + ")");
            Closed closed = close(kept, opened.project());
            System.out.printf("  close: %s in %,d ms%n",
                    closed.notKeptBecause().map(why -> "kept nothing, because " + why).orElse("kept a copy"),
                    closed.took().toMillis());
        }
    }

    // ---- the synthetic library -------------------------------------------------------------------------------

    /**
     * Books with a string, a number, a double and a many-valued attribute, and shelves holding fifty books each by
     * reference, {@code elements} in all: the shape of a library, as {@code LargeModelOpenBenchmarkTest}'s is.
     */
    public static InMemoryProject syntheticLibrary(int elements) {
        InMemoryProject project = new InMemoryProject();
        ModelElement shelf = null;
        for (int i = 0; i < elements; i++) {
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

    /** The synthetic library's metamodel: {@code Book} and {@code Shelf}. */
    public static EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("largelibrary");
        pkg.setNsURI(NS_URI);
        pkg.setNsPrefix("large");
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

    private static Duration since(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos);
    }
}
