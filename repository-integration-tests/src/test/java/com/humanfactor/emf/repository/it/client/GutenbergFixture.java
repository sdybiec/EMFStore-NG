package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.it.emf.GutenbergModel;
import com.humanfactor.emf.repository.it.example.GutenbergLibrary;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Shared model fixture for the end-to-end benchmarks, offering the two datasets the perf harness needs
 * (see the design discussion on test-data choice):
 *
 * <ul>
 *   <li>{@link Dataset#SYNTHETIC_SMALL} — a {@link GutenbergModel} generated at a chosen size on the
 *       simplified {@code library.ecore} (extlibrary 1.0.0): fast, tunable, CI-friendly — the size knob
 *       for bottleneck curves.</li>
 *   <li>{@link Dataset#REAL_LARGE} — the vendored, ~30k-element, real Project Gutenberg instance
 *       ({@code gutenberg.library}) on the full {@code library220.ecore} (2.2.0): a {@code BookCategory}
 *       EEnum, a {@code books} feature-map group, the external Person metamodel, and real-world author→book
 *       skew — the instance that actually exercises FeatureMap/EEnum cost and the server snapshot-interval
 *       tradeoff.</li>
 * </ul>
 *
 * <p>Loading (parse + map) is done once per instance; callers {@link Project#copy()} per iteration. The
 * editable {@code Book} ids are captured in a stable order so a seeded {@link #applyEdits} mix is
 * reproducible across runs — the property regression baselines depend on.
 */
public final class GutenbergFixture {

    public enum Dataset { SYNTHETIC_SMALL, REAL_LARGE }

    // The categories each dataset's metamodel actually carries (edits must stay in-vocabulary).
    private static final String[] SYNTHETIC_CATEGORIES = {"Mystery", "ScienceFiction", "Biography", "Reference"};
    private static final String[] REAL_CATEGORIES = {"ScienceFiction", "Biography"};

    private final Dataset dataset;
    private final Project baseProject;
    private final List<ModelElementId> bookIds; // editable Book elements, stable order
    private final String[] categories;
    private final String label;
    private final int elementCount;

    private GutenbergFixture(Dataset dataset, Project baseProject, List<ModelElementId> bookIds,
                             String[] categories, String label) {
        this.dataset = dataset;
        this.baseProject = baseProject;
        this.bookIds = bookIds;
        this.categories = categories;
        this.label = label;
        this.elementCount = count(baseProject);
    }

    /** A generated Extended Library on {@code library.ecore} with {@code books} books (writers ≈ books/20). */
    public static GutenbergFixture small(int books) throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(resource("/models/library.ecore"));
        EPackage pkg = mapper.loadMetamodel(rs, ecoreUri).get(0);
        XMIResource model = GutenbergModel.generate(pkg, rs, URI.createFileURI("gutenberg.xmi"), books);
        Project project = mapper.toProject(model);
        return new GutenbergFixture(Dataset.SYNTHETIC_SMALL, project, bookIdsOf(project),
                SYNTHETIC_CATEGORIES, String.format("synthetic-small(%,d books)", books));
    }

    /** The full, real {@code gutenberg.library} on {@code library220.ecore} (~30k elements, feature-map + enum). */
    public static GutenbergFixture real() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, rs);
        Project project = mapper.toProject(GutenbergLibrary.load(mapper, rs));
        return new GutenbergFixture(Dataset.REAL_LARGE, project, bookIdsOf(project),
                REAL_CATEGORIES, "real-large(gutenberg.library)");
    }

    // ---- reads ----

    public Dataset dataset() { return dataset; }

    public Project baseProject() { return baseProject; }

    /** A fresh, independent working copy of the base model (deep copy). */
    public Project copy() { return baseProject.copy(); }

    public int elementCount() { return elementCount; }

    public List<ModelElementId> bookIds() { return bookIds; }

    public int bookCount() { return bookIds.size(); }

    public String label() { return label; }

    // ---- edit mix ----

    /**
     * Records a deterministic, feature-aware edit burst onto {@code recorder}: ~60% retitle, ~25% category
     * flip (in-vocabulary for the dataset's metamodel — so a real-dataset run exercises the {@code BookCategory}
     * EEnum), ~15% page change. Targets are drawn from a {@link Random} seeded by {@code seed}, so the same
     * seed reproduces the same edits — including which prolific-author books get touched.
     */
    public void applyEdits(ApiChangeRecorder recorder, int count, long seed) {
        Random rnd = new Random(seed);
        int n = bookIds.size();
        for (int i = 0; i < count; i++) {
            ModelElementId book = bookIds.get(rnd.nextInt(n));
            int kind = rnd.nextInt(100);
            if (kind < 60) {
                recorder.setAttribute(book, "title", "Edit-" + seed + "-" + i);
            } else if (kind < 85) {
                recorder.setAttribute(book, "category", categories[rnd.nextInt(categories.length)]);
            } else {
                recorder.setAttribute(book, "pages", 50 + rnd.nextInt(900));
            }
        }
    }

    // ---- helpers ----

    private static List<ModelElementId> bookIdsOf(Project project) {
        List<ModelElementId> books = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element != null && "Book".equals(element.type())) {
                books.add(id);
            }
        }
        books.sort((a, b) -> a.value().compareTo(b.value())); // stable order for reproducible edit targets
        return Collections.unmodifiableList(books);
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static String resource(String path) throws Exception {
        return Path.of(GutenbergFixture.class.getResource(path).toURI()).toAbsolutePath().toString();
    }
}
