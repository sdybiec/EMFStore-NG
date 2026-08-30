/**
 * The shared value-equality oracle for the browser torture tiers (WB, WC).
 *
 * <p>Both tiers ask the same question of a converged model — *are these replicas the same value?* — and both used to
 * answer it with a local `JSON.stringify`. That is two oracles, and they had already drifted: WB compared two
 * attributes, WC compared whole elements, and neither canonicalised anything. This is the one definition, so a
 * weakness found in one tier cannot survive in the other.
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

/** One element's whole value — every operation family's storage, keyed by id. */
export const facets = (e) => canonical({
  id: e.id,
  attributes: e.attributes,
  references: e.references,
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
    for (const facet of ["attributes", "references", "multiAttributes", "featureMaps"]) {
      const [sa, sb] = [JSON.stringify(ea[facet]), JSON.stringify(eb[facet])];
      if (sa !== sb) out.push(`${id}.${facet}:\n      first  = ${sa}\n      second = ${sb}`);
    }
  }
  return out;
};

/** The distinct operation families present in a change package, sorted — for asserting a package is actually broad. */
export const familiesIn = (ops) => [...new Set((ops ?? []).map((o) => o?.op))].sort();

/** The six operation families the engine defines, in the order `familiesIn` returns them. */
export const ALL_FAMILIES = ["attribute", "createDelete", "featureMap", "multiAttr", "multiRef", "singleRef"];
