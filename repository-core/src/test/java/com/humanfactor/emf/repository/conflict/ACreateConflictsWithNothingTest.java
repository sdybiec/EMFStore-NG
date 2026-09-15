package com.humanfactor.emf.repository.conflict;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * <b>A create conflicts with nothing</b> — including a concurrent create of the same element, a delete of it, and
 * every kind of edit to it. Two clients cannot be handed the same {@code ModelElementId}, and everything else
 * about a created element is graded by the feature rules, so the create itself never contends.
 *
 * <p>This was measured rather than assumed, and it is written down here because two things now rest on it. The
 * transitive-rejection closure (spec §8.4, {@code Merger.closeRejectionUnderRequires}) is reached only by a
 * <em>rejected</em> operation that something else requires, and "any operation referring to an element requires
 * that element's create" is one of the two {@code requires} rules — so an operation that never conflicts, and is
 * therefore never rejected, leaves that rule unreachable. {@code RejectionClosureTest} says so in prose and can
 * only exercise the other rule. If a create is ever made to conflict, both become wrong at once, silently.
 *
 * <p>The canary at the end is what makes this claim keep its meaning: "nothing" is a statement about a set, so
 * the set is enumerated from the source tree and compared, and a new operation kind fails here until it is
 * graded against a create too.
 */
class ACreateConflictsWithNothingTest {

    private final FineGrainedConflictStrategy strategy = new FineGrainedConflictStrategy();

    private final ModelElementId x = ModelElementId.fromString("x");
    private final ModelElementId other = ModelElementId.fromString("other");
    private final ModelElementId third = ModelElementId.fromString("third");

    private CreateDeleteOperation create() {
        return new CreateDeleteOperation(ModelElement.create(x, "Book"), false);
    }

    /** One operation of every concrete kind, each touching element {@code x}. */
    private Map<String, AbstractOperation> everyOperationKind() {
        Map<String, AbstractOperation> ops = new LinkedHashMap<>();
        ops.put("AttributeOperation", new AttributeOperation(x, "title", "a", "b"));
        ops.put("SingleReferenceOperation", new SingleReferenceOperation(x, "parent", null, other));
        ops.put("MultiReferenceOperation", new MultiReferenceOperation(x, "tags", true, 0, List.of(other)));
        ops.put("MReferenceMoveOperation", new MReferenceMoveOperation(x, "tags", other, 0, 1));
        ops.put("MultiAttributeOperation", new MultiAttributeOperation(x, "notes", true, 0, List.of("n")));
        ops.put("MAttributeMoveOperation", new MAttributeMoveOperation(x, "notes", "n", 0, 1));
        ops.put("FeatureMapOperation",
                new FeatureMapOperation(x, "mixed", true, 0, new FeatureMapEntry("f", MapValue.datatype("v"))));
        ops.put("FeatureMapMoveOperation",
                new FeatureMapMoveOperation(x, "mixed", new FeatureMapEntry("f", MapValue.datatype("v")), 0, 1));
        ops.put("MapOperation", new MapOperation(x, "byKey", "k", null, MapValue.ref(other)));
        // x is the CHILD here, not a parent: a reparent's modelElementId is the element being moved, so "of the
        // same element" means the create makes the thing this move relocates.
        ops.put("ReparentOperation", new ReparentOperation(x, other, "parts", 0, third, "parts", 0));
        ops.put("CompositeOperation", new CompositeOperation(List.of(new AttributeOperation(x, "title", "a", "b"))));
        // Both directions of the create/delete operation, against a create of the same element.
        ops.put("CreateDeleteOperation", new CreateDeleteOperation(ModelElement.create(x, "Book"), true));
        return ops;
    }

    @Test
    void noOperationOfAnyKindContendsWithACreateOfTheSameElement() {
        for (Map.Entry<String, AbstractOperation> e : everyOperationKind().entrySet()) {
            assertEquals(Severity.NONE, strategy.conflicts(e.getValue(), create()),
                    e.getKey() + " vs a create of the same element");
            assertEquals(Severity.NONE, strategy.conflicts(create(), e.getValue()),
                    "a create of the same element vs " + e.getKey());
        }
    }

    @Test
    void aConcurrentCreateOfTheSameElementDoesNotContendEither() {
        assertEquals(Severity.NONE, strategy.conflicts(create(), create()),
                "ids are unique per client, so the same id cannot be created twice concurrently");
    }

    @Test
    void everyConcreteOperationKindIsGradedAgainstACreate() throws IOException {
        Set<String> declared = new TreeSet<>();
        try (Stream<Path> files = Files.list(operationSources())) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".java")) {
                    continue;
                }
                String type = name.substring(0, name.length() - ".java".length());
                String source = Files.readString(file);
                // Concrete operations only: the abstract bases in this package are never instantiated, and
                // Canonization is a static utility rather than an operation.
                if (source.contains("class " + type + " extends") && !source.contains("abstract class " + type)) {
                    declared.add(type);
                }
            }
        }
        assertEquals(declared, new TreeSet<>(everyOperationKind().keySet()),
                "a new operation kind must be graded against a create here — 'a create conflicts with nothing' is "
                        + "a claim about this whole set, and Merger's rejection closure depends on it");
    }

    /** {@code repository-core/src/main/java/.../operation}, found from the module directory tests run in. */
    private static Path operationSources() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        String suffix = "src/main/java/com/humanfactor/emf/repository/operation";
        for (Path p = dir; p != null; p = p.getParent()) {
            Path candidate = p.resolve(suffix);
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            Path viaModule = p.resolve("repository-core").resolve(suffix);
            if (Files.isDirectory(viaModule)) {
                return viaModule;
            }
        }
        throw new IllegalStateException("could not locate the operation sources from " + dir);
    }
}
