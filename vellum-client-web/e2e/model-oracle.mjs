/**
 * The shared value-equality oracle for the browser torture tiers (browser-storage, multi-process).
 *
 * <p>Both tiers ask the same question of a converged model — *are these replicas the same value?* — and both used to
 * answer it with a local `JSON.stringify`. That is two oracles, and they had already drifted: browser-storage compared two
 * attributes, multi-process compared whole elements, and neither canonicalised anything. This is the one definition, so a
 * weakness found in one tier cannot survive in the other.
 *
 * <p><b>It is still a second implementation of the production canonicaliser, and that is now deliberate rather
 * than unexamined.</b> `ProjectDigest` is the authority on "the same model"; this file exists because a
 * divergence report has to be *readable*, and a digest mismatch says only that two 64-character strings differ.
 * So the two are held together: stage five of the merge-parity gate runs both over the cross-order digest corpus
 * and fails when they disagree. <b>Two definitions of "the same model" disagreeing is itself a finding</b> — and
 * the first time that check ran it found one, in the dangerous direction. See `facets` below.
 */

/**
 * JSON-shaped value with object keys in a canonical order — and arrays left exactly as they are.
 *
 * <p><b>Why keys are sorted.</b> Key order is not part of a model's value: a reference map read back as
 * `{ref0, ref1}` and one read back as `{ref1, ref0}` hold the same features. Replicas legitimately disagree about
 * it, because each applies its own offline edits first and rebases the others' on top, so each inserts its own
 * feature keys first. Comparing raw `JSON.stringify` output reads that as a divergence — an oracle comparing the
 * serialisation instead of the value. the multi-process tier's cross-process check failed exactly this way, on a correct merge.
 *
 * <p><b>Why arrays are deliberately not sorted.</b> The tempting one-line fix — canonicalise everything — would also
 * reorder multi-valued attributes and references, and list order there *is* part of the value: these are indexed
 * features whose converged order is a merge guarantee, and these checks are among the few things that would notice
 * if two replicas settled on different orders. Measured on the multi-process scenario they do not — both replicas hold `tags`
 * as `[u1-tag, u0-tag]`, the *same* non-obvious order. Sorting would have discarded that result and never said so.
 * The fix for a too-strict oracle has to be as narrow as the thing that was wrong with it.
 */
export const canonical = (v) => {
  if (Array.isArray(v)) return v.map(canonical);
  if (v === null || typeof v !== "object") return v;
  return Object.fromEntries(Object.keys(v).sort().map((k) => [k, canonical(v[k])]));
};

/**
 * One element's whole value — **every facet `WireCodec.encodeElement` emits**, keyed by id.
 *
 * <p><b>This list was short by two, and the gate that found it did not exist when it was written.</b> It carried
 * id, attributes, references, multiAttributes and featureMaps — omitting `type` and `maps` — so two replicas
 * whose elements had *different types*, or whose map features held different values, were reported as equal.
 * That is the dangerous direction for a convergence oracle: not a false alarm, but a real divergence read as a
 * convergence, in the two tiers whose whole job is to notice one.
 *
 * <p>It was found by cross-examining this file against the shipped canonicaliser over the cross-order digest
 * corpus (stage five of `run-parity.mjs`): the digest said "different", this said "same", and the gate named
 * both pairs. Neither omission was deliberate — `maps` had no scenario exercising it, and `type` is the kind of
 * field that reads as identity rather than as content until you ask whether it can change.
 *
 * <p>The list must stay in step with `WireCodec.encodeElement`, and the cross-examination is what keeps it there:
 * a facet the digest covers and this does not now fails the parity gate by name.
 */
export const facets = (e) => canonical({
  id: e.id,
  type: e.type,
  attributes: e.attributes,
  references: e.references,
  maps: e.maps,
  multiAttributes: e.multiAttributes,
  featureMaps: e.featureMaps,
});

/**
 * A project's whole value as a comparable string: every element, every family, in a canonical order.
 *
 * <p>Element order is normalised by id because the element list is a set, not a sequence — replicas that created
 * elements in different orders hold the same model.
 */
export const normalise = (p) => JSON.stringify((p?.elements ?? []).map(facets)
  .sort((a, b) => String(a.id).localeCompare(String(b.id))));

/**
 * Where two replicas differ, as `element.facet` lines naming both sides.
 *
 * <p>A replica-equality check that reports only "not equal" is a check you cannot act on: the interesting
 * distinction — a genuine divergence versus two replicas holding the same value in a different representation — is
 * exactly the one it hides, and it hid it here. This spells out the differing facet on both sides so the failure
 * names its own cause.
 */
export const divergences = (a, b) => {
  const index = (p) => new Map((p?.elements ?? []).map((e) => [e.id, facets(e)]));
  const [ia, ib] = [index(a), index(b)];
  const out = [];
  for (const id of [...new Set([...ia.keys(), ...ib.keys()])].sort()) {
    const [ea, eb] = [ia.get(id), ib.get(id)];
    if (!ea || !eb) {
      out.push(`${id}: present in only one replica (the ${ea ? "first" : "second"})`);
      continue;
    }
    for (const facet of ["type", "attributes", "references", "maps", "multiAttributes", "featureMaps"]) {
      const [sa, sb] = [JSON.stringify(ea[facet]), JSON.stringify(eb[facet])];
      if (sa !== sb) out.push(`${id}.${facet}:\n      first  = ${sa}\n      second = ${sb}`);
    }
  }
  return out;
};

/** The distinct operation families present in a change package, sorted — for asserting a package is actually broad. */
export const familiesIn = (ops) => [...new Set((ops ?? []).map((o) => o?.op))].sort();

/**
 * The operation families **the browser tiers drive**, in the order `familiesIn` returns them — eleven of the
 * twelve `WireCodec` encodes.
 *
 * <p>This was called `ALL_FAMILIES` and held six, documented as "the six operation families the engine defines".
 * That was false in the way worth recording: `WireCodec` encodes eleven, so a browser-storage assertion reading *"the parked
 * log spans all six families, so its survival means something"* was a breadth claim over 6 of 11 under a name
 * that made it sound exhaustive. It was renamed first — the list was accurate about what the scenarios did, and
 * the <em>name</em> was the part that overstated — and the scenarios were widened afterwards.
 *
 * <p>The order matters and is not alphabetical by accident: `familiesIn` sorts, so this list is compared against
 * a sorted set and must be sorted too. A mismatch here fails browser-storage by name rather than by a confusing set diff.
 *
 * <p><b>A constant called <code>ALL_</code> is a completeness claim, and it should be one or be called something
 * else.</b> This one is now named for what it is either way, so a family the engine gains and the tiers do not
 * drive cannot hide behind the name again — and that is no longer hypothetical. The engine gained `reparent`, the
 * browser tiers do not drive it, and the name absorbed that without a word changing. Driving one would mean
 * teaching these scenarios to move an element between containers, a workload change rather than a list entry.
 */
export const DRIVEN_FAMILIES = [
  "attribute", "composite", "createDelete", "featureMap", "map",
  "moveAttr", "moveFeatureMap", "moveRef", "multiAttr", "multiRef", "singleRef",
];

// ---- well-formedness: the structural rules every accepted version must keep -------------------------------------------
// Moved here from `torture/engine-soak.mjs` on 2026-12-09, verbatim, so the engine soak and the browser-storage soak read
// the four edge shapes with one reader: two readers of one wire shape is how the map-key clause below spent its whole life
// unable to fire. The Java side's counterpart is `it.integrity.WellFormedness`.

/**
 * Dangling-edge detection over **every** structure that can hold an element id, mirroring the Java
 * `ReferentialIntegrityConstraint`.
 *
 * <p>This checked `references` alone, exactly as its Java counterpart did, and for the same reason: both were
 * written when references were the only edge kind and neither learned about feature maps or keyed maps. The
 * harness's simulated server validates commits with this function, so the simulation was *also* accepting change
 * packages that dangle — the one place a stricter-than-production server would have caught the production defect,
 * had it not shared the blind spot.
 *
 * <p>A keyed map's **key** is an edge too: the model permits element-valued keys. That clause was written at the
 * same time as the others and was **structurally unable to fire** until the generator learned to produce such a
 * key. It read `entry.key.ref`, which is `undefined` for every key there has ever been: a map VALUE is a
 * `MapValue` (`{ref:"<id>"}` or `{dat:…}`), but a map KEY is a tagged VALUE (`{k:"ref", v:"<id>"}`), because
 * `WireCodec` encodes it with `encodeValue`, where an element id is simply the `ref` kind. Two edge kinds, two
 * shapes, one reader — so the check that existed to catch a dangling key could not see one.
 *
 * <p>It was found the way the comment on the delete scrub said it would be: the generator started emitting
 * element-valued keys, and the promise that this would "fail loudly rather than pass silently" was tested. It
 * did not. 19/19 base and 59/59 soak stayed green over 177 and 2,218 committed key edges respectively, **two of
 * them dangling** — accepted by the simulated server, which validates with this very function. Reading the shape
 * correctly turns those two into named failures.
 *
 * <p>The reason it survived is worth keeping, because it is the general case: with the delete scrub in place
 * nothing dangles, so a blind clause and a correct one behave identically. Reverting this fix while keeping the
 * scrub is green — **a wrong check is observable only where the defect it looks for actually occurs**, and a
 * codebase that never produces that defect preserves the wrong check indefinitely.
 */
export function referentialIntegrity(project) {
  const present = new Set(project.elements.map((e) => e.id));
  const absent = (id) => id !== undefined && id !== null && !present.has(id);
  for (const el of project.elements) {
    for (const targets of Object.values(el.references ?? {})) {
      for (const t of targets) if (absent(t)) return `${el.id} references absent ${t}`;
    }
    for (const [feature, entries] of Object.entries(el.featureMaps ?? {})) {
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) return `${el.id}.${feature} feature-map entry references absent ${entry.value.ref}`;
      }
    }
    for (const [feature, entries] of Object.entries(el.maps ?? {})) {
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) return `${el.id}.${feature} map value references absent ${entry.value.ref}`;
        // A map KEY and a map VALUE are shaped differently on the wire, and reading them the same way is how this
        // clause spent its whole life unable to fire. A value is a `MapValue` — `{ref:"<id>"}` or `{dat:…}`. A key
        // is a tagged VALUE — `{k:"ref", v:"<id>"}` — because `WireCodec` encodes it with `encodeValue`, where an
        // element id is just the `ref` kind. The original clause read `entry.key.ref`, which is `undefined` for
        // every key there has ever been, so it was a dangling-edge check that could not detect a dangling edge.
        if (entry?.key?.k === "ref" && absent(entry.key.v)) return `${el.id}.${feature} map key references absent ${entry.key.v}`;
      }
    }
  }
  return null;
}

/** Reference uniqueness: no reference list names one target twice. */
export function referenceUniqueness(project) {
  for (const el of project.elements) {
    for (const [feature, targets] of Object.entries(el.references ?? {})) {
      if (new Set(targets).size !== targets.length) return `${el.id}.${feature} names a target twice`;
    }
  }
  return null;
}

/** No reference in {@code features} — the single-valued ones — holds more than one target. */
export function singleValued(project, features) {
  for (const el of project.elements) {
    for (const [feature, targets] of Object.entries(el.references ?? {})) {
      if (features.has(feature) && targets.length > 1) return `${el.id}.${feature} holds ${targets.length} targets`;
    }
  }
  return null;
}

/**
 * No map names one key twice. On the wire a map is a list of `{key, value}` entries, so a repeat is representable here
 * even though the neutral model, which holds a map as a Java `Map`, cannot hold one; only a codec defect could put it
 * there, and this is what would see it. Keys compare as canonical values, so a key's own field order does not matter.
 */
export function mapKeyUniqueness(project) {
  for (const el of project.elements) {
    for (const [feature, entries] of Object.entries(el.maps ?? {})) {
      const seen = new Set();
      for (const entry of entries ?? []) {
        const key = JSON.stringify(canonical(entry?.key));
        if (seen.has(key)) return `${el.id}.${feature} names the key ${key} twice`;
        seen.add(key);
      }
    }
  }
  return null;
}

/**
 * No feature map holds one (member, value) entry twice for a member in {@code members}: the members EMF holds each
 * value of once — a reference member, or an attribute member declared unique. The wire does not say which members those
 * are, so each harness names them, as it names its single-valued references.
 */
export function featureMapUniqueness(project, members) {
  for (const el of project.elements) {
    for (const [feature, entries] of Object.entries(el.featureMaps ?? {})) {
      const seen = new Set();
      for (const entry of entries ?? []) {
        if (!members.has(entry?.feature)) continue;
        const key = `${entry.feature} ${JSON.stringify(canonical(entry.value))}`;
        if (seen.has(key)) return `${el.id}.${feature} holds ${key} twice`;
        seen.add(key);
      }
    }
  }
  return null;
}

/**
 * The first structural rule {@code project} breaks, or {@code null}: referential integrity, reference uniqueness, map-key
 * uniqueness, single-valued references and feature-map uniqueness for the unique members named. A single container is
 * the engine soak's own rule, because only its model has containment.
 */
export function wellFormed(project, { singleValuedFeatures = new Set(), uniqueFeatureMapMembers = new Set() } = {}) {
  return referentialIntegrity(project) || referenceUniqueness(project) || mapKeyUniqueness(project)
    || singleValued(project, singleValuedFeatures) || featureMapUniqueness(project, uniqueFeatureMapMembers);
}
