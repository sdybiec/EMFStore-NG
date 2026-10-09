package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * <b>The self-test that gives {@link ContentTypeHandlerContract} its authority.</b> Five defects a plausible
 * {@link ContentTypeHandler} could have, every one of which leaves a working-looking system: share publishes,
 * checkout fetches, models open.
 *
 * <p>Three handlers passing a contract is a statement about those three handlers until something shows the contract
 * can fail. The two key defects are the reason the file exists, and they are the two ADR 0014 warned about in prose:
 *
 * <ul>
 *   <li><b>The raw content-type as a distribution key.</b> The named footgun, and the most natural implementation
 *       there is — the key is a string, the content-type is a string, {@code return contentType.format()} compiles
 *       and every single flow works. What breaks is dedup, which nothing observes: each peer publishes a correct
 *       artifact under a key no other peer ever asks for.</li>
 *   <li><b>A key that follows whatever parameters are present.</b> One step subtler: it does not <em>look</em> like
 *       the raw string and passes a check that only forbids the parameter separator, yet two peers that agree about
 *       the schema and differ about an incidental parameter still never find each other's artifact. This is why the
 *       law asserts parameter-<em>invariance</em> and not just "is not format()".</li>
 * </ul>
 *
 * <p>The last one is the quietest of the five. A handler that proposes no upgrade and <em>returns the state
 * untouched</em> from {@code upgrade} rather than refusing looks the most forgiving of all, and it makes a project
 * that was never translated indistinguishable from one that was — the flow then re-stamps it with the newer version,
 * and a stale model is on disk claiming to be current.
 */
class ContentTypeHandlerContractDriftTest {

    private static final String SCHEME = "demo";
    private static final String ID = "acme/order";

    @Test
    void the_contract_catches_a_key_that_is_the_raw_content_type() {
        assertThrows(AssertionError.class,
                () -> contractOver(RawFormatKey::new).theDistributionKeyIsNotTheRawContentType(),
                "every peer publishes under a key no other peer fetches from, and nothing fails");
    }

    @Test
    void the_contract_catches_a_key_that_follows_whatever_parameters_are_present() {
        assertThrows(AssertionError.class,
                () -> contractOver(ParameterSensitiveKey::new).theDistributionKeyIsNotTheRawContentType(),
                "a key that is not format() but still varies with an incidental parameter fragments the catalog "
                        + "just as thoroughly");
    }

    @Test
    void the_contract_catches_an_upgrade_target_that_is_not_where_upgrading_stops() {
        assertThrows(AssertionError.class,
                () -> contractOver(ChainedUpgradeTarget::new).anUpgradeTargetIsWhereUpgradingStops(),
                "a caller that applies the proposed upgrade once still holds a model behind the workbench");
    }

    @Test
    void the_contract_catches_an_upgrade_that_re_stamps_its_input() {
        assertThrows(AssertionError.class,
                () -> contractOver(UpgradeThatReStampsItsInput::new)
                        .anOfferedUpgradeIsPerformableAndLeavesTheSourceAlone(),
                "the source now claims the version it was going to be upgraded to, so a failure halfway leaves a "
                        + "project mislabelled with no way to tell");
    }

    @Test
    void the_contract_catches_a_non_upgrading_family_that_silently_returns_the_state() {
        ContentTypeHandlerContract contract = new ContentTypeHandlerContract() {
            @Override protected ContentTypeHandler handler() {
                return new SilentNoOpUpgrade(new HonestHandler());
            }
            @Override protected ContentType ownContentType() {
                return version("2");
            }
        };
        assertThrows(AssertionError.class, contract::aFamilyThatProposesNoUpgradeRefusesToPerformOne,
                "an untranslated project is handed back as if it were translated, and the flow re-stamps it");
    }

    /** The honest handler passes every law — the floor without which the five above prove nothing. */
    @Test
    void the_contract_passes_an_honest_handler() {
        ContentTypeHandlerContract honest = contractOver(Function.identity());
        assertDoesNotThrow(honest::theHandlerOwnsTheSchemeOfTheContentTypesItIsGiven);
        assertDoesNotThrow(honest::theDistributionKeyIsNotTheRawContentType);
        assertDoesNotThrow(honest::resolvabilityIsTotalAndStable);
        assertDoesNotThrow(honest::nothingIsPublishedForAnIdentifierThisProcessDoesNotHold);
        assertDoesNotThrow(honest::aPublishedArtifactRoundTripsBackThroughRegister);
        assertDoesNotThrow(honest::anUpgradeTargetIsWhereUpgradingStops);
        assertDoesNotThrow(honest::anOfferedUpgradeIsPerformableAndLeavesTheSourceAlone);
        assertDoesNotThrow(honest::aFamilyThatProposesNoUpgradeRefusesToPerformOne);
        assertDoesNotThrow(honest::editorContentTypeIdsAreOffersAndNeverNulls);
        assertDoesNotThrow(honest::theHandlerIsReachableThroughTheRegistryItBindsInto);
    }

    /** The contract over the honest handler, wrapped by {@code defect}; the fixtures are the honest family's. */
    private static ContentTypeHandlerContract contractOver(
            Function<ContentTypeHandler, ContentTypeHandler> defect) {
        ContentTypeHandler handler = defect.apply(new HonestHandler());
        return new ContentTypeHandlerContract() {
            @Override protected ContentTypeHandler handler() {
                return handler;
            }
            @Override protected ContentType ownContentType() {
                return version("2");
            }
            @Override protected Optional<ContentType> withBackingArtifact() {
                return Optional.of(version("2"));
            }
            @Override protected Optional<Upgradable> upgradable() {
                return Optional.of(new Upgradable(stampedAtV1(), version("1")));
            }
        };
    }

    private static ContentType version(String v) {
        return ContentType.of(SCHEME, ID, Map.of("v", v));
    }

    /** A project whose one model node records {@code v=1}, so a re-stamp is observable. */
    private static Project stampedAtV1() {
        InMemoryProject project = new InMemoryProject();
        ModelElement node = ModelElement.create(ModelElementId.fromString("model"), "Model");
        ProjectMetamodel.stamp(node, version("1"));
        project.addElement(node);
        return project;
    }

    // ---- the honest family --------------------------------------------------------------------------------------

    /** A versioned family at {@code v=2} with a downloadable schema — EMF-shaped without any EMF. */
    private static class HonestHandler implements ContentTypeHandler {
        @Override public String scheme() {
            return SCHEME;
        }
        @Override public boolean isResolvable(ContentType contentType) {
            return ID.equals(contentType.identifier());
        }
        @Override public Optional<byte[]> backingArtifact(ContentType contentType) {
            return ID.equals(contentType.identifier())
                    ? Optional.of("schema".getBytes(StandardCharsets.UTF_8)) : Optional.empty();
        }
        @Override public String distributionKey(ContentType contentType) {
            return contentType.identifier() + "@" + contentType.param("v").orElse("0");
        }
        @Override public void register(ContentType contentType, byte[] artifact) {
        }
        @Override public Optional<ContentType> upgradeTarget(ContentType stored) {
            return "1".equals(stored.param("v").orElse(null)) ? Optional.of(version("2")) : Optional.empty();
        }
        @Override public Project upgrade(Project state, ContentType from, ContentType to) {
            return state.copy();
        }
        @Override public List<String> editorContentTypeIds(ContentType contentType) {
            return List.of("demo.editorContentType");
        }
    }

    /** Delegates everything; each defect below overrides the one method it gets wrong. */
    private static class Wrapper implements ContentTypeHandler {
        final ContentTypeHandler delegate;

        Wrapper(ContentTypeHandler delegate) {
            this.delegate = delegate;
        }
        @Override public String scheme() {
            return delegate.scheme();
        }
        @Override public boolean isResolvable(ContentType contentType) {
            return delegate.isResolvable(contentType);
        }
        @Override public Optional<byte[]> backingArtifact(ContentType contentType) {
            return delegate.backingArtifact(contentType);
        }
        @Override public String distributionKey(ContentType contentType) {
            return delegate.distributionKey(contentType);
        }
        @Override public void register(ContentType contentType, byte[] artifact) {
            delegate.register(contentType, artifact);
        }
        @Override public Optional<ContentType> upgradeTarget(ContentType stored) {
            return delegate.upgradeTarget(stored);
        }
        @Override public Project upgrade(Project state, ContentType from, ContentType to) {
            return delegate.upgrade(state, from, to);
        }
        @Override public List<String> editorContentTypeIds(ContentType contentType) {
            return delegate.editorContentTypeIds(contentType);
        }
    }

    // ---- the injected defects -----------------------------------------------------------------------------------

    /** ADR 0014's named footgun: the catalog key is the whole parameterized string. */
    private static final class RawFormatKey extends Wrapper {
        RawFormatKey(ContentTypeHandler delegate) {
            super(delegate);
        }
        @Override public String distributionKey(ContentType contentType) {
            return contentType.format();
        }
    }

    /** Subtler: a dotted key built from every parameter present, so an unknown one still moves it. */
    private static final class ParameterSensitiveKey extends Wrapper {
        ParameterSensitiveKey(ContentTypeHandler delegate) {
            super(delegate);
        }
        @Override public String distributionKey(ContentType contentType) {
            StringBuilder key = new StringBuilder(contentType.identifier());
            contentType.params().forEach((k, v) -> key.append('.').append(k).append('-').append(v));
            return key.toString();
        }
    }

    /** Proposes a target that is itself out of date — one upgrade leaves the model behind. */
    private static final class ChainedUpgradeTarget extends Wrapper {
        ChainedUpgradeTarget(ContentTypeHandler delegate) {
            super(delegate);
        }
        @Override public Optional<ContentType> upgradeTarget(ContentType stored) {
            String v = stored.param("v").orElse("0");
            return "3".equals(v) ? Optional.empty() : Optional.of(version(String.valueOf(Long.parseLong(v) + 1)));
        }
    }

    /** Translates and re-labels in one step, so a failure between the two is unrepresentable. */
    private static final class UpgradeThatReStampsItsInput extends Wrapper {
        UpgradeThatReStampsItsInput(ContentTypeHandler delegate) {
            super(delegate);
        }
        @Override public Project upgrade(Project state, ContentType from, ContentType to) {
            ProjectMetamodel.restamp(state, to); // the input, not the result
            return state.copy();
        }
    }

    /** Proposes nothing and performs nothing, while reporting success. */
    private static final class SilentNoOpUpgrade extends Wrapper {
        SilentNoOpUpgrade(ContentTypeHandler delegate) {
            super(delegate);
        }
        @Override public Optional<ContentType> upgradeTarget(ContentType stored) {
            return Optional.empty();
        }
        @Override public Project upgrade(Project state, ContentType from, ContentType to) {
            return state;
        }
    }
}
