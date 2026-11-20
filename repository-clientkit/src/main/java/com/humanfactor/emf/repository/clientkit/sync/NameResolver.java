package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves a {@link ModelElementId} to a human display name (and its metamodel type) for the change trees (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2) — the piece that turns {@code AttributeOperation on 3f2a…} into
 * "Set name in <b>Employee Jochen Krause</b>". A display name is the element's {@code type} plus its {@code name}
 * attribute ("Employee Jochen Krause"), falling back to {@code type} + a short id, then a short id, then "?". The
 * {@link #typeOf type} is exposed separately so the UI can look up a metamodel icon for the element.
 *
 * <p>The tricky case is a <b>deleted</b> element: it is gone from the local project, but its state was captured in the
 * {@link CreateDeleteOperation}, so {@link #withCapturedElements} layers those captured elements over a project
 * resolver. SWT-free and unit-tested; the (authored-not-compiled) RCP only consumes the strings.
 *
 * <p><b>A model's own labels, when the host has them.</b> Both factories ask the {@link ElementLabellers installed}
 * {@link ElementLabeller} first, so a metamodel with EMF.Edit item providers is shown as its editor shows it ("Book A
 * Study of Fairy Tales", "Birth Year") rather than as {@code type name} and raw feature names. Its absence, and every
 * {@code null} it answers, leaves the forms above. The three default methods below are where a renderer asks.
 */
@FunctionalInterface
public interface NameResolver {

    /** A display name for {@code id} (never null); "?" for a null id. */
    String nameOf(ModelElementId id);

    /** The metamodel type of {@code id} (e.g. {@code "Employee"}), or {@code null} when it cannot be resolved. */
    default String typeOf(ModelElementId id) {
        return null;
    }

    /** The display name of {@code feature} on an element of {@code type}; the feature's own name unless a labeller knows. */
    default String featureName(String type, String feature) {
        return feature;
    }

    /**
     * The display text of a datatype {@code value} of {@code feature} on an element of {@code type}, or {@code null} to
     * let the renderer format it (quoted when it is a string).
     */
    default String valueText(String type, String feature, Object value) {
        return null;
    }

    /** The element's image in the installed labeller's currency (see {@link ElementLabeller#image}), or {@code null}. */
    default Object imageOf(ModelElementId id) {
        return null;
    }

    /** The trivial resolver: an element's raw id (no type). The default a {@code SyncGateway} returns off the fleet. */
    static NameResolver byId() {
        return id -> id == null ? "?" : id.value();
    }

    /** Resolve against a local {@link Project}: {@code type name} for a contained element, else a short id. */
    static NameResolver forProject(Project project) {
        ElementLabeller labeller = ElementLabellers.current();
        return new LabelledNameResolver(labeller) {
            @Override
            public String nameOf(ModelElementId id) {
                if (id == null) {
                    return "?";
                }
                ModelElement element = element(id);
                return element != null ? text(element) : shortId(id);
            }

            @Override
            public String typeOf(ModelElementId id) {
                ModelElement element = element(id);
                return element != null ? element.type() : null;
            }

            @Override
            public Object imageOf(ModelElementId id) {
                ModelElement element = element(id);
                return element != null ? image(element) : null;
            }

            private ModelElement element(ModelElementId id) {
                return id != null && project != null && project.contains(id) ? project.element(id) : null;
            }
        };
    }

    /**
     * A resolver that first uses the elements captured in create/delete operations (recursively, including composites)
     * so a <b>deleted</b> element still resolves to its name and type, then falls back to {@code base}.
     */
    static NameResolver withCapturedElements(NameResolver base, List<AbstractOperation> ops) {
        Map<ModelElementId, ModelElement> captured = new HashMap<>();
        collectCaptured(ops, captured);
        if (captured.isEmpty()) {
            return base;
        }
        ElementLabeller labeller = ElementLabellers.current();
        return new LabelledNameResolver(labeller) {
            @Override
            public String nameOf(ModelElementId id) {
                ModelElement element = id == null ? null : captured.get(id);
                return element != null ? text(element) : base.nameOf(id);
            }

            @Override
            public String typeOf(ModelElementId id) {
                ModelElement element = id == null ? null : captured.get(id);
                return element != null ? element.type() : base.typeOf(id);
            }

            @Override
            public Object imageOf(ModelElementId id) {
                ModelElement element = id == null ? null : captured.get(id);
                return element != null ? image(element) : base.imageOf(id);
            }

            @Override
            public String featureName(String type, String feature) {
                return labeller != null ? super.featureName(type, feature) : base.featureName(type, feature);
            }

            @Override
            public String valueText(String type, String feature, Object value) {
                return labeller != null ? super.valueText(type, feature, value) : base.valueText(type, feature, value);
            }
        };
    }

    private static void collectCaptured(List<AbstractOperation> ops, Map<ModelElementId, ModelElement> into) {
        for (AbstractOperation op : ops) {
            if (op instanceof CreateDeleteOperation createDelete) {
                for (ModelElement element : createDelete.elements()) {
                    into.putIfAbsent(element.id(), element);
                }
            }
            collectCaptured(op.subOperations(), into);
        }
    }

}
