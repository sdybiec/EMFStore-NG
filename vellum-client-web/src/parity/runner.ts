/**
 * The browser side of the merge-algebra **parity gate** (ADR 0015 phase 2). It runs the golden merge fixtures — produced
 * by the real Java `Merger` (`repository-core`'s `MergeParityFixtures`) and committed under `parity/merge/` — against an
 * engine under test, and reports any disagreement. The engine under test is the J2CL-transpiled browser engine
 * (`vellum-engine-web`, phase 2.6): because it runs the *same* merge + `WireCodec` as the fixtures were generated with,
 * agreement is expected to be exact. This module is the harness; wiring the transpiled engine in is the last step.
 */

/** One golden fixture: a merge scenario and the byte-exact result the Java merger produced for it. */
export interface MergeFixture {
  name: string;
  description: string;
  policy: string;
  /** The base project, in `WireCodec` JSON. */
  base: unknown;
  /** The local operations, in `WireCodec` JSON. */
  local: unknown;
  /** The incoming operations, in `WireCodec` JSON. */
  incoming: unknown;
  expected: MergeOutput;
}

/** The inputs handed to the engine under test for one fixture. */
export interface MergeRequest {
  base: unknown;
  local: unknown;
  incoming: unknown;
  /** The merge policy name (`PreferLocal` / `PreferIncoming` / `AbortOnHardConflict`). */
  policy: string;
}

/** The result of a merge, in the same `WireCodec` JSON shape the fixtures record. */
export interface MergeOutput {
  status: string;
  decisionCount: number;
  mergedProject: unknown;
  mergedPending: unknown;
}

/** The engine the gate measures — implemented by the transpiled `VellumEngine`; a stub/fake in the harness's own tests. */
export interface MergeEngineUnderTest {
  merge(request: MergeRequest): MergeOutput | Promise<MergeOutput>;
}

/** The outcome of one fixture: which fields, if any, disagreed with the golden result. */
export interface ParityResult {
  name: string;
  ok: boolean;
  mismatches: string[];
}

/**
 * Runs every fixture through `engine` and compares its output to the golden result field by field. A field disagreement
 * (status, decisionCount, mergedProject, mergedPending) is recorded, not thrown, so a run reports the full picture; use
 * {@link assertParity} to turn the results into a hard assertion.
 */
export async function runMergeParity(
  engine: MergeEngineUnderTest,
  fixtures: MergeFixture[],
): Promise<ParityResult[]> {
  const results: ParityResult[] = [];
  for (const fixture of fixtures) {
    const output = await engine.merge({
      base: fixture.base,
      local: fixture.local,
      incoming: fixture.incoming,
      policy: fixture.policy,
    });
    const mismatches: string[] = [];
    if (output.status !== fixture.expected.status) mismatches.push("status");
    if (output.decisionCount !== fixture.expected.decisionCount) mismatches.push("decisionCount");
    if (!jsonEqual(output.mergedProject, fixture.expected.mergedProject)) mismatches.push("mergedProject");
    if (!jsonEqual(output.mergedPending, fixture.expected.mergedPending)) mismatches.push("mergedPending");
    results.push({ name: fixture.name, ok: mismatches.length === 0, mismatches });
  }
  return results;
}

/** Throws with a readable summary if any fixture disagreed with the golden result; otherwise returns silently. */
export function assertParity(results: ParityResult[]): void {
  const failed = results.filter((r) => !r.ok);
  if (failed.length > 0) {
    const detail = failed.map((r) => `${r.name} (${r.mismatches.join(", ")})`).join("; ");
    throw new Error(`merge parity gate failed for ${failed.length}/${results.length} fixtures: ${detail}`);
  }
}

/** Structural equality for parsed JSON values — object key sets must match, arrays compare in order. */
export function jsonEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (a === null || b === null || typeof a !== typeof b) return false;
  if (Array.isArray(a) || Array.isArray(b)) {
    if (!Array.isArray(a) || !Array.isArray(b) || a.length !== b.length) return false;
    return a.every((item, i) => jsonEqual(item, b[i]));
  }
  if (typeof a === "object") {
    const ao = a as Record<string, unknown>;
    const bo = b as Record<string, unknown>;
    const keys = Object.keys(ao);
    if (keys.length !== Object.keys(bo).length) return false;
    return keys.every((k) => Object.prototype.hasOwnProperty.call(bo, k) && jsonEqual(ao[k], bo[k]));
  }
  return false;
}
