package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.editor.EditorSelection;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Says which editor a model opened in and why, in one sentence for the Error Log.
 *
 * <p><b>Why this exists.</b> Editor selection ({@code vellum-rcp-emf-onboarding.md} §4.1) ends in the reflective
 * editor whenever no lookup finds a purpose-built editor, and until this it did so in silence: a model with a
 * generated editor that the lookup could not reach opened reflectively, with nothing anywhere saying which content
 * types were tried or what each was bound to. The reflective editor renders the generated item providers (§3.1), so
 * the two editors look alike, and "which editor is this, and why" had no answer short of a debugger.
 *
 * <p>Pure: the opener records the lookups as the selector makes them and hands them here, so what the report says is
 * what the selector did, not a second derivation of it.
 */
public final class EditorChoiceReport {

    /**
     * Where a content-type id came from: the family that owns the model's schema, a content type that declares the
     * model's namespace, or a base type of one.
     */
    public enum Source {
        SCHEMA("from the schema"),
        NAMESPACE("declared for the namespace"),
        BASE_TYPE("a base type");

        private final String phrase;

        Source(String phrase) {
            this.phrase = phrase;
        }
    }

    /**
     * One lookup the selector made, in the order it made it.
     *
     * @param contentTypeId the content type looked up
     * @param source        where the id came from
     * @param editorId      the editor bound to it, or {@code null} when none is
     */
    public record Lookup(String contentTypeId, Source source, String editorId) {
    }

    private EditorChoiceReport() {
    }

    /**
     * The decision, without the model's name: what was chosen, every content-type lookup and what it found, every
     * editor declared by file extension that was weighed ({@code byExtension}, {@code null} when a content type found
     * one and they were not consulted), and — when the choice is the reflective editor for a metamodel with generated
     * code — why a generated editor may not have been found.
     * This is the part that is the same for every model of a metamodel, so it is also what a report is deduplicated by.
     *
     * @param generatedPackage the class of the metamodel's generated {@code EPackage}, or {@code null} when the
     *                         metamodel is dynamic or not registered
     */
    public static String decision(List<Lookup> lookups, ExtensionBoundEditors.Choice byExtension,
            EditorSelection selection, Set<String> fallbackEditorIds, String generatedPackage) {
        StringBuilder text = new StringBuilder(selection.isReflective()
                ? "the reflective editor" : selection.editorId());
        text.append(". ");
        if (lookups.isEmpty()) {
            text.append("No content type matched: none declares this namespace and the schema offered none.");
        } else {
            StringJoiner tried = new StringJoiner("; ", "Content types tried, most specific first: ", ".");
            for (Lookup lookup : lookups) {
                tried.add(lookup.contentTypeId() + " (" + lookup.source().phrase + ") "
                        + outcome(lookup, fallbackEditorIds));
            }
            text.append(tried);
        }
        if (byExtension != null) {
            if (byExtension.lookups().isEmpty()) {
                text.append(" No editor declared by file extension is linked to this namespace.");
            } else {
                StringJoiner found = new StringJoiner("; ", " Editors declared by file extension: ", ".");
                for (ExtensionBoundEditors.Lookup lookup : byExtension.lookups()) {
                    ExtensionBoundEditors.Candidate candidate = lookup.candidate();
                    found.add(candidate.editorId() + " (extensions " + String.join(", ", candidate.extensions())
                            + "; " + candidate.link().phrase() + ") → " + lookup.verdict().phrase());
                }
                text.append(found);
            }
        }
        if (selection.isReflective() && generatedPackage != null) {
            text.append(" The metamodel has generated code (").append(generatedPackage)
                    .append("), so it may have a generated editor as well. One is found through a")
                    .append(" contentTypeBinding to a content type that declares this namespace, or, declared with")
                    .append(" extensions=, when its bundle registers the namespace or requires the bundle that")
                    .append(" registers its item providers; and it is taken only if its bundle requires the one that")
                    .append(" provides VellumCommandStack, as an editor generated with the Vellum templates does.");
        }
        return text.toString();
    }

    /** The whole report: {@link #decision} with the model it was made for. */
    public static String message(String modelName, String nsUri, String decision) {
        return "Opening " + modelName + " (" + nsUri + ") in " + decision;
    }

    private static String outcome(Lookup lookup, Set<String> fallbackEditorIds) {
        if (lookup.editorId() == null) {
            return "→ no editor bound";
        }
        if (fallbackEditorIds.contains(lookup.editorId())) {
            return "→ " + lookup.editorId() + ", passed over as a generic or reflective editor";
        }
        // The selector stops at the first editor that is not a fallback, so this is the last lookup and the choice.
        return "→ " + lookup.editorId() + ", chosen";
    }

    /**
     * The decisions already reported, so each metamodel's is logged once per session and again only when it changes,
     * rather than on every open. Keyed by namespace and {@link #decision} together, never by the model's name.
     */
    public static final class Seen {

        private final Set<String> seen = ConcurrentHashMap.newKeySet();

        /** True the first time this metamodel's decision reads this way. */
        public boolean firstTime(String nsUri, String decision) {
            return seen.add(nsUri + '\n' + decision);
        }
    }
}
