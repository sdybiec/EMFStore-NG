package com.humanfactor.emf.repository.drift;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * <b>A digest of project state</b> — the one definition of "are these two replicas the same model?", used by the
 * server where snapshots land, by a client verifying after checkout and update, and by the torture oracle.
 *
 * <h2>Canonicalisation is the whole problem, not hashing</h2>
 * Two correct replicas serialise differently. The wire model's feature-keyed maps are unordered, so key
 * <em>insertion</em> order is apply-order dependent: an actor that applied operations in one interleaving and a
 * serial replay that applied them in version order hold the same element's references as {@code {link,refs}}
 * versus {@code {refs,link}}. Identical models, different bytes. The browser oracle originally compared bytes and
 * reported correct merges as divergences.
 *
 * <p>Three rules, derived there and ported here rather than re-derived:
 *
 * <ol>
 *   <li><b>Object keys are sorted, recursively.</b> Key order is not part of a model's value.</li>
 *   <li><b>Elements are an identity set.</b> Element order is not semantic, so they are ordered by id.</li>
 *   <li><b>Value-array order is preserved.</b> Multi-valued attributes and references are <em>indexed</em>, and
 *       their converged order is a merge guarantee.</li>
 * </ol>
 *
 * Rule 3 is the trap and is worth stating on its own:
 *
 * <blockquote>The tempting one-line fix — canonicalise everything — would also reorder multi-valued features,
 * making the digest blind to a genuine ordering divergence. That is one of the few things a state digest is
 * uniquely good at catching. <b>The fix for a too-strict oracle has to be as narrow as the thing that was wrong
 * with it.</b></blockquote>
 *
 * <p>Measured on the cross-process torture scenario, both replicas hold a multi-valued attribute in the same
 * <em>non-obvious</em> order. Sorting would have discarded that result and never said so.
 *
 * <h2>Why this is built on {@link WireCodec} rather than reading the model directly</h2>
 * The hard part of "what is this value?" is already solved and already tested: {@code WireCodec} encodes an
 * attribute with a <b>kind tag so its exact Java type round-trips</b>, on both the JSON and binary paths. A
 * canonicaliser that walked {@link com.humanfactor.emf.repository.model.ModelElement} itself would be a second
 * answer to that question, and the second answer is the one that drifts — which is the defect this whole feature
 * exists to detect, reproduced in its own detector.
 *
 * <p>It also makes the digest type-sensitive for free, which is correct rather than merely convenient: a value
 * stored as {@code Integer 1} and one stored as {@code Long 1} are different model content, and because both
 * transports round-trip the exact type, two honest replicas never disagree about it.
 *
 * <h2>What is in the digest, and what is deliberately not</h2>
 * A digest that excludes something is a checksum with a blind spot, which is fine and only fine if it is written
 * down:
 *
 * <ul>
 *   <li><b>In</b> — every element's id, type, attributes, references, maps, feature maps and multi-valued
 *       attributes. That is the whole of {@code WireCodec.encodeElement}.</li>
 *   <li><b>In: reserved structure</b>, because it is model content. Note it changes on operations a user did not
 *       make, so a reserved-structure edit legitimately moves the digest.</li>
 *   <li><b>Out: attachment bytes.</b> A {@code File} node's hash is model content and is digested with the rest
 *       of its element; the bytes it points at are not. A client that never opened an attachment still holds a
 *       correct model.</li>
 *   <li><b>Out: tags.</b> Server-side, movable, not part of the versioned graph.</li>
 *   <li><b>Out: branch heads.</b> This is the digest of a state at a version, not of a project's shape.</li>
 * </ul>
 *
 * <h2>The canonical form is a compatibility surface</h2>
 * Once a digest is stored on a version, changing the canonical form invalidates every stored digest. That is why
 * the form is pinned by a golden test rather than left to whatever {@link Json#write} happens to emit: serialising
 * through the shared writer keeps one serializer in the tree, and the golden makes any change to it fail loudly
 * here, naming this surface, instead of silently invalidating history.
 *
 * <h2>The parity obligation, and how it was met</h2>
 * §4 of the design note requires the transpiled engine to produce an <em>identical</em> digest before the browser
 * tier can verify anything. Two things had to be true for that, and neither was:
 *
 * <ol>
 *   <li><b>The canonical form had to be portable.</b> It was not — {@code Json.writeNumber} rendered a double
 *       through {@code Double.toString}, which J2CL emulates by deferring to JavaScript, so identical models
 *       serialised differently in the two runtimes. Three value kinds were broken this way and are fixed at the
 *       source; all thirteen now cross the parity corpus and agree byte for byte.</li>
 *   <li><b>The hash had to exist in the browser.</b> It could not: this class used {@link java.security
 *       .MessageDigest}, which J2CL does not emulate, which is why this class was excluded from the browser
 *       closure. It now uses {@link Sha256} — one implementation, transpiled, called by both runtimes — so
 *       identity is by construction rather than by agreement.</li>
 * </ol>
 *
 * <p>What is still owed is the fixture class that would exercise rule 1 rather than assume it: the corpus proves
 * the two engines write the same bytes, and a digest computed over fixtures that already agree byte for byte
 * never exercises canonicalisation at all. That needs <b>cross-order feature insertion</b> — the same model
 * reached two ways, asserting the digests are equal <em>and</em> the raw bytes are not. See §7 of the note.
 */
public final class ProjectDigest {

    /** The algorithm marker every digest carries, so a stored value says what produced it. */
    public static final String PREFIX = "sha256:";

    private ProjectDigest() {
    }

    /**
     * The digest of a project's state: {@value #PREFIX} followed by the hex SHA-256 of {@link #canonicalForm}.
     *
     * <p><b>Computed one element at a time rather than from the string</b>, which is the whole of the change and
     * none of the meaning: the bytes hashed are exactly the bytes {@link #canonicalForm} returns, and
     * {@code ProjectDigestTest} asserts that against the string form for every shape it knows how to build.
     *
     * <p>It had to change because this method was the most expensive thing in a commit. {@link #canonicalForm}
     * holds four full representations of the project at once — the wire encoding, the canonical copy with its keys
     * sorted, the JSON string and the UTF-8 bytes of it — and every commit that stores a snapshot pays it.
     * Measured on minimal elements that is about <b>5 KB of transient heap per element</b>: 6 MB at a thousand,
     * 63 MB at ten thousand, 202 MB at forty thousand, and linear beyond. A client importing a
     * forty-thousand-file music library in batches ran a 2 GB heap out of memory part way through, and was
     * quadratic on the way there because every one of its two hundred commits digested the whole project again.
     *
     * <p><b>"On every commit" is what this paragraph used to say</b>, naming
     * {@code VersioningEngine.prepareSnapshot}. That is wrong and was wrong in the direction that costs the most:
     * all three prepare paths return a snapshotless decision before reaching here when the policy says none is
     * due, so the digest runs on one commit in {@code interval}, not on all of them. The sentence survived
     * because nothing reads a javadoc for a count — and it is exactly the sentence somebody measuring this method
     * reads first.
     *
     * <h2>What it costs now, and which instrument says so</h2>
     *
     * <p>Re-measured by {@code WhereACommitsAllocationGoesTest} (2026-10-03), because streaming moved the peak
     * and left the rate. This method is <b>65 % of a snapshot commit's allocation</b> — ~7,100 bytes per element
     * at 18,401 elements, and flat per element from 288 upwards — against 848 bytes, flat rather than per
     * element, for applying the change package the commit exists to store. On a 4,601-element project it costs
     * about <b>8,800 ns and 6,800 bytes per element</b>, split:
     *
     * <ul>
     *   <li><b>serialise</b> ({@link WireCodec#encodeElement} then {@link Json#write}) — 15.2 MB,
     *       2,500–4,100 ns per element</li>
     *   <li><b>hash</b> ({@link Sha256}) — 1.3 MB, ~4,000 ns per element</li>
     *   <li><b>canonicalise and framing</b>, the remainder — 650–2,200 ns per element</li>
     * </ul>
     *
     * <p>The two instruments rank those differently and that is the finding rather than a curiosity: <b>the hash
     * is 4 % of the digest's bytes and about 45 % of its time.</b> A reading taken in bytes alone — which is
     * what a garbage-collection symptom asks for — attributes almost nothing to it and would send the next
     * change entirely at the serialiser. {@code MessageDigest} over the same bytes costs ~1,200 ns per element,
     * so the portable hash is 3.0–3.6× it here.
     *
     * <p>The ranges are not hedging. The totals are steady to about 2 % between runs (8,911 / 8,726 / 8,710 ns
     * per element) while the terms inside move, and the first version of that test reported the hash as 0.3 ms,
     * 19.5 ms, 17.1 ms and 21.8 ms on four runs because it derived each phase by subtracting one whole loop from
     * another. Its own javadoc records what that cost to find out.
     *
     * <p>Streaming makes the peak one element rather than one project. The framing is written by hand because it
     * is one key and one array — {@code Json.write(Map.of("elements", list))} is {@code {"elements":[} then each
     * element's encoding separated by commas then {@code ]}}, with no whitespace anywhere — and that identity is
     * itself asserted rather than assumed, because a digest that silently changed would invalidate every stored
     * value at once.
     *
     * <p>{@link #canonicalForm} is untouched and still builds the string. It has two callers that need the text
     * itself — {@link #differences} and an operator asking what the digest saw — and neither is on a commit path.
     */
    public static String of(Project project) {
        Sha256.Utf8Writer out = Sha256.streaming().utf8Writer();
        out.put("{\"elements\":[");
        boolean first = true;
        for (Map.Entry<String, ModelElementId> element : idsInCanonicalOrder(project).entrySet()) {
            if (!first) {
                out.put(',');
            }
            first = false;
            // The wire map is built, written straight through to the hash in canonical key order, and dropped.
            // No sorted copy of it and no string of it: this is the line the whole change is for.
            //
            // `elementForReading` and not `element`, because this walk visits every element of the project and a
            // project backed by a stored snapshot's bytes has to keep what `element` hands out (ADR 0017 §4.4).
            // Digesting through `element` would make the whole library resident to hash it, which is the shape
            // of the cost this digest already avoided once by streaming instead of building a string.
            Json.write(new DigestSink(out),
                    WireCodec.encodeElement(project.elementForReading(element.getValue())), true);
        }
        out.put("]}");
        return PREFIX + out.hex();
    }

    /**
     * The {@link Json.Sink} that puts the writer's characters into a digest instead of a string.
     *
     * <p>All of two methods, and the reason it is this small is the point: the escaping, the number format and
     * the canonical key order are all {@code Json}'s, unchanged, so there is still exactly one answer to "what
     * are these bytes?" and the streaming path cannot drift from the string {@link #canonicalForm} returns.
     * {@code ProjectDigestTest} holds the two against each other for every shape it can build.
     */
    private record DigestSink(Sha256.Utf8Writer out) implements Json.Sink {

        @Override
        public void put(char c) {
            out.put(c);
        }

        @Override
        public void put(String text) {
            out.put(text);
        }
    }

    /**
     * The element ids in the order rule 2 puts them in, holding only the ids.
     *
     * <p>A {@link TreeMap} for the same reason {@link #encodedElements} uses one — the ordering <em>is</em> the
     * rule — and keyed on {@code id.value()} because that is what {@code WireCodec} writes as an element's
     * {@code id} and therefore what the map form sorted on. Keeping the last of a repeated id matches what
     * {@code put} into that map did, so a project that somehow held two elements under one id digests the same
     * either way rather than differing only in the streaming path.
     */
    private static Map<String, ModelElementId> idsInCanonicalOrder(Project project) {
        Map<String, ModelElementId> ids = new TreeMap<>();
        for (ModelElementId id : project.elementIds()) {
            ids.put(id.value(), id);
        }
        return ids;
    }

    /**
     * The exact text that is hashed — the thing to look at when two digests differ and the reason is not obvious.
     *
     * <p>Public because a digest nobody can explain is a digest nobody trusts: an operator comparing two replicas
     * needs to be able to see what the digest saw, and a test that pins the canonical form has to be able to read
     * it. It is also the input to {@link #differences}.
     */
    public static String canonicalForm(Project project) {
        List<Object> elements = new ArrayList<>(encodedElements(project).values());
        return Json.write(Map.of("elements", elements));
    }

    /**
     * Where two projects differ, as {@code element.facet} lines naming both sides, capped at {@code limit}.
     *
     * <p>A mismatch report that says only "not equal" is a report nobody can act on. It tells an operator their
     * model is wrong and nothing else, and the interesting distinction — a genuine divergence versus two replicas
     * holding the same value in a different representation — is exactly the one it hides. The canonicaliser makes
     * an element-level first difference cheap, so that is what belongs in the error.
     */
    public static List<String> differences(Project expected, Project actual, int limit) {
        Map<String, Object> left = encodedElements(expected);
        Map<String, Object> right = encodedElements(actual);
        Set<String> ids = new TreeSet<>(left.keySet());
        ids.addAll(right.keySet());

        List<String> out = new ArrayList<>();
        int examined = 0;
        for (String id : ids) {
            if (out.size() >= limit) {
                out.add("… and more: " + (ids.size() - examined) + " further element(s) not compared");
                break;
            }
            examined++;
            Object a = left.get(id);
            Object b = right.get(id);
            if (a == null || b == null) {
                out.add(id + ": present only in the " + (a == null ? "actual" : "expected") + " project");
                continue;
            }
            differingFacets(id, asMap(a), asMap(b), out);
        }
        return out;
    }

    private static void differingFacets(String id, Map<?, ?> a, Map<?, ?> b, List<String> out) {
        for (String facet : List.of("type", "attributes", "references", "maps", "featureMaps", "multiAttributes")) {
            String left = Json.write(a.get(facet));
            String right = Json.write(b.get(facet));
            if (!left.equals(right)) {
                out.add(id + "." + facet + ":\n      expected = " + left + "\n      actual   = " + right);
            }
        }
    }

    /**
     * Every element's canonical encoding, keyed and ordered by element id (rule 2).
     *
     * <p>A {@link TreeMap} rather than a sort afterwards, because the ordering <em>is</em> the rule and putting it
     * in the data structure makes it impossible to forget at one of the two call sites.
     */
    private static Map<String, Object> encodedElements(Project project) {
        Map<String, Object> byId = new TreeMap<>();
        for (Object element : asList(WireCodec.encodeProject(project).get("elements"))) {
            Map<?, ?> encoded = asMap(element);
            byId.put(String.valueOf(encoded.get("id")), canonical(encoded));
        }
        return byId;
    }

    /**
     * Rule 1 and rule 3 together: object keys sorted recursively, arrays left exactly as they are.
     *
     * <p>The body moved to {@link CanonicalForm} when {@link HistoryChain} needed the same treatment for an
     * operation's encoding. It is delegated rather than duplicated: two implementations of "what are these
     * bytes?" drifting apart is the defect this class detects, and keeping a private copy here would have
     * reproduced it inside the detector. The golden test on {@link #canonicalForm} is what proves the move
     * changed nothing.
     */
    private static Object canonical(Object value) {
        return CanonicalForm.canonical(value);
    }

    private static List<?> asList(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static Map<?, ?> asMap(Object value) {
        return value instanceof Map<?, ?> map ? map : Map.of();
    }
}
