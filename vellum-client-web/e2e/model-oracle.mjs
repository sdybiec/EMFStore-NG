/**
 * The shared value-equality oracle for the browser torture tiers (WB, WC).
 *
 * <p>Both tiers ask the same question of a converged model — *are these replicas the same value?* — and both used to
 * answer it with a local `JSON.stringify`. That is two oracles, and they had already drifted: WB compared two
 * attributes, WC compared whole elements, and neither canonicalised anything. This is the one definition, so a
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
 * serialisation instead of the value. WC's cross-process check failed exactly this way, on a correct merge.
 *
 * <p><b>Why arrays are deliberately not sorted.</b> The tempting one-line fix — canonicalise everything — would also
 * reorder multi-valued attributes and references, and list order there *is* part of the value: these are indexed
 * features whose converged order is a merge guarantee, and these checks are among the few things that would notice
 * if two replicas settled on different orders. Measured on the WC scenario they do not — both replicas hold `tags`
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
 * The six operation families **the browser tiers drive**, in the order `familiesIn` returns them.
 *
 * <p>This was called `ALL_FAMILIES` and documented as "the six operation families the engine defines". That is
 * not true: `WireCodec` encodes **eleven** — these six plus `map`, `moveAttr`, `moveFeatureMap`, `moveRef` and
 * `composite`. So a WB assertion reading *"the parked log spans all six families, so its survival means
 * something"* was a breadth claim over 6 of 11, with a constant name that made it sound exhaustive.
 *
 * <p>Renamed rather than extended, because the list is correct about what these scenarios actually do and the
 * name was the part that overstated it. Widening the tiers to drive the other five — the three move operations,
 * map, and composite — is real work on the browser scenarios and is not done. <b>A constant called ALL_ is a
 * completeness claim, and it should be one or be called something else.</b>
 */
export const DRIVEN_FAMILIES = ["attribute", "createDelete", "featureMap", "multiAttr", "multiRef", "singleRef"];
