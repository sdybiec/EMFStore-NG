package com.humanfactor.emf.repository.cambium;

import com.humanfactor.emf.repository.clientkit.emf.EmfMetamodels;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.EPackage;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The <b>Cambium</b> {@link ContentTypeHandler} (ADR 0014 phase 6) — scheme {@value ContentType#SCHEME_CAMBIUM}: an
 * EMF family whose schema identity carries a <em>version</em>, and the one handler in the tree that both resolves a
 * content-type and <b>upgrades a model to meet it</b>.
 *
 * <p>Cambium's own seam already spoke this language before the neutral one existed: {@link ModelUpgrader} takes
 * {@code (source, sourceContentType, targetContentType)} and documents the {@code (nsURI, content-type, migrator)}
 * identity triangle. What it lacked was somewhere for the repository to <em>ask</em>: the checkout flow could fetch a
 * metamodel and register it, and had no way to say "the model I just checked out was written two versions ago". That
 * is {@link #upgradeTarget}/{@link #upgrade}, and this is their one production implementation.
 *
 * <h2>The version is in the parameters, not the identifier</h2>
 * A Cambium content-type is {@code cambium:<nsURI>; pkg=<java package>; v=<version>}: the {@link ContentType#identifier()
 * identifier} is the <b>stable</b> nsURI and {@value #PARAM_VERSION} is what moves. That split is the reason ADR 0014
 * exists — ADR 0008's single per-project nsURI could not carry a version that changes as the model is upgraded — and it
 * is what makes the two questions below separable:
 *
 * <ul>
 *   <li><b>Can this process read it at all?</b> {@link #isResolvable} — the nsURI is registered <em>and</em> the stored
 *       version does not run <em>ahead</em> of this workbench's. A model from the future is the only case that needs a
 *       fetch, and it needs a version-specific one, which is why {@link #distributionKey} is version-aware.</li>
 *   <li><b>Should it be translated first?</b> {@link #upgradeTarget} — the stored version trails this workbench's, so
 *       there is a real upgrade to plan. Resolvable and in need of upgrading at the same time is the <em>normal</em>
 *       case for Cambium, and is exactly what the resolve/fetch/register trio alone cannot express.</li>
 * </ul>
 *
 * <h2>The distribution key, and the footgun it avoids</h2>
 * {@link #distributionKey} is {@code <nsURI>@<version>} — version-aware, because two versions of a Cambium metamodel
 * are two different {@code .ecore} payloads and a catalog that deduped them by nsURI alone would serve the wrong one.
 * It is deliberately <b>not</b> {@link ContentType#format()}, the footgun ADR 0014 names: that string also carries
 * {@value #PARAM_PACKAGE} and any other parameter, so two peers that agree about the schema and differ about an
 * incidental parameter would publish and fetch under different keys and never find each other's artifact.
 *
 * <p>The same string is what {@link ModelUpgrader} receives as its source and target content-type stamp. One string,
 * because it is one fact — "this metamodel at this version" — and because {@code format()} is not a URI: it carries
 * {@code "; "} separators, and {@code CambiumMigrationStrategy} hands its stamps to {@code URI.createURI}.
 *
 * <p>Thread-safety follows {@link MetamodelRegistry}, whose accessors are synchronized; the injected lookups must be
 * safe to call from a client thread.
 */
public final class CambiumContentTypeHandler implements ContentTypeHandler {

    /** The version parameter — what moves as a model is upgraded. */
    public static final String PARAM_VERSION = "v";

    /** The Java package parameter Cambium records alongside the nsURI; carried, never keyed on. */
    public static final String PARAM_PACKAGE = "pkg";

    private final MetamodelRegistry registry;
    private final ContentType workbench;
    private final Function<ContentType, Optional<EPackage>> metamodels;
    private final EmfModelMapper mapper;
    private final ModelUpgrader upgrader;
    private final Consumer<byte[]> onRegistered;

    /**
     * A Cambium handler for the version this process speaks.
     *
     * @param registry     the EMF metamodel registry this process resolves and registers into
     * @param workbench    this workbench's own Cambium content-type — the nsURI it holds and the version it is at; the
     *                     thing a stored content-type is compared against and the target an upgrade aims for
     * @param metamodels   the version-aware metamodel lookup: the {@link EPackage} for a given content-type, or empty
     *                     when this process holds no metamodel at that version. Version-aware because
     *                     {@link MetamodelRegistry} is keyed by nsURI alone and so can hold only one version at a time
     * @param mapper       the EMF mapper that owns the {@code Project ⇄ XMI} round trip (via
     *                     {@link CambiumMigrationStrategy})
     * @param upgrader     Cambium's {@code stream → stream} upgrader
     * @param onRegistered called with the {@code .ecore} bytes after a {@link #register} that added something new, for
     *                     a consumer that persists across restarts
     */
    public CambiumContentTypeHandler(MetamodelRegistry registry,
                                     ContentType workbench,
                                     Function<ContentType, Optional<EPackage>> metamodels,
                                     EmfModelMapper mapper,
                                     ModelUpgrader upgrader,
                                     Consumer<byte[]> onRegistered) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.metamodels = Objects.requireNonNull(metamodels, "metamodels");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.upgrader = Objects.requireNonNull(upgrader, "upgrader");
        this.onRegistered = Objects.requireNonNull(onRegistered, "onRegistered");
        if (!ContentType.SCHEME_CAMBIUM.equals(workbench.scheme())) {
            throw new IllegalArgumentException(
                    "the workbench content-type must be a " + ContentType.SCHEME_CAMBIUM + ": " + workbench);
        }
    }

    /** A Cambium handler with no persistence hook (registered metamodels live for this session). */
    public CambiumContentTypeHandler(MetamodelRegistry registry,
                                     ContentType workbench,
                                     Function<ContentType, Optional<EPackage>> metamodels,
                                     EmfModelMapper mapper,
                                     ModelUpgrader upgrader) {
        this(registry, workbench, metamodels, mapper, upgrader, bytes -> { });
    }

    @Override
    public String scheme() {
        return ContentType.SCHEME_CAMBIUM;
    }

    /**
     * Whether this process can read a model stamped {@code contentType} without fetching anything: its nsURI is
     * registered, and it was not written at a version <em>newer</em> than this workbench's.
     *
     * <p>A model that trails is resolvable — this process holds a metamodel it can upgrade <em>from</em>, which is
     * what {@link #upgradeTarget} then proposes. A model from the future is not: nothing here describes it, and the
     * only cure is to fetch that version's metamodel, which is a different artifact from the one already registered.
     *
     * <p>A content-type with no {@value #PARAM_VERSION}, or whose version cannot be compared to this workbench's,
     * falls back to the plain EMF question — is the nsURI registered — because an incomparable version is a claim
     * about ordering nobody can check, and guessing it either way invents a fetch or suppresses one.
     */
    @Override
    public boolean isResolvable(ContentType contentType) {
        if (!registry.isRegistered(contentType.identifier())) {
            return false;
        }
        return comparedToWorkbench(contentType).orElse(0) <= 0;
    }

    /** The {@code .ecore} bundle for the metamodel at {@code contentType}'s own version, or empty if this process holds none. */
    @Override
    public Optional<byte[]> backingArtifact(ContentType contentType) {
        return metamodels.apply(contentType).map(EmfMetamodels::toEcoreBundle);
    }

    /**
     * {@code <nsURI>@<version>} — or the bare nsURI when the content-type records no version, which is what a Cambium
     * stamp written before the version parameter existed looks like. Never {@link ContentType#format()}; see the class
     * javadoc.
     */
    @Override
    public String distributionKey(ContentType contentType) {
        return version(contentType).map(v -> contentType.identifier() + "@" + v).orElse(contentType.identifier());
    }

    @Override
    public void register(ContentType contentType, byte[] artifact) {
        if (!EmfMetamodels.registerBundle(registry, artifact).isEmpty()) {
            onRegistered.accept(artifact);
        }
    }

    /**
     * This workbench's content-type when {@code stored} names the same metamodel at an <em>older</em> version, else
     * empty — so a model at the current version, one from the future (which {@link #isResolvable} has already refused),
     * one of a different metamodel, and one with no comparable version all propose nothing.
     *
     * <p>Idempotent as the seam requires: the target is this workbench's own content-type, which compares equal to
     * itself, so asking again proposes nothing.
     */
    @Override
    public Optional<ContentType> upgradeTarget(ContentType stored) {
        return comparedToWorkbench(stored).filter(order -> order < 0).map(order -> workbench);
    }

    /**
     * Runs Cambium's upgrade for one {@code (from, to)} pair through {@link CambiumMigrationStrategy}, which owns the
     * {@code Project → XMI → Project} round trip either side of {@link ModelUpgrader}'s {@code stream → stream} step.
     *
     * <p>Both ends must be metamodels this process holds — {@code from} because the source has to be serialized under
     * the schema it was written at, {@code to} because the result has to be read back under the schema it is being
     * upgraded to. A missing end throws rather than falling back: upgrading through the wrong metamodel is how a
     * model's content is silently reshaped, and {@code upgradeOnCheckout} propagating the failure leaves the caller
     * with the older form under its own honest stamp.
     */
    @Override
    public Project upgrade(Project state, ContentType from, ContentType to) {
        Objects.requireNonNull(state, "state");
        EPackage source = metamodels.apply(Objects.requireNonNull(from, "from"))
                .orElseThrow(() -> new IllegalStateException("no metamodel held for the source content-type " + from));
        EPackage target = metamodels.apply(Objects.requireNonNull(to, "to"))
                .orElseThrow(() -> new IllegalStateException("no metamodel held for the target content-type " + to));
        return new CambiumMigrationStrategy(
                mapper, source, target, distributionKey(from), distributionKey(to), upgrader).migrate(state);
    }

    /**
     * No opinion — Cambium models are EMF models, so the RCP's existing lookup (the content types whose describer
     * declares the model's nsURI, as a generated content type's XMI namespace describer does) already routes them.
     * The schema-derived route exists for a family whose models declare no such content type; answering here would
     * add a second source of truth for a question the namespace already answers.
     */
    @Override
    public List<String> editorContentTypeIds(ContentType contentType) {
        return List.of();
    }

    /** The {@value #PARAM_VERSION} parameter, if the content-type records one. */
    private static Optional<String> version(ContentType contentType) {
        return contentType.param(PARAM_VERSION).filter(v -> !v.isBlank());
    }

    /**
     * How {@code stored} orders against this workbench — negative when it trails, zero when it matches, positive when
     * it runs ahead — or empty when the two cannot be ordered at all: a different nsURI, a missing version on either
     * side, or a version this comparison does not understand.
     */
    private Optional<Integer> comparedToWorkbench(ContentType stored) {
        if (!workbench.identifier().equals(stored.identifier())) {
            return Optional.empty();
        }
        Optional<String> mine = version(workbench);
        Optional<String> theirs = version(stored);
        if (mine.isEmpty() || theirs.isEmpty()) {
            return Optional.empty();
        }
        return compare(theirs.get(), mine.get());
    }

    /**
     * Dotted-decimal version order ({@code 2.9} before {@code 2.10}, {@code 2.4} before {@code 2.4.1}), or empty when
     * either version is not dotted decimals.
     *
     * <p>Empty rather than a lexicographic fallback, because the two disagree on the case that matters: string order
     * puts {@code 2.10} <em>before</em> {@code 2.9}, so a fallback would report a newer model as older and propose an
     * upgrade that runs the migration backwards. A scheme this does not understand is a question it declines to
     * answer, and both callers above treat "cannot be ordered" as "do nothing".
     */
    private static Optional<Integer> compare(String left, String right) {
        String[] a = left.split("\\.", -1);
        String[] b = right.split("\\.", -1);
        long[] as = new long[a.length];
        long[] bs = new long[b.length];
        try {
            for (int i = 0; i < a.length; i++) {
                as[i] = Long.parseLong(a[i].strip());
            }
            for (int i = 0; i < b.length; i++) {
                bs[i] = Long.parseLong(b[i].strip());
            }
        } catch (NumberFormatException notDottedDecimal) {
            return Optional.empty();
        }
        for (int i = 0; i < Math.max(as.length, bs.length); i++) {
            long l = i < as.length ? as[i] : 0;
            long r = i < bs.length ? bs[i] : 0;
            if (l != r) {
                return Optional.of(l < r ? -1 : 1);
            }
        }
        return Optional.of(0);
    }
}
