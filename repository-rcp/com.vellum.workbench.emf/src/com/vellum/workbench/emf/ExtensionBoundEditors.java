package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExtensionRegistry;
import org.eclipse.core.runtime.Platform;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.wiring.BundleWire;
import org.osgi.framework.wiring.BundleWiring;

/**
 * Finds an editor for a namespace among the editors declared by <b>file extension</b>, for when no content type
 * declares the namespace (drill-down {@code vellum-rcp-emf-onboarding.md} §4.1).
 *
 * <h2>Why a second axis</h2>
 * EMF's editor template writes a {@code contentTypeBinding} only when the genmodel names a content type, and
 * {@code extensions="…"} on the {@code <editor>} otherwise. A file extension says nothing about a namespace, and a
 * Vellum model has no file, so such an editor was never found and lost to the reflective editor. What links it to a
 * namespace is the bundle it lives in, read here from the extension registry and the OSGi wiring:
 * <ul>
 *   <li><b>its own bundle</b> registers the namespace's generated package or its item providers, as a genmodel that
 *       puts every tier in one plug-in leaves it; or</li>
 *   <li><b>it requires the bundle</b> that registers the namespace's item providers, as EMF's default layout of
 *       model, edit and editor plug-ins leaves it, the editor requiring its edit plug-in.</li>
 * </ul>
 * Only item providers count at one remove, never a bundle that merely registers the package: an editor of anything
 * requires {@code org.eclipse.emf.ecore}, which registers Ecore's, and would otherwise be an Ecore editor.
 *
 * <h2>Only an editor that can record</h2>
 * A live model is edited through {@link VellumCommandStack}, and an editor that builds another stack is refused when
 * it opens ({@code UnsupportedCommandStackException}). The model then opens in the reflective editor instead
 * ({@code ModelEditorOpener.openIn}), but only after the refused editor has opened and closed in front of the user. An
 * editor found by extension is most often a stock EMF editor, so a candidate is taken only when its bundle is wired to
 * the bundle that provides {@code VellumCommandStack}, which the Vellum editor templates require. One that is not is
 * reported and passed over, and the model goes straight to the reflective editor. The wiring is a bundle-level guess,
 * so an editor that passes it and still builds another stack is caught by the fallback.
 *
 * <h2>One or none</h2>
 * The nearer link wins, its own bundle before a required one. A tie is broken by the extension EMF's genmodel uses by
 * default, the package's name in lower case. Still more than one, and none is chosen: picking among editors by
 * registry order is the ambiguity the content-type axis was chosen to avoid, and the report names them all.
 */
public final class ExtensionBoundEditors {

    /** How an editor is linked to the namespace, nearest first. */
    public enum Link {
        OWN_BUNDLE("its own bundle registers the namespace"),
        REQUIRED_BUNDLE("it requires the bundle that registers the namespace's item providers");

        private final String phrase;

        Link(String phrase) {
            this.phrase = phrase;
        }

        /** The words the report uses. */
        public String phrase() {
            return phrase;
        }
    }

    /**
     * An editor declared by file extension and linked to the namespace.
     *
     * @param editorId   the editor's id
     * @param extensions the file extensions it declares
     * @param link       how it is linked
     * @param records    whether its bundle is wired to the bundle that provides {@link VellumCommandStack}
     */
    public record Candidate(String editorId, List<String> extensions, Link link, boolean records) {
    }

    /** What became of a candidate. */
    public enum Verdict {
        CHOSEN("chosen"),
        CANNOT_RECORD("passed over: its bundle does not require the one that provides VellumCommandStack, so it"
                + " cannot record a live model"),
        FARTHER("passed over: another is linked more closely"),
        UNCONVENTIONAL("passed over: as closely linked as the one chosen, whose extensions name the package"),
        AMBIGUOUS("not chosen: as closely linked as another, so none is"),
        GENERIC("passed over as a generic or reflective editor");

        private final String phrase;

        Verdict(String phrase) {
            this.phrase = phrase;
        }

        /** The words the report uses. */
        public String phrase() {
            return phrase;
        }
    }

    /**
     * A candidate and its verdict.
     *
     * @param candidate the editor
     * @param verdict   what became of it
     */
    public record Lookup(Candidate candidate, Verdict verdict) {
    }

    /**
     * The outcome over every candidate.
     *
     * @param lookups  each candidate and its verdict, in registry order
     * @param editorId the editor chosen, or {@code null}
     */
    public record Choice(List<Lookup> lookups, String editorId) {
    }

    private static final String EDITORS = "org.eclipse.ui.editors";
    private static final String PACKAGES = "org.eclipse.emf.ecore.generated_package";
    private static final String ITEM_PROVIDERS = "org.eclipse.emf.edit.itemProviderAdapterFactories";

    private ExtensionBoundEditors() {
    }

    /**
     * Chooses among {@code candidates}: one that can record, not generic, the nearest linked, and among equals the one
     * whose extensions include {@code packageName} in lower case; none when that still leaves more than one.
     */
    public static Choice choose(List<Candidate> candidates, String packageName, Set<String> fallbackEditorIds) {
        List<Candidate> eligible = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (candidate.records() && !fallbackEditorIds.contains(candidate.editorId())) {
                eligible.add(candidate);
            }
        }
        Link nearest = eligible.stream().map(Candidate::link).min(Enum::compareTo).orElse(null);
        List<Candidate> closest = eligible.stream().filter(candidate -> candidate.link() == nearest).toList();
        if (closest.size() > 1 && packageName != null) {
            String conventional = packageName.toLowerCase(Locale.ROOT);
            List<Candidate> named = closest.stream().filter(c -> c.extensions().contains(conventional)).toList();
            if (named.size() == 1) {
                closest = named;
            }
        }
        Candidate chosen = closest.size() == 1 ? closest.get(0) : null;

        List<Lookup> lookups = new ArrayList<>();
        for (Candidate candidate : candidates) {
            Verdict verdict;
            if (fallbackEditorIds.contains(candidate.editorId())) {
                verdict = Verdict.GENERIC;
            } else if (!candidate.records()) {
                verdict = Verdict.CANNOT_RECORD;
            } else if (candidate == chosen) {
                verdict = Verdict.CHOSEN;
            } else if (candidate.link() != nearest) {
                verdict = Verdict.FARTHER;
            } else {
                verdict = chosen != null ? Verdict.UNCONVENTIONAL : Verdict.AMBIGUOUS;
            }
            lookups.add(new Lookup(candidate, verdict));
        }
        return new Choice(List.copyOf(lookups), chosen == null ? null : chosen.editorId());
    }

    /** The editors declared by file extension that the running platform links to {@code nsUri}, in registry order. */
    public static List<Candidate> candidates(String nsUri) {
        IExtensionRegistry extensions = Platform.getExtensionRegistry();
        if (nsUri == null || nsUri.isBlank() || extensions == null) {
            return List.of();
        }
        Set<String> packageBundles = contributorsDeclaring(extensions, PACKAGES, "package", nsUri);
        Set<String> itemProviderBundles = contributorsDeclaring(extensions, ITEM_PROVIDERS, "factory", nsUri);
        if (packageBundles.isEmpty() && itemProviderBundles.isEmpty()) {
            return List.of();
        }
        Bundle recorder = FrameworkUtil.getBundle(VellumCommandStack.class);
        List<Candidate> candidates = new ArrayList<>();
        for (IConfigurationElement editor : extensions.getConfigurationElementsFor(EDITORS)) {
            String id = editor.getAttribute("id");
            List<String> declared = extensionsOf(editor.getAttribute("extensions"));
            if (!"editor".equals(editor.getName()) || id == null || id.isBlank() || declared.isEmpty()) {
                continue;
            }
            String contributor = editor.getContributor().getName();
            Set<String> required = requiredBundles(Platform.getBundle(contributor));
            Link link;
            if (packageBundles.contains(contributor) || itemProviderBundles.contains(contributor)) {
                link = Link.OWN_BUNDLE;
            } else if (required.stream().anyMatch(itemProviderBundles::contains)) {
                link = Link.REQUIRED_BUNDLE;
            } else {
                continue;
            }
            boolean records = recorder != null && (contributor.equals(recorder.getSymbolicName())
                    || required.contains(recorder.getSymbolicName()));
            candidates.add(new Candidate(id, declared, link, records));
        }
        return List.copyOf(candidates);
    }

    private static Set<String> contributorsDeclaring(IExtensionRegistry extensions, String point, String element,
            String nsUri) {
        Set<String> contributors = new LinkedHashSet<>();
        for (IConfigurationElement declaration : extensions.getConfigurationElementsFor(point)) {
            if (element.equals(declaration.getName()) && nsUri.equals(declaration.getAttribute("uri"))) {
                contributors.add(declaration.getContributor().getName());
            }
        }
        return contributors;
    }

    /** The bundles {@code bundle} is wired to, by any requirement: required bundles and imported packages alike. */
    private static Set<String> requiredBundles(Bundle bundle) {
        Set<String> names = new LinkedHashSet<>();
        BundleWiring wiring = bundle == null ? null : bundle.adapt(BundleWiring.class);
        if (wiring == null) {
            return names;
        }
        for (BundleWire wire : wiring.getRequiredWires(null)) {
            names.add(wire.getProvider().getBundle().getSymbolicName());
        }
        return names;
    }

    private static List<String> extensionsOf(String attribute) {
        if (attribute == null || attribute.isBlank()) {
            return List.of();
        }
        return Arrays.stream(attribute.split(",")).map(String::trim).filter(e -> !e.isEmpty()).toList();
    }
}
