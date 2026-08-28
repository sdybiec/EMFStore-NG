import type { MergeCoreBundle, WorkspaceSession } from "@vellum/client";
import {
  applyAll,
  applyOperation,
  copy,
  isAttributeOperation,
  opKey,
  type AttributeOperation,
  type TestProject,
} from "./model.js";

/**
 * An in-memory stand-in for the transpiled J2CL engine, at the level a UI test needs: it models base state, pending
 * edits and versions faithfully, and reconciles single-valued attribute changes with real last-writer / abort
 * semantics. It **applies** element creates, deletes and single-valued references — enough for a file attachment to
 * show up in the project — but it does not **reconcile** them: it is not the merge algebra, and has no operation
 * normalization, no delete-versus-reference reconciliation and no severity lattice. Only attribute operations
 * contend. The real algebra is proven against the Java goldens by
 * `vellum-engine-mergecore/parity`, in the browser by the WA/WB/WC torture tiers; duplicating it here would produce a
 * second implementation to keep in step, which is exactly how a test double starts telling comfortable lies.
 *
 * What this *is* faithful to is everything around the algebra, because there the testkit does not substitute at all:
 * {@link openTestWorkspace} drives the real `WorkspaceHost`, the real stores, the real RPC protocol and the real
 * `WorkspaceFacade` over this engine. The pending log, the snapshot, the commit token, `checkout`-recover — all of
 * that is production code in a testkit workspace.
 *
 * Conflict rule: two operations contend when they touch the same element **and** the same feature. Under
 * `AbortOnHardConflict` a contended update aborts and populates the conflict inbox; under any other policy it
 * reconciles — `PreferIncoming` drops the contended local edits, anything else keeps them.
 */
export class MemoryMergeCoreBundle implements MergeCoreBundle {
  mergeJson(baseJson: string, localJson: string, incomingJson: string, policy: string): string {
    const base = JSON.parse(baseJson) as TestProject;
    const local = JSON.parse(localJson) as unknown[];
    const incoming = JSON.parse(incomingJson) as unknown[];
    const outcome = reconcile(base, local, incoming, policy);
    return JSON.stringify({
      status: outcome.status,
      decisionCount: outcome.decisionCount,
      mergedProject: outcome.project,
      mergedPending: outcome.pending,
    });
  }

  /** The stronger of two severity names, by the lattice's own ordering — `NONE` < `SOFT` < `HARD`. */
  maxSeverity(a: string, b: string): string {
    const rank = (s: string) => (s === "HARD" ? 2 : s === "SOFT" ? 1 : 0);
    return rank(a) >= rank(b) ? a : b;
  }

  openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new MemoryWorkspaceSession(JSON.parse(baseJson) as TestProject, baseVersion);
  }
}

/** The outcome of one reconcile, in the shape both the session verbs and {@link MergeCoreBundle.mergeJson} report. */
interface Reconciled {
  status: "MERGED" | "ABORTED";
  decisionCount: number;
  /** The would-be working state. */
  project: TestProject;
  /** The would-be pending (rebased local) operations. */
  pending: unknown[];
  /** Conflict clusters — non-empty only when contended operations were found. */
  conflicts: Array<{ local: unknown[]; incoming: unknown[] }>;
}

/** Pure reconcile: no state is touched, so `applyIncoming`, `previewIncoming` and `resolve` all share one rule. */
function reconcile(base: TestProject, local: readonly unknown[], incoming: readonly unknown[], policy: string): Reconciled {
  const contendedKeys = new Set<string>();
  const incomingKeys = new Set(incoming.filter(isAttributeOperation).map(opKey));
  for (const op of local) {
    if (isAttributeOperation(op) && incomingKeys.has(opKey(op))) contendedKeys.add(opKey(op));
  }
  const contendedLocal = local.filter((op) => isAttributeOperation(op) && contendedKeys.has(opKey(op)));
  const contendedIncoming = incoming.filter((op) => isAttributeOperation(op) && contendedKeys.has(opKey(op)));
  const conflicts = contendedKeys.size > 0 ? [{ local: copy(contendedLocal), incoming: copy(contendedIncoming) }] : [];

  const merged = applyAll(base, incoming); // the incoming span lands on the base first
  if (contendedKeys.size > 0 && policy === "AbortOnHardConflict") {
    return { status: "ABORTED", decisionCount: incoming.length, project: applyAll(base, local), pending: copy([...local]), conflicts };
  }
  const kept =
    policy === "PreferIncoming"
      ? local.filter((op) => !(isAttributeOperation(op) && contendedKeys.has(opKey(op))))
      : [...local];
  const rebased = kept.map((op) => rebaseOnto(merged, op));
  return { status: "MERGED", decisionCount: incoming.length, project: applyAll(merged, rebased), pending: rebased, conflicts };
}

/**
 * Re-anchors a local operation on the merged state, so its `oldValue` describes what it will actually be applied to.
 * The real engine calls this normalization, and it matters for more than tidiness: a change package whose `oldValue`
 * disagrees with the committed state is rejected server-side, so a rebase that skipped it would produce edits that
 * pass every local assertion and then fail at the commit.
 */
function rebaseOnto(state: TestProject, op: unknown): unknown {
  if (!isAttributeOperation(op)) return op;
  const current = state.elements.find((e) => e.id === op.element)?.attributes[op.feature];
  return { ...copy(op), oldValue: current ? copy(current) : copy(op.oldValue) } satisfies AttributeOperation;
}

/** One open workspace: base state at a version, plus the uncommitted operations recorded on top of it. */
export class MemoryWorkspaceSession implements WorkspaceSession {
  private ops: unknown[] = [];
  /** The incoming span from a reconcile that aborted, remembered so {@link resolve} can re-merge it. */
  private aborted: { incoming: unknown[]; head: string } | null = null;

  constructor(
    private base: TestProject,
    private version: string,
  ) {}

  recordAll(opsJson: string): void {
    this.ops.push(...(JSON.parse(opsJson) as unknown[]));
  }

  applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    const incoming = JSON.parse(incomingJson) as unknown[];
    const outcome = reconcile(this.base, this.ops, incoming, policy);
    if (outcome.status === "ABORTED") {
      this.aborted = { incoming, head: headVersion };
      return this.report(outcome);
    }
    this.base = applyAll(this.base, incoming);
    this.ops = outcome.pending;
    this.version = headVersion;
    this.aborted = null;
    return this.report(outcome);
  }

  previewIncoming(incomingJson: string, policy: string): string {
    const outcome = reconcile(this.base, this.ops, JSON.parse(incomingJson) as unknown[], policy);
    return JSON.stringify({
      status: outcome.status,
      decisionCount: outcome.decisionCount,
      conflicts: outcome.conflicts,
      mergedProject: outcome.project,
      mergedPending: outcome.pending,
    });
  }

  conflicts(): string {
    if (!this.aborted) return "[]";
    const outcome = reconcile(this.base, this.ops, this.aborted.incoming, "AbortOnHardConflict");
    return JSON.stringify(outcome.conflicts);
  }

  resolve(policy: string): string {
    if (!this.aborted) {
      return JSON.stringify({ status: "UP_TO_DATE", decisionCount: 0, mergedProject: this.working(), mergedPending: this.ops });
    }
    const { incoming, head } = this.aborted;
    return this.applyIncoming(JSON.stringify(incoming), policy, head);
  }

  project(): string {
    return JSON.stringify(this.working());
  }

  pending(): string {
    return JSON.stringify(this.ops);
  }

  baseProject(): string {
    return JSON.stringify(this.base);
  }

  baseVersion(): string {
    return this.version;
  }

  hasPending(): boolean {
    return this.ops.length > 0;
  }

  changePackageJson(author: string, message: string): string {
    return JSON.stringify({ operations: copy(this.ops), logMessage: { author, timestamp: null, message } });
  }

  markCommitted(newVersion: string): void {
    this.base = this.working();
    this.ops = [];
    this.version = newVersion;
  }

  revert(): void {
    this.ops = [];
    this.aborted = null;
  }

  /** Base plus pending — what the app sees. */
  private working(): TestProject {
    const state = copy(this.base);
    for (const op of this.ops) applyOperation(state, op);
    return state;
  }

  private report(outcome: Reconciled): string {
    return JSON.stringify({
      status: outcome.status,
      decisionCount: outcome.decisionCount,
      mergedProject: outcome.project,
      mergedPending: outcome.pending,
    });
  }
}
