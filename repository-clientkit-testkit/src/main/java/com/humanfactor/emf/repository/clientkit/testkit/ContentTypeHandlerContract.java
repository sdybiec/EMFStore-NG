package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link ContentTypeHandler} family must satisfy (ADR 0014 conformance TCK).
 *
 * <h2>Why this exists</h2>
 * The seam shipped with one implementation, and one implementation is its own specification. Phase 6 adds two more —
 * Cambium and the JSON family — and the three differ in every observable way a handler can: one has a version axis and
 * upgrades, one resolves unconditionally and publishes a grammar, one does neither. That is exactly when "a caller
 * cannot tell which binding it got" stops being a tautology and starts being a claim, and the claim had nowhere to
 * live: each handler was correct against its own test and nothing compared them.
 *
 * <h2>The law that matters most is the one about the distribution key</h2>
 * ADR 0014 names the {@code distributionKey} footgun in its own Costs section: "a handler that returns the raw
 * content-type (version and all) silently fragments the content-addressed catalog". <em>Silently</em> is the problem —
 * a fragmented catalog serves every peer a correct artifact under a key no other peer looks under, so share works,
 * checkout works, and dedup quietly stops existing. {@link #theDistributionKeyIsNotTheRawContentType()} is the cheapest
 * total statement of it: the key may encode anything a family needs, but it may not be the parameterized string, and a
 * handler that returns {@link ContentType#format()} fails here whatever its scheme.
 *
 * <h2>What a family supplies</h2>
 * One content-type it owns ({@link #ownContentType()}), and — when it has them — a content-type whose backing artifact
 * this process holds ({@link #withBackingArtifact()}) and a project it can upgrade ({@link #upgradable()}). Each
 * optional fixture is <b>asserted when the handler's own answers say it should exist</b> rather than skipped: a handler
 * that proposes an upgrade target and supplies no upgradable project fails
 * {@link #anOfferedUpgradeIsPerformableAndLeavesTheSourceAlone()}, because a contract a family can satisfy by
 * supplying nothing is the hole every contract in this package was written to close.
 */
public abstract class ContentTypeHandlerContract {

    /** The handler under test — the same instance each call, so {@link #register} is observable across laws. */
    protected abstract ContentTypeHandler handler();

    /** A content-type of this family, in the shape it is actually stamped and stored in. */
    protected abstract ContentType ownContentType();

    /**
     * A content-type whose {@link ContentTypeHandler#backingArtifact backing artifact} this process holds, for the
     * publish &rarr; fetch &rarr; register round trip; empty for a family with nothing downloadable to distribute
     * (which ADR 0014 models as a first-class case, not an omission).
     */
    protected Optional<ContentType> withBackingArtifact() {
        return Optional.empty();
    }

    /** A project stamped at {@code from}, which this handler is expected to propose an upgrade for. */
    public record Upgradable(Project state, ContentType from) { }

    /**
     * A project this handler can upgrade, or empty for a family with no version axis. Empty <em>and</em> a handler that
     * proposes an upgrade for {@link #ownContentType()} is a contradiction the laws below catch.
     */
    protected Optional<Upgradable> upgradable() {
        return Optional.empty();
    }

    @Test
    void theHandlerOwnsTheSchemeOfTheContentTypesItIsGiven() {
        String scheme = handler().scheme();
        assertNotNull(scheme, "a handler must name the scheme it owns — it is the registry key");
        assertFalse(scheme.isBlank(), "a blank scheme would bind the handler under a key no content-type parses to");
        assertEquals(scheme, ContentType.of(scheme, "x").scheme(),
                "the scheme must be a legal ContentType scheme token, or no content-type can ever reach this handler");
        assertEquals(scheme, ownContentType().scheme(),
                "the fixture content-type is not of this handler's family, so every law below would be testing "
                        + "dispatch that could never happen in production");
    }

    /**
     * The footgun law. See the class javadoc: a key carrying the parameter separator is the raw content-type, and the
     * catalog it keys is fragmented in a way nothing else in the system can observe.
     */
    @Test
    void theDistributionKeyIsNotTheRawContentType() {
        // The family's own content-type plus one parameter it does not know about — not a bare identifier, because a
        // family whose version genuinely belongs in the key would then be compared against a key with no version and
        // this law would be asserting that it drops it.
        java.util.Map<String, String> params = new java.util.LinkedHashMap<>(ownContentType().params());
        params.put("zz.contract", "probe");
        ContentType parameterized = ContentType.of(handler().scheme(), ownContentType().identifier(), params);
        String key = handler().distributionKey(parameterized);
        assertNotNull(key, "a distribution key is the catalog's primary key; null cannot be one");
        assertFalse(key.isBlank(), "a blank key collapses every content-type in the family onto one catalog entry");
        assertFalse(key.contains("; "), () -> "distributionKey returned the parameterized content-type string ('"
                + key + "'). ADR 0014: a handler that returns the raw content-type silently fragments the "
                + "content-addressed catalog — every peer publishes under a key no other peer fetches from, and "
                + "nothing fails. Key on the family's stable identity (EMF: the nsURI; Cambium: nsURI@version).");
        assertEquals(key, handler().distributionKey(parameterized),
                "the key must be a function of the content-type: a key that varies between calls cannot dedup");
        assertEquals(handler().distributionKey(ownContentType()), handler().distributionKey(parameterized),
                () -> "adding a parameter changed the distribution key ('"
                        + handler().distributionKey(ownContentType()) + "' -> '" + key + "'). A parameter this family "
                        + "does not key on must not reach the key, or two peers that agree about the schema and "
                        + "differ about an incidental parameter never find each other's artifact. A family whose "
                        + "version genuinely belongs in the key must put it there from the content-type it keys on, "
                        + "not from whatever parameters happen to be present.");
    }

    @Test
    void resolvabilityIsTotalAndStable() {
        boolean first = assertDoesNotThrow(() -> handler().isResolvable(ownContentType()),
                "isResolvable is a question the checkout flow asks before it can do anything else; it must answer "
                        + "rather than throw, including for a content-type this process holds nothing for");
        assertEquals(first, handler().isResolvable(ownContentType()),
                "asking twice changed the answer — isResolvable must not have side effects, or the flow's "
                        + "'resolve, else fetch' decision depends on how many times it was asked");
        assertDoesNotThrow(() -> handler().isResolvable(ContentType.of(handler().scheme(), "urn:contract:unheard-of")),
                "a content-type of this family that this process has never seen is the ordinary case on checkout, "
                        + "not an error");
    }

    @Test
    void nothingIsPublishedForAnIdentifierThisProcessDoesNotHold() {
        assertEquals(Optional.empty(),
                handler().backingArtifact(ContentType.of(handler().scheme(), "urn:contract:unheard-of")),
                "a handler must answer 'nothing to distribute' for an identifier it holds no schema for. Throwing "
                        + "makes share fail on a project whose schema this peer simply does not have, which is the "
                        + "normal case for every peer but the one that created it");
    }

    @Test
    void aPublishedArtifactRoundTripsBackThroughRegister() {
        Optional<ContentType> publishable = withBackingArtifact();
        if (publishable.isEmpty()) {
            assertEquals(Optional.empty(), handler().backingArtifact(ownContentType()),
                    "the family declared it has no backing artifact, yet the handler produced one for its own "
                            + "content-type — one of the two is wrong, and the fixture is the half a reader trusts");
            return;
        }
        ContentType contentType = publishable.get();
        byte[] artifact = handler().backingArtifact(contentType)
                .orElseThrow(() -> new AssertionError("the family supplied " + contentType
                        + " as a content-type whose backing artifact this process holds, and backingArtifact was "
                        + "empty — share would publish nothing for a project this peer can fully describe"));
        assertTrue(artifact.length > 0, "an empty backing artifact is published, fetched and registered as a "
                + "schema that describes nothing; empty() is how a family says it has none");

        assertDoesNotThrow(() -> handler().register(contentType, artifact),
                "registering the very bytes this handler published must succeed — that round trip IS metamodel "
                        + "distribution, and a handler that cannot read its own artifact breaks every checkout");
        assertTrue(handler().isResolvable(contentType),
                "after registering its backing artifact the content-type must be resolvable, or the checkout flow "
                        + "fetches and registers on every single open");
        assertDoesNotThrow(() -> handler().register(contentType, artifact),
                "register must be idempotent: two checkouts of the same project, or a retry after a dropped "
                        + "response, hand the same bytes in twice");
    }

    @Test
    void anUpgradeTargetIsWhereUpgradingStops() {
        // The fixture's own stamp when the family has one — a family that upgrades reports no target for the version
        // it is already at, which is the common case and would leave this law asserting nothing.
        ContentType stored = upgradable().map(Upgradable::from).orElseGet(this::ownContentType);
        Optional<ContentType> target = assertDoesNotThrow(() -> handler().upgradeTarget(stored),
                "upgradeTarget is asked on every checkout; a family with no version axis answers empty rather "
                        + "than throwing");
        if (target.isEmpty()) {
            return;
        }
        assertEquals(handler().scheme(), target.get().scheme(),
                "an upgrade target of another scheme would route the upgrade through a different family's handler");
        assertEquals(Optional.empty(), handler().upgradeTarget(target.get()),
                "upgradeTarget is documented idempotent: the target is where upgrading stops. A target that "
                        + "proposes a further target lets a caller apply one upgrade and still hold a stale model, "
                        + "or loop");
    }

    @Test
    void anOfferedUpgradeIsPerformableAndLeavesTheSourceAlone() {
        Optional<Upgradable> fixture = upgradable();
        if (fixture.isEmpty()) {
            assertEquals(Optional.empty(), handler().upgradeTarget(ownContentType()),
                    "this handler proposes an upgrade for its own content-type but the family supplied no "
                            + "upgradable project, so the one act the proposal exists for is never exercised. "
                            + "Supply an Upgradable, or stop proposing");
            return;
        }
        Upgradable upgradable = fixture.get();
        ContentType target = handler().upgradeTarget(upgradable.from()).orElseThrow(() -> new AssertionError(
                "the family supplied a project stamped " + upgradable.from() + " as upgradable, and the handler "
                        + "proposes no target for it — the fixture and the handler disagree about what this family "
                        + "can do"));

        String stampBefore = com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel
                .contentTypeOf(upgradable.state());
        Project upgraded = handler().upgrade(upgradable.state(), upgradable.from(), target);
        assertNotNull(upgraded, "upgrade returns the upgraded project; null is not an upgrade");
        assertEquals(stampBefore, com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel
                        .contentTypeOf(upgradable.state()),
                "upgrade re-stamped its input. The seam documents it as a function: the source keeps the "
                        + "content-type it was written at, and re-stamping is the flow's separate step — which is "
                        + "what makes a failed upgrade safe, because nothing then claims a version it is not at");
    }

    @Test
    void aFamilyThatProposesNoUpgradeRefusesToPerformOne() {
        if (upgradable().isPresent()) {
            return; // covered above; this law is about the families that upgrade nothing at all
        }
        assertThrows(UnsupportedOperationException.class,
                () -> handler().upgrade(null, ownContentType(), ownContentType()),
                "a handler that proposes no upgrade must refuse to perform one rather than return the state "
                        + "untouched. Returning it silently is indistinguishable from a successful upgrade, and the "
                        + "caller then re-stamps a project that was never translated");
    }

    @Test
    void editorContentTypeIdsAreOffersAndNeverNulls() {
        List<String> ids = assertDoesNotThrow(() -> handler().editorContentTypeIds(ownContentType()),
                "the open path asks this for every model; a family with no opinion returns an empty list");
        assertNotNull(ids, "an empty list is how a family says 'no opinion'; null is how it breaks the open path");
        for (String id : ids) {
            assertNotNull(id, "a null editor content-type id reaches the platform's registry lookup");
            assertFalse(id.isBlank(), "a blank editor content-type id matches nothing and hides the ids after it");
        }
        assertEquals(ids, handler().editorContentTypeIds(ownContentType()),
                "the offer must be a function of the content-type — an editor chosen differently on a second open "
                        + "of the same model is a bug the user sees and cannot explain");
    }

    /**
     * The anti-vacuity floor, in this package's established shape: every law above either asserts over a fixture or
     * returns early when the family declares it has none, so a fixture set that is empty <em>everywhere</em> leaves
     * only the three total laws doing work. This states that the handler is at least reachable through the seam it
     * claims — the one thing no early return can excuse.
     */
    @Test
    void theHandlerIsReachableThroughTheRegistryItBindsInto() {
        com.humanfactor.emf.repository.clientkit.mapping.ContentTypes.bind(handler());
        try {
            assertSame(handler(),
                    com.humanfactor.emf.repository.clientkit.mapping.ContentTypes.handlerFor(ownContentType())
                            .orElseThrow(() -> new AssertionError("a bound handler was not found for a content-type "
                                    + "of its own scheme — dispatch cannot reach it, so nothing above is a statement "
                                    + "about production behaviour")),
                    "the registry returned a different handler for this scheme than the one just bound");
        } finally {
            com.humanfactor.emf.repository.clientkit.mapping.ContentTypes.unbind(handler().scheme());
        }
    }
}
