package com.humanfactor.emf.repository.partition;

import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The failure ADR 0018 exists for, reproduced and then fixed by the key — phase 3's payoff.
 *
 * <h2>Why this test and not another unit test of the policy</h2>
 * The policy's own tests say what {@code isContainment(type, feature)} answers. They cannot say that the answer
 * reaches the partitioner, and the partitioner is where the 900 duplicated elements appeared. ADR 0018 §1 is a
 * statement about <em>partitions</em>, so the thing to assert is a partitioning: the same project, the same
 * strategy, two policies, and an element that is in two partitions under one and one under the other.
 *
 * <p>The first assertion is the characterisation test that used to live in a downstream embedder. §7 of the ADR
 * objects to that on principle — "an embedder's characterisation test makes one application responsible for a
 * library invariant and leaves every other client unguarded" — so it is here, over the library's own types.
 *
 * <h2>The shape, from §1</h2>
 * {@code Release → ReleaseTrack → AudioContent} is the real ownership. {@code Artist → Recording} is the other
 * aggregate, and {@code Recording.audioContents} is a plain <b>cross-reference</b> that happens to reuse the
 * containment name. A name-keyed policy walks it as owning, so the {@code AudioContent} joins the Artist
 * partition as well as the Release one.
 */
class TypeKeyedContainmentStopsTheOverlapTest {

    private final ModelElementId release = ModelElementId.fromString("release");
    private final ModelElementId track = ModelElementId.fromString("track");
    private final ModelElementId audio = ModelElementId.fromString("audio");
    private final ModelElementId artist = ModelElementId.fromString("artist");
    private final ModelElementId recording = ModelElementId.fromString("recording");

    private InMemoryProject sonoteca() {
        InMemoryProject p = new InMemoryProject();

        ModelElement releaseElement = ModelElement.create(release, "Release");
        releaseElement.references("tracks").add(track);
        ModelElement trackElement = ModelElement.create(track, "ReleaseTrack");
        trackElement.references("audioContents").add(audio); // real containment
        ModelElement audioElement = ModelElement.create(audio, "AudioContent");

        ModelElement artistElement = ModelElement.create(artist, "Artist");
        artistElement.references("recordings").add(recording);
        ModelElement recordingElement = ModelElement.create(recording, "Recording");
        recordingElement.references("audioContents").add(audio); // a CROSS-reference reusing the name

        for (ModelElement e : List.of(releaseElement, trackElement, audioElement, artistElement,
                recordingElement)) {
            p.addElement(e);
        }
        return p;
    }

    /** Everything the partitioner is given, minus the policy. */
    private List<Partition> partitionWith(ContainmentPolicy policy) {
        return new ContainmentFragmentingStrategy(policy, Set.of()).partition(sonoteca());
    }

    private static Set<ModelElementId> rootsHolding(List<Partition> partitions, ModelElementId member) {
        Set<ModelElementId> roots = new LinkedHashSet<>();
        for (Partition partition : partitions) {
            if (partition.members().contains(member)) {
                roots.add(partition.root());
            }
        }
        return roots;
    }

    /**
     * The defect, with a name-keyed policy: one element, two partitions.
     *
     * <p>This is the state the embedder's suite found at 900 elements. Asserted here so the fix below is a
     * measured change rather than a claim, and so the day somebody reverts the key this test says what broke.
     */
    @Test
    void a_name_keyed_policy_puts_one_element_in_two_partitions() {
        ContainmentPolicy byName = ContainmentPolicy.of(Set.of("tracks", "audioContents", "recordings"));

        Set<ModelElementId> roots = rootsHolding(partitionWith(byName), audio);

        assertEquals(Set.of(release, artist), roots,
                "the cross-reference is walked as containment, so the Artist aggregate claims the AudioContent too");
    }

    /**
     * The fix: the same project and strategy, a policy keyed per owning type, one partition.
     *
     * <p>{@code ReleaseTrack.audioContents} owns; {@code Recording.audioContents} is absent from the vocabulary
     * and therefore not containment — which is the half of the resolution order that does the work. A set that
     * also carried the bare name would answer {@code true} for both and change nothing.
     */
    @Test
    void and_a_type_keyed_policy_puts_it_in_one() {
        ContainmentPolicy byType = ContainmentPolicy.of(Set.of(
                "Release.tracks", "ReleaseTrack.audioContents", "Artist.recordings"));

        Set<ModelElementId> roots = rootsHolding(partitionWith(byType), audio);

        assertEquals(Set.of(release), roots,
                "only the aggregate that really contains it may claim it");
    }

    /**
     * Disjointness over the whole project, not only over the one element.
     *
     * <p>The assertion above names {@code audio} because that is the element §1 is about. This one makes the
     * stronger claim the partitioner is supposed to satisfy, so a fix that moved the overlap somewhere else
     * rather than removing it would fail here.
     */
    @Test
    void and_no_element_is_in_two_partitions_at_all() {
        ContainmentPolicy byType = ContainmentPolicy.of(Set.of(
                "Release.tracks", "ReleaseTrack.audioContents", "Artist.recordings"));

        List<Partition> partitions = partitionWith(byType);
        Set<ModelElementId> seen = new LinkedHashSet<>();
        for (Partition partition : partitions) {
            for (ModelElementId member : partition.members()) {
                assertTrue(seen.add(member),
                        () -> member + " is in two partitions: " + partitions);
            }
        }
        assertEquals(5, seen.size(), "and every element is in one");
    }

    /**
     * A null type keeps the old, over-owning answer rather than silently losing the containment.
     *
     * <p>{@code ModelElement.type()} may be null, and an exact pair match against null would answer "not
     * containment" — stranding children. ADR 0018 §5-B names this as the trap, so it is asserted at the level
     * that would suffer from it: a project of untyped elements still partitions by containment.
     */
    @Test
    void an_untyped_element_still_has_its_containment_walked() {
        InMemoryProject untyped = new InMemoryProject();
        ModelElement parent = ModelElement.create(release, null);
        parent.references("tracks").add(track);
        untyped.addElement(parent);
        untyped.addElement(ModelElement.create(track, null));

        ContainmentPolicy byType = ContainmentPolicy.of(Set.of("Release.tracks"));
        List<Partition> partitions = new ContainmentFragmentingStrategy(byType, Set.of()).partition(untyped);

        assertEquals(1, partitions.size(),
                () -> "a null type must fall back to the collapsed answer, not lose the edge: " + partitions);
        assertEquals(Set.of(release, track), partitions.get(0).members());
    }
}
