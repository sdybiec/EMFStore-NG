package com.humanfactor.emf.repository.model;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ContainmentPolicy}'s per-type question, and the three-step resolution that makes one flat set serve
 * both a published vocabulary and an operator's hand-written line (ADR 0018 phase 3).
 *
 * <p>Every case here is a string-matching question. That is the property §5-B says to protect — <b>the server
 * stays dumb</b> — so these tests are also the record that nothing metamodel-shaped crept into the seam.
 */
class ContainmentPolicyPairFormTest {

    private static final ContainmentPolicy PAIRS = ContainmentPolicy.of(Set.of(
            "ReleaseTrack.audioContents", "Release.tracks", "Artist.recordings"));

    private static final ContainmentPolicy NAMES = ContainmentPolicy.of(Set.of(
            "audioContents", "tracks", "recordings"));

    @Test
    void a_pair_answers_for_the_type_that_declared_it() {
        assertTrue(PAIRS.isContainment("ReleaseTrack", "audioContents"));
        assertTrue(PAIRS.isContainment("Release", "tracks"));
    }

    /**
     * Silence in a precise vocabulary is an answer, and this is the assertion phase 3 exists for.
     *
     * <p>{@code Recording.audioContents} is absent. A policy that fell through to the bare name here would
     * answer {@code true} and reproduce the collapse exactly — the set would be more precise and the behaviour
     * identical.
     */
    @Test
    void and_a_type_the_vocabulary_does_not_name_is_not_containment() {
        assertFalse(PAIRS.isContainment("Recording", "audioContents"),
                "the set qualifies this feature and does not name Recording");
        assertFalse(PAIRS.isContainment("Release", "audioContents"));
    }

    /** A feature nothing declares at all is not containment, with or without a type. */
    @Test
    void and_an_undeclared_feature_is_not_containment() {
        assertFalse(PAIRS.isContainment("Recording", "nothing-declares-this"));
        assertFalse(PAIRS.isContainment("nothing-declares-this"));
    }

    /**
     * The collapsed question still collapses, because that is what a caller with no type is asking.
     *
     * <p>A pair-form set must answer the one-argument form too: the integrity constraints' messages, the
     * operator surface and every pre-phase-3 caller use it, and it has to mean what it always meant — any type
     * declares it.
     */
    @Test
    void the_one_argument_form_answers_from_the_pairs() {
        assertTrue(PAIRS.isContainment("audioContents"), "some type declares it, which is the collapsed answer");
        assertTrue(PAIRS.isContainment("tracks"));
        assertFalse(PAIRS.isContainment("audioContent"), "and it is not a prefix match");
    }

    /**
     * A null type falls back to the collapse — the trap ADR 0018 §5-B names.
     *
     * <p>An exact pair match against a null type answers "not containment", which strands a child outside its
     * parent's delete closure. Over-owning is the safe direction, so the null case is written to take it.
     */
    @Test
    void a_null_type_takes_the_collapsed_answer_and_not_the_exact_one() {
        assertTrue(PAIRS.isContainment(null, "audioContents"),
                "null means unknown, and unknown must over-own rather than strand");
        assertFalse(PAIRS.isContainment(null, "nothing-declares-this"),
                "but unknown does not invent containment for a feature nothing declares");
    }

    /**
     * An operator's bare-name line keeps answering for every type, coarsely.
     *
     * <p>ADR 0018 §6.5 retains option A here deliberately: {@code vellum.soft-conflicts.containment-features}
     * is hand-written and cannot carry pairs, so a set of bare names must behave exactly as it did before phase
     * 3 — including for the type-qualified question, which it answers by ignoring the type.
     */
    @Test
    void a_bare_name_set_answers_for_any_type() {
        assertTrue(NAMES.isContainment("ReleaseTrack", "audioContents"));
        assertTrue(NAMES.isContainment("Recording", "audioContents"),
                "an operator cannot express the distinction, so the coarse answer stands");
        assertTrue(NAMES.isContainment(null, "audioContents"));
        assertFalse(NAMES.isContainment("Recording", "nothing-declares-this"));
    }

    /**
     * A mixed set resolves per feature, so one qualified feature does not make the others precise.
     *
     * <p>Worth pinning because the alternative — "any pair anywhere means the whole set is precise" — would
     * silently turn an operator's remaining bare names into not-containment, which is the fail-open direction.
     */
    @Test
    void a_mixed_set_resolves_per_feature() {
        ContainmentPolicy mixed = ContainmentPolicy.of(Set.of("ReleaseTrack.audioContents", "tracks"));

        assertTrue(mixed.isContainment("ReleaseTrack", "audioContents"));
        assertFalse(mixed.isContainment("Recording", "audioContents"), "qualified: silence is an answer");
        assertTrue(mixed.isContainment("Anything", "tracks"), "unqualified: the coarse answer still applies");
    }

    /**
     * A bare name beside the pairs for the SAME feature does not undo the precision.
     *
     * <h2>The step this pins, and why its absence was invisible</h2>
     * The resolution order's middle step — a feature the set qualifies is not containment for a type the set
     * does not name — changes an answer in exactly one situation: when both spellings of one feature are
     * present. For a pure-pair set, removing the step falls through to a bare lookup that fails anyway, so the
     * behaviour is identical; for a mixed set qualifying <em>different</em> features, likewise.
     *
     * <p>That is not a hypothesis. Deleting the step left every other test in this class green, and
     * {@code ContainmentCollapse}'s own javadoc had already asserted this was the case the step protects —
     * documented, reasoned about, and unguarded. So the guard is here.
     *
     * <p>The situation is reachable the moment anyone concatenates a published vocabulary with an operator's
     * configured names, which is a plausible thing to try and is why "do not publish both spellings" is written
     * down rather than assumed.
     */
    @Test
    void a_bare_name_beside_the_pairs_for_one_feature_does_not_restore_the_collapse() {
        ContainmentPolicy both = ContainmentPolicy.of(Set.of("ReleaseTrack.audioContents", "audioContents"));

        assertTrue(both.isContainment("ReleaseTrack", "audioContents"), "the pair still answers");
        assertFalse(both.isContainment("Recording", "audioContents"),
                "the bare name must not match every type once the feature is qualified -- that is the collapse");
        assertTrue(both.isContainment("audioContents"), "and the collapsed question is unaffected");
    }

    /**
     * A policy written before phase 3 answers the new question by collapsing, rather than failing to compile.
     *
     * <p>{@code isContainment(String type, String feature)} is a default for this reason: a lambda, a test
     * predicate or a third-party policy keeps working and keeps its exact previous behaviour. If it were
     * abstract, every such implementation would have had to invent an answer, and the obvious invention —
     * exact match on a set it does not have — is the fail-open one.
     */
    @Test
    void a_policy_that_predates_the_pair_form_still_answers_it() {
        ContainmentPolicy legacy = feature -> feature.equals("chapters");

        assertTrue(legacy.isContainment("Book", "chapters"), "the collapsed answer, which is the safe one");
        assertTrue(legacy.isContainment(null, "chapters"));
        assertFalse(legacy.isContainment("Book", "author"));
    }

    /** {@link ContainmentPolicy#defaults()} declares nothing, in either form. */
    @Test
    void the_neutral_policy_declares_nothing_in_either_form() {
        assertFalse(ContainmentPolicy.defaults().isContainment("anything"));
        assertFalse(ContainmentPolicy.defaults().isContainment("Book", "chapters"));
        assertFalse(ContainmentPolicy.defaults().isContainment(null, "chapters"));
    }

    /**
     * A dotted feature name is not mistaken for a pair in a way that loses the declaration.
     *
     * <p>The split is on the last dot, so {@code A.B.c} qualifies feature {@code c} on type {@code A.B}. A
     * feature name containing a dot is not something either metamodel language permits — both restrict
     * identifiers — so this pins the parse rather than claiming such a name is supported.
     */
    @Test
    void the_split_is_on_the_last_dot() {
        ContainmentPolicy nested = ContainmentPolicy.of(Set.of("outer.Inner.parts"));

        assertTrue(nested.isContainment("outer.Inner", "parts"));
        assertTrue(nested.isContainment("parts"), "and the collapsed question still finds it");
        assertFalse(nested.isContainment("Inner", "parts"));
    }
}
