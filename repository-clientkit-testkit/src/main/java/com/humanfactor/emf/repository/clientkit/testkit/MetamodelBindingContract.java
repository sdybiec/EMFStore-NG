package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.validate.ModelValidator;

import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link MetamodelBinding} family must satisfy (ADR 0011 conformance TCK).
 *
 * <h2>Why this exists</h2>
 * Three families ship — EMF, JSON-LD and Rubric — each implementing this seam and its
 * {@code MetamodelBindingProvider}, and each was verified by <b>its own hand-written test</b>. That is the shape this
 * repository has been bitten by before: PROD-04's drain gate was written three times as three hand-written lists, and
 * each was exactly as complete as whoever wrote it. Here the three happened to agree on the core invariants, which is
 * luck rather than structure — nobody could have said so without reading all three, a fourth family would inherit
 * none of it, and {@code SeamContractCoverageTest} could not see the seam at all because it had no contract to
 * compare against.
 *
 * <h2>What a family supplies</h2>
 * A {@link #binding()}, its {@link #provider()}, and one {@link #model()} of its framework's representation. A
 * family whose binding contributes
 * a {@link MetamodelBinding#validator() validator} must also supply a {@link #conformingProject()}; that is asserted
 * rather than skipped, because a contract a family can satisfy by supplying nothing is the failure this whole file
 * is about.
 *
 * @param <M> the framework's in-memory model representation
 */
public abstract class MetamodelBindingContract<M> {

    /** The binding under test — the same instance each call, built over {@link #model()}'s metamodel. */
    protected abstract MetamodelBinding<M> binding();

    /** One model of this framework's representation, for the per-model members. May be {@code null} if unused. */
    protected abstract M model();

    /** The provider that ships with this family — the one {@code ServiceLoader} discovers and that rebuilds bindings. */
    protected abstract MetamodelBindingProvider provider();

    /** The family name, read from the provider rather than restated, so the two cannot disagree. */
    private String framework() {
        return provider().framework();
    }

    /**
     * A {@code Project} that conforms to this binding's metamodel. Required only of a family whose binding
     * contributes a validator; the default is {@code null}, and a family that has a validator and leaves it null
     * fails {@link #aContributedValidatorPassesAConformingProject()} rather than silently skipping it.
     */
    protected Project conformingProject() {
        return null;
    }

    /**
     * The seam's own stated invariant — {@code metamodelId()} is "equal to {@code mapper().metamodelId()}" — which,
     * before this contract, three separate tests each asserted by hand.
     */
    @Test
    void theBindingAndItsMapperAgreeOnTheMetamodelId() {
        assertNotNull(binding().metamodelId(), "a binding must know which metamodel it materialises");
        assertEquals(binding().metamodelId(), binding().mapper().metamodelId(),
                "the binding's id and its mapper's id are documented as the same id; a client resolving one and "
                        + "publishing under the other silently splits a metamodel in two");
    }

    /**
     * The mapper declares a content-type that is this family's, and that agrees with the metamodel id.
     *
     * <p>The scheme has to be the family's own. Every family's models were previously either labelled {@code emf:}
     * or — for a family that stamped nothing, which was every family but one — labelled nothing at all, and a
     * project with no content-type and no metamodel id publishes no metamodel and resolves no binding. It does not
     * fail; it does nothing, and the identifier check below is what stops a family answering with a bare id that
     * {@link ContentType#parse} would read back as EMF.
     */
    @Test
    void theMapperDeclaresThisFamilysContentType() {
        ContentType contentType = binding().mapper().contentType();
        assertNotNull(contentType, "a mapper must say what its models are, or a project of them records nothing");
        assertEquals(binding().metamodelId(), contentType.identifier(),
                "the content-type's identifier is the metamodel id — the same fact generalised, not a second one");
        assertEquals(ContentType.SCHEME_EMF.equals(framework()), ContentType.SCHEME_EMF.equals(contentType.scheme()),
                framework() + " declares scheme '" + contentType.scheme() + "'. The EMF scheme belongs to the EMF "
                        + "family and to no other: it is what ContentType.parse falls back to for a bare id, so a "
                        + "family that answers with it is indistinguishable from one that never declared itself, and "
                        + "a reader is told to interpret its models with the wrong framework");
        assertTrue(!contentType.scheme().isBlank(), "a scheme names the family and cannot be blank");
        assertEquals(contentType.format(), ContentType.parse(contentType.format()).format(),
                "the declared content-type must survive a parse round trip, or what is recorded is not what was said");
    }

    /**
     * Fidelity and the recorder agree. The seam defines them as one fact stated twice — a
     * {@link ChangeFidelity#LIVE_RECORDER} binding offers a recorder, a {@link ChangeFidelity#SNAPSHOT_DIFF} one does
     * not — and a binding that disagreed with itself would send a consumer down the wrong change-capture path.
     */
    @Test
    void changeFidelityMatchesWhetherALiveRecorderIsOffered() {
        ChangeFidelity fidelity = binding().changeFidelity();
        assertNotNull(fidelity, "every binding declares a change-capture fidelity");
        boolean recorder = binding().liveRecorder(model()).isPresent();
        assertEquals(fidelity == ChangeFidelity.LIVE_RECORDER, recorder,
                "fidelity says " + fidelity + " but liveRecorder is " + (recorder ? "present" : "empty")
                        + "; a consumer picks its capture path from the first and uses the second");
    }

    /** Every per-model member answers for a model rather than throwing — empty is an answer, an exception is not. */
    @Test
    void thePerModelMembersAnswerRatherThanThrow() {
        assertNotNull(binding().liveRecorder(model()), "liveRecorder returns an Optional, never null");
        assertNotNull(binding().conflictPolicy(model()), "conflictPolicy returns an Optional, never null");
        assertNotNull(binding().metamodelArtifact(), "metamodelArtifact returns an Optional, never null");
        assertNotNull(binding().validator(), "validator returns an Optional, never null");
        assertNotNull(binding().containmentPolicy(), "containmentPolicy returns an Optional, never null");
        assertNotNull(binding().singleValuedOpposites(), "singleValuedOpposites returns a Set, never null");
    }

    /**
     * The single-valued opposite names are usable as the lookup a conflict detector performs on them, and never
     * null.
     *
     * <p>Deliberately weak in the same way {@link #aContributedContainmentPolicyAnswersForAnyFeatureName()} is,
     * and for a different reason: this member <em>is</em> enumerable, but which names a metamodel declares is
     * that family's business and is asserted in its own tests ({@code OppositeMetadataTest} for EMF). What a
     * cross-family contract can require is that the set exists, tolerates a membership question for a name no
     * metamodel declared, and answers <b>false</b> for it — because the consumer
     * ({@code FineGrainedConflictStrategy}) asks about the feature names it finds in recorded <em>operations</em>,
     * not the ones the schema declared, and this overlay only ever <em>raises</em> severity. A set that answered
     * true for an unknown name would invent a hard conflict on data the schema never described.
     *
     * <p>An empty set is a legitimate answer and means the overlay grades nothing — the default for any family
     * with no schema to read.
     */
    @Test
    void theSingleValuedOppositesAnswerForAnyFeatureName() {
        Set<String> opposites = binding().singleValuedOpposites();
        assertDoesNotThrow(() -> opposites.contains("a-feature-this-metamodel-never-declared"),
                framework() + "'s opposite set must answer a membership question for a name it has not seen");
        assertFalse(opposites.contains("a-feature-this-metamodel-never-declared"),
                "and an undeclared feature is not a single-valued opposite: this overlay raises severity, so a "
                        + "false positive here invents a hard conflict nobody can act on");
    }

    /**
     * A contributed containment policy answers for any feature name without throwing, including names its
     * metamodel never declared.
     *
     * <p>Deliberately weak, and the reason is that {@link ContainmentPolicy} is a <em>predicate</em>: it can be
     * asked about a name but not enumerated, so this contract cannot check that a family derived the right set —
     * only that what it derived is usable. Which names each metamodel declares is that family's own business and
     * is asserted in its own tests ({@code EcoreContainmentPolicyTest}, {@code RubricContainmentPolicyTest}).
     *
     * <p>What it does catch is the shape that would otherwise reach a caller: a policy that throws on an unknown
     * feature. Every consumer asks about names it found in the <em>data</em> — a delete walks whatever edges an
     * element holds — so a policy that only tolerates declared names would fail on the first element carrying an
     * undeclared feature, which is a case the neutral engine explicitly allows.
     */
    @Test
    void aContributedContainmentPolicyAnswersForAnyFeatureName() {
        Optional<ContainmentPolicy> policy = binding().containmentPolicy();
        if (policy.isEmpty()) {
            return; // a family that cannot answer by feature name — see MetamodelBinding#containmentPolicy
        }
        ContainmentPolicy containment = policy.orElseThrow();
        assertDoesNotThrow(() -> containment.isContainment("a-feature-this-metamodel-never-declared"),
                framework() + "'s containment policy must answer for a name it has not seen: a consumer asks "
                        + "about the features the DATA holds, not the ones the schema declared");
        assertFalse(containment.isContainment("a-feature-this-metamodel-never-declared"),
                "and an undeclared feature is not containment");
    }

    /**
     * And it answers the per-type question, which ADR 0018 phase 3 added as a default on the seam.
     *
     * <p>Part of the contract rather than of one binding, because the default makes it answerable by every
     * policy that ever existed: an implementation with no type-awareness collapses to the one-argument answer.
     * So the obligation is not "be precise" — a family may be unable to — it is <b>answer at all</b>, and
     * answer in the safe direction for an unknown type.
     *
     * <p>The null case is the one worth a contract clause. {@code ModelElement.type()} may be null, and an
     * implementation that exact-matched a null type would report <em>not containment</em> for an edge it owns,
     * stranding children outside their parent's delete closure. A binding whose policy fails this is wrong in
     * the direction that loses data rather than the direction that over-keeps it.
     */
    @Test
    void andAContributedContainmentPolicyAnswersThePerTypeQuestion() {
        Optional<ContainmentPolicy> policy = binding().containmentPolicy();
        if (policy.isEmpty()) {
            return; // see above
        }
        ContainmentPolicy containment = policy.orElseThrow();

        assertDoesNotThrow(() -> containment.isContainment("SomeType", "a-feature-this-metamodel-never-declared"),
                framework() + "'s containment policy must answer the (type, feature) question too");
        assertFalse(containment.isContainment("SomeType", "a-feature-this-metamodel-never-declared"),
                "an undeclared feature is not containment for any type");
        assertDoesNotThrow(() -> containment.isContainment(null, "a-feature-this-metamodel-never-declared"),
                "a null type is the documented unknown, not an error");
        assertFalse(containment.isContainment(null, "a-feature-this-metamodel-never-declared"),
                "and unknown does not invent containment for a feature nothing declares");
    }

    /**
     * A distributed artifact describes the binding that produced it. Empty is legitimate — a JSON-LD
     * {@code @context} travels as the bare id — but a <em>present</em> one whose id disagreed with the binding's, or
     * whose bytes were empty, would be published to the catalog under a key no peer can resolve it by.
     */
    @Test
    void aPublishedArtifactCarriesThisBindingsIdAndItsBytes() {
        Optional<MetamodelArtifact> artifact = binding().metamodelArtifact();
        if (artifact.isEmpty()) {
            return; // a framework whose metamodel needs no separate blob
        }
        assertEquals(binding().metamodelId(), artifact.orElseThrow().metamodelId(),
                "the artifact is published under the binding's metamodel id and fetched back by it");
        assertNotNull(artifact.orElseThrow().format(), "a provider recognises what it can parse by the format");
        assertFalse(artifact.orElseThrow().bytes().length == 0,
                "an empty artifact publishes successfully and reconstructs nothing");
    }

    /**
     * The family is reachable the way a consumer reaches it: {@code ServiceLoader}, through
     * {@link MetamodelBindings#serviceLoaded()}. A provider whose {@code META-INF/services} entry is missing or
     * misspelled compiles, unit-tests green, and resolves to nothing at runtime.
     */
    @Test
    void theFamilyIsDiscoverableThroughServiceLoader() {
        MetamodelBindings registry = MetamodelBindings.serviceLoaded();
        assertTrue(registry.frameworks().contains(framework()),
                "the " + framework() + " provider must be registered via META-INF/services; discovered: "
                        + registry.frameworks());

        Optional<MetamodelBinding<?>> resolved = binding().metamodelArtifact()
                .flatMap(registry::forMetamodel)
                .or(() -> registry.forId(binding().metamodelId()));
        assertTrue(resolved.isPresent(),
                "a binding must be resolvable the way it is distributed — from its artifact when it publishes one, "
                        + "else from its bare id. Neither worked for " + framework());
        assertEquals(binding().metamodelId(), resolved.orElseThrow().metamodelId());
    }

    /**
     * A contributed validator accepts a model that conforms. The negative direction is a family's own business — the
     * rules differ per framework — but "the validator this binding hands out actually runs, and does not reject a
     * conforming model" is the same claim for all of them, and is the one that catches a validator wired to the
     * wrong schema.
     */
    @Test
    void aContributedValidatorPassesAConformingProject() {
        Optional<ModelValidator> validator = binding().validator();
        if (validator.isEmpty()) {
            return; // ADR 0013 is opt-in per family; empty is the documented default
        }
        Project conforming = conformingProject();
        assertNotNull(conforming,
                framework() + "'s binding contributes a validator, so this contract needs a conforming project to "
                        + "run it against. Override conformingProject() — a validator checked against nothing is "
                        + "the exact hole this contract was written to close.");
        assertEquals(java.util.List.of(), validator.orElseThrow().validate(conforming),
                "a project that conforms to this binding's metamodel must produce no violations");
    }

    /**
     * The provider rebuilds this binding the way the binding is actually distributed — from its artifact when it
     * publishes one, from its bare id when it does not. This is the round trip that makes a metamodel portable at
     * all, and each family asserted its own half of it before this contract existed.
     */
    @Test
    void theProviderRebuildsThisBindingTheWayItIsDistributed() {
        Optional<MetamodelBinding<?>> rebuilt = binding().metamodelArtifact()
                .flatMap(artifact -> provider().bind(artifact))
                .or(() -> provider().bind(binding().metamodelId()));
        assertTrue(rebuilt.isPresent(),
                framework() + "'s provider must rebuild its own binding: from the artifact it publishes, or from "
                        + "the bare id when it publishes none. Neither route worked.");
        assertEquals(binding().metamodelId(), rebuilt.orElseThrow().metamodelId(),
                "a rebuilt binding materialises the same metamodel, or a peer resolves the wrong schema");
    }

    /**
     * The formats a provider declares are the formats it actually reads, and a family that distributes an artifact
     * declares the artifact's own format.
     *
     * <p>{@link MetamodelBindings#forDefinition} offers downloaded bytes to each provider under each format it
     * claims, so a family that publishes an artifact and forgets to declare its format is unreachable on the way
     * back in — it publishes a definition no peer can turn into a binding. That is the inbound direction's whole
     * failure mode, and it is silent: publishing keeps working.
     */
    @Test
    void theDeclaredFormatsCoverWhatThisFamilyDistributes() {
        Optional<MetamodelArtifact> artifact = binding().metamodelArtifact();
        if (artifact.isEmpty()) {
            assertTrue(provider().formats().isEmpty(),
                    framework() + " distributes no artifact, so it should declare no formats to parse: "
                            + provider().formats());
            return;
        }
        assertTrue(provider().formats().contains(artifact.orElseThrow().format()),
                framework() + " publishes artifacts in format '" + artifact.orElseThrow().format() + "' but its "
                        + "provider declares " + provider().formats() + "; a peer downloading that definition would "
                        + "never be offered it, so the family is publish-only");
    }

    /**
     * A definition downloaded from a server — an id and bytes, no format tag, which is all the server carries —
     * resolves back to this family's binding.
     */
    @Test
    void aDownloadedDefinitionResolvesBackToThisBinding() {
        Optional<MetamodelArtifact> artifact = binding().metamodelArtifact();
        if (artifact.isEmpty()) {
            return; // a bare-id framework has no definition to download; forId covers it
        }
        Optional<MetamodelBinding<?>> resolved = new MetamodelBindings(java.util.List.of(provider()))
                .forDefinition(binding().metamodelId(), artifact.orElseThrow().bytes());
        assertTrue(resolved.isPresent(),
                framework() + "'s own published definition must rebuild into a binding; without that the family can "
                        + "publish a metamodel and no peer can use it");
        assertEquals(binding().metamodelId(), resolved.orElseThrow().metamodelId());
    }

    /** The binding is a value, not a factory: repeated reads return the same collaborators. */
    @Test
    void theBindingIsStableAcrossReads() {
        assertSame(binding().mapper(), binding().mapper(),
                "mapper() is read on every projection; a fresh instance per call would quietly discard any state "
                        + "a family keeps in it");
        assertEquals(binding().metamodelId(), binding().metamodelId());
        assertEquals(binding().changeFidelity(), binding().changeFidelity());
    }
}
