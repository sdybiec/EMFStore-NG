package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.partition.ContainmentFragmentingStrategy;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.tessera.TesseraPartitioningStrategy;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What a partition-scoped read would actually save</b> — the measurement
 * {@code docs/design/partition-scoped-reads.md} names as missing, in the form that note states the risk:
 * "a project whose partitions are mostly one large one would save nothing".
 *
 * <h2>The statistic, and why this one</h2>
 *
 * A partition-scoped read loads the partition holding the element asked for. So the saving is not a function of how
 * <em>many</em> partitions there are but of how the elements are spread across them: with shares
 * {@code p1 … pn} summing to 1, an element drawn uniformly from the project sits in partition {@code i} with
 * probability {@code pi} and loading it costs {@code pi} of the project, so the <b>expected fraction loaded</b> is
 * {@code Σ pi²}.
 *
 * <p>That is the Herfindahl index, and it is the right instrument here for two reasons. Its reciprocal
 * {@code 1 / Σ pi²} is the <b>effective number of partitions</b> — the ceiling on the speed-up, and the number to
 * compare against 1. And it degrades exactly the way the note's worry describes: {@code P} equal partitions give
 * {@code 1/P}, while one partition holding nearly everything gives nearly 1 however many tiny ones sit beside it.
 * A partition <em>count</em> cannot tell those apart, which is why counting partitions would have answered the
 * wrong question.
 *
 * <h2>What is measured</h2>
 *
 * <ul>
 *   <li><b>The real corpus.</b> {@code GutenbergFixture.real()} — the vendored Project Gutenberg library on
 *       {@code library220.ecore}, which the fixture's own note describes as carrying "real-world author→book skew".
 *       Every containment reference in the metamodel is tried as <em>the</em> fragmenting feature in turn, because
 *       which cut to make is precisely what nobody has decided, and a measurement that picked one would be
 *       assuming the answer.</li>
 *   <li><b>Two declared shapes</b>, built directly over {@link ContainmentFragmentingStrategy} with no EMF: a
 *       uniform one, and the shape the consumer describes — one partition per release, plus a catalogue and a
 *       files partition — with the releases deliberately skewed so one dominates.</li>
 *   <li><b>The degenerate case</b>, a project that fragments into one partition, so the instrument is shown to
 *       report "saves nothing" rather than assumed to.</li>
 * </ul>
 *
 * <h2>What it cannot say</h2>
 *
 * <p><b>It is not the consumer's library.</b> Their metamodel is not in this repository (the same limit ADR 0018
 * §10 records), so the "one release per partition" arm is <em>the shape they described</em> with sizes this test
 * chose — it measures what the mechanism yields for that shape, and cannot measure their skew. The one number that
 * would settle it is theirs to supply: their largest partition as a fraction of their project. Everything here is
 * the rule for turning that number into a saving.
 *
 * <p>And nothing here is a timing. {@code Σ pi²} is a bound on <em>how much is loaded</em>, which is the quantity
 * the note's 53–72%-in-the-decode measurement says dominates; it is not a prediction of wall clock, and the
 * partitioning walk itself is still O(project) until step 1 of that note exists.
 */
class WhatAPartitionScopedReadWouldSaveTest {

    /** One arm: a corpus, a cut, and what the cut yields. */
    private record Skew(String corpus, String cut, int elements, int partitions, int largest,
                        double expectedFractionLoaded) {

        double largestShare() {
            return (double) largest / elements;
        }

        /** {@code 1 / Σ pi²}: the ceiling on the speed-up, and the number to compare against 1. */
        double effectivePartitions() {
            return 1.0 / expectedFractionLoaded;
        }
    }

    @Test
    void the_saving_is_the_spread_and_not_the_count() throws Exception {
        List<Skew> arms = new ArrayList<>();

        // --- the real corpus, every containment reference tried as the cut ---------------------------------------
        GutenbergFixture gutenberg = GutenbergFixture.real();
        EPackage metamodel = gutenbergMetamodel();
        for (String feature : containmentReferenceNames(metamodel)) {
            List<Partition> partitions = new TesseraPartitioningStrategy(
                    reference -> feature.equals(reference.getName()), metamodel)
                    .partition(gutenberg.baseProject());
            arms.add(skewOf(gutenberg.label(), "fragment on " + feature, partitions));
        }

        // --- two declared shapes, and the degenerate one --------------------------------------------------------
        arms.add(skewOf("declared: near-uniform", "20 x 500, + the catalogue", uniform(20, 500)));
        arms.add(skewOf("declared: consumer's shape", "1 huge release + 9 + catalogue + files", consumerShape()));
        arms.add(skewOf("declared: one partition", "nothing fragments", unfragmented(5_000)));

        report(arms);

        for (Skew arm : arms) {
            assertTrue(arm.expectedFractionLoaded() > 0 && arm.expectedFractionLoaded() <= 1.0,
                    arm + ": an expected fraction outside (0, 1] means the shares do not sum to one, so the "
                            + "partitions are not a partition and every figure in the table is meaningless");
            assertTrue(arm.effectivePartitions() <= arm.partitions() + 1e-9,
                    arm + ": effective partitions cannot exceed real ones — equality is the uniform case and "
                            + "anything above it is an arithmetic error");
            assertTrue(arm.largestShare() <= 1.0 && arm.largest() >= 1, arm.toString());
        }

        // The degenerate case, asserted rather than trusted: this is the note's "would save nothing", and an
        // instrument that cannot report it would pass over the one outcome that makes the feature pointless.
        Skew single = named(arms, "declared: one partition");
        assertEquals(1, single.partitions());
        assertEquals(1.0, single.expectedFractionLoaded(), 1e-9,
                "one partition loads the whole project, so a partition-scoped read saves exactly nothing");
        assertEquals(1.0, single.effectivePartitions(), 1e-9);

        // Uniform is the best case for a given count, and the consumer's shape is deliberately worse at a
        // comparable one. Direction only: the magnitudes are properties of sizes this test chose.
        Skew uniform = named(arms, "declared: near-uniform");
        Skew skewed = named(arms, "declared: consumer's shape");
        // 20 equal partitions plus the catalogue's own one-element partition: 21 partitions, and an effective
        // count of 20.00. That near-miss is the finding rather than noise -- a partition holding one element of
        // ten thousand moves the statistic by nothing, while a partition count calls it a 21st way to save.
        assertEquals(21, uniform.partitions(), "20 releases and the catalogue, which is a root of its own");
        assertEquals(20.0, uniform.effectivePartitions(), 0.05,
                "equal partitions are the case where the effective count is the count of the equal ones, and a "
                        + "singleton beside them contributes nothing to it");
        assertTrue(skewed.expectedFractionLoaded() > 1.0 / skewed.partitions() * 2,
                "a shape with one dominant partition must load far more than its partition count suggests: "
                        + skewed + " against a uniform " + (1.0 / skewed.partitions()));
        assertTrue(skewed.effectivePartitions() < skewed.partitions(),
                "and its effective partition count must be below its real one, which is the whole finding");

        // Anti-vacuity: the real corpus must have contributed arms, or the table above is three synthetic rows
        // and says nothing about a model anybody has.
        long real = arms.stream().filter(a -> a.corpus().startsWith("real-large")).count();
        assertTrue(real >= 2, "only " + real + " cut(s) measured on the real corpus; the metamodel scan has "
                + "stopped finding containment references and the real arm has gone missing");
    }

    // ---- the statistic --------------------------------------------------------------------------------------------

    private static Skew skewOf(String corpus, String cut, List<Partition> partitions) {
        Set<ModelElementId> seen = new LinkedHashSet<>();
        int total = 0;
        int largest = 0;
        for (Partition partition : partitions) {
            total += partition.members().size();
            largest = Math.max(largest, partition.members().size());
            seen.addAll(partition.members());
        }
        assertEquals(total, seen.size(), corpus + " / " + cut
                + ": the partitions overlap, so sizes cannot be read as shares of a whole");

        double expected = 0;
        for (Partition partition : partitions) {
            double share = (double) partition.members().size() / total;
            expected += share * share;
        }
        return new Skew(corpus, cut, total, partitions.size(), largest, expected);
    }

    private static Skew named(List<Skew> arms, String corpus) {
        return arms.stream().filter(a -> a.corpus().equals(corpus)).findFirst().orElseThrow();
    }

    // ---- the corpora ----------------------------------------------------------------------------------------------

    private static EPackage gutenbergMetamodel() throws Exception {
        com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper mapper =
                new com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper();
        return com.humanfactor.emf.repository.it.example.GutenbergLibrary.metamodel(mapper, mapper.newResourceSet());
    }

    /** Every containment reference the metamodel declares, by name — the candidate cuts, in a stable order. */
    private static Set<String> containmentReferenceNames(EPackage metamodel) {
        Set<String> names = new TreeSet<>();
        for (EClassifier classifier : metamodel.getEClassifiers()) {
            if (classifier instanceof EClass eClass) {
                for (EReference reference : eClass.getEAllReferences()) {
                    if (reference.isContainment()) {
                        names.add(reference.getName());
                    }
                }
            }
        }
        return names;
    }

    /** {@code partitions} roots, each owning {@code per} children through a non-fragmenting containment. */
    private static List<Partition> uniform(int partitions, int per) {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(ModelElementId.fromString("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int p = 0; p < partitions; p++) {
            addRelease(project, catalogue, "r" + p, per - 1);
        }
        return partitionWithReleasesFragmenting(project);
    }

    /**
     * The shape the consumer describes — one partition per release, plus a catalogue and a files partition — with
     * the releases skewed so one holds most of the library, which is the case the note warns about.
     */
    private static List<Partition> consumerShape() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(ModelElementId.fromString("catalogue"), "Catalogue");
        project.addElement(catalogue);
        addRelease(project, catalogue, "release-current", 9_000); // the one everybody opens
        for (int p = 0; p < 9; p++) {
            addRelease(project, catalogue, "release-" + p, 100);
        }
        addRelease(project, catalogue, "files", 500);
        return partitionWithReleasesFragmenting(project);
    }

    /** A project whose fragmenting feature is never used: one partition, the whole project. */
    private static List<Partition> unfragmented(int elements) {
        InMemoryProject project = new InMemoryProject();
        ModelElement root = ModelElement.create(ModelElementId.fromString("root"), "Catalogue");
        project.addElement(root);
        for (int i = 0; i < elements - 1; i++) {
            ModelElementId child = ModelElementId.fromString("m" + i);
            project.addElement(ModelElement.create(child, "Member"));
            root.references("contains").add(child);
        }
        return partitionWithReleasesFragmenting(project);
    }

    private static void addRelease(InMemoryProject project, ModelElement catalogue, String name, int members) {
        ModelElementId releaseId = ModelElementId.fromString(name);
        ModelElement release = ModelElement.create(releaseId, "Release");
        project.addElement(release);
        catalogue.references("releases").add(releaseId);
        for (int i = 0; i < members; i++) {
            ModelElementId member = ModelElementId.fromString(name + "-m" + i);
            project.addElement(ModelElement.create(member, "Member"));
            release.references("contains").add(member);
        }
    }

    private static List<Partition> partitionWithReleasesFragmenting(Project project) {
        return new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("releases", "contains")), Set.of("releases")).partition(project);
    }

    // ---- the table ------------------------------------------------------------------------------------------------

    private static void report(List<Skew> arms) {
        System.out.printf("%n== What a partition-scoped read would save =============================%n%n");
        System.out.printf("%-28s %-38s %9s %6s %9s %9s %10s%n",
                "corpus", "cut", "elements", "parts", "largest", "E[loaded]", "effective");
        for (Skew a : arms) {
            System.out.printf("%-28s %-38s %,9d %6d %8.1f%% %8.1f%% %10.2f%n",
                    a.corpus(), a.cut(), a.elements(), a.partitions(),
                    100 * a.largestShare(), 100 * a.expectedFractionLoaded(), a.effectivePartitions());
        }
        System.out.printf("%n  E[loaded] = sum of squared partition shares: the fraction of the project a read of%n");
        System.out.printf("  one uniformly-chosen element loads. effective = 1/E[loaded], the ceiling on the%n");
        System.out.printf("  speed-up. A count of partitions cannot distinguish the last two rows; this can.%n%n");
    }
}
