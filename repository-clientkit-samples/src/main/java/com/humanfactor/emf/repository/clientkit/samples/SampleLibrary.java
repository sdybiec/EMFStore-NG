package com.humanfactor.emf.repository.clientkit.samples;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.model.Project;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * The bundled EMF "Gutenberg Library" evaluation sample and its headless provisioner (drill-down
 * {@code vellum-rcp-emf-onboarding.md} §6). It registers the sample's two metamodels — {@code library220}
 * (nsURI {@value #LIBRARY_NS}) and the {@code person} metamodel it references (nsURI {@value #PERSON_NS}) — and maps
 * the {@code gutenberg.library} instance to a versioned {@link Project} through the same ADR 0005 {@link EmfModelMapper}
 * the reflective editor uses. The Vellum Workbench binds a one-click "Load Example" action to {@link #provisionLocal},
 * which registers the metamodels and creates a durable {@code LOCAL} project the user can then Share to a server.
 *
 * <p>Client tier only (ADR 0001): everything runs through the client-kit EMF layer, never the server. The sample
 * files ship as classpath resources; each call materializes the ones it needs into a temp directory (the two
 * {@code .ecore} files together, so {@code library220}'s relative {@code person.ecore} href resolves).
 */
public final class SampleLibrary {

    /** The Library metamodel's namespace URI (the {@code library220.ecore} sample). */
    public static final String LIBRARY_NS = "http://www.humanfactor.com/Library/2.2.0";
    /** The Person metamodel's namespace URI, referenced by the Library metamodel's {@code patrons} feature. */
    public static final String PERSON_NS = "http://www.humanfactor.com/Person/1.1.0";
    /** The default local project id the workbench provisions the sample under. */
    public static final String DEFAULT_PROJECT_ID = "gutenberg-library";
    /** The name of the model node created in the project's reserved structure (what the Model Explorer shows). */
    public static final String MODEL_NAME = "Gutenberg Library";

    // Package-relative (no leading slash) so the .ecore/instance resources live under this exported package
    // (com.humanfactor.emf.repository.clientkit.samples.models) and are therefore included when this jar is
    // OSGi-wrapped into the workbench target — a leading-slash "/models/" lookup at the bundle root is not.
    private static final String RESOURCE_PREFIX = "models/";
    private static final String LIBRARY_ECORE = "library220.ecore";
    private static final String PERSON_ECORE = "person.ecore";
    private static final String INSTANCE = "gutenberg.library";

    private final EmfModelMapper mapper = new EmfModelMapper();

    /**
     * Registers the sample's metamodels ({@link #LIBRARY_NS} and the {@link #PERSON_NS} it references) into
     * {@code registry}. Loading {@code library220.ecore} with {@code person.ecore} beside it resolves the relative
     * cross-metamodel href, so both packages become resolvable. Returns the namespace URIs registered.
     */
    public Set<String> register(MetamodelRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        Path dir = materialize(LIBRARY_ECORE, PERSON_ECORE);
        registry.load(URI.createFileURI(dir.resolve(LIBRARY_ECORE).toString()));
        // Report what actually registered, and fail loudly if the load did not land both packages — so a silent
        // partial failure (e.g. the person.ecore href not resolving) cannot masquerade as success.
        Set<String> registered = new LinkedHashSet<>();
        for (String nsUri : List.of(LIBRARY_NS, PERSON_NS)) {
            if (registry.isRegistered(nsUri)) {
                registered.add(nsUri);
            }
        }
        if (!registered.contains(LIBRARY_NS) || !registered.contains(PERSON_NS)) {
            throw new IllegalStateException("sample metamodels did not fully register — expected ["
                    + LIBRARY_NS + ", " + PERSON_NS + "] but got " + registered);
        }
        return registered;
    }

    /**
     * Maps the {@code gutenberg.library} instance to a versioned {@link Project} against the sample metamodels, which
     * must already be registered (call {@link #register} first). The instance resolves its {@code patrons} elements
     * through the Library metamodel's Person reference, so no separate {@code person} namespace declaration is needed.
     *
     * <p>The mapped domain graph is wrapped in the reserved project structure (spec §6): a {@code ProjectStructure}
     * root and a {@code Model} node linked to the domain root, so the Model Explorer shows a browsable, openable model
     * under the project rather than an empty node. Built through {@link DirectoryFacade#createModel}, the same path
     * the New-Model action uses.
     */
    public Project toProject(MetamodelRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        EPackage library = registry.resolve(LIBRARY_NS)
                .orElseThrow(() -> new IllegalStateException("register the sample metamodels first (" + LIBRARY_NS + ")"));
        EPackage person = registry.resolve(PERSON_NS)
                .orElseThrow(() -> new IllegalStateException("register the sample metamodels first (" + PERSON_NS + ")"));
        Path instance = materialize(INSTANCE).resolve(INSTANCE);
        ResourceSet resourceSet = mapper.newResourceSet(library, person);
        XMIResource resource = mapper.loadXmi(resourceSet, URI.createFileURI(instance.toString()), instance);
        return mapper.toStructuredProject(resource, MODEL_NAME, LIBRARY_NS);
    }

    /**
     * Registers the sample metamodels and creates a durable {@code LOCAL} project from the sample instance in
     * {@code workspace} under {@code projectId}. The returned node is the source a subsequent Share promotes to a
     * server. The workspace must be loaded.
     */
    public ProjectSpaceView provisionLocal(WorkspaceView workspace, MetamodelRegistry registry, String projectId) {
        Objects.requireNonNull(workspace, "workspace");
        Objects.requireNonNull(projectId, "projectId");
        register(registry);
        Project project = toProject(registry);
        return workspace.createLocal(projectId, projectId, project);
    }

    /** Copies the named classpath resources into a fresh temp directory (kept together) and returns that directory. */
    private Path materialize(String... resourceNames) {
        try {
            Path dir = Files.createTempDirectory("vellum-sample-library");
            dir.toFile().deleteOnExit();
            for (String name : resourceNames) {
                Path target = dir.resolve(name);
                try (InputStream in = openResource(name)) {
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                }
                target.toFile().deleteOnExit();
            }
            return dir;
        } catch (IOException failed) {
            throw new UncheckedIOException("could not materialize the sample library resources", failed);
        }
    }

    private InputStream openResource(String name) throws IOException {
        InputStream in = SampleLibrary.class.getResourceAsStream(RESOURCE_PREFIX + name);
        if (in == null) {
            throw new IOException("bundled sample resource not found on the classpath: " + RESOURCE_PREFIX + name);
        }
        return in;
    }
}
