package com.humanfactor.emf.repository.clientkit.mapping;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.LinkedHashSet;
import java.util.Set;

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
     * Records {@code contentType} on a project's reserved-structure model node — both the ADR 0014
     * {@link Structure#CONTENT_TYPE} and, for readers that predate it, the ADR 0008
     * {@link Structure#METAMODEL_NS_URI}.
     *
     * <p>One primitive because it is one fact written twice, and the two had drifted apart into a family's own code:
     * both attributes were set in two separate places inside {@code EmfModelMapper}, each spelling the dual-write out
     * by hand. A third site — or a second family — had to remember both, and a reader that got only one of them sees
     * either a project with no content-type or a legacy project, neither of which is true.
     *
     * @param node        the {@code Model} node in the project's reserved structure
     * @param contentType the family's content-type, from {@link ModelMapper#contentType()}
     */
    public static void stamp(ModelElement node, ContentType contentType) {
        java.util.Objects.requireNonNull(node, "node");
        java.util.Objects.requireNonNull(contentType, "contentType");
        node.setAttribute(Structure.METAMODEL_NS_URI, contentType.identifier());
        node.setAttribute(Structure.CONTENT_TYPE, contentType.format());
    }

    /**
     * Re-stamps every model node that already records a content-type (or a legacy metamodel id) with
     * {@code contentType}, returning how many were rewritten — the counterpart of {@link #stamp} for a project whose
     * <em>schema</em> changed under it rather than one being written for the first time.
     *
     * <p>This is the second half of an upgrade (ADR 0014 phase 6): {@code ContentTypeHandler.upgrade} translates the
     * state and deliberately leaves the stamps alone, so a translated project still claims the version it was written
     * at until this runs. Splitting it that way is what makes a failed upgrade safe — nothing claims a version it is
     * not at — and it is why the count comes back: a flow that upgraded a project and re-stamped zero nodes has found
     * a project with no recorded schema at all, which is a different situation from a successful re-stamp.
     *
     * <p>Only nodes that <em>already</em> carry a stamp are touched. A node with none is not a model node of this
     * project's schema (it is a directory, or a family that records none), and stamping it would invent a claim.
     */
    public static int restamp(Project project, ContentType contentType) {
        java.util.Objects.requireNonNull(project, "project");
        java.util.Objects.requireNonNull(contentType, "contentType");
        int restamped = 0;
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element == null) {
                continue;
            }
            boolean stamped = element.getAttribute(Structure.CONTENT_TYPE) instanceof String ct && !ct.isBlank()
                    || element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String ns && !ns.isBlank();
            if (stamped) {
                stamp(element, contentType);
                restamped++;
            }
        }
        return restamped;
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

    /**
     * The distinct metamodel-neutral {@link ContentType content-types} the project's models declare (ADR 0014) — the
     * generalization of {@link #idOf} to any metamodel family and to a <b>heterogeneous</b> project (models of
     * different schemas, hence a set rather than one id). Each model contributes its {@link Structure#CONTENT_TYPE}
     * when present, else its legacy {@link Structure#METAMODEL_NS_URI} (a bare nsURI, which {@link ContentType#parse}
     * carries forward as {@code emf:}). Empty when no model records either. Iteration order is first-seen.
     */
    public static Set<ContentType> contentTypesOf(Project project) {
        Set<ContentType> found = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element == null) {
                continue;
            }
            String raw = null;
            if (element.getAttribute(Structure.CONTENT_TYPE) instanceof String contentType && !contentType.isBlank()) {
                raw = contentType;
            } else if (element.getAttribute(Structure.METAMODEL_NS_URI) instanceof String nsUri && !nsUri.isBlank()) {
                raw = nsUri; // legacy model, shared before CONTENT_TYPE existed — parse() reads it as emf:<nsUri>
            }
            if (raw != null) {
                found.add(ContentType.parse(raw));
            }
        }
        return found;
    }

    /**
     * The one content-type (in canonical {@link ContentType#format() string} form) the project's models agree on, or
     * {@code null} when none is recorded or they disagree — the single-value counterpart to {@link #idOf}, for the
     * per-project content-type the share flow records server-side (ADR 0014). A heterogeneous project records none.
     */
    public static String contentTypeOf(Project project) {
        Set<ContentType> types = contentTypesOf(project);
        return types.size() == 1 ? types.iterator().next().format() : null;
    }
}
