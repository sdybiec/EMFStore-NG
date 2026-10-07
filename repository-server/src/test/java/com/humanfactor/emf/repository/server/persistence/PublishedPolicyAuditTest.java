package com.humanfactor.emf.repository.server.persistence;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.Deflater;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PublishedPolicyAudit} — what the server may say about the containment vocabulary it is checking
 * against, and the two things it must refuse to say (ADR 0018 phase 4).
 */
class PublishedPolicyAuditTest {

    private static final String ECORE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ecore:EPackage xmlns:ecore="http://www.eclipse.org/emf/2002/Ecore" name="sonoteca">
              <eClassifiers xsi:type="ecore:EClass" name="ReleaseTrack">
                <eStructuralFeatures xsi:type="ecore:EReference" name="audioContents" containment="true"/>
              </eClassifiers>
              <eClassifiers xsi:type="ecore:EClass" name="AudioContent"/>
            </ecore:EPackage>""";

    private static InMemoryPersistenceProvider provider(String published, String ecore) {
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        if (published != null) {
            provider.setContainment("proj", published);
        }
        if (ecore != null) {
            provider.setMetamodelContent("proj", ecore.getBytes(StandardCharsets.UTF_8));
        }
        return provider;
    }

    @Test
    void a_qualified_published_policy_whose_names_are_all_present_reports_nothing() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("ReleaseTrack.audioContents", ECORE), "proj", List.of());

        assertEquals(PublishedPolicyAudit.Origin.PUBLISHED, audit.origin());
        assertTrue(audit.qualified());
        assertFalse(audit.looksStale());
        assertFalse(audit.publishedBeforeTheTypeKey());
        assertTrue(audit.metamodelLegible());
    }

    /**
     * A published policy with no pairs was published by a client older than the type key.
     *
     * <p>Worth a report rather than an inference from green checks: every reused feature name still collapses
     * under such a policy, which is the state ADR 0018 §1 is about, and nothing else on the server would say so.
     */
    @Test
    void a_published_policy_with_no_pairs_is_reported_as_predating_the_type_key() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("audioContents", ECORE), "proj", List.of());

        assertTrue(audit.publishedBeforeTheTypeKey());
        assertFalse(audit.qualified());
        assertFalse(audit.looksStale(), "the name is in the metamodel; only the vocabulary's shape is old");
        assertTrue(audit.explain().contains("older than the type key"));
    }

    /**
     * An operator's configured line is coarse by design, so it is not reported as if that were a defect.
     *
     * <p>ADR 0018 §6.5 retains the bare-name form for {@code vellum.soft-conflicts.containment-features}
     * deliberately — an operator cannot type pairs for a few hundred declarations. Reporting it as unqualified
     * would be reporting a decision as a problem, which is how a check earns being ignored.
     */
    @Test
    void a_configured_vocabulary_is_not_reported_as_predating_anything() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider(null, ECORE), "proj", List.of("audioContents"));

        assertEquals(PublishedPolicyAudit.Origin.CONFIGURED, audit.origin());
        assertFalse(audit.qualified());
        assertFalse(audit.publishedBeforeTheTypeKey(),
                "the operator form cannot carry pairs, so its shape is not a finding");
    }

    /** No policy at all: the constraints are inert, and a clean result from them means nothing. */
    @Test
    void no_policy_at_all_is_reported_as_inert() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(provider(null, ECORE), "proj", List.of());

        assertEquals(PublishedPolicyAudit.Origin.NONE, audit.origin());
        assertTrue(audit.explain().contains("inert"));
        assertFalse(audit.looksStale(), "there is nothing to be stale");
    }

    /**
     * The finding this exists for: a declared name the metamodel no longer contains.
     *
     * <p>The metamodel here knows {@code ReleaseTrack} and {@code audioContents}; the policy also declares
     * {@code Recording.performances}, which was renamed away. Both halves of the pair are checked, because a
     * pair naming a type that no longer exists is as stale as one naming a vanished feature.
     */
    @Test
    void a_declared_name_absent_from_the_metamodel_is_reported() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("ReleaseTrack.audioContents,Recording.performances", ECORE), "proj", List.of());

        assertTrue(audit.looksStale());
        assertEquals(List.of("Recording", "performances"), audit.namesAbsentFromTheMetamodel());
        assertTrue(audit.explain().contains("no longer uses"));
    }

    /**
     * <b>The vacuity trap, and the reason the scan demands a witness.</b>
     *
     * <p>Stored bytes this class cannot read as text — here a deflated {@code .ecore} — contain none of the
     * declared names. A naive scan reports every declared feature as missing from the metamodel: a wall of
     * findings whose single real cause, "I could not read this", is the one explanation not among them.
     *
     * <p>So the audit reports no staleness and says the metamodel was illegible. Absence of findings here is
     * absence of evidence, which the explanation states in those words rather than leaving an operator to
     * assume a clean result.
     */
    @Test
    void illegible_metamodel_bytes_produce_no_findings_rather_than_every_finding() {
        Deflater deflater = new Deflater();
        byte[] raw = ECORE.getBytes(StandardCharsets.UTF_8);
        deflater.setInput(raw);
        deflater.finish();
        byte[] compressed = new byte[raw.length];
        int size = deflater.deflate(compressed);
        deflater.end();

        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        provider.setContainment("proj", "ReleaseTrack.audioContents,Release.tracks");
        provider.setMetamodelContent("proj", java.util.Arrays.copyOf(compressed, size));

        PublishedPolicyAudit audit = PublishedPolicyAudit.of(provider, "proj", List.of());

        assertFalse(audit.looksStale(),
                () -> "an unreadable metamodel is not four stale names: " + audit.namesAbsentFromTheMetamodel());
        assertEquals(List.of(), audit.namesAbsentFromTheMetamodel());
        assertFalse(audit.metamodelLegible());
        assertTrue(audit.explain().contains("absence of evidence"));
    }

    /**
     * With no stored metamodel there is nothing to compare, and that is not a finding either.
     *
     * <p>Distinguished from the illegible case on purpose: a project shared without publishing its metamodel
     * content is an ordinary, supported state, not an unreadable one.
     */
    @Test
    void no_stored_metamodel_makes_no_claim() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("ReleaseTrack.audioContents", null), "proj", List.of());

        assertFalse(audit.looksStale());
        assertFalse(audit.metamodelLegible(), "nothing was stored, so nothing was read");
        assertEquals(List.of(), audit.namesAbsentFromTheMetamodel());
    }

    /**
     * The audit resolves the vocabulary the same way the server does, published before configured.
     *
     * <p>An audit of a different vocabulary than the one in use would be worse than no audit: it would report
     * on a policy nothing is checking against.
     */
    @Test
    void published_wins_over_configured_exactly_as_the_server_resolves_it() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("ReleaseTrack.audioContents", ECORE), "proj", List.of("somethingElse"));

        assertEquals(PublishedPolicyAudit.Origin.PUBLISHED, audit.origin());
        assertEquals(List.of("ReleaseTrack.audioContents"), audit.vocabulary());
        assertFalse(audit.looksStale(), "the configured set is not in use, so its names are not checked");
    }

    /** A blank published value is not a published policy, matching the server's own filter. */
    @Test
    void a_blank_published_value_falls_through_to_configured() {
        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("   ", ECORE), "proj", List.of("audioContents"));

        assertEquals(PublishedPolicyAudit.Origin.CONFIGURED, audit.origin());
    }

    /**
     * What this audit cannot say, asserted so the limit is part of the contract.
     *
     * <p>A metamodel that has <em>gained</em> a containment feature the policy never heard of is the more likely
     * staleness and is invisible here: the bytes do not say which references are containment in any form this
     * class reads. {@code newFeature} is containment in the metamodel and absent from the policy, and the audit
     * reports nothing — correctly, given what it is allowed to look at, and wrongly as an operator would wish.
     * Settling it needs the digest of the metamodel the policy was derived from, which phase 4 does not build.
     */
    @Test
    void and_a_metamodel_that_gained_containment_is_invisible_to_it() {
        String grown = ECORE.replace("<eClassifiers xsi:type=\"ecore:EClass\" name=\"AudioContent\"/>",
                """
                <eClassifiers xsi:type="ecore:EClass" name="AudioContent">
                    <eStructuralFeatures xsi:type="ecore:EReference" name="newFeature" containment="true"/>
                  </eClassifiers>""");

        PublishedPolicyAudit audit = PublishedPolicyAudit.of(
                provider("ReleaseTrack.audioContents", grown), "proj", List.of());

        assertFalse(audit.looksStale(),
                "the policy is genuinely behind the metamodel and this audit cannot tell -- see its javadoc");
        assertTrue(grown.contains("newFeature"), "the fixture really does declare the new containment");
    }
}
