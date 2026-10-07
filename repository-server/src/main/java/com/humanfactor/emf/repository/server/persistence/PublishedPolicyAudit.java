package com.humanfactor.emf.repository.server.persistence;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What the server can say about the containment policy it is checking against — ADR 0018 phase 4's answer to
 * the failure mode phase 3 introduced.
 *
 * <h2>The failure mode</h2>
 * ADR 0018 §7: "anything that moves derivation client-side means the server can be checking an older vocabulary
 * than the metamodel in use." Phase 3 made that sharper rather than milder. A client now publishes
 * {@code Type.feature} pairs; a server from before phase 3 matches bare names, finds none of them, and installs
 * its containment constraints <b>inert</b> — walking no edges and reporting clean, which is indistinguishable
 * from a project with nothing wrong. The reverse direction is safe, because a bare-name vocabulary still
 * answers coarsely.
 *
 * <h2>What can be checked without parsing a metamodel, and what cannot</h2>
 * The invariant this server is built on is that it never parses a metamodel (ADR 0001, ADR 0008): they are
 * stored as opaque bytes so that only the EMF client kit depends on EMF. Two questions survive that invariant:
 *
 * <ul>
 *   <li><b>Is the vocabulary qualified?</b> An entry containing a dot is a {@code Type.feature} pair. A policy
 *       with no pairs at all was published by a client older than phase 3, or typed by an operator — which is
 *       the same coarse answer either way, and worth saying out loud rather than inferring from green checks.</li>
 *   <li><b>Do the names it declares still occur in the metamodel?</b> Asking whether a byte sequence contains
 *       {@code "audioContents"} is not parsing, and it catches the case that matters: a feature renamed or
 *       removed since the policy was published is a policy describing a metamodel that no longer exists.</li>
 * </ul>
 *
 * <p><b>What cannot be checked here is the other direction</b>, and it is the more likely one: a metamodel that
 * has <em>gained</em> a containment feature the policy never heard of. The bytes do not say which references are
 * containment in any form this class is willing to read, and guessing from an attribute spelling would be
 * parsing by another name. Settling that needs the digest of the metamodel the policy was derived from, stored
 * beside the policy — a column, a migration and a provider method, which phase 4 does not build. Stated so the
 * absence is a decision rather than an oversight.
 *
 * <h2>A positive witness first, or the negatives mean nothing</h2>
 * The name scan has a vacuity trap that would make it worse than useless. If the stored bytes are not text this
 * class can read — a compressed or binary form, an encoding it guessed wrong — then <em>no</em> name occurs, and
 * a naive scan would report every single declared feature as missing from the metamodel. That is a wall of false
 * alarms pointing at the one explanation that is not the cause.
 *
 * <p>So the scan requires a witness: at least one declared name must occur before any absent name is reported.
 * With no witness the audit says it could not read the metamodel and makes no claim about staleness at all,
 * which is the honest answer and the one that does not train an operator to ignore it.
 */
public record PublishedPolicyAudit(Origin origin, List<String> vocabulary, boolean qualified,
                                   List<String> namesAbsentFromTheMetamodel, boolean metamodelLegible) {

    /** Where the vocabulary the server is checking against came from. */
    public enum Origin {

        /** The client published it at share time — the precise case, and since phase 3 possibly pair-form. */
        PUBLISHED,

        /** Nothing was published, so the node's {@code vellum.soft-conflicts.containment-features} is in use. */
        CONFIGURED,

        /** Neither: the containment constraints are installed and inert, walking no edges. */
        NONE
    }

    public PublishedPolicyAudit(Origin origin, List<String> vocabulary, boolean qualified,
                                List<String> namesAbsentFromTheMetamodel, boolean metamodelLegible) {
        this.origin = origin;
        this.vocabulary = List.copyOf(vocabulary);
        this.qualified = qualified;
        this.namesAbsentFromTheMetamodel = List.copyOf(namesAbsentFromTheMetamodel);
        this.metamodelLegible = metamodelLegible;
    }

    /**
     * Audits the policy this node would check {@code projectId} against.
     *
     * <p>Resolution mirrors {@code ServerLauncher.containmentFor} exactly — published first, configured as the
     * fallback — because an audit of a different vocabulary than the one in use would be worse than none.
     */
    public static PublishedPolicyAudit of(PersistenceProvider provider, String projectId,
                                          List<String> configured) {
        Optional<String> published = provider.containment(projectId).filter(p -> !p.isBlank());
        Origin origin;
        List<String> vocabulary;
        if (published.isPresent()) {
            origin = Origin.PUBLISHED;
            vocabulary = split(published.get());
        } else if (!configured.isEmpty()) {
            origin = Origin.CONFIGURED;
            vocabulary = List.copyOf(configured);
        } else {
            origin = Origin.NONE;
            vocabulary = List.of();
        }

        boolean qualified = vocabulary.stream().anyMatch(entry -> entry.indexOf('.') > 0);
        Set<String> names = declaredNames(vocabulary);

        Optional<byte[]> content = provider.metamodelContent(projectId);
        if (content.isEmpty() || names.isEmpty()) {
            // Nothing to compare against. Not a staleness finding, and saying so is the point.
            return new PublishedPolicyAudit(origin, vocabulary, qualified, List.of(), content.isPresent());
        }

        String text = new String(content.get(), StandardCharsets.UTF_8);
        List<String> absent = new ArrayList<>();
        boolean witness = false;
        for (String name : names) {
            if (text.contains(name)) {
                witness = true;
            } else {
                absent.add(name);
            }
        }
        // Without a witness the bytes are not text this class can read, so the absences are about the reader.
        return new PublishedPolicyAudit(origin, vocabulary, qualified,
                witness ? absent : List.of(), witness);
    }

    /** Whether anything here is worth an operator's attention. */
    public boolean looksStale() {
        return !namesAbsentFromTheMetamodel.isEmpty();
    }

    /**
     * Whether the vocabulary predates the {@code (type, feature)} key — a published policy carrying no pairs.
     *
     * <p>Only meaningful for {@link Origin#PUBLISHED}. An operator's configured line cannot carry pairs at all
     * (ADR 0018 §6.5 retains the coarse form there deliberately), so calling it "unqualified" would be
     * reporting a design decision as a defect.
     */
    public boolean publishedBeforeTheTypeKey() {
        return origin == Origin.PUBLISHED && !qualified && !vocabulary.isEmpty();
    }

    /** What an operator should be told, in one line per thing worth telling them. */
    public String explain() {
        List<String> notes = new ArrayList<>();
        if (origin == Origin.NONE) {
            notes.add("no containment policy: the containment constraints are installed and inert, so a clean "
                    + "result from them means nothing");
        }
        if (publishedBeforeTheTypeKey()) {
            notes.add("the published policy carries no Type.feature pairs, so it was published by a client "
                    + "older than the type key and every reused feature name still collapses (ADR 0018)");
        }
        if (looksStale()) {
            notes.add("the policy declares " + namesAbsentFromTheMetamodel
                    + ", which do not occur in this project's stored metamodel -- the policy describes a "
                    + "metamodel this project no longer uses");
        }
        if (origin == Origin.PUBLISHED && !metamodelLegible) {
            notes.add("this project's metamodel could not be read as text, so no name comparison was made; "
                    + "absence of findings here is absence of evidence");
        }
        return notes.isEmpty()
                ? "the policy in use is qualified where it can be and names nothing the metamodel lacks"
                : String.join("\n", notes);
    }

    private static List<String> split(String commaSeparated) {
        List<String> entries = new ArrayList<>();
        for (String entry : commaSeparated.split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) {
                entries.add(trimmed);
            }
        }
        return entries;
    }

    /** Every bare name in the vocabulary: a pair contributes its type and its feature, both of which must exist. */
    private static Set<String> declaredNames(List<String> vocabulary) {
        Set<String> names = new LinkedHashSet<>();
        for (String entry : vocabulary) {
            int dot = entry.lastIndexOf('.');
            if (dot > 0 && dot < entry.length() - 1) {
                names.add(entry.substring(0, dot));
                names.add(entry.substring(dot + 1));
            } else {
                names.add(entry);
            }
        }
        return names;
    }
}
