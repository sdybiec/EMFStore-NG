package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.IncrementalProjection;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Option E</b> — an incremental index — built on {@link IncrementalProjection}, and put through the same
 * {@link ProjectionCacheContract} as the memo, the rebuilding oracle and the live EMF projection.
 *
 * <p>The design note argues that option E cannot be shipped as kit API, because the index is over the
 * <em>application's</em> queries and no kit knows what those are — but that the invalidation scaffolding and the
 * verification harness can be. This test is the evidence for both halves of that claim. {@link NameIndex} below is
 * an entire option-E implementation: two methods, twenty lines, no version handling, no counters, no
 * rebuild-and-compare code of its own. Everything that is the same for every stateful projection came from the base
 * class; everything that is specific to this index is in {@link NameIndex#derive} and {@link NameIndex#fold}.
 *
 * <p>It is also a fold that can genuinely go wrong, which is what makes it worth contract-testing rather than
 * asserting about. An index keyed on an attribute value has to move an element between buckets on an edit, add it
 * on a create and remove it on a delete — and forgetting any one of those leaves the index answering plausibly and
 * wrongly. The contract drives it through forty mixed spans and compares against a fresh derivation at every
 * version, so all three paths are exercised and none of them can pass by luck.
 */
class NameIndexConformanceTest extends ProjectionCacheContract<Map<String, Set<ModelElementId>>> {

    @Override
    protected ProjectionCache<Map<String, Set<ModelElementId>>> cacheOver(
            Project replica, Function<Project, Map<String, Set<ModelElementId>>> deriver) {
        // null, not a placeholder version: the contract's replica has not been advanced yet.
        return new NameIndex(replica, null);
    }

    @Override
    protected Function<Project, Map<String, Set<ModelElementId>>> deriver() {
        return NameIndex::index;
    }

    /**
     * Beyond the contract: an index is only worth having if reading it is cheaper than scanning, so pin that the
     * fold really is what maintains it — the counters must show one operation folded per operation in the span,
     * and the index must answer a lookup the replica would have to scan for.
     */
    @Test
    void theIndexIsMaintainedByFoldingRatherThanRescanning() {
        var replica = new com.humanfactor.emf.repository.model.InMemoryProject();
        var element = new com.humanfactor.emf.repository.model.InMemoryModelElement(
                ModelElementId.fromString("e0"), "Entry");
        element.setAttribute("name", "Original");
        replica.addElement(element);

        NameIndex index = new NameIndex(replica, VersionId.of("v1"));
        assertEquals(Set.of(ModelElementId.fromString("e0")), index.projection().get("Original"));

        List<AbstractOperation> span =
                List.of(new AttributeOperation(ModelElementId.fromString("e0"), "name", "Original", "Renamed"));
        for (AbstractOperation op : span) {
            op.apply(replica);
        }
        index.onAdvanced(VersionId.of("v2"), span);

        assertEquals(Set.of(ModelElementId.fromString("e0")), index.projection().get("Renamed"),
                "the element must have moved to its new bucket");
        assertTrue(index.projection().get("Original") == null || index.projection().get("Original").isEmpty(),
                "and must have left the old one — an index that only adds is the classic option-E drift");
        assertEquals(1, index.stats().operationsApplied(), "one operation folded, not a rescan");
        assertTrue(index.verify().isEmpty(), "and the fold agrees with a fresh derivation");
    }

    /**
     * The counterpart, and the reason {@code verify()} is on the seam: a fold with a hole in it produces no error,
     * no exception and no log line — just a wrong answer, until something re-derives and compares.
     */
    @Test
    void anIndexThatOnlyAddsPassesEveryReadAndFailsVerification() {
        var replica = new com.humanfactor.emf.repository.model.InMemoryProject();
        var element = new com.humanfactor.emf.repository.model.InMemoryModelElement(
                ModelElementId.fromString("e0"), "Entry");
        element.setAttribute("name", "Original");
        replica.addElement(element);

        NameIndex broken = new NameIndex(replica, VersionId.of("v1")) {
            @Override
            protected void fold(Map<String, Set<ModelElementId>> index, VersionId head,
                                List<AbstractOperation> span) {
                for (AbstractOperation op : span) {
                    if (op instanceof AttributeOperation attribute && "name".equals(attribute.featureName())) {
                        // The bug, and the whole bug: index the new value, forget to un-index the old one.
                        NameIndex.add(index, String.valueOf(attribute.newValue()), attribute.modelElementId());
                    }
                }
            }
        };

        List<AbstractOperation> span =
                List.of(new AttributeOperation(ModelElementId.fromString("e0"), "name", "Original", "Renamed"));
        for (AbstractOperation op : span) {
            op.apply(replica);
        }
        broken.onAdvanced(VersionId.of("v2"), span);

        assertEquals(Set.of(ModelElementId.fromString("e0")), broken.projection().get("Renamed"),
                "the broken index still answers the query anyone would test it with");
        assertEquals(Set.of(ModelElementId.fromString("e0")), broken.projection().get("Original"),
                "while also still answering the stale one — nothing about this looks wrong");
        assertTrue(broken.verify().isPresent(), "only a re-derivation catches it");
    }

    /**
     * An option-E index: element name to the elements holding it, maintained by folding spans rather than by
     * rescanning the model. Small on purpose — this is what is left of an incremental projection once
     * {@link IncrementalProjection} has taken the version stamp, the counters, the sampling verifier and the
     * definition of {@code verify()}.
     */
    static class NameIndex extends IncrementalProjection<Map<String, Set<ModelElementId>>> {

        NameIndex(Project replica, VersionId at) {
            super(replica, index(replica), at);
        }

        @Override
        protected Map<String, Set<ModelElementId>> derive(Project replica) {
            return index(replica);
        }

        @Override
        protected void fold(Map<String, Set<ModelElementId>> index, VersionId head, List<AbstractOperation> span) {
            for (AbstractOperation op : span) {
                if (op instanceof AttributeOperation attribute && "name".equals(attribute.featureName())) {
                    unindex(index, String.valueOf(attribute.oldValue()), attribute.modelElementId());
                    add(index, String.valueOf(attribute.newValue()), attribute.modelElementId());
                } else if (op instanceof CreateDeleteOperation createDelete) {
                    for (ModelElement element : createDelete.elements()) {
                        String name = String.valueOf(element.getAttribute("name"));
                        if (createDelete.isDelete()) {
                            unindex(index, name, element.id());
                        } else {
                            add(index, name, element.id());
                        }
                    }
                }
                // Reference operations do not touch a name, so there is nothing to fold. Saying so explicitly is
                // the point of a fold: an operation kind you have not thought about is one you are silently
                // ignoring, and verify() is what tells you which of those two it was.
            }
        }

        /** Sorted maps and sets so the derived value is value-equal regardless of insertion order. */
        static Map<String, Set<ModelElementId>> index(Project replica) {
            Map<String, Set<ModelElementId>> index = new TreeMap<>();
            for (ModelElementId id : replica.elementIds()) {
                add(index, String.valueOf(replica.element(id).getAttribute("name")), id);
            }
            return index;
        }

        static void add(Map<String, Set<ModelElementId>> index, String name, ModelElementId id) {
            index.computeIfAbsent(name, key -> new TreeSet<>(java.util.Comparator.comparing(ModelElementId::value)))
                    .add(id);
        }

        private static void unindex(Map<String, Set<ModelElementId>> index, String name, ModelElementId id) {
            Set<ModelElementId> bucket = index.get(name);
            if (bucket != null) {
                bucket.remove(id);
                if (bucket.isEmpty()) {
                    index.remove(name); // an empty bucket would make the folded index unequal to a fresh one
                }
            }
        }
    }
}
