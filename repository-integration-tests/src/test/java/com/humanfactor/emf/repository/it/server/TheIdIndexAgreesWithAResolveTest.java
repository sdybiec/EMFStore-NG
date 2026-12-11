package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.version.VersionId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The id index answers §14.1 with the same ids a full resolve would, after every commit (D-215).
 *
 * <h2>Why this test is the whole justification for the index</h2>
 *
 * <p>{@code CommitValidator} reads one thing from the base state — which ids are in it — and the commit path
 * used to produce that by resolving the whole project, at a measured 2,303 bytes per element. It now comes from
 * an index the engine advances by the ids each change package creates and deletes, which is exact because
 * {@code CreateDeleteOperation} is the only operation that adds or removes an element and it does not cascade.
 *
 * <p><b>"Exact because of a fact about the code" is an argument, not a measurement.</b> If another operation
 * ever gains the ability to add or remove an element, or a delete ever starts cascading, the index silently
 * stops matching the state and §14.1 starts deciding on stale ids — a weakened trust boundary with no symptom.
 * So this compares the index against a full resolve <em>after every commit of a long run</em>, including the
 * commits that create, the ones that delete, and the ones that do neither. It is the invariant, not a sample.
 */
class TheIdIndexAgreesWithAResolveTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "ids");

    @Test
    void afterEveryCommitOfALongRun() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
        RepositoryService service = new RepositoryService(engine);

        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(id("root"), "Library"));
        VersionId head = service.share("lib", seed, LOG).id();
        List<ModelElementId> live = new ArrayList<>(List.of(id("root")));

        // Enough commits to cross the snapshot interval several times, so the index is checked against resolves
        // that replay and resolves that do not.
        for (int commit = 0; commit < 23; commit++) {
            List<com.humanfactor.emf.repository.operation.AbstractOperation> ops = new ArrayList<>();
            if (commit % 3 == 2 && live.size() > 1) {
                // A delete, of something that is really there.
                ModelElementId victim = live.remove(live.size() - 1);
                ops.add(new CreateDeleteOperation(List.of(ModelElement.create(victim, "Book")), true));
            } else if (commit % 5 == 4) {
                // A commit that changes no ids at all, so a wrongly-advancing index is caught too.
                ops.add(new SingleReferenceOperation(id("root"), "self", null, id("root")));
            } else {
                for (int k = 0; k < 4; k++) {
                    ModelElementId fresh = id("b" + commit + "-" + k);
                    live.add(fresh);
                    // Two types, so an index that recorded the wrong one, or none, is caught by the types check.
                    ops.add(new CreateDeleteOperation(List.of(ModelElement.create(fresh, k % 2 == 0 ? "Book" : "Writer")), false));
                }
            }
            head = service.commit("lib", "trunk", head, new ChangePackage(ops, LOG), LOG).id();

            assertEquals(idsByResolving(engine, head), engine.elementIdsAt("lib", head),
                "after commit " + commit + " the index and a full resolve disagree about which ids exist, so "
                    + "§14.1 is being decided on ids that are not the state's");
            assertEquals(typesByResolving(engine, head), engine.elementTypesAt("lib", head),
                "after commit " + commit + " the index and a full resolve disagree about an element's type, so a "
                    + "write to a feature its class does not store is judged against the wrong class");
        }

        assertEquals(new HashSet<>(live), engine.elementIdsAt("lib", head),
            "the index does not match the ids this test believes it created and deleted, so either the index "
                + "or this test's own bookkeeping is wrong — and the resolve comparison above cannot tell them "
                + "apart if both drifted together");
    }

    /**
     * A miss costs a resolve and is counted; a hit costs nothing.
     *
     * <p>The counter is the only thing that would reveal an index that has quietly stopped being hit, which is
     * a gigabyte-per-commit regression whose only symptom is a latency. One miss per project per process is
     * expected — the first commit after a start, where there is nothing to hit.
     */
    @Test
    void aMissIsCountedAndAHitIsNot() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
        RepositoryService service = new RepositoryService(engine);
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(id("root"), "Library"));
        VersionId head = service.share("lib", seed, LOG).id();

        long before = engine.elementIdIndexMisses();
        engine.elementIdsAt("lib", head);                       // nothing cached yet: a miss
        long afterFirst = engine.elementIdIndexMisses();
        engine.elementIdsAt("lib", head);                       // the same version: a hit
        long afterSecond = engine.elementIdIndexMisses();

        assertEquals(before + 1, afterFirst, "the first read of a project did not count as a miss");
        assertEquals(afterFirst, afterSecond,
            "a second read of the same version counted a miss, so the index is not being hit at all and every "
                + "commit is paying a blob decode and a deep copy");

        // A commit advances the entry rather than invalidating it, so the next commit's validation is a hit.
        head = service.commit("lib", "trunk", head,
                new ChangePackage(List.of(new CreateDeleteOperation(
                        List.of(ModelElement.create(id("b1"), "Book")), false)), LOG), LOG).id();
        assertEquals(afterSecond, engine.elementIdIndexMisses(),
            "committing invalidated the index instead of advancing it, so every commit after the first pays a "
                + "full resolve — which is the cost this index exists to remove");
        assertTrue(engine.elementIdsAt("lib", head).contains(id("b1")),
            "the advanced index does not contain the element the commit created");
    }

    /**
     * The trust boundary still refuses what it refused, now that its input comes from the index.
     *
     * <p>A faster §14.1 that accepts more is not a faster §14.1. This drives a real commit of a package that
     * references an element which does not exist, against a base the index is holding, and requires the refusal.
     */
    @Test
    void aPackageThatReferencesAMissingElementIsStillRefused() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
        RepositoryService service = new RepositoryService(engine);
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(id("root"), "Library"));
        VersionId head = service.share("lib", seed, LOG).id();

        // Warm the index with a committed version, so the refusal below is decided from it and not from a miss.
        head = service.commit("lib", "trunk", head,
                new ChangePackage(List.of(new CreateDeleteOperation(
                        List.of(ModelElement.create(id("b1"), "Book")), false)), LOG), LOG).id();
        VersionId base = head;

        assertThrows(ValidationException.class, () -> service.commit("lib", "trunk", base,
                new ChangePackage(List.of(
                        new SingleReferenceOperation(id("b1"), "author", null, id("nobody"))), LOG), LOG),
            "a reference to an element that does not exist was accepted, so the index is reporting ids the "
                + "state does not have or §14.1 is no longer consulting it");
    }

    private static java.util.Map<ModelElementId, String> typesByResolving(VersioningEngine engine, VersionId at) {
        java.util.Map<ModelElementId, String> types = new java.util.HashMap<>();
        var project = engine.resolve("lib", at);
        for (ModelElementId id : project.elementIds()) {
            types.put(id, project.elementForReading(id).type());
        }
        return types;
    }

    private static Set<ModelElementId> idsByResolving(VersioningEngine engine, VersionId at) {
        Set<ModelElementId> ids = new HashSet<>();
        for (ModelElementId id : engine.resolve("lib", at).elementIds()) {
            ids.add(id);
        }
        return ids;
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
