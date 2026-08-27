package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The self-test that gives {@link ProjectionCacheContract} its authority.</b> A conformance contract that every
 * implementation passes proves nothing until you have watched it fail on an implementation that deserves to. This
 * is the same discipline the Tier WA torture harness applies to its shrinker — inject a known fault, assert the
 * oracle finds it.
 *
 * <p>The injected fault is the realistic one. A stateful projection maintains its own copy and applies each span to
 * it; the family of bugs that follows is "handles most operation kinds, quietly mishandles one". Deletes are the
 * usual casualty, because an implementation that tracks its own element table has to remember to remove from it.
 * {@link DropsDeletes} does exactly that, and nothing else is wrong with it — it is correct for attributes,
 * creates and references, which is what makes it a fair test of an oracle rather than a straw man.
 */
class DriftDetectionTest {

    @Test
    void theContractFailsOnACacheThatSilentlyDropsDeletes() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> new DroppingContract().projectionMatchesAFreshDerivationAtEveryVersion(),
                "a cache that ignores deletes must not pass the contract");
        assertTrue(failure.getMessage().contains("diverged from the replica"),
                "the failure should name the divergence, not merely differ: " + failure.getMessage());
    }

    @Test
    void anHonestSelfCheckAlsoCatchesIt() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> new DroppingContract().selfCheckAgreesThroughoutThatSequence(),
                "verify() on a drifting cache must report the divergence");
        assertTrue(failure.getMessage().contains("verify() reported a divergence"), failure.getMessage());
    }

    /**
     * The case the seam's javadoc promises is covered: an implementation whose {@code verify()} always says "fine".
     * Rebuild-equivalence must still catch it, because the contract compares against an independent derivation
     * rather than asking the cache how it is feeling.
     */
    @Test
    void aLyingSelfCheckDoesNotSaveACacheFromTheContract() {
        AssertionError failure = assertThrows(AssertionError.class,
                () -> new LyingContract().projectionMatchesAFreshDerivationAtEveryVersion(),
                "a cache cannot pass by asserting its own correctness");
        assertTrue(failure.getMessage().contains("diverged from the replica"), failure.getMessage());

        // ...and the self-check test passes for it, which is precisely why that test is not the one that matters.
        new LyingContract().selfCheckAgreesThroughoutThatSequence();
    }

    // ---- the faults ---------------------------------------------------------------------------------------------

    /** Contract instances bound to the two deliberately-wrong caches. */
    private static final class DroppingContract extends ProjectionCacheContract<List<String>> {
        @Override
        protected ProjectionCache<List<String>> cacheOver(Project replica,
                                                          Function<Project, List<String>> deriver) {
            return new DropsDeletes(replica, deriver, true);
        }

        @Override
        protected Function<Project, List<String>> deriver() {
            return ProjectionCacheContract::summarize;
        }
    }

    private static final class LyingContract extends ProjectionCacheContract<List<String>> {
        @Override
        protected ProjectionCache<List<String>> cacheOver(Project replica,
                                                          Function<Project, List<String>> deriver) {
            return new DropsDeletes(replica, deriver, false);
        }

        @Override
        protected Function<Project, List<String>> deriver() {
            return ProjectionCacheContract::summarize;
        }
    }

    /**
     * A stateful projection over a private shadow of the model, applying every span incrementally — and dropping
     * deletions. {@code honestVerify} chooses whether its self-check does the rebuild-and-compare it should.
     */
    private static final class DropsDeletes implements ProjectionCache<List<String>> {
        private final Project replica;
        private final Function<Project, List<String>> deriver;
        private final boolean honestVerify;
        private final InMemoryProject shadow = new InMemoryProject();
        private VersionId version;

        DropsDeletes(Project replica, Function<Project, List<String>> deriver, boolean honestVerify) {
            this.replica = replica;
            this.deriver = deriver;
            this.honestVerify = honestVerify;
            for (ModelElementId id : replica.elementIds()) {
                shadow.addElement(replica.element(id).deepCopy());
            }
        }

        @Override
        public List<String> projection() {
            return deriver.apply(shadow);
        }

        @Override
        public VersionId version() {
            return version;
        }

        @Override
        public void onAdvanced(VersionId head, List<AbstractOperation> span) {
            for (AbstractOperation op : span) {
                if (op instanceof CreateDeleteOperation cd && cd.isDelete()) {
                    continue; // the injected fault
                }
                op.apply(shadow);
            }
            this.version = head;
        }

        @Override
        public Optional<String> verify() {
            if (!honestVerify) {
                return Optional.empty();
            }
            List<String> expected = deriver.apply(replica);
            List<String> actual = deriver.apply(shadow);
            if (expected.equals(actual)) {
                return Optional.empty();
            }
            for (String line : expected) {
                if (!actual.contains(line)) {
                    return Optional.of("missing from the projection: " + line);
                }
            }
            for (String line : actual) {
                if (!expected.contains(line)) {
                    return Optional.of("stale in the projection: " + line);
                }
            }
            return Optional.of("projections differ in order or multiplicity");
        }
    }
}
