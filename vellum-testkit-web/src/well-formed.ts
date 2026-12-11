import { describeViolation, type EngineBundle, type EngineViolation } from "./engine.js";

/**
 * Checks that a model is structurally sound — the properties a merge is supposed to preserve and that this project's
 * own randomized tests assert after every sync, because every one of them has been broken by a real merge defect at
 * some point: a reference to a deleted element, a target listed twice, a single-valued reference holding two.
 *
 * Two levels, and the second is the stronger whenever you can have it:
 *
 * - {@link structuralProblems} needs nothing but the model. It checks what holds for any model — nothing dangles, no
 *   reference list or map repeats — plus the single-valued references and unique feature-map members you name,
 *   because the wire format does not say which those are.
 * - {@link conformanceProblems} runs **the server's own validator** over the model and your project's conformance
 *   schema, through the real engine: types, bounds, containment, both ends of two-way references, uniqueness. It is
 *   the same code that decides whether a governed server accepts a commit.
 *
 * {@link expectWellFormed} runs whichever its arguments allow and throws listing everything it found. Call it on the
 * server's head and on each workspace's project after a scenario settles.
 */
export interface WellFormedRules {
  /** References that hold at most one target. Unnamed references are not checked for it. */
  singleValued?: Iterable<string>;
  /** Feature-map members that hold each value once: reference members, and attribute members declared unique. */
  uniqueFeatureMapMembers?: Iterable<string>;
}

interface WireElement {
  id: string;
  references?: Record<string, string[]>;
  maps?: Record<string, Array<{ key?: { k?: string; v?: unknown }; value?: { ref?: string } }>>;
  featureMaps?: Record<string, Array<{ feature?: string; value?: { ref?: string } }>>;
}

/** Key order must not make two equal values look different. */
function canonical(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(canonical);
  if (value && typeof value === "object") {
    const source = value as Record<string, unknown>;
    return Object.fromEntries(Object.keys(source).sort().map((k) => [k, canonical(source[k])]));
  }
  return value;
}

/**
 * Every structural rule `project` breaks, in a fixed order: dangling edges (references, feature-map entries, map
 * values and map keys), repeated reference targets, repeated map keys, then the named single-valued references and
 * unique feature-map members. Empty when it breaks none.
 *
 * The same rules as this repository's browser soaks (`e2e/model-oracle.mjs`), which the testkit's own tests hold
 * this to, so an app and the product are judged alike.
 */
export function structuralProblems(project: unknown, rules: WellFormedRules = {}): string[] {
  const elements = ((project as { elements?: WireElement[] } | null)?.elements ?? []) as WireElement[];
  const single = new Set(rules.singleValued ?? []);
  const uniqueMembers = new Set(rules.uniqueFeatureMapMembers ?? []);
  const present = new Set(elements.map((e) => e.id));
  const absent = (id: unknown): id is string => typeof id === "string" && !present.has(id);
  const dangling: string[] = [];
  const repeats: string[] = [];
  const mapKeys: string[] = [];
  const tooMany: string[] = [];
  const members: string[] = [];
  for (const el of elements) {
    for (const [feature, targets] of Object.entries(el.references ?? {})) {
      for (const t of targets) if (absent(t)) dangling.push(`${el.id} references absent ${t}`);
      if (new Set(targets).size !== targets.length) repeats.push(`${el.id}.${feature} names a target twice`);
      if (single.has(feature) && targets.length > 1) tooMany.push(`${el.id}.${feature} holds ${targets.length} targets`);
    }
    for (const [feature, entries] of Object.entries(el.featureMaps ?? {})) {
      const seen = new Set<string>();
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) dangling.push(`${el.id}.${feature} feature-map entry references absent ${entry.value!.ref}`);
        if (!entry?.feature || !uniqueMembers.has(entry.feature)) continue;
        const key = `${entry.feature} ${JSON.stringify(canonical(entry.value))}`;
        if (seen.has(key)) members.push(`${el.id}.${feature} holds ${key} twice`);
        seen.add(key);
      }
    }
    for (const [feature, entries] of Object.entries(el.maps ?? {})) {
      const seen = new Set<string>();
      for (const entry of entries ?? []) {
        if (absent(entry?.value?.ref)) dangling.push(`${el.id}.${feature} map value references absent ${entry.value!.ref}`);
        // A map key is a tagged value ({k:"ref", v:"<id>"}), not a MapValue ({ref:"<id>"}): two shapes, read apart.
        if (entry?.key?.k === "ref" && absent(entry.key.v)) dangling.push(`${el.id}.${feature} map key references absent ${entry.key.v}`);
        const key = JSON.stringify(canonical(entry?.key));
        if (seen.has(key)) mapKeys.push(`${el.id}.${feature} names the key ${key} twice`);
        seen.add(key);
      }
    }
  }
  return [...dangling, ...repeats, ...mapKeys, ...tooMany, ...members];
}

/**
 * What the server's own validator finds in `project` under `schema` — the JSON a real server returns from
 * `GET /projects/{id}/conformanceSchema` — run through the real engine. Empty when the model conforms.
 */
export function conformanceProblems(engine: EngineBundle, project: unknown, schema: unknown): string[] {
  const reply = JSON.parse(engine.validateJson(JSON.stringify(project), JSON.stringify(schema))) as { violations: EngineViolation[] };
  return reply.violations.map(describeViolation);
}

/**
 * Throws, listing every problem, unless `project` is structurally sound — and, when given an `engine` and a `schema`,
 * conformant to the metamodel by the server's own rules. `what` names the model in the message ("head", "Ada's
 * workspace").
 */
export function expectWellFormed(
  project: unknown,
  options: { what?: string; rules?: WellFormedRules; engine?: EngineBundle; schema?: unknown } = {},
): void {
  const problems = structuralProblems(project, options.rules);
  if (options.engine && options.schema !== undefined) {
    problems.push(...conformanceProblems(options.engine, project, options.schema));
  }
  if (problems.length > 0) {
    throw new Error(`${options.what ?? "the model"} is not well-formed (${problems.length} problem(s)):\n  ${problems.join("\n  ")}`);
  }
}
