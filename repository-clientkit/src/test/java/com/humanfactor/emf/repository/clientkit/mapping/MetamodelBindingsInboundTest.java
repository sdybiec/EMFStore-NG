package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Resolving a binding from a metamodel <em>downloaded</em> from a server: an id and bytes, and no format tag.
 *
 * <h2>Why there is no format to go on</h2>
 * A metamodel is published as bytes. {@code MetamodelDistribution.Access} and {@code ContentTypeHandler} both hand
 * over a bare {@code byte[]}, and the server stores it opaquely keyed by nsURI because it never interprets what it
 * holds. {@link MetamodelBindings#forMetamodel} dispatches on {@link MetamodelArtifact#format()}, so a peer with
 * downloaded bytes had nothing to dispatch with — which is why {@code BindingArtifactDistribution.register} is a
 * no-op and why the inbound direction did not exist at all.
 *
 * <p>{@link MetamodelBindings#forDefinition} offers the bytes to each provider under each format that provider says
 * it reads. The parse is the test: bytes that are not what a format claims fail to parse, and a failed parse is an
 * answer of "not mine", not a fault.
 */
class MetamodelBindingsInboundTest {

    private static final String ID = "https://example.org/metamodels/inbound/1";
    private static final byte[] DEFINITION = "{\"kind\":\"toy\",\"id\":\"inbound\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void aDownloadedDefinitionIsOfferedToEachProviderUnderTheFormatsItReads() {
        MetamodelBindings registry = new MetamodelBindings(List.of(new ToyProvider("toy", "toy-json", true)));

        Optional<MetamodelBinding<?>> bound = registry.forDefinition(ID, DEFINITION);

        assertTrue(bound.isPresent(), "the toy provider reads toy-json and the bytes parse as one");
        assertEquals(ID, bound.orElseThrow().metamodelId());
        assertSame(bound.orElseThrow(), registry.forId(ID).orElseThrow(),
                "a resolved binding is registered by id, so the next lookup does not re-parse the bytes");
    }

    /**
     * A provider that throws on bytes it cannot parse is answering "not mine". Both shipped families do exactly this
     * — {@code RubricParser.parse} on non-JSON, {@code EmfMetamodels.fromEcore} on non-XML — so a fan-out that let
     * the first wrong guess escape would make the inbound path fail whenever more than one family is installed.
     */
    @Test
    void aProviderThatCannotParseTheBytesIsSkippedRatherThanFailingTheResolve() {
        MetamodelBindings registry = new MetamodelBindings(List.of(
                new ToyProvider("explodes", "other-format", false),
                new ToyProvider("toy", "toy-json", true)));

        assertTrue(registry.forDefinition(ID, DEFINITION).isPresent(),
                "the family that can read the bytes must still be found behind the one that cannot");
    }

    /**
     * Two families claiming one definition is refused rather than resolved. Picking the first would make the answer
     * depend on {@code ServiceLoader} order — on the classpath — which is the kind of thing that works on one
     * machine.
     */
    @Test
    void twoFamiliesClaimingTheSameDefinitionIsRefused() {
        MetamodelBindings registry = new MetamodelBindings(List.of(
                new ToyProvider("toy", "toy-json", true),
                new ToyProvider("rival", "rival-json", true)));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> registry.forDefinition(ID, DEFINITION));

        assertTrue(refused.getMessage().contains("more than one framework"), refused.getMessage());
        assertTrue(refused.getMessage().contains("toy") && refused.getMessage().contains("rival"),
                "the refusal names both claimants, or nobody can act on it: " + refused.getMessage());
    }

    /** No bytes to parse — a bare-id framework can still answer, which is the JSON-LD {@code @context} case. */
    @Test
    void withoutBytesOnlyABareIdFrameworkCanAnswer() {
        MetamodelBindings byBytes = new MetamodelBindings(List.of(new ToyProvider("toy", "toy-json", true)));
        assertFalse(byBytes.forDefinition(ID, null).isPresent(), "toy needs its bytes and was given none");
        assertFalse(byBytes.forDefinition(ID, new byte[0]).isPresent(), "an empty definition is no definition");

        MetamodelBindings byId = new MetamodelBindings(List.of(new BareIdProvider()));
        assertTrue(byId.forDefinition(ID, null).isPresent(), "a framework needing no blob answers from the id alone");
        assertFalse(new MetamodelBindings(List.of(new BareIdProvider())).forDefinition(ID, DEFINITION).isPresent(),
                "but not when a definition is present that it does not read — see the case below for why");
    }

    /**
     * A definition nobody reads resolves to nothing, not to whoever will take the id.
     *
     * <p>This asserted the opposite one commit ago: "still answers when bytes it does not read are present", which
     * read as generosity and was a substitution. A bare-id family binds <em>any</em> id, so an unreadable definition
     * came back as that family's binding — a mapper keyed on the id as a {@code @context}, no validator, silently.
     * Measured, not imagined: a Rubric project whose rubric had not been published resolved to a JSON-LD binding.
     *
     * <p>It was also inconsistent with {@link #twoFamiliesClaimingTheSameDefinitionIsRefused}. Two claimants is
     * refused because picking one would depend on {@code ServiceLoader} order; zero claimants plus a catch-all is
     * the same guess with the same dependency. The neutral substrate is the designed fallback for "no binding", and
     * a wrong binding is not a fallback — it is a wrong answer.
     */
    @Test
    void anUnreadableDefinitionDoesNotFallBackToWhoeverWillTakeTheId() {
        MetamodelBindings registry = new MetamodelBindings(List.of(
                new ToyProvider("cannot-parse-these", "other-format", false),  // declares a format, rejects these bytes
                new BareIdProvider()));                                        // would claim the bare id

        assertFalse(registry.forDefinition(ID, DEFINITION).isPresent(),
                "bytes are the evidence; a provider that ignores them is not answering the question asked");
        assertTrue(registry.forId(ID).isPresent(),
                "and the bare-id route is still open to a caller that asks for it explicitly — this narrows "
                        + "forDefinition, it does not withdraw forId");
    }

    /** A definition no installed family reads resolves to nothing — the neutral substrate stays the fallback. */
    @Test
    void aDefinitionNoInstalledFamilyReadsResolvesToNothing() {
        MetamodelBindings registry = new MetamodelBindings(List.of(new ToyProvider("toy", "toy-json", false)));
        assertFalse(registry.forDefinition(ID, DEFINITION).isPresent());
    }

    // ---- fixtures ------------------------------------------------------------------------------------------------

    /** A provider that reads exactly one format and either parses the bytes or throws, as the real ones do. */
    private record ToyProvider(String name, String format, boolean parses) implements MetamodelBindingProvider {

        @Override
        public String framework() {
            return name;
        }

        @Override
        public List<String> formats() {
            return List.of(format);
        }

        @Override
        public Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
            if (!format.equals(metamodel.format())) {
                return Optional.empty();
            }
            if (!parses) {
                throw new IllegalArgumentException("not " + format + " after all");
            }
            return Optional.of(new ToyBinding(metamodel.metamodelId()));
        }
    }

    /** A framework whose metamodel is the id itself — no blob to distribute, so no formats to declare. */
    private record BareIdProvider() implements MetamodelBindingProvider {

        @Override
        public String framework() {
            return "bare";
        }

        @Override
        public Optional<MetamodelBinding<?>> bind(String metamodelId) {
            return Optional.of(new ToyBinding(metamodelId));
        }
    }

    private record ToyBinding(String metamodelId) implements MetamodelBinding<Object> {

        @Override
        public ModelMapper<Object> mapper() {
            throw new UnsupportedOperationException("not needed by these cases");
        }

        @Override
        public ChangeFidelity changeFidelity() {
            return ChangeFidelity.SNAPSHOT_DIFF;
        }

        @Override
        public Optional<ChangeRecorder> liveRecorder(Object model) {
            return Optional.empty();
        }

        @Override
        public Optional<FeatureConflictPolicy> conflictPolicy(Object model) {
            return Optional.empty();
        }

        @Override
        public Optional<MetamodelArtifact> metamodelArtifact() {
            return Optional.empty();
        }
    }
}
