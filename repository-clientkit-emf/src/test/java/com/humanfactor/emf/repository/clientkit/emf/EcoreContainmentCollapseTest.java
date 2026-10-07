package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ContainmentCollapse;

import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The collapse audit: a name used for both containment and a cross-reference is reported, and the ones that will
 * duplicate an element are separated from the ones that will not (ADR 0018 phase 1).
 *
 * <h2>The corpus, and what it is and is not</h2>
 * ADR 0018 §8 asks for "the embedder's five tolerated cases as the test corpus". Those live in a downstream
 * metamodel this repository does not have, so what is built here is the <b>shape</b> of that history rather than
 * its content: five names each used for both a containment and a cross-reference and harmless, plus the sixth
 * that broke the embedder's suite. Said plainly because it bounds the claim — this proves the discrimination
 * works on the two shapes, not that it reproduces Sonoteca's verdicts.
 *
 * <p>The sixth is modelled on ADR 0018 §1 directly: {@code ReleaseTrack.audioContents} is containment,
 * {@code Recording.audioContents} is a plain cross-reference to the same type, and an {@code AudioContent} is
 * therefore owned by a {@code Release} while also being pulled into an {@code Artist}. Two partitions, one
 * element.
 *
 * <p>The five tolerated ones differ in exactly one respect, which is the whole of §5-D: their cross-reference
 * targets are never the object of real containment, so they sit at the project root and over-owning moves them
 * into one partition instead of two.
 */
class EcoreContainmentCollapseTest {

    private static final EcoreFactory F = EcoreFactory.eINSTANCE;

    @Test
    void a_clean_metamodel_reports_nothing() {
        EPackage clean = EcoreFactory.eINSTANCE.createEPackage();
        clean.setName("clean");
        clean.setNsURI("urn:clean");
        EClass child = named(clean, "Child");
        EClass parent = named(clean, "Parent");
        containment(parent, "children", child);

        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(clean);

        assertTrue(collapse.isEmpty(), () -> "nothing is reused here, but got " + collapse.collisions());
        assertEquals("no feature name is both containment and a cross-reference into another aggregate",
                collapse.explain());
    }

    @Test
    void the_dangerous_shape_is_reported_with_both_declarations_named() {
        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(sonotecaShaped());

        List<ContainmentCollapse.Collision> dangerous = collapse.dangerous();
        assertEquals(1, dangerous.size(), () -> "expected exactly the sixth case, got " + dangerous);

        ContainmentCollapse.Collision audio = dangerous.get(0);
        assertEquals("audioContents", audio.feature());
        assertEquals("ReleaseTrack", audio.containmentOwner());
        assertEquals("Recording", audio.crossReferenceOwner());
        assertEquals("AudioContent", audio.crossReferenceTarget());
        assertTrue(audio.pointsIntoAnotherAggregate());

        // The message is the deliverable for a client's assertion failure, so it has to name the mechanism.
        String explained = collapse.explain();
        assertTrue(explained.contains("audioContents") && explained.contains("ReleaseTrack")
                        && explained.contains("Recording") && explained.contains("second partition"),
                () -> "the explanation must name both declarations and the consequence: " + explained);
    }

    /**
     * The five that a green suite tolerated, still reported but not as dangerous.
     *
     * <p>This is the assertion that makes the audit worth having rather than just loud. An audit that flagged
     * every reused name would have fired on all six in the embedder's metamodel — five of them for years, with
     * nothing wrong — and an alarm that cries six times for one real fault is one a team turns off.
     */
    @Test
    void the_five_tolerated_names_are_reported_and_not_dangerous() {
        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(sonotecaShaped());

        assertEquals(5, collapse.tolerated().size(),
                () -> "expected the five harmless reuses, got " + collapse.tolerated());
        assertEquals(6, collapse.collisions().size(),
                () -> "all six reuses must be reported, not only the dangerous one: " + collapse.collisions());
        assertTrue(collapse.tolerated().stream().noneMatch(ContainmentCollapse.Collision::pointsIntoAnotherAggregate));
    }

    /**
     * The subtype half, which is the one a plainer implementation gets wrong.
     *
     * <p>A cross-reference typed at a supertype can still hold the owned subclass, so testing the declared type
     * alone would call this tolerated. There is no declaration of {@code Item} containment anywhere — only
     * {@code AudioContent} is contained — and {@code Recording.items} is typed {@code Item}.
     */
    @Test
    void a_cross_reference_typed_at_a_supertype_of_an_owned_class_is_dangerous() {
        EPackage pkg = F.createEPackage();
        pkg.setName("sub");
        pkg.setNsURI("urn:sub");
        EClass item = named(pkg, "Item");
        EClass owned = named(pkg, "OwnedItem");
        owned.getESuperTypes().add(item);
        EClass parent = named(pkg, "Parent");
        EClass referrer = named(pkg, "Referrer");
        containment(parent, "items", owned);     // only the subclass is ever contained
        crossReference(referrer, "items", item); // but the cross-reference is typed at the supertype

        List<ContainmentCollapse.Collision> dangerous = EcoreContainmentPolicy.collapse(pkg).dangerous();

        assertEquals(1, dangerous.size(),
                () -> "a reference typed Item can hold the contained OwnedItem, so this duplicates: " + dangerous);
        assertEquals("Item", dangerous.get(0).crossReferenceTarget());
    }

    /**
     * The audit sees exactly what the policy sees, including containment inherited from outside the scan.
     *
     * <h2>What the first version of this test failed to catch</h2>
     * It put the supertype in the same {@code EPackage} and asserted agreement — and switching the audit from
     * {@code getEAllReferences()} to {@code getEReferences()} left it green, because the declaring supertype was
     * itself in the scanned list and reported the containment on its own behalf. The guard passed under exactly
     * the mutant it was named for.
     *
     * <p>The difference only bites when the declaring class is <b>not</b> in the packages handed to the scan,
     * which is the ordinary case for a metamodel extending a shared base package. Here {@code Derived} is
     * scanned and its supertype {@code ExternalBase} is not, so the inherited containment is visible only
     * through {@code getEAllReferences()}. {@link EcoreContainmentPolicy#featuresOf} reads it that way and
     * collapses the name; if the audit read it the other way it would report no collision for a name the policy
     * is collapsing — a silent divergence between the collapse and the report about the collapse.
     */
    @Test
    void the_audit_and_the_policy_agree_about_containment_inherited_from_outside_the_scan() {
        EPackage external = F.createEPackage();
        external.setName("external");
        external.setNsURI("urn:external");
        EClass child = named(external, "Child");
        EClass externalBase = named(external, "ExternalBase");
        containment(externalBase, "kids", child);

        EPackage scanned = F.createEPackage();
        scanned.setName("scanned");
        scanned.setNsURI("urn:scanned");
        EClass derived = named(scanned, "Derived");
        derived.getESuperTypes().add(externalBase); // the containment arrives by inheritance, from outside
        EClass referrer = named(scanned, "Referrer");
        crossReference(referrer, "kids", child);

        // Only `scanned` is handed over, which is the point: the declaration lives one package away.
        assertTrue(EcoreContainmentPolicy.of(scanned).isContainment("kids"),
                "the policy reads getEAllReferences(), so the inherited containment collapses onto the name");
        List<ContainmentCollapse.Collision> collisions = EcoreContainmentPolicy.collapse(scanned).collisions();
        assertEquals(1, collisions.size(),
                () -> "so the audit must see the same declaration and report the collision: " + collisions);
        assertEquals("Derived", collisions.get(0).containmentOwner(),
                "named against the scanned class that inherits it, which is the class the policy saw");
    }

    /** A containment and a cross-reference sharing a name on the *same* class is still a collision. */
    @Test
    void and_the_two_declarations_may_live_on_one_class() {
        EPackage pkg = F.createEPackage();
        pkg.setName("same");
        pkg.setNsURI("urn:same");
        EClass thing = named(pkg, "Thing");
        EClass other = named(pkg, "Other");
        containment(thing, "links", other);
        // EMF permits two references with one name on one class; the policy keys on the name, so it collapses them.
        crossReference(thing, "links", other);

        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(pkg);

        assertEquals(1, collapse.collisions().size(), () -> "one name, two declarations: " + collapse.collisions());
        assertTrue(collapse.dangerous().size() == 1,
                () -> "Other is contained by Thing.links, so the cross-reference duplicates it: " + collapse);
    }

    /**
     * Six names reused, five harmlessly — the shape of the embedder's history, not its content.
     *
     * <h2>The distinction §5-D actually draws, which the first draft of this fixture got wrong</h2>
     * A collision is a shared <b>name</b>; the two declarations need not share a target. What decides danger is
     * the <em>cross-reference's</em> target, not the type the containment declaration happens to own.
     *
     * <p>The first version of this corpus made all five "tolerated" cross-references point at types a
     * {@code Catalogue} contained, and the audit correctly called all six dangerous. That was the fixture being
     * wrong, not the rule — and it is the mistake to expect, because "the name is containment, so its target is
     * owned" is true of the containment declaration and says nothing about the other one.
     *
     * <p>So here each tolerated name is containment over an owned child somewhere, and a cross-reference to a
     * <b>root</b> type elsewhere: {@code Artist}, {@code Genre}, {@code Label}, {@code Venue} and
     * {@code Engineer} are contained by nothing. Over-owning those moves a root element into its referrer's
     * partition — a changed partitioning, not a duplicated element.
     *
     * <p>The sixth is ADR 0018 §1: both declarations of {@code audioContents} point at {@code AudioContent},
     * which a {@code ReleaseTrack} owns, so a {@code Recording} pulls an already-owned element into a second
     * partition.
     */
    private static EPackage sonotecaShaped() {
        EPackage pkg = F.createEPackage();
        pkg.setName("sonoteca");
        pkg.setNsURI("urn:sonoteca");

        // Roots: contained by nothing.
        EClass release = named(pkg, "Release");
        EClass artist = named(pkg, "Artist");
        EClass genre = named(pkg, "Genre");
        EClass label = named(pkg, "Label");
        EClass venue = named(pkg, "Venue");
        EClass engineer = named(pkg, "Engineer");

        // Owned children.
        EClass releaseTrack = named(pkg, "ReleaseTrack");
        EClass audioContent = named(pkg, "AudioContent");
        EClass recording = named(pkg, "Recording");
        EClass credit = named(pkg, "Credit");
        EClass marker = named(pkg, "Marker");
        EClass annotation = named(pkg, "Annotation");
        EClass performance = named(pkg, "Performance");
        EClass pressingRun = named(pkg, "PressingRun");

        // The real ownership chains.
        containment(release, "tracks", releaseTrack);
        containment(releaseTrack, "audioContents", audioContent);
        containment(artist, "recordings", recording);

        // THE SIXTH: a cross-reference reusing a containment name, pointing at an already-owned type.
        crossReference(recording, "audioContents", audioContent);

        // The five tolerated: containment over an owned child, cross-reference to a root type.
        containment(release, "credits", credit);
        crossReference(recording, "credits", engineer);

        containment(audioContent, "markers", marker);
        crossReference(release, "markers", genre);

        containment(recording, "annotations", annotation);
        crossReference(releaseTrack, "annotations", label);

        containment(recording, "performers", performance);
        crossReference(release, "performers", artist);

        containment(release, "locations", pressingRun);
        crossReference(recording, "locations", venue);

        return pkg;
    }


    // ---- ADR 0018 phase 2: the owner's opt-out --------------------------------------------------------------

    /**
     * The declaration moves a dangerous collision out of {@code dangerous()} without changing any containment.
     *
     * <p>Both halves asserted together on purpose. "The engine stays name-keyed and untouched" is §5-E's own
     * constraint on this feature, and it is the half an implementation can quietly break: suppressing the report
     * by removing the name from the collapsed set would also strand {@code AudioContent} outside
     * {@code ReleaseTrack}'s delete closure — trading a partition overlap for a silent loss of ownership, which
     * is the fail-open direction the whole ADR is about.
     */
    @Test
    void an_acknowledged_collision_leaves_dangerous_and_the_policy_is_unchanged() {
        EPackage pkg = sonotecaShaped();
        acknowledgeCollapse(pkg, "Recording", "audioContents");

        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(pkg);

        assertTrue(collapse.dangerous().isEmpty(),
                () -> "the owner declared this acceptable: " + collapse.dangerous());
        assertEquals(1, collapse.acknowledged().size(), "and it is still reported, as acknowledged");
        assertEquals("audioContents", collapse.acknowledged().get(0).feature());
        assertEquals(6, collapse.collisions().size(), "all six reuses remain visible");

        // The collapsed set is untouched, which is what keeps the delete closure intact.
        assertTrue(EcoreContainmentPolicy.of(pkg).isContainment("audioContents"),
                "an acknowledgement must not stop the name being containment");
        assertTrue(EcoreContainmentPolicy.featuresOf(pkg).contains("audioContents"),
                "nor remove it from the published policy");
    }

    /** An acknowledgement on one class does not cover another class reusing the same name. */
    @Test
    void and_does_not_leak_to_another_class_reusing_the_name() {
        EPackage pkg = F.createEPackage();
        pkg.setName("leak");
        pkg.setNsURI("urn:leak");
        EClass owned = named(pkg, "Owned");
        EClass parent = named(pkg, "Parent");
        EClass first = named(pkg, "First");
        EClass second = named(pkg, "Second");
        containment(parent, "links", owned);
        crossReference(first, "links", owned);
        crossReference(second, "links", owned);
        acknowledgeCollapse(pkg, "First", "links");

        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(pkg);

        assertEquals(1, collapse.acknowledged().size(), "only First was declared");
        assertEquals(1, collapse.dangerous().size(), () -> "Second is still dangerous: " + collapse.dangerous());
        assertEquals("Second", collapse.dangerous().get(0).crossReferenceOwner());
    }

    /**
     * An opt-out that suppresses nothing is reported, so it can be deleted rather than left standing.
     *
     * <p>The rule {@code SerialVersionUidPinnedTest} applies to its own acknowledgements. Left on a reference
     * after the collision it covered was renamed away, this declaration is dead weight — and worse than inert,
     * because it will silence the hazard the day somebody reuses the name again.
     */
    @Test
    void a_stale_opt_out_is_reported() {
        EPackage pkg = F.createEPackage();
        pkg.setName("stale");
        pkg.setNsURI("urn:stale");
        EClass thing = named(pkg, "Thing");
        EClass other = named(pkg, "Other");
        crossReference(thing, "mentions", other); // no containment anywhere reuses this name
        acknowledgeCollapse(pkg, "Thing", "mentions");

        ContainmentCollapse collapse = EcoreContainmentPolicy.collapse(pkg);

        assertTrue(collapse.isEmpty(), () -> "there is no collision here: " + collapse.collisions());
        assertEquals(List.of("Thing.mentions"), collapse.staleAcknowledgements(),
                "but the declaration is still there, and nothing it covers is");
    }

    /**
     * Only the exact value counts, because a near miss would silence a hazard while reading as a declaration.
     *
     * <p>Ecore has no parser to refuse in — an {@code EAnnotation} detail is any string — so the binding's
     * answer is to match exactly and otherwise treat the reference as undeclared. The collision stays dangerous,
     * which is the direction that argues with its author.
     */
    @Test
    void a_near_miss_value_is_not_an_acknowledgement() {
        for (String wrong : List.of("false", "No", "NO", "", "true", "yes")) {
            EPackage pkg = sonotecaShaped();
            EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
            annotation.setSource(EcoreContainmentPolicy.COLLAPSE_ANNOTATION);
            annotation.getDetails().put(EcoreContainmentPolicy.COLLAPSE_DETAIL, wrong);
            reference(pkg, "Recording", "audioContents").getEAnnotations().add(annotation);

            assertEquals(1, EcoreContainmentPolicy.collapse(pkg).dangerous().size(),
                    () -> "'" + wrong + "' is not the opt-out, so the collision must stay dangerous");
        }
    }

    /** The annotation source is namespaced to this project, so a reader can tell whose collapse is meant. */
    @Test
    void the_opt_out_is_declared_under_a_vellum_source() {
        assertEquals("http://humanfactor.com/vellum/containment/1", EcoreContainmentPolicy.COLLAPSE_ANNOTATION);
        assertEquals("collapse", EcoreContainmentPolicy.COLLAPSE_DETAIL);
    }


    // ---- ADR 0018 phase 3: the pair form -------------------------------------------------------------------

    /**
     * Pairs name the concrete classes an instance can actually report, including by inheritance.
     *
     * <p>{@code Base} is abstract and declares the containment; {@code Derived} is concrete and inherits it.
     * {@code ModelElement.type()} will say {@code Derived}, never {@code Base}, so the pair must be
     * {@code Derived.kids} — a set naming {@code Base.kids} would match nothing an instance ever carries, which
     * is the fail-open direction from an omission that compiles.
     */
    @Test
    void pairs_expand_over_concrete_classes_and_carry_inherited_containment() {
        EPackage pkg = F.createEPackage();
        pkg.setName("inherit");
        pkg.setNsURI("urn:inherit2");
        EClass child = named(pkg, "Child");
        EClass base = named(pkg, "Base");
        base.setAbstract(true);
        containment(base, "kids", child);
        EClass derived = named(pkg, "Derived");
        derived.getESuperTypes().add(base);

        Set<String> pairs = EcoreContainmentPolicy.pairsOf(pkg);

        assertTrue(pairs.contains("Derived.kids"), () -> "the concrete class carries it: " + pairs);
        assertFalse(pairs.contains("Base.kids"), () -> "an abstract class is never a type(): " + pairs);
        assertTrue(EcoreContainmentPolicy.of(pkg).isContainment("Derived", "kids"));
    }

    /** The policy from a metamodel is precise: the collision's cross-referencing type is not containment. */
    @Test
    void the_derived_policy_separates_the_two_declarations() {
        EPackage pkg = sonotecaShaped();

        assertTrue(EcoreContainmentPolicy.of(pkg).isContainment("ReleaseTrack", "audioContents"),
                "the real owner");
        assertFalse(EcoreContainmentPolicy.of(pkg).isContainment("Recording", "audioContents"),
                "the cross-reference, which a name-keyed policy could not tell apart");
        assertTrue(EcoreContainmentPolicy.of(pkg).isContainment("audioContents"),
                "and the collapsed question still answers as it always did");
    }

    /** {@code published} emits the pair form, which is what a server stores and matches on. */
    @Test
    void published_emits_pairs() {
        String published = EcoreContainmentPolicy.published(sonotecaShaped());

        assertTrue(published.contains("ReleaseTrack.audioContents"), () -> published);
        assertFalse(published.contains(",audioContents,") || published.startsWith("audioContents,")
                        || published.endsWith(",audioContents"),
                () -> "a bare name beside the pairs would match every type and undo the precision: " + published);
    }

    private static void acknowledgeCollapse(EPackage pkg, String className, String featureName) {
        EAnnotation annotation = EcoreFactory.eINSTANCE.createEAnnotation();
        annotation.setSource(EcoreContainmentPolicy.COLLAPSE_ANNOTATION);
        annotation.getDetails().put(EcoreContainmentPolicy.COLLAPSE_DETAIL, "no");
        reference(pkg, className, featureName).getEAnnotations().add(annotation);
    }

    private static EReference reference(EPackage pkg, String className, String featureName) {
        for (EClassifier classifier : pkg.getEClassifiers()) {
            if (classifier instanceof EClass eClass && eClass.getName().equals(className)) {
                for (EReference candidate : eClass.getEReferences()) {
                    if (candidate.getName().equals(featureName) && !candidate.isContainment()) {
                        return candidate;
                    }
                }
            }
        }
        throw new AssertionError("no cross-reference " + className + "." + featureName + " in the fixture");
    }

    private static EClass named(EPackage pkg, String name) {
        EClass eClass = F.createEClass();
        eClass.setName(name);
        pkg.getEClassifiers().add(eClass);
        return eClass;
    }

    private static void containment(EClass owner, String feature, EClass target) {
        owner.getEStructuralFeatures().add(reference(feature, target, true));
    }

    private static void crossReference(EClass owner, String feature, EClass target) {
        owner.getEStructuralFeatures().add(reference(feature, target, false));
    }

    private static EReference reference(String name, EClass target, boolean containment) {
        EReference reference = F.createEReference();
        reference.setName(name);
        reference.setEType(target);
        reference.setContainment(containment);
        reference.setUpperBound(-1);
        return reference;
    }
}
