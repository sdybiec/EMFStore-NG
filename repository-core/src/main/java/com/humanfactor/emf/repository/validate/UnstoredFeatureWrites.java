package com.humanfactor.emf.repository.validate;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Operations that write a feature the element's class does not store: a transient feature — derived, volatile, a
 * computed view such as the Extended Library's {@code Writer.name} or {@code Library.books} — or a feature-map
 * member written outside its group, such as {@code Library.writers}.
 *
 * <h2>Why this is refused, on every governed project</h2>
 * The plain model stores whatever a client writes under any name the class declares; a workbench replica holds the
 * generated model, where those names are computed views with code behind them. A write to one is therefore a
 * different edit on each kind of replica: {@code Writer.name} is stored beside the old first and last names on the
 * plain model and splits into new ones on the workbench, and removing a book from {@code books} changes nothing on the
 * plain model and empties {@code stock} on the workbench. The server accepted all three and the replicas parted
 * (design ledger, 2026-12-11). Unlike other violations, which make head wrong, this one makes replicas disagree, so
 * recording it is not enough: the server refuses it whatever the project's conformance policy (decided 2026-12-11).
 *
 * <h2>What it reads</h2>
 * Nothing new: a class's {@link ConformanceSchema.SchemaClass#declaredFeatureNames} include transient features and
 * feature-map members, and its {@link ConformanceSchema.SchemaClass#checkedFeatures} are the ones the mapper stores;
 * the difference is the set refused here (ADR 0021: a consumer and a failing test for a fact the schema already held).
 *
 * <h2>From the operations, not the state</h2>
 * It is judged from the change package and each touched element's type, so a server can ask it on every commit
 * without materialising the project: the engine's id index carries the types. An element of unknown type, or of a
 * class the schema does not declare, is left to the rules that judge those.
 */
public final class UnstoredFeatureWrites {

    /** The violation code. */
    public static final String CODE = "unstored-feature";

    private UnstoredFeatureWrites() {
    }

    /**
     * The writes in {@code operations} to a feature the touched element's class does not store.
     *
     * @param typeOf the type of an element that exists before the operations, or null when unknown; elements the
     *     operations create are typed from the operations themselves
     */
    public static List<Violation> in(ConformanceSchema schema, List<AbstractOperation> operations,
                                     Function<ModelElementId, String> typeOf) {
        List<Violation> out = new ArrayList<>();
        walk(schema, operations, typeOf, new HashMap<>(), out);
        return out;
    }

    private static void walk(ConformanceSchema schema, List<AbstractOperation> operations,
                             Function<ModelElementId, String> typeOf, Map<ModelElementId, String> created,
                             List<Violation> out) {
        for (AbstractOperation op : operations) {
            if (op instanceof CompositeOperation composite) {
                walk(schema, composite.subOperations(), typeOf, created, out);
            } else if (op instanceof CreateDeleteOperation cd) {
                for (ModelElement element : cd.elements()) {
                    if (cd.isDelete()) {
                        continue; // a delete carries the state it removes, which is not a write
                    }
                    created.put(element.id(), element.type());
                    for (String feature : valuedFeatures(element)) {
                        check(schema, element.id(), element.type(), feature, out);
                    }
                }
            } else if (op instanceof ReparentOperation move) {
                // A move writes two features: the one it leaves and the one it enters.
                check(schema, move.oldParent(), type(move.oldParent(), typeOf, created), move.oldFeature(), out);
                check(schema, move.newParent(), type(move.newParent(), typeOf, created), move.newFeature(), out);
            } else if (op instanceof FeatureOperation feature) {
                ModelElementId id = feature.modelElementId();
                check(schema, id, type(id, typeOf, created), feature.featureName(), out);
            }
        }
    }

    private static String type(ModelElementId id, Function<ModelElementId, String> typeOf,
                               Map<ModelElementId, String> created) {
        String own = created.get(id);
        return own != null ? own : typeOf.apply(id);
    }

    private static void check(ConformanceSchema schema, ModelElementId id, String type, String feature,
                              List<Violation> out) {
        if (id == null || type == null || feature == null) {
            return;
        }
        ConformanceSchema.SchemaClass declared = schema.classNamed(type);
        if (declared == null || !declared.declaredFeatureNames().contains(feature)) {
            return; // an unknown class or name is the other rules' to report
        }
        for (ConformanceSchema.Feature stored : declared.checkedFeatures()) {
            if (stored.name().equals(feature)) {
                return;
            }
        }
        out.add(Violation.feature(CODE, id.value(), feature,
                "'" + type + "." + feature + "' is not stored: it is derived from other features, or a member written "
                        + "outside its group, and a write to it is a different edit on a replica that holds the "
                        + "generated model"));
    }

    /** The names a created element carries a value under: what creating it writes. */
    private static Set<String> valuedFeatures(ModelElement element) {
        Set<String> present = new LinkedHashSet<>(element.attributes().keySet());
        element.allMultiAttributes().forEach((name, values) -> {
            if (!values.isEmpty()) {
                present.add(name);
            }
        });
        element.allReferences().forEach((name, values) -> {
            if (!values.isEmpty()) {
                present.add(name);
            }
        });
        element.allMaps().forEach((name, values) -> {
            if (!values.isEmpty()) {
                present.add(name);
            }
        });
        element.allFeatureMaps().forEach((name, values) -> {
            if (!values.isEmpty()) {
                present.add(name);
            }
        });
        return present;
    }
}
