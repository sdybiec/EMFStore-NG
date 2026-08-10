package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.integrity.IntegrityConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.Diagnostician;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The <b>EMF Validation</b> integrity binding (spec §8.5): runs EMF's validation framework
 * over a project state and surfaces its diagnostics as {@link IntegrityViolation}s (soft
 * conflicts / warnings).
 *
 * <p>The repository core is metamodel-agnostic, so this adapter owns the round trip to EMF:
 * it materializes the {@link Project} as an EMF resource under the metamodel and validates
 * each root with a {@link Diagnostician} — the standard EMF Validation entry point. The
 * default {@code Diagnostician} runs the intrinsic constraints (required features,
 * multiplicity bounds, datatype value constraints) plus any {@code EValidator} registered
 * for the package; injecting a {@code Diagnostician} whose {@code getEValidator} returns a
 * domain {@code EValidator} plugs in generated/OCL constraints without touching the core.
 * Each leaf diagnostic at or above the severity threshold becomes one violation, its
 * offending elements resolved from the diagnostic's data back to {@link ModelElementId}s.
 *
 * <p>Only this adapter depends on EMF; the {@code IntegrityChecker}/{@code SoftConflictService}
 * see just the {@link IntegrityConstraint} SPI they already know.
 */
public final class EmfValidationConstraint implements IntegrityConstraint {

    private final EmfModelMapper mapper;
    private final EPackage metamodel;
    private final Diagnostician diagnostician;
    private final int severityThreshold;

    /** Validates with the default EMF {@link Diagnostician}, reporting warnings and errors. */
    public EmfValidationConstraint(EmfModelMapper mapper, EPackage metamodel) {
        this(mapper, metamodel, new Diagnostician(), Diagnostic.WARNING);
    }

    /**
     * @param diagnostician    the EMF Validation entry point (inject one whose
     *                         {@code getEValidator} returns a domain {@code EValidator} to run
     *                         custom constraints)
     * @param severityThreshold minimum {@link Diagnostic} severity to report (e.g.
     *                         {@link Diagnostic#WARNING} or {@link Diagnostic#ERROR})
     */
    public EmfValidationConstraint(EmfModelMapper mapper, EPackage metamodel,
                                   Diagnostician diagnostician, int severityThreshold) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.diagnostician = diagnostician;
        this.severityThreshold = severityThreshold;
    }

    @Override
    public String name() {
        return "emf-validation";
    }

    @Override
    public List<IntegrityViolation> check(Project project) {
        ResourceSet resourceSet = mapper.newResourceSet(metamodel);
        XMIResource resource =
                mapper.toResource(project, metamodel, resourceSet, URI.createURI("emf-validation.xmi"));
        EmfElementIds ids = new EmfElementIds(resource);

        List<IntegrityViolation> violations = new ArrayList<>();
        for (EObject root : resource.getContents()) {
            collect(diagnostician.validate(root), ids, violations);
        }
        return violations;
    }

    /**
     * Walks the diagnostic tree, emitting a violation for each leaf problem. The tree's inner
     * nodes are aggregates (a per-object "Diagnosis of …" wrapper whose {@code data} is just the
     * validated root); the actual problems are the childless leaves, each carrying the offending
     * element(s) and feature in its {@code data}.
     */
    private void collect(Diagnostic diagnostic, EmfElementIds ids, List<IntegrityViolation> out) {
        if (diagnostic.getChildren().isEmpty()) {
            if (diagnostic.getSeverity() >= severityThreshold && !diagnostic.getData().isEmpty()) {
                Set<ModelElementId> elements = new LinkedHashSet<>();
                for (Object datum : diagnostic.getData()) {
                    if (datum instanceof EObject eo && eo.eResource() != null) {
                        elements.add(ids.of(eo));
                    }
                }
                out.add(new IntegrityViolation(name(), diagnostic.getMessage(), new ArrayList<>(elements)));
            }
            return;
        }
        for (Diagnostic child : diagnostic.getChildren()) {
            collect(child, ids, out);
        }
    }
}
