package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.xmi.XMIResource;

/**
 * <b>Whether an edit recorded over a copy still fits the project it is about to be applied to.</b> See
 * {@link StaleEditException} for the lost update this prevents.
 *
 * <h2>How, without a check per operation type</h2>
 * Every operation owes a cancellation contract: applying it and then its {@link AbstractOperation#reverse()
 * reverse} restores the state it was applied to. {@code SynchronizationController} already rebuilds a base by
 * relying on it. The contract holds only for the state the operation was <em>recorded</em> against, because the
 * reverse writes back what the operation recorded as replaced. So applying the edit and its reverse to the project's
 * elements, and comparing the result with those elements as they were, answers the question for all eleven
 * operation kinds at once. An attribute edit recorded against a stale copy reverses to the copy's old value, not to
 * what the project holds, and the two differ.
 *
 * <h2>Without touching the project</h2>
 * The probe runs on a scratch project holding copies of only the elements the edit mentions, so a refused edit
 * leaves the project exactly as it was, and the cost is proportional to the edit, not the model. "Mentions" is
 * wider than {@link AbstractOperation#involvedModelElements()}: a create or delete carries whole elements, a subtree
 * for a delete, and reversing a delete re-creates every one of them. Copying only the primary element would make an
 * in-sync subtree delete look stale, so every carried element is copied too.
 *
 * <h2>An edit that changes nothing is never stale</h2>
 * Some recorders describe one user action as several operations that overlap. The per-notification recorder
 * records a move into a single-valued containment as a reparent, which sets the new link, and then the link itself,
 * whose recorded old value (empty) no longer matches a project the reparent has already updated. That second
 * operation does not fit the project, but applying it changes nothing, so it cannot overwrite anything. Only an
 * edit that both disagrees with the project <em>and</em> would change it is refused. The first version of this check
 * omitted the condition and refused both directions of that move in {@code EmfContainmentCreatesWhatItLinksTest}.
 *
 * <h2>An attribute that was never set holds its default</h2>
 * The project omits an attribute nobody set, while EMF reports the feature's default as the value an edit replaced.
 * Compared literally, an edit to any unset attribute (a book's page count, an int left at 0) disagrees with the project
 * and was refused: the second version of this check did that, and the workbench's generated-editor tests caught it.
 * So before comparing, an attribute the project omits is taken to hold its feature's default, which only the copy's
 * metamodel knows; each recorder supplies it ({@link Defaults}). A value the project does hold is still compared
 * exactly, so a default never stands in for a peer's value.
 *
 * <p>An edit whose probe throws is stale as well: an operation that cannot even be applied and reversed on the
 * project's own elements does not fit them.
 */
final class StaleEdits {

    /** Enough lines to say where the edit and the project disagree, few enough to read. */
    private static final int REPORTED_DIFFERENCES = 4;

    private StaleEdits() {
    }

    /** The default an unset single-valued attribute holds, in stored form; null when there is none or none known. */
    interface Defaults {
        Object of(ModelElementId element, String feature);
    }

    /** The defaults {@code copy}'s metamodel declares, read from the copy's own objects. */
    static Defaults of(XMIResource copy) {
        return (element, feature) -> {
            EObject object = copy.getEObject(element.value());
            EStructuralFeature declared = object == null ? null : object.eClass().getEStructuralFeature(feature);
            return declared instanceof EAttribute attribute && !attribute.isMany()
                    ? EmfEnums.toStorable(attribute, attribute.getDefaultValue()) : null;
        };
    }

    /** The refusal for {@code edit} against {@code project}, or null when the edit fits the project as it is. */
    static StaleEditException check(AbstractOperation edit, Project project, Defaults defaults) {
        Set<ModelElementId> mentioned = mentioned(edit);
        InMemoryProject asItIs = elementsOf(project, mentioned);
        InMemoryProject probed = elementsOf(project, mentioned);
        try {
            edit.apply(probed);
            if (sameAs(asItIs, probed, defaults, 1).isEmpty()) {
                return null; // changes nothing here, so it overwrites nothing; see the class note
            }
            edit.reverse().apply(probed);
        } catch (RuntimeException unappliable) {
            return new StaleEditException(edit, List.of("the edit cannot be applied to the project's elements as "
                    + "they are: " + unappliable));
        }
        List<String> differences = sameAs(asItIs, probed, defaults, REPORTED_DIFFERENCES);
        if (differences.isEmpty()) {
            return null;
        }
        List<String> named = new ArrayList<>(differences.size());
        for (String difference : differences) {
            named.add(difference.replace("expected = ", "the project holds = ")
                    .replace("actual   = ", "the edit assumed  = "));
        }
        return new StaleEditException(edit, named);
    }

    /**
     * Where {@code probed} differs from {@code asItIs}, once each attribute {@code asItIs} omits and {@code probed}
     * holds at its default is taken as the same. Normalizes a copy of {@code probed}, never {@code probed} itself.
     */
    private static List<String> sameAs(InMemoryProject asItIs, InMemoryProject probed, Defaults defaults, int limit) {
        InMemoryProject normalized = probed.copy();
        for (ModelElementId id : normalized.elementIds()) {
            ModelElement before = asItIs.contains(id) ? asItIs.element(id) : null;
            if (before == null) {
                continue;
            }
            ModelElement after = normalized.element(id);
            for (Map.Entry<String, Object> attribute : List.copyOf(after.attributes().entrySet())) {
                if (before.getAttribute(attribute.getKey()) == null
                        && Objects.equals(attribute.getValue(), defaults.of(id, attribute.getKey()))) {
                    after.setAttribute(attribute.getKey(), null);
                }
            }
        }
        return ProjectDigest.differences(asItIs, normalized, limit);
    }

    /** Every element {@code edit} names, including each element a create or delete carries, recursively. */
    private static Set<ModelElementId> mentioned(AbstractOperation edit) {
        Set<ModelElementId> ids = new LinkedHashSet<>(edit.involvedModelElements());
        if (edit instanceof CreateDeleteOperation createDelete) {
            for (ModelElement carried : createDelete.elements()) {
                ids.add(carried.id());
            }
        }
        for (AbstractOperation sub : edit.subOperations()) {
            ids.addAll(mentioned(sub));
        }
        return ids;
    }

    /** A scratch project holding independent copies of those of {@code ids} that {@code project} contains. */
    private static InMemoryProject elementsOf(Project project, Set<ModelElementId> ids) {
        InMemoryProject scratch = new InMemoryProject();
        for (ModelElementId id : ids) {
            ModelElement element = project.contains(id) ? project.element(id) : null;
            if (element != null) {
                scratch.addElement(element.deepCopy());
            }
        }
        return scratch;
    }
}
