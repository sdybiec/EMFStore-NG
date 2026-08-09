package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;

/**
 * Test substrate for the <b>EMFStore harvest</b> — coverage re-derived from the original EMFStore client
 * test suite ({@code eclipse-emfstore/org.eclipse.emf.emfstore.core}, EPL v1.0). The upstream tests are
 * <em>not copied</em>: they drive typed EMF {@code EObject}s through a recording workspace, whereas Vellum's
 * core is metamodel-agnostic. Here each harvested <em>scenario</em> is re-expressed in Vellum's idiom —
 * direct operation construction over an {@link InMemoryProject} — so what carries over is the catalog of
 * edge cases, not the code.
 *
 * <p>The feature-name constants mirror EMFStore's purpose-built topology metamodel ({@code TestElement}),
 * whose features deliberately span every reference cardinality: a single 1:1 reference, a 1:N/N:1 opposite
 * pair, an N:M reference, and containment. That metamodel is <em>why</em> the upstream suite catches so many
 * edge cases; these constants let the harvested Vellum tests exercise the same topologies.
 */
final class HarvestSupport {

    private HarvestSupport() {
    }

    /** The element type the harvested tests use — the analog of EMFStore's {@code TestElement}. */
    static final String TEST_ELEMENT = "TestElement";

    // Attribute features.
    static final String NAME = "name";
    static final String DESCRIPTION = "description";

    // Reference features, spanning the topologies of EMFStore's TestElement metamodel.
    static final String SINGLE_REF = "reference";              // 1:1, no opposite
    static final String ONE_TO_N = "nonContained_1ToN";        // 1:N (opposite of N_TO_ONE)
    static final String N_TO_ONE = "nonContained_NTo1";        // N:1
    static final String CONTAINED = "containedElements";       // containment 1:N

    static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    /** An {@link InMemoryProject} seeded with a {@code TestElement} for each id. */
    static InMemoryProject project(String... ids) {
        InMemoryProject project = new InMemoryProject();
        for (String id : ids) {
            project.addElement(ModelElement.create(id(id), TEST_ELEMENT));
        }
        return project;
    }

    static ModelElement el(Project project, String id) {
        return project.element(id(id));
    }

    /** Applies each operation to the project in order (e.g. to bring a workspace to base + local state). */
    static void apply(Project project, AbstractOperation... ops) {
        for (AbstractOperation op : ops) {
            op.apply(project);
        }
    }

    // ---- conflict-detection helpers -------------------------------------------

    /** Detects conflicts between an incoming and a local change set with the fine-grained strategy. */
    static ConflictResult detect(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        return new ConflictDetector(new FineGrainedConflictStrategy()).detect(incoming, local);
    }

    /** The severity of the conflict between two individual operations. */
    static Severity between(AbstractOperation a, AbstractOperation b) {
        return new ConflictDetector(new FineGrainedConflictStrategy()).conflicts(a, b);
    }
}
