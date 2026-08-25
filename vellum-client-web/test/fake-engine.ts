import type { MergeCoreBundle, WorkspaceSession } from "../src/runtime/engine.js";

/**
 * A faithful stand-in for the transpiled engine at the *orchestration* level: it models base state vs pending vs
 * version (so `baseProject` / reopen round-trips and `changePackageJson` behave), without the real merge algebra —
 * which the real transpiled engine drives through the same host/worker in the `vellum-engine-mergecore` Node harnesses.
 * Shared by the runtime tests that pin store/transport orchestration.
 */
export class FakeBundle implements MergeCoreBundle {
  mergeJson(): string {
    return "{}";
  }
  maxSeverity(a: string, b: string): string {
    return a >= b ? a : b;
  }
  openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new FakeSession(JSON.parse(baseJson), baseVersion);
  }
}

export class FakeSession implements WorkspaceSession {
  private pendingOps: unknown[] = [];
  private abortedIncoming: unknown[] | null = null;
  private abortedHead: string | null = null;
  constructor(
    private baseState: unknown,
    private version: string,
  ) {}
  recordAll(opsJson: string): void {
    this.pendingOps.push(...(JSON.parse(opsJson) as unknown[]));
  }
  applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    return this.reconcile(JSON.parse(incomingJson) as unknown[], policy, headVersion);
  }
  private reconcile(incoming: unknown[], policy: string, headVersion: string): string {
    if (policy !== "AbortOnHardConflict") {
      this.baseState = { head: headVersion, from: this.baseState }; // stand-in for base + incoming
      this.pendingOps = incoming; // rebased local
      this.version = headVersion;
      this.abortedIncoming = null;
      this.abortedHead = null;
      return JSON.stringify({ status: "MERGED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
    }
    this.abortedIncoming = incoming; // remember for resolve()
    this.abortedHead = headVersion;
    return JSON.stringify({ status: "ABORTED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
  }
  previewIncoming(incomingJson: string, policy: string): string {
    // Dry run: report the would-be outcome WITHOUT touching any session state.
    const incoming = JSON.parse(incomingJson) as unknown[];
    const merged = policy !== "AbortOnHardConflict";
    return JSON.stringify({
      status: merged ? "MERGED" : "ABORTED",
      decisionCount: incoming.length,
      conflicts: merged ? [] : [{ local: this.pendingOps, incoming }],
      mergedProject: { base: { head: "preview", from: this.baseState }, pending: incoming },
      mergedPending: incoming,
    });
  }
  conflicts(): string {
    return JSON.stringify(this.abortedIncoming ? [{ local: this.pendingOps, incoming: this.abortedIncoming }] : []);
  }
  resolve(policy: string): string {
    if (this.abortedIncoming === null) {
      return JSON.stringify({ status: "UP_TO_DATE", decisionCount: 0, mergedProject: this.project0(), mergedPending: this.pendingOps });
    }
    return this.reconcile(this.abortedIncoming, policy, this.abortedHead!);
  }
  private project0(): unknown {
    return { base: this.baseState, pending: this.pendingOps };
  }
  project(): string {
    return JSON.stringify(this.project0());
  }
  pending(): string {
    return JSON.stringify(this.pendingOps);
  }
  baseProject(): string {
    return JSON.stringify(this.baseState);
  }
  changePackageJson(author: string, message: string): string {
    return JSON.stringify({ operations: this.pendingOps, logMessage: { author, timestamp: null, message } });
  }
  baseVersion(): string {
    return this.version;
  }
  hasPending(): boolean {
    return this.pendingOps.length > 0;
  }
  markCommitted(newVersion: string): void {
    this.pendingOps = [];
    this.version = newVersion;
  }
  revert(): void {
    this.pendingOps = [];
    this.abortedIncoming = null;
    this.abortedHead = null;
  }
}
