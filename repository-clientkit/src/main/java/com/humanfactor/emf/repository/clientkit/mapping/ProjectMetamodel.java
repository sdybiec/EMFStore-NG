package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

/**
 * Derives a project's single metamodel id (ADR 0008) from its reserved structure — the distinct non-blank
 * {@link Structure#METAMODEL_NS_URI} a {@link ModelMapper} stamps on each model node at import/share. Framework-neutral:
 * it reads a plain string attribute, so the id can be computed and persisted at share time without the neutral kit
 * depending on any metamodeling framework.
 *
 * <p>The Share action records the result via {@code client.share(projectId, project, log, metamodelId)}, so that later
 * <b>Open Version</b> / <b>Open Model</b> resolve the metamodel from the stored id with no prompt (ADR 0008 phase 4).
 */
public final class ProjectMetamodel {

    private ProjectMetamodel() {
    }

    /**
     * The one metamodel id the project's models agree on, or {@code null} when none is recorded or they disagree — a
     * mixed-metamodel project has no single id, so share records none and the open path falls back to prompting.
     */
    public static String idOf(Project project) {
        String found = null;
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element != null && element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String uri
                    && !uri.isBlank()) {
                if (found == null) {
                    found = uri;
                } else if (!found.equals(uri)) {
                    return null; // models disagree — the project has no single metamodel id
                }
            }
        }
        return found;
    }
}
