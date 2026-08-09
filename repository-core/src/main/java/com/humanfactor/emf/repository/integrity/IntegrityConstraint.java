package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.Project;

import java.util.List;

/**
 * A model-integrity constraint checked over a project state (spec §8.5). Violations are
 * soft conflicts (warnings), computed server-side and asynchronously.
 *
 * <p>The production binding wraps EMF Validation constraints; built-in constraints such
 * as {@link ReferentialIntegrityConstraint} implement this interface directly.
 */
public interface IntegrityConstraint {

    String name();

    List<IntegrityViolation> check(Project project);
}
