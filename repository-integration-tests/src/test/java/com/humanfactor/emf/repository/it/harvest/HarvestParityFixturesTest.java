package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.DESCRIPTION;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.NAME;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.ONE_TO_N;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.SINGLE_REF;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.TEST_ELEMENT;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.id;
import static com.humanfactor.emf.repository.it.harvest.HarvestSupport.project;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ADR 0015 phase 2 — the merge-algebra <b>parity gate</b>, broadened from the <b>EMFStore harvest</b> catalog. Where
 * {@code repository-core}'s {@code MergeParityFixturesTest} emits a small hand-authored set, this generator reuses
 * {@link HarvestSupport} — the same TestElement topology (attributes, a 1:1 reference, a 1:N reference, containment) the
 * harvested merge tests exercise — to emit golden fixtures over the harder, more realistic scenarios. It runs the real
 * {@link Merger} and serializes each scenario with {@link WireCodec} into the shared corpus under
 * {@code vellum-client-web/parity/merge/} (directory-as-truth: several generators contribute independently). The JS
 * runner replays every fixture in the directory against the transpiled engine.
 */
class HarvestParityFixturesTest {

    private record Scenario(String name, String description, String policy,
                            Supplier<Project> base,
                            Supplier<List<AbstractOperation>> local,
                            Supplier<List<AbstractOperation>> incoming) {}

    private static List<Scenario> scenarios() {
        return List.of(
            new Scenario("harvest-attribute-collision-prefer-local",
                "TestElement name edited on both sides; PreferLocal keeps local, rebased onto incoming.",
                "PreferLocal",
                () -> project("a"),
                () -> List.of(new AttributeOperation(id("a"), NAME, "old", "local")),
                () -> List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"))),

            new Scenario("harvest-attribute-uninvolved-edit-rides-along",
                "A name collision resolved to incoming, while an uninvolved description edit rides along untouched.",
                "PreferIncoming",
                () -> project("a"),
                () -> List.of(new AttributeOperation(id("a"), NAME, "old", "local"),
                              new AttributeOperation(id("a"), DESCRIPTION, null, "note")),
                () -> List.of(new AttributeOperation(id("a"), NAME, "old", "incoming"))),

            new Scenario("harvest-singleref-same-target-converges",
                "Both sides set the same 1:1 reference target — converges with no policy needed.",
                "PreferLocal",
                () -> project("src", "t"),
                () -> List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("t"))),
                () -> List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("t")))),

            new Scenario("harvest-singleref-different-targets-prefer-local",
                "Each side points the 1:1 reference at a different target; PreferLocal keeps the local target.",
                "PreferLocal",
                () -> project("src", "p1", "p2"),
                () -> List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("p1"))),
                () -> List.of(new SingleReferenceOperation(id("src"), SINGLE_REF, null, id("p2")))),

            new Scenario("harvest-multiref-adds-different-elements-automerge",
                "Concurrent adds of different targets to a 1:N reference auto-merge — no hard conflict, no decision.",
                "AbortOnHardConflict",
                () -> project("a", "x", "y"),
                () -> List.of(new MultiReferenceOperation(id("a"), ONE_TO_N, true, 0, List.of(id("x")))),
                () -> List.of(new MultiReferenceOperation(id("a"), ONE_TO_N, true, 0, List.of(id("y"))))),

            new Scenario("harvest-delete-vs-edit-prefer-incoming",
                "Local edits an element the incoming side deletes; PreferIncoming: the delete wins, the edit is dropped.",
                "PreferIncoming",
                () -> project("x"),
                () -> List.of(new AttributeOperation(id("x"), NAME, "old", "local")),
                () -> List.of(new CreateDeleteOperation(ModelElement.create(id("x"), TEST_ELEMENT), true)))
        );
    }

    private static HeadlessMergePolicy policyFor(String name) {
        return switch (name) {
            case "PreferLocal" -> new PreferLocalPolicy();
            case "PreferIncoming" -> new PreferIncomingPolicy();
            case "AbortOnHardConflict" -> new AbortOnHardConflictPolicy();
            default -> throw new IllegalArgumentException("unknown policy " + name);
        };
    }

    private static Object buildFixture(Scenario scenario) {
        Project workspace = scenario.base().get().copy();
        List<AbstractOperation> local = new ArrayList<>(scenario.local().get());
        List<AbstractOperation> incoming = new ArrayList<>(scenario.incoming().get());
        for (AbstractOperation op : local) {
            op.apply(workspace);
        }
        MergeResult result = new Merger().merge(workspace, local, incoming, policyFor(scenario.policy()));
        return Json.obj(
            "name", scenario.name(),
            "description", scenario.description(),
            "policy", scenario.policy(),
            "base", WireCodec.encodeProject(scenario.base().get()),
            "local", WireCodec.encodeOps(scenario.local().get()),
            "incoming", WireCodec.encodeOps(scenario.incoming().get()),
            "expected", Json.obj(
                "status", result.status().name(),
                "decisionCount", result.decisions().size(),
                "mergedProject", WireCodec.encodeProject(workspace),
                "mergedPending", WireCodec.encodeOps(result.mergedPending()),
                // Kept in step with MergeParityFixturesTest: the corpus is directory-as-truth, so a fixture
                // missing this field is a fixture the digest stage cannot check — and the runner refuses the
                // whole run rather than comparing undefined to undefined and printing a tick.
                "mergedDigest", ProjectDigest.of(workspace)));
    }

    @Test void fixturesAreDeterministicAndRoundTrip() {
        for (Scenario scenario : scenarios()) {
            assertEquals(Json.write(buildFixture(scenario)), Json.write(buildFixture(scenario)),
                "merge is non-deterministic for " + scenario.name());
        }
    }

    @Test void fixturesMatchCommittedGoldens() throws IOException {
        boolean write = Boolean.getBoolean("vellum.parity.write");
        Path dir = repoRoot().resolve("vellum-client-web").resolve("parity").resolve("merge");
        if (write) {
            Files.createDirectories(dir);
        }
        for (Scenario scenario : scenarios()) {
            String json = Json.write(buildFixture(scenario));
            Path file = dir.resolve(scenario.name() + ".json");
            if (write) {
                Files.writeString(file, json + "\n");
            } else {
                assertTrue(Files.exists(file),
                    "missing golden fixture " + file + " — regenerate with -Dvellum.parity.write=true");
                assertEquals(json, Files.readString(file).strip(),
                    "golden fixture " + scenario.name() + " is stale — regenerate with -Dvellum.parity.write=true");
            }
        }
    }

    private static Path repoRoot() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (p != null && !Files.isDirectory(p.resolve("vellum-client-web"))) {
            p = p.getParent();
        }
        if (p == null) {
            throw new IllegalStateException("cannot locate the reactor root (no vellum-client-web ancestor)");
        }
        return p;
    }
}
