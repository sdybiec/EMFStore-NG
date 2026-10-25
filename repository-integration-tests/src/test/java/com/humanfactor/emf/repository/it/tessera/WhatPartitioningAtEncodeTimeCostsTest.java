package com.humanfactor.emf.repository.it.tessera;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.partition.ContainmentFragmentingStrategy;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What partitioning at encode time would cost</b> — the figure
 * {@code docs/design/addressable-partition-membership.md} asserts is acceptable and three ledger entries have
 * recorded as unpriced.
 *
 * <h2>The question</h2>
 *
 * FORMAT_5 can carry an assignment and nothing computes one. Computing one means running
 * {@link ContainmentFragmentingStrategy} over the snapshot being written — <b>a second whole-project walk</b>,
 * added to an encode that already walks the project once. The design says that is fine because the partitioner
 * reads through {@code elementForReading} and so does not materialise a lazy project. That answers the
 * <em>residency</em> question and says nothing about the <em>cost</em> one, and they are different: not
 * materialising a project is not the same as not decoding it.
 *
 * <h2>Two arms, because the project being encoded is not always the same kind of project</h2>
 *
 * <ul>
 *   <li><b>eager</b> — an {@code InMemoryProject}, which is what a commit-path snapshot holds. The second walk
 *       is pointer-chasing over a map.</li>
 *   <li><b>lazy</b> — a {@code BlobBackedProject}, which is what a re-encode of a stored version holds (ADR
 *       0017 §5.2). Here every {@code elementForReading} <b>decodes an element out of the blob</b>, so the
 *       second walk is a second decode of the whole project. That is the arm the design's residency argument
 *       does not reach, and the one worth knowing before a caller is wired.</li>
 * </ul>
 *
 * <h2>What is asserted, and what is only reported</h2>
 *
 * Times are reported as <b>ratios inside one run</b> and nothing is asserted about them, per this repository's
 * timing rule: a threshold on one machine's sample is a number pretending to be a claim. What <em>is</em>
 * asserted are the two properties a caller would depend on — that partitioning a lazy project yields the
 * <b>same partitioning</b> as partitioning the eager one, and that it leaves the lazy project <b>lazy</b> (the
 * design's claim, measured here through {@code residentElements()} rather than argued).
 */
class WhatPartitioningAtEncodeTimeCostsTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final LogMessage LOG = new LogMessage("measure", Instant.ofEpochSecond(1), "snapshot");

    /** Sonoteca's shape at a size this container can run: a catalogue of releases, ~29 elements each. */
    private static final int RELEASES = 700;
    private static final int PER_RELEASE = 28;

    private record Timing(String arm, int elements, long encodeNanos, long partitionNanos, int partitions,
                          int residentAfter) {

        double partitionOverEncode() {
            return (double) partitionNanos / encodeNanos;
        }

        double microsPerElement() {
            return partitionNanos / 1_000.0 / elements;
        }
    }

    @Test
    void the_second_walk_is_the_cost_and_the_lazy_arm_is_where_it_lands() {
        Project eager = catalogue();
        Version version = versionOf(eager);
        byte[] blob = CODEC.encode("p", version);

        // Warm both paths before timing either: a first-touch figure would be measuring class loading.
        for (int i = 0; i < 3; i++) {
            CODEC.encode("p", version);
            partition(eager);
            partition(lazyFrom(blob));
        }

        long encodeStart = System.nanoTime();
        CODEC.encode("p", version);
        long encodeNanos = System.nanoTime() - encodeStart;

        // --- eager arm ---
        long eagerStart = System.nanoTime();
        List<Partition> eagerPartitions = partition(eager);
        long eagerNanos = System.nanoTime() - eagerStart;

        // --- lazy arm ---
        BlobBackedProject lazy = lazyFrom(blob);
        assertEquals(0, lazy.residentElements(), "a freshly indexed blob holds nothing yet");
        long lazyStart = System.nanoTime();
        List<Partition> lazyPartitions = partition(lazy);
        long lazyNanos = System.nanoTime() - lazyStart;

        int elements = eagerPartitions.stream().mapToInt(p -> p.members().size()).sum();
        List<Timing> rows = List.of(
                new Timing("eager (InMemoryProject)", elements, encodeNanos, eagerNanos,
                        eagerPartitions.size(), -1),
                new Timing("lazy (BlobBackedProject)", elements, encodeNanos, lazyNanos,
                        lazyPartitions.size(), lazy.residentElements()));
        report(rows, blob.length);

        // --- the two properties a caller would depend on -----------------------------------------------------

        // Same answer either way. If this failed, the cost question would be moot: an assignment computed at
        // re-encode time would disagree with one computed at commit time for the same snapshot.
        assertEquals(summary(eagerPartitions), summary(lazyPartitions),
                "partitioning a lazily-resolved project must yield the partitioning the eager project yields, "
                        + "or an assignment would depend on which arm the encode happened to take");

        // And it leaves the project lazy -- the design's claim, measured rather than argued. This is the whole
        // reason ContainmentFragmentingStrategy reads through elementForReading.
        assertEquals(0, lazy.residentElements(),
                "partitioning promoted " + lazy.residentElements() + " elements into the overlay. The "
                        + "partitioner reads through elementForReading precisely so that computing an "
                        + "assignment does not materialise the project it is about");

        // Anti-vacuity: a project too small, or a cut that made one partition, would make every figure above
        // describe nothing.
        assertTrue(elements >= 10_000, "only " + elements + " elements; too small for the ratio to mean much");
        assertTrue(eagerPartitions.size() >= 100,
                "only " + eagerPartitions.size() + " partitions; the cut has collapsed and the walk being "
                        + "measured is not the walk a real assignment would do");
    }

    /**
     * A blob-backed project over {@code blob}, through the <b>public</b> path a resolve takes —
     * {@code lazySnapshot}, not the package-private index builder. Measuring through the production entry point
     * rather than widening one for a measurement, which would make the figure a property of a visibility change.
     */
    private static BlobBackedProject lazyFrom(byte[] blob) {
        Snapshot snapshot = CODEC.lazySnapshot("p", blob.clone()).orElseThrow();
        // stateOwned(), not state(): state() deep-copies the whole project, which is the ~3.5 MB ADR 0017
        // phase 10 removed from the encoder and would be a second materialisation inside this measurement.
        return (BlobBackedProject) snapshot.stateOwned();
    }

    /** The ids of each partition's members, as a set of sets — comparable across arms, order-independent. */
    private static Set<Set<ModelElementId>> summary(List<Partition> partitions) {
        Set<Set<ModelElementId>> all = new LinkedHashSet<>();
        for (Partition partition : partitions) {
            all.add(new LinkedHashSet<>(partition.members()));
        }
        return all;
    }

    private static List<Partition> partition(Project project) {
        return new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("releases", "contains")), Set.of("releases")).partition(project);
    }

    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(ModelElementId.fromString("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < RELEASES; r++) {
            ModelElementId releaseId = ModelElementId.fromString("release-" + r);
            ModelElement release = ModelElement.create(releaseId, "Release");
            release.setAttribute("title", "release " + r);
            project.addElement(release);
            catalogue.references("releases").add(releaseId);
            for (int m = 0; m < PER_RELEASE; m++) {
                ModelElementId memberId = ModelElementId.fromString("r" + r + "-m" + m);
                ModelElement member = ModelElement.create(memberId, "Track");
                member.setAttribute("title", "track " + m);
                member.setAttribute("seconds", 180 + m);
                project.addElement(member);
                release.references("contains").add(memberId);
            }
        }
        return project;
    }

    private static Version versionOf(Project project) {
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(project, ProjectDigest.of(project)));
    }

    private static void report(List<Timing> rows, int blobBytes) {
        System.out.printf("%n== What partitioning at encode time costs ============================%n%n");
        System.out.printf("  project: %,d elements, %,d partitions, %,d-byte blob%n",
                rows.get(0).elements(), rows.get(0).partitions(), blobBytes);
        System.out.printf("  encode (the walk that already happens): %,.1f ms%n%n",
                rows.get(0).encodeNanos() / 1_000_000.0);
        System.out.printf("%-26s %12s %14s %12s %10s%n",
                "second walk over", "partition", "x the encode", "us/element", "resident");
        for (Timing t : rows) {
            System.out.printf("%-26s %9.1f ms %13.2fx %12.3f %10s%n",
                    t.arm(), t.partitionNanos() / 1_000_000.0, t.partitionOverEncode(), t.microsPerElement(),
                    t.residentAfter() < 0 ? "n/a" : String.valueOf(t.residentAfter()));
        }
        System.out.printf("%n  Read as ratios inside this run, not as absolutes. 'x the encode' is the cost a%n");
        System.out.printf("  snapshot write would gain by computing an assignment; the lazy row is the arm the%n");
        System.out.printf("  design's residency argument does not reach, since not materialising a project is%n");
        System.out.printf("  not the same as not decoding it. 'resident' is the design's claim, measured.%n%n");
    }
}
