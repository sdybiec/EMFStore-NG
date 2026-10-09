package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.RubricParser;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The JSON family's {@link ContentTypeHandler} (ADR 0014 phase 6) — scheme {@value ContentType#SCHEME_JSONLD}, serving
 * both shapes ADR 0009/0012 define: a plain JSON-LD document identified by its {@code @context}, and one described by
 * a <b>Rubric</b> ({@code docs/design/rubric-metamodel-grammar.md}), identified by the Rubric's id. One handler,
 * because the scheme says what the content <em>is</em> — a JSON-LD graph — and the identifier is what resolves the
 * schema that describes it, which is the same split {@link JsonLdModelMapping#contentType()} already records.
 *
 * <h2>This is a consolidation, and it is partial on purpose</h2>
 * ADR 0014 names this follow-on "a deliberate consolidation, not a drop-in", and the line it draws is worth stating
 * exactly. The JSON families reach their <em>rich</em> capabilities — conflict policy, containment, validation — through
 * {@code MetamodelBinding}, resolved on demand by {@code WorkspaceActions.bindingFor}, which fetches a definition by id
 * at the moment a consumer wants one. That path is unchanged and still the richer one. What this handler adds is the
 * family's standing on the <em>content-type</em> seam: its schema is published at share under a stable key, fetched and
 * registered on checkout, and routed to an editor by identity rather than by probing bytes. Replacing
 * {@code MetamodelBinding} with it would mean moving five collaborators onto a five-method interface that has no place
 * for four of them, which is not a consolidation but a demotion.
 *
 * <h2>Resolvable is unconditionally true, and that is the honest answer</h2>
 * {@link #isResolvable} asks whether this process can interpret the content <em>right now, with nothing fetched</em>.
 * For a JSON-LD graph the answer is always yes: the neutral substrate reads any JSON-LD document, with or without a
 * schema — which is precisely the "no-backing family" ADR 0014 modelled, and the reason "seam unbound &rarr; skip"
 * became a principled no-op rather than a hole. A Rubric is not a prerequisite for reading, it is an enrichment on top,
 * so reporting unresolvable in its absence would make the checkout flow fetch something nothing is waiting for.
 *
 * <p>It follows that {@link #register} is reached by publication, not by a resolve failure: a peer that holds the Rubric
 * publishes it at share ({@link #backingArtifact}), and a peer handed those bytes installs them here so its own later
 * share republishes the same schema under the same key. A plain {@code @context} has nothing to publish and this
 * handler holds nothing for it.
 *
 * <p>Thread-safe: the held Rubrics live in a concurrent map, and nothing else is mutable.
 */
public final class JsonLdContentTypeHandler implements ContentTypeHandler {

    /**
     * The family-level <b>editor</b> content type a JSON-LD model is offered to — the fallback every document in this
     * family carries, below a Rubric-specific id when one is known. An offer, not a choice: a workbench with no editor
     * registered for it falls through to the reflective editor exactly as before (see
     * {@link ContentTypeHandler#editorContentTypeIds}).
     */
    public static final String EDITOR_CONTENT_TYPE_JSONLD = "com.vellum.workbench.contenttype.jsonld";

    /**
     * The prefix a Rubric-specific editor content type is formed under: this plus the Rubric id, lowercased with every
     * character outside {@code [a-z0-9.]} replaced by {@code '.'} and runs collapsed — a convention, since an Eclipse
     * content-type id is a dotted token and a Rubric id is a free-form IRI-ish string. It is derived rather than
     * declared so a Rubric author need not also contribute a mapping table; a workbench that wants the specific editor
     * registers a content type under the derived id.
     */
    public static final String EDITOR_CONTENT_TYPE_RUBRIC_PREFIX = "com.vellum.workbench.contenttype.rubric.";

    private final Map<String, byte[]> rubrics = new ConcurrentHashMap<>();
    private final Consumer<byte[]> onRegistered;

    /** A handler holding no Rubrics yet, with no persistence hook. */
    public JsonLdContentTypeHandler() {
        this(Map.of(), bytes -> { });
    }

    /**
     * A handler that starts out holding {@code rubrics} (id &rarr; {@code rubric-json} bytes, as a workbench that
     * persisted them across restarts would supply) and calls {@code onRegistered} with the bytes of each Rubric
     * {@link #register} installs — the same persistence hook shape {@code EmfContentTypeHandler} takes.
     */
    public JsonLdContentTypeHandler(Map<String, byte[]> rubrics, Consumer<byte[]> onRegistered) {
        Objects.requireNonNull(rubrics, "rubrics").forEach((id, bytes) -> this.rubrics.put(id, bytes.clone()));
        this.onRegistered = Objects.requireNonNull(onRegistered, "onRegistered");
    }

    @Override
    public String scheme() {
        return ContentType.SCHEME_JSONLD;
    }

    /** Always {@code true} — a JSON-LD graph needs no schema to be read; see the class javadoc. */
    @Override
    public boolean isResolvable(ContentType contentType) {
        return true;
    }

    /**
     * The {@code rubric-json} bytes of the Rubric this process holds for {@code contentType}'s identifier, or empty —
     * which is the answer for a plain {@code @context} (nothing downloadable describes it) and for a Rubric this
     * process has never seen.
     */
    @Override
    public Optional<byte[]> backingArtifact(ContentType contentType) {
        return Optional.ofNullable(rubrics.get(contentType.identifier())).map(byte[]::clone);
    }

    /**
     * The identifier — the {@code @context} IRI or the Rubric id — and nothing else.
     *
     * <p>Version-free, and not {@link ContentType#format()}: the footgun ADR 0014 names. A Rubric id is the Rubric's
     * identity, so two peers holding the same schema agree on this key whatever parameters either stamped alongside it.
     */
    @Override
    public String distributionKey(ContentType contentType) {
        return contentType.identifier();
    }

    /**
     * Installs a fetched Rubric so this process can republish it and build the richer binding from it locally.
     *
     * <p>Refuses bytes whose Rubric declares an id other than {@code contentType}'s identifier. A catalog that serves
     * one schema under another's key is a real defect — the next peer fetches it, binds a document to the wrong
     * grammar, and nothing anywhere disagrees — so the mismatch is raised at the one moment both halves are in hand.
     * Bytes that are not a Rubric at all are also refused: this handler's only artifact format is
     * {@link MetamodelArtifact#RUBRIC_JSON}.
     */
    @Override
    public void register(ContentType contentType, byte[] artifact) {
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(artifact, "artifact");
        Rubric rubric = RubricParser.parse(new String(artifact, StandardCharsets.UTF_8));
        if (!contentType.identifier().equals(rubric.id())) {
            throw new IllegalArgumentException("rubric id '" + rubric.id() + "' does not match the content-type '"
                    + contentType.format() + "' it was fetched under");
        }
        rubrics.put(rubric.id(), artifact.clone());
        onRegistered.accept(artifact.clone());
    }

    /**
     * The Rubric-specific editor content type (when a Rubric is held for this identifier) ahead of the family-level
     * one — the schema-derived route ADR 0014 phase 6 enables.
     *
     * <p>This is the family the route exists for. The RCP's established way to find an editor content type is to feed
     * the platform's describers a synthetic XMI document carrying the metamodel namespace, which works because an EMF
     * model <em>is</em> XMI; a JSON-LD document is not, so no probe recognizes it and before this it could only ever
     * reach the reflective editor. Its schema identity is the only thing that can route it, and this handler is where
     * that identity is already interpreted.
     */
    @Override
    public List<String> editorContentTypeIds(ContentType contentType) {
        if (contentType == null || !rubrics.containsKey(contentType.identifier())) {
            return List.of(EDITOR_CONTENT_TYPE_JSONLD);
        }
        return List.of(EDITOR_CONTENT_TYPE_RUBRIC_PREFIX + token(contentType.identifier()),
                EDITOR_CONTENT_TYPE_JSONLD);
    }

    /** The Rubric this process holds for {@code id}, parsed; chiefly for a consumer building the richer binding. */
    public Optional<Rubric> rubric(String id) {
        return Optional.ofNullable(rubrics.get(id))
                .map(bytes -> RubricParser.parse(new String(bytes, StandardCharsets.UTF_8)));
    }

    /** {@code id} as a dotted content-type token: lowercased, non-{@code [a-z0-9.]} replaced by dots, runs collapsed. */
    private static String token(String id) {
        String dotted = id.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9.]+", ".");
        return dotted.replaceAll("^\\.+|\\.+$", "");
    }
}
